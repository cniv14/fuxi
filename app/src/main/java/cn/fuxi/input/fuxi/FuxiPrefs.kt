package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface

internal val Context.systemNight get()=resources.configuration.uiMode and
    android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES

internal class FuxiPrefs(internal val context: Context) {
    companion object {
        val palettes = listOf(
            "潮汐 152934 192f3b eff7fa 254955 60e1c7 efc486 72e4ce 9abdff a9bfca",
            "玉兰 fffdf7 fffefb 352d26 f8ead9 9b501b 8c491a 147262 4967a6 74665d",
            "松间 eff8f0 f7fcf7 162f2b d9ede1 08765d 80510d 126b58 33589d 546f66",
            "樱雪 fff6f8 fffafb 482a3b f9e0ea a82a60 944d16 ac3363 5650a6 846374",
            "暮紫 28253e 302d49 f9f5ff 494265 dac1ff ffce9d b8e7df aec5ff c2b9d7",
            "墨绿 1e1e20 262629 f5f5f5 345c56 6ec8aa f0b060 6edcb4 82aaff c6c6c6",
            "白瓷 f8f7f3 ffffff 233038 d9ece6 008064 92500b 00705b 2d53a3 526372",
            "靛蓝 181b2a 22263b f3f5fc 3b4974 91a6ee a0deca a2b9fa d0d8ec c6c6c6",
            "晴湾 d8ebf6 f7fcff 16314b c4e4fa 006497 865113 007059 6544ac 405575",
            "暮海 091729 162c45 e3f4ff 204862 5fdbed ffc586 76efd9 d2bdff a3bddb",
            "杏茶 f3e3d7 fffaf3 412c28 fbdcc6 a83d27 80510f 176a61 764490 715b55",
            "紫藤 1b152e 2d2545 f6efff 443568 d0b1ff fcc277 8aeadb f8acd8 c4b9db",
        ).map { it.split(" ") }
        val fonts = listOf("系统默认", "中黑", "细体", "衬线", "等宽")
        val colors = listOf("整句背景","候选背景","候选文字","选中底色","强调色","五笔","拼音","英文","原文")
        // Cache only built-in defaults and keys. User colors and night mode remain live.
        private val dayKeys=Array(colors.size) { "color$it" }
        private val nightKeys=Array(colors.size) { "night/color$it" }
        private fun defaults(index:Int)=IntArray(colors.size) { Color.parseColor("#"+palettes[index][it+1]) }
        private val dayDefaults by lazy { defaults(0) }
        private val nightDefaults by lazy { defaults(7) }
    }
    val store = context.getSharedPreferences("fuxi", Context.MODE_PRIVATE)
    val history by lazy { ClipboardStore.get(context) }
    val clipLimit get()=number("clip_limit",30).coerceIn(1,9999)
    var phrases:List<String>
        get()=ClipHistory.read(string("phrases","[]")).items.map { it.text }
        set(value) { set("phrases",ClipHistory(value.distinct().map { ClipEntry(it,false) }).encode()) }
    fun clipboardAvailable(allowedField:Boolean)=!flag("clip_protect") ||
        (allowedField && !flag("private",false))
    fun capture(texts:List<String>) {
        if(texts.isEmpty() || !clipboardAvailable(true)) return
        history.put(texts,fromSystem=true)
    }
    fun flag(key: String, default: Boolean = true) = store.getBoolean(key, default)
    fun number(key: String, default: Int) = store.getInt(key, default)
    fun string(key: String, default: String = "") = store.getString(key, default) ?: default
    fun set(key: String, value: Any) {
        with(store.edit()) {
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is String -> putString(key, value)
                else -> error("Unsupported preference")
            }
            apply()
        }
    }
    val wordWheel get()=string("word_wheel").split(",").mapNotNull { name ->
        WordAction.entries.firstOrNull { it.name==name }
    }.distinct().takeIf { it.size>=2 } ?: WordAction.entries
    val minimalDark get()=when(number("minimal_theme",0)) {
        1 -> false
        2 -> true
        else -> context.systemNight
    }
    private val overlay by lazy { InterfaceState.store(context) }
    fun simpleColor(i:Int):Int = InterfaceState.overlay(overlay,when(i){5->3;6->0;7->2;else->i},minimalDark) ?: if(minimalDark) when(i) {
        0 -> 0xff16191f.toInt()
        1 -> 0xff30353e.toInt()
        2 -> 0xfff2f5fa.toInt()
        3 -> 0xff242931.toInt()
        4 -> 0xff98c8ff.toInt()
        5 -> 0xff465873.toInt()
        6 -> 0xff0c0e12.toInt()
        else -> 0xffb7c1cf.toInt()
    } else when(i) {
        0 -> 0xffe5e8ed.toInt()
        1 -> Color.WHITE
        2 -> 0xff22272e.toInt()
        3 -> 0xffccd2db.toInt()
        4 -> 0xff2165b6.toInt()
        5 -> 0xffacbbcf.toInt()
        6 -> 0xffb4bac2.toInt()
        else -> 0xff596372.toInt()
    }
    val night get()=flag("auto_dark") && context.systemNight
    fun themeKey(key:String)=if(night) "night/$key" else key
    fun theme()=ThemeSpec(colors.indices.map(::color),number(themeKey("gradient"),65))
    fun setTheme(spec:ThemeSpec) {
        val editor=store.edit().putInt(themeKey("gradient"),spec.depth)
        spec.colors.forEachIndexed { i,value -> editor.putInt(themeKey("color$i"),value) }
        editor.apply()
    }
    fun palette(index: Int) {
        with(store.edit()) {
            colors.indices.forEach { putInt(themeKey("color$it"), Color.parseColor("#"+palettes[index][it+1])) }
            apply()
        }
    }
    fun tone(i:Int,dark:Boolean):Int=InterfaceState.overlay(overlay,i,dark) ?:
        if(dark)number(nightKeys[i],nightDefaults[i]) else number(dayKeys[i],dayDefaults[i])
    fun color(i:Int)=tone(i,night)
    fun font(key: String): Typeface = when (number(key, 0)) {
        1 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        2 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
        3 -> Typeface.SERIF
        4 -> Typeface.MONOSPACE
        else -> Typeface.DEFAULT
    }
    // The previous independent "full" flag could silently widen English forever.
    var typingMode:TypingMode
        get() = TypingMode(flag("wide_input",false),flag("chinese_punct",false))
        set(value) { store.edit().putBoolean("wide_input",value.wide)
            .putBoolean("chinese_punct",value.chinese).apply() }
    val pure get()=flag("pure_rime",false)
    val student get() = !pure && flag("model_enabled")
    val modelId get() = string("model", "builtin")

    fun chosen(modes:List<Mode>):List<Mode> {
        if(pure) return modes.filter { it.key==string("pure_id") }.ifEmpty { modes.take(1) }
        val legacy=string("active","Mixed")
        val checked=store.getStringSet("checked",null)
        return modes.filter { m ->
            checked?.contains(m.key) ?: if(legacy=="Mixed") {
                (m.scheme?.bit ?: 0) and number("mask",defaultMask)!=0
            } else m.key==legacy
        }.ifEmpty { fallback(modes) }
    }
    fun fallback(modes:List<Mode>)=modes.filter { ((it.scheme?.bit ?: 0) and defaultMask)!=0 }
        .ifEmpty { modes.take(1) }

    fun save(modes:List<Mode>) {
        require(modes.isNotEmpty())
        if(pure) { set("pure_id",modes.first().key); return }
        store.edit().putStringSet("checked",modes.map { it.key }.toSet()).apply()
    }
}
