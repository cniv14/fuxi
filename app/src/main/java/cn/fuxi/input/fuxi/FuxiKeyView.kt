package cn.fuxi.input.fuxi

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import cn.fuxi.R
import android.view.HapticFeedbackConstants

internal class FuxiKeyView(private val board: FuxiKeyboard, private val key: Key,private val usage:KeyUsage) : View(board.context) {
    private val d = resources.displayMetrics.density
    private var startX = 0f
    private var startY = 0f
    private var orbit:Orbit?=null
    private var held = false
    private var swipe = ""
    private var drag = CursorDrag(14f * d)
    private val hold = object : Runnable {
        override fun run() {
            if (!isPressed || drag.moved || swipe.isNotEmpty()) return
            if(key.holdAction=="disabled") return
            if (key.holdAction.isNotEmpty()) {
                held=true
                if(board.haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                board.action(key.holdAction)
            } else if (key.main == "⌫" && key.more.isEmpty()) {
                held = true
                board.action("⌫")
                postDelayed(this, 65)
            } else if (key.more.isNotEmpty()) {
                held = true
                val letters=key.main.startsWith("letters:") && key.more==key.main.drop(8)
                orbit=board.symbolWheel(this@FuxiKeyView,startX,startY,key)
                if(orbit==null) {
                    if(board.haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    board.showGroup(key.more,letters)
                }
            }
        }
    }

    init {
        isFocusable = true
        contentDescription = listOf(key.caption.ifEmpty { board.label(key.main) },board.hint(key.up),board.hint(key.down)).joinToString(" ")
        setOnClickListener { board.action(key.main) }
    }

    override fun onDraw(canvas:Canvas) {
        val title=if(key.main==" " && key.caption=="空格" && board.label(" ")=="EN") "EN" else key.caption.ifEmpty { board.label(key.main) }
        board.painter.drawKey(canvas,key,title,
            board.hint(key.up),board.hint(key.down),width,height,isPressed,board.shifted,swipe)
    }

    private fun track(event: MotionEvent) {
        val dx = event.x - startX
        val dy = event.y - startY
        if (held) {
            if(orbit!=null) orbit?.move(event)
            else if (key.more.isNotEmpty()) board.trackGroup(this, event.x, event.y)
            return
        }
        if (key.cursor) {
            drag.move(dx, dy, board::cursor)
            if (drag.moved || maxOf(abs(dx),abs(dy))>8*d) removeCallbacks(hold)
        } else {
            if(key.more.isNotEmpty() && swipe.isEmpty()) {
                val direction=swipeDirection(dx,dy,d,board.upLevel,board.downLevel)
                if(direction>=0) {
                    orbit=board.symbolWheel(this,startX,startY,key,direction)
                    if(orbit!=null) {
                        removeCallbacks(hold)
                        held=true
                        return
                    }
                }
            }
            val next = key.swipe(dx,dy,d,board.upLevel,board.downLevel)
            if (next.isNotEmpty()) {
                removeCallbacks(hold)
                swipe = next
                invalidate()
            } else if (abs(dx) > 12 * d) removeCallbacks(hold)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                board.keyDown(usage)
                board.effect(this,"",false)
                startX = event.x
                startY = event.y
                held = false
                swipe = ""
                drag = CursorDrag(14 * d)
                isPressed = true
                if (board.haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                board.dismissGroup()
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (isPressed) track(event)
            MotionEvent.ACTION_UP -> {
                if (!isPressed) return true
                track(event)
                val menu=orbit
                orbit=null
                cancel()
                when {
                    menu!=null -> menu.close(true)
                    held -> board.releaseGroup()
                    drag.moved -> Unit
                    swipe.isNotEmpty() -> board.action(swipe)
                    abs(event.x - startX) < width && abs(event.y - startY) < height -> {
                        board.effect(this,key.main,true)
                        performClick()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                cancel()
                board.dismissGroup()
            }
        }
        return true
    }

    fun cancel() {
        orbit?.close()
        orbit=null
        isPressed = false
        removeCallbacks(hold)
    }

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }
}

internal class KeyPainter(context:android.content.Context) {
    private val d=context.resources.displayMetrics.density
    private val prefs=FuxiPrefs(context)
    private val accent=prefs.color(4)
    private val active=prefs.color(3)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val icons=mapOf("⌫" to R.drawable.ic_baseline_backspace_24,"↵" to R.drawable.ic_baseline_keyboard_return_24)
        .mapValues { context.getDrawable(it.value)?.mutate()?.apply { setTint(Color.WHITE) } }
    fun drawKey(canvas: Canvas,key:Key,mainText:String,upText:String,downText:String,
                width:Int,height:Int,isPressed:Boolean=false,shifted:Boolean=false,swipe:String="") {
        val navigation=key.main=="Left" || key.main=="Right" || key.main=="Up" || key.main=="Down" || key.main=="Clipboard"
        val icon=if(key.caption.isEmpty()) icons[key.main] else null
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h / 2
        val gap = minOf(3f * d, w * .085f, h * .07f)
        val radius = minOf(8f * d, w * .18f)
        paint.color = 0x70000000
        canvas.drawRoundRect(gap, gap + d, w - gap, h - gap + d, radius, radius, paint)
        paint.color = when {
            isPressed || (key.main == "⇧" && shifted) -> 0xff397dbb.toInt()
            navigation -> active
            key.main == "↵" -> 0xff6097f6.toInt()
            key.main in listOf("⌫", "123", "ABC") -> 0xf0333540.toInt()
            else -> 0x98132243.toInt()
        }
        canvas.drawRoundRect(gap, gap, w - gap, h - gap, radius, radius, paint)
        fun draw(text: String, x: Float, y: Float, size: Float, bright: Boolean = false) {
            if (text.isEmpty()) return
            paint.color=when {
                bright -> 0xff6ef5de.toInt()
                navigation && !isPressed -> accent
                y==cy || key.main in listOf("分词","锁定") -> Color.WHITE
                else -> 0xffc6d7ee.toInt()
            }
            paint.textSize = size
            val tw = paint.measureText(text)
            val available=(w-2*gap-if(key.cursor && key.caption.isEmpty() && w>52*d && x==cx) 32*d else 2*d).coerceAtLeast(d)
            if (tw>available) paint.textSize *= available/tw
            canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint)
        }
        val hint = minOf(10f * d, h * .148f)
        val main = if(key.caption.isNotEmpty() && mainText.length>1) minOf(17f*d,h*.34f) else minOf(25f*d,h*.405f)
        if(key.main in listOf("分词","锁定") && mainText.length==2 && w<32*d) {
            draw(mainText.take(1),cx,h*.36f,main*.52f)
            draw(mainText.takeLast(1),cx,h*.64f,main*.52f)
        } else if (icon == null) draw(mainText, cx, cy, main) else {
            val r = minOf(main * .57f, w * .34f)
            icon.setBounds((cx-r).toInt(), (cy-r).toInt(), (cx+r).toInt(), (cy+r).toInt())
            icon.draw(canvas)
        }
        draw(key.upperCaption ?: upText, cx, .19f * h, hint, swipe == key.up && isPressed)
        draw(key.lowerCaption ?: downText, cx, .81f * h, hint, swipe == key.down && isPressed)
        if (key.cursor && key.caption.isEmpty() && w>52*d) {
            draw("←", gap + 11*d, cy, hint * 1.4f)
            draw("→", w - gap - 11*d, cy, hint * 1.4f)
        }
    }

}
