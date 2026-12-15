package cn.fuxi.input.fuxi

import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class Scheme(val label: String) {
    Mixed("全拼五笔"), Wubi("五笔 86"), Pinyin("白霜全拼"), English("英文"), Natural("自然码双拼");
    val bit get() = if (this==Mixed) 0 else 1 shl (ordinal-1)
}

internal val defaultMask=Scheme.Pinyin.bit or Scheme.English.bit

internal data class Segment(val text: String, val code: String, val scheme: String)

internal data class Choices(val sentence: List<Segment>, val words: List<Segment>) {
    val text = sentence.joinToString("") { it.text }
}

internal object FuxiEngine {
    private val mutex = Mutex()
    private var ready = false
    @Volatile private var student: Student? = null
    @Volatile private var modelId = ""
    private external fun releaseGpu()
    @Synchronized fun release() {
        if(student!=null) releaseGpu()
        student = null
        modelId = ""
    }
    @Synchronized fun model(id: String, load: () -> ByteArray) {
        if (student == null || modelId != id) {
            student = Student(load())
            modelId = id
        }
    }
    // Retain the mapping for the lifetime of the native engine.
    private lateinit var frost: ByteBuffer
    private lateinit var natural: ByteBuffer

    private external fun initialize(wubi: ByteArray, pinyin: ByteBuffer, natural: ByteBuffer, english: ByteArray, root: String): Boolean
    private external fun decode(input: String, mode: Int, mask: Int, englishCase: Int): ByteArray?

    data class Tables(val wubi: ByteArray, val pinyin: ByteBuffer, val natural: ByteBuffer, val english: ByteArray, val root: String, val model: ByteArray? = null)

    suspend fun prepare(load: () -> Tables) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!ready) {
                System.loadLibrary("fuxi")
                val tables = load()
                frost = tables.pinyin
                natural = tables.natural
                tables.model?.let { student = Student(it) }
                ready = initialize(tables.wubi, frost, natural, tables.english, tables.root)
                check(ready)
            }
        }
    }

    fun lookup(code: String, scheme: Scheme, rerank: Boolean, mask: Int = 7, englishCase: Int = 4, gpu:Boolean=false): Choices {
        val literal = Segment(code, code, "raw")
        val fallback = Choices(listOf(literal), listOf(literal))
        if (!ready || code.isEmpty()) return fallback
        val result = decode(code, scheme.ordinal, mask, englishCase) ?: return fallback
        return parse(code, result, if (rerank) student else null,gpu)
    }

    // External Rime translators expose rank but no comparable numeric decoder
    // score. Use a conservative rank prior and score complete paths only.
    fun rankSources(code:String,groups:List<Choices>,enabled:Boolean,gpu:Boolean):Choices {
        val merged=mergeChoices(code,groups)
        val model=student ?: return merged
        if(!enabled) return merged
        val paths=buildList {
            if(merged.sentence.none { it.scheme=="raw" } && merged.sentence.joinToString("") { it.code }==code)
                add(merged.sentence)
            for(word in merged.words) if(word.code==code && word.scheme!="raw") add(listOf(word))
        }.distinctBy { path -> path.joinToString("") { it.text } }.take(8)
        if(paths.size<2) return merged
        val scores=model.score(paths.mapIndexed { i,path -> path.scoreInput(i) },gpu)
        val order=paths.indices.sortedByDescending { scores[it] }.map { paths[it] }
        return Choices(order.first(),(order.map { it.first() }+merged.words).distinctBy { it.text to it.code })
    }

    fun focusWords(parts:List<Segment>,at:Int,candidates:List<Segment>,enabled:Boolean,gpu:Boolean):List<Segment> {
        val word=parts.getOrNull(at) ?: return emptyList()
        val words=(listOf(word)+candidates).filter { it.scheme!="raw" && it.code.isNotEmpty() &&
            word.code.startsWith(it.code) }.distinctBy { it.text to it.code }
        val model=student ?: return words
        if(!enabled || parts.size==1) return words
        val exact=words.filter { it.code==word.code }.take(8)
        if(exact.size<2) return words
        val scores=model.score(exact.mapIndexed { rank,candidate ->
            parts.mapIndexed { i,part -> if(i==at) candidate else part }.scoreInput(rank)
        },gpu)
        return exact.indices.sortedByDescending { scores[it] }.map { exact[it] }+words.filterNot { it in exact }
    }
    private fun List<Segment>.scoreInput(rank:Int) = PathScore(
        joinToString("") { it.text }, -0.55f*rank, size, count { it.scheme=="raw" },
        count { it.scheme=="english" },count { it.scheme=="wubi86" })

    internal fun parse(code: String, result: ByteArray, model: Student?,gpu:Boolean=false): Choices {
        val json = JSONObject(result.decodeToString())
        val menu = json.getJSONArray("menu")
        if (menu.length() == 0) {
            val literal = Segment(code, code, "raw")
            return Choices(listOf(literal), listOf(literal))
        }
        fun segment(obj: JSONObject) = Segment(
            obj.getString("text"), code.substring(obj.getInt("begin"), obj.getInt("end")),
            obj.getString("scheme")
        )
        fun parts(path: JSONObject): List<Segment> {
            val a = path.getJSONArray("segments")
            return List(a.length()) { segment(a.getJSONObject(it)) }
        }
        var sentence = parts(menu.getJSONObject(0))
        val paths = json.getJSONArray("sentences")
        var ranked = emptyList<List<Segment>>()
        if (model != null && paths.length() >= 2) {
            val options = List(minOf(8, paths.length())) { parts(paths.getJSONObject(it)) }
            val scores = model.score(options.mapIndexed { i, path ->
                PathScore(path.joinToString("") { it.text }, paths.getJSONObject(i).getDouble("score").toFloat(),
                    path.size, path.count { it.scheme == "raw" }, path.count { it.scheme == "english" },
                    path.count { it.scheme == "wubi86" })
            },gpu)
            ranked = options.indices.sortedByDescending { scores[it] }.map { options[it] }
            sentence = ranked.first()
        }
        val words = List(menu.length()) {
            segment(menu.getJSONObject(it).getJSONArray("segments").getJSONObject(0))
        }
        return Choices(sentence, (ranked.map { it.first() } + words).distinctBy { it.text to it.code })
    }
}

/** Interleave by source and preserve each source's order. Prefer a complete conversion. */
internal fun mergeChoices(code:String,groups:List<Choices>):Choices {
    val raw=Segment(code,code,"raw")
    if(groups.isEmpty()) return Choices(listOf(raw),emptyList())
    if(groups.size==1) return groups.first()
    val ordered=groups.sortedByDescending { result ->
        result.sentence.sumOf { if(it.scheme=="raw") 0 else it.code.length }
    }
    val interleaved=buildList {
        for(i in 0 until ordered.maxOf { it.words.size })
            for(group in ordered) group.words.getOrNull(i)?.let { add(it) }
    }
    return Choices(ordered.first().sentence,interleaved.distinctBy { it.text to it.code })
}

/** A full replacement keeps the following words. A shorter match re-decodes the remaining code. */
internal data class Revision(val confirmed:List<Segment>,val pending:String,val keep:List<Segment>)
internal fun revise(parts:List<Segment>,raw:String,index:Int,word:Segment):Revision? {
    val target=parts.getOrNull(index) ?: return null
    if(word.code.isEmpty() || !target.code.startsWith(word.code)) return null
    val confirmed=parts.take(index)+word
    val prefix=confirmed.joinToString("") { it.code }
    if(!raw.startsWith(prefix)) return null
    val remaining=raw.drop(prefix.length)
    val keep=if(target.code==word.code) parts.drop(index+1) else emptyList()
    return Revision(confirmed,remaining,keep)
}

internal fun schemeCaption(names:List<Pair<Scheme?,String>>,shortNames:List<String> = emptyList()):String {
    if(names.size==1) return names.first().second
    return names.indices.sortedBy { when(names[it].first) {
        Scheme.Wubi -> 0
        Scheme.Pinyin -> 1
        Scheme.Natural -> 2
        Scheme.English -> 3
        else -> 4
    } }.joinToString("&") { index ->
        val (scheme,name)=names[index]
        shortNames.getOrNull(index) ?: shortLabel(scheme,name)
    }
}

internal fun shortLabel(scheme:Scheme?,name:String)=when(scheme) {
    Scheme.Wubi -> "五笔"
    Scheme.Pinyin -> "拼音"
    Scheme.Natural -> "双拼"
    Scheme.English -> "英语"
    else -> name.take(name.offsetByCodePoints(0,minOf(2,name.codePointCount(0,name.length))))
}
