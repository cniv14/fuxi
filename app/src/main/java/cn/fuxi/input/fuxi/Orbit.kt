package cn.fuxi.input.fuxi

import android.graphics.*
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
                     private val choose:(Int)->Unit):View(anchor.context) {
    private val d=resources.displayMetrics.density
    private val size=minOf(((if(labels.size>7) 226 else 202)*d).toInt(),anchor.rootView.width)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER }
    private val popup=PopupWindow(this,size,size,false).apply {
        isClippingEnabled=false
        isTouchable=false
        animationStyle=0
        inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    private var active=-1
    private val point=IntArray(2)
    private val touch=FloatArray(2)
    private var dragged=false
    private val animated=prefs.flag("glow",false)
    fun open(x:Float,y:Float):Boolean {
        if(!anchor.isAttachedToWindow || size<=0 || labels.isEmpty()) return false
        anchor.getLocationOnScreen(point)
        touch[0]=point[0]+x
        touch[1]=point[1]+y
        val left=(touch[0]-size/2).roundToInt().coerceIn(0,(resources.displayMetrics.widthPixels-size).coerceAtLeast(0))
        try {
            val top=(touch[1]-size/2).roundToInt().coerceIn(0,(resources.displayMetrics.heightPixels-size).coerceAtLeast(0))
            popup.showAsDropDown(anchor,left-point[0],top-point[1]-anchor.height,Gravity.START)
        } catch(_:WindowManager.BadTokenException) { return false }
        if(prefs.flag("haptics")) anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if(animated) {
            scaleX=.74f; scaleY=.74f; alpha=.1f
            animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(130).start()
        }
        return true
    }
    fun move(event:MotionEvent) {
        if(!popup.isShowing || width==0) return
        if(hypot(event.rawX-touch[0],event.rawY-touch[1])>12*d) dragged=true
        getLocationOnScreen(point)
        val choice=if(!dragged) -1 else wheelSector(event.rawX-point[0]-width/2,event.rawY-point[1]-height/2,width/2f,labels.size)
        if(active!=choice) {
            active=choice
            if(active>=0 && prefs.flag("haptics")) anchor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
        }
    }
    fun close(accept:Boolean=false) {
        val result=active
        active=-1
        popup.dismiss()
        if(accept && result in labels.indices) choose(result)
    }
    override fun onDraw(canvas:Canvas) {
        val r=width/2f
        canvas.translate(r,r)
        paint.color=0xe9122035.toInt()
        canvas.drawCircle(0f,0f,r-2*d,paint)
        val sweep=360f/labels.size
        val path=RectF(-r*.72f,-r*.72f,r*.72f,r*.72f)
        for((i,title) in labels.withIndex()) {
            val angle=sweep*i-90f
            val selected=i==active
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=r*(if(selected) .48f else .41f)
            paint.color=when {
                selected && title=="忘记" -> 0xffbe4457.toInt()
                selected -> 0xff087e82.toInt()
                else -> 0xff2a4059.toInt()
            }
            canvas.drawArc(path,angle-sweep/2+1.3f,sweep-2.6f,false,paint)
            paint.style=Paint.Style.FILL
            paint.color=if(selected) 0xffffffff.toInt() else 0xffd3e5f8.toInt()
            val radians=angle*PI/180
            paint.textSize=r*if(title.length==1) .21f else .15f
            val x=cos(radians).toFloat()*r*.72f
            val y=sin(radians).toFloat()*r*.72f
            canvas.drawText(title,x,y-(paint.ascent()+paint.descent())/2,paint)
        }
        paint.color=0xff92eddf.toInt()
        paint.textSize=.145f*r
        canvas.drawText(labels.getOrNull(active) ?: "取消",0f,-(paint.ascent()+paint.descent())/2,paint)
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
