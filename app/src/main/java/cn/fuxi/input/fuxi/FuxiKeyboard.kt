package cn.fuxi.input.fuxi

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.fuxi.R
import cn.fuxi.input.FuxiInputMethodService
import android.os.SystemClock
import android.graphics.drawable.BitmapDrawable
import java.io.File

internal class FuxiKeyboard(private val ime:FuxiInputMethodService) : LinearLayout(ime) {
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
    private val files=FuxiFiles(ime)
    private val profile=Profile.get(ime)
    private var modes=listOf(Mode("Mixed","全拼五笔",Scheme.Mixed))
    private var mode=modes.first()
    private val scheme get() = mode.scheme
    private var direct=false
    private var privateField=false
    private val personal get() = !direct && !privateField && !prefs.flag("private",false)
    val haptics get() = prefs.flag("haptics")
    private var full=false
    private var numbers=false
    private var pending=""
    private val fixed=mutableListOf<Segment>()
    private val composing get() = pending.isNotEmpty() || fixed.isNotEmpty()
    private var choices:Choices?=null
    private var original=emptyList<Segment>()
    private var lookupJob:Job?=null
    private var panel=false
    private var group=false
    private var highlighted:View?=null
    private val deferredInput=ArrayDeque<()->Unit>()
    private val waiting get() = pending.isNotEmpty() && choices==null
    private var page=0
    private var serial=0L
    private var elapsed=0L
    private var previous=0L
    private var edits=0
    private lateinit var preview:CompositionView
    private val header=FrameLayout(ime)
    var shifted=false
        private set

    init {
        orientation=VERTICAL
        layoutDirection=LAYOUT_DIRECTION_LTR
        isClickable=true
        setPadding(dp(4),dp(2),dp(4),dp(3))
        addView(header, LayoutParams(-1,-2))
        addView(rows,LayoutParams(-1,dp(236)))
    }

    fun start(info:EditorInfo) {
        finish()
        direct=!supports(info)
        privateField=info.imeOptions and 0x1000000 != 0
        numbers=info.inputType and InputType.TYPE_MASK_CLASS in listOf(
            InputType.TYPE_CLASS_PHONE,InputType.TYPE_CLASS_NUMBER,InputType.TYPE_CLASS_DATETIME)
        modes=files.modes()
        mode=modes.find { it.key==prefs.active } ?: modes.first()
        full=!direct && prefs.full
        val wallpaper=File(ime.filesDir,"wallpaper.jpg")
        background=if(wallpaper.isFile) BitmapDrawable(resources,wallpaper.path)
            else GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xff345386.toInt(),0xff22284d.toInt(),0xff443758.toInt()))
        rows.layoutParams=LayoutParams(-1,minOf(dp(prefs.number("height",236)),(resources.displayMetrics.heightPixels*.48f).toInt()))
        preview=CompositionView(ime,prefs)
        preview.render(emptyList(),"",null)
        header.removeAllViews()
        header.addView(preview,FrameLayout.LayoutParams(-1,-2))
        header.addView(strip,FrameLayout.LayoutParams(-1,-1))
        buildRows()
        refresh()
        if (!direct && scheme!=null) ime.lifecycleScope.launch {
            try { files.prepare() } catch (_:Exception) { /* Retried on first input. */ }
        }
    }

    fun finish() {
        serial++
        lookupJob?.cancel()
        deferredInput.clear()
        keys.forEach { it.cancel() }
        pending=""
        fixed.clear()
        original=emptyList()
        choices=null
        shifted=false
        group=false
        highlighted=null
        elapsed=0
        previous=0
        edits=0
        panel=false
        header.removeAllViews()
        strip.removeAllViews()
    }

    private fun reset() {
        pending=""
        fixed.clear()
        original=emptyList()
        group=false
        shifted=false
        deferredInput.clear()
        refresh()
    }

    override fun onDetachedFromWindow() {
        finish()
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
        " " -> if(direct) "ABC" else mode.label
        "，" -> if (full || !direct && scheme != Scheme.English && !numbers) "，" else ","
        "。" -> if (full || !direct && scheme != Scheme.English && !numbers) "。" else "."
        else -> if (shifted) key.uppercase() else key
    }


    private fun refresh() {
        serial++
        lookupJob?.cancel()
        choices=null
        page=0
        keys.forEach { it.invalidate() }
        render()
        if (pending.isEmpty()) return
        val ticket=serial
        val code=pending
        val selected=mode
        val mask=prefs.mask
        val english=prefs.number("english_case",4)
        val learn=personal && prefs.flag("learn")
        val namespace=prefs.namespace
        lookupJob=ime.lifecycleScope.launch {
            val result=try {
                withContext(Dispatchers.IO) {
                    val raw = if(selected.scheme==null) {
                        NativeRime.lookup(selected.root!!.path,selected.id,code)
                    } else {
                        files.prepare()
                        if(prefs.student) files.loadModel(prefs.modelId)
                        FuxiEngine.lookup(code,selected.scheme,prefs.student,mask,english,prefs.flag("gpu",false))
                    }
                    if(learn) profile.rank(namespace,code,raw) else raw
                }
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) {
                Toast.makeText(ime,"方案加载失败，可回车输入原码",Toast.LENGTH_SHORT).show()
                Choices(listOf(Segment(code,code,"raw")),emptyList())
            }
            if(ticket!=serial) return@launch
            choices=result
            if(fixed.isEmpty()) original=result.words.filter { it.scheme!="raw" }
            render()
            val queued=deferredInput.toList()
            deferredInput.clear()
            queued.forEach { it() }
        }
    }

    private fun record(parts:List<Segment>) {
        if(personal) profile.record(prefs,Record(System.currentTimeMillis(),elapsed,prefs.namespace,
            parts.joinToString("") { it.code },parts,original,edits))
        previous=SystemClock.elapsedRealtime()
        elapsed=0
        edits=0
    }

    private fun commit(raw:Boolean=false,partial:Boolean=false) {
        if (!composing) return
        if (partial && !raw && mode.scheme==null && pending.isNotEmpty()) {
            val first=choices!!.sentence.first()
            if(first.code.length<pending.length) { lock(first,false); return }
        }
        val code=fixed.joinToString("") { it.code }+pending
        val parts=if(raw) listOf(Segment(code,code,"raw")) else fixed+choices?.sentence.orEmpty().let { parts ->
            val tail=pending.drop(parts.sumOf { it.code.length })
            if(tail.isEmpty()) parts else parts+Segment(tail,tail,"raw")
        }
        val text=parts.joinToString("") { it.text }
        if(ime.commitText(text) && !raw) record(parts)
        if(raw) { elapsed=0; edits=0; previous=0 }
        fixed.clear()
        original=emptyList()
        pending=""
        refresh()
    }

    private fun lock(part:Segment,finish:Boolean) {
        if(part.code.isEmpty() || !pending.startsWith(part.code)) return
        fixed.add(part)
        pending=pending.drop(part.code.length)
        choices=null
        if(finish && pending.isEmpty()) commit() else refresh()
    }

    private fun edit(index:Int) {
        if(index<fixed.size) {
            pending=fixed.drop(index).joinToString("") { it.code }+pending
            fixed.subList(index,fixed.size).clear()
            refresh()
        } else choices?.let {
            val offset=index-fixed.size
            if(offset==0) lock(it.sentence.first(),true) else {
                val keep=it.sentence.take(offset)
                fixed.addAll(keep)
                pending=pending.drop(keep.sumOf { part -> part.code.length })
                refresh()
            }
        }
    }

    fun cursor(direction: Direction) {
        if (waiting || deferredInput.isNotEmpty()) {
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

        val letter=key.length==1 && key[0] in 'a'..'z'
        if (deferredInput.isNotEmpty() || (waiting && !(letter && pending.length<48) &&
                key !in listOf("⌫","Esc","↵","⇧"))) {
            deferredInput.add { action(key) }
            return
        }
        if (panel) { panel=false; buildRows() }
        val now=SystemClock.elapsedRealtime()
        if(now-previous in 1..5000) elapsed+=now-previous
        previous=now
        if(key=="⌫") edits++
        if(direct && letter) {
            ime.commitText(label(key))
            shifted=false
            keys.forEach { it.invalidate() }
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
                    else -> { record(emptyList()); return ime.handleBackspaceDirectly() }
                }
                refresh()
            }
            key == "Esc" && composing -> reset()
            key == " " && composing -> commit(partial=true)
            key == "↵" && composing -> commit(raw = true)
            key == "Tab" && pending.isNotEmpty() -> lock(choices!!.sentence.first(), false)
            scheme!=null && key == ";" && pending.isNotEmpty() -> {
                fixed.addAll(choices!!.sentence)
                pending = ""
                refresh()
            }
            (key=="`" || scheme==null && key=="'") && pending.isNotEmpty() && pending.length<48 && !pending.endsWith(key) -> {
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
        icon(R.drawable.ic_baseline_settings_24, "伏羲鹅设置") { ime.settings(-1) }
        icon(R.drawable.ic_clipboard, "粘贴剪贴板") { action("Paste") }
        icon(R.drawable.ic_baseline_palette_24, "主题") { ime.settings(0) }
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


    private fun openPanel(kind:String) {
        val items=when(kind) {
            "Emoji" -> "😀 😂 😊 🥰 😍 🤗 🤔 😅 😭 😎 😋 😴 😘 🙃 😡 🥺 👍 👏 🙏 🤝 💪 ✨ ❤️ 🎉 🔥 🌷 🌙 ☀️ 🐧 🪿"
            "符号" -> "， 。 、 ？ ！ ； ： … — · “ ” ‘ ’ （ ） 【 】 《 》 ～ ￥ @ # % & + = × ÷"
            else -> "Sel Copy Paste Cut Undo Redo Home End ← ↑ ↓ → Tab Del Esc"
        }
        panel=true
        rows.removeAllViews()
        val list=items.split(" ")+listOf("ABC")
        list.chunked((list.size+3)/4).forEach { row ->
            val line=LinearLayout(ime)
            for(item in row) line.addView(textButton(item,16f) {
                when(item) {
                    "ABC" -> { panel=false; buildRows() }
                    "←","↑","↓","→" -> cursor(Direction.entries[listOf("←","→","↑","↓").indexOf(item)])
                    else -> if(kind=="cursor_move") action(item) else literal(item)
                }
            }.apply { background=tile(0xad18284c.toInt()) },
                LayoutParams(0,-1,1f).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) })
            rows.addView(line,LayoutParams(-1,0,1f))
        }
    }

    private fun nextScheme() = setMode(modes[(modes.indexOf(mode)+1)%modes.size])
    private fun setMode(selected:Mode) {
        mode=selected
        prefs.active=mode.key
        group=false
        buildRows()
        refresh()
    }

    private fun render() {
        if(group) return
        strip.removeAllViews()
        preview.visibility=if(composing) VISIBLE else INVISIBLE
        strip.visibility=if(composing) INVISIBLE else VISIBLE
        if(composing) {
            preview.render(fixed,pending,choices,page,{lock(it,true)},::edit,{ page=it; render() },::reset)
        } else {
            toolbar()
        }
    }

    private fun literal(value: String) {
        if (waiting || deferredInput.isNotEmpty()) {
            deferredInput.add { literal(value) }
        } else {
            commit()
            ime.commitText(value)
        }
    }

    fun showGroup(symbols: String) {
        group = true
        preview.visibility=INVISIBLE
        strip.visibility=VISIBLE
        highlighted = null
        strip.removeAllViews()
        if (symbols.isEmpty()) {
            val list=LinearLayout(ime)
            val scroller=HorizontalScrollView(ime).apply {
                addView(list,LayoutParams(-2,-1))
            }
            for (m in modes) {
                val item=textButton(m.label,14f) { setMode(m) }.apply {
                    minimumWidth=dp(70)
                    setPadding(dp(10),0,dp(10),0)
                    background=tile(if(m.key==mode.key) 0xff28776d.toInt() else 0xad18284c.toInt())
                }
                list.addView(item,LayoutParams(-2,-1).apply { setMargins(dp(3),dp(3),dp(3),dp(3)) })
            }
            strip.addView(scroller,LayoutParams(0,-1,7f))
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
