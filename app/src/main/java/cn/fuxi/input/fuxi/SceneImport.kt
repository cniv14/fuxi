package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.*
import android.net.Uri
import java.io.File
import java.util.UUID

internal object SceneImport {
    fun load(context:Context,uri:Uri):String {
        val temp=File(context.cacheDir,UUID.randomUUID().toString()).apply { check(mkdir()) }
        try {
            val pack=File(temp,"input")
            context.contentResolver.openInputStream(uri)!!.use { input ->
                pack.outputStream().use { out ->
                    val buffer=ByteArray(65536)
                    var total=0
                    while(true) {
                        val count=input.read(buffer)
                        if(count<0) break
                        total+=count
                        require(total<=128*1024*1024)
                        out.write(buffer,0,count)
                    }
                }
            }
            return convert(context,temp,pack).scene ?: error("视频或图片请从界面 → 编辑界面 → 壁纸导入")
        } finally { temp.deleteRecursively() }
    }
    data class Result(val scene:String?,val videoOrImage:File?)
    fun convert(context:Context,temp:File,pack:File):Result {
            val scene=ScenePack(temp)
            val layers=scene.read(pack)
            scene.media?.let { return Result(null,it) }
            val w=minOf(1024,(768*scene.aspect).toInt())
            val h=(w/scene.aspect).toInt()
            val id=UUID.randomUUID().toString().replace("-","")
            val folder=File(temp,"render").apply { check(mkdir()) }
            var index=0
            for(layer in layers) {
                if(layer.alpha<=0f) continue
                val image=try { decode(layer.image) } catch(_:Exception) { null } ?: continue
                val out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                try {
                    val halfW=kotlin.math.abs(layer.w)*w*.5f
                    val halfH=kotlin.math.abs(layer.h)*h*.5f
                    val target=RectF(-halfW,-halfH,halfW,halfH)
                    val canvas=Canvas(out)
                    canvas.translate(layer.x*w,layer.y*h)
                    canvas.rotate(layer.rotation)
                    canvas.scale(kotlin.math.sign(layer.w),kotlin.math.sign(layer.h))
                    canvas.drawBitmap(image,null,target,Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha=(layer.alpha*255).toInt() })
                    File(folder,"${index++}.png").outputStream().use { check(out.compress(Bitmap.CompressFormat.PNG,100,it)) }
                } finally { image.recycle(); out.recycle() }
            }
            check(index>0) { "没有可显示的图层。请检查素材路径、纹理格式，或将壁纸导出为视频。" }
            val root=File(context.filesDir,"backgrounds").apply { mkdirs() }
            check(folder.renameTo(File(root,id)))
            return Result("scene:$id",null)
    }
    private fun decode(file:File):Bitmap? {
        val header=file.inputStream().use { it.read() }
        val bytes=if(header==84) {
            require(file.length()<=32*1024*1024)
            val tex=SceneTexture.decode(file.readBytes())
            if(tex.colors!=null) return Bitmap.createBitmap(tex.colors,tex.w,tex.h,Bitmap.Config.ARGB_8888)
            tex.embedded
        } else null
        val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        fun read()=if(bytes==null) BitmapFactory.decodeFile(file.path,opts)
            else BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
        read()
        require(opts.outWidth in 1..32768 && opts.outHeight in 1..32768)
        opts.inJustDecodeBounds=false
        opts.inSampleSize=1
        while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>1800) opts.inSampleSize*=2
        return read()
    }
}
