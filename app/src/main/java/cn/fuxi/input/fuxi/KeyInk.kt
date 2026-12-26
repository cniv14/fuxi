package cn.fuxi.input.fuxi

import android.graphics.*

// Operate on the destination under the glyph. No screen capture or wallpaper sampling.
internal fun Canvas.drawKeyInk(text:String,x:Float,y:Float,p:Paint,inverse:Boolean) {
    if(!inverse || android.os.Build.VERSION.SDK_INT<29){
        drawText(text,x,y,p)
        return
    }
    val old=p.color
    val mode=p.blendMode
    val width=p.strokeWidth
    val style=p.style
    try {
        p.color=Color.WHITE
        p.blendMode=BlendMode.DIFFERENCE
        drawText(text,x,y,p)
        // Steepen the inverted response around middle grey while retaining hue.
        p.blendMode=BlendMode.COLOR_DODGE
        p.color=0xff737373.toInt()
        drawText(text,x,y,p)
        p.blendMode=BlendMode.COLOR_BURN
        p.color=0xff5d5d5d.toInt()
        drawText(text,x,y,p)
        p.blendMode=BlendMode.SRC_OVER
        p.style=Paint.Style.STROKE
        p.strokeWidth=(p.textSize*.022f).coerceIn(.7f,1.6f)
        p.color=0x86000000.toInt()
        drawText(text,x,y,p)
    }finally{
        p.style=style
        p.strokeWidth=width
        p.blendMode=mode
        p.color=old
    }
}
