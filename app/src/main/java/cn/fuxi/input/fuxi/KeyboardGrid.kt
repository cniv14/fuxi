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
    private val trace=mutableListOf<TraceKey>()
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

    private fun sample(x:Float,y:Float,time:Long) {
        if(trace.isEmpty()) trail.moveTo(x,y) else trail.lineTo(x,y)
        val cell=cells.lastOrNull { x>=it.left && x<it.right && y>=it.top && y<it.bottom } ?: return
        val letter=page[cell.pos].main.singleOrNull()?.takeIf { it in 'a'..'z' } ?: return
        val last=trace.lastOrNull()
        if(last?.key==letter) last.end=time
        else if(trace.size<48) trace.add(TraceKey(letter,cell.center,(cell.top+cell.bottom)/2f,time))
    }
    override fun dispatchTouchEvent(e:MotionEvent):Boolean {
        if(glide==null) return super.dispatchTouchEvent(e)
        when(e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trace.clear()
                trail.rewind()
                captured=false
                sample(e.x,e.y,e.eventTime)
                tracing=trace.isNotEmpty()
            }
            MotionEvent.ACTION_POINTER_DOWN -> if(!captured) tracing=false
            MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP -> if(tracing) {
                if(!captured && e.eventTime-e.downTime>=ViewConfiguration.getLongPressTimeout()) tracing=false
                if(tracing) {
                    for(i in 0 until e.historySize) sample(e.getHistoricalX(i),e.getHistoricalY(i),e.getHistoricalEventTime(i))
                    sample(e.x,e.y,e.eventTime)
                    if(!captured && trace.size>=3) {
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
        if(!captured) return super.dispatchTouchEvent(e)
        if(e.actionMasked==MotionEvent.ACTION_CANCEL || e.actionMasked==MotionEvent.ACTION_UP) {
            captured=false
            tracing=false
            if(e.actionMasked==MotionEvent.ACTION_UP) glide?.invoke(trace.toList())
            trace.clear()
            invalidate()
        }
        return true
    }
    override fun dispatchDraw(canvas:Canvas) {
        super.dispatchDraw(canvas)
        if(captured) canvas.drawPath(trail,ink)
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
