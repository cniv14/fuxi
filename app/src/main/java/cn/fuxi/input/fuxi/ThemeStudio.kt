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
    fun open():Bitmap {
        require(root.mkdir())
        if(source==null){
            File(root,"pack.json").writeText("""{"api":2,"id":"$id","version":1,"pages":{"full":{"preset":"qwerty"}},"keys":{"face":"#FFFFFF","pressed":"#D0DDEA","ink":"#193249","radius":9}}""")
        }else{
            require(source in ResourcePacks.installed(context))
            ResourcePacks.read(source,true)
            for(f in requireNotNull(source.listFiles()))f.copyTo(File(root,f.name))
        }
        val manifest=File(root,"pack.json")
        val data=ResourcePacks.parse(manifest)
        api=data.getInt("api")
        manifest.writeText(data.put("id",id).put("version",1).toString())
        for(f in requireNotNull(root.listFiles()))if(names.matches(f.name)){
            require(f.length()<=32768)
            original[f.name]=f.readBytes().decodeToString(throwOnInvalidSequence=true)
        }
        current=original.toMap()
        return draw(ResourcePacks.read(root,true))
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
    private fun applyFiles(files:Map<String,String>):Bitmap {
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
            return draw(ResourcePacks.read(root,true))
        }catch(e:Exception){
            for((name,value) in current)File(root,name).writeText(value)
            throw e
        }
    }
    var wantsPreview=false
        private set
    fun patch(response:String):Bitmap? {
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
    fun undo():Bitmap {
        val files=requireNotNull(previous)
        val bitmap=applyFiles(files)
        current=files
        previous=null
        return bitmap
    }
    fun save()=ResourcePacks.saveDraft(context,root)
    fun close(){root.deleteRecursively()}
    // Never read a keyboard instance, editor, application window, or live page.
    private fun draw(pack:ResourcePack):Bitmap {
        val bitmap=Bitmap.createBitmap(960,400,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER }
        val colors=pack.themes.find { it.name==pack.defaultTheme }?.day
        val wall=pack.wall
        canvas.drawColor(if(wall!=null && wall.type in listOf("canvas","studio","html"))wall.base else colors?.get(0) ?: Color.LTGRAY)
        val page=pack.pages.values.firstOrNull() ?: CustomLayout.default.letters
        for(slot in page.slots(960,400)){
            val key=page[slot.pos]
            if(key.main=="Spacer")continue
            val style=pack.caps?.let { it.styles[key.main] ?: it.base }
            val rect=RectF(slot.left+3f,slot.top+3f,slot.right-3f,slot.bottom-3f)
            brush.color=style?.face ?: colors?.get(1) ?: Color.WHITE
            val radius=style?.radius?.toFloat() ?: 8f
            canvas.drawRoundRect(rect,radius,radius,brush)
            brush.color=style?.ink ?: colors?.get(2) ?: Color.BLACK
            brush.textSize=minOf(28f,rect.height()*.4f).coerceAtLeast(1f)
            val text=key.caption.ifEmpty { Bindings.face(key.main,emptyMap()) }
            canvas.save()
            canvas.clipRect(rect)
            canvas.drawText(text,rect.centerX(),rect.centerY()-(brush.ascent()+brush.descent())/2,brush)
            val pattern=pack.pattern ?: pack.caps?.pattern
            pattern?.marks?.get(key.main)?.let {
                brush.textSize=14f
                canvas.drawText(it,rect.left+12,rect.bottom-6,brush)
            }
            canvas.restore()
        }
        return bitmap
    }
    fun screenshot(bitmap:Bitmap):ByteArray {
        require(bitmap.width==960 && bitmap.height==400)
        val out=ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out) && out.size()<=524288)
        return out.toByteArray()
    }
}
