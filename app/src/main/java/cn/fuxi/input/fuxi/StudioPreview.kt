package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope

internal data class StudioFrame(val pack:ResourcePack,val wall:Bitmap?=null,val atlas:KeyAtlas?=null)

/** Native preview without an editor connection, action dispatch or persistent web permissions. */
internal class StudioPreview(c:Context,private val owner:LifecycleOwner):FrameLayout(c),DefaultLifecycleObserver {
    private val scene=LiquidScene(c)
    private val wallpaper=ImageView(c).apply { scaleType=ImageView.ScaleType.FIT_XY }
    private var frame:StudioFrame?=null
    private var localWall:PackWall?=null
    private var index=0
    private var scheme=0
    private var night=false
    private var active=false
    private var motion:ThemeMotion?=null
    private lateinit var page:KeyPage
    private lateinit var painter:KeyPainter
    private lateinit var colors:List<Int>
    private var target="full"
    private var panel:Bitmap?=null
    private var pressed:Position?=null
    private val origin=IntArray(2)
    private val effects=KeyEffects(this,{ painter.skin },{
        getLocationOnScreen(origin)
        PointF(origin[0]+width*.5f,origin[1]+height*.1f)
    })
    private val keys=object:View(c){
        override fun onDraw(canvas:Canvas){
            if(frame!=null)paintKeys(canvas,width,height,painter,panel,pressed)
        }
        override fun onTouchEvent(e:MotionEvent):Boolean {
            if(!active || frame==null)return false
            scene.touch(e)
            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{
                    parent.requestDisallowInterceptTouchEvent(true)
                    val slot=page.slots(width,height).firstOrNull {
                        e.x>=it.left && e.x<it.right && e.y>=it.top && e.y<it.bottom
                    }
                    pressed=slot?.pos
                    if(slot!=null && page[slot.pos].main!="Spacer"){
                        marker.layout(slot.left,slot.top,slot.right,slot.bottom)
                        motion?.let { spec ->
                            val label=page[slot.pos].main.takeIf { it.length==1 && it[0] in 'a'..'z' } ?: "✦"
                            effects.emit(marker,spec,label)
                        }
                    }
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                    parent.requestDisallowInterceptTouchEvent(false)
                    pressed=null
                    if(e.actionMasked==MotionEvent.ACTION_UP)performClick()
                }
            }
            invalidate()
            return true
        }
    }
    private val marker=View(c)
    init {
        addView(scene,LayoutParams(-1,-1))
        addView(wallpaper,LayoutParams(-1,-1))
        addView(marker,LayoutParams(0,0))
        addView(keys,LayoutParams(-1,-1))
        owner.lifecycle.addObserver(this)
    }
    override fun onResume(owner:LifecycleOwner){active=true;startScene()}
    override fun onPause(owner:LifecycleOwner){active=false;stopScene()}
    override fun onDestroy(owner:LifecycleOwner){close()}
    fun close(){
        owner.lifecycle.removeObserver(this)
        active=false
        stopScene()
        frame=null
        wallpaper.setImageDrawable(null)
    }
    private fun stopScene(){
        effects.clear()
        pressed=null
        localWall=null
        scene.end()
    }
    private fun startScene(){
        val pack=frame?.pack ?: return
        if(!active)return
        val wall=pack.wall
        // Never start a WebView, resolve grants, or use the installed wallpaper.
        if(wall==null)scene.setBackgroundColor(colors[0])
        else {
            wall.media?.let { file ->
                require(pack.dir.parentFile==context.cacheDir && pack.dir.name.startsWith("theme-") &&
                    file.parentFile==pack.dir && file.canonicalFile.parentFile==pack.dir.canonicalFile)
            }
            val safe=wall.copy(document=null,access=null,studio=null)
            scene.begin(FuxiPrefs(context),CustomLayout.default,owner.lifecycleScope,safe,painter.skin)
            localWall=safe
        }
    }
    fun bind(next:StudioFrame,advancePage:Boolean=false,advanceColor:Boolean=false):String {
        val pack=next.pack
        if(frame?.pack?.defaultTheme!=pack.defaultTheme || frame==null)
            scheme=pack.themes.indexOfFirst { it.name==pack.defaultTheme }.coerceAtLeast(0)
        frame=next
        if(advancePage)index++
        if(advanceColor){night=!night;if(!night)scheme++}
        index%=pack.pages.size.coerceAtLeast(1)
        scheme%=pack.themes.size.coerceAtLeast(1)
        val part=pack.pages.keys.elementAtOrNull(index)
        target=when(part){
            "极简26"->"minimal26"
            "极简九宫"->"minimal9"
            "数字页"->"numbers"
            "布局"->"full"
            else->pack.keyHtml?.panel ?: "full"
        }
        page=pack.pages[part.orEmpty()] ?: if(pack.keyHtml?.panel!=null)PanelGeometry.page(pack) else CustomLayout.default.letters
        val theme=pack.themes.getOrNull(scheme) ?: InterfaceState.builtins[if(night)7 else 1]
        colors=if(night)theme.night else theme.day
        painter=KeyPainter(context,target.startsWith("minimal"),pack.caps,pack.pattern,
            previewColors=colors,previewAtlas=next.atlas,previewTarget=pack.keyHtml?.panel)
        panel=painter.panel(page,target)
        motion=pack.motion(context)
        wallpaper.setImageBitmap(next.wall)
        stopScene()
        startScene()
        keys.invalidate()
        return (part ?: target)+" · "+theme.name+if(night)" · 夜间" else " · 日间"
    }
    private fun paintKeys(canvas:Canvas,w:Int,h:Int,renderer:KeyPainter,sheet:Bitmap?,selected:Position?){
        if(sheet!=null)canvas.drawBitmap(sheet,null,Rect(0,0,w,h),null)
        for(slot in page.slots(w,h)){
            val key=page[slot.pos]
            canvas.save()
            canvas.translate(slot.left.toFloat(),slot.top.toFloat())
            renderer.drawKey(canvas,key,key.caption.ifEmpty { Bindings.face(key.main,emptyMap()) },
                key.up,key.down,slot.right-slot.left,slot.bottom-slot.top,slot.pos==selected)
            canvas.restore()
        }
    }
    /** Render only owned draft layers, using a fixed sample instead of touch state. */
    fun capture(full:Boolean):Bitmap {
        val draft=requireNotNull(frame)
        check(active && width>0 && height>0 && isAttachedToWindow)
        val bitmap=Bitmap.createBitmap(960,400,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        canvas.drawColor(colors[0])
        canvas.scale(960f/width,400f/height)
        if(!full){
            val pack=draft.pack
            val pattern=(pack.pattern ?: pack.caps?.pattern)?.copy(icons=emptyMap())
            val safe=KeyPainter(context,target.startsWith("minimal"),pack.caps,pattern,previewColors=colors)
            paintKeys(canvas,width,height,safe,null,null)
            return bitmap
        }
        if(draft.pack.wall!=null)scene.paintDraft(canvas,requireNotNull(localWall))
        draft.wall?.let { canvas.drawBitmap(it,null,Rect(0,0,width,height),null) }
        paintKeys(canvas,width,height,painter,panel,null)
        motion?.let { effects.sample(canvas,it,width*.5f,height*.6f,PointF(width*.5f,height*.1f)) }
        return bitmap
    }
}
