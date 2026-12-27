package cn.fuxi.input.fuxi

import android.content.Context
import android.view.ViewGroup
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.*

/** Browsing and insertion stay in the current panel until ABC is pressed. */
internal class PalettePanel(context:Context, private val prefs:FuxiPrefs, private val emoji:Boolean,
    private val personal:Boolean,private val insert:(String)->Unit,private val symbol:(String)->String,private val edit:(String)->Unit,
    private val exit:()->Unit,private val toggleSymbols:(()->Unit)?=null) : LinearLayout(context) {
    private val skin=KeyboardSkin(prefs)
    private val density=resources.displayMetrics.density
    private fun dp(n:Int)=(n*density+.5f).toInt()
    private fun chars(range:IntRange)=range.filter { Character.isDefined(it) && !Character.isWhitespace(it) }
        .joinToString(" ") { String(Character.toChars(it)) }
    private val categories=if(emoji) context.assets.open("palette/emoji.txt").bufferedReader().useLines { lines ->
        lines.associate { it.substringBefore(' ') to it.substringAfter(' ') }
    } else linkedMapOf(
        "常用" to ", . ? ! : ; ' \" / ( ) [ ] < > ~ ^ & * % # @",
        "中文" to "， 。 、 ！ ？ ； ： … …… — —— ～ · ‘ ’ “ ” （ ） 《 》 〈 〉 【 】 〔 〕 ［ ］ 「 」 『 』 ﹏ 々 ￥ ※ ◎ ○ ●",
        "英文" to ", . ! ? : ; ' \" ` ~ @ # $ % ^ & * ( ) [ ] { } < > / \\ | - _ + =",
        "希腊" to (greekLetters+"ς"+greekLetters.uppercase()+"ϑϕϖϱϵ").toList().joinToString(" "),
        "单位" to "℃ ℉ K ° ′ ″ μ ㎜ ㎝ ㎞ ㎡ ㎥ ㎏ ㎎ ㎖ ㎗ ㎐ ㎑ ㎒ ㎓ ㎳ ㎾ ㏄ ㏑ ㏒ ㏕ ㏖ ㏗ Å Ω",
        "数学" to "+ − × ÷ = ≈ ≠ ≤ ≥ ± ∓ √ ∛ ∞ ∑ ∏ ∫ ∂ ∆ ∮ π ∠ ⊥ ∥ ∀ ∃ ∄ ∅ ∝ ≡ ≢ ∴ ∵ ∇ ∩ ∪ ∈ ∉ ⊂ ⊆ ⊃ ⊇ ² ³ ⁴ ½ ¼ ¾ ‰ ° ℃ ℉",
        "序号" to "① ② ③ ④ ⑤ ⑥ ⑦ ⑧ ⑨ ⑩ ⑪ ⑫ ⑬ ⑭ ⑮ ⑯ ⑰ ⑱ ⑲ ⑳ Ⅰ Ⅱ Ⅲ Ⅳ Ⅴ Ⅵ Ⅶ Ⅷ Ⅸ Ⅹ ⒈ ⒉ ⒊ ⒋ ⒌ ⒍ ⒎ ⒏ ⒐ ⒑",
        "标记" to "† ‡ ※ ⁂ § ¶ • ‣ ․ ‥ ‰ ‱ ′ ″ ‴ 〃 〆 々 〄 ‐ ‑ ‒ – — ― ⁓ 〈 〉 〖 〗 〘 〙 〚 〛",
        "方向" to "← ↑ → ↓ ↔ ↕ ↖ ↗ ↘ ↙ ↩ ↪ ⇐ ⇑ ⇒ ⇓ ⇔ ⇧ ⌘ ⌥ ↵ ↻ ↺ ▶ ◀ ▲ ▼ △ ▽ ▷ ◁ ➜ ➤ ☞ ☜",
        "图形" to "★ ☆ ● ○ ◆ ◇ ■ □ ◎ ◉ ▲ △ ▼ ▽ ♥ ♡ ♠ ♣ ♦ ✔ ✓ ✗ ✘ ☑ ☒ ☐ © ® ™ § ¶ ♪ ♫ ♬ ☀ ☂ ☃ ☯ ♀ ♂ ¥ € £ ₩ ₽",
        "标点" to chars(0x2010..0x205e),
        "货币" to "$ € ¥ ￡ ￥ ¢ ₩ ₽ ฿ "+chars(0x20a0..0x20c0),
        "运算" to chars(0x2200..0x22ff),
        "箭头" to chars(0x2190..0x21ff),
        "上下标" to "¹ ² ³ "+chars(0x2070..0x209f),
        "分数" to "¼ ½ ¾ "+chars(0x2150..0x215f),
        "罗马" to chars(0x2160..0x2188),
        "圈号" to chars(0x2460..0x24ff)+" "+chars(0x3251..0x325f)+" "+chars(0x32b1..0x32bf),
        "制表" to chars(0x2500..0x257f),
        "几何" to chars(0x2580..0x25ff),
        "装饰" to chars(0x2700..0x27bf),
        "杂项" to chars(0x2600..0x26ff),
        "技术" to chars(0x2300..0x23ff),
        "汉字" to chars(0x3200..0x32ff),
        "部首" to chars(0x2f00..0x2fd5),
        "笔画" to chars(0x31c0..0x31ef),
        "易经" to "☰ ☱ ☲ ☳ ☴ ☵ ☶ ☷ "+chars(0x4dc0..0x4dff),
        "拼音" to "ā á ǎ à ō ó ǒ ò ē é ě è ī í ǐ ì ū ú ǔ ù ǖ ǘ ǚ ǜ ü ê ń ň ǹ ḿ Ā Á Ǎ À Ō Ó Ǒ Ò Ē É Ě È Ī Í Ǐ Ì Ū Ú Ǔ Ù Ǖ Ǘ Ǚ Ǜ Ü",
        "注音" to chars(0x3105..0x312f),
        "音标" to chars(0x250..0x2af),
        "拉丁" to chars(0xc0..0x17f),
        "俄文" to "Ё ё "+chars(0x410..0x44f),
        "平假名" to chars(0x3041..0x3096),
        "片假名" to chars(0x30a1..0x30ff),
        "韩文" to chars(0x3131..0x318e),
        "全角" to chars(0xff01..0xff5e)
    )
    private val recentKey=if(emoji) "recent_emoji" else "recent_symbols"
    private val pinsKey=if(emoji) "pinned_emoji" else "pinned_symbols"
    private val pins=if(personal) prefs.string(pinsKey).split(' ').filter { it.isNotBlank() }.toMutableSet()
        else mutableSetOf<String>()
    private val grid=GridView(context)
    private val empty=TextView(context).apply {
        gravity=Gravity.CENTER
        textSize=14f
        setTextColor(skin.muted)
        text=if(emoji) "长按表情即可收藏" else "长按符号即可收藏"
    }
    private var punctuationKey:TextView?=null
    private val rail=LinearLayout(context)
    private var current="最近"
    private var entries=emptyList<String>()
    private fun recent()=if(!personal) emptyList() else prefs.string(recentKey).split(' ').filter { it.isNotBlank() }
    private fun tap(view:View) {
        if(prefs.flag("haptics")) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }
    private fun key(value:String,tone:Int,action:()->Unit)=TextView(context).apply {
        text=value
        textSize=14f
        includeFontPadding=false
        gravity=Gravity.CENTER
        setTextColor(skin.colors[tone])
        background=skin.toolbar(tone,density,false)
        setOnClickListener { tap(it);action() }
    }
    private val adapter=object:BaseAdapter() {
        override fun getCount()=entries.size
        override fun getItem(position:Int)=entries[position]
        override fun getItemId(position:Int)=position.toLong()
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View {
            val view=convertView as? TextView ?: TextView(context).apply {
                layoutParams=AbsListView.LayoutParams(-1,dp(44))
                gravity=Gravity.CENTER
                setSingleLine()
                includeFontPadding=false
                setTextColor(skin.ink)
                background=skin.toolbar(1,density,false)
            }
            val token=entries[position]
            view.text=token
            val pinned=token in pins
            if(view.isActivated!=pinned) {
                view.isActivated=pinned
                view.background=skin.toolbar(1,density,pinned)
            }
            view.contentDescription=when {
                !personal -> token
                pinned -> "$token，已收藏，长按取消"
                else -> "$token，长按收藏"
            }
            view.textSize=if(emoji) 23f else if(token.length>1) 16f else 20f
            return view
        }
    }
    private fun drawGrid(reset:Boolean=true) {
        for(i in 0 until rail.childCount) {
            val label=rail.getChildAt(i) as TextView
            val selected=label.text==current
            label.background=skin.toolbar(i%8,density,selected)
            label.setTextColor(if(selected) skin.accent else skin.muted)
            label.paint.isFakeBoldText=selected
            label.isSelected=selected
        }
        punctuationKey?.text=if(symbol(",")=="，") "中文" else "英文"
        val values=if(current=="收藏") pins.toList() else categories[current]?.split(' ') ?: recent().ifEmpty {
            if(emoji) "😀 😂 😊 🥰 😍 🤔 🫡 😭 🥳 🤣 😅 🙏 👍 👏 🫶 ❤️ 🎉 ✨".split(' ')
            else categories.getValue("常用").split(' ').map(symbol)
        }
        entries=(if(current=="常用") values.map(symbol) else values).filter { it.isNotEmpty() }.distinct()
        adapter.notifyDataSetChanged()
        if(reset) grid.setSelection(0)
    }
    fun refreshSymbols() { if(!emoji) drawGrid(false) }
    init {
        background=skin.backdrop()
        orientation=HORIZONTAL
        setPadding(dp(2),dp(2),dp(2),dp(2))
        rail.orientation=VERTICAL
        val sections=if(personal) listOf("最近","收藏") else listOf("最近")
        for(name in sections+categories.keys) {
            rail.addView(key(name,1) { current=name;drawGrid() },LayoutParams(-1,dp(40)).apply { bottomMargin=dp(4) })
        }
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled=false;addView(rail) },LayoutParams(dp(62),-1))
        val right=LinearLayout(context).apply { orientation=VERTICAL }
        addView(right,LayoutParams(0,-1,1f).apply { marginStart=dp(6) })
        grid.numColumns=GridView.AUTO_FIT
        grid.columnWidth=dp(if(emoji) 39 else 35)
        grid.horizontalSpacing=dp(4)
        grid.verticalSpacing=dp(4)
        grid.stretchMode=GridView.STRETCH_COLUMN_WIDTH
        grid.adapter=adapter
        if(personal) grid.setOnItemLongClickListener { _,v,i,_ ->
            val value=entries.getOrNull(i) ?: return@setOnItemLongClickListener true
            val message=when {
                pins.remove(value) -> "已取消收藏"
                pins.size>=64 -> "已收藏 64 项，请先取消一项"
                else -> { pins.add(value); "已收藏" }
            }
            if(prefs.flag("haptics"))v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            prefs.set(pinsKey,pins.joinToString(" "))
            drawGrid(false)
            Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
            true
        }
        grid.setOnItemClickListener { _,v,i,_ ->
            tap(v)
            val value=entries[i]
            insert(value)
            if(personal) prefs.set(recentKey,(listOf(value)+recent()).distinct().take(64).joinToString(" "))
        }
        right.addView(FrameLayout(context).apply {
            addView(grid,FrameLayout.LayoutParams(-1,-1))
            addView(empty,FrameLayout.LayoutParams(-1,-1))
            grid.emptyView=empty
        },LayoutParams(-1,0,1f))
        val bottom=LinearLayout(context)
        val controls=if(!emoji && toggleSymbols!=null) listOf("ABC","标点","空格","⌫","↵") else listOf("ABC","空格","⌫","↵")
        for(label in controls) {
            val tone=when(label) { "ABC"->2; "标点"->3; "空格"->1; "⌫"->5; else->0 }
            val control=key(label,tone) {
                when(label) {
                    "ABC" -> exit()
                    "标点" -> { toggleSymbols?.invoke() }
                    "空格" -> insert(symbol(" "))
                    else -> edit(label)
                }
            }
            if(label=="标点"){
                punctuationKey=control
                control.contentDescription="切换常用标点的中英文形式"
            }
            if(label=="⌫" || label=="↵")control.textSize=22f
            bottom.addView(control,LayoutParams(0,-1,if(label=="空格") 1.6f else 1f).apply {
                marginStart=dp(2);marginEnd=dp(2)
            })
        }
        right.addView(bottom,LayoutParams(-1,dp(40)).apply { topMargin=dp(5) })
        drawGrid()
    }
}
