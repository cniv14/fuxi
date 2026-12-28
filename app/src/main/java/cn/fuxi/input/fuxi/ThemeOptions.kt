package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.Color
import org.json.JSONObject

internal data class ThemeOption(val id:String,val label:String,val help:String,val type:String,
    val low:Int,val high:Int,val step:Int,val initial:Int,val choices:List<String>,val condition:String){
    fun valid(n:Int)=n in low..high && (n-low)%step==0
    fun value(c:Context,title:String)=InterfaceState.store(c).getInt("option/$title/$id",initial).takeIf(::valid) ?: initial
    fun save(c:Context,title:String,n:Int){
        require(valid(n))
        InterfaceState.store(c).edit().putInt("option/$title/$id",n).apply()
    }
    companion object {
        fun parse(m:JSONObject):List<ThemeOption>{
            if(!m.has("controls"))return emptyList()
            val rows=m.getJSONArray("controls")
            require(rows.length() in 1..16)
            val ids=mutableMapOf<String,String>()
            return List(rows.length()){ i ->
                val o=rows.getJSONObject(i)
                fun str(k:String)=if(o.has(k))o.get(k) as String else ""
                val id=str("id")
                val type=str("type")
                val condition=str("visibleIf")
                require(id.matches(Regex("[a-z][a-z0-9_]{0,23}")) && id !in ids)
                require(condition.isEmpty() || ids[condition]=="switch")
                require(type in listOf("switch","slider","enum","color"))
                val extra=when(type){
                    "slider"->listOf("min","max","step")
                    "switch"->emptyList()
                    else->listOf("choices")
                }
                val allowed=listOf("id","label","help","default","visibleIf","type")+extra
                require(o.keys().asSequence().all { it in allowed })
                val choices=if("choices" in extra){
                    val a=o.getJSONArray("choices")
                    require(a.length() in 2..16)
                    List(a.length()){ j -> (a.get(j) as String).also {
                        require(it.length in 1..24 && it.none(Char::isISOControl))
                        if(type=="color")require(it.matches(Regex("#[a-fA-F0-9]{6}")))
                    } }
                }else emptyList()
                val low=if(type=="slider")o.get("min") as Int else 0
                val high=if(type=="slider")o.get("max") as Int else maxOf(1,choices.lastIndex)
                val step=if(type=="slider")o.get("step") as Int else 1
                require(low in 0..9999 && high in low+1..10000 && step in 1..high-low && (high-low)%step==0)
                val option=ThemeOption(id,str("label"),str("help"),type,low,high,step,o.get("default") as Int,choices,condition)
                require(option.valid(option.initial) && option.label.length in 1..32 && option.help.length<=100)
                require((option.label+option.help).none(Char::isISOControl))
                when(id){
                    "enabled"->require(type=="switch")
                    "duration"->require(type=="slider" && low>=100 && high<=900)
                    "tint"->require(type=="color")
                    "motion"->require(type=="enum" && choices.size==2)
                }
                ids[id]=type
                option
            }
        }
    }
}

internal data class ThemeMotion(val fly:Boolean,val duration:Int,val tint:Int?)
internal fun ResourcePack.settings(c:Context)=JSONObject().also { out ->
    for(o in controls){
        val v=o.value(c,title)
        out.put(o.id,o.choices.getOrNull(v) ?: v)
    }
}
internal fun ResourcePack.motion(c:Context):ThemeMotion? {
    val v=settings(c)
    if(effect==null || v.optInt("enabled",1)==0)return null
    val mode=controls.find { it.id=="motion" }?.value(c,title)
    return ThemeMotion(if(mode==null)effect=="rise" else mode==1,v.optInt("duration",335),
        if(v.has("tint"))Color.parseColor(v.getString("tint")) else null)
}
