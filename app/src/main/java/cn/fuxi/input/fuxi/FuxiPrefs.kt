package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface

internal val Context.systemNight get()=resources.configuration.uiMode and
    android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES

internal class FuxiPrefs(internal val context: Context) {
    companion object {
        val palettes:List<List<String>> by lazy { BundledData.palettes() }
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
    // Resolve missing settings at read time. Never persist inherited preferences over user edits.
    private fun fallback(key:String):Any?=if(ThemeParts.hasDefault(key))ResourcePacks.defaults(context).styles[key] else null
    fun flag(key: String, default: Boolean = true) = store.getBoolean(ThemeParts.key(context,key), fallback(key) as? Boolean ?: default)
    fun number(key: String, default: Int) = store.getInt(ThemeParts.key(context,key), fallback(key) as? Int ?: default)
    fun string(key: String, default: String = "") = store.getString(ThemeParts.key(context,key), fallback(key) as? String ?: default) ?: default
    fun clearTheme(vararg names:String){
        val edit=store.edit()
        names.forEach { edit.remove(ThemeParts.key(context,it)) }
        edit.apply()
    }
    fun set(key: String, value: Any) {
        with(store.edit()) {
            when (value) {
                is Boolean -> putBoolean(ThemeParts.key(context,key), value)
                is Int -> putInt(ThemeParts.key(context,key), value)
                is String -> putString(ThemeParts.key(context,key), value)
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
    fun simpleColor(i:Int):Int {
        val dark=minimalDark
        InterfaceState.overlay(overlay,when(i){5->3;6->0;7->2;else->i},dark)?.let { return it }
        ResourcePacks.defaults(context).simple?.let { return (if(dark)it.night else it.day)[i.coerceIn(0,7)] }
        return emergencyColor(i,dark)
    }
    private fun emergencyColor(i:Int,dark:Boolean)=if(dark) when(i) {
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
    fun tone(i:Int,dark:Boolean):Int{
        InterfaceState.overlay(overlay,i,dark)?.let { return it }
        val classic=ResourcePacks.fallbackPalette(context)
        return if(dark)number(nightKeys[i],classic?.night?.get(i) ?: nightDefaults[i])
            else number(dayKeys[i],classic?.day?.get(i) ?: dayDefaults[i])
    }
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
    val legacyRank get()=student && !localLang && modelId.endsWith(".bin") &&
        java.io.File(modelId).name==modelId && java.io.File(context.filesDir,"models/$modelId").isFile
    val localLang get()=string("predict_mode") in listOf("offline","offline_auto")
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
