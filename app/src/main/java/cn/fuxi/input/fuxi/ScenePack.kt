package cn.fuxi.input.fuxi

import java.io.*
import java.util.zip.ZipFile
import org.json.JSONObject

/** Read only referenced data. Archive names are lookup keys, never filesystem paths. */
internal class ScenePack(private val temp:File) {
    private val files=mutableMapOf<String,File>()
    var aspect=16f/9f
        private set
    private var remaining=192L*1024*1024
    private fun key(name:String)=name.replace('\\','/').removePrefix("./").lowercase()
    private fun store(name:String,input:InputStream,length:Long):File {
        require(length in 0..remaining)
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
    data class Layer(val image:File,val x:Float,val y:Float,val w:Float,val h:Float,val alpha:Float)
    fun read(file:File):List<Layer> {
        if(file.inputStream().use { it.read() }==80) ZipFile(file).use { zip ->
            require(zip.size() in 1..4096)
            for(entry in zip.entries()) if(!entry.isDirectory) {
                val data=zip.getInputStream(entry).use { store(entry.name,it,entry.size) }
                if(key(entry.name).substringAfterLast('/')=="scene.pkg") pkg(data)
            }
        } else pkg(file)
        val scene=files.keys.firstOrNull { it.substringAfterLast('/')=="scene.json" }
            ?: files.keys.firstOrNull { it.substringAfterLast('/')=="project.json" }?.let { path ->
                path.removeSuffix("project.json")+key(json(files.getValue(path)).optString("file"))
            } ?: error("未找到 scene.json")
        val root=scene.substringBeforeLast('/',"").let { if(it.isEmpty()) "" else "$it/" }
        fun find(path:String)=files[root+key(path)]
        val doc=json(files.getValue(scene))
        val camera=doc.optJSONObject("general")?.optJSONObject("orthogonalprojection")
        val width=camera?.optInt("width",1920)?.coerceIn(1,32768) ?: 1920
        val height=camera?.optInt("height",1080)?.coerceIn(1,32768) ?: 1080
        aspect=(width.toFloat()/height).coerceIn(.4f,4f)
        val objects=doc.getJSONArray("objects")
        require(objects.length()<=4096)
        fun JSONObject.component(name:String,index:Int,fallback:Float)=optString(name).trim()
            .split(' ').getOrNull(index)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: fallback
        val result=mutableListOf<Layer>()
        for(i in 0 until objects.length()) {
            val obj=objects.optJSONObject(i) ?: continue
            if(!obj.optBoolean("visible",true)) continue
            var name=obj.optString("image")
            if(name.isBlank()) continue
            if(name.endsWith(".json",true)) {
                val model=json(find(name) ?: continue)
                val material=json(find(model.optString("material")) ?: continue)
                name=material.optJSONArray("passes")?.optJSONObject(0)?.optJSONArray("textures")?.optString(0) ?: continue
            }
            val image=sequenceOf(name,"materials/$name").flatMap { prefix ->
                sequenceOf("",".png",".jpg",".webp",".jpeg",".tex").map { prefix+it }
            }.mapNotNull(::find).firstOrNull() ?: continue
            val x=obj.component("origin",0,width*.5f)/width
            val y=1-obj.component("origin",1,height*.5f)/height
            val w=obj.component("size",0,width.toFloat())/width*obj.component("scale",0,1f)
            val h=obj.component("size",1,height.toFloat())/height*obj.component("scale",1,1f)
            if(x in -4f..5f && y in -4f..5f && w in .0001f..12f && h in .0001f..12f)
                result.add(Layer(image,x,y,w,h,obj.component("alpha",0,1f).coerceIn(0f,1f)))
            if(result.size==8) break
        }
        return result
    }
    private fun json(file:File):JSONObject {
        require(file.length()<=2_000_000)
        return JSONObject(file.readText().removePrefix("\uFEFF"))
    }
}
