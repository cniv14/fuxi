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

internal data class Mode(val key: String, val label: String, val scheme: Scheme? = null, val root: File? = null,
                         val short:String=shortLabel(scheme,label)) {
    val id get() = key.substringAfter('/')
}

internal class FuxiFiles(private val context: Context) {
    private val home = File(context.filesDir,"rime")
    private val resources = context.resources
    private val resolver = context.contentResolver
    private fun asset(folder: String, name: String, dir: File) {
        val dest = File(dir,name)
        if (!dest.exists()) BundledData.asset(context,"$folder/$name").use { stream ->
            dest.outputStream().use { stream.copyTo(it) }
        }
    }
    private fun mapped(id:Int=R.raw.fuxi_pinyin):java.nio.ByteBuffer = synchronized(indexLock) {
        val file=BundledData.file(context,id)
        file.inputStream().channel.use { it.map(FileChannel.MapMode.READ_ONLY,0,it.size()) }
    }
    private companion object { val indexLock=Any() }
    private val reverse=mutableMapOf<Scheme,ReverseCodes>()
    @Synchronized fun reverse(text:String,scheme:Scheme):String? {
        fun read(id:Int)=BundledData.raw(context,id).bufferedReader().use { it.readText() }
        val index=reverse.getOrPut(scheme) {
            when(scheme) {
                Scheme.Wubi -> ReverseCodes(read(R.raw.fuxi_wubi86)+"\n"+read(R.raw.extra_wubi))
                Scheme.Natural -> ReverseCodes(read(R.raw.extra_natural),mapped(),mapped(R.raw.fuxi_natural))
                Scheme.Pinyin -> ReverseCodes(read(R.raw.extra_pinyin),mapped())
                else -> return null
            }
        }
        return index.find(text)
    }
    suspend fun prepare() = FuxiEngine.prepare {
        val root = File(context.filesDir,"builtin_2")
        val source = File(root,"source").apply { mkdirs() }
        File(root,"user").mkdirs()
        BundledData.names(context,"builtin").forEach { asset("builtin",it,source) }
        fun bytes(id: Int) = BundledData.raw(context,id).use { it.readBytes() }
        FuxiEngine.Tables(bytes(R.raw.fuxi_wubi86)+bytes(R.raw.extra_wubi),mapped(),mapped(R.raw.fuxi_natural),
            bytes(R.raw.fuxi_english),root.path,bytes(R.raw.extra_pinyin),bytes(R.raw.extra_natural))
    }

    private val trust get()=context.getSharedPreferences("local_lua_trust",Context.MODE_PRIVATE)
    private fun scriptDigest(mode:Mode):String?{
        val root=mode.root ?: return null
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        val files=root.walkTopDown().filter { it.isFile && it.extension=="lua" }.sortedBy { it.path }.toList()
        if(files.isEmpty())return null
        val buf=ByteArray(32768)
        for(file in files){
            digest.update((file.relativeTo(root).path+"\u0000"+file.length()+"\u0000").encodeToByteArray())
            file.inputStream().use { input->
                while(true){val n=input.read(buf);if(n<0)break;digest.update(buf,0,n)}
            }
        }
        return android.util.Base64.encodeToString(digest.digest(),android.util.Base64.NO_WRAP)
    }
    fun allowLua(mode:Mode,allow:Boolean){
        val token=if(allow)requireNotNull(scriptDigest(mode)){"方案中没有 Lua 脚本"} else null
        trust.edit().putString(mode.key,token).apply()
    }
    fun luaEnabled(mode:Mode)=trust.contains(mode.key)
    fun trustedLua(mode:Mode)=luaEnabled(mode) && scriptDigest(mode)?.let { it==trust.getString(mode.key,null) }==true

    fun native(mode:Mode):Pair<File,String> {
        if(mode.root!=null) return mode.root to mode.id
        val scheme=requireNotNull(mode.scheme)
        val root=NativeTables.prepare(File(context.filesDir,"native_rime"),scheme,
            { BundledData.asset(context,"native/natural.txt").bufferedReader().use { it.readText() } },
            { mapped() },
            { if(scheme==Scheme.English) listOf(BundledData.raw(context,R.raw.fuxi_english))
              else listOf(BundledData.raw(context,R.raw.fuxi_wubi86),BundledData.raw(context,R.raw.extra_wubi)) })
        return root to NativeTables.id(scheme)
    }

    /** Close the active native session and deploy the checked schemas again from local sources. */
    suspend fun reload(selected:List<Mode>):List<Mode> {
        NativeRime.run("","","",false)
        FuxiEngine.release()
        if(FuxiPrefs(context).pure) {
            val m=selected.single()
            val (root,id)=native(m)
            NativeRime.deploy(root,id)
            return emptyList()
        }
        val failures=mutableListOf<Mode>()
        val builtins=selected.filter { it.scheme!=null }
        if(builtins.isNotEmpty()) try {
            val root=File(context.filesDir,"builtin_2")
            val source=File(root,"source").apply { mkdirs() }
            for(name in BundledData.names(context,"builtin").orEmpty()) {
                val file=File(source,name)
                val bundled=BundledData.asset(context,"builtin/$name").use { it.readBytes() }
                if(!file.exists() || !file.readBytes().contentEquals(bundled)) file.writeBytes(bundled)
            }
            prepare()
            NativeRime.deploy(root,"fuxi")
        } catch(e:kotlinx.coroutines.CancellationException) { throw e }
          catch(_:Exception) { failures.addAll(builtins) }
        for(mode in selected) if(mode.root!=null) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            try { NativeRime.deploy(mode.root,mode.id) }
            catch(_:IllegalStateException) { failures.add(mode) }
        }
        return failures
    }

    fun modes(): List<Mode> {
        val builtins = listOf(Scheme.Pinyin,Scheme.Natural,Scheme.Wubi,Scheme.English).map { Mode(it.name,it.label,it) }
        val imported=SchemeUpdate.packages(home).flatMap { folder ->
            val meta = File(folder,"ready.json")
            if (!meta.isFile) return@flatMap emptyList()
            val json=try { JSONObject(meta.readText()) }
                catch(_:org.json.JSONException) { return@flatMap emptyList() }
                catch(_:IOException) { return@flatMap emptyList() }
            json.keys().asSequence().map { Mode(folder.name+"/"+it,json.getString(it),root=folder) }.toList()
        }
        val prefs=FuxiPrefs(context)
        return (builtins+imported).filterNot { prefs.flag("hidden/"+it.key,false) }.map {
            it.copy(label=prefs.string("label/"+it.key,it.label),short=prefs.string("short/"+it.key,it.short))
        }
    }

    fun name(uri: Uri) = resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: error("无法读取文件名")

    fun session(token:String)=File(context.cacheDir,"import-"+UUID.fromString(token))

    fun unpack(token:String,uri:Uri,extra:Boolean):Map<String,String> {
        val stage=session(token)
        val target=File(stage,if(extra) "extra-"+UUID.randomUUID() else "primary")
        if(extra) require(File(stage,"primary").isDirectory) { "导入已过期，请重新选择主 ZIP" }
        check(target.mkdirs())
        try {
            val pack=SchemeFiles(target)
            val filename=name(uri)
            require(filename.endsWith(".zip",true)) { "请选择 Rime 方案 ZIP 压缩包" }
            resolver.openInputStream(uri)!!.use { pack.add(filename,it) }
            val ids=pack.prepare(extra)
            if(!extra) {
                val defaults=File(stage,"defaults").apply { mkdirs() }
                BundledData.names(context,"rime").forEach { asset("rime",it,defaults) }
            }
            return ids
        } catch(e:Throwable) {
            target.deleteRecursively()
            throw e
        }
    }

    fun install(token:String,selected:List<String>):Set<String> {
        val stage=session(token)
        val primary=File(stage,"primary")
        require(primary.isDirectory) { "导入已过期，请重新选择主 ZIP" }
        val sources=buildList {
            add(primary)
            addAll(stage.listFiles().orEmpty().filter { it.name.startsWith("extra-") }.sortedByDescending { it.lastModified() })
            addAll(SchemeUpdate.packages(home).filter { File(it,"ready.json").exists() }.map { File(it,"source") })
            add(File(stage,"defaults"))
        }
        val importer=SchemeImport(sources)
        val plan=importer.resolve(selected)
        if(plan.missing.isNotEmpty()) return plan.missing
        val root=File(home,UUID.randomUUID().toString())
        try {
            val ids=importer.install(plan,root,selected)
            val temp=File(root,"tmp")
            temp.writeText(JSONObject(ids).toString())
            check(temp.renameTo(File(root,"ready.json")))
            stage.deleteRecursively()
            return emptySet()
        } catch(e:Throwable) {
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
            Scheme.Wubi,Scheme.English -> BundledData.raw(context,
                if (mode.scheme==Scheme.Wubi) R.raw.fuxi_wubi86 else R.raw.fuxi_english
            ).use {
                it.copyTo(out)
                if(mode.scheme==Scheme.Wubi) BundledData.raw(context,R.raw.extra_wubi).use { more -> more.copyTo(out) }
            }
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
                    BundledData.raw(context,if(natural==null) R.raw.extra_pinyin else R.raw.extra_natural)
                        .bufferedReader().useLines { lines ->
                            for(line in lines) stream.write((line.split('\t',limit=3).take(2).joinToString("\t")+"\n").toByteArray())
                        }
                }
            }
            else -> error("请选择一个词库")
        }
    }

    suspend fun lookup(code:String,selected:List<Mode>,p:FuxiPrefs,keys:List<String> = emptyList(),capture:Long=0,rankModel:Boolean=p.legacyRank):Choices {
        val builtins=selected.mapNotNull { it.scheme }
        val mask=builtins.sumOf { it.bit }
        val groups=mutableListOf<Choices>()
        if(rankModel) {
            System.loadLibrary("fuxi")
            loadModel(p.modelId)
        }
        if(mask!=0) {
            prepare()
            groups.add(FuxiEngine.lookup(code,builtins.singleOrNull() ?: Scheme.Mixed,
                rankModel,mask,p.number("english_case",4),p.flag("gpu",false),keys,
                lattice=p.string("rank_mode")=="shared" && p.flag("shared_paths",false),capture=capture))
        }
        if(selected.none { it.root!=null }) return mergeChoices(code,groups)
        val spellings=keys.spellings(code,groups.firstOrNull())
        for(m in selected) if(m.root!=null) {
            val matches=mutableListOf<Choices>()
            for(spelling in spellings) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val custom=try { NativeRime.lookup(m.root.path,m.id,spelling) }
                catch(e:IllegalStateException) {
                    if(selected.size==1) throw e
                    break
                }
                if(custom.words.isNotEmpty()) {
                    val mapped=custom.words.map { it.copy(scheme=m.key) }
                    matches.add(Choices(listOf(mapped.first()),mapped))
                }
            }
            if(matches.isNotEmpty()) groups.add(mergeChoices(code,matches))
        }
        return FuxiEngine.rankSources(code,groups,rankModel,p.flag("gpu",false),keys)
    }

    private val continuations by lazy {
        val table=mutableMapOf<String,MutableList<Pair<String,Float>>>()
        val data=mapped().duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val count=data.getInt(4)
        val pool=8+12*count
        // Only common short dictionary words, never editor data.
        val best=java.util.PriorityQueue<Pair<String,Float>>(compareBy{it.second})
        for(i in 0 until count){
            val at=8+12*i
            if(data.get(at+9).toInt()!=0)continue
            val size=data.getShort(at+10).toInt() and 65535
            if(size !in 6..12)continue
            val score=data.getFloat(at+4)
            if(best.size>=24000 && score<=best.peek()!!.second)continue
            val start=pool+data.getInt(at)+(data.get(at+8).toInt() and 255)
            val word=String(ByteArray(size){data.get(start+it)},Charsets.UTF_8)
            if(word.length<2 || !word.all{it in '一'..'鿿'})continue
            best.add(word to score)
            if(best.size>24000)best.poll()
        }
        for((w,score) in best)for(i in 1 until w.length)
            table.getOrPut(w.take(i)){mutableListOf()}.add(w.drop(i) to score)
        table.mapValues{(_,rows)->rows.sortedByDescending{it.second}.map{it.first}.distinct().take(8)}
    }
    fun dictionaryNext(left:String)=(3 downTo 1).flatMap{continuations[left.takeLast(it)].orEmpty()}.distinct().take(8)
    val langDir get()=File(context.filesDir,"fuxilang")
    fun language(id:String):File? = if(id.endsWith(".fxlm") && File(id).name==id)
        File(langDir,id).takeIf { it.isFile && it.length() in 1L..100L*1024*1024 } else null
    val predictors get() = File(context.filesDir,"predictors")
    fun predictor(id:String):File? = if(id.endsWith(".bin") && File(id).name==id)
        File(predictors,id).takeIf { it.isFile && it.length() in 1L..NextTransformer.MAX_BYTES.toLong() } else null
    val models get() = File(context.filesDir,"models")
    fun loadModel(id: String) = FuxiEngine.model(id) {
        require(File(id).name==id && id.endsWith(".bin"))
        File(models,id).readBytes()
    }
}

internal fun List<Mode>.caption():String = schemeCaption(map { it.scheme to it.label },map { it.short })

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
