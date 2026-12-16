package cn.fuxi.input.fuxi

import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.core.widget.doAfterTextChanged

/** HSV field and hue rail, with a synchronized exact hex input. */
internal fun chooseColor(context:Context,title:String,initial:Int,save:(Int)->Unit) {
    val d=context.resources.displayMetrics.density
    fun dp(n:Int)=(d*n+.5f).toInt()
    val hsv=FloatArray(3)
    Color.colorToHSV(initial,hsv)
    val swatch=GradientDrawable().apply { setColor(initial); cornerRadius=dp(10).toFloat() }
    val field=EditText(context).apply {
        setSingleLine()
        setText(ThemeSpec.hex(initial))
        selectAll()
        hint="#RRGGBB"
    }
    var writing=false
    val picker=object:View(context) {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        val hue=IntArray(7) { Color.HSVToColor(floatArrayOf(it*60f,1f,1f)) }
        var rail=false
        override fun onDraw(canvas:Canvas) {
            val left=dp(10).toFloat()
            val right=width-left
            val bottom=height-dp(50).toFloat()
            val full=Color.HSVToColor(floatArrayOf(hsv[0],1f,1f))
            paint.style=Paint.Style.FILL
            paint.shader=LinearGradient(left,0f,right,0f,Color.WHITE,full,Shader.TileMode.CLAMP)
            canvas.drawRoundRect(left,left,right,bottom,8*d,8*d,paint)
            paint.shader=LinearGradient(0f,left,0f,bottom,Color.TRANSPARENT,Color.BLACK,Shader.TileMode.CLAMP)
            canvas.drawRoundRect(left,left,right,bottom,8*d,8*d,paint)
            paint.shader=LinearGradient(left,0f,right,0f,hue,null,Shader.TileMode.CLAMP)
            val cy=height-21*d
            canvas.drawRoundRect(left,cy-8*d,right,cy+8*d,8*d,8*d,paint)
            paint.shader=null
            paint.style=Paint.Style.STROKE
            fun marker(x:Float,y:Float) {
                paint.color=0x80000000.toInt()
                paint.strokeWidth=4*d
                canvas.drawCircle(x,y,7*d,paint)
                paint.strokeWidth=2.25f*d
                paint.color=Color.WHITE
                canvas.drawCircle(x,y,7*d,paint)
            }
            marker(left+(right-left)*hsv[1],bottom-(bottom-left)*hsv[2])
            marker(left+(right-left)*hsv[0]/360f,cy)
        }
        override fun onTouchEvent(e:MotionEvent):Boolean {
            if(e.actionMasked==MotionEvent.ACTION_CANCEL) return true
            if(e.actionMasked==MotionEvent.ACTION_DOWN) {
                rail=e.y>=height-38*d
                parent.requestDisallowInterceptTouchEvent(true)
            }
            val x=((e.x-10*d)/(width-20*d)).coerceIn(0f,1f)
            if(rail) hsv[0]=x*359.99f else {
                hsv[1]=x
                hsv[2]=1-((e.y-10*d)/(height-60*d)).coerceIn(0f,1f)
            }
            val color=Color.HSVToColor(hsv)
            swatch.setColor(color)
            writing=true
            field.setText(ThemeSpec.hex(color))
            writing=false
            invalidate()
            return true
        }
    }
    field.doAfterTextChanged {
        if(!writing) runCatching { ThemeSpec.parse(it.toString()) }.onSuccess { color ->
            Color.colorToHSV(color,hsv)
            swatch.setColor(color)
            picker.invalidate()
        }
    }
    val body=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        setPadding(dp(14),0,dp(14),0)
        addView(picker,LinearLayout.LayoutParams(-1,dp(220)))
        addView(LinearLayout(context).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL
            addView(View(context).apply { background=swatch },LinearLayout.LayoutParams(dp(56),dp(38)))
            addView(field,LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(12) })
        })
    }
    val dialog=AlertDialog.Builder(context).setTitle(title).setView(ScrollView(context).apply { addView(body) })
        .setPositiveButton("应用",null).setNegativeButton("取消",null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val color=runCatching { ThemeSpec.parse(field.text.toString()) }.getOrNull()
        if(color==null) field.error="请输入六位十六进制色值" else { save(color); dialog.dismiss() }
    }
}

internal class KeySample(context:Context):View(context) {
    private val painter=KeyPainter(context)
    private val keys=listOf(Key("q","1","!"),Key("w","2","@"),Key("e","3","#"),Key(" ","↑","↓",2.5f),Key("⌫"),Key("↵"))
    private val sample=KeyPage(listOf(KeyRow(keys)))
    init { background=painter.skin.backdrop().apply { cornerRadius=12*resources.displayMetrics.density } }
    override fun onDraw(canvas:Canvas) {
        for(slot in sample.slots(width,height)) {
            val key=sample[slot.pos]
            canvas.save()
            canvas.translate(slot.left.toFloat(),slot.top.toFloat())
            painter.drawKey(canvas,key,if(key.cursor) "拼音" else key.main,key.up,key.down,slot.right-slot.left,height,false)
            canvas.restore()
        }
    }
}
