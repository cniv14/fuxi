package cn.fuxi.input.fuxi

import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

internal const val MAX_CLIP_BYTES=64*1024

internal fun String.fitsClipboard()=length<=MAX_CLIP_BYTES && toByteArray().size<=MAX_CLIP_BYTES

// Selection belongs to one panel session; never persist the collected text.
internal class ClipSelection {
    private val values=linkedMapOf<String,Int>()
    private val separators=listOf("\n"," ","")
    private var separator=0
    val size get()=values.size
    val label get()=listOf("换行","空格","连写")[separator]
    // Count UTF-8 bytes once per selected entry. Separators are single-byte ASCII or empty.
    private fun fits(index:Int,extra:Int?=null):Boolean {
        val gaps=if(extra==null)(size-1).coerceAtLeast(0) else size
        return values.values.sum()+(extra ?: 0)+gaps*separators[index].length<=MAX_CLIP_BYTES
    }
    fun next():Boolean {
        val target=(separator+1)%separators.size
        if(!fits(target))return false
        separator=target
        return true
    }
    fun position(text:String)=values.keys.indexOf(text)+1
    fun clear() { values.clear() }
    fun toggle(text:String):Boolean {
        if(values.remove(text)!=null) return true
        if(values.size>=50 || text.length>MAX_CLIP_BYTES || text.isBlank()) return false
        val bytes=try { text.encodeToByteArray(throwOnInvalidSequence=true).size }
            catch(_:java.nio.charset.CharacterCodingException){ return false }
        if(!fits(separator,bytes))return false
        values[text]=bytes
        return true
    }
    fun joined()=values.keys.joinToString(separators[separator])
}

internal enum class ClipUpdate { Keep, Publish, Clear }

// Never clear a newer clip from another app. A matching mirror must not trigger another copy.
internal fun clipUpdate(top:String?,ours:Boolean,current:String?,stale:Boolean):ClipUpdate = when {
    stale && !ours -> ClipUpdate.Keep
    top==null -> if(ours) ClipUpdate.Clear else ClipUpdate.Keep
    ours && current==top -> ClipUpdate.Keep
    else -> ClipUpdate.Publish
}

internal data class ClipEntry(val text:String,val pinned:Boolean,val device:String="",val at:Long=0)
internal data class ClipOrigin(val device:String,val at:Long)
// Keep the existing UTF-16 budget without leaving an unpaired high surrogate.
internal fun String.clipPrefix(limit:Int):String {
    if(length<=limit) return this
    return substring(0,if(limit>0 && this[limit-1].isHighSurrogate() && this[limit].isLowSurrogate()) limit-1 else limit)
}

internal object ClipKinds {
    private val digits=Regex("[0-9]{4,8}")
    private val phone=Regex("""\+?[\d ()-]{5,30}""")
    val names=listOf("全部","验证码","链接","邮箱","号码","其他")
    private val otp=Regex("""(?i)(?:验证码|校验码|动态码|动态口令|认证码|安全码|verification code|passcode|\botp\b|\bcode\b)[^\d\n]{0,18}(\d{4,8})(?!\d)""")
    private val reverse=Regex("""(?i)(?<!\d)(\d{4,8})[^\d\n]{0,20}(?:验证码|校验码|verification code|passcode|\botp\b|\bcode\b)""")
    fun code(value:String):String? {
        // A longer number crossing the scan boundary must not become a short OTP.
        val prefix=value.take(512)
        val s=if(value.getOrNull(512)?.isDigit()==true && prefix.last().isDigit())
            prefix.dropLastWhile { it.isDigit() }.trim() else prefix.trim()
        return s.takeIf { value.length<=512 && it.matches(digits) }
            ?: (otp.find(s) ?: reverse.find(s))?.groupValues?.get(1)
    }
    fun kind(text:String)=when {
        code(text)!=null -> 1
        text.contains("https://",true)||text.contains("http://",true)||text.startsWith("www.",true) -> 2
        '@' in text && '.' in text -> 3
        text.length<=32 && text.trim().matches(phone) -> 4
        else -> 5
    }
}

internal data class ClipHistory(val items:List<ClipEntry> = emptyList()) {
    fun add(text:String,pin:Boolean=items.any { it.text==text && it.pinned },limit:Int=30):ClipHistory {
        if(text.isBlank() || !text.fitsClipboard()) return this
        val next=(listOf(ClipEntry(text,pin))+items.filterNot { it.text==text }).sortedByDescending { it.pinned }
        return ClipHistory(next.take(limit))
    }
    fun capture(texts:List<String>,limit:Int):ClipHistory {
        val incoming=texts.filter { it.isNotBlank() && it.fitsClipboard() }.distinct().take(limit)
        val pinned=items.filter { it.pinned }
        val others=(incoming.map { ClipEntry(it,false) }+items)
        return ClipHistory((pinned+others).distinctBy { it.text }.take(limit))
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

internal data class HeatPage(val title:String,val keys:KeyPage,val page:KeyboardPage) {
    val kind get()=keys.usageKind(page)
}

internal fun CustomLayout.heatPages():List<HeatPage> {
    val first=when(letters) {
        CustomLayout.default.letters -> "全键盘"
        CustomLayout.nine.letters -> "九宫格"
        else -> "自定义"
    }
    val other=if(letters==CustomLayout.nine.letters) CustomLayout.default.letters else CustomLayout.nine.letters
    return listOf(
        HeatPage(first,letters,KeyboardPage.Letters),
        HeatPage(if(other==CustomLayout.nine.letters) "九宫格" else "全键盘",other,KeyboardPage.Letters),
        HeatPage("数字",numbers,KeyboardPage.Numbers),
        HeatPage("编辑",edit,KeyboardPage.Edit),
        HeatPage("极简 26 键",CustomLayout.forInput("",true).letters,KeyboardPage.Letters),
        HeatPage("极简九宫格",CustomLayout.forInput("",true,true).letters,KeyboardPage.Letters)
    )
}

internal fun Position.slotId()="$row/$column"

/** Opaque sRGB colors shared by the keyboard and its legend. */
internal val heatScale = IntArray(256).apply {
    val stops = listOf(
        0 to 0x0000ff, 43 to 0x00ffff, 85 to 0x00ff00, 128 to 0xffff00,
        170 to 0xff8000, 213 to 0xff0000, 255 to 0x000000
    )
    stops.zipWithNext { (start, from), (end, to) ->
        for (level in start..end) {
            val fraction = (level - start).toDouble() / (end - start)
            fun channel(shift: Int): Int {
                val a = (from shr shift) and 255
                val b = (to shr shift) and 255
                return (a + fraction * (b - a)).roundToInt() shl shift
            }
            this[level] = 0xff000000.toInt() or channel(16) or channel(8) or channel(0)
        }
    }
}

internal fun heatLevel(count: Long, peak: Long): Int {
    if (count <= 0 || peak <= 0) return 0
    if (count >= peak) return heatScale.lastIndex
    // Keep low counts visible even with a dominant space bar. Only peak keys get black.
    return (sqrt(count.toDouble() / peak) * heatScale.lastIndex).roundToInt()
        .coerceIn(1, heatScale.lastIndex - 1)
}
