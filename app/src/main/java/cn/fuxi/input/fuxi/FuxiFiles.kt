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
import kotlinx.coroutines.ensureActive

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
    private fun mapped(id:Int=R.raw.fuxi_pinyin) = resources.openRawResourceFd(id).use { fd ->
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
        FuxiEngine.Tables(bytes(R.raw.fuxi_wubi86),mapped(),mapped(R.raw.fuxi_natural),bytes(R.raw.fuxi_english),root.path)
    }

    fun modes(): List<Mode> {
        val builtins = listOf(Scheme.Pinyin,Scheme.Natural,Scheme.Wubi,Scheme.English).map { Mode(it.name,it.label,it) }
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

    fun install(uri: Uri): List<String> {
        val root = File(home, UUID.randomUUID().toString())
        val source = File(root,"source").apply { mkdirs() }
        File(root,"user").mkdirs()
        try {
            val pack = SchemeFiles(source)
            val filename=name(uri)
            require(filename.endsWith(".zip",true)) { "请选择 Rime 方案 ZIP 压缩包" }
            resolver.openInputStream(uri)!!.use { pack.add(filename,it) }
            val ids = pack.prepare()
            context.assets.list("rime")!!.forEach { asset("rime",it,source) }
            ids.keys.forEach { NativeRime.run(root.path,it,"",true) }
            val temp = File(root,"tmp")
            temp.writeText(JSONObject(ids).toString())
            check(temp.renameTo(File(root,"ready.json")))
            return ids.keys.map { root.name+"/"+it }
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
            Scheme.Pinyin,Scheme.Natural -> {
                val data = mapped().order(ByteOrder.LITTLE_ENDIAN)
                val natural=if(mode.scheme==Scheme.Natural) mapped(R.raw.fuxi_natural).order(ByteOrder.LITTLE_ENDIAN) else null
                val count = (natural ?: data).getInt(4)
                val pool = 8+data.getInt(4)*12
                val buf = ByteArray(65536+256)
                out.buffered().use { stream ->
                    for (i in 0 until count) {
                        val at = 8+12*(natural?.getInt(12+i*8) ?: i)
                        val n = data.get(at+8).toInt() and 255
                        val m = data.getShort(at+10).toInt() and 65535
                        data.position(pool + data.getInt(at))
                        data.get(buf,0,n+m)
                        if(natural==null) stream.write(buf,0,n)
                        else {
                            val start=8+8*count+natural.getInt(8+i*8)
                            val end=if(i+1==count) natural.limit() else 8+8*count+natural.getInt(16+i*8)
                            for(j in start until end) stream.write(natural.get(j).toInt())
                        }
                        stream.write(9)
                        stream.write(buf,n,m)
                        stream.write(10)
                    }
                }
            }
            else -> error("请选择一个词库")
        }
    }

    suspend fun lookup(code:String,selected:List<Mode>,p:FuxiPrefs):Choices {
        val builtins=selected.mapNotNull { it.scheme }
        val mask=builtins.sumOf { it.bit }
        val groups=mutableListOf<Choices>()
        if(p.student) {
            System.loadLibrary("fuxi")
            loadModel(p.modelId)
        }
        if(mask!=0) {
            prepare()
            groups.add(FuxiEngine.lookup(code,builtins.singleOrNull() ?: Scheme.Mixed,
                p.student,mask,p.number("english_case",4),p.flag("gpu",false)))
        }
        for(m in selected) if(m.root!=null) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val custom=NativeRime.lookup(m.root.path,m.id,code)
            if(custom.words.isNotEmpty()) {
                val mapped=custom.words.map { it.copy(scheme=m.key) }
                groups.add(Choices(listOf(mapped.first()),mapped))
            }
        }
        return if(selected.any { it.root!=null })
            FuxiEngine.rankSources(code,groups,p.student,p.flag("gpu",false))
        else mergeChoices(code,groups)
    }

    val models get() = File(context.filesDir,"models")
    fun loadModel(id: String) = FuxiEngine.model(id) {
        if (id=="builtin") resources.openRawResource(R.raw.fuxi_student).use { it.readBytes() }
        else File(models,id).readBytes()
    }
}

internal fun List<Mode>.caption():String = when {
    size==1 -> first().label
    size==3 && all { it.scheme in listOf(Scheme.Wubi,Scheme.English,Scheme.Pinyin) } -> "全拼五笔"
    size==2 -> joinToString(" · ") { if(it.scheme==Scheme.Pinyin) "全拼" else if(it.scheme==Scheme.Natural) "双拼" else it.label }
    else -> "混输 · $size 项"
}

internal fun List<Mode>.namespace(p:FuxiPrefs):String {
    val mask=sumOf { it.scheme?.bit ?: 0 }
    val english=p.number("english_case",4)
    if(size==1) return first().key + if(first().scheme==Scheme.English) "-$english" else ""
    return "Mixed$mask-$english"+filter { it.scheme==null }.joinToString("") { "|"+it.key }
}

internal fun Mode.encoder(englishCase:Int)=when(scheme) {
    Scheme.Wubi -> "wubi86"
    Scheme.Pinyin -> "pinyin"
    Scheme.Natural -> "natural"
    Scheme.English -> "english-$englishCase"
    else -> key
}
