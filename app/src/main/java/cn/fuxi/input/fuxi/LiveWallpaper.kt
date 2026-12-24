package cn.fuxi.input.fuxi

import android.graphics.*
import android.graphics.drawable.Drawable
import android.hardware.*
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.*

internal class LiveWallpaper private constructor(
    private val host:View,private val skin:KeyboardSkin,private val mode:String,
    private val load:(()->List<Bitmap>)?
):Drawable(),SensorEventListener,View.OnAttachStateChangeListener {
    private var images=emptyList<Bitmap>()
    private var loading:Job?=null
    companion object {
        val styles=linkedMapOf("sc" to "简单立方 · 晶胞","bcc" to "体心立方 · 晶胞","fcc" to "面心立方 · 晶胞",
            "diamond" to "金刚石 · 晶胞","cube4" to "四维超立方体","orbit3" to "三体 · 八字轨道")
        private fun picture(file:File,limit:Int):Bitmap? {
            val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(file.path,opts)
            if(opts.outWidth !in 1..limit || opts.outHeight !in 1..limit) return null
            return BitmapFactory.decodeFile(file.path)
        }
        fun create(host:View,skin:KeyboardSkin,id:String):LiveWallpaper? {
            val root=File(host.context.filesDir,"backgrounds")
            val mode=id.substringBefore(':')
            val name=id.substringAfter(':')
            if(id in styles) return LiveWallpaper(host,skin,mode,null)
            if(!name.matches(Regex("[a-f0-9]{32}")) || mode !in listOf("pano","scene")) return null
            return LiveWallpaper(host,skin,mode) {
                if(mode=="pano") listOfNotNull(picture(File(root,"$name.jpg"),3001))
                else (0..7).mapNotNull { i ->
                    val f=File(root,"$name/$i.png")
                    if(f.isFile) picture(f,1024) else null
                }
            }
        }
    }
    private val base=skin.backdrop()
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect=RectF()
    private val sensor=host.context.getSystemService(SensorManager::class.java)
    private val gyro=sensor?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var stamp=0L
    private var yaw=0f
    private var pitch=0f
    private var tx=0f
    private var ty=0f
    private var dx=0f
    private var dy=0f
    private var clock=0.0
    private var last=0L
    private val frame=Runnable { invalidateSelf() }
    private val world=ThreeBody()
    private var steps=0.0
    private val trail=Array(110) { DoubleArray(6) }
    private var ticks=0
    private val points=Array(20) { FloatArray(3) }
    private val d=host.resources.displayMetrics.density
    init {
        host.addOnAttachStateChangeListener(this)
        if(host.isAttachedToWindow) onViewAttachedToWindow(host)
    }
    override fun onViewAttachedToWindow(v:View) {
        resume()
    }
    private fun resume() {
        if(load!=null && images.isEmpty() && loading==null) {
            loading=CoroutineScope(Dispatchers.Main).launch {
                images=withContext(Dispatchers.IO) { load.invoke() }
                invalidateSelf()
            }
        }
        if(mode=="pano" && gyro!=null) sensor?.registerListener(this,gyro,SensorManager.SENSOR_DELAY_GAME)
        last=0; stamp=0; invalidateSelf()
    }
    override fun setVisible(visible:Boolean,restart:Boolean):Boolean {
        val changed=super.setVisible(visible,restart)
        if(changed && host.isAttachedToWindow) {
            if(visible) resume() else onViewDetachedFromWindow(host)
        }
        return changed
    }
    override fun onViewDetachedFromWindow(v:View) {
        loading?.cancel(); loading=null
        sensor?.unregisterListener(this)
        unscheduleSelf(frame)
    }
    fun stop() {
        host.removeOnAttachStateChangeListener(this)
        onViewDetachedFromWindow(host)
    }
    override fun onAccuracyChanged(s:Sensor?,accuracy:Int) {}
    override fun onSensorChanged(e:SensorEvent) {
        val dt=(e.timestamp-stamp)*1e-9f
        stamp=e.timestamp
        if(dt !in 0f..0.2f) return
        val x=e.values[0]; val y=e.values[1]
        val rotation=host.display?.rotation ?: 0
        val horizontal=when(rotation) { 1 -> -x; 2 -> -y; 3 -> x; else -> y }
        val vertical=when(rotation) { 1 -> y; 2 -> -x; 3 -> -y; else -> x }
        if(abs(horizontal)+abs(vertical)<.012f) return
        yaw=(yaw-horizontal*dt/6.283185f)%1
        pitch=(pitch+vertical*dt/3.141593f).coerceIn(-.45f,.45f)
        invalidateSelf()
    }
    fun touch(e:MotionEvent) {
        if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL) {
            tx=0f; ty=0f
        } else {
            tx=(e.x/max(1,host.width)-.5f)*2
            ty=(e.y/max(1,host.height)-.5f)*2
        }
        invalidateSelf()
    }
    override fun draw(canvas:Canvas) {
        val w=bounds.width().toFloat(); val h=bounds.height().toFloat()
        if(w<1 || h<1) return
        val now=SystemClock.uptimeMillis()
        val dt=if(last==0L) 0.0 else (now-last).coerceIn(0,80)/1000.0
        last=now
        clock+=dt
        dx+=(tx-dx)*.22f; dy+=(ty-dy)*.22f
        base.bounds=bounds; base.draw(canvas)
        if(load!=null && images.isEmpty()) return
        if(images.isNotEmpty()) {
            for((i,image) in images.withIndex()) {
                val pano=mode=="pano"
                val scale=max(w/image.width,h/image.height)*(if(pano) 1.65f else 1.12f)
                val iw=image.width*scale; val ih=image.height*scale
                val depth=(i+1f)/images.size
                var x=(w-iw)/2-dx*w*.05f*depth
                val y=((h-ih)/2-dy*h*.05f*depth-pitch*ih).coerceIn(h-ih,0f)
                if(pano) x=((x-yaw*iw)%iw+iw)%iw-iw
                do {
                    rect.set(x,y,x+iw,y+ih)
                    canvas.drawBitmap(image,null,rect,paint)
                    x+=iw
                } while(pano && x<w)
            }
        } else {
            canvas.save()
            canvas.translate(w*.5f,h*.5f)
            val size=min(w,h)
            if(mode=="orbit3") orbit(canvas,size,dt) else crystal(canvas,size)
            canvas.restore()
        }
        if(host.isAttachedToWindow && (images.isEmpty() || abs(tx-dx)+abs(ty-dy)>.003f))
            scheduleSelf(frame,now+33)
    }
    private fun dot(c:Canvas,x:Float,y:Float,r:Float,color:Int) {
        paint.color=skin.alpha(color,35); c.drawCircle(x,y,r*2.6f,paint)
        paint.color=color; c.drawCircle(x,y,r,paint)
        paint.color=0xbaffffff.toInt(); c.drawCircle(x-r*.23f,y-r*.25f,r*.32f,paint)
    }
    private fun orbit(c:Canvas,size:Float,dt:Double) {
        steps+=dt*480
        while(steps>=1) { world.step(); steps-- }
        world.xy.copyInto(trail[ticks%trail.size]); ticks++
        c.rotate(-19+dx*34)
        val r=size*(.40f+dy*.05f)
        for(i in 0..2) {
            val color=skin.colors[i*2+1]
            val j=i*2
            for(t in 1..min(ticks,trail.size)) {
                val p=trail[(ticks-t)%trail.size]
                paint.color=skin.alpha(color,180-t*150/trail.size)
                c.drawCircle(p[j].toFloat()*r,p[j+1].toFloat()*r,d*(2.5f-t*2f/trail.size),paint)
            }
            dot(c,world.xy[j].toFloat()*r,world.xy[j+1].toFloat()*r,7*d,color)
        }
    }
    private fun crystal(c:Canvas,size:Float) {
        val four=mode=="cube4"
        val a=clock*.33+dx; val b=clock*.21+dy+.46
        val ca=cos(a); val sa=sin(a); val cb=cos(b); val sb=sin(b)
        val cw=cos(clock*.53); val sw=sin(clock*.53)
        var count=0
        fun point(x:Double,y:Double,z:Double,u:Double=0.0) {
            val xx=x*cw-u*sw
            val perspective=if(four) 1/(1-(x*sw+u*cw)*.28) else 1.0
            val px=if(four) xx else x
            val q=px*sa+z*ca
            val depth=q*cb+y*sb
            val scale=size*(if(four) .13 else .203)*perspective/(1-depth*.115)
            val p=points[count++]
            p[0]=((px*ca-z*sa)*scale).toFloat()
            p[1]=((y*cb-q*sb)*scale).toFloat()
            p[2]=depth.toFloat()
        }
        fun sign(i:Int,mask:Int)=if(i and mask==0) -1.0 else 1.0
        val corners=if(four) 16 else 8
        for(i in 0 until corners) point(sign(i,1),sign(i,2),sign(i,4),sign(i,8))
        if(mode=="bcc") point(0.0,0.0,0.0)
        if(mode=="fcc" || mode=="diamond") for(s in -1..1 step 2) {
            point(s.toDouble(),0.0,0.0);point(0.0,s.toDouble(),0.0);point(0.0,0.0,s.toDouble())
        }
        if(mode=="diamond") for(i in listOf(0,3,5,6)) point(sign(i,1)*.5,sign(i,2)*.5,sign(i,4)*.5)
        paint.strokeWidth=d*1.3f
        fun line(i:Int,j:Int) {
            val p=points[i];val q=points[j]
            paint.color=skin.alpha(skin.colors[if(i<8) 0 else 2],(144+20*(p[2]+q[2])).toInt().coerceIn(40,245))
            c.drawLine(p[0],p[1],q[0],q[1],paint)
        }
        for(i in 0 until corners) for(j in 0 until i) if(Integer.bitCount(i xor j)==1) line(i,j)
        if(mode=="bcc") for(i in 0..7) line(8,i)
        if(mode=="diamond") for((j,i) in listOf(0,3,5,6).withIndex()) {
            line(14+j,i)
            for(axis in 0..2) line(14+j,8+axis+(if(i and (1 shl axis)==0) 0 else 3))
        }
        for(i in 0 until count) {
            val p=points[i]
            dot(c,p[0],p[1],d*(4.2f+p[2]),skin.colors[if(i<8) 1 else if(i<14) 3 else 5])
        }
    }
    override fun setAlpha(alpha:Int) {}
    override fun setColorFilter(filter:ColorFilter?) {}
    @Deprecated("Deprecated in Android")
    override fun getOpacity()=PixelFormat.TRANSLUCENT
}
