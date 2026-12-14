package cn.fuxi.input.fuxi

import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class Scheme(val label: String) {
    Mixed("全拼五笔"), Wubi("五笔 86"), Pinyin("全拼"), English("英文")
}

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

    private external fun initialize(wubi: ByteArray, pinyin: ByteBuffer, english: ByteArray, root: String): Boolean
    private external fun decode(input: String, mode: Int, mask: Int, englishCase: Int): ByteArray?

    data class Tables(val wubi: ByteArray, val pinyin: ByteBuffer, val english: ByteArray, val root: String, val model: ByteArray? = null)

    suspend fun prepare(load: () -> Tables) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!ready) {
                System.loadLibrary("fuxi")
                val tables = load()
                frost = tables.pinyin
                tables.model?.let { student = Student(it) }
                ready = initialize(tables.wubi, frost, tables.english, tables.root)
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
