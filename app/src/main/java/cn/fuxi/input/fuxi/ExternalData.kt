package cn.fuxi.input.fuxi

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Base64
import kotlinx.coroutines.*
import java.io.*
import java.security.MessageDigest
import java.text.DateFormat
import java.util.*

/** All SAF operations run off the UI thread. Only rotate files created by this installation. */
internal class ExternalData(context:Context) {
    private val app=context.applicationContext
    private val state=app.getSharedPreferences("external_data",Context.MODE_PRIVATE)
    private val resolver=app.contentResolver
    val path get()=state.getString("tree","").orEmpty()
    val status get()=state.getString("status","").orEmpty()
    private fun vault()=PrivateSync(app).vault("cn.fuxi.backup.v1")
    private val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    companion object {
        private val lock=Any()
        private val worker=CoroutineScope(SupervisorJob()+Dispatchers.IO.limitedParallelism(1))
        private var pending:Job?=null
        @Synchronized fun schedule(context:Context) {
            val store=ExternalData(context)
            if(store.path.isEmpty() || pending?.isActive==true) return
            pending=worker.launch {
                val since=System.currentTimeMillis()-store.state.getLong("last",0)
                delay(if(since in 0..59999) maxOf(3000L,60000L-since) else 3000L)
                synchronized(this@Companion) { pending=null }
                synchronized(lock) {
                    if(store.path.isNotEmpty()) try { store.backup(automatic=true) }
                    catch(_:Exception) { store.state.edit().putString("status","自动备份失败，请检查目录权限和空间后重试").apply() }
                }
            }
        }
    }
    fun list(tree:Uri):List<Pair<String,Uri>> {
        val id=DocumentsContract.getTreeDocumentId(tree)
        require(!id.substringAfter(':').lowercase().startsWith("android/data")) { "请选择 Documents 下的独立文件夹" }
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
        val files=mutableListOf<Pair<String,Uri>>()
        checkNotNull(resolver.query(children,arrayOf(Document.COLUMN_DISPLAY_NAME,Document.COLUMN_DOCUMENT_ID),null,null,null)) {
            "无法读取目录"
        }.use { cursor ->
            while(cursor.moveToNext()) {
                val name=cursor.getString(0) ?: continue
                if(name.matches(Regex("Fuxi-[0-9]{13}-[0-9a-f]{8}\\.fxb(\\.bin)?")))
                    files.add(name to DocumentsContract.buildDocumentUriUsingTree(tree,cursor.getString(1)))
            }
        }
        return files.sortedByDescending { it.first }.map { (name,uri) ->
            DateFormat.getDateTimeInstance().format(Date(name.split('-')[1].toLong())) to uri
        }
    }
    private fun digest(stream:InputStream):ByteArray=stream.use {
        val hash=MessageDigest.getInstance("SHA-256")
        val bytes=ByteArray(65536)
        while(true) {
            val n=it.read(bytes)
            if(n<0) break
            hash.update(bytes,0,n)
        }
        hash.digest()
    }
    private fun stage(block:(File)->Unit) {
        val dir=File(app.noBackupFilesDir,"backup-"+UUID.randomUUID())
        check(dir.mkdir())
        try { block(dir) } finally { dir.deleteRecursively() }
    }
    fun config(uri:Uri?,upload:Boolean,password:String="")=synchronized(lock) {
        stage { dir ->
            val zip=File(dir,"archive.zip")
            if(upload) {
                BackupData(app).snapshot(dir,true)
                if(uri!=null) resolver.openOutputStream(uri,"wt")!!.use { out ->
                    zip.inputStream().use { it.copyTo(out,65536) }
                } else {
                    val salt=BackupArchive.salt()
                    val encrypted=File(dir,"portable.fxb")
                    encrypted.outputStream().use { BackupArchive.seal(zip,it,salt,BackupArchive.key(password,salt)) }
                    require(encrypted.length()<=32L*1024*1024) { "云端限 32 MiB，请改用本地 ZIP" }
                    PrivateSync(app).config(encrypted.readBytes())
                }
            } else {
                if(uri!=null) resolver.openInputStream(uri)!!.use { input ->
                    zip.outputStream().use { out ->
                        val buf=ByteArray(65536)
                        var count=0L
                        while(true) {
                            val n=input.read(buf)
                            if(n<0) break
                            count+=n
                            require(count<=2L*1024*1024*1024)
                            out.write(buf,0,n)
                        }
                    }
                } else BackupArchive.open(PrivateSync(app).config(null).inputStream(),zip,password)
                BackupArchive.unpack(zip,dir,true)
                synchronized(ProfileSync) { BackupData(app).restore(dir,true) }
            }
        }
    }

    private fun save(tree:Uri,salt:ByteArray,key:ByteArray,stage:File):String {
        BackupData(app).snapshot(stage)
        val packet=File(stage,"data.fxb")
        packet.outputStream().use { BackupArchive.seal(File(stage,"archive.zip"),it,salt,key) }
        val folder=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
        val name="Fuxi-"+System.currentTimeMillis()+"-"+UUID.randomUUID().toString().take(8)+".fxb"
        val target=checkNotNull(DocumentsContract.createDocument(resolver,folder,"application/octet-stream",name))
        try {
            resolver.openOutputStream(target,"wt")!!.use { out -> packet.inputStream().use { it.copyTo(out,65536) } }
            check(digest(packet.inputStream()).contentEquals(digest(resolver.openInputStream(target)!!))) { "备份写入校验失败" }
        } catch(e:Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver,target) }
            throw e
        }
        return target.toString()
    }
    private fun stamp()="已校验  "+DateFormat.getDateTimeInstance().format(Date())
    fun connect(tree:Uri,backup:Uri?,password:String)=synchronized(lock) {
        val previous=path
        resolver.takePersistableUriPermission(tree,flags)
        try {
            stage { dir ->
                val (salt,key)=if(backup==null) {
                    check(list(tree).isEmpty()) { "此目录已有备份，请重新选择" }
                    val salt=BackupArchive.salt()
                    salt to BackupArchive.key(password,salt)
                } else {
                    val zip=File(dir,"archive.zip")
                    val pair=resolver.openInputStream(backup)!!.use { BackupArchive.open(it,zip,password) }
                    BackupArchive.unpack(zip,dir)
                    pair
                }
                val secret=Base64.encodeToString(SyncCipher.crypt(vault(),salt+key,true),Base64.NO_WRAP)
                val latest=if(backup==null) save(tree,salt,key,dir) else {
                    BackupData(app).restore(dir)
                    ""
                }
                check(state.edit().clear().putString("tree",tree.toString()).putString("secret",secret)
                    .putString("latest",latest).putLong("last",System.currentTimeMillis())
                    .putString("status",if(backup==null) stamp() else "已恢复并连接目录").commit())
            }
        } catch(e:Exception) {
            if(tree.toString()!=previous) release(tree.toString())
            throw e
        }
        if(previous!=path) release(previous)
    }
    // A manual snapshot always runs. Skip automatic writes when the underlying
    // files, WALs and settings have not changed since the previous snapshot.
    private fun fingerprint():String {
        val hash=MessageDigest.getInstance("SHA-256")
        fun add(value:Any) { hash.update(value.toString().toByteArray()); hash.update(0.toByte()) }
        fun file(f:File) { add(f.path); add(f.lastModified()); add(f.length()) }
        for(name in listOf("local.db","clipboard.db")) {
            file(app.getDatabasePath(name))
            file(app.getDatabasePath(name+"-wal"))
        }
        for(name in listOf("fuxi","keyboard_presets")) add(app.getSharedPreferences(name,0).all.hashCode())
        for(name in BackupArchive.folders) File(app.filesDir,name).walkTopDown()
            .onEnter { it.canonicalFile==it.absoluteFile }.forEach { file(it) }
        return Base64.encodeToString(hash.digest(),Base64.NO_WRAP)
    }
    fun backup(automatic:Boolean=false)=synchronized(lock) {
        check(path.isNotEmpty()) { "请先选择外部目录" }
        val now=System.currentTimeMillis()
        val fingerprint=fingerprint()
        if(automatic && fingerprint==state.getString("fingerprint",null)) return@synchronized
        val raw=SyncCipher.crypt(vault(),Base64.decode(state.getString("secret",""),Base64.NO_WRAP),false)
        stage { dir ->
            val latest=save(Uri.parse(path),raw.copyOfRange(0,16),raw.copyOfRange(16,48),dir)
            val older=state.getString("previous","").orEmpty()
            check(state.edit().putString("previous",state.getString("latest","")).putString("latest",latest)
                .putString("fingerprint",fingerprint).putLong("last",now).putString("status",stamp()).commit())
            if(older.isNotEmpty()) runCatching { DocumentsContract.deleteDocument(resolver,Uri.parse(older)) }
        }
    }
    private fun release(old:String) {
        if(old.isNotEmpty() && old!=FuxiPrefs(app).string("sync_tree")) runCatching {
            resolver.releasePersistableUriPermission(Uri.parse(old),flags)
        }
    }
    fun disconnect()=synchronized(lock) {
        val old=path
        check(state.edit().clear().commit())
        release(old)
    }
}
