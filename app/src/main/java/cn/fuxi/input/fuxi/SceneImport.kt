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
            val scene=ScenePack(temp)
            val layers=scene.read(pack)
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
                    val target=RectF((layer.x-layer.w/2)*w,(layer.y-layer.h/2)*h,
                        (layer.x+layer.w/2)*w,(layer.y+layer.h/2)*h)
                    Canvas(out).drawBitmap(image,null,target,Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha=(layer.alpha*255).toInt() })
                    File(folder,"${index++}.png").outputStream().use { check(out.compress(Bitmap.CompressFormat.PNG,100,it)) }
                } finally { image.recycle(); out.recycle() }
            }
            check(index>0)
            val root=File(context.filesDir,"backgrounds").apply { mkdirs() }
            check(folder.renameTo(File(root,id)))
            return "scene:$id"
        } finally { temp.deleteRecursively() }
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
