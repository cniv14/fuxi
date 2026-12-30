package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

internal data class PackStyle(val face:Int,val pressed:Int,val ink:Int,val radius:Int,val pressedInk:Int)
internal data class PackPattern(val marks:Map<String,String>,val icons:Map<String,android.graphics.Bitmap>,
                               val pressedMarks:Map<String,String>,val tint:Int?)
internal data class PackCaps(val base:PackStyle,val styles:Map<String,PackStyle>,val pattern:PackPattern)
internal data class PackEffect(val shape:String,val duration:Int,val reach:Int)
internal data class PackWall(val type:String,val solid:String="",val media:File?=null,
    val base:Int=Color.BLACK,val accent:Int=Color.CYAN,val effects:Map<String,PackEffect> = emptyMap(),val document:String?=null,val access:PackAccess?=null,val studio:StudioArt?=null)
internal data class KeyHtml(val document:String?,val ink:Int,val pressedInk:Int,val access:PackAccess,val panel:String?,val studio:StudioArt?)
internal data class KeyAtlas(val bitmap:android.graphics.Bitmap,val ink:Int,val pressedInk:Int,val geometry:String?)
internal data class ResourcePack(val dir:File,val title:String,val pages:Map<String,KeyPage>,
                                val caps:PackCaps?,val pattern:PackPattern?,val wall:PackWall?,val keyHtml:KeyHtml?,
                                val themes:List<InterfaceTheme>,val defaultTheme:String?,val controls:List<ThemeOption>,val effect:String?,val wheel:Boolean=false,val appearance:Map<String,Any> = emptyMap(),val media:ThemeMedia?=null,
                                val feedback:FeedbackSpec=FeedbackSpec()) {
    val parts get()=pages.keys.toList()+listOfNotNull(caps?.let{"键帽"},pattern?.let{"图案"},keyHtml?.let{"H5键面"},wall?.let{"背景"},effect?.let{"效果"})
}

internal class LegacySkinFound:Exception()

internal object ResourcePacks {
    private val targets=linkedMapOf("full" to "布局","minimal26" to "极简26","minimal9" to "极简九宫","numbers" to "数字页")
    private val components=linkedMapOf("键帽" to "keys","图案" to "pattern","H5键面" to "keyHtml","背景" to "background")
    val slots=targets.values+components.keys+"效果"
    private const val MB=1048576L
    private val path=Regex("[a-z0-9][a-z0-9_-]{0,47}\\.(json|png|jpg|mp4|html|css|js|wav)")
    private val slot=Regex("[a-z][a-z0-9_-]{0,39}-[1-9][0-9]{0,8}")
    private fun root(c:Context)=File(c.noBackupFilesDir,"fxpacks").apply { mkdirs() }
    fun directory(c:Context,id:String):File {
        require(slot.matches(id))
        val base=File(c.getExternalFilesDir(null) ?: c.filesDir,"themes")
        val suffix=prefs(c).getString("folder/$id",null)
        require(suffix==null || suffix.matches(Regex("[0-9a-f]{32}")))
        return File(base,if(suffix==null)id else "$id-$suffix")
    }

    // A removed version may still have unpublished edits. Never mix them with a fresh install.
    fun prepareDirectory(c:Context,id:String){
        require(slot.matches(id))
        val base=File(c.getExternalFilesDir(null) ?: c.filesDir,"themes")
        val suffix=if(File(base,id).exists())java.util.UUID.randomUUID().toString().replace("-","") else null
        check(prefs(c).edit().putString("folder/$id",suffix).commit()) { "无法记录主题目录" }
    }
    private fun checkedFolder(c:Context,id:String):File {
        val folder=directory(c,id)
        require(folder.canonicalFile==File(folder.parentFile!!.parentFile!!.canonicalFile,"themes/"+folder.name)) { "主题目录不能使用链接" }
        return folder
    }
    // External files are editable. Only a validated private snapshot is used by the keyboard.
    @Synchronized fun expose(c:Context,source:File):File {
        require(source.parentFile==root(c))
        val folder=checkedFolder(c,source.name)
        check(folder.isDirectory || folder.mkdirs())
        for(file in source.listFiles().orEmpty()){
            val dest=File(folder,file.name)
            if(path.matches(file.name) && file.isFile && dest.createNewFile()){
                try { file.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } } }
                catch(e:Exception){ dest.delete();throw e }
            }
        }
        return folder
    }
    @Synchronized fun reload(c:Context,source:File):ResourcePack {
        require(source.parentFile==root(c) && slot.matches(source.name))
        val folder=checkedFolder(c,source.name)
        val stage=File(root(c),".reload")
        val old=File(root(c),".before-"+source.name)
        check(stage.deleteRecursively() && stage.mkdir())
        try {
            val files=requireNotNull(folder.listFiles())
            require(files.size<=12)
            var remaining=32*MB
            for(file in files){
                require(path.matches(file.name) && file.isFile && file.canonicalFile==File(folder.canonicalFile,file.name))
                val dest=File(stage,file.name)
                file.inputStream().use { copy(it,dest,remaining.toLong()) }
                remaining-=dest.length().toInt()
            }
            val updated=read(stage,true)
            require(updated.title==source.name) { "不能修改主题标识和版本" }
            check(!old.exists())
            // Do not activate changed content if revoking prior grants fails.
            PackAccess.clear(c,source.name)
            check(source.renameTo(old))
            if(!stage.renameTo(source)){old.renameTo(source);error("重新载入失败")}
            invalidate(source)
            old.deleteRecursively()
            ThemeParts.load(c,updated,true)
            prefs(c).edit().remove("preferred/"+source.name).apply()
            return read(source)
        }finally{stage.deleteRecursively()}
    }
    // Copy only portable values. No media enablement, panel grant or content fingerprint.
    fun applyMediaValues(c:Context,title:String,spec:JSONObject){
        val prefs=PackAccess.store(c)
        for(key in listOf("volume","opacity")){
            val path="$title/$key"
            if(prefs.contains(path))spec.put(key,prefs.getInt(path,0).coerceIn(0,100))
        }
    }

    fun applyPalette(doc:JSONObject,current:InterfaceTheme){
        val options=palettes(doc).toMutableList()
        promotePalette(options,current)
        doc.put("themes",JSONArray(options.map { it.json() })).put("defaultTheme",options.first().name)
    }

    // A preset named 我的配色 can coexist with the user's own day/night colors.
    fun promotePalette(options:MutableList<InterfaceTheme>,current:InterfaceTheme){
        var chosen=current
        var index=1
        while(options.any { it.name==chosen.name && it!=chosen }){
            val suffix="-"+index++
            chosen=current.copy(name=current.name.take(24-suffix.length)+suffix)
        }
        require(options.size<16 || chosen in options) { "已有 16 套配色，请先选择主题内已有的配色，避免丢失预设" }
        options.remove(chosen)
        options.add(0,chosen)
    }

    @Synchronized fun writeSettings(c:Context,source:File){
        require(InterfaceState.owner(c)==source.name)
        val folder=expose(c,source)
        val file=File(folder,"pack.json")
        require(file.canonicalFile==File(folder.canonicalFile,file.name)) { "主题清单不能使用链接" }
        val doc=parse(file)
        require(doc.getString("id")+"-"+doc.getInt("version")==source.name)
        if(doc.getInt("api")==1)doc.put("api",2)
        DefaultPages.normalize(doc)
        ThemeParts.save(c,doc)
        saveLayout(c,doc)
        InterfaceState.current(c)?.let { applyPalette(doc,it) }
        doc.optJSONObject("media")?.let { applyMediaValues(c,source.name,it) }
        val installed=ThemeOption.parse(parse(File(source,"pack.json"))).associateBy { it.id }
        ThemeOption.parse(doc).forEachIndexed { i,o ->
            val previous=installed[o.id]
            if(previous!=null && previous.copy(initial=o.initial)==o &&
                InterfaceState.store(c).contains("option/"+source.name+"/"+o.id))
                doc.getJSONArray("controls").getJSONObject(i).put("default",o.value(c,source.name))
        }
        val temp=File.createTempFile(".settings-",".tmp",folder)
        try {
            temp.writeText(doc.toString())
            check(temp.length()<=32768) { "主题配置超过 32 KiB，请精简布局" }
            check(temp.renameTo(file))
        }finally{temp.delete()}
    }
    fun saveLayout(c:Context,doc:JSONObject){
        if(InterfaceState.owner(c)==null)return
        val saved=FuxiPrefs(c).string("key_layout")
        if(saved.isEmpty())return
        val custom=CustomLayout.read(saved)
        val pages=DefaultPages.normalize(doc)
        fun page(keys:KeyPage,target:String){
            val rows=JSONArray()
            for(row in keys.rows){
                val cells=JSONArray()
                for(key in row.keys){
                    val cell=JSONObject().put("tap",key.main).put("width",key.width.toDouble()).put("before",key.before.toDouble())
                    for((name,value) in listOf("up" to key.up,"down" to key.down,"hold" to key.hold))
                        if(value.isNotEmpty() && runCatching { action(value) }.isSuccess)cell.put(name,value)
                    if(key.wheel.isNotEmpty())cell.put("wheel",JSONArray(key.wheel.map { action(it) }))
                    cells.put(cell)
                }
                rows.put(JSONObject().put("keys",cells).put("weight",row.weight.toDouble()).put("inset",row.inset.toDouble()))
            }
            val data=JSONObject().put("rows",rows)
            layout(data,target)
            pages.put(target,data)
        }
        // A saved layout replaces both full-mode pages, even when the user
        // explicitly chose a native default over a non-default package page.
        fun preset(target:String,name:String){ pages.put(target,JSONObject().put("preset",name)) }
        when(custom.letters){
            CustomLayout.default.letters -> if(pages.has("full"))preset("full","qwerty")
            CustomLayout.nine.letters -> preset("full","nine")
            else -> page(custom.letters,"full")
        }
        if(custom.numbers!=CustomLayout.default.numbers)page(custom.numbers,"numbers")
        else if(pages.has("numbers"))preset("numbers","numbers")
        if(pages.length()>0)doc.put("pages",pages)
    }
    private fun prefs(c:Context)=c.getSharedPreferences("fxpacks",0)
    fun selected(c:Context,part:String)=prefs(c).getString(part,null)
    fun choose(c:Context,part:String,pack:ResourcePack?) {
        require(pack==null || part in pack.parts && pack.dir.isDirectory)
        if(selected(c,part)==pack?.title)return
        InterfaceState.edit(c).putBoolean("mixed",true).putString(part,pack?.title).apply()
    }
    fun installed(c:Context)=root(c).listFiles().orEmpty().filter { slot.matches(it.name) }.sortedBy { it.name }
    @Synchronized fun remove(c:Context,dir:File) {
        require(dir.parentFile==root(c) && slot.matches(dir.name))
        prefs(c).edit().remove("wheel/"+dir.name).apply()
        val user=c.getSharedPreferences("fuxi",0)
        user.edit().also { e -> user.all.keys.filter { it.startsWith("theme/"+dir.name+"/") }.forEach { e.remove(it) } }.apply()
        InterfaceState.forget(c,dir)
        PackAccess.clear(c,dir.name)
        prefs(c).edit().remove("report/"+dir.name).apply()
        original(c,dir.name).delete()
        invalidate(dir)
        check(dir.deleteRecursively()) { "删除未完成" }
        prefs(c).edit().remove("folder/"+dir.name).apply()
    }
    private val cache=android.util.LruCache<File,ResourcePack>(4)
    private var generation=0L
    private fun invalidate(dir:File)=synchronized(cache){
        generation++
        cache.remove(dir)
    }
    fun active(c:Context,part:String):ResourcePack? {
        val name=selected(c,part)?.takeIf { slot.matches(it) } ?: return null
        val dir=File(root(c),name)
        // Decode outside the lock. A concurrent replacement must not refill the cache with old bytes.
        val start=synchronized(cache){
            cache.get(dir)?.let { return it }
            generation
        }
        val loaded=runCatching { read(dir) }.getOrNull() ?: return null
        if(loaded.title!=name || selected(c,part)!=name)return null
        return synchronized(cache){
            if(start!=generation)cache.get(dir)
            else loaded.also { cache.put(dir,it) }
        }
    }

    @Synchronized fun saveDraft(c:Context,source:File):String {
        require(source.parentFile==c.cacheDir && source.name.startsWith("theme-"))
        val base=root(c)
        val stage=File(base,".draft")
        require(installed(c).size<32)
        try {
            require(stage.deleteRecursively() && stage.mkdir())
            val entries=requireNotNull(source.listFiles())
            require(entries.size<=12 && entries.sumOf { it.length() }<=32*MB)
            for(f in entries){
                require(path.matches(f.name) && f.isFile)
                f.copyTo(File(stage,f.name))
            }
            val pack=read(stage,true)
            val dest=File(base,pack.title)
            require(!dest.exists())
            prepareDirectory(c,pack.title)
            PackAccess.clear(c,pack.title)
            check(stage.renameTo(dest))
            runCatching { expose(c,dest) }
            return pack.title
        }finally{stage.deleteRecursively()}
    }

    private fun copy(input:InputStream,file:File,limit:Long):Long {
        val crc=CRC32()
        val buffer=ByteArray(16384)
        file.outputStream().use { output ->
            var size=0L
            while(true){
                val n=input.read(buffer)
                if(n<0)break
                size+=n
                require(size<=limit) { "资源超过限制" }
                crc.update(buffer,0,n)
                output.write(buffer,0,n)
            }
        }
        return crc.value
    }
    // Bound central-directory work before ZipFile allocates its entry index. These
    // tiny, flat packs never need split volumes, self-extractors or ZIP64.
    private fun checkDirectory(file:File)=java.io.RandomAccessFile(file,"r").use { input ->
        fun u16()=input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
        fun u32()=u16().toLong() or (u16().toLong() shl 16)
        val size=input.length()
        require(size>=22 && u32()==0x04034b50L) { "不是完整的资源包 ZIP" }
        val tail=ByteArray(minOf(size,65557L).toInt())
        input.seek(size-tail.size)
        input.readFully(tail)
        val end=(tail.size-22 downTo 0).firstOrNull { i ->
            tail[i]==80.toByte() && tail[i+1]==75.toByte() && tail[i+2]==5.toByte() && tail[i+3]==6.toByte()
        } ?: error("ZIP 缺少结束目录")
        val stop=size-tail.size+end
        input.seek(stop+4)
        require(u16()==0 && u16()==0) { "不支持分卷 ZIP" }
        val count=u16()
        require(count in 1..512 && count==u16()) { "压缩包目录最多 512 项" }
        val length=u32()
        val offset=u32()
        require(stop+22+u16()==size && offset+length==stop && length<=4*MB) { "ZIP 目录长度错误" }
        input.seek(offset)
        val names=mutableSetOf<String>()
        val spans=mutableListOf<Pair<Long,Long>>()
        repeat(count){
            require(input.filePointer+46<=stop && u32()==0x02014b50L)
            input.seek(input.filePointer+4)
            val flags=u16()
            require(flags and 1==0) { "不支持加密 ZIP" }
            val method=u16()
            input.seek(input.filePointer+4)
            val crc=u32()
            val compressed=u32()
            val plain=u32()
            require(method!=0 || compressed==plain) { "ZIP 存储长度不一致" }
            val n=u16()
            val skip=u16()+u16()
            require(n in 1..384)
            require(u16()==0) { "不支持分卷 ZIP" }
            input.seek(input.filePointer+6)
            val local=u32()
            val bytes=ByteArray(n).also { input.readFully(it) }
            val name=bytes.decodeToString(throwOnInvalidSequence=true)
            val parts=name.removeSuffix("/").split('/')
            require(parts.size<=12 && parts.all { it.isNotBlank() && it!="." && it!=".." } &&
                name.none { it.isISOControl() || it==':' || it=='\\' } && names.add(name)) { "文件名不合法或重复" }
            val next=input.filePointer+skip
            require(local+30+n<=offset && next<=stop)
            input.seek(local)
            require(u32()==0x04034b50L)
            input.seek(local+6)
            require(u16()==flags && u16()==method) { "ZIP 本地压缩参数不匹配" }
            input.seek(local+14)
            // Streaming writers can defer CRC and lengths to a data descriptor.
            fun matches(value:Long,expected:Long)=value==expected || (flags and 8!=0 && value==0L)
            require(matches(u32(),crc) && matches(u32(),compressed) && matches(u32(),plain)) {
                "ZIP 本地校验值或长度不匹配"
            }
            require(u16()==n)
            val extra=u16()
            require(local+30+n+extra<=offset && bytes.contentEquals(ByteArray(n).also { input.readFully(it) })) { "ZIP 本地文件名不匹配" }
            val dataEnd=input.filePointer+compressed
            require(dataEnd<=offset) { "ZIP 数据超出文件范围" }
            spans.add(local to dataEnd)
            input.seek(next)
        }
        spans.sortedBy { it.first }.zipWithNext { a,b ->
            require(a.second<=b.first) { "ZIP 文件数据重叠" }
        }
        require(input.filePointer==stop)
        count
    }

    private fun original(c:Context,title:String)=File(root(c),".original-"+title)
    fun report(c:Context,title:String)=prefs(c).getString("report/"+title,null)
    fun displayName(c:Context,title:String):String {
        val report=report(c,title) ?: return title
        if(report.startsWith("小狐狸 · "))return "小狐狸 · "+title.takeLast(7)
        return if(report.startsWith("中文兔 · "))report.substringBefore(" · 配色")+" · "+title.takeLast(7) else title
    }
    @Synchronized fun install(c:Context,uri:Uri):String {
        require(uri.scheme=="content")
        val base=root(c)
        require(installed(c).size<32) { "最多安装 32 个版本" }
        val zip=File.createTempFile("import",".zip",base)
        val stage=File(base,".stage")
        try {
            require(stage.deleteRecursively() && stage.mkdir())
            val binary=requireNotNull(c.contentResolver.openInputStream(uri)).buffered().use { input ->
                input.mark(64)
                val isZip=input.read()==80 && input.read()==75
                input.reset()
                if(isZip){
                    val first=ByteArray(64)
                    var offset=0
                    while(offset<first.size){
                        val n=input.read(first,offset,first.size-offset)
                        if(n<=0)break
                        offset+=n
                    }
                    input.reset()
                    if(offset>=39 && first[2].toInt()==3 && first[3].toInt()==4 &&
                        first[26].toInt()==9 && first[27].toInt()==0 &&
                        String(first,30,9,Charsets.US_ASCII)=="skin.json")throw LegacySkinFound()
                }
                copy(input,zip,if(isZip)34*MB else 524288L)
                isZip
            }
            val report=if(!binary)ThemeImport.convert(zip,stage) else {
                val expected=checkDirectory(zip)
                ZipFile(zip).use { z ->
                    require(z.size()==expected)
                    if(z.getEntry("pack.json")==null)return@use ForeignThemes.convert(z,stage)
                    require(expected<=12) { "伏羲主题最多 12 个根目录文件" }
                    var left=32*MB
                    for(e in z.entries()) {
                        require(path.matches(e.name) && !e.isDirectory) { "文件名或类型不支持" }
                        require(e.method==java.util.zip.ZipEntry.STORED || e.method==java.util.zip.ZipEntry.DEFLATED)
                        val target=File(stage,e.name)
                        val max=when(target.extension){"mp4"->32*MB;"png","jpg"->6*MB;else->32768L}
                        require(!target.exists() && e.size in 1L..minOf(left,max)) { "重复文件或大小不合法" }
                        val crc=z.getInputStream(e).use { copy(it,target,e.size) }
                        require(target.length()==e.size && crc==e.crc) { "资源校验失败" }
                        left-=e.size
                    }
                    "伏羲主题已安装"
                }
            }
            val pack=read(stage,true)
            val dest=File(base,pack.title)
            require(!dest.exists()) { "此版本已安装" }
            prepareDirectory(c,pack.title)
            PackAccess.clear(c,pack.title)
            val source=original(c,pack.title)
            if(!binary && !zip.readText().contains(Regex("(?i)(ai_config|asr_config|api_key|password|token)")))
                zip.copyTo(source,overwrite=true)
            if(!stage.renameTo(dest)){source.delete();error("安装失败")}
            prefs(c).edit().putString("report/"+pack.title,report).apply()
            runCatching { expose(c,dest) }
            return pack.title+" · "+report
        } finally { stage.deleteRecursively();zip.delete() }
    }

    // Strict JSON with bounded nesting and unique object keys.
    internal fun parse(file:File):JSONObject {
        require(file.length() in 1L..32768L) { "缺少 pack.json 或清单过大" }
        return parseText(file.readBytes().decodeToString(throwOnInvalidSequence=true))
    }
    internal fun parseText(text:String,foxy:Boolean=false):JSONObject {
        require(text.length<=(if(foxy)524288 else 65536))
        return JsonReader(text.reader()).use { r ->
            fun value(depth:Int):Any {
                require(depth<=(if(foxy)24 else 8))
                return when(r.peek()){
                    JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                        r.beginObject()
                        while(r.hasNext()){
                            val key=r.nextName()
                            require(!has(key))
                            put(key,value(depth+1))
                        }
                        r.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                        r.beginArray()
                        while(r.hasNext()) put(value(depth+1))
                        r.endArray()
                    }
                    JsonToken.STRING -> r.nextString()
                    JsonToken.BOOLEAN -> r.nextBoolean()
                    JsonToken.NUMBER -> r.nextString().let { it.toIntOrNull() ?: it.toDouble().also { n->require(n.isFinite()) } }
                    else -> error("清单值类型错误")
                }
            }
            val obj=value(0) as JSONObject
            require(r.peek()==JsonToken.END_DOCUMENT)
            obj
        }
    }
    private fun JSONObject.only(vararg names:String){
        require(keys().asSequence().all { it in names }) { "未知资源包字段" }
    }
    private fun JSONObject.str(name:String,default:String="")=if(has(name)) get(name) as String else default
    private fun JSONObject.size(name:String,default:Float)=if(has(name)) (get(name) as Number).toFloat() else default
    private fun color(s:String)=Color.parseColor(s.also { require(it.matches(Regex("#[0-9a-fA-F]{6}"))) })
    private fun action(s:String):String {
        require(s in setOf("*","/","=","⌫","⇧","↵"," ","123","符号","language","分词","锁定","，","。","Spacer") ||
            s.matches(Regex("[a-z0-9.,!?@_+-]|letters:(abc|def|ghi|jkl|mno|pqrs|tuv|wxyz)"))) { "不支持的按键动作" }
        return s
    }
    private fun layout(o:JSONObject,target:String):KeyPage {
        o.only("preset","rows")
        if(o.has("preset")){
            require(!o.has("rows"))
            return DefaultPages.preset(target,o.str("preset"))
        }
        val rows=o.getJSONArray("rows")
        require(rows.length() in 1..7)
        val page=KeyPage(List(rows.length()){ i ->
            val row=rows.getJSONObject(i)
            row.only("keys","weight","inset")
            val keys=row.getJSONArray("keys")
            require(keys.length() in 1..14)
            KeyRow(List(keys.length()){ j ->
                val raw=keys.get(j)
                val k=if(raw is String) JSONObject().put("tap",raw) else raw as JSONObject
                k.only("tap","up","down","hold","width","before","wheel")
                val tap=if(target=="numbers" && k.str("tap")=="ABC") "ABC" else action(k.str("tap"))
                fun gesture(name:String)=if(k.has(name)) action(k.str(name)) else ""
                Key(tap,gesture("up"),gesture("down"),k.size("width",1f),tap.substringAfter("letters:",""),
                    hold=gesture("hold"),before=k.size("before",0f),wheel=if(k.has("wheel")){
                        val actions=k.getJSONArray("wheel")
                        require(actions.length() in 2..16)
                        List(actions.length()){ action(actions.getString(it)) }
                    }else emptyList())
            },row.size("inset",0f),row.size("weight",1f))
        })
        val taps=page.rows.flatMap { it.keys }.map { it.main }
        if(target=="numbers"){
            require(taps.containsAll(("0123456789".map { it.toString() }+listOf("⌫","↵","ABC")))) { "数字页必须有十个数字、ABC、回车和退格" }
            return page
        }
        if(target=="minimal26")require(('a'..'z').all { it.toString() in taps })
        if(target=="minimal9")require(listOf("abc","def","ghi","jkl","mno","pqrs","tuv","wxyz").all { "letters:"+it in taps })
        require(taps.containsAll(listOf("⌫"," ","↵","123"))) { "缺少退格、空格、回车或数字切换" }
        return page
    }
    private fun palettes(m:JSONObject):List<InterfaceTheme> = if(m.has("themes")){
            val items=m.getJSONArray("themes")
            require(items.length() in 1..16) { "主题需要 1 到 16 套配色" }
            val names=mutableSetOf<String>()
            List(items.length()){ i ->
                val t=items.getJSONObject(i)
                t.only("name","day","night")
                val name=t.str("name")
                require(name.matches(Regex("[一-鿿A-Za-z0-9_-]{1,24}")) && names.add(name)) { "配色名称无效或重复" }
                fun tones(field:String):List<Int>{
                    val a=t.getJSONArray(field)
                    require(a.length()==9) { "每套配色需要九个颜色" }
                    return List(9){ color(a.get(it) as String) }
                }
                val day=tones("day")
                InterfaceTheme(name,day,if(t.has("night"))tones("night") else day)
            }
        }else emptyList()

    // APK asset only. Never resolve a default through a user-supplied id or filename.
    internal class Defaults(doc:JSONObject){
        val styles=ThemeParts.parse(doc)
        val feedback=FeedbackSpec.parse(doc)
        val colors=palettes(doc)
        val classic=colors.firstOrNull { it.name==doc.optString("defaultTheme") } ?: colors.firstOrNull()
        val simple=colors.firstOrNull { it.name=="极简" }
        val pages=if(doc.has("pages"))DefaultPages.parse(doc) else emptyMap()
    }
    @Volatile private var bundled:Defaults?=null
    fun defaults(c:Context):Defaults=bundled ?: synchronized(this){
        bundled ?: runCatching {
            val doc=c.assets.open("defaultpack/pack.json").bufferedReader().use { parseText(it.readText()) }
            require(doc.get("api")==2 && doc.get("version")==1)
            Defaults(doc)
        }.getOrElse { Defaults(JSONObject()) }.also { bundled=it }
    }
    fun fallbackPalette(c:Context)=defaults(c).classic

    fun feedback(c:Context):Pair<FeedbackSpec,FeedbackSpec>{
        val base=defaults(c).feedback
        val owner=InterfaceState.owner(c)?.takeIf { slot.matches(it) }
        val own=owner?.let {
            val dir=File(root(c),it)
            cache.get(dir)?.feedback ?: runCatching { FeedbackSpec.parse(parse(File(dir,"pack.json"))) }.getOrNull()
        } ?: FeedbackSpec()
        return own to base
    }

    fun read(dir:File,verify:Boolean=false):ResourcePack {
        val m=parse(File(dir,"pack.json"))
        val api=m.get("api") as Int
        require(api in 1..2) { "仅支持资源包 API 1 和 2" }
        if(api==1)m.only("api","id","version","layout","keys","background")
        else m.only("api","id","version","layout","pages","themes","defaultTheme","controls","effect","wheel","appearance","media","feedback",*components.values.toTypedArray())
        val feedback=FeedbackSpec.parse(m)
        val controls=ThemeOption.parse(m)
        val effect=if(m.has("effect"))m.str("effect").also { require(it in listOf("rise","wave")) } else null
        val themes=palettes(m)
        val preferred=if(m.has("defaultTheme"))m.str("defaultTheme") else themes.firstOrNull()?.name
        require(preferred==null || themes.any { it.name==preferred }) { "找不到默认配色" }
        val title=m.str("id")+"-"+(m.get("version") as Int)
        require(slot.matches(title) && m.str("id").matches(Regex("[a-z][a-z0-9_-]{0,39}")) && (m.get("version") as Int)>0)
        val used=mutableSetOf("pack.json")
        fun asset(name:String,vararg ext:String):File {
            require(path.matches(name) && name.substringAfterLast('.') in ext && used.add(name)) { "资源引用错误" }
            return File(dir,name).also { require(it.isFile) { "资源缺失" } }
        }
        val pages=linkedMapOf<String,KeyPage>()
        if(m.has("layout"))pages["布局"]=layout(m.getJSONObject("layout"),"full")
        if(m.has("pages")){
            val group=m.getJSONObject("pages")
            group.only(*targets.keys.toTypedArray())
            require(!m.has("layout") || !group.has("full")) { "layout 与 pages.full 重复" }
            require(group.length()>0)
            for((target,name) in targets)if(group.has(target))pages[name]=layout(group.getJSONObject(target),target)
        }
        val decoded=mutableMapOf<String,android.graphics.Bitmap>()
        fun pattern(k:JSONObject):PackPattern {
            val icons=if(k.has("icons")) k.getJSONObject("icons") else JSONObject()
            val art=icons.keys().asSequence().associate { key ->
                val name=icons.str(key)
                action(key) to decoded.getOrPut(name){
                    val png=asset(name,"png")
                    require(png.length()<=65536) { "图标不能超过 64 KiB" }
                    val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    BitmapFactory.decodeFile(png.path,opts)
                    require(opts.outMimeType=="image/png" && opts.outWidth in 1..128 && opts.outHeight in 1..128) {
                        "键帽图标需为 128×128 以内 PNG"
                    }
                    requireNotNull(BitmapFactory.decodeFile(png.path))
                }
            }
            fun marks(field:String):Map<String,String> {
                if(!k.has(field))return emptyMap()
                val values=k.getJSONObject(field)
                return values.keys().asSequence().associate { action(it) to values.str(it).also { mark ->
                    require(mark.matches(Regex("[★☆♥◆●▲✦☀☁♫✓✿]"))) { "不支持的装饰字符" }
                } }
            }
            return PackPattern(marks("marks"),art,marks("pressedMarks"),if(k.has("tint"))color(k.str("tint")) else null)
        }
        val decoration=if(m.has("pattern"))m.getJSONObject("pattern").let { k ->
            k.only("marks","icons","pressedMarks","tint")
            pattern(k).also { require(it.marks.isNotEmpty() || it.icons.isNotEmpty() || it.pressedMarks.isNotEmpty()) { "图案包为空" } }
        } else null
        val caps=if(m.has("keys"))m.getJSONObject("keys").let { k ->
            if(api==1)k.only("face","pressed","ink","radius","marks","icons")
            else k.only("face","pressed","ink","radius","marks","icons","pressedInk","styles")
            fun style(o:JSONObject):PackStyle {
                val ink=color(o.str("ink"))
                return PackStyle(color(o.str("face")),color(o.str("pressed")),ink,
                    (o.get("radius") as Int).also { require(it in 0..24) },
                    if(o.has("pressedInk"))color(o.str("pressedInk")) else ink)
            }
            val selectors=if(k.has("styles"))k.getJSONObject("styles") else JSONObject()
            val styles=selectors.keys().asSequence().associate { key ->
                val fields=selectors.getJSONObject(key)
                fields.only("face","pressed","ink","radius","pressedInk")
                action(key) to style(fields)
            }
            PackCaps(style(k),styles,pattern(k))
        } else null
        fun rules(script:File):Map<String,PackEffect>{
            val rule=Regex("""fx\.on\("(press|release|show|resize|theme|compose|idle)","(pulse|ring|spark)"(?:,([1-9][0-9]{2,3}),([1-9][0-9]?|100))?\);""")
            val effects=mutableMapOf<String,PackEffect>()
            for(line in script.readLines()){
                val match=rule.matchEntire(line.trim()) ?: error("仅支持 fx.on 视觉事件")
                val (_,event,shape,time,reach)=match.groupValues
                val effect=PackEffect(shape,time.toIntOrNull() ?: 650,reach.toIntOrNull() ?: 55)
                require(effect.duration in 120..3000 && effect.reach in 5..100) { "动效参数超出范围" }
                require(effects.put(event,effect)==null) { "同一事件只能声明一次" }
            }
            return effects
        }
        val wall=if(m.has("background")) m.getJSONObject("background").let { b ->
            val type=b.str("type")
            fun feedback(wall:PackWall):PackWall {
                if(!b.has("feedback"))return wall
                val fx=b.getJSONObject("feedback")
                fx.only("accent","js")
                return wall.copy(accent=color(fx.str("accent")),effects=rules(asset(fx.str("js"),"js")))
            }
            when(type){
                "solid"->{
                    b.only("type","id","feedback")
                    feedback(PackWall(type,b.str("id").also { require(it in SolidMesh.choices) }))
                }
                "image","video"->{
                    b.only("type","src","feedback")
                    val f=if(type=="video") asset(b.str("src"),"mp4") else asset(b.str("src"),"jpg","png")
                    if(verify) validateMedia(f)
                    feedback(PackWall(type,media=f))
                }
                "studio"->{
                    require(api==2)
                    b.only("type","src","base")
                    PackWall(type,base=color(b.str("base")),studio=StudioArt.read(asset(b.str("src"),"html")))
                }
                "html"->{
                    require(api==2) { "离线 H5 需要 API 2" }
                    b.only("type","src","base","accent","paletteHost","assetKind","assetPath")
                    PackWall(type,base=color(b.str("base")),accent=color(b.str("accent")),
                        effects=mapOf("idle" to PackEffect("ring",1600,60)),
                        document=ReviewedWall.document(asset(b.str("src"),"html")))
                }
                "canvas"->{
                    b.only("type","html","css","js","src")
                    val html=asset(b.str("html"),"html").readText().trim()
                    require(html=="""<canvas id="fx"></canvas>""") { "仅支持 fx 画布" }
                    val css=asset(b.str("css"),"css").readText().trim()
                    val palette=Regex(""":root\{--base:(#[a-fA-F0-9]{6});--accent:(#[a-fA-F0-9]{6});}""").matchEntire(css)
                        ?: error("画布配色不兼容")
                    val effects=rules(asset(b.str("js"),"js"))
                    val image=if(b.has("src")) asset(b.str("src"),"jpg","png") else null
                    if(verify && image!=null)validateMedia(image)
                    PackWall(type,media=image,base=color(palette.groupValues[1]),accent=color(palette.groupValues[2]),effects=effects)
                }
                else->error("未知背景类型")
            }
        } else null
        val template=if(m.has("keyHtml"))m.getJSONObject("keyHtml") else null
        var author:StudioArt?=null
        val sheet=template?.let {
            it.only("src","ink","pressedInk","panel","engine")
            if(it.has("panel"))require(it.str("panel") in targets) { "未知 H5 面板页面" }
            if(it.has("engine")){
                require(it.str("engine")=="studio")
                author=StudioArt.read(asset(it.str("src"),"html"))
                null
            }else ReviewedWall.document(asset(it.str("src"),"html"),true,it.has("panel"))
        }
        val media=if(m.has("media")){
            val spec=m.getJSONObject("media")
            val assets=mutableMapOf<String,ByteArray>()
            for(role in ThemeMedia.SLOTS)if(spec.has(role)){
                val f=asset(spec.str(role),"html","png","wav")
                require(f.length() in 1L..32768L)
                assets[f.name]=f.readBytes()
            }
            ThemeMedia(spec,assets)
        }else null
        require(used==dir.list()?.toSet()) { "包内有未引用的文件" }
        val access=if(wall?.document!=null || wall?.studio!=null || template!=null){
            val bg=m.optJSONObject("background")
            val host=if(bg!=null && bg.has("paletteHost")) PackPalette.domain(bg.str("paletteHost")) else null
            require(bg?.has("assetKind")!=true || host!=null) { "联网资源必须声明唯一主机" }
            val kind=bg?.str("assetKind","color") ?: "color"
            val remote=RemoteVisual.values().singleOrNull { it.id==kind } ?: error("未知联网资源类型")
            val path=if(bg!=null && bg.has("assetPath")){
                val requested=bg.str("assetPath")
                require(host!=null && requested.matches(Regex("/(?:[a-z0-9_-]{1,32}/){0,3}[a-z0-9_-]{1,40}[.](json|png|txt)")) &&
                    requested.substringAfterLast('.')==remote.path.substringAfterLast('.')) { "网络资源路径或扩展名不匹配" }
                requested
            }else remote.path
            PackAccess.identify(dir,title,host,remote,path)
        }else null
        val html=if(template!=null)KeyHtml(sheet,color(template.str("ink")),
            color(template.str("pressedInk")),requireNotNull(access),template.str("panel").ifEmpty { null },author) else null
        return ResourcePack(dir,title,pages,caps,decoration,if(wall!=null && (wall.document!=null || wall.studio!=null))wall.copy(access=access) else wall,html,themes,preferred,controls,effect,m.has("wheel"),ThemeParts.parse(m),media,feedback).also { require(feedback!=FeedbackSpec() || it.parts.isNotEmpty() || themes.isNotEmpty() || it.wheel || it.appearance.isNotEmpty()) }
    }
    // Export only selected pack components. Never enumerate editor, profile or skin files.
    @Synchronized fun export(c:Context,uri:Uri,portable:Boolean=false){
        require(uri.scheme=="content")
        val stage=File(root(c),".export")
        require(stage.deleteRecursively() && stage.mkdir())
        try {
            val m=JSONObject().put("api",2).put("id","mix-"+java.util.UUID.randomUUID().toString().take(12)).put("version",1)
            fun chosen(part:String):ResourcePack? {
                if(selected(c,part)==null)return null
                return requireNotNull(active(c,part)?.takeIf { part in it.parts }) { "已选组件不可用：$part" }
            }
            val pages=JSONObject()
            for((target,part) in targets){
                if(portable)continue
                val pack=chosen(part) ?: continue
                val src=parse(File(pack.dir,"pack.json"))
                pages.put(target,DefaultPages.normalize(src).getJSONObject(target))
            }
            if(pages.length()>0)m.put("pages",pages)
            val files=mutableMapOf<File,String>()
            for((part,key) in components){
                val pack=chosen(part) ?: continue
                val src=parse(File(pack.dir,"pack.json")).getJSONObject(key)
                if(portable){
                    when(key){
                        "keys" -> listOf("marks","icons","styles").forEach { src.remove(it) }
                        "background" -> {
                            if(src.optString("type")!="image")continue
                            val image=File(pack.dir,src.getString("src"))
                            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                            BitmapFactory.decodeFile(image.path,bounds)
                            require(image.length()<=160*1024 && bounds.outWidth in 1..1600 && bounds.outHeight in 1..1600){
                                "通用背景限 160 KiB、1600×1600 以内，请先缩小或取消背景"
                            }
                            src.remove("feedback")
                        }
                        else -> continue
                    }
                }
                fun transfer(obj:JSONObject,field:String){
                    if(!obj.has(field))return
                    val name=obj.str(field)
                    require(path.matches(name))
                    val file=File(pack.dir,name)
                    val alias=files.getOrPut(file){
                        val dest=File(stage,"asset${files.size}.${file.extension}")
                        file.copyTo(dest)
                        dest.name
                    }
                    obj.put(field,alias)
                }
                if(key=="keyHtml")transfer(src,"src")
                else if(key!="background")src.optJSONObject("icons")?.let { icons ->
                    for(k in icons.keys().asSequence().toList())transfer(icons,k)
                } else {
                    for(field in listOf("src","html","css","js"))transfer(src,field)
                    src.optJSONObject("feedback")?.let { transfer(it,"js") }
                }
                m.put(key,src)
            }
            val base=InterfaceState.owner(c)?.let { id ->
                val dir=installed(c).firstOrNull { it.name==id }
                requireNotNull(dir) { "当前主题缺失，请重新选择" }
                read(dir)
            }
            base?.media?.let { media ->
                val spec=JSONObject(media.spec.toString())
                applyMediaValues(c,base.title,spec)
                for(role in ThemeMedia.SLOTS)if(spec.has(role)){
                    val original=spec.getString(role)
                    var name=original
                    var index=0
                    while(File(stage,name).exists())name="portable-"+(index++)+"."+original.substringAfterLast('.')
                    File(stage,name).writeBytes(media.files.getValue(original))
                    spec.put(role,name)
                }
                m.put("media",spec)
            }
            val fx=chosen("效果")
            if(fx!=null)m.put("effect",fx.effect)
            val candidates=if(portable)listOfNotNull(fx,base) else listOfNotNull(
                fx,chosen("背景")?.takeIf { it.wall?.studio!=null },
                chosen("H5键面")?.takeIf { it.keyHtml?.studio!=null },base)
            val sources=candidates.distinctBy { it.title }.filter { it.controls.isNotEmpty() }
            require(sources.size<=1) { "多个主题的配置项不能合并，请先移除冲突组件" }
            sources.singleOrNull()?.let { src ->
                val rows=parse(File(src.dir,"pack.json")).getJSONArray("controls")
                src.controls.forEachIndexed { i,o -> rows.getJSONObject(i).put("default",o.value(c,src.title)) }
                m.put("controls",rows)
            }
            val current=InterfaceState.current(c) ?: FuxiPrefs(c).let { prefs ->
                InterfaceTheme("本机配色",List(9){ prefs.tone(it,false) },List(9){ prefs.tone(it,true) })
            }
            val options=base?.themes.orEmpty().toMutableList()
            promotePalette(options,current)
            m.put("themes",JSONArray(options.map { it.json() }))
            m.put("defaultTheme",options.first().name)
            if(!portable){
                base?.let { parse(File(it.dir,"pack.json")).optJSONObject("feedback") }?.let { m.put("feedback",it) }
                ThemeParts.save(c,m)
                saveLayout(c,m)
            }
            require(m.length()>3) { "请先启用资源包组件" }
            File(stage,"pack.json").writeText(m.toString())
            val entries=requireNotNull(stage.listFiles())
            require(entries.size<=12 && entries.sumOf { it.length() }<=32*MB) { "组合超出单包限制，请减少组件" }
            read(stage,true)
            java.util.zip.ZipOutputStream(requireNotNull(c.contentResolver.openOutputStream(uri,"wt"))).use { z ->
                for(file in entries){
                    z.putNextEntry(java.util.zip.ZipEntry(file.name))
                    file.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                }
            }
        } finally { stage.deleteRecursively() }
    }

    private fun validateMedia(f:File){
        if(f.extension=="mp4"){
            val mm=MediaMetadataRetriever()
            try {
                f.inputStream().use { input ->
                    val header=ByteArray(12)
                    require(input.read(header)==12 && String(header,4,4,Charsets.US_ASCII)=="ftyp")
                    mm.setDataSource(input.fd,0L,f.length())
                }
                require(mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)=="video/mp4")
                require(mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 1L..120000L)
                for(key in listOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                    require(mm.extractMetadata(key)!!.toInt() in 1..1920)
            } finally { mm.release() }
        } else {
            val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(f.path,opts)
            require(opts.outMimeType==(if(f.extension=="png") "image/png" else "image/jpeg") &&
                opts.outWidth in 1..4096 && opts.outHeight in 1..4096 && opts.outWidth*opts.outHeight<=6000000)
            requireNotNull(BitmapFactory.decodeFile(f.path,BitmapFactory.Options().apply { inSampleSize=4 })).recycle()
        }
    }
}
