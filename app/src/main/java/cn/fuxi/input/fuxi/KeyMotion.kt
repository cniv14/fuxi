package cn.fuxi.input.fuxi

import android.app.ActivityManager
import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import kotlin.math.*

/** One paint kit per keyboard. Only the pressed view schedules a bounded pulse. */
internal class KeyMotion private constructor(private val mode:Int,private val dark:Boolean,
                                         private val d:Float,private val radius:Float,private val simple:Boolean){
    companion object {
        const val PREF="builtin_key_motion"
        val titles=listOf("关闭","水晶","果冻","液态玻璃")
        fun create(c:Context,p:FuxiPrefs,simple:Boolean,dark:Boolean):KeyMotion? {
            val mode=p.number(PREF,0)
            if(mode !in 1..3 || InterfaceState.owner(c)!=null || InterfaceState.mixed(c))return null
            if(!runCatching {
                !c.getSystemService(ActivityManager::class.java).let { it==null || it.isLowRamDevice } &&
                    if(Build.VERSION.SDK_INT>=26) android.animation.ValueAnimator.areAnimatorsEnabled()
                    else Settings.Global.getFloat(c.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f)>0f
            }.getOrDefault(false))return null
            val d=c.resources.displayMetrics.density
            return KeyMotion(mode,dark,d,(if(simple)6 else p.number("radius",9))*d,simple)
        }
    }
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix=Matrix()
    private val shine=LinearGradient(0f,0f,1f,.42f,
        intArrayOf(0x001cdcff,0x552be1ff,0x88ffffff.toInt(),0x00ffffff,0x445696ff,0x00ffffff),
        if(mode==1)floatArrayOf(0f,.27f,.3f,.32f,.64f,1f) else floatArrayOf(0f,.19f,.43f,.68f,.84f,1f),
        Shader.TileMode.CLAMP)

    fun begin(view:View):Long {
        if(!view.isShown || view.windowVisibility!=View.VISIBLE ||
            (Build.VERSION.SDK_INT>=26 && !android.animation.ValueAnimator.areAnimatorsEnabled()))return 0
        view.invalidate()
        return SystemClock.uptimeMillis()
    }

    inline fun draw(view:View,canvas:Canvas,start:Long,face:()->Unit){
        val age=SystemClock.uptimeMillis()-start
        if(start==0L || age !in 0L..359L || !view.isShown || view.windowVisibility!=View.VISIBLE){
            face()
            return
        }
        val t=age/360f
        val w=view.width.toFloat()
        val h=view.height.toFloat()
        val pulse=keyPulse(mode,t)
        val save=canvas.save()
        canvas.scale(1f+pulse*.038f,1f-pulse*.115f,w/2,h/2)
        face()
        if(mode!=2){
            val gap=if(simple)2*d else minOf(2.65f*d,w*.077f,h*.07f)
            val y=if(simple)3*d else gap
            val r=minOf(radius,w*.5f,h*.5f)
            val fade=(1f-t)*(if(dark)1f else .84f)
            matrix.setScale(w,h)
            matrix.postTranslate(w*(t*1.9f-.66f),if(mode==3)h*.18f*pulse else 0f)
            shine.setLocalMatrix(matrix)
            paint.style=Paint.Style.FILL
            paint.shader=shine
            paint.alpha=(190*fade).toInt()
            canvas.drawRoundRect(gap,y,w-gap,h-y,r,r,paint)
            paint.shader=null
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=d*(if(mode==1)1.35f else .85f)
            paint.color=if(dark)Color.WHITE else 0xff339ada.toInt()
            paint.alpha=(195*fade).toInt()
            canvas.drawRoundRect(gap,y,w-gap,h-y,r,r,paint)
        }
        canvas.restoreToCount(save)
        view.postInvalidateDelayed(24L)
    }
}
