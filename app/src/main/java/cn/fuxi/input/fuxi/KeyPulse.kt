package cn.fuxi.input.fuxi

import kotlin.math.sin
import org.json.JSONObject

internal data class MotionRecipe(val name:String,val cycles:Int,val bounce:Int,val shine:String,val edge:Int,val drift:Int){
    fun pulse(t:Float):Float = if(t<=0f || t>=1f)0f else sin(t*cycles)*(1f-t)*(1f-t)*(bounce/100f)
}
internal data class TapRecipe(val name:String,val ms:Int,val strength:Int)
internal data class FeedbackSpec(val motions:List<MotionRecipe>?=null,val taps:List<TapRecipe>?=null){
    // Only typed, resource-free values can cross the inheritance boundary.
    fun inherit(base:FeedbackSpec)=FeedbackSpec(motions ?: base.motions,taps ?: base.taps)
    companion object {
        fun parse(doc:JSONObject):FeedbackSpec {
            if(!doc.has("feedback"))return FeedbackSpec()
            val f=doc.getJSONObject("feedback")
            fun JSONObject.fields(vararg names:String)=require(keys().asSequence().all { it in names })
            fun JSONObject.num(k:String,r:IntRange)=(get(k) as? Int)?.takeIf { it in r } ?: error("feedback.$k 超出范围")
            f.fields("version","motions","taps")
            f.num("version",1..1)
            require(f.length()>1)
            fun <T> rows(key:String,decode:(JSONObject,String)->T):List<T>?{
                if(!f.has(key))return null
                val a=f.getJSONArray(key)
                require(a.length()<=3)
                val seen=mutableSetOf<String>()
                return List(a.length()){ i ->
                    val row=a.getJSONObject(i)
                    val name=row.get("name") as String
                    require(name.matches(Regex("[一-鿿A-Za-z0-9_-]{1,8}")) && seen.add(name))
                    decode(row,name)
                }
            }
            return FeedbackSpec(rows("motions"){ r,n->
                r.fields("name","cycles","bounce","shine","edge","drift")
                val shine=r.get("shine") as String
                require(shine in listOf("sharp","soft","none"))
                MotionRecipe(n,r.num("cycles",0..20),r.num("bounce",0..120),shine,r.num("edge",0..200),r.num("drift",0..30))
            },rows("taps"){ r,n->
                r.fields("name","ms","strength")
                TapRecipe(n,r.num("ms",4..40),r.num("strength",1..100))
            })
        }
    }
}
