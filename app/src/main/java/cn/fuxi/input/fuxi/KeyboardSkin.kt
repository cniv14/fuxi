package cn.fuxi.input.fuxi

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.graphics.ColorUtils

/** Shared color roles for the editor, toolbar, panels and keyboard. */
internal class KeyboardSkin(prefs:FuxiPrefs) {
    val base=prefs.color(0)
    val surface=prefs.color(1)
    val ink=prefs.color(2)
    val accent=prefs.color(4)
    val dark=ColorUtils.calculateLuminance(surface)<.42
    val edge=alpha(ink,if(dark) 28 else 24)
    val muted=mix(ink,surface,.22f)
    val tint=if(dark) floatArrayOf(.13f,.045f) else floatArrayOf(.09f,.015f)
    val colors=if(dark) intArrayOf(0xff87caff.toInt(),0xff78e7cb.toInt(),0xffc0afff.toInt(),
        0xffffc782.toInt(),0xff8acbff.toInt(),0xffff9dbb.toInt(),0xffa4dfcd.toInt(),0xff92d6ff.toInt(),ink)
        else intArrayOf(0xff2168b0.toInt(),0xff0c8069.toInt(),0xff7552be.toInt(),0xffad5613.toInt(),
            0xff3767b7.toInt(),0xffb34270.toInt(),0xff13725e.toInt(),0xff176499.toInt(),ink)
    fun mix(from:Int,to:Int,ratio:Float)=ColorUtils.blendARGB(from,to,ratio)
    fun alpha(color:Int,value:Int)=ColorUtils.setAlphaComponent(color,value)
    fun backdrop()=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(
        mix(base,colors[0],.10f),mix(base,if(dark) Color.BLACK else colors[1],if(dark) .28f else .055f),mix(base,colors[2],.13f)))
    fun toolbar(index:Int,d:Float,active:Boolean):GradientDrawable {
        val tintColor=colors[index.coerceIn(colors.indices)]
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(
            mix(surface,tintColor,if(active) .26f else tint[0]),mix(surface,tintColor,if(active) .16f else tint[1]))).apply {
            cornerRadius=12*d
            setStroke((d*.65f).toInt().coerceAtLeast(1),if(active) alpha(tintColor,145) else edge)
        }
    }
}
