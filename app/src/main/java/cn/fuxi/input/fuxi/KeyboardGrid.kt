package cn.fuxi.input.fuxi

import android.content.Context
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Same rectangular hit targets and drawing bounds in portrait and landscape. */
internal class KeyboardGrid(context:Context,private val page:KeyPage):ViewGroup(context) {
    private var cells=emptyList<Slot>()
    var glide:((List<TraceKey>)->Unit)?=null
    var onNeighbours:((Map<Char,String>)->Unit)?=null
    var startDistance=135
    var draw:((DrawGesture)->Boolean)?=null
    var canDraw:()->Boolean={ false }
    var minSize=66
    private val stroke=DrawStroke()
    private val density=resources.displayMetrics.density
    private val trace=GlideTrack()
    private var lastX=0f
    private var lastY=0f
    private var lastTime=0L
    private val step=10*resources.displayMetrics.density
    private var tracing=false
    private var captured=false
    private val trail=Path()
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style=Paint.Style.STROKE
        strokeCap=Paint.Cap.ROUND
        strokeJoin=Paint.Join.ROUND
        strokeWidth=4*resources.displayMetrics.density
    }
    fun trailColor(color:Int) { ink.color=color; ink.alpha=185 }

    private fun hit(x:Float,y:Float,time:Long) {
        val cell=cells.lastOrNull { x>=it.left && x<it.right && y>=it.top && y<it.bottom } ?: return
        val letter=page[cell.pos].main.singleOrNull()?.takeIf { it in 'a'..'z' } ?: return
        trace.record(letter,cell,x,y,time)
    }
    private fun sample(x:Float,y:Float,time:Long) {
        if(draw!=null) stroke.add(x/density,y/density)
        if(trace.empty) {
            trail.moveTo(x,y)
        } else {
            // Fill gaps in sparse touch events without inventing extra dwell time.
            val count=(kotlin.math.hypot(x-lastX,y-lastY)/step).toInt().coerceIn(1,32)
            for(i in 1 until count) {
                val t=i.toFloat()/count
                hit(lastX+(x-lastX)*t,lastY+(y-lastY)*t,lastTime+(time-lastTime)*i/count)
            }
            trail.lineTo(x,y)
        }
        hit(x,y,time)
        lastX=x
        lastY=y
        lastTime=time
    }
    override fun dispatchTouchEvent(e:MotionEvent):Boolean {
        if(glide==null && draw==null) return super.dispatchTouchEvent(e)
        when(e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trace.clear()
                stroke.clear()
                trail.rewind()
                captured=false
                sample(e.x,e.y,e.eventTime)
                tracing=!trace.empty && (glide!=null || canDraw())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                tracing=false
                trace.clear()
                if(captured) invalidate()
            }
            MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP -> if(tracing) {
                if(!captured && e.eventTime-e.downTime>=ViewConfiguration.getLongPressTimeout()) tracing=false
                if(tracing) {
                    for(i in 0 until e.historySize) sample(e.getHistoricalX(i),e.getHistoricalY(i),e.getHistoricalEventTime(i))
                    sample(e.x,e.y,e.eventTime)
                    if(!captured && (glide!=null && trace.ready(startDistance) || draw!=null && canDraw() && stroke.bent())) {
                        captured=true
                        val cancel=MotionEvent.obtain(e)
                        cancel.action=MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    }
                    if(captured) invalidate()
                }
            }
        }
        if(!captured) {
            if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL) trace.clear()
            return super.dispatchTouchEvent(e)
        }
        if(e.actionMasked==MotionEvent.ACTION_CANCEL || e.actionMasked==MotionEvent.ACTION_UP) {
            captured=false
            tracing=false
            if(e.actionMasked==MotionEvent.ACTION_UP && !trace.empty) {
                val shape=if(draw!=null && canDraw()) stroke.recognize(minSize) else null
                if((shape==null || draw?.invoke(shape)!=true) && trace.ready(startDistance))
                    glide?.invoke(trace.finish())
            }
            trace.clear()
            invalidate()
        }
        return true
    }
    override fun dispatchDraw(canvas:Canvas) {
        super.dispatchDraw(canvas)
        if(captured && tracing) {
            ink.alpha=48
            ink.strokeWidth=step
            canvas.drawPath(trail,ink)
            ink.alpha=215
            ink.strokeWidth=step*.33f
            canvas.drawPath(trail,ink)
            canvas.drawCircle(lastX,lastY,step*.35f,ink)
        }
    }
    init { isMotionEventSplittingEnabled=true }
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val w=MeasureSpec.getSize(widthMeasureSpec)
        val h=MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w,h)
        val layout=page.slots(w,h)
        if(layout!=cells) onNeighbours?.invoke(page.neighbours(layout))
        cells=layout
        cells.forEachIndexed { i,b ->
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(b.right-b.left,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(b.bottom-b.top,MeasureSpec.EXACTLY))
        }
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        cells.forEachIndexed { i,bounds -> with(bounds) { getChildAt(i).layout(left,top,right,bottom) } }
    }
}
