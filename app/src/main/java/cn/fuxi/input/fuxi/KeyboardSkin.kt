package cn.fuxi.input.fuxi

import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.core.graphics.ColorUtils

/** Shared color roles for the editor, toolbar, panels and keyboard. */
internal class KeyboardSkin(private val prefs:FuxiPrefs,private val simple:Boolean=prefs.flag("minimal_keyboard",false),private val previewColors:List<Int>?=null) {
    private fun tone(i:Int)=previewColors?.get(i) ?: if(simple) prefs.simpleColor(i) else prefs.color(i)
    val depth=if(simple) 0f else prefs.number(prefs.themeKey("gradient"),65).coerceIn(0,100)/100f
    val opacity=(prefs.number(prefs.themeKey("key_opacity"),89).coerceIn(0,100)*255+50)/100
    val base=tone(0)
    val surface=tone(1)
    val ink=tone(2)
    val accent=tone(4)
    val dark=ColorUtils.calculateLuminance(surface)<.42
    val edge=alpha(ink,if(dark) 28 else 24)
    val muted=mix(ink,surface,.22f)
    val tint=if(dark) floatArrayOf(.13f,.045f) else floatArrayOf(.09f,.015f)
    private val swatches=if(dark) intArrayOf(0xff87caff.toInt(),0xff78e7cb.toInt(),0xffc0afff.toInt(),
        0xffffc782.toInt(),0xff8acbff.toInt(),0xffff9dbb.toInt(),0xffa4dfcd.toInt(),0xff92d6ff.toInt(),ink)
        else intArrayOf(0xff2168b0.toInt(),0xff0c8069.toInt(),0xff7552be.toInt(),0xffad5613.toInt(),
            0xff3767b7.toInt(),0xffb34270.toInt(),0xff13725e.toInt(),0xff176499.toInt(),ink)
    val colors=IntArray(swatches.size) { if(simple) ink else mix(swatches[it],accent,if(it==8) 0f else .25f) }
    val primary=mix(accent,Color.BLACK,if(dark) .41f else .14f)
    val onPrimary=if(ColorUtils.calculateContrast(Color.WHITE,primary)>=4.5) Color.WHITE else Color.BLACK
    fun mix(from:Int,to:Int,ratio:Float)=ColorUtils.blendARGB(from,to,ratio)
    fun alpha(color:Int,value:Int)=ColorUtils.setAlphaComponent(color,value)
    fun backdrop()=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(
        mix(base,accent,.33f*depth),mix(base,colors[0],.12f*depth),
        mix(base,if(dark) Color.BLACK else Color.WHITE,.23f*depth),mix(base,colors[2],.32f*depth)))

    fun wallpaper(file:java.io.File):Drawable? {
        val image=BitmapFactory.decodeFile(file.path) ?: return null
        return object:Drawable() {
            private val brush=Paint(Paint.FILTER_BITMAP_FLAG)
            private val source=Rect()
            private val shade=Paint()
            override fun onBoundsChange(bounds:Rect) {
                if(bounds.isEmpty) return
                val scale=maxOf(bounds.width().toFloat()/image.width,bounds.height().toFloat()/image.height)
                val w=(bounds.width()/scale).toInt().coerceIn(1,image.width)
                val h=(bounds.height()/scale).toInt().coerceIn(1,image.height)
                val left=(image.width-w)/2
                val top=(image.height-h)/2
                source.set(left,top,left+w,top+h)
                shade.shader=LinearGradient(0f,bounds.top.toFloat(),0f,bounds.bottom.toFloat(),
                    alpha(base,(depth*28).toInt()),alpha(base,(depth*104).toInt()),Shader.TileMode.CLAMP)
            }
            override fun draw(canvas:Canvas) {
                canvas.drawBitmap(image,source,bounds,brush)
                canvas.drawRect(bounds,shade)
            }
            override fun setAlpha(value:Int) { brush.alpha=value; shade.alpha=value; invalidateSelf() }
            override fun setColorFilter(value:ColorFilter?) { brush.colorFilter=value; invalidateSelf() }
            override fun getOpacity()=PixelFormat.TRANSLUCENT
        }
    }
    fun toolbar(index:Int,d:Float,active:Boolean):GradientDrawable {
        if(simple) return GradientDrawable().apply {
            setColor(if(active) mix(surface,accent,if(dark) .33f else .18f) else surface)
            cornerRadius=6*d
        }
        val tintColor=colors[index.coerceIn(colors.indices)]
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(
            mix(surface,tintColor,if(active) .16f+.18f*depth else tint[1]+tint[0]*depth),mix(surface,tintColor,if(active) .16f else tint[1]))).apply {
            cornerRadius=12*d
            setStroke((d*.65f).toInt().coerceAtLeast(1),if(active) alpha(tintColor,145) else edge)
        }
    }
}
