package cn.fuxi.input.fuxi

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/** One native animation at a time. No page, script runtime, callbacks or event history. */
internal class PackCanvas(context:Context,private val wall:PackWall):View(context) {
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color=wall.accent
        strokeWidth=2*resources.displayMetrics.density
    }
    private var effect:PackEffect?=null
    private var start=0L
    private var x=0f
    private var y=0f
    private var first=true

    fun event(name:String,px:Float=width*.5f,py:Float=height*.5f){
        effect=wall.effects[name] ?: return
        x=px
        y=py
        start=SystemClock.uptimeMillis()
        invalidate()
    }
    override fun onConfigurationChanged(config:Configuration){
        super.onConfigurationChanged(config)
        event("theme")
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
        event("resize")
        if(first){first=false;event("show")}
    }
    override fun onWindowVisibilityChanged(visibility:Int){
        super.onWindowVisibilityChanged(visibility)
        if(visibility==VISIBLE && width>0)event("show")
        else { effect=null;start=0L }
        invalidate()
    }
    override fun onDraw(canvas:Canvas){
        if(!isShown || windowVisibility!=VISIBLE)return
        val current=effect
        val t=if(current==null)1f else ((SystemClock.uptimeMillis()-start).toFloat()/current.duration).coerceIn(0f,1f)
        if(current==null || t>=1f){
            if("idle" !in wall.effects)return
            event("idle")
            return
        }
        paintEffect(canvas,current,t,x,y)
        postInvalidateDelayed(34L)
    }
    fun sample(canvas:Canvas){
        val fx=wall.effects["press"] ?: wall.effects["idle"] ?: wall.effects.values.firstOrNull() ?: return
        paintEffect(canvas,fx,.42f,width*.5f,height*.6f)
    }
    private fun paintEffect(canvas:Canvas,current:PackEffect,t:Float,x:Float,y:Float){
        val r=(.04f+current.reach*.01f*t)*minOf(width,height)
        brush.alpha=((1-t)*if(current.shape=="pulse") 120 else 225).toInt()
        brush.style=if(current.shape=="ring") Paint.Style.STROKE else Paint.Style.FILL
        if(current.shape=="spark")repeat(8){ i ->
            val a=i*Math.PI/4
            canvas.drawCircle(x+r*cos(a).toFloat(),y+r*sin(a).toFloat(),brush.strokeWidth*2,brush)
        } else canvas.drawCircle(x,y,r,brush)
    }
}
