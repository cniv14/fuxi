package cn.fuxi.input.fuxi

import android.content.*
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
    private var liveView:PluginSurface?=null
    private var player:MediaPlayer?=null
    private var video:TextureView?=null
    private var loading:Job?=null
    init { addView(media,LayoutParams(-1,-1));addView(art,LayoutParams(-1,-1)) }
    private var offline:OfflineWall?=null
    private var canvasFx:PackCanvas?=null
    private var prepared=false
    private var composing=false
    fun composition(active:Boolean){
        if(active!=composing){ canvasFx?.event("compose");offline?.composition(active) }
        composing=active
    }
    override fun onWindowVisibilityChanged(visibility:Int){
        super.onWindowVisibilityChanged(visibility)
        updatePlayback(visibility==VISIBLE && isShown)
    }
    override fun onVisibilityChanged(changedView:View,visibility:Int){
        super.onVisibilityChanged(changedView,visibility)
        updatePlayback(windowVisibility==VISIBLE && isShown)
    }
    private fun updatePlayback(shown:Boolean){
        offline?.visible(shown)
        if(prepared) player?.let { mp ->
            runCatching { if(shown!=mp.isPlaying){ if(shown)mp.start() else mp.pause() } }
        }
    }
    private var draftWall:PackWall?=null
    /** Only an explicitly bound local draft may supply pixels. No view-tree capture. */
    fun paintDraft(canvas:Canvas,wall:PackWall) {
        check(wall===draftWall && offline==null && liveView==null)
        background?.draw(canvas)
        when(wall.type){
            "video"->{
                val surface=requireNotNull(video)
                check(prepared && surface.isAvailable)
                val still=requireNotNull(surface.getBitmap(960,400))
                try { canvas.drawBitmap(still,null,Rect(0,0,width,height),null) }
                finally { still.recycle() }
            }
            "image"->{
                check(media.drawable!=null)
                media.draw(canvas)
            }
        }
        art.draw(canvas)
        canvasFx?.sample(canvas)
    }
    private var instrument:InstrumentDial?=null
    fun end(){
        instrument?.let { removeView(it) };instrument=null
        draftWall=null
        offline?.close();offline=null
        prepared=false
        composing=false
        canvasFx?.let { removeView(it) }
        canvasFx=null
        liveView?.let{it.stop();removeView(it)};liveView=null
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
        when(e.actionMasked){
            MotionEvent.ACTION_DOWN->offline?.press(true)
            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->offline?.press(false)
        }
        when(e.actionMasked){
            MotionEvent.ACTION_DOWN,MotionEvent.ACTION_POINTER_DOWN->canvasFx?.event("press",e.getX(e.actionIndex),e.getY(e.actionIndex))
            MotionEvent.ACTION_UP,MotionEvent.ACTION_POINTER_UP->canvasFx?.event("release",e.getX(e.actionIndex),e.getY(e.actionIndex))
            MotionEvent.ACTION_CANCEL->canvasFx?.event("release")
        }
        (background as? LiveWallpaper)?.touch(e)
        if(art.mode==1)art.disturb(e)
    }
    private fun playbackFailed(){
        Toast.makeText(context,"壁纸播放失败，请改用 H.264 MP4 或 WebP",Toast.LENGTH_SHORT).show()
    }
    fun begin(p:FuxiPrefs,layout:CustomLayout,scope:CoroutineScope,pack:PackWall?=null,draftSkin:KeyboardSkin?=null){
        end()
        if(draftSkin!=null){
            require(pack!=null && pack.access==null && pack.document==null && pack.studio==null)
            draftWall=pack
        }
        val skin=draftSkin ?: KeyboardSkin(p)
        background=skin.backdrop()
        val mode=when(pack?.type){
            "solid"->2
            "canvas","image","video","html","studio"->4
            else->if(InterfaceState.owner(context)!=null)0 else SkinPack.mode(p)
        }
        if(mode==5 || mode==6){
            instrument=InstrumentDial(context,mode==5,p.number("scene_rate",30)).also { addView(it,0,LayoutParams(-1,-1)) }
            art.configure(0,p,skin)
            return
        }
        if(pack!=null && (pack.type=="canvas" || pack.type=="html" || pack.type=="studio"))setBackgroundColor(pack.base)
        if(pack!=null && pack.effects.isNotEmpty()){
            val fallback=PackCanvas(context,pack)
            canvasFx=fallback
            addView(fallback,LayoutParams(-1,-1))
            val access=pack.access
            if(Build.VERSION.SDK_INT>=30 && pack.document!=null && access!=null && access.allows(context,"run")){
                // Do not initialise Chromium synchronously in the IME start callback.
                fallback.post {
                    if(canvasFx===fallback && fallback.isAttachedToWindow && access.allows(context,"run")){
                        val layer=OfflineWall(this,fallback,access)
                        offline=layer
                        layer.composition(composing)
                        layer.open(pack.document)
                    }
                }
            }
        }
        val live=when(mode){
            2->pack?.solid ?: p.string("solid_id","cube4").takeIf { it in SolidMesh.choices } ?: "cube4"
            0,1->layout.wallpaper
            else->""
        }
        LiveWallpaper.create(this,skin,live)?.let { background=it }
        media.scaleType=if(p.flag("wall_fit",false)) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        art.shade=p.number("wall_shade",26).coerceIn(0,80)*255/100
        val file=if(pack!=null)pack.media else if(mode==4)SkinPack.asset(context,p,"wall_file") else if(mode==2)null else layout.picture(context.filesDir)
        art.configure(mode,p,skin)
        if(pack?.studio!=null){
            loading=scope.launch {
                val image=withContext(Dispatchers.IO){ pack.access?.background(context) }
                media.setImageBitmap(image)
            }
            return
        }
        if(file==null)return
        val liveId=p.string("wall_live")
        if(pack==null && mode==4 && liveId.isNotEmpty() && p.flag("run_live",true) &&
            FuxiPlugin.WALL.active(context,p)){
            liveView=PluginSurface(context,liveId).also { addView(it,1,LayoutParams(-1,-1)) }
        }
        if(pack?.type=="video" || pack==null && mode==4&&p.flag("wall_video",false)){
            val v=TextureView(context)
            video=v
            v.surfaceTextureListener=object:TextureView.SurfaceTextureListener{
                private fun fit(mp:MediaPlayer,w:Int,h:Int){
                    if(w<=0 || h<=0)return
                    val ratio=(mp.videoWidth.coerceAtLeast(1).toFloat()/mp.videoHeight.coerceAtLeast(1))*h/w
                    v.setTransform(Matrix().apply {
                        if(p.flag("wall_fit",false))setScale(min(1f,ratio),min(1f,1f/ratio),w/2f,h/2f)
                        else setScale(max(1f,ratio),max(1f,1f/ratio),w/2f,h/2f)
                    })
                }
                private fun failed(mp:MediaPlayer){
                    if(player!==mp)return
                    prepared=false
                    player=null
                    mp.release()
                    v.visibility=GONE
                    playbackFailed()
                }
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
                                try {
                                    fit(it,v.width,v.height)
                                    prepared=true
                                    if(windowVisibility==VISIBLE && isShown)it.start()
                                }catch(_:Exception){failed(it)}
                            }
                        }
                        mp.setOnErrorListener { source,_,_-> failed(source);true }
                        file.inputStream().use { mp.setDataSource(it.fd,0L,file.length()) };mp.prepareAsync()
                    }catch(_:Exception){failed(mp)}
                }
                override fun onSurfaceTextureSizeChanged(s:SurfaceTexture,w:Int,h:Int){
                    if(video===v && prepared)player?.let { fit(it,w,h) }
                }
                override fun onSurfaceTextureUpdated(s:SurfaceTexture){}
                override fun onSurfaceTextureDestroyed(s:SurfaceTexture):Boolean{if(video===v){prepared=false;player?.release();player=null};return true}
            }
            addView(v,0,LayoutParams(-1,-1))
        }else loading=scope.launch {
            val drawable=withContext(Dispatchers.IO){runCatching {
                if(pack!=null) android.graphics.drawable.BitmapDrawable(resources,requireNotNull(BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply { inSampleSize=2 })))
                else if(Build.VERSION.SDK_INT>=28&&mode==4) ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)){decoder,info,_->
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
    private var accumulated=0L
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val n=112
    private var rows=64
    private var volume:WaterVolume?=null
    private var depth=12
    private var duration=3
    private var strength=1f
    private val waterRect=Rect()
    private var newWave=true
    private var pixels=IntArray(n*rows)
    private var field=Bitmap.createBitmap(n,rows,Bitmap.Config.ARGB_8888)
    private val px=IntArray(32){-1}
    private val py=IntArray(32)
    private fun fitSurface(){
        if(width<=0 || height<=0 || mode!=1)return
        val target=(n*height.toFloat()/width).roundToInt().coerceIn(24,96)
        if(target==rows)return
        px.fill(-1)
        rows=target
        pixels=IntArray(n*rows)
        field=Bitmap.createBitmap(n,rows,Bitmap.Config.ARGB_8888)
        volume=WaterVolume(n,rows,depth,duration)
        accumulated=0
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
        super.onSizeChanged(w,h,oldw,oldh)
        fitSurface()
    }
    fun configure(scene:Int,p:FuxiPrefs,skin:KeyboardSkin){
        mode=scene;accent=skin.accent;base=skin.base
        period=1000L/p.number("scene_rate",30).coerceIn(12,48)
        val cm=p.number("water_depth",12).coerceIn(2,30)
        duration=p.number("water_seconds",3).coerceIn(1,5)
        strength=p.number("water_force",100).coerceIn(25,180)*.01f
        if(mode!=1)volume=null
        else if(volume==null || cm!=depth || volume?.duration!=duration*60)volume=WaterVolume(n,rows,cm,duration)
        px.fill(-1)
        depth=cm
        fitSurface()
        volume?.clear();accumulated=0;last=0;invalidate()
    }
    fun disturb(e:MotionEvent){
        val v=volume ?: return
        if(width==0 || height==0)return
        val action=e.actionMasked
        if(action==MotionEvent.ACTION_CANCEL){px.fill(-1);return}
        if(action==MotionEvent.ACTION_DOWN)px.fill(-1)
        val idle=v.left==0
        for(i in 0 until e.pointerCount){
            val id=e.getPointerId(i)
            if(id !in px.indices)continue
            val x=(e.getX(i)*n/width).toInt().coerceIn(0,n-1)
            val y=(e.getY(i)*rows/height).toInt().coerceIn(0,rows-1)
            if(i==e.actionIndex && (action==MotionEvent.ACTION_DOWN || action==MotionEvent.ACTION_POINTER_DOWN)){
                v.impulse(x,y,strength)
            }else if(px[id]>=0){
                // Follow coalesced samples through bends instead of cutting
                // across the gesture. Bound the work for slow touch dispatch.
                val step=max(1,(e.historySize+5)/6)
                for(h in 0 until e.historySize step step){
                    val hx=(e.getHistoricalX(i,h)*n/width).toInt().coerceIn(0,n-1)
                    val hy=(e.getHistoricalY(i,h)*rows/height).toInt().coerceIn(0,rows-1)
                    v.trail(px[id],py[id],hx,hy,strength)
                    px[id]=hx;py[id]=hy
                }
                v.trail(px[id],py[id],x,y,strength)
            }
            px[id]=x;py[id]=y
            if(i==e.actionIndex && (action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_POINTER_UP))px[id]=-1
        }
        if(idle && v.left>0){
            newWave=true
            last=SystemClock.uptimeMillis()
            accumulated=0
            postInvalidateOnAnimation()
        }
    }
    private fun water(c:Canvas,volume:WaterVolume){
        val optical=depth/30f
        val gain=2.8f+optical*1.8f
        val fade=min(1f,volume.left/24f)
        val bend=2f+optical*5f
        val left=volume.visibleLeft
        val right=volume.visibleRight
        val top=volume.visibleTop
        val bottom=volume.visibleBottom
        if(newWave){
            field.eraseColor(Color.TRANSPARENT)
            newWave=false
        }
        for(y in top..bottom)for(x in left..right){
            val i=y*n+x
            val h=volume.sample(x,y)
            val l=volume.sample(x-1,y);val r=volume.sample(x+1,y)
            val u=volume.sample(x,y-1);val d=volume.sample(x,y+1)
            val nx=(l-r)*gain
            val ny=(u-d)*gain
            val nz=1f/sqrt(1f+nx*nx+ny*ny)
            val slope=1f-nz
            val focus=((4*h-l-r-u-d)*(3f+optical*5f)).coerceIn(-1f,1f)
            // Refract the shallow pressure layer along the surface normal.
            val rx=x+nx*nz*bend
            val ry=y+ny*nz*bend
            val caustic=(focus+volume.refracted(rx,ry)*2f).coerceIn(-1f,1f)
            val light=((nx*.32f-ny*.41f+.85f)*nz).coerceIn(0f,1f)
            val q=light*light
            val q4=q*q
            val q8=q4*q4
            val spec=q8*q8*q8*min(1f,slope*180f)
            val glint=(spec*205+max(caustic,0f)*120).toInt()
            val alpha=((spec*205+slope*160+abs(caustic)*92)*fade).toInt().coerceIn(0,230)
            val tint=if(caustic<0 && spec<.12f)base else accent
            pixels[i]=Color.argb(alpha,min(255,Color.red(tint)+glint),
                min(255,Color.green(tint)+glint),min(255,Color.blue(tint)+glint+(optical*35).toInt()))
        }
        field.setPixels(pixels,top*n+left,n,left,top,right-left+1,bottom-top+1)
        waterRect.set(0,0,width,height)
        c.drawBitmap(field,null,waterRect,brush)
    }
    override fun onDraw(canvas:Canvas){
        if(mode==0 || mode==2)return
        if(mode==4){canvas.drawColor((base and 0xffffff) or (shade shl 24));return}
        val volume=volume ?: return
        val now=SystemClock.uptimeMillis()
        if(volume.left==0)return
        accumulated+=(now-last).coerceIn(0,100)*60
        last=now
        while(accumulated>=1000){volume.step();accumulated-=1000}
        if(volume.left==0)return
        brush.color=Color.WHITE
        if(mode!=1)return
        water(canvas,volume)
        if(isShown)postInvalidateDelayed(period)
    }
}

// Surface-only protocol. Never forward input events or editor contents.
private class PluginSurface(c:Context,val id:String):TextureView(c),TextureView.SurfaceTextureListener,ServiceConnection {
    private var token=""
    private var bound=false
    private var channel:Messenger?=null
    private var lastFrame=0L
    private var retries=0
    private var crop:Bundle?=null
    private fun fit(){
        val data=crop ?: return
        if(width==0||height==0)return
        val scale=data.getFloat("zoom",1f).coerceIn(1f,5f)
        val aspect=1.25f*height/width
        val sx=scale*max(1f,aspect)
        val sy=scale*max(1f,1f/aspect)
        val x=data.getFloat("cx",.5f).coerceIn(.5f/sx,1f-.5f/sx)
        val y=data.getFloat("cy",.5f).coerceIn(.5f/sy,1f-.5f/sy)
        setTransform(Matrix().apply{
            setScale(sx,sy)
            postTranslate(width*(.5f-x*sx),height*(.5f-y*sy))
        })
    }
    private val reply=Messenger(Handler(Looper.getMainLooper()){msg->
        if(bound && msg.data.getString("token")==token)when(msg.what){
            3->{crop=msg.data;fit()}
            4->{lastFrame=0L}
        }
        true
    })
    private val watch=object:Runnable{
        override fun run(){
            if(!bound || !isAvailable)return
            if(isShown && windowVisibility==VISIBLE && SystemClock.elapsedRealtime()-lastFrame>5500L && retries<3){
                retries++
                startFrames()
            }
            postDelayed(this,2000)
        }
    }
    init {surfaceTextureListener=this;isOpaque=false}
    override fun onSurfaceTextureAvailable(texture:SurfaceTexture,w:Int,h:Int){
        texture.setDefaultBufferSize(960,768)
        retries=0
        bind()
    }
    private fun bind(){
        if(bound || !isAvailable || !isAttachedToWindow)return
        val intent=Intent().setClassName("cn.fuxi.mpkg","cn.fuxi.mpkg.RenderService")
        bound=runCatching{context.bindService(intent,this,Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)}.getOrDefault(false)
    }
    override fun onServiceConnected(name:ComponentName,binder:IBinder){
        if(!bound)return
        channel=Messenger(binder)
        token=java.util.UUID.randomUUID().toString()
        startFrames()
        removeCallbacks(watch)
        postDelayed(watch,2000)
    }
    private fun startFrames(){
        val texture=surfaceTexture ?: return
        lastFrame=SystemClock.elapsedRealtime()
        val surface=Surface(texture)
        try{
            channel?.send(Message.obtain(null,1).apply{
                replyTo=reply
                data=Bundle().apply{putString("id",id);putString("token",token);putParcelable("surface",surface)}
            })
        }catch(_:RemoteException){channel=null}finally{surface.release()}
    }
    override fun onServiceDisconnected(name:ComponentName){channel=null;removeCallbacks(watch)}
    override fun onBindingDied(name:ComponentName){stop();bind()}
    override fun onWindowVisibilityChanged(visibility:Int){
        super.onWindowVisibilityChanged(visibility)
        if(visibility==VISIBLE && isAvailable){
            retries=0
            if(!bound)bind() else if(channel!=null && SystemClock.elapsedRealtime()-lastFrame>1500L)startFrames()
        }
    }
    fun stop(){
        removeCallbacks(watch)
        runCatching { channel?.send(Message.obtain(null,2).apply{data=Bundle().apply{putString("token",token)}}) }
        channel=null
        if(bound)context.unbindService(this)
        bound=false
    }
    override fun onSurfaceTextureUpdated(texture:SurfaceTexture){lastFrame=SystemClock.elapsedRealtime();retries=0}
    override fun onSurfaceTextureSizeChanged(texture:SurfaceTexture,w:Int,h:Int){texture.setDefaultBufferSize(960,768);fit()}
    override fun onSurfaceTextureDestroyed(texture:SurfaceTexture):Boolean{stop();return true}
}
