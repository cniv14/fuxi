package cn.fuxi.input.fuxi

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.*

/** Only explicit user-selected documents. No networking or broad storage permission. */
internal object ProfileSync {
    const val WINDOWS="Fuxi-Windows.fxs"
    const val ANDROID="Fuxi-Android.fxs"
    private const val MAX=32*1024*1024
    private const val FLAGS=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val worker=CoroutineScope(SupervisorJob()+Dispatchers.IO.limitedParallelism(1))
    private val gate=FolderSyncGate()
    private val native by lazy { System.loadLibrary("fuxi") }
    private external fun merge(id:ByteArray,now:ByteArray,before:ByteArray,current:ByteArray,peer:ByteArray):ByteArray?

    private fun read(c:Context,uri:Uri):ByteArray {
        val bytes=ByteArrayOutputStream()
        c.contentResolver.openInputStream(uri)!!.use { input ->
            val buf=ByteArray(32768)
            while(true) {
                val n=input.read(buf)
                if(n<0) break
                require(bytes.size()+n<=MAX) { "同步文件超过 32 MiB" }
                bytes.write(buf,0,n)
            }
        }
        return bytes.toByteArray()
    }

    @Synchronized fun baseline(c:Context):ByteArray {
        val db=Profile.get(c).writableDatabase
        db.execSQL("CREATE TABLE IF NOT EXISTS fx_snapshot(seq INTEGER PRIMARY KEY,data BLOB)")
        val old=ByteArrayOutputStream()
        db.rawQuery("SELECT data FROM fx_snapshot ORDER BY seq",null).use {
            while(it.moveToNext()) old.write(it.getBlob(0))
        }
        return old.toByteArray()
    }

    @Synchronized fun exchange(c:Context,peer:ByteArray?):ByteArray {
        native
        if(peer!=null) {
            require(peer.size>=10) { "同步文件为空" }
            peer.decodeToString(throwOnInvalidSequence=true)
        }
        val profile=Profile.get(c)
        val prefs=FuxiPrefs(c)
        return synchronized(profile) {
            val db=profile.writableDatabase
            db.beginTransaction()
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS fx_snapshot(seq INTEGER PRIMARY KEY,data BLOB)")
                db.execSQL("CREATE TABLE IF NOT EXISTS fx_device(id TEXT PRIMARY KEY)")
                val id=profile.rows("SELECT id FROM fx_device LIMIT 1").firstOrNull()?.first()
                    ?: UUID.randomUUID().toString().replace("-","").also {
                        db.execSQL("INSERT INTO fx_device VALUES(?)",arrayOf(it))
                    }
                // Chunk the snapshot so no SQLite CursorWindow needs a multi-MiB row.
                val before=baseline(c)
                val current=buildString {
                    db.rawQuery("""SELECT scheme,code,word,sum(n),max(custom),sum(level) FROM (
                        SELECT scheme,code,word,n,custom,0 level FROM words WHERE custom!=2 UNION ALL
                        SELECT scheme,code,word,0,0,level FROM priorities)
                        WHERE scheme IN ('wubi86','pinyin','english') AND length(code) BETWEEN 1 AND 64
                        AND code NOT GLOB '*[^a-zA-Z0-9`]*' AND length(word)>0 AND length(cast(word AS blob))<=256
                        AND instr(code,char(0))=0 AND instr(word,char(0))=0
                        AND word NOT GLOB ('*['||char(1)||'-'||char(31)||char(127)||']*')
                        GROUP BY scheme,code,word""",null).use { cur ->
                        while(cur.moveToNext()) {
                            for(i in 0..5) { if(i>0) append('\t'); append(cur.getString(i)) }
                            append('\n')
                        }
                    }
                }
                val output=merge(id.toByteArray(),System.currentTimeMillis().toString().toByteArray(),before,
                    current.toByteArray(),peer ?: ByteArray(0)) ?: error("同步格式或校验错误，未修改词库")
                val end=output.indexOf(12.toByte())
                val snapshot=output.copyOfRange(end+1,output.size)
                val where="scheme=? AND code=? AND word=?"
                for(row in output.decodeToString(0,end).lineSequence().filter { it.isNotEmpty() }) {
                    val f=row.split('\t')
                    val args=arrayOf(f[0],f[1],f[2])
                    val n=f[3].toInt()
                    val bucket=if(f[0]=="english") "english-"+prefs.number("english_case",4) else f[0]
                    val prior=profile.rows("SELECT coalesce(sum(n),0) FROM words WHERE $where AND custom!=2",*args).single()[0].toInt()
                    if(n<prior) db.delete("words","$where AND custom!=2",args)
                    if(n>0) {
                        db.execSQL("INSERT OR IGNORE INTO words VALUES(?,?,?,?,0,0)",arrayOf(bucket,f[1],f[2],f[0]))
                        db.execSQL("UPDATE words SET n=n+?,custom=? WHERE mode=? AND code=? AND word=?",
                            arrayOf<Any>(if(n<prior) n else n-prior,f[4].toInt(),bucket,f[1],f[2]))
                        db.delete("words","mode=? AND code=? AND word=? AND n=0",arrayOf(bucket,f[1],f[2]))
                    }
                    if(f[5]=="0") db.delete("priorities",where,args)
                    else db.execSQL("INSERT OR REPLACE INTO priorities VALUES(?,?,?,?)",arrayOf<Any>(*args,f[5].toInt()))
                }
                if(!before.contentEquals(snapshot)) {
                    db.delete("fx_snapshot",null,null)
                    for(start in snapshot.indices step 262144)
                        db.execSQL("INSERT INTO fx_snapshot VALUES(?,?)",arrayOf<Any>(start,snapshot.copyOfRange(start,minOf(start+262144,snapshot.size))))
                }
                db.setTransactionSuccessful()
                snapshot
            } finally { db.endTransaction(); profile.invalidatePriorities() }
        }
    }

    @Synchronized fun transfer(c:Context,uri:Uri,export:Boolean) {
        if(export) {
            val bytes=exchange(c,null)
            c.contentResolver.openOutputStream(uri,"wt")!!.use { it.write(bytes) }
        } else exchange(c,read(c,uri))
    }

    fun connect(c:Context,uri:Uri?) {
        val p=FuxiPrefs(c)
        val old=p.string("sync_tree")
        if(uri!=null) {
            require(uri.toString()!=ExternalData(c).path) { "请勿选择外部备份目录" }
            c.contentResolver.takePersistableUriPermission(uri,FLAGS)
        }
        p.set("sync_tree",uri?.toString().orEmpty())
        p.set("sync_status","")
        if(old.isNotEmpty() && old!=uri?.toString()) runCatching {
            c.contentResolver.releasePersistableUriPermission(Uri.parse(old),FLAGS)
        }
        if(uri!=null) sync(c)
    }

    @Synchronized fun sync(c:Context) {
        val p=FuxiPrefs(c)
        val path=p.string("sync_tree")
        if(path.isEmpty() || p.flag("private",false)) return
        val tree=Uri.parse(path)
        val dir=DocumentsContract.getTreeDocumentId(tree)
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,dir)
        val resolver=c.contentResolver
        val files=mutableMapOf<String,Uri>()
        checkNotNull(resolver.query(children,arrayOf(Document.COLUMN_DISPLAY_NAME,Document.COLUMN_DOCUMENT_ID),null,null,null)) {
            "同步目录不可用"
        }.use { cur ->
            while(cur.moveToNext()) {
                val name=cur.getString(0)
                if(name==WINDOWS || name==ANDROID) {
                    require(name !in files) { "存在同名同步文件" }
                    files[name]=DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(1))
                }
            }
        }
        val peer=files[WINDOWS]?.let { read(c,it) }
        if(path!=p.string("sync_tree") || p.flag("private",false)) return
        val bytes=exchange(c,peer)
        if(path!=p.string("sync_tree") || p.flag("private",false)) return
        val target=files[ANDROID] ?: DocumentsContract.createDocument(resolver,
            DocumentsContract.buildDocumentUriUsingTree(tree,dir),"application/octet-stream",ANDROID)!!
        if(files[ANDROID]==null || !bytes.contentEquals(read(c,target))) {
            resolver.openOutputStream(target,"wt")!!.use { it.write(bytes) }
        }
        if(path!=p.string("sync_tree") || p.flag("private",false)) return
        p.set("sync_status","上次同步  "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date()))
    }

    fun schedule(context:Context) {
        val c=context.applicationContext
        val p=FuxiPrefs(c)
        val path=p.string("sync_tree")
        if(p.flag("private",false) || !gate.claim(path,android.os.SystemClock.elapsedRealtime())) return
        worker.launch {
            try {
                synchronized(ProfileSync) {
                    if(path==p.string("sync_tree")) sync(c)
                }
            } catch(_:Exception) {
                if(path==p.string("sync_tree")) p.set("sync_status","同步失败，请检查目录权限和文件后重试")
            } finally { gate.finish() }
        }
    }
}
