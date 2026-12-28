package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Session-local drafts. Model output can only replace existing, validated text files. */
internal class ThemeStudio(private val context:Context,private val source:File?){
    private val root=File(context.cacheDir,"theme-"+UUID.randomUUID())
    private val id="draft-"+UUID.randomUUID().toString().take(12)
    private val names=Regex("pack[.]json|[a-z0-9][a-z0-9_-]{0,47}[.](html|css|js)")
    private val original=linkedMapOf<String,String>()
    private var previous:Map<String,String>?=null
    private var current:Map<String,String> = emptyMap()
    private var api=2
    val undoable get()=previous!=null
    val files get()=JSONObject(current)
    fun open():StudioFrame {
        require(root.mkdir())
        val sourcePack=if(source==null){
            File(root,"pack.json").writeText("""{"api":2,"id":"$id","version":1,"pages":{"full":{"preset":"qwerty"}},"keys":{"face":"#FFFFFF","pressed":"#D0DDEA","ink":"#193249","radius":9}}""")
            null
        }else{
            require(source in ResourcePacks.installed(context))
            val installed=ResourcePacks.read(source,true)
            for(f in requireNotNull(source.listFiles()))f.copyTo(File(root,f.name))
            installed
        }
        val manifest=File(root,"pack.json")
        val data=ResourcePacks.parse(manifest)
        api=data.getInt("api")
        if(api==2 && (source?.name==InterfaceState.owner(context))){
            ThemeParts.save(context,data)
            ResourcePacks.saveLayout(context,data)
            val theme=InterfaceState.current(context) ?: FuxiPrefs(context).let { p ->
                InterfaceTheme("当前配色",List(9){p.tone(it,false)},List(9){p.tone(it,true)})
            }
            val rows=org.json.JSONArray().put(theme.json())
            data.optJSONArray("themes")?.let { list ->
                for(i in 0 until list.length())if(rows.length()<16 && list.getJSONObject(i).getString("name")!=theme.name)rows.put(list.get(i))
            }
            data.put("themes",rows).put("defaultTheme",theme.name)
        }
        sourcePack?.let { pack ->
            pack.controls.forEachIndexed { index,option ->
                data.getJSONArray("controls").getJSONObject(index).put("default",option.value(context,pack.title))
            }
        }
        manifest.writeText(data.put("id",id).put("version",1).toString())
        for(f in requireNotNull(root.listFiles()))if(names.matches(f.name)){
            require(f.length()<=32768)
            original[f.name]=f.readBytes().decodeToString(throwOnInvalidSequence=true)
        }
        current=original.toMap()
        return StudioFrame(ResourcePacks.read(root,true))
    }
    fun changes():String=buildString {
        for((name,after) in current){
            val before=original.getValue(name)
            if(after==before)continue
            fun format(text:String)=if(name=="pack.json")JSONObject(text).toString(2) else text
            appendLine("【$name】")
            appendLine("原始\n"+format(before))
            appendLine("修改后\n"+format(after))
        }
    }.ifEmpty { "未修改" }
    private fun applyFiles(files:Map<String,String>):StudioFrame {
        try{
            for((name,value) in files){
                require(name in original && names.matches(name) && value.toByteArray().size in 1..32768)
                File(root,name).writeText(value)
            }
            val manifest=ResourcePacks.parse(File(root,"pack.json"))
            require(manifest.get("id")==id && manifest.get("version")==1 && manifest.get("api")==api)
            val old=JSONObject(original.getValue("pack.json")).optJSONObject("background")
            val next=manifest.optJSONObject("background")
            for(field in listOf("paletteHost","assetKind","assetPath")){
                require(old?.opt(field)==next?.opt(field))
            }
            return StudioFrame(ResourcePacks.read(root,true))
        }catch(e:Exception){
            for((name,value) in current)File(root,name).writeText(value)
            throw e
        }
    }
    var wantsPreview=false
        private set
    fun patch(response:String):StudioFrame? {
        val changes=ResourcePacks.parseText(response)
        wantsPreview=changes.length()==1 && changes.opt("skill")=="theme_preview"
        if(wantsPreview)return null
        val next=current.toMutableMap()
        require(changes.length() in 1..original.size)
        for(name in changes.keys()){
            require(name in original && names.matches(name))
            next[name]=changes.get(name) as String
        }
        val bitmap=applyFiles(next)
        previous=current
        current=next
        return bitmap
    }
    fun undo():StudioFrame {
        val files=requireNotNull(previous)
        val bitmap=applyFiles(files)
        current=files
        previous=null
        return bitmap
    }
    fun save()=ResourcePacks.saveDraft(context,root)
    fun close(){root.deleteRecursively()}
    fun renderOnce(frame:StudioFrame):StudioFrame {
        check(android.os.Build.VERSION.SDK_INT>=29)
        val pack=frame.pack
        require(pack.dir==root)
        val options=pack.settings(context)
        fun render(source:StudioArt,geometry:String?,wall:Boolean):Bitmap {
            val encoded=source.render(context,geometry,wall,options)
            val data=android.util.Base64.decode(encoded,android.util.Base64.NO_WRAP)
            return requireNotNull(BitmapFactory.decodeByteArray(data,0,data.size))
        }
        val image=pack.wall?.studio?.let { render(it,null,true) }
        val atlas=pack.keyHtml?.let { template ->
            template.studio?.let {
                val geometry=template.panel?.let { PanelGeometry.encode(PanelGeometry.page(pack)) }
                KeyAtlas(render(it,geometry,false),template.ink,template.pressedInk,geometry)
            }
        }
        return StudioFrame(pack,image,atlas)
    }
    fun screenshot(bitmap:Bitmap):ByteArray {
        require(bitmap.width==960 && bitmap.height==400)
        val out=ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out) && out.size()<=2*1024*1024)
        return out.toByteArray()
    }
}
