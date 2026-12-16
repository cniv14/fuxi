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
    private val travelScale=wheelTravel(prefs.number("wheel_travel",100))
    private lateinit var fan:WheelFan
    private var originX=0f
    private var originY=0f
    private var toneOpen=false
    private var tone=-1
    private var quick=false
    private var openedAt=0L
    private var active=-1
    private val touch=FloatArray(2)
    fun open(x:Float,y:Float,initial:Int = -1):Boolean {
        if(!anchor.isAttachedToWindow || labels.isEmpty()) return false
        val point=IntArray(2)
        anchor.getLocationOnScreen(point)
        touch[0]=point[0]+x
        touch[1]=point[1]+y
        val frame=Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        if(frame.isEmpty) return false
        val centers=angles ?: List(labels.size) { it*360f/labels.size }
        fan=wheelFan(touch[0],touch[1],d,prefs.number("wheel_scale",100),prefs.number("wheel_dx",0),
            prefs.number("wheel_dy",0),frame.left,frame.top,frame.right,frame.bottom,centers,toneIndex)
        val extent=fan.radius*(if(toneIndex>=0) 1.46f else 1f)
        var left=max(frame.left,floor(fan.cx-extent).toInt())
        var top=max(frame.top,floor(fan.cy-extent).toInt())
        originX=fan.cx-left
        originY=fan.cy-top
        popup.width=min(frame.right,ceil(fan.cx+extent).toInt())-left
        popup.height=min(frame.bottom,ceil(fan.cy+extent).toInt())-top
        if(Build.VERSION.SDK_INT<29) {
            val local=IntArray(2)
            anchor.getLocationInWindow(local)
            left+=local[0]-point[0]
            top+=local[1]-point[1]
        }
        openedAt=SystemClock.uptimeMillis()
        active=initial
        quick=initial>=0
        try { popup.showAtLocation(anchor,Gravity.LEFT or Gravity.TOP,left,top) }
        catch(_:WindowManager.BadTokenException) { return false }
        if(prefs.flag("haptics")) anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if(prefs.flag("glow",false)) {
            pivotX=originX; pivotY=originY
            scaleX=.82f; scaleY=.82f; alpha=.1f
            animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(115).start()
        }
        return true
    }
    fun move(event:MotionEvent) {
        if(!popup.isShowing) return
        val dx=event.rawX-touch[0]
        val dy=event.rawY-touch[1]
        val travel=hypot(dx,dy)
        if(travel<max(3*d,6*d*travelScale)) {
            quick=false
            toneOpen=false
            select(-1)
            return
        }
        val x=event.rawX-fan.cx
        val y=event.rawY-fan.cy
        val fraction=hypot(x,y)/(fan.radius*travelScale)
        if(quick && (event.eventTime-openedAt<85 || travel<fan.radius*.41f*travelScale)) {
            select(if(abs(dx)>abs(dy)) (if(dx>0) 1 else 3) else (if(dy<0) 0 else 2))
            return
        }
        quick=false
        val angle=wheelAngle(x,y)
        val slot=fan.hit(angle,fraction)
        if(toneIndex>=0 && slot==toneIndex) toneOpen=true
        if(toneOpen && fraction>=1f) {
            val mark=if(fraction>1.75f) -1 else fan.tones.indexOfFirst { it.contains(angle) }
            select(if(mark<0) -1 else toneIndex,mark)
        } else {
            toneOpen=slot>=0 && slot==toneIndex
            select(slot)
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
        val r=fan.radius
        canvas.translate(originX,originY)
        paint.color=0xf0152036.toInt()
        canvas.drawArc(RectF(-r,-r,r,r),fan.start-90f,fan.sweep,true,paint)
        fun slice(s:WheelSlice,title:String,selected:Boolean) {
            val offset=s.middle*r
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=(s.outer-s.inner)*r
            paint.color=when {
                selected && title=="忘记" -> 0xffc04458.toInt()
                selected -> 0xff047e88.toInt()
                s.inner>=1f -> 0xff324c73.toInt()
                else -> 0xff2b405c.toInt()
            }
            val gap=min(1.2f,s.width*.065f)
            canvas.drawArc(RectF(-offset,-offset,offset,offset),s.start-90f+gap,s.width-2*gap,false,paint)
            paint.style=Paint.Style.FILL
            paint.color=if(selected) Color.WHITE else 0xffe3f1ff.toInt()
            val a=(s.angle-90f)*PI/180
            paint.textSize=r*(if(title.length==1) .213f else .15f)
            val limit=min((s.outer-s.inner)*r*.94f,offset*s.width*.014f)
            val span=paint.measureText(title)
            if(span>limit) paint.textSize*=limit/span
            canvas.drawText(title,cos(a).toFloat()*offset,sin(a).toFloat()*offset-(paint.ascent()+paint.descent())/2,paint)
        }
        for((i,s) in fan.slices.withIndex()) slice(s,labels[i],active==i)
        if(toneOpen) for((i,s) in fan.tones.withIndex()) slice(s,tones[i].toString(),tone==i)
        val lines=description().split('\n')
        val half=minOf(r*.34f,width*.45f)
        val h=minOf(if(lines.size>1) r*.17f else r*.11f,height*.45f)
        val cx=originX.coerceIn(half,width-half)-originX
        val cy=originY.coerceIn(h,height-h)-originY
        paint.color=0xf6122034.toInt()
        canvas.drawRoundRect(cx-half,cy-h,cx+half,cy+h,h*.6f,h*.6f,paint)
        paint.color=0xff92eddf.toInt()
        for((index,line) in lines.withIndex()) {
            paint.textSize=.138f*r
            val length=paint.measureText(line)
            if(length>half*1.9f) paint.textSize*=half*1.9f/length
            val y=cy+(index-(lines.size-1)*.5f)*r*.155f
            canvas.drawText(line,cx,y-(paint.ascent()+paint.descent())/2,paint)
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
