package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.*
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaPlayer
import android.os.*
import android.view.*
import android.widget.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.*

/** The wall is a sibling under the IME. It never receives keys or captures the display. */
internal class LiquidScene(c:Context):FrameLayout(c){
    private val art=SceneArt(c)
    private val media=ImageView(c).apply { scaleType=ImageView.ScaleType.CENTER_CROP }
    private var player:MediaPlayer?=null
    private var video:TextureView?=null
    private var loading:Job?=null
    init { addView(media,LayoutParams(-1,-1));addView(art,LayoutParams(-1,-1)) }
    fun end(){
        loading?.cancel();loading=null
        (background as? LiveWallpaper)?.stop()
        background=null
        art.mode=0
        player?.release();player=null
        video?.let { removeView(it) };video=null
        if(Build.VERSION.SDK_INT>=28)(media.drawable as? AnimatedImageDrawable)?.stop()
        media.setImageDrawable(null)
    }
    override fun onDetachedFromWindow(){end();super.onDetachedFromWindow()}
    fun touch(e:MotionEvent){
        (background as? LiveWallpaper)?.touch(e)
        if(art.mode==1 && (e.actionMasked==0||e.actionMasked==2||e.actionMasked==5))
            art.splash(e.x,e.y)
    }
    private fun playbackFailed(){
        Toast.makeText(context,"壁纸播放失败，请改用 H.264 MP4 或 WebP",Toast.LENGTH_SHORT).show()
    }
    fun begin(p:FuxiPrefs,layout:CustomLayout,scope:CoroutineScope){
        end()
        val skin=KeyboardSkin(p)
        background=skin.backdrop()
        val mode=SkinPack.mode(p)
        val live=when(mode){
            2->p.string("solid_id","cube4").takeIf { it in SolidMesh.choices } ?: "cube4"
            3->"orbit3"
            0,1->layout.wallpaper
            else->""
        }
        LiveWallpaper.create(this,skin,live)?.let { background=it }
        media.scaleType=if(p.flag("wall_fit",false)) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        art.shade=p.number("wall_shade",26).coerceIn(0,80)*255/100
        val file=if(mode==4)SkinPack.asset(context,p,"wall_file") else if(mode==2||mode==3)null else layout.picture(context.filesDir)
        art.configure(mode,p,skin)
        if(file==null)return
        if(mode==4&&p.flag("wall_video",false)){
            val v=TextureView(context)
            video=v
            v.surfaceTextureListener=object:TextureView.SurfaceTextureListener{
                override fun onSurfaceTextureAvailable(s:SurfaceTexture,w:Int,h:Int){
                    if(video!==v)return
                    val mp=MediaPlayer()
                    player=mp
                    try{
                        val surface=Surface(s)
                        try{mp.setSurface(surface)}finally{surface.release()}
                        mp.setVolume(0f,0f);mp.isLooping=true
                        mp.setOnPreparedListener {
                            if(player===it){
                                val ratio=(it.videoWidth.coerceAtLeast(1).toFloat()/it.videoHeight.coerceAtLeast(1))*h/w
                                v.setTransform(Matrix().apply{if(p.flag("wall_fit",false)) setScale(min(1f,ratio),min(1f,1f/ratio),w/2f,h/2f) else setScale(max(1f,ratio),max(1f,1f/ratio),w/2f,h/2f)})
                                it.start()
                            }
                        }
                        mp.setOnErrorListener { _,_,_-> if(video===v)playbackFailed();true }
                        mp.setDataSource(file.path);mp.prepareAsync()
                    }catch(_:Exception){mp.release();player=null;playbackFailed()}
                }
                override fun onSurfaceTextureSizeChanged(s:SurfaceTexture,w:Int,h:Int){}
                override fun onSurfaceTextureUpdated(s:SurfaceTexture){}
                override fun onSurfaceTextureDestroyed(s:SurfaceTexture):Boolean{if(video===v){player?.release();player=null};return true}
            }
            addView(v,0,LayoutParams(-1,-1))
        }else loading=scope.launch {
            val drawable=withContext(Dispatchers.IO){runCatching {
                if(Build.VERSION.SDK_INT>=28&&mode==4) ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)){decoder,info,_->
                    val dim=max(info.size.width,info.size.height)
                    if(dim>1440)decoder.setTargetSampleSize((dim+1439)/1440)
                } else if(mode==4) android.graphics.drawable.BitmapDrawable(resources,BitmapFactory.decodeFile(file.path))
                else skin.wallpaper(file)
            }.getOrNull()}
            if(drawable==null&&mode==4)playbackFailed()
            media.setImageDrawable(drawable)
            if(Build.VERSION.SDK_INT>=28)(drawable as? AnimatedImageDrawable)?.start()
        }
    }
}

internal class SceneArt(context:Context):View(context){
    var shade=66
    var mode=0
    private var period=33L
    private var accent=Color.CYAN
    private var base=Color.BLACK
    private var last=0L
    private var time=0f
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val n=112
    private val rows=64
    private var current=FloatArray(n*rows)
    private var previous=current.copyOf()
    private val pixels=IntArray(n*rows)
    private val field=Bitmap.createBitmap(n,rows,Bitmap.Config.ARGB_8888)
    fun configure(scene:Int,p:FuxiPrefs,skin:KeyboardSkin){
        mode=scene;accent=skin.accent;base=skin.base
        period=1000L/p.number("scene_rate",30).coerceIn(12,48)
        last=0;invalidate()
    }
    fun splash(x:Float,y:Float){
        if(width==0||height==0)return
        val u=(x*n/width).toInt().coerceIn(4,n-5);val v=(y*rows/height).toInt().coerceIn(4,rows-5)
        for(j in -3..3)for(i in -3..3){
            val k=(v+j)*n+u+i
            current[k]=(current[k]+max(0,10-i*i-j*j)*.19f).coerceAtMost(5f)
        }
    }
    private fun water(c:Canvas){
        if(time<.15f || (time%3f)<.025f) splash(width*(.5f+.34f*sin(time)),height*.56f)
        for(i in n+1 until current.size-n-1){
            if(i%n==0||i%n==n-1)continue
            val l=current[i-1];val r=current[i+1];val t=current[i-n];val b=current[i+n]
            // Damped height field with a CFL-stable wave step; light the displaced surface normal.
            previous[i]=((2*current[i]-previous[i])+.43f*(l+r+t+b-4*current[i]))*.989f
            val nx=(l-r)*1.7f;val ny=(t-b)*1.7f
            val nz=1f/sqrt(1f+nx*nx+ny*ny)
            val spec=max(0f,(nx*.41f+ny*.35f+.84f)*nz).pow(26)
            val shine=(spec*225+(1-nz)*190).toInt().coerceIn(0,240)
            pixels[i]=Color.argb(shine, min(255,Color.red(accent)+ (spec*165).toInt()),
                min(255,Color.green(accent)+ (spec*125).toInt()),255)
        }
        val tmp=current;current=previous;previous=tmp
        field.setPixels(pixels,0,n,0,0,n,rows)
        c.drawBitmap(field,null,Rect(0,0,width,height),brush)
    }
    override fun onDraw(canvas:Canvas){
        if(mode==0 || mode==2 || mode==3)return
        if(mode==4){canvas.drawColor((base and 0xffffff) or (shade shl 24));return}
        val now=SystemClock.uptimeMillis()
        val dt=(now-last).coerceIn(1,80)/1000f;last=now;time+=dt
        brush.color=Color.WHITE
        if(mode!=1)return
        water(canvas)
        if(isShown)postInvalidateDelayed(period)
    }
}
