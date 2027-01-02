package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import org.json.*
import java.io.*
import java.util.UUID
import java.util.zip.*

/** Only appearance settings and referenced assets are portable. No service state, input or credentials. */
internal object SkinPack {
    val scenes=linkedMapOf(0 to "布局背景",1 to "触水",2 to "超立方体",5 to "罗盘",6 to "鎏金时钟")
    fun mode(p:FuxiPrefs)=p.number("scene",0).takeIf { it in scenes || it==4 } ?: 0
    private val flags=setOf("pano_gyro","glass_wheel","glass_menu","glass_sentence","glass_code","wall_fit","key_border","key_bare","key_bold","inverse_keys","liquid","glow","auto_dark","candidate_wheel","symbol_wheel")
    private val limits=mapOf("wall_shade" to 0..80,"scene" to 0..6,"glass" to 15..85,"radius" to 0..40,
        "keyboard_top" to 0..40,"keyboard_bottom" to 0..40,"height" to 180..340,"wheel_scale" to WheelSettings.scale,
        "wheel_dx" to WheelSettings.horizontal,"wheel_dy" to WheelSettings.vertical,"wheel_travel" to 20..100,
        "wheel_alpha" to 40..100,"wheel_gap" to 0..8,"wheel_line" to 0..4,"scene_rate" to 12..48,"water_depth" to 2..30,
        "water_seconds" to 1..5,"water_force" to 25..180,
        "gradient" to 0..100,"night/gradient" to 0..100,"key_opacity" to 0..100,"night/key_opacity" to 0..100)
    private val colors=(0..8).flatMap { listOf("color$it","night/color$it") }+listOf("wheel_bg","wheel_fg","wheel_highlight")
    private val fields=flags+limits.keys+colors+setOf("word_wheel","solid_id")
    private fun id()=UUID.randomUUID().toString().replace("-","")
    fun asset(c:Context,p:FuxiPrefs,key:String):File? {
        val name=p.string(key)
        if(!name.matches(Regex("[a-f0-9]{32}")))return null
        return File(c.filesDir,"skin_media/$name").takeIf { it.isFile }
    }
    private fun validate(file:File,side:Int=2048){
        val o=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(file.path,o)
        require(o.outWidth in 1..side && o.outHeight in 1..side) { "图片尺寸过大或无法读取" }
    }
    private fun movie(file:File):Boolean {
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(file.path,bounds)
        if(bounds.outWidth>0 && bounds.outHeight>0)return false
        val m=MediaMetadataRetriever()
        return try{
            m.setDataSource(file.path)
            val w=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            if(w<1||h<1)return false
            require(w<=3840 && h<=3840) { "视频分辨率过高，请使用 4K 以内的视频" }
            val frame=m.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            require(frame!=null) { "设备无法解码这个视频，建议转为 H.264 MP4" }
            frame.recycle()
            true
        }catch(e:IllegalArgumentException){if(e.message?.startsWith("视频")==true||e.message?.startsWith("设备")==true)throw e;false}finally{m.release()}
    }
    private fun copy(input:InputStream,file:File,limit:Long){
        file.outputStream().buffered().use { out ->
            val buf=ByteArray(65536);var total=0L
            while(true){val n=input.read(buf);if(n<0)break
                total+=n;require(total<=limit) { "文件过大，请使用更小的资源" };out.write(buf,0,n)}
        }
    }
    private fun icons(layout:CustomLayout)=(listOf(layout.letters,layout.numbers,layout.edit)+layout.screens.values)
        .flatMap { it.rows }.flatMap { it.keys }.map { it.image }.filter { it.matches(Regex("[a-f0-9]{32}")) }.toSet()
    private fun folder(c:Context,tree:Uri,dest:File){

        val resolver=c.contentResolver
        var remaining=128L*1024*1024
        var entries=0
        ZipOutputStream(dest.outputStream().buffered()).use { zip ->
            fun scan(parent:String,prefix:String,depth:Int){
                require(depth<=12) { "目录层级过深" }
                val children=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent)
                checkNotNull(resolver.query(children,arrayOf("document_id","_display_name","mime_type"),null,null,null)).use { rows ->
                    while(rows.moveToNext()){
                        require(++entries<=4096) { "请选择单个壁纸项目目录" }
                        val name=rows.getString(1) ?: continue
                        require(name !in listOf(".","..") && '/' !in name && 92.toChar() !in name)
                        val id=rows.getString(0)
                        if(rows.getString(2)=="vnd.android.document/directory"){
                            scan(id,prefix+name+"/",depth+1);continue
                        }
                        if(name.substringAfterLast('.').lowercase() !in setOf("json","pkg","tex","png","jpg","jpeg","webp","gif","mp4","m4v","webm","mov","avif"))continue
                        zip.putNextEntry(ZipEntry(prefix+name))
                        checkNotNull(resolver.openInputStream(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,id))).use { input ->
                            val buffer=ByteArray(65536)
                            while(true){
                                val n=input.read(buffer);if(n<0)break
                                remaining-=n
                                require(remaining>=0) { "项目超过 128 MiB，请精简素材" }
                                zip.write(buffer,0,n)
                            }
                        }
                        zip.closeEntry()
                    }
                }
            }
            scan(android.provider.DocumentsContract.getTreeDocumentId(tree),"",0)
        }
    }
    fun export(c:Context,uri:Uri){
        val p=FuxiPrefs(c)
        val layout=CustomLayout.read(p.string("key_layout"))
        val json=JSONObject().put("version",1).put("layout",layout.encode())
        for((k,v) in p.store.all) if(k in fields)json.put(k,v)
        ZipOutputStream(checkNotNull(c.contentResolver.openOutputStream(uri,"wt")).buffered()).use { z ->
            var size=0L
            fun add(name:String,f:File?){
                if(f==null||!f.isFile)return
                size+=f.length();require(size<=248L*1024*1024)
                z.putNextEntry(ZipEntry(name));f.inputStream().use { it.copyTo(z) };z.closeEntry()
            }
            z.putNextEntry(ZipEntry("skin.json"));z.write(json.toString().toByteArray());z.closeEntry()
            val bg=layout.wallpaper.substringAfter(':')
            if(bg.matches(Regex("[a-f0-9]{32}"))&&layout.wallpaper.startsWith("scene:")){
                for(i in 0..7)add("scene/$i.png",File(c.filesDir,"backgrounds/$bg/$i.png"))
            }else if(bg.matches(Regex("[a-f0-9]{32}"))&&layout.wallpaper.startsWith("pano:")){
                add("panorama.jpg",File(c.filesDir,"backgrounds/$bg.jpg"))
            }else add("background.jpg",layout.picture(c.filesDir))
            for(i in icons(layout))add("icons/$i.png",File(c.filesDir,"key_icons/$i.png"))
            if(mode(p)==4)add("wallpaper",asset(c,p,"wall_file"))
        }
    }
    fun load(c:Context,uri:Uri,kind:String,liveId:String=""){
        val tmp=File(c.cacheDir,"skin-"+id()).apply { mkdirs() }
        val p=FuxiPrefs(c)
        val edit=p.store.edit()
        val moves=mutableListOf<Pair<File,File>>()
        fun stage(src:File,path:String){
            moves+=src to File(c.filesDir,path)
        }
        try{
            if(kind=="wall_folder")folder(c,uri,File(tmp,"wallpaper"))
            else checkNotNull(c.contentResolver.openInputStream(uri)).buffered().use { input ->
                if(kind=="skin_in")ZipInputStream(input).use { z ->
                    var left=256L*1024*1024
                    var count=0
                    while(true){
                        val entry=z.nextEntry ?: break
                        val n=entry.name
                        require(++count<=512)
                        if(entry.isDirectory&&n in listOf("icons/","scene/"))continue
                        val cap=when(n){
                            "skin.json"->2;"background.jpg","panorama.jpg"->16;"wallpaper"->128;"model.zip"->64
                            in (0..7).map{"scene/$it.png"}->5
                            else->{require(n.matches(Regex("icons/[0-9a-f]{32}[.]png"))) { "无法识别的皮肤资源" };2}
                        }
                        val part=File(tmp,n);require(!part.exists());part.parentFile!!.mkdirs()
                        copy(z,part,minOf(left,cap*1024L*1024));left-=part.length()
                    }
                }else copy(input,File(tmp,"wallpaper"),128L*1024*1024)
            }
            var wall=File(tmp,"wallpaper")
            if(kind=="wall_pano"){
                validate(wall,3001)
                val name=id()
                stage(wall,"backgrounds/$name.jpg")
                val layout=CustomLayout.read(p.string("key_layout")).copy(wallpaper="pano:$name")
                edit.putString("key_layout",layout.encode()).putInt("scene",0)
            }
            if(kind=="wall_in"||kind=="wall_folder"){
                val magic=wall.inputStream().use { input -> ByteArray(8).also { DataInputStream(input).readFully(it) }.decodeToString() }
                if(magic.startsWith("PK")||magic.drop(4)=="PKGV"){
                    val result=SceneImport.convert(c,tmp,wall)
                    if(result.scene!=null){
                        val layout=CustomLayout.read(p.string("key_layout"))
                        check(edit.putString("key_layout",layout.copy(wallpaper=result.scene).encode())
                            .putInt("scene",0).commit())
                        return
                    }
                    wall=checkNotNull(result.videoOrImage)
                }
            }
            if(kind=="skin_in"){
                val obj=JSONObject(File(tmp,"skin.json").readText())
                require(obj.getInt("version")==1)
                for(k in fields){
                    edit.remove(k)
                    if(!obj.has(k))continue
                    when(k){
                        in flags->edit.putBoolean(k,obj.getBoolean(k))
                        in limits->edit.putInt(k,obj.getInt(k).coerceIn(limits.getValue(k)))
                        in colors->edit.putInt(k,obj.getInt(k) or (255 shl 24))
                        else->edit.putString(k,obj.getString(k).take(1024))
                    }
                }
                val layout=CustomLayout.imported(obj.getString("layout"))
                val remapped=mutableMapOf<String,String>()
                for(key in icons(layout)){
                    val img=File(tmp,"icons/$key.png")
                    if(img.exists()){
                        validate(img,1024);val next=id()
                        stage(img,"key_icons/$next.png");remapped[key]=next
                    }
                }
                val bg=File(tmp,"background.jpg")
                val pano=File(tmp,"panorama.jpg")
                val layers=File(tmp,"scene")
                val name=when{
                    layers.isDirectory->{
                        for(img in layers.listFiles().orEmpty())validate(img,1024)
                        val uid=id();stage(layers,"backgrounds/$uid");"scene:$uid"
                    }
                    pano.exists()->{validate(pano,3001);val uid=id();stage(pano,"backgrounds/$uid.jpg");"pano:$uid"}
                    bg.exists()->id().also { validate(bg,4096);stage(bg,"backgrounds/$it.jpg") }
                    layout.wallpaper in SolidMesh.choices->layout.wallpaper
                    else->""
                }
                if(obj.optInt("scene")==4&&!wall.exists())edit.putInt("scene",0)
                edit.putString("key_layout",layout.remapIcons(remapped).copy(wallpaper=name).encode())
                edit.remove("wall_live").remove("wall_file").remove("wall_video")
            }
            if(wall.exists() && kind!="wall_pano"){
                val video=movie(wall)
                if(!video){
                    validate(wall,8192)
                    val opts=BitmapFactory.Options().apply { inSampleSize=8 }
                    checkNotNull(BitmapFactory.decodeFile(wall.path,opts)) { "图片解码失败，保留原背景" }.recycle()
                }
                val name=id();stage(wall,"skin_media/$name")
                edit.putString("wall_live",liveId).putBoolean("run_live",true).putString("wall_file",name).putBoolean("wall_video",video)
                if(kind=="wall_in"||kind=="wall_folder")edit.putInt("scene",4)
            }
            val old=listOfNotNull(asset(c,p,"wall_file"))
            for((src,dest) in moves){dest.parentFile!!.mkdirs();check(src.renameTo(dest))}
            check(edit.commit())
            for(f in old)if(f.name!=p.string("wall_file"))f.delete()
        }catch(e:java.io.EOFException){error("壁纸文件为空或不完整，保留原背景")}
        finally{tmp.deleteRecursively()}
    }
}
