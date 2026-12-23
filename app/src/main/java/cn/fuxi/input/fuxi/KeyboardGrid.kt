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
    private var spelling:DragKeys?=null
    fun spelling(prefs:FuxiPrefs,submit:(String)->Unit) {
        spelling=DragKeys(prefs,submit)
    }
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
        if(spelling?.touch(e)==true) return true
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
                        cancelChild(e)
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
        spelling?.draw(canvas)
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
    private fun cancelChild(event:MotionEvent) {
        val copy=MotionEvent.obtain(event)
        copy.action=MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(copy)
        copy.recycle()
    }
    override fun onDetachedFromWindow() {
        spelling?.reset()
        super.onDetachedFromWindow()
    }
    private inner class DragKeys(prefs:FuxiPrefs,val submit:(String)->Unit) {
        private val dwell=prefs.number("spell_dwell",65).coerceIn(20,160)
        private val path=SpellPath(dwell)
        private val motion=prefs.flag("spell_motion")
        private val vibrate=prefs.flag("haptics")
        private val skin=KeyboardSkin(prefs)
        private val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=16*density;textAlign=Paint.Align.CENTER }
        private var first=-1
        private var dragging=false
        private var x=0f
        private var y=0f
        private var downX=0f
        private var downY=0f
        private var hover=-1
        private val settle=Runnable { if(dragging) update(android.os.SystemClock.uptimeMillis(),false) }
        private fun letter(i:Int)=page[cells[i].pos].main
        private fun target(inset:Float):Int {
            val i=cells.indexOfLast {
                val a=(it.right-it.left)*inset
                val b=(it.bottom-it.top)*inset
                x>=it.left+a && x<it.right-a && y>=it.top+b && y<it.bottom-b
            }
            return if(i>=0 && letter(i).singleOrNull()?.let { it in 'a'..'z' }==true) i else -1
        }
        private fun land(i:Int) {
            val key=getChildAt(i) ?: return
            key.animate().cancel()
            key.isPressed=false
            key.animate().translationX(0f).translationY(0f).translationZ(0f).scaleX(1f).scaleY(1f)
                .setDuration(if(motion) 155L else 0L)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        private fun lift() {
            val key=getChildAt(path.current)
            key.animate().cancel()
            key.isPressed=true
            key.translationZ=density*10
            if(motion) key.animate().scaleX(1.16f).scaleY(1.16f).setDuration(85L).start()
        }
        private fun update(time:Long,release:Boolean) {
            val index=target(if(release) 0f else .12f)
            if(index!=hover) {
                hover=index
                removeCallbacks(settle)
                if(index>=0 && !release) postDelayed(settle,dwell.toLong())
            }
            val old=path.current
            if(path.move(index,if(index<0) "" else letter(index),time,release)) {
                land(old)
                lift()
                if(vibrate) performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            }
            val key=getChildAt(path.current)
            key.translationX=x-key.left-key.width/2f
            key.translationY=y-key.top-key.height/2f-16*density
            invalidate()
        }
        fun reset() {
            first=-1
            hover=-1
            removeCallbacks(settle)
            if(dragging) land(path.current)
            dragging=false
            invalidate()
        }
        fun touch(e:MotionEvent):Boolean {
            x=e.x;y=e.y
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    reset()
                    first=target(0f)
                    downX=x;downY=y
                }
                MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN -> {
                    val consume=dragging
                    reset()
                    return consume
                }
                MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP -> if(first>=0) {
                    if(!dragging) {
                        if(e.eventTime-e.downTime>=ViewConfiguration.getLongPressTimeout()) { first=-1;return false }
                        if(kotlin.math.hypot(x-downX,y-downY)<10*density) return false
                        cancelChild(e)
                        path.start(first,letter(first))
                        dragging=true
                        lift()
                    }
                    val release=e.actionMasked==MotionEvent.ACTION_UP
                    update(e.eventTime,release)
                    if(release) {
                        val code=path.code
                        reset()
                        if(x in 0f..width.toFloat() && y in 0f..height.toFloat()) submit(code)
                    }
                    return true
                }
            }
            return false
        }
        fun draw(canvas:Canvas) {
            if(!dragging) return
            val text=path.code.takeLast(16)
            val half=brush.measureText(text)/2+12*density
            val cx=x.coerceIn(half,maxOf(half,width-half))
            val cy=if(y<82*density) y+48*density else y-68*density
            brush.color=skin.primary
            canvas.drawRoundRect(cx-half,cy-14*density,cx+half,cy+14*density,12*density,12*density,brush)
            brush.color=skin.onPrimary
            canvas.drawText(text,cx,cy-(brush.ascent()+brush.descent())/2,brush)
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
