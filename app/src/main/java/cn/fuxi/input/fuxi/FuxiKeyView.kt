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

internal class FuxiKeyView(private val board: FuxiKeyboard, private val key: Key) : View(board.context) {
    private val d = resources.displayMetrics.density
    private var startX = 0f
    private var startY = 0f
    private var held = false
    private var swipe = ""
    private var drag = CursorDrag(14f * d)
    private val hold = object : Runnable {
        override fun run() {
            if (!isPressed || drag.moved || swipe.isNotEmpty()) return
            if (key.hold.isNotEmpty()) {
                held=true
                if(board.haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                board.action(key.hold)
            } else if (key.main == "⌫" && key.more.isEmpty()) {
                held = true
                board.action("⌫")
                postDelayed(this, 65)
            } else if (key.more.isNotEmpty()) {
                held = true
                if (board.haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                board.showGroup(key.more,key.main.startsWith("letters:") && key.more==key.main.drop(8))
            }
        }
    }

    init {
        isFocusable = true
        contentDescription = listOf(key.caption.ifEmpty { board.label(key.main) },board.hint(key.up),board.hint(key.down)).joinToString(" ")
        setOnClickListener { board.action(key.main) }
    }

    override fun onDraw(canvas:Canvas) {
        board.painter.drawKey(canvas,key,key.caption.ifEmpty { board.label(key.main) },
            board.hint(key.up),board.hint(key.down),width,height,isPressed,board.shifted,swipe)
    }

    private fun track(event: MotionEvent) {
        val dx = event.x - startX
        val dy = event.y - startY
        if (held) {
            if (key.more.isNotEmpty()) board.trackGroup(this, event.x, event.y)
            return
        }
        if (key.cursor) {
            drag.move(dx, dy, board::cursor)
            if (drag.moved) removeCallbacks(hold)
        } else {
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
                cancel()
                when {
                    held -> board.releaseGroup()
                    drag.moved -> Unit
                    swipe.isNotEmpty() -> board.action(swipe)
                    abs(event.x - startX) < width && abs(event.y - startY) < height -> performClick()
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
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val icons=mapOf("⌫" to R.drawable.ic_baseline_backspace_24,"↵" to R.drawable.ic_baseline_keyboard_return_24)
        .mapValues { context.getDrawable(it.value)?.mutate()?.apply { setTint(Color.WHITE) } }
    fun drawKey(canvas: Canvas,key:Key,mainText:String,upText:String,downText:String,
                width:Int,height:Int,isPressed:Boolean=false,shifted:Boolean=false,swipe:String="") {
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
            key.main == "↵" -> 0xff6097f6.toInt()
            key.main in listOf("⌫", "123", "ABC") -> 0xf0333540.toInt()
            else -> 0x98132243.toInt()
        }
        canvas.drawRoundRect(gap, gap, w - gap, h - gap, radius, radius, paint)
        fun draw(text: String, x: Float, y: Float, size: Float, bright: Boolean = false) {
            if (text.isEmpty()) return
            paint.color = if (bright) 0xff6ef5de.toInt() else Color.WHITE
            paint.textSize = size
            val tw = paint.measureText(text)
            val available=(w-2*gap-if(key.cursor && key.caption.isEmpty() && w>52*d && x==cx) 32*d else 2*d).coerceAtLeast(d)
            if (tw>available) paint.textSize *= available/tw
            canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint)
        }
        val hint = minOf(10f * d, h * .148f)
        val main = minOf(25f * d, h * .405f)
        if(key.main in listOf("分词","锁定") && mainText.length==2 && w<32*d) {
            draw(mainText.take(1),cx,h*.36f,main*.52f)
            draw(mainText.takeLast(1),cx,h*.64f,main*.52f)
        } else if (icon == null) draw(mainText, cx, cy, main) else {
            val r = minOf(main * .57f, w * .34f)
            icon.setBounds((cx-r).toInt(), (cy-r).toInt(), (cx+r).toInt(), (cy+r).toInt())
            icon.draw(canvas)
        }
        draw(upText, cx, .19f * h, hint, swipe == key.up && isPressed)
        draw(downText, cx, .81f * h, hint, swipe == key.down && isPressed)
        if (key.cursor && key.caption.isEmpty() && w>52*d) {
            draw("←", gap + 11*d, cy, hint * 1.4f)
            draw("→", w - gap - 11*d, cy, hint * 1.4f)
        }
    }

}
