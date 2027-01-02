package cn.fuxi.input.fuxi

import android.content.Context
import org.json.JSONObject

/** Only declarative appearance options may travel with a theme. No arbitrary preferences. */
internal object ThemeParts {
    private val wheelFlags=setOf("candidate_wheel","symbol_wheel","glass_wheel")
    private val wheelNumbers=mapOf("wheel_scale" to WheelSettings.scale,"wheel_dx" to WheelSettings.horizontal,
        "wheel_dy" to WheelSettings.vertical,"wheel_travel" to 20..100,"wheel_alpha" to 40..100,
        "wheel_gap" to 0..8,"wheel_line" to 0..4,"wheel_bg" to Int.MIN_VALUE..Int.MAX_VALUE,
        "wheel_fg" to Int.MIN_VALUE..Int.MAX_VALUE,"wheel_highlight" to Int.MIN_VALUE..Int.MAX_VALUE)
    private val wheelKeys=wheelFlags+wheelNumbers.keys+"word_wheel"
    private val flags=setOf("key_bare","key_border","key_bold","inverse_keys","liquid","glass_menu","glass_sentence","glass_code","glow")
    private val ranges=mapOf("height" to 180..340,"keyboard_top" to 0..40,"keyboard_bottom" to 0..60,
        "candidate_top" to 0..16,"candidate_bottom" to 0..16,"radius" to 0..40,"glass" to 15..85,
        "key_opacity" to 0..100,"gradient" to 0..100,"night/key_opacity" to 0..100,"night/gradient" to 0..100)
    private val styleKeys=flags+ranges.keys
    private val scoped=wheelKeys+styleKeys+setOf("key_layout","last_layout","scene","solid_id","scene_rate","water_depth","water_seconds","water_force","wall_file","wall_video","wall_fit","wall_shade","wall_live")
    fun hasDefault(name:String)=name in styleKeys || name in wheelKeys
    fun key(c:Context,name:String):String {
        if(name !in scoped)return name
        val owner=InterfaceState.owner(c) ?: if(c.getSharedPreferences("fuxi",0).getBoolean("minimal_keyboard",false))"minimal" else return name
        return "theme/$owner/$name"
    }
    fun wheel(c:Context):Boolean {
        if(c.getSharedPreferences("fuxi",0).getBoolean("minimal_keyboard",false))return false
        return wheelConfigured(c)
    }
    // Minimal mode hides wheels temporarily without removing the full-mode component.
    fun wheelConfigured(c:Context):Boolean {
        val id=InterfaceState.owner(c) ?: return !c.getSharedPreferences("fuxi",0).getBoolean("minimal_keyboard",false)
        return InterfaceState.store(c).getBoolean("wheel/$id",false)
    }
    fun parse(doc:JSONObject):Map<String,Any>{
        val values=mutableMapOf<String,Any>()
        for(section in listOf("wheel","appearance")){
            if(!doc.has(section))continue
            val obj=doc.getJSONObject(section)
            for(name in obj.keys()){
                require(name in (if(section=="wheel")wheelKeys else styleKeys)) { "未知主题选项 $name" }
                val value=obj.get(name)
                when {
                    name in flags || name in wheelFlags -> require(value is Boolean)
                    name=="word_wheel" -> require(value is String && (value.isEmpty() || value.split(",").all { word->WordAction.entries.any { it.name==word } }))
                    else -> require(value is Int && value in (ranges[name] ?: wheelNumbers.getValue(name)))
                }
                values[name]=value
            }
        }
        return values
    }
    fun load(c:Context,pack:ResourcePack,replace:Boolean=false){
        val prefs=c.getSharedPreferences("fuxi",0)
        val e=prefs.edit()
        val id=pack.title
        val store=InterfaceState.store(c)
        if(replace || !store.contains("wheel/$id"))store.edit().putBoolean("wheel/$id",pack.wheel).apply()
        val style=pack.appearance
        for(name in wheelKeys+styleKeys){
            val k="theme/$id/$name"
            if(!replace && prefs.contains(k))continue
            when(val value=style[name]){
                is Int->e.putInt(k,value)
                is Boolean->e.putBoolean(k,value)
                is String->e.putString(k,value)
                else->e.remove(k)
            }
        }
        if(replace)e.remove("theme/$id/key_layout")
        e.apply()
    }
    fun save(c:Context,doc:JSONObject){
        val prefs=c.getSharedPreferences("fuxi",0)
        val values=prefs.all
        fun section(keys:Set<String>)=JSONObject().apply {
            for(name in keys)values[key(c,name)]?.let { put(name,it) }
        }
        if(wheelConfigured(c))doc.put("wheel",section(wheelKeys)) else doc.remove("wheel")
        val style=section(styleKeys)
        if(style.length()>0)doc.put("appearance",style) else doc.remove("appearance")
    }
}
