package cn.fuxi.input.fuxi

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class InterfaceTheme(val name:String,val day:List<Int>,val night:List<Int> = day){
    fun json()=JSONObject().put("name",name).put("day",JSONArray(day.map { ThemeSpec.hex(it) }))
        .put("night",JSONArray(night.map { ThemeSpec.hex(it) }))
}

/** Only pack selections and color overlays belong here. Never snapshot permissions or editor data. */
internal object InterfaceState {
    val builtins by lazy { FuxiPrefs.palettes.map { row ->
        InterfaceTheme(row.first(),row.drop(1).map { ThemeSpec.parse(it) })
    } }
    fun store(c:Context)=c.getSharedPreferences("fxpacks",0)
    private val roles=List(18){ "tone$it" }
    private val fields get()=ResourcePacks.slots+listOf("owner","scheme","mixed")+roles
    fun owner(c:Context)=store(c).getString("owner",null)
    private fun builtin(c:Context)=if(FuxiPrefs(c).flag("minimal_keyboard",false)) "minimal" else "system"
    fun scheme(c:Context)=store(c).getString("scheme",null)
    fun mixed(c:Context)=store(c).getBoolean("mixed",false) ||
        (owner(c)==null && ResourcePacks.slots.any { store(c).contains(it) })
    fun title(c:Context):String=when {
        mixed(c) && owner(c)==null->"自定义组合"
        else->owner(c)?.let { ResourcePacks.displayName(c,it) } ?: if(FuxiPrefs(c).flag("minimal_keyboard",false)) "极简" else "经典"
    }
    fun edit(c:Context):SharedPreferences.Editor {
        val p=store(c)
        val values=p.all
        val before=JSONObject().put("minimal",FuxiPrefs(c).flag("minimal_keyboard",false))
        val preference="preferred/"+(owner(c) ?: builtin(c))
        if(preference in values)before.put("remembered",values[preference])
        for(k in fields)if(k in values)before.put(k,values[k])
        return p.edit().putString("undo",before.toString())
    }
    // An imported theme owns its page selection independently of the two built-in themes.
    private fun applyMode(c:Context,id:String?,minimal:Boolean){
        val editor=FuxiPrefs(c).store.edit().putBoolean("minimal_keyboard",minimal)
        if(id!=null)editor.putBoolean("theme/$id/input_minimal",minimal)
        editor.apply()
    }
    fun changeMode(c:Context,minimal:Boolean){
        if(FuxiPrefs(c).flag("minimal_keyboard",false)==minimal)return
        val id=owner(c)
        if(id==null && !mixed(c)){
            select(c,null,minimal=minimal)
            return
        }
        edit(c).apply()
        applyMode(c,id,minimal)
    }
    fun canUndo(c:Context)=store(c).contains("undo")
    fun undo(c:Context){
        val saved=store(c).getString("undo",null) ?: return
        val state=JSONObject(saved)
        if(state.has("minimal"))applyMode(c,state.opt("owner") as? String,state.getBoolean("minimal"))
        val editor=store(c).edit().remove("undo")
        val name=state.opt("owner") as? String ?: builtin(c)
        editor.putString("preferred/"+name,state.opt("remembered") as? String)
        for(k in fields){
            editor.remove(k)
            when(val v=state.opt(k)){
                is String->editor.putString(k,v)
                is Boolean->editor.putBoolean(k,v)
                is Int->editor.putInt(k,v)
            }
        }
        editor.apply()
    }
    private fun colors(editor:SharedPreferences.Editor,theme:InterfaceTheme?){
        editor.putString("scheme",theme?.name)
        roles.forEachIndexed { i,key ->
            if(theme==null)editor.remove(key)
            else editor.putInt(key,if(i<9)theme.day[i] else theme.night[i-9])
        }
    }
    fun select(c:Context,pack:ResourcePack?,legacy:Boolean=false,minimal:Boolean=false){
        require(pack==null || pack.dir.isDirectory)
        if(pack!=null)ThemeParts.load(c,pack)
        val editor=edit(c).putString("owner",pack?.title).remove("mixed")
        if(!legacy){
            val mode=if(pack==null)minimal else FuxiPrefs(c).flag("theme/${pack.title}/input_minimal",false)
            FuxiPrefs(c).set("minimal_keyboard",mode)
        }
        for(slot in ResourcePacks.slots)editor.putString(slot,pack?.takeIf { slot in it.parts }?.title)
        val saved=store(c).getString("preferred/"+(pack?.title ?: builtin(c)),null)
        val options=pack?.themes?.ifEmpty { builtins } ?: builtins
        val preferred=pack?.defaultTheme
        if(legacy)editor.remove("preferred/system")
        val custom=if(!legacy && saved!=null && saved.startsWith("{"))runCatching {
            val data=JSONObject(saved)
            fun row(key:String)=List(9){ i -> ThemeSpec.parse(data.getJSONArray(key).getString(i)) }
            InterfaceTheme("我的配色",row("day"),row("night"))
        }.getOrNull() else null
        val fallback=if(pack!=null && pack.themes.isEmpty())
            ResourcePacks.fallbackPalette(c) ?: InterfaceTheme("经典",builtins[0].day,builtins[7].day) else null
        colors(editor,if(legacy || saved=="")null else custom ?: options.find { it.name==saved }
            ?: options.find { it.name==preferred } ?: fallback)
        editor.apply()
    }
    fun palette(c:Context,theme:InterfaceTheme?){
        val editor=edit(c)
        colors(editor,theme)
        editor.putString("preferred/"+(owner(c) ?: builtin(c)),theme?.name.orEmpty()).apply()
    }
    fun current(c:Context):InterfaceTheme? {
        val p=store(c)
        val name=scheme(c) ?: return null
        return InterfaceTheme(name,List(9){p.getInt(roles[it],0)},List(9){p.getInt(roles[it+9],0)})
    }
    fun customize(c:Context,night:Boolean,changes:Map<Int,Int>){
        val prefs=FuxiPrefs(c)
        fun tones(dark:Boolean)=List(9){ i ->
            if(dark==night && i in changes)changes.getValue(i) else prefs.tone(i,dark)
        }
        val custom=InterfaceTheme("我的配色",tones(false),tones(true))
        val editor=edit(c).putString("preferred/"+(owner(c) ?: builtin(c)),custom.json().toString())
        colors(editor,custom)
        editor.apply()
    }
    fun overlay(p:SharedPreferences,i:Int,night:Boolean):Int? {
        val key=roles[i+if(night)9 else 0]
        return if(p.contains(key))p.getInt(key,0) else null
    }
    fun forget(c:Context,dir:File){
        val p=store(c)
        val editor=p.edit().remove("undo").remove("preferred/"+dir.name)
        for(key in p.all.keys)if(key.startsWith("option/"+dir.name+"/"))editor.remove(key)
        if(owner(c)==dir.name){
            editor.remove("owner")
            colors(editor,null)
        }
        for(part in ResourcePacks.slots)if(p.getString(part,null)==dir.name)editor.remove(part)
        if((owner(c)==dir.name || owner(c)==null && scheme(c)==null) && ResourcePacks.slots.none { p.contains(it) && p.getString(it,null)!=dir.name })editor.remove("mixed")
        editor.apply()
    }
}
