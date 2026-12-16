package cn.fuxi.input.fuxi

import android.graphics.*
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.HapticFeedbackConstants
import android.widget.PopupWindow
import android.view.WindowManager
import kotlin.math.*

/** Non-touchable so the key that received DOWN retains the entire gesture. */
internal class Orbit(private val anchor:View,private val labels:List<String>,private val prefs:FuxiPrefs,
                     private val hints:List<String> = emptyList(),private val angles:List<Float>?=null,
                     private val toneIndex:Int = -1,private val tones:String="",
                     private val choose:(Int)->Unit):View(anchor.context) {
    private val d=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER }
    private val popup=PopupWindow(this,0,0,false).apply {
        if(Build.VERSION.SDK_INT>=29) setIsLaidOutInScreen(true)
        isClippingEnabled=false
        isTouchable=false
        animationStyle=0
        inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    private val paddingFactor=if(toneIndex>=0) 1.46f else 1f
    private val centers=angles ?: List(labels.size) { it*360f/labels.size }
    private val arcs=centers.map { angle ->
        val before=centers.minOf { if(it==angle) 360f else (angle-it+360f)%360f }/2f
        val after=centers.minOf { if(it==angle) 360f else (it-angle+360f)%360f }/2f
        before to after
    }
    private var toneOpen=false
    private var tone=-1
    private var quick=false
    private var openedAt=0L
    private var active=-1
    private val point=IntArray(2)
    private val touch=FloatArray(2)
    private var dragged=false
    private val animated=prefs.flag("glow",false)
    fun open(x:Float,y:Float,initial:Int = -1):Boolean {
        if(!anchor.isAttachedToWindow || labels.isEmpty()) return false
        openedAt=SystemClock.uptimeMillis()
        active=initial
        quick=initial>=0
        anchor.getLocationOnScreen(point)
        touch[0]=point[0]+x
        touch[1]=point[1]+y
        val frame=Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        val bounds=wheelBounds(touch[0],touch[1],labels.size,d,prefs.number("wheel_scale",100),
            prefs.number("wheel_dx",0),prefs.number("wheel_dy",0),frame.left,frame.top,frame.right,frame.bottom,paddingFactor)
        if(bounds.size<=0) return false
        popup.width=bounds.size
        popup.height=bounds.size
        // Drop-down positioning can flip above its anchor near the keyboard's bottom row.
        var left=bounds.left
        var top=bounds.top
        if(Build.VERSION.SDK_INT<29) {
            val local=IntArray(2)
            anchor.getLocationInWindow(local)
            left+=local[0]-point[0]
            top+=local[1]-point[1]
        }
        try {
            popup.showAtLocation(anchor,Gravity.LEFT or Gravity.TOP,left,top)
        } catch(_:WindowManager.BadTokenException) { return false }
        if(prefs.flag("haptics")) anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if(animated) {
            scaleX=.74f; scaleY=.74f; alpha=.1f
            animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(130).start()
        }
        return true
    }
    fun move(event:MotionEvent) {
        if(!popup.isShowing) return
        val dx=event.rawX-touch[0]
        val dy=event.rawY-touch[1]
        val travel=hypot(dx,dy)
        if(quick && travel<4*d) {
            quick=false
            select(-1)
            return
        }
        if(quick && (width==0 || event.eventTime-openedAt<100 || travel<width*.215f/paddingFactor)) {
            val side=if(abs(dx)>abs(dy)) (if(dx>0) 1 else 3) else (if(dy<0) 0 else 2)
            select(side)
            return
        }
        quick=false
        if(width==0) return
        if(travel>minOf(12*d,width*.13f)) dragged=true
        getLocationOnScreen(point)
        val half=width*scaleX/2f
        val x=event.rawX-point[0]-half
        val y=event.rawY-point[1]-half
        val radius=half/paddingFactor
        val fraction=hypot(x,y)/radius
        val angle=wheelAngle(x,y)
        if(!dragged || fraction<.39f) {
            toneOpen=false
            select(-1)
            return
        }
        if(angles==null) {
            select(wheelSector(x,y,radius,labels.size))
            return
        }
        val nearest=angles.indices.minBy { abs(angleDelta(angle,angles[it])) }
        if(toneIndex>=0 && nearest==toneIndex && fraction<=1.55f) toneOpen=true
        if(toneOpen && fraction>=1f) {
            val index=if(fraction<=1.70f) toneSector(angle,angles[toneIndex]) else -1
            select(if(index<0) -1 else toneIndex,index)
        } else {
            toneOpen=nearest==toneIndex
            select(if(fraction<=1.45f) nearest else -1)
        }
    }
    private fun description():String=when {
        tone>=0 -> tones[tone].toString()+" · "+"一二三四"[tone]+"声"
        else -> hints.getOrNull(active) ?: labels.getOrNull(active) ?: "取消"
    }
    private fun select(choice:Int,mark:Int = -1) {
        if(active==choice && tone==mark) return
        active=choice
        tone=mark
        contentDescription=description()
        if(active>=0 && prefs.flag("haptics")) anchor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        invalidate()
    }
    fun close(accept:Boolean=false) {
        val result=if(tone>=0) labels.size+tone else active
        active=-1
        tone=-1
        popup.dismiss()
        if(accept && result>=0 && result!=toneIndex) choose(result)
    }
    override fun onDraw(canvas:Canvas) {
        val r=width/2f/paddingFactor
        canvas.translate(width/2f,height/2f)
        paint.color=0xe9122035.toInt()
        canvas.drawCircle(0f,0f,r-2*d,paint)
        val path=RectF(-r*.72f,-r*.72f,r*.72f,r*.72f)
        for((i,title) in labels.withIndex()) {
            val angle=centers[i]-90f
            val (before,after)=arcs[i]
            val selected=i==active
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=r*(if(selected) .48f else .41f)
            paint.color=when {
                selected && title=="忘记" -> 0xffbe4457.toInt()
                selected -> 0xff087e82.toInt()
                else -> 0xff2a4059.toInt()
            }
            canvas.drawArc(path,angle-before+1.3f,before+after-2.6f,false,paint)
            paint.style=Paint.Style.FILL
            paint.color=if(selected) 0xffffffff.toInt() else 0xffd3e5f8.toInt()
            val radians=angle*PI/180
            paint.textSize=r*if(title.length==1) .21f else .15f
            val span=paint.measureText(title)
            val limit=r*minOf(.36f,(before+after)*.011f)
            if(span>limit) paint.textSize*=limit/span
            val x=cos(radians).toFloat()*r*.72f
            val y=sin(radians).toFloat()*r*.72f
            canvas.drawText(title,x,y-(paint.ascent()+paint.descent())/2,paint)
        }
        if(toneOpen) {
            val outside=RectF(-1.22f*r,-1.22f*r,1.22f*r,1.22f*r)
            for((i,letter) in tones.withIndex()) {
                val start=centers[toneIndex]-180f+i*45f
                paint.style=Paint.Style.STROKE
                paint.strokeWidth=r*.40f
                paint.color=if(tone==i) 0xff087e82.toInt() else 0xff192f4b.toInt()
                canvas.drawArc(outside,start+1,43f,false,paint)
                paint.style=Paint.Style.FILL
                paint.color=Color.WHITE
                paint.textSize=.24f*r
                val a=(start+22.5f)*PI/180
                canvas.drawText(letter.toString(),cos(a).toFloat()*r*1.22f,
                    sin(a).toFloat()*r*1.22f-(paint.ascent()+paint.descent())/2,paint)
            }
        }
        paint.color=0xff92eddf.toInt()
        val lines=description().split('\n')
        for((index,line) in lines.withIndex()) {
            paint.textSize=.145f*r
            val length=paint.measureText(line)
            if(length>r*.84f) paint.textSize*=r*.84f/length
            val y=(index-(lines.size-1)*.5f)*r*.20f
            canvas.drawText(line,0f,y-(paint.ascent()+paint.descent())/2,paint)
        }
    }
}

/** Overlays only. No changes to the key grid or its touch targets. */
internal class KeyEffects(private val host:View) {
    private data class Pulse(val x:Float,val y:Float,val end:Float,val time:Long,val title:String,val glow:Boolean)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER; typeface=Typeface.DEFAULT_BOLD }
    private val active=ArrayList<Pulse>()
    private val d=host.resources.displayMetrics.density
    private val pos=IntArray(2)
    fun clear()=active.clear()
    fun emit(source:View,title:String,glow:Boolean,targetY:Float) {
        if(!glow && title.isEmpty()) return
        source.getLocationInWindow(pos)
        val x=pos[0]+source.width/2f
        val y=pos[1]+source.height/2f
        host.getLocationInWindow(pos)
        if(active.size>=12) active.removeAt(0)
        active.add(Pulse(x-pos[0],y-pos[1],targetY,SystemClock.uptimeMillis(),title,glow))
        host.postInvalidateOnAnimation()
    }
    fun draw(canvas:Canvas) {
        if(active.isEmpty()) return
        val now=SystemClock.uptimeMillis()
        val it=active.iterator()
        while(it.hasNext()) {
            val p=it.next()
            val t=(now-p.time)/380f
            if(t>=1f) { it.remove(); continue }
            if(p.glow) {
                paint.style=Paint.Style.STROKE
                paint.strokeWidth=d*(2.8f-2*t)
                paint.color=Color.argb((165*(1-t)).toInt(),110,247,231)
                canvas.drawCircle(p.x,p.y,d*(8+48*t),paint)
                paint.style=Paint.Style.FILL
                repeat(7) { i ->
                    val a=i*2*PI/7+t*.65f
                    val dist=(9+36*t)*d
                    canvas.drawCircle(p.x+dist*cos(a).toFloat(),p.y+dist*sin(a).toFloat(),2.1f*d*(1-t),paint)
                }
            }
            if(p.title.isEmpty()) continue
            val speed=1-(1-t)*(1-t)
            val x=p.x+(host.width*.48f-p.x)*speed+sin(t*PI).toFloat()*16*d
            val y=p.y+(p.end-p.y)*speed
            canvas.save()
            canvas.translate(x,y)
            canvas.rotate(12*sin(t*2*PI).toFloat())
            paint.textSize=(20-6*t)*d
            val fade=minOf(1f,(1-t)*3)
            val w=paint.measureText(p.title)/2+8*d
            paint.color=Color.argb((245*fade).toInt(),165,251,230)
            canvas.drawRoundRect(-w,-15*d,w,15*d,11*d,11*d,paint)
            paint.color=Color.argb((255*fade).toInt(),8,48,68)
            canvas.drawText(p.title,0f,-(paint.ascent()+paint.descent())/2,paint)
            canvas.restore()
        }
        if(active.isNotEmpty()) host.postInvalidateOnAnimation()
    }
}
