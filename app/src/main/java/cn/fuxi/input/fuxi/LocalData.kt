package cn.fuxi.input.fuxi

import org.json.JSONArray
import org.json.JSONObject

internal data class ClipEntry(val text:String,val pinned:Boolean)

internal data class ClipHistory(val items:List<ClipEntry> = emptyList()) {
    fun add(text:String,pin:Boolean=items.any { it.text==text && it.pinned }):ClipHistory {
        if(text.isBlank() || text.length>4096) return this
        val next=(listOf(ClipEntry(text,pin))+items.filterNot { it.text==text }).sortedByDescending { it.pinned }
        return ClipHistory(next.take(30))
    }
    fun remove(text:String)=ClipHistory(items.filterNot { it.text==text })
    fun encode()=JSONArray().apply {
        items.forEach { put(JSONObject().put("text",it.text).put("pin",it.pinned)) }
    }.toString()
    companion object {
        fun read(value:String):ClipHistory = try {
            val saved=JSONArray(value)
            ClipHistory(List(saved.length()) { i ->
                val item=saved.getJSONObject(i)
                ClipEntry(item.getString("text"),item.optBoolean("pin"))
            })
        } catch(_:org.json.JSONException) { ClipHistory() }
    }
}

/** A successful commit, with its local decoder result. No editor context or clipboard. */
internal data class TypingEntry(val time:Long,val source:String,val mode:TypingMode,val scheme:String,
    val result:String,val code:String="",val parts:List<Segment> = emptyList(),val candidates:List<Segment> = emptyList(),
    val elapsed:Long=0,val decodeMs:Long=0,val edits:Int=0,val grouped:Boolean=false) {
    fun line():String {
        fun segments(values:List<Segment>)=JSONArray().apply {
            for(v in values) put(JSONObject().put("text",v.text).put("code",v.code).put("scheme",v.scheme))
        }
        return JSONObject().put("time_ms",time).put("source",source).put("scheme",scheme)
            .put("input",code).put("committed",result).put("parts",segments(parts))
            .put("candidates",segments(candidates.take(12))).put("chosen",parts.lastOrNull()?.let { candidates.indexOf(it) } ?: -1)
            .put("elapsed_ms",elapsed).put("decode_ms",decodeMs).put("backspaces",edits)
            .put("multi_letter",grouped).put("wide",mode.wide).put("chinese_symbols",mode.chinese).toString()
    }
}

/** One counter per visible slot, separated by keyboard page and layout. */
internal data class KeyUsage(val kind:String,val slot:String)

internal fun KeyPage.usageKind(page:KeyboardPage):String {
    val fingerprint=rows.joinToString("\n") { row -> row.keys.joinToString("|") { "${it.main.length}:${it.main}" } }
    val bytes=java.security.MessageDigest.getInstance("SHA-256").digest(fingerprint.toByteArray())
    return "key/${page.name}/"+bytes.take(12).joinToString("") { "%02x".format(it) }
}

internal fun Position.slotId()="$row/$column"

internal fun heatLevel(count:Long,peak:Long):Int {
    if(count<=0 || peak<=0) return 0
    // A square root scale keeps infrequent keys visible even with a dominant space bar.
    return kotlin.math.ceil(kotlin.math.sqrt(count.toDouble()/peak)*6).toInt().coerceIn(1,6)
}
