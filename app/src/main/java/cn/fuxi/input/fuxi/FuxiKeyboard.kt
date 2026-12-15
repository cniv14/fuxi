package cn.fuxi.input.fuxi

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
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
    private var selection=listOf(Mode("Pinyin","白霜全拼",Scheme.Pinyin))
    private var focus=-1
    private var symbolsFull=false
    private val custom get()=selection.any { it.root!=null }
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
    private var prior=emptyList<Segment>()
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
        val modes=files.modes()
        selection=prefs.chosen(modes)
        titles=modes.associate { it.key to it.label }
        layout=CustomLayout.read(prefs.string("key_layout"))
        symbolsFull=!direct && prefs.flag("symbols_full",false)
        full=!direct && prefs.full
        val wallpaper=File(ime.filesDir,"wallpaper.jpg")
        background=if(wallpaper.isFile) BitmapDrawable(resources,wallpaper.path)
            else GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xff345386.toInt(),0xff22284d.toInt(),0xff443758.toInt()))
        rows.layoutParams=LayoutParams(-1,minOf(dp(prefs.number("height",236)),(resources.displayMetrics.heightPixels*.48f).toInt()))
        preview=CompositionView(ime,prefs,true).apply { visibility=GONE }
        header.removeAllViews()
        header.addView(preview,FrameLayout.LayoutParams(-1,-2))
        header.addView(strip,FrameLayout.LayoutParams(-1,dp(44)))
        buildRows()
        refresh()
        if (!direct && selection.any { it.scheme!=null }) ime.lifecycleScope.launch {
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
        prior=emptyList()
        previous=0
        edits=0
        panel=false
        header.removeAllViews()
        strip.removeAllViews()
    }

    private fun reset() {
        prior=emptyList()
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

    val painter=KeyPainter(ime)
    private var layout=CustomLayout.default
    private var titles=emptyMap<String,String>()
    private val wubiOnly get()=selection.singleOrNull()?.scheme==Scheme.Wubi
    private fun buildRows() {
        keys.forEach { it.cancel() }
        rows.removeAllViews()
        keys.clear()
        val page=if(numbers) layout.numbers else layout.letters
        val grid=KeyboardGrid(ime,page)
        for(row in page.rows) for(key in row.keys) {
            val view=FuxiKeyView(this,key)
            keys.add(view)
            grid.addView(view)
        }
        rows.addView(grid,LayoutParams(-1,-1))
    }

    fun hint(action:String)=Bindings.face(action,titles)
    fun label(key:String)=when(key) {
        " " -> if(direct) "ABC" else selection.caption()
        "，" -> if (symbolsFull && !numbers) "，" else ","
        "。" -> if (symbolsFull && !numbers) "。" else "."
        else -> if(key.length==1 && shifted) key.uppercase() else hint(key)
    }

    private fun switchMode(id:String) {
        val mode=files.modes().firstOrNull { it.key==id }
        if(mode==null) {
            Toast.makeText(ime,"未找到方案，请在自定义键盘中重新绑定",Toast.LENGTH_SHORT).show()
            return
        }
        selection=listOf(mode)
        prefs.save(selection)
        prior=emptyList()
        numbers=false
        buildRows()
        refresh()
        Toast.makeText(ime,"已切换至 "+mode.label,Toast.LENGTH_SHORT).show()
    }

    private fun setWidth(symbols:Boolean) {
        if(direct) return
        if(symbols) {
            symbolsFull=!symbolsFull
            prefs.set("symbols_full",symbolsFull)
            Toast.makeText(ime,if(symbolsFull) "后天 · 全角标点  ，。！？" else "先天 · 半角标点  ,.!?",Toast.LENGTH_SHORT).show()
        } else {
            full=!full
            prefs.full=full
        }
        refresh()
    }

    private fun refresh() {
        choices=null
        focus=-1
        original=emptyList()
        keys.forEach { it.invalidate() }
        lookup(null)
    }

    private fun lookup(index:Int?) {
        serial++
        lookupJob?.cancel()
        page=0
        val old=choices
        if(index!=null) {
            focus=index
            choices=old?.copy(words=emptyList())
        }
        render()
        if(!composing || index==null && pending.isEmpty()) return
        val ticket=serial
        val code=pending
        val selected=selection
        val prefix=fixed.toList()
        val learn=personal && prefs.flag("learn")
        val encoders=selected.map { it.encoder(prefs.number("english_case",4)) }
        lookupJob=ime.lifecycleScope.launch {
            val result=try {
                withContext(Dispatchers.IO) {
                    suspend fun decode(value:String):Choices {
                        val raw=files.lookup(value,selected,prefs)
                        return if(learn) profile.rank(encoders,value,raw) else raw
                    }
                    val base=if(index!=null) old ?: Choices(emptyList(),emptyList()) else decode(code)
                    val parts=prefix+base.sentence
                    val at=index ?: parts.lastIndex
                    val target=parts[at]
                    val menu=if(target.code==code && index==null) base.words else decode(target.code).words
                    val words=FuxiEngine.focusWords(parts,at,menu,prefs.student,prefs.flag("gpu",false))
                    base.copy(words=words)
                }
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) {
                Toast.makeText(ime,"方案加载失败，可回车输入原码",Toast.LENGTH_SHORT).show()
                old ?: Choices(listOf(Segment(code,code,"raw")),emptyList())
            }
            if(ticket!=serial) return@launch
            choices=result
            focus=index ?: (prefix.size+result.sentence.size-1)
            original=result.words
            render()
            val queued=deferredInput.toList()
            deferredInput.clear()
            queued.forEach { it() }
        }
    }

    private fun edit(index:Int) {
        if(index !in (fixed+choices?.sentence.orEmpty()).indices || waiting) return
        lookup(index)
    }

    private fun pick(word:Segment) {
        val parts=fixed+choices?.sentence.orEmpty()
        val raw=fixed.joinToString("") { it.code }+pending
        val change=revise(parts,raw,focus,word) ?: return
        fixed.clear()
        fixed.addAll(change.confirmed)
        pending=change.pending
        if(change.keep.isNotEmpty()) {
            choices=Choices(change.keep,emptyList())
            lookup(parts.lastIndex)
            return
        }
        choices=null
        if(pending.isEmpty()) commit() else refresh()
    }

    private fun record(parts:List<Segment>) {
        if(personal) profile.record(prefs,Record(System.currentTimeMillis(),elapsed,selection.namespace(prefs),
            parts.joinToString("") { it.code },parts,original,edits,prior,prefs.number("english_case",4)))
        prior=if(personal && prefs.flag("learn") && parts.isNotEmpty())
            (prior+parts).takeLastWhile { it.canJoin() }.takeLast(3) else emptyList()
        previous=SystemClock.elapsedRealtime()
        elapsed=0
        edits=0
    }

    private fun commit(raw:Boolean=false,partial:Boolean=false) {
        if (!composing) return
        if (partial && !raw && custom && pending.isNotEmpty()) {
            val first=choices!!.sentence.first()
            if(choices!!.sentence.size==1 && first.code.length<pending.length) { lock(first,false); return }
        }
        val code=fixed.joinToString("") { it.code }+pending
        val parts=if(raw) listOf(Segment(code,code,"raw")) else fixed+choices?.sentence.orEmpty().let { parts ->
            val tail=pending.drop(parts.sumOf { it.code.length })
            if(tail.isEmpty()) parts else parts+Segment(tail,tail,"raw")
        }
        val text=parts.joinToString("") { it.text }
        if(ime.commitText(if(full && !raw) wideText(text) else text) && !raw) record(parts)
        if(raw) { prior=emptyList(); elapsed=0; edits=0; previous=0 }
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

    fun cursor(direction: Direction) {
        if (waiting || deferredInput.isNotEmpty()) {
            deferredInput.add { cursor(direction) }
            return
        }
        commit()
        prior=emptyList()
        ime.sendDownUpKeyEvents(when (direction) {
            Direction.Left -> KeyEvent.KEYCODE_DPAD_LEFT
            Direction.Right -> KeyEvent.KEYCODE_DPAD_RIGHT
            Direction.Up -> KeyEvent.KEYCODE_DPAD_UP
            Direction.Down -> KeyEvent.KEYCODE_DPAD_DOWN
        })
    }

    fun action(key: String) {
        val letter=key.length==1 && key[0] in 'a'..'z'
        if(letter && Bindings.blocked(key[0],wubiOnly,direct)) return
        if (deferredInput.isNotEmpty() || (waiting && !(letter && pending.length<48) &&
                key !in listOf("⌫","Esc","↵","⇧"))) {
            deferredInput.add { action(key) }
            return
        }
        if (panel) { panel=false; buildRows() }
        val now=SystemClock.elapsedRealtime()
        if(now-previous>5000 || key=="⌫") prior=emptyList()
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
            key=="nextPage" || key=="prevPage" -> {
                val count=choices?.words?.count { it.scheme!="raw" } ?: 0
                val last=(count-1).coerceAtLeast(0)/prefs.number("menu_rows",7)
                page=(page+if(key=="nextPage") 1 else -1).coerceIn(0,last)
                render()
            }
            key.startsWith("pick:") -> {
                val n=key.drop(5).toIntOrNull() ?: return
                if(n in 1..prefs.number("menu_rows",7)) choices?.words?.filter { it.scheme!="raw" }
                    ?.getOrNull(page*prefs.number("menu_rows",7)+n-1)?.let(::pick)
            }
            key.startsWith("code:") -> {
                val value=key.drop(5)
                if(direct) ime.commitText(value)
                else if(value.isNotEmpty() && pending.length+value.length<=48 &&
                    value.none { Bindings.blocked(it,wubiOnly,false) }) {
                    pending+=value
                    refresh()
                }
            }
            key.startsWith("text:") -> literal(key.drop(5))
            key.startsWith("mode:") -> { commit(); switchMode(key.drop(5)) }
            key=="punct" || key=="width" -> setWidth(key=="punct")
            key=="settings" || key=="schemes" -> ime.settings(if(key=="settings") -1 else 2)
            key=="picker" -> ime.getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            key=="hide" -> ime.requestHideSelf(0)
            key in listOf("Left","Right","Up","Down") -> cursor(Direction.valueOf(key))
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
            !custom && key == ";" && pending.isNotEmpty() -> {
                fixed.addAll(choices!!.sentence)
                pending = ""
                refresh()
            }
            (key=="`" || custom && key=="'") && pending.isNotEmpty() && pending.length<48 && !pending.endsWith(key) -> {
                pending += key
                refresh()
            }
            key == "123" || key == "ABC" -> {
                numbers = key=="123"
                buildRows()
            }
            else -> {
                commit()
                prior=emptyList()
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
                    else -> ime.commitText(if(full) wideText(punctuation(key,symbolsFull)) else punctuation(key,symbolsFull))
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
        button(textButton("↻", 24f) { ime.settings(2) }.apply {
            contentDescription = "勾选输入方案"
        })
        icon(R.drawable.ic_baseline_settings_24, "伏羲输入法设置") { ime.settings(-1) }
        icon(R.drawable.ic_clipboard, "粘贴剪贴板") { action("Paste") }
        icon(R.drawable.ic_baseline_palette_24, "主题") { ime.settings(0) }
        button(textButton(if(full) "全角" else "半角",13f) {
            setWidth(false)
        }.apply {
            val icon=ime.getDrawable(if(symbolsFull) R.drawable.fuxi_houtian else R.drawable.fuxi_xiantian)
            icon?.setBounds(0,0,dp(22),dp(22))
            setCompoundDrawables(icon,null,null,null)
            compoundDrawablePadding=dp(2)
            setPadding(dp(3),0,dp(3),0)
            setSingleLine()
            contentDescription=(if(symbolsFull) "后天，全角标点" else "先天，半角标点")+"。轻点切换字母数字宽度，长按切换符号全半角"
            setOnLongClickListener {
                if(!direct) {
                    if(haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    setWidth(true)
                }
                true
            }
        },1.65f)
        icon(R.drawable.ic_baseline_keyboard_arrow_down_24, "收起键盘") { ime.requestHideSelf(0) }
    }


    private fun openPanel(kind:String) {
        panel=true
        rows.removeAllViews()
        if(kind=="Emoji" || kind=="符号") {
            rows.addView(PalettePanel(ime,prefs,kind=="Emoji",personal,::literal,
                { if(it=="⌫") ime.handleBackspaceDirectly() else ime.handleReturnKey() },
                { panel=false; buildRows() }),LayoutParams(-1,-1))
            return
        }
        val items="Sel Copy Paste Cut Undo Redo Home End ← ↑ ↓ → Tab Del Esc"
        val list=items.split(" ")+listOf("ABC")
        list.chunked((list.size+3)/4).forEach { row ->
            val line=LinearLayout(ime)
            for(item in row) line.addView(textButton(item,16f) {
                when(item) {
                    "ABC" -> { panel=false; buildRows() }
                    "←","↑","↓","→" -> cursor(Direction.entries[listOf("←","→","↑","↓").indexOf(item)])
                    else -> action(item)
                }
            }.apply { background=tile(0xad18284c.toInt()) },
                LayoutParams(0,-1,1f).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) })
            rows.addView(line,LayoutParams(-1,0,1f))
        }
    }

    private fun render() {
        if(group) return
        strip.removeAllViews()
        val opening=composing && preview.visibility!=VISIBLE
        preview.visibility=if(composing) VISIBLE else GONE
        strip.visibility=if(composing) GONE else VISIBLE
        if(composing) {
            preview.render(fixed,pending,choices,page,focus,::pick,::edit,{ page=it; render() },::reset)
            if(opening) {
                preview.sentence.translationY=dp(7).toFloat()
                preview.sentence.animate().translationY(0f).setDuration(110).start()
            }
        } else {
            toolbar()
        }
    }

    private fun literal(value: String) {
        if (waiting || deferredInput.isNotEmpty()) {
            deferredInput.add { literal(value) }
        } else {
            commit()
            prior=emptyList()
            ime.commitText(value)
        }
    }

    fun showGroup(symbols: String) {
        group = true
        preview.visibility=GONE
        strip.visibility=VISIBLE
        highlighted = null
        strip.removeAllViews()
        var offset=0
        while(offset<symbols.length) {
            val end=symbols.offsetByCodePoints(offset,1)
            val symbol=symbols.substring(offset,end)
            button(textButton(symbol,20f) {
                dismissGroup()
                literal(symbol)
            })
            offset=end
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
