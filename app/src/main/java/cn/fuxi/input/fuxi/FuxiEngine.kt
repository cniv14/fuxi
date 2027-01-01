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

internal data class GraphEdge(val begin:Int,val segment:Segment,val score:Double)

internal data class Choices(val sentence:List<Segment>,val words:List<Segment>,
    val paths:List<List<Segment>> = emptyList(),val alternatives:Set<Segment> = emptySet(),
    // Native scores are relative to the current graph only. Never compare across schemes.
    val tailScores:Map<List<Segment>,Double> = emptyMap(),val graph:List<GraphEdge> = emptyList()) {
    val text = sentence.joinToString("") { it.text }
}

internal object FuxiEngine {
    private val mutex = Mutex()
    private var ready = false
    @Volatile private var student: Student? = null
    private var modelRevision:Any? = null
    @Volatile private var modelId = ""
    private external fun releaseGpu()
    @Synchronized fun release() {
        OfflineLM.release()
        if(student!=null) releaseGpu()
        student = null
        modelId = ""
    }
    @Synchronized fun model(id: String, load: () -> ByteArray) {
        val revision = ModelFiles.ranking.revision
        if (student == null || modelId != id || modelRevision !== revision) {
            student = Student(load())
            modelId = id
            modelRevision = revision
        }
    }
    // Retain the mapping for the lifetime of the native engine.
    private lateinit var frost: ByteBuffer
    private lateinit var natural: ByteBuffer

    private external fun initialize(wubi: ByteArray, pinyin: ByteBuffer, natural: ByteBuffer, english: ByteArray, root: String, extraPinyin:ByteArray, extraNatural:ByteArray): Boolean
    private external fun probe(spellings:String,mask:Int):ByteArray?
    fun alternatives(spellings:List<String>,mask:Int,englishCase:Int=4):List<Segment> {
        if(!ready || spellings.isEmpty() || mask==0) return emptyList()
        val data=probe(spellings.joinToString(" "),mask) ?: return emptyList()
        val rows=org.json.JSONArray(data.decodeToString())
        return List(rows.length()) { i ->
            val row=rows.getJSONArray(i)
            val word=row.getString(0)
            val scheme=row.getString(2)
            val text=if(scheme!="english") word else when(englishCase) {
                0 -> word
                1 -> word.uppercase()
                3 -> word.lowercase().replaceFirstChar { it.uppercase() }
                else -> word.lowercase()
            }
            Segment(text,row.getString(1),scheme)
        }
    }
    private external fun decode(input: String, mode: Int, mask: Int, englishCase: Int,alternatives:String?,capture:Long): ByteArray?

    data class Tables(val wubi: ByteArray, val pinyin: ByteBuffer, val natural: ByteBuffer, val english: ByteArray, val root: String, val extraPinyin:ByteArray,val extraNatural:ByteArray,val model: ByteArray? = null)

    suspend fun prepare(load: () -> Tables) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!ready) {
                System.loadLibrary("fuxi")
                val tables = load()
                frost = tables.pinyin
                natural = tables.natural
                tables.model?.let { student = Student(it) }
                ready = initialize(tables.wubi, frost, natural, tables.english, tables.root,tables.extraPinyin,tables.extraNatural)
                check(ready)
            }
        }
    }

    fun lookup(code: String, scheme: Scheme, rerank: Boolean, mask: Int = 7, englishCase: Int = 4, gpu:Boolean=false,keys:List<String> = emptyList(),lattice:Boolean=false,capture:Long=0): Choices {
        val literal = Segment(code, code, "raw")
        val fallback = Choices(listOf(literal), listOf(literal))
        if (!ready || code.isEmpty()) return fallback
        val alternatives=keys.takeIf { it.size==code.length && it.any { group -> group.length>1 } }?.joinToString(" ")
        val result = decode(code, scheme.ordinal, mask, englishCase,alternatives,capture) ?: return fallback
        return parse(code, result, if (rerank) student else null,gpu,lattice)
    }

    // External Rime translators expose rank but no comparable numeric decoder
    // score. Use a conservative rank prior and score complete paths only.
    fun rankSources(code:String,groups:List<Choices>,enabled:Boolean,gpu:Boolean,keys:List<String> = emptyList()):Choices {
        fun complete(spelling:String)=spelling==code || spelling.length==code.length && keys.accepts(spelling)
        val merged=mergeChoices(code,groups)
        val model=student ?: return merged
        if(!enabled) return merged
        val paths=buildList {
            if(merged.sentence.none { it.scheme=="raw" } && complete(merged.sentence.joinToString("") { it.code }))
                add(merged.sentence)
            for(word in merged.words) if(complete(word.code) && word.scheme!="raw") add(listOf(word))
        }.distinctBy { path -> path.joinToString("") { it.text } }.take(8)
        if(paths.size<2) return merged
        val scores=model.score(paths.mapIndexed { i,path -> path.scoreInput(i) },gpu)
        val order=paths.indices.sortedByDescending { scores[it] }.map { paths[it] }
        return merged.copy(sentence=order.first(),words=(order.map { it.first() }+merged.words).distinctBy { it.text to it.code })
    }

    fun rankCorrections(prefix:List<Segment>,base:Choices,fixes:List<Segment>,gpu:Boolean):List<Segment>{
        val model=student ?: return fixes
        val pool=fixes.take(24)
        if(pool.size<2)return fixes
        val paths=listOf(prefix+base.sentence)+pool.map { prefix+it }
        val scores=model.score(paths.mapIndexed { i,path -> path.scoreInput(i) },gpu)
        return pool.indices.sortedByDescending { scores[it+1] }.map {pool[it]}+fixes.drop(pool.size)
    }
    fun personalize(code:String,base:Choices,priority:Priorities):Choices{
        val rank=student?.personal ?: return base
        val ordered=priority.order(rank.order(code,base.words))
        val best=ordered.firstOrNull() ?: return base
        // A correction still requires an explicit tap. Never silently change the typed code.
        val replace=base.sentence.size==1 && best.code==code && best !in base.alternatives &&
            best.scheme !in listOf("path","whole","raw")
        return base.copy(words=ordered,sentence=if(replace)listOf(best) else base.sentence)
    }

    fun focusWords(parts:List<Segment>,at:Int,candidates:List<Segment>,enabled:Boolean,gpu:Boolean,keys:List<String> = emptyList()):List<Segment> {
        val word=parts.getOrNull(at) ?: return emptyList()
        val words=(listOf(word)+candidates).filter { it.scheme!="raw" && it.code.isNotEmpty() &&
            (word.code.startsWith(it.code) || keys.accepts(it.code)) }.distinctBy { it.text to it.code }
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

    internal fun parse(code: String, result: ByteArray, model: Student?,gpu:Boolean=false,lattice:Boolean=false): Choices {
        val json = JSONObject(result.decodeToString())
        val menu = json.getJSONArray("menu")
        if (menu.length() == 0) {
            val literal = Segment(code, code, "raw")
            return Choices(listOf(literal), listOf(literal))
        }
        fun segment(obj:JSONObject):Segment {
            val literal=code.substring(obj.getInt("begin"),obj.getInt("end"))
            val resolved=obj.optString("hint").takeIf { it.length==literal.length } ?: literal
            return Segment(obj.getString("text"),resolved,obj.getString("scheme"))
        }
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
        val tails=json.optJSONArray("tails")
        val varied=if(tails==null) emptyList() else List(tails.length()) { parts(tails.getJSONObject(it)) }
        // Only current-query native paths witness edges. No guesses from menu labels.
        val edges=linkedSetOf<GraphEdge>()
        if(lattice && model!=null && code.length in 2..64){
            for(source in listOfNotNull(tails,paths))for(i in 0 until minOf(source.length(),10)){
                val a=source.getJSONObject(i).getJSONArray("segments")
                for(j in 0 until minOf(a.length(),8)){
                    if(edges.size>=48)break
                    val obj=a.getJSONObject(j)
                    val score=obj.optDouble("edgeScore")
                    if(!score.isFinite())continue
                    val part=segment(obj)
                    val at=obj.getInt("begin")
                    if(part.scheme in setOf("pinyin","natural","wubi86") && part.code.isNotEmpty() &&
                        code.startsWith(part.code,at))edges.add(GraphEdge(at,part,score))
                }
            }
        }
        return Choices(sentence,(ranked.map { it.first() } + words).distinctBy { it.text to it.code },varied,
            tailScores=varied.indices.mapNotNull { i ->
                tails!!.getJSONObject(i).optDouble("score").takeIf { it.isFinite() }?.let { varied[i] to it }
            }.toMap(),graph=edges.toList())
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
    return ordered.first().copy(words=interleaved.distinctBy { it.text to it.code },paths=groups.flatMap { it.paths },
        graph=emptyList(),tailScores=ordered.asReversed().flatMap { it.tailScores.toList() }.toMap())
}

/** A full replacement keeps the following words. A shorter match re-decodes the remaining code. */
internal data class Revision(val confirmed:List<Segment>,val pending:String,val keep:List<Segment>)
internal fun revise(parts:List<Segment>,raw:String,index:Int,word:Segment,keys:List<String> = emptyList()):Revision? {
    val target=parts.getOrNull(index) ?: return null
    if(word.code.isEmpty() || word.code.length>target.code.length && !keys.accepts(word.code)) return null
    val accepted=keys.accepts(word.code)
    if(!target.code.startsWith(word.code) && !accepted) return null
    val confirmed=parts.take(index)+word
    val prefix=confirmed.joinToString("") { it.code }
    if(!raw.startsWith(prefix) && !(accepted && raw.startsWith(prefix.dropLast(word.code.length)))) return null
    val remaining=raw.drop(prefix.length)
    var consumed=0
    var end=index
    while(end<parts.size && consumed<word.code.length) consumed+=parts[end++].code.length
    val keep=if(consumed==word.code.length) parts.drop(end) else emptyList()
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

internal fun List<String>.accepts(code:String):Boolean =
    code.isNotEmpty() && code.length<=size && code.indices.all { i ->
        this[i].contains(code[i],ignoreCase=true)
    }

// Try resolved spellings before bounded enumeration for external Rime schemas.
internal fun List<String>.spellings(primary:String,known:Choices?,limit:Int=64):List<String> {
    if(none { it.length>1 }) return listOf(primary)
    val seeds=linkedSetOf(primary)
    if(known!=null) {
        val options=listOf(known.sentence.joinToString("") { it.code })+known.words.map { it.code }
        for(option in options) if(option.length==size && accepts(option)) seeds.add(option)
    }
    var paths=listOf("")
    for(group in this) paths=paths.asSequence().flatMap { path ->
        group.asSequence().map { path+it }
    }.take(limit).toList()
    return (seeds+paths).take(limit)
}

/** Boundaries use the original key positions and never become part of committed text. */
internal fun splitRanges(length:Int,cuts:Set<Int>):List<IntRange> =
    (listOf(0)+cuts.filter { it in 1 until length }.sorted()+length).zipWithNext { a,b -> a until b }

internal fun lockPrefix(parts:List<Segment>,index:Int,raw:String):Pair<List<Segment>,String>? {
    if(index !in parts.indices) return null
    val accepted=parts.take(index+1)
    val code=accepted.joinToString("") { it.code }
    if(code.isEmpty() || !raw.startsWith(code)) return null
    return accepted to raw.drop(code.length)
}
