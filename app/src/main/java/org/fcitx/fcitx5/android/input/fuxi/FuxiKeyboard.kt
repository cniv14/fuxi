package org.fcitx.fcitx5.android.input.fuxi

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import java.io.FileInputStream
import java.nio.channels.FileChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.utils.AppUtil

internal class FuxiKeyboard(
    private val ime: FcitxInputMethodService,
    wallpaper: Boolean,
    private val openPanel: (String) -> Unit
) : LinearLayout(ime) {
    companion object {
        fun supports(info: EditorInfo): Boolean {
            if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
            return when (info.inputType and InputType.TYPE_MASK_VARIATION) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI -> false
                else -> true
            }
        }
    }

    private val prefs = FuxiPrefs(ime)
    private val d = resources.displayMetrics.density
    private fun dp(value: Int) = (value * d + .5f).toInt()
    private val strip = LinearLayout(ime)
    private val rows = LinearLayout(ime).apply { orientation = VERTICAL }
    private val keys = mutableListOf<FuxiKeyView>()
    private var scheme = prefs.scheme
    private var full = prefs.full
    private var numbers = false
    private var pending = ""
    private val fixed = mutableListOf<Segment>()
    private val composing get() = pending.isNotEmpty() || fixed.isNotEmpty()
    private var choices: Choices? = null
    private var initJob: Job? = null
    private var lookupJob: Job? = null
    private var loaded = false
    private val deferredInput = ArrayDeque<() -> Unit>()
    private var group = false
    private var highlighted: View? = null
    var shifted = false
        private set

    init {
        orientation = VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        isClickable = true
        setPadding(dp(4), 0, dp(4), dp(2))
        // Retain the user's Fcitx wallpaper underneath the translucent key caps.
        if (wallpaper) setBackgroundColor(0x30132753)
        else background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff345386.toInt(), 0xff22284d.toInt(), 0xff443758.toInt()))
        addView(strip, LayoutParams(-1, dp(44)))
        addView(rows, LayoutParams(-1, 0, 1f))
        buildRows()
    }

    fun start() {
        reset()
        if (numbers) {
            numbers = false
            buildRows()
        }
        if (loaded || initJob?.isActive == true) return
        initJob = ime.lifecycleScope.launch {
            try {
                FuxiEngine.prepare {
                    fun raw(id: Int) = resources.openRawResource(id).use { it.readBytes() }
                    val buffer = resources.openRawResourceFd(R.raw.fuxi_pinyin).use { fd ->
                        FileInputStream(fd.fileDescriptor).channel.use {
                            it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                        }
                    }
                    FuxiEngine.Tables(raw(R.raw.fuxi_wubi86), buffer, raw(R.raw.fuxi_english),
                        raw(R.raw.fuxi_student))
                }
                loaded = true
                refresh()
                while (deferredInput.isNotEmpty()) deferredInput.removeFirst().invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                android.util.Log.e("Fuxi", "Loading local dictionaries failed", e)
                Toast.makeText(ime, "伏羲词库加载失败，已切回原键盘", Toast.LENGTH_LONG).show()
                openPanel("fallback")
            }
        }
    }

    fun reset() {
        deferredInput.clear()
        keys.forEach { it.cancel() }
        pending = ""
        fixed.clear()
        shifted = false
        group = false
        highlighted = null
        refresh()
    }

    override fun onDetachedFromWindow() {
        initJob?.cancel()
        lookupJob?.cancel()
        super.onDetachedFromWindow()
    }

    private fun buildRows() {
        rows.removeAllViews()
        keys.clear()
        (if (numbers) FuxiLayout.numbers else FuxiLayout.rows).forEachIndexed { i, row ->
            val line = LinearLayout(ime).apply { isMotionEventSplittingEnabled = true }
            fun indent() = line.addView(View(ime), LayoutParams(0, -1, .5f))
            if (i == 1) indent()
            for (key in row) {
                val view = FuxiKeyView(this, key)
                keys.add(view)
                line.addView(view, LayoutParams(0, -1, key.width))
            }
            if (i == 1) indent()
            rows.addView(line, LayoutParams(-1, 0, 1f))
        }
    }

    fun label(key: String) = when (key) {
        " " -> scheme.label
        "，" -> if (full || scheme != Scheme.English && !numbers) "，" else ","
        "。" -> if (full || scheme != Scheme.English && !numbers) "。" else "."
        else -> if (shifted) key.uppercase() else key
    }

    private fun refresh() {
        lookupJob?.cancel()
        choices = null
        keys.forEach { it.invalidate() }
        render()
        if (pending.isEmpty() || !loaded) return
        val input = pending
        val mode = scheme
        val student = prefs.student
        lookupJob = ime.lifecycleScope.launch {
            val decoded = withContext(Dispatchers.Default) { FuxiEngine.lookup(input, mode, student) }
            choices = decoded
            render()
        }
    }

    private fun current() = choices ?: FuxiEngine.lookup(pending, scheme, prefs.student)
    private fun fixedText() = fixed.joinToString("") { it.text }

    private fun commit(raw: Boolean = false) {
        if (!composing) return
        val text = if (raw) fixed.joinToString("") { it.code } + pending
            else fixedText() + if (pending.isEmpty()) "" else current().text
        fixed.clear()
        pending = ""
        ime.commitText(text)
        refresh()
    }

    private fun lock(part: Segment, finish: Boolean) {
        if (!pending.startsWith(part.code)) return
        fixed.add(part)
        pending = pending.drop(part.code.length)
        if (finish && pending.isEmpty()) commit() else refresh()
    }

    fun cursor(direction: Direction) {
        if (!loaded && composing) {
            deferredInput.add { cursor(direction) }
            return
        }
        commit()
        ime.sendDownUpKeyEvents(when (direction) {
            Direction.Left -> KeyEvent.KEYCODE_DPAD_LEFT
            Direction.Right -> KeyEvent.KEYCODE_DPAD_RIGHT
            Direction.Up -> KeyEvent.KEYCODE_DPAD_UP
            Direction.Down -> KeyEvent.KEYCODE_DPAD_DOWN
        })
    }

    fun action(key: String) {
        // If the first space arrives during cold start, preserve both key order and composition.
        if (!loaded && (deferredInput.isNotEmpty() || (composing && key !in listOf("⌫", "Esc", "↵", "⇧")
                    && !(key.length == 1 && key[0] in 'a'..'z')))) {
            deferredInput.add { action(key) }
            return
        }
        when {
            key.length == 1 && key[0] in 'a'..'z' -> {
                if (pending.length >= 48) commit()
                pending += label(key)
                shifted = false
                refresh()
            }
            key == "⇧" -> {
                shifted = !shifted
                keys.forEach { it.invalidate() }
            }
            key == "⌫" -> {
                when {
                    pending.isNotEmpty() -> pending = pending.dropLast(1)
                    fixed.isNotEmpty() -> pending = fixed.removeAt(fixed.lastIndex).code
                    else -> return ime.handleBackspaceDirectly()
                }
                refresh()
            }
            key == "Esc" && composing -> reset()
            key == " " && composing -> commit()
            key == "↵" && composing -> commit(raw = true)
            key == "Tab" && pending.isNotEmpty() -> lock(current().sentence.first(), false)
            key == ";" && pending.isNotEmpty() -> {
                fixed.addAll(current().sentence)
                pending = ""
                refresh()
            }
            key == "`" && pending.isNotEmpty() && !pending.endsWith("`") -> {
                pending += key
                refresh()
            }
            key == "123" || key == "ABC" -> {
                numbers = !numbers
                buildRows()
            }
            else -> {
                commit()
                when (key) {
                    "↵" -> ime.handleReturnKey()
                    "Tab" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_TAB)
                    "Esc" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_ESCAPE)
                    "Del" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_FORWARD_DEL)
                    "Home" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_MOVE_HOME)
                    "End" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_MOVE_END)
                    "Undo", "Redo" -> ime.sendCombinationKeyEvents(KeyEvent.KEYCODE_Z,
                        ctrl = true, shift = key == "Redo")
                    "Sel" -> ime.currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
                    "Cut" -> ime.currentInputConnection?.performContextMenuAction(android.R.id.cut)
                    "Copy" -> ime.currentInputConnection?.performContextMenuAction(android.R.id.copy)
                    "Paste" -> ime.currentInputConnection?.performContextMenuAction(android.R.id.paste)
                    "Edit" -> openPanel("cursor_move")
                    "Emoji", "符号" -> openPanel(key)
                    "，", "。" -> ime.commitText(label(key))
                    else -> ime.commitText(if (full && key.length == 1 && key[0] in '!'..'~'
                        && !key[0].isLetterOrDigit() && key != "," && key != ".")
                        (key[0] + 0xfee0).toString() else key)
                }
            }
        }
    }

    private fun tile(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 11 * d
    }

    private fun textButton(label: String, size: Float = 16f, click: () -> Unit) =
        TextView(ime).apply {
            text = label
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setOnClickListener { click() }
        }

    private fun button(view: View, weight: Float = 1f) {
        view.background = tile(0xad18284c.toInt())
        strip.addView(view, LayoutParams(0, -1, weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
    }

    private fun icon(id: Int, description: String, click: () -> Unit) {
        button(ImageView(ime).apply {
            contentDescription = description
            setImageResource(id)
            setColorFilter(Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { click() }
        })
    }

    private fun toolbar() {
        icon(R.drawable.ic_baseline_language_24, "切换输入法") {
            ime.getSystemService(InputMethodManager::class.java).showInputMethodPicker()
        }
        button(textButton("↻", 24f) { nextScheme() }.apply {
            contentDescription = "切换输入方案"
            setOnLongClickListener { showGroup(""); true }
        })
        icon(R.drawable.ic_baseline_settings_24, "伏羲鹅设置") { AppUtil.launchMainToKeyboard(ime) }
        icon(R.drawable.ic_clipboard, "剪贴板") { openPanel("clipboard") }
        icon(R.drawable.ic_baseline_palette_24, "主题") { openPanel("theme") }
        button(textButton(if (full) "全角" else "半角", 14f) {
            full = !full
            prefs.full = full
            refresh()
        }.apply {
            val badge = ime.getDrawable(if (full) R.drawable.fuxi_houtian else R.drawable.fuxi_xiantian)
            badge?.setBounds(0, 0, dp(15), dp(15))
            setCompoundDrawables(badge, null, null, null)
            setPadding(dp(4), 0, 0, 0)
        }, 1.55f)
        icon(R.drawable.ic_baseline_keyboard_arrow_down_24, "收起键盘") { ime.requestHideSelf(0) }
    }

    private fun nextScheme() = setMode(Scheme.entries[(scheme.ordinal + 1) % Scheme.entries.size])

    private fun setMode(mode: Scheme) {
        scheme = mode
        prefs.scheme = mode
        group = false
        buildRows()
        refresh()
    }

    private fun render() {
        if (group) return
        strip.removeAllViews()
        if (!composing) {
            toolbar()
            return
        }
        val line = LinearLayout(ime)
        val scroll = HorizontalScrollView(ime).apply {
            isHorizontalScrollBarEnabled = false
            background = tile(0xf41f2026.toInt())
            addView(line, LayoutParams(-2, -1))
        }
        strip.addView(scroll, LayoutParams(0, -1, 1f))
        fun candidate(part: Segment, active: Boolean, chosen: Boolean = false, onTap: () -> Unit) {
            val color = when (part.scheme) {
                "wubi86" -> 0xffffd38a.toInt()
                "english" -> 0xffbbaaff.toInt()
                else -> 0xff6ae7da.toInt()
            }
            val cell = LinearLayout(ime).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                minimumWidth = dp(40)
                setPadding(dp(7), 0, dp(7), 0)
                if (active) background = tile(0xff345455.toInt())
                setOnClickListener { onTap() }
            }
            fun labelRow(value: String, size: Float, tint: Int) = TextView(ime).apply {
                text = value
                textSize = size
                includeFontPadding = false
                gravity = Gravity.CENTER
                setTextColor(tint)
            }
            cell.addView(labelRow(part.code, 10f, color))
            cell.addView(labelRow(part.text, 18f, if (active || chosen) color else Color.WHITE).apply {
                paint.isUnderlineText = active
            })
            line.addView(cell, LayoutParams(-2, -1))
        }
        fixed.forEachIndexed { i, word ->
            candidate(word, false, true) {
                pending = fixed.drop(i).joinToString("") { it.code } + pending
                fixed.subList(i, fixed.size).clear()
                refresh()
            }
        }
        val decoded = choices
        if (decoded == null && pending.isNotEmpty()) {
            line.addView(textButton(pending) { commit(raw = true) }, LayoutParams(-2, -1))
        } else if (decoded != null) {
            decoded.sentence.forEachIndexed { i, word ->
                candidate(word, i == 0, true) {
                    if (i == 0) lock(word, true) else {
                        fixed.addAll(decoded.sentence.take(i))
                        pending = decoded.sentence.drop(i).joinToString("") { it.code }
                        refresh()
                    }
                }
            }
            line.addView(View(ime).apply { setBackgroundColor(0x66ffffff) },
                LayoutParams(dp(1), dp(28)).apply { gravity = Gravity.CENTER_VERTICAL })
            decoded.words.filter { it != decoded.sentence.first() }.take(30).forEach { part ->
                candidate(part, false) { lock(part, true) }
            }
        }
        strip.addView(textButton("×", 23f) { reset() }.apply {
            contentDescription = "取消编码"
            background = tile(0xad18284c.toInt())
        }, LayoutParams(dp(36), -1))
    }

    private fun literal(value: String) {
        if (!loaded && composing) {
            deferredInput.add { literal(value) }
        } else {
            commit()
            ime.commitText(value)
        }
    }

    fun showGroup(symbols: String) {
        group = true
        highlighted = null
        strip.removeAllViews()
        if (symbols.isEmpty()) {
            for (mode in Scheme.entries) {
                button(textButton(mode.label, 13f) { setMode(mode) }, if (mode == Scheme.Mixed) 1.5f else 1f)
            }
        } else {
            for (c in symbols) button(textButton(c.toString(), 20f) {
                dismissGroup()
                literal(c.toString())
            })
        }
        button(textButton("×", 22f) { dismissGroup() })
    }

    fun trackGroup(source: View, x: Float, y: Float) {
        if (!group) return
        val from = IntArray(2)
        val to = IntArray(2)
        source.getLocationOnScreen(from)
        strip.getLocationOnScreen(to)
        val tx = x + from[0] - to[0]
        val ty = y + from[1] - to[1]
        val next = if (ty in -dp(12).toFloat()..strip.height.toFloat())
            (0 until strip.childCount).map { strip.getChildAt(it) }.find { tx >= it.left && tx < it.right }
        else null
        if (highlighted == next) return
        highlighted?.background = tile(0xad18284c.toInt())
        highlighted = next
        next?.background = tile(0xff28776d.toInt())
    }

    fun releaseGroup() {
        highlighted?.performClick()
        highlighted = null
    }

    fun dismissGroup() {
        if (!group) return
        group = false
        highlighted = null
        render()
    }
}
