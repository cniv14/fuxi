package cn.fuxi.input.fuxi

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import cn.fuxi.R
import java.io.*
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.UUID
import org.json.JSONObject

internal data class Mode(val key: String, val label: String, val scheme: Scheme? = null, val root: File? = null) {
    val id get() = key.substringAfter('/')
}

internal class FuxiFiles(private val context: Context) {
    private val home = File(context.filesDir,"rime")
    private val resources = context.resources
    private val resolver = context.contentResolver
    private fun asset(folder: String, name: String, dir: File) {
        val dest = File(dir,name)
        if (!dest.exists()) context.assets.open("$folder/$name").use { stream ->
            dest.outputStream().use { stream.copyTo(it) }
        }
    }
    private fun mapped() = resources.openRawResourceFd(R.raw.fuxi_pinyin).use { fd ->
        FileInputStream(fd.fileDescriptor).channel.use {
            it.map(FileChannel.MapMode.READ_ONLY,fd.startOffset,fd.length)
        }
    }
    suspend fun prepare() = FuxiEngine.prepare {
        val root = File(context.filesDir,"builtin_2")
        val source = File(root,"source").apply { mkdirs() }
        File(root,"user").mkdirs()
        context.assets.list("builtin")!!.forEach { asset("builtin",it,source) }
        fun bytes(id: Int) = resources.openRawResource(id).use { it.readBytes() }
        FuxiEngine.Tables(bytes(R.raw.fuxi_wubi86),mapped(),bytes(R.raw.fuxi_english),root.path)
    }

    fun modes(): List<Mode> {
        val builtins = Scheme.entries.map { Mode(it.name,it.label,it) }
        return builtins + home.listFiles().orEmpty().sortedBy { it.name }.flatMap { folder ->
            val meta = File(folder,"ready.json")
            if (!meta.isFile) return@flatMap emptyList()
            val json = JSONObject(meta.readText())
            json.keys().asSequence().map { Mode(folder.name+"/"+it,json.getString(it),root=folder) }.toList()
        }
    }

    fun name(uri: Uri) = resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: error("无法读取文件名")

    fun install(uris: List<Uri>): String {
        val root = File(home, UUID.randomUUID().toString())
        val source = File(root,"source").apply { mkdirs() }
        File(root,"user").mkdirs()
        try {
            val pack = SchemeFiles(source)
            for (uri in uris) resolver.openInputStream(uri)!!.use { pack.add(name(uri),it) }
            val ids = pack.prepare()
            context.assets.list("rime")!!.forEach { asset("rime",it,source) }
            ids.keys.forEach { NativeRime.run(root.path,it,"",true) }
            val temp = File(root,"tmp")
            temp.writeText(JSONObject(ids).toString())
            check(temp.renameTo(File(root,"ready.json")))
            return root.name+"/"+ids.keys.first()
        } catch (e: Throwable) {
            runCatching { NativeRime.run("","","",false) }
            root.deleteRecursively()
            throw e
        }
    }

    fun remove(mode: Mode) {
        val root = requireNotNull(mode.root)
        NativeRime.run("","","",false)
        check(root.deleteRecursively())
    }

    fun export(mode: Mode, out: OutputStream) {
        when(mode.scheme) {
            null -> SchemeFiles(File(mode.root!!,"source")).export(out)
            Scheme.Wubi,Scheme.English -> resources.openRawResource(
                if (mode.scheme==Scheme.Wubi) R.raw.fuxi_wubi86 else R.raw.fuxi_english
            ).use { it.copyTo(out) }
            Scheme.Pinyin -> {
                val data = mapped().order(ByteOrder.LITTLE_ENDIAN)
                val count = data.getInt(4)
                val pool = 8+count*12
                val buf = ByteArray(65536+256)
                out.buffered().use { stream ->
                    for (i in 0 until count) {
                        val at = 8+12*i
                        val n = data.get(at+8).toInt() and 255
                        val m = data.getShort(at+10).toInt() and 65535
                        data.position(pool + data.getInt(at))
                        data.get(buf,0,n+m)
                        stream.write(buf,0,n)
                        stream.write(9)
                        stream.write(buf,n,m)
                        stream.write(10)
                    }
                }
            }
            else -> error("请选择一个词库")
        }
    }

    val models get() = File(context.filesDir,"models")
    fun loadModel(id: String) = FuxiEngine.model(id) {
        if (id=="builtin") resources.openRawResource(R.raw.fuxi_student).use { it.readBytes() }
        else File(models,id).readBytes()
    }
}
