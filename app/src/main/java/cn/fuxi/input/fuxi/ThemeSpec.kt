package cn.fuxi.input.fuxi

import org.json.JSONArray
import org.json.JSONObject

internal data class ThemeSpec(val colors:List<Int>,val depth:Int) {
    init { require(colors.size==9 && depth in 0..100) { "请选择含九个色值的配色，渐变强度为 0 至 100。" } }
    fun encode()=JSONObject().put("format","fuxi.v1").put("gradient",depth)
        .put("colors",JSONArray(colors.map(::hex))).toString(2)
    companion object {
        fun hex(color:Int)="#%06X".format(color and 0xffffff)
        fun parse(raw:String):Int {
            val code=raw.trim().removePrefix("#")
            require(code.matches(Regex("[A-Fa-f0-9]{6}"))) { "颜色请使用 #RRGGBB 格式" }
            return code.toInt(16) or 0xff000000.toInt()
        }
        fun decode(raw:String):ThemeSpec {
            val text=raw.removePrefix("\uFEFF").trim()
            val obj=if(text.startsWith("{")) JSONObject(text) else null
            val list=when {
                obj!=null -> obj.getJSONArray("colors")
                text.startsWith("[") -> JSONArray(text)
                else -> JSONArray(text.split(Regex("[,，\\s]+")))
            }
            require(list.length()==9) { "需要九个颜色值，请参照导出的配色文件。" }
            return ThemeSpec(List(9) { parse(list.getString(it)) },obj?.optInt("gradient",65) ?: 65)
        }
    }
}
