package cn.fuxi.input.fuxi

import java.io.*
import java.util.zip.ZipFile
import org.json.JSONObject

/** Read only referenced data. Archive names are lookup keys, never filesystem paths. */
internal class ScenePack(private val temp:File) {
    private val files=mutableMapOf<String,File>()
    var media:File?=null
        private set
    var aspect=16f/9f
        private set
    private var remaining=192L*1024*1024
    private fun key(name:String)=name.replace('\\','/').removePrefix("./").lowercase()
    private fun store(name:String,input:InputStream,length:Long):File {
        require(length in 0..remaining) { "壁纸资源解包后超过 192 MiB 或长度无效" }
        require(name.length<=1024 && ".." !in key(name).split('/')) { "壁纸资源路径无效" }
        remaining-=length
        val out=File.createTempFile("fxi",null,temp)
        out.outputStream().use { stream ->
            val buffer=ByteArray(65536)
            var left=length
            while(left>0) {
                val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                require(n>0)
                stream.write(buffer,0,n)
                left-=n
            }
        }
        files[key(name)]=out
        return out
    }
    private fun pkg(file:File) {
        RandomAccessFile(file,"r").use { reader ->
            fun int()=Integer.reverseBytes(reader.readInt())
            fun string()=ByteArray(int().also { require(it in 1..1024) }).also(reader::readFully).decodeToString().trimEnd('\u0000')
            require(string().startsWith("PKGV"))
            val index=List(int().also { require(it in 1..4096) }) { Triple(string(),int(),int()) }
            val base=reader.filePointer
            FileInputStream(file).use { input ->
                for((name,offset,size) in index) {
                    require(offset>=0 && size>=0 && base+offset+size<=reader.length())
                    input.channel.position(base+offset)
                    store(name,input,size.toLong())
                }
            }
        }
    }
    data class Layer(val image:File,val x:Float,val y:Float,val w:Float,val h:Float,val alpha:Float,val rotation:Float=0f)
    fun read(file:File):List<Layer> {
        if(file.inputStream().use { it.read() }==80) ZipFile(file).use { zip ->
            require(zip.size() in 1..4096)
            for(entry in zip.entries()) if(!entry.isDirectory) {
                val data=zip.getInputStream(entry).use { store(entry.name,it,entry.size) }
                if(entry.name.endsWith(".pkg",true) && data.inputStream().use { it.read() } in 1..32) pkg(data)
            }
        } else pkg(file)
        val project=files.keys.filter { it.substringAfterLast('/')=="project.json" }.minByOrNull { it.length }
        val target=project?.let { name ->
            val descriptor=json(files.getValue(name))
            val path=key(descriptor.optString("file"))
            if(descriptor.optString("type").equals("web",true)||path.endsWith(".html"))
                error("网页壁纸需要执行脚本，请改用视频或分层场景")
            name.removeSuffix("project.json")+path
        }
        val mediaExt=setOf("mp4","m4v","webm","mov","gif","webp","jpg","jpeg","png","avif")
        val scenes=files.keys.filter { it.substringAfterLast('/')=="scene.json" }
        if(target!=null && target.substringAfterLast('.') in mediaExt){
            media=files[target] ?: error("项目缺少指定的视频或图片，请选择完整项目文件夹")
            return emptyList()
        }
        val scene=target?.takeIf { it.endsWith(".json") && it in files } ?: scenes.minByOrNull { it.length }
        if(scene==null){
            val candidates=files.filterKeys { it.substringAfterLast('.') in mediaExt &&
                it.substringAfterLast('/').substringBeforeLast('.') !in setOf("preview","thumbnail","cover") }
            media=candidates.values.singleOrNull() ?: error("未找到可用场景。请选择包含 project.json 和所有素材的文件夹、ZIP 或 scene.pkg")
            return emptyList()
        }
        val root=scene.substringBeforeLast('/',"").let { if(it.isEmpty()) "" else "$it/" }
        fun find(path:String)=files[root+key(path)] ?: files[key(path)]
        val doc=json(files.getValue(scene))
        val camera=doc.optJSONObject("general")?.optJSONObject("orthogonalprojection")
        val width=camera?.optInt("width",1920)?.coerceIn(1,32768) ?: 1920
        val height=camera?.optInt("height",1080)?.coerceIn(1,32768) ?: 1080
        aspect=(width.toFloat()/height).coerceIn(.4f,4f)
        val objects=doc.getJSONArray("objects")
        require(objects.length()<=4096)
        fun JSONObject.component(name:String,index:Int,fallback:Float):Float {
            val value=optJSONObject(name)?.opt("value") ?: opt(name)
            val part=when(value){
                is org.json.JSONArray -> value.optString(index)
                is Number -> value.toString()
                else -> value?.toString()?.trim()?.split(Regex("[, ]+"))?.getOrNull(index)
            }
            return part?.toFloatOrNull()?.takeIf { it.isFinite() } ?: fallback
        }
        val result=mutableListOf<Layer>()
        for(i in 0 until objects.length()) {
            val obj=objects.optJSONObject(i) ?: continue
            if(!(obj.optJSONObject("visible")?.optBoolean("value",true) ?: obj.optBoolean("visible",true))) continue
            var name=obj.optString("image")
            if(name.isBlank()) continue
            if(name.endsWith(".json",true)) {
                val model=runCatching { json(checkNotNull(find(name))) }.getOrNull() ?: continue
                val material=runCatching { json(checkNotNull(find(model.optString("material")))) }.getOrNull() ?: continue
                name=material.optJSONArray("passes")?.optJSONObject(0)?.optJSONArray("textures")?.optString(0) ?: continue
            }
            val image=sequenceOf(name,"materials/$name").flatMap { prefix ->
                sequenceOf("",".png",".jpg",".webp",".jpeg",".tex").map { prefix+it }
            }.mapNotNull(::find).firstOrNull() ?: continue
            val x=obj.component("origin",0,width*.5f)/width
            val y=1-obj.component("origin",1,height*.5f)/height
            val w=obj.component("size",0,width.toFloat())/width*obj.component("scale",0,1f)
            val h=obj.component("size",1,height.toFloat())/height*obj.component("scale",1,1f)
            if(x in -4f..5f && y in -4f..5f && kotlin.math.abs(w) in .0001f..12f && kotlin.math.abs(h) in .0001f..12f)
                result.add(Layer(image,x,y,w,h,obj.component("alpha",0,1f).coerceIn(0f,1f),-obj.component("angles",2,0f)*57.29578f))
            if(result.size==8) break
        }
        return result
    }
    private fun json(file:File):JSONObject {
        require(file.length()<=2_000_000)
        return JSONObject(file.readText().removePrefix("\uFEFF"))
    }
}
