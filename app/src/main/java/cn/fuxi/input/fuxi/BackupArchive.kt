package cn.fuxi.input.fuxi

import java.io.*
import java.security.SecureRandom
import java.util.zip.*
import javax.crypto.*
import javax.crypto.spec.*

/** Portable backups are independent of Android's uninstall-scoped keystore.
 * Encrypt bounded chunks to avoid buffering a whole Rime dictionary on GCM decryption. */
internal object BackupArchive {
    private const val BLOCK=256*1024
    private const val LIMIT=2L*1024*1024*1024
    private val magic="FUXIBK01".toByteArray()
    private val folders=listOf("rime","native_rime","builtin_2","models","key_icons","backgrounds","skin_media","predictors")
    val records=listOf("settings","presets","profile","clipboard")
    fun salt()=ByteArray(16).also { SecureRandom().nextBytes(it) }
    fun key(password:String,salt:ByteArray):ByteArray {
        require(password.length>=8) { "备份密码至少 8 位" }
        // Hex gives older Android PBKDF2 providers an unambiguous ASCII password.
        val chars=password.toByteArray().joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }.toCharArray()
        val spec=PBEKeySpec(chars,salt,310000,256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded }
            finally { spec.clearPassword(); chars.fill('0') }
    }

    fun seal(zip:File,target:OutputStream,salt:ByteArray,key:ByteArray) {
        val out=DataOutputStream(target.buffered())
        val archiveId=BackupArchive.salt()
        out.write(magic); out.write(salt); out.write(archiveId)
        val block=ByteArray(BLOCK)
        var index=0
        zip.inputStream().use { input ->
            while(true) {
                val size=input.read(block).coerceAtLeast(0)
                val aes=Cipher.getInstance("AES/GCM/NoPadding")
                aes.init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"))
                check(aes.iv.size==12)
                aes.updateAAD(archiveId+index++.toString().toByteArray())
                out.writeInt(size)
                out.write(aes.iv)
                out.write(aes.doFinal(block,0,size))
                if(size==0) break
            }
        }
        out.flush()
    }

    fun open(source:InputStream,zip:File,password:String):Pair<ByteArray,ByteArray> {
        val input=DataInputStream(source.buffered())
        fun bytes(size:Int)=ByteArray(size).also { input.readFully(it) }
        require(bytes(8).contentEquals(magic)) { "无法识别备份版本" }
        val salt=bytes(16)
        val key=key(password,salt)
        val id=bytes(16)
        var total=0L
        var index=0
        zip.outputStream().use { out ->
            while(true) {
                val size=input.readInt()
                total+=size
                require(size in 0..BLOCK && total<=LIMIT && index<65536)
                val aes=Cipher.getInstance("AES/GCM/NoPadding")
                aes.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,bytes(12)))
                aes.updateAAD(id+index++.toString().toByteArray())
                val data=try { aes.doFinal(bytes(size+16)) }
                    catch(_:BadPaddingException) { error("备份密码不正确或文件损坏") }
                if(size==0) break
                out.write(data)
            }
            require(input.read()==-1)
        }
        return salt to key
    }

    // ExternalData always deletes stage. Keep originals outside its cleanup tree
    // until both databases commit, even if rollback itself runs out of space.
    fun recoveryFolder(stage:File)=File(requireNotNull(stage.parentFile),
        "restore-originals-"+java.util.UUID.randomUUID()).apply { check(mkdir()) }

    fun rollbackFolders(files:File,stage:File,old:File,moved:List<String>,failure:Throwable) {
        for(name in moved.asReversed()) {
            try {
                val root=File(files,name)
                val parked=File(stage,name)
                if(root.exists()) check(!parked.exists() && root.renameTo(parked))
                val previous=File(old,name)
                if(previous.exists()) check(previous.renameTo(root))
            } catch(e:Exception) {
                failure.addSuppressed(e)
            }
        }
        // Non-recursive: a failed move must never discard the only original.
        old.delete()
    }

    /** The caller rolls back moved folders if the surrounding database transaction fails. */
    fun installFolders(files:File,stage:File,old:File,moved:MutableList<String>) {
        for(name in folders) {
            val restored=File(stage,name)
            // Older archives omitted imported skins and custom predictors. Keep local files when absent.
            if((name=="predictors" || name=="skin_media") && !restored.isDirectory) continue
            val root=File(files,name)
            if(root.exists()) check(root.renameTo(File(old,name)))
            moved.add(name)
            if(restored.exists()) check(restored.renameTo(root))
        }
    }

    // BackupData parses these records as whole JSON objects, unlike streamed database rows.
    private val fullMetadata=setOf("settings","presets")
    private val configMetadata=fullMetadata+"config.json"
    private const val MAX_METADATA=16L*1024*1024
    fun checkMetadata(stage:File,config:Boolean=true) {
        for(name in if(config) configMetadata else fullMetadata) require(File(stage,name).length() in 2L..MAX_METADATA) { "配置文件大小异常：$name" }
    }

    private fun recordsFor(config:Boolean)=if(config) listOf("settings","presets","profile","config.json") else records
    fun pack(files:File,stage:File,zip:File,config:Boolean=false) {
        var total=0L
        var count=0
        checkMetadata(stage,config)
        val buffer=ByteArray(65536)
        ZipOutputStream(zip.outputStream().buffered()).use { out ->
            out.setLevel(1)
            fun entry(file:File,path:String) {
                val size=file.length()
                total+=size
                require(total<=LIMIT && ++count<=60000) { "备份超过 2 GiB 或文件过多" }
                val mtime=file.lastModified()
                out.putNextEntry(ZipEntry(path))
                var copied=0L
                file.inputStream().use { input ->
                    while(true) {
                        val n=input.read(buffer)
                        if(n<0) break
                        copied+=n
                        check(copied<=size) { "数据正在变化，请稍后重试" }
                        out.write(buffer,0,n)
                    }
                }
                out.closeEntry()
                check(size==copied && file.lastModified()==mtime) { "数据正在变化，请稍后重试" }
            }
            for(name in recordsFor(config)) entry(File(stage,name),name)
            if(config && File(stage,"clipboard").isFile)entry(File(stage,"clipboard"),"clipboard")
            for(name in folders) {
                val folder=File(files,name)
                if(!folder.exists()) continue
                require(folder.isDirectory) { "备份目录异常：$name" }
                for(file in folder.walkTopDown().onFail { _, error -> throw error }.onEnter { !it.name.startsWith('.') && it.canonicalFile==it.absoluteFile }) {
                    if(file.isFile && file.name!="LOCK" && file.canonicalFile==file.absoluteFile) {
                        val relative=file.relativeTo(files).invariantSeparatorsPath
                        if(config && (relative.startsWith("builtin_2/source/") || relative.contains("/user/build/"))) continue
                        require('\\' !in relative) { "文件名含反斜杠，无法恢复：$relative" }
                        entry(file,relative)
                    }
                }
            }
        }
        require(zip.length()<=LIMIT)
    }

    fun unpack(zip:File,stage:File,config:Boolean=false,cloud:Boolean=false) {
        val allowed=recordsFor(config)
        var total=0L
        val buf=ByteArray(65536)
        val crc=CRC32()
        ZipFile(zip).use { input ->
            require(input.size()<=60000)
            for(entry in input.entries()) {
                val name=entry.name
                require(name in allowed || (cloud && config && name=="clipboard") || '/' in name && name.substringBefore('/') in folders)
                require(name.split('/').none { it.isEmpty() || it=="." || it==".." } && '\\' !in name)
                val limit=if(name in configMetadata) MAX_METADATA else LIMIT
                require(entry.size in 0L..minOf(limit,LIMIT-total)) { "备份或配置文件大小异常" }
                crc.reset()
                val file=File(stage,name)
                require(file.canonicalPath.startsWith(stage.canonicalPath+File.separator) && !file.exists())
                file.parentFile!!.mkdirs()
                file.outputStream().use { output ->
                    input.getInputStream(entry).use { stream ->
                        var written=0L
                        while(true) {
                            val n=stream.read(buf)
                            if(n<0) break
                            total+=n
                            written+=n
                            require(total<=LIMIT && written<=entry.size) { "备份或配置文件过大" }
                            crc.update(buf,0,n)
                            output.write(buf,0,n)
                        }
                        // ZipFile streams do not consistently check stored entries.
                        require(written==entry.size && crc.value==entry.crc) { "备份文件损坏，未恢复" }
                    }
                }
            }
        }
        require(allowed.all { File(stage,it).isFile })
    }
}
