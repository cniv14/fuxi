package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.*

/** Browsing and insertion stay in the current panel until ABC is pressed. */
internal class PalettePanel(context:Context, private val prefs:FuxiPrefs, private val emoji:Boolean,
    private val personal:Boolean,private val insert:(String)->Unit,private val symbol:(String)->String,private val edit:(String)->Unit,
    private val exit:()->Unit) : LinearLayout(context) {
    private val categories=if(emoji) linkedMapOf(
        "表情" to "😀 😃 😄 😁 😆 😅 😂 🤣 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😗 😚 😋 😛 😜 🤪 😎 🤩 🥳 😏 😒 😞 😔 😟 🥺 😢 😭 😤 😡 🤬 🤯 😳 🥵 🥶 😱 😰 🤗 🤔 🫡 🤭 🤫 🫠 😶 🙄 😬 🥱 😴 🤤 😵 🤒 🤢 😷 🤧 🤠 👻 💀 🤖 😺 😸 😹 😻 😿",
        "手势" to "👍 👎 👌 ✌️ 🤞 🫰 🤟 🤘 🤙 👋 🤚 🖐️ ✋ 🖖 👏 🙌 👐 🤲 🤝 🙏 💪 ✍️ 👀 👁️ 👂 👃 👄 💋 🫶 👈 👉 👆 👇 ☝️ ✊ 👊 🤛 🤜 🤌 🤏 🫵",
        "心情" to "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❤️‍🔥 💞 💕 💗 💖 💝 💘 💓 💟 ❣️ 💯 💢 💥 💫 💦 💨 💬 💭 💤 🎉 🎊 🎈 🎁 🏆 🎯 🔥 ✨ ⭐ 🌟 ⚡",
        "自然" to "🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐔 🐧 🐦 🦆 🪿 🦉 🦋 🐝 🐞 🐢 🐍 🐳 🐬 🦄 🌵 🌲 🌴 🌱 🍀 🍃 🍂 🌷 🌹 🌻 🌸 🌈 ☀️ 🌙 🌧️ ❄️ 🌊",
        "美食" to "🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🍒 🍑 🥭 🍍 🥝 🍅 🥑 🌽 🍞 🥐 🍔 🍟 🍕 🌭 🥚 🍗 🍖 🍜 🍲 🍣 🍱 🥟 🍚 🍙 🍰 🎂 🍭 🍫 🍪 🧋 ☕ 🍵 🍺 🍷 🥂",
        "出行" to "🚗 🚕 🚌 🚎 🏎️ 🚓 🚑 🚒 🚚 🚲 🛵 🚂 🚄 🚇 ✈️ 🚀 🚁 ⛵ 🚢 🏠 🏢 🏯 🗼 ⛰️ 🏝️ 🌍 🌎 🌏 🧭 🗺️ ⛺ 🌄 🌅 🌃 🎡 🎢 🛤️"
    ) else linkedMapOf(
        "中文" to "， 。 、 ！ ？ ； ： … …… — —— ～ · ‘ ’ “ ” （ ） 《 》 〈 〉 【 】 〔 〕 ［ ］ 「 」 『 』 ﹏ 々 ￥ ※ ◎ ○ ●",
        "英文" to ", . ! ? : ; ' \" ` ~ @ # $ % ^ & * ( ) [ ] { } < > / \\ | - _ + =",
        "希腊" to (greekLetters+"ς"+greekLetters.uppercase()+"ϑϕϖϱϵ").toList().joinToString(" "),
        "单位" to "℃ ℉ K ° ′ ″ μ ㎜ ㎝ ㎞ ㎡ ㎥ ㎏ ㎎ ㎖ ㎗ ㎐ ㎑ ㎒ ㎓ ㎳ ㎾ ㏄ ㏑ ㏒ ㏕ ㏖ ㏗ Å Ω",
        "数学" to "+ − × ÷ = ≈ ≠ ≤ ≥ ± ∓ √ ∛ ∞ ∑ ∏ ∫ ∂ ∆ ∮ π ∠ ⊥ ∥ ∀ ∃ ∄ ∅ ∝ ≡ ≢ ∴ ∵ ∇ ∩ ∪ ∈ ∉ ⊂ ⊆ ⊃ ⊇ ² ³ ⁴ ½ ¼ ¾ ‰ ° ℃ ℉",
        "序号" to "① ② ③ ④ ⑤ ⑥ ⑦ ⑧ ⑨ ⑩ ⑪ ⑫ ⑬ ⑭ ⑮ ⑯ ⑰ ⑱ ⑲ ⑳ Ⅰ Ⅱ Ⅲ Ⅳ Ⅴ Ⅵ Ⅶ Ⅷ Ⅸ Ⅹ ⒈ ⒉ ⒊ ⒋ ⒌ ⒍ ⒎ ⒏ ⒐ ⒑",
        "标记" to "† ‡ ※ ⁂ § ¶ • ‣ ․ ‥ ‰ ‱ ′ ″ ‴ 〃 〆 々 〄 ‐ ‑ ‒ – — ― ⁓ 〈 〉 〖 〗 〘 〙 〚 〛",
        "方向" to "← ↑ → ↓ ↔ ↕ ↖ ↗ ↘ ↙ ↩ ↪ ⇐ ⇑ ⇒ ⇓ ⇔ ⇧ ⌘ ⌥ ↵ ↻ ↺ ▶ ◀ ▲ ▼ △ ▽ ▷ ◁ ➜ ➤ ☞ ☜",
        "图形" to "★ ☆ ● ○ ◆ ◇ ■ □ ◎ ◉ ▲ △ ▼ ▽ ♥ ♡ ♠ ♣ ♦ ✔ ✓ ✗ ✘ ☑ ☒ ☐ © ® ™ § ¶ ♪ ♫ ♬ ☀ ☂ ☃ ☯ ♀ ♂ ¥ € £ ₩ ₽"
    )
    private val recentKey=if(emoji) "recent_emoji" else "recent_symbols"
    private val grid=GridLayout(context)
    private val tabs=LinearLayout(context)
    private val scroll=ScrollView(context)
    private var current=categories.keys.first()
    private fun dp(v:Int)=(resources.displayMetrics.density*v+.5f).toInt()
    private fun box(color:Int)=GradientDrawable().apply { setColor(color); cornerRadius=dp(9).toFloat() }
    private fun key(value:String,size:Int,selected:Boolean=false,action:()->Unit)=TextView(context).apply {
        text=value
        textSize=size.toFloat()
        includeFontPadding=false
        gravity=Gravity.CENTER
        setTextColor(Color.WHITE)
        background=box(if(selected) 0xff126d71.toInt() else 0xa0152441.toInt())
        setOnClickListener {
            if(prefs.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            action()
        }
    }
    private fun recents()=if(!personal) emptyList() else prefs.string(recentKey).split(" ").filter { it.isNotEmpty() }
    init {
        orientation=VERTICAL
        val bar=HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled=false; addView(tabs) }
        addView(bar,LayoutParams(-1,dp(38)))
        grid.columnCount=8
        scroll.addView(grid,FrameLayout.LayoutParams(-1,-2))
        addView(scroll,LayoutParams(-1,0,1f))
        val bottom=LinearLayout(context)
        for((label,weight) in listOf("ABC" to 1.4f,"空格" to 3f,"⌫" to 1.3f,"↵" to 1.3f)) {
            bottom.addView(key(label,if(label=="⌫" || label=="↵") 21 else 14,label=="ABC") {
                when(label) { "ABC" -> exit(); "空格" -> insert(symbol(" ")); else -> edit(label) }
            },LayoutParams(0,-1,weight).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) })
        }
        addView(bottom,LayoutParams(-1,dp(42)))
        drawGrid()
    }
    fun refreshSymbols() {
        if(emoji) return
        val old=scroll.scrollY
        drawGrid()
        scroll.scrollTo(0,old)
    }
    private fun drawGrid() {
        tabs.removeAllViews()
        val labels=if(personal) listOf("最近")+categories.keys else categories.keys
        for(name in labels) tabs.addView(key(name,14,current==name) {
            current=name
            drawGrid()
        },LayoutParams(dp(55),-1).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) })
        grid.removeAllViews()
        val values=categories[current]?.split(" ") ?: recents()
        val entries=if(emoji) values else values.map(symbol).distinct()
        if(entries.isEmpty()) grid.addView(key("用过的内容会显示在这里",14) {},GridLayout.LayoutParams().apply {
            columnSpec=GridLayout.spec(0,8,1f); width=0; height=dp(60)
        })
        entries.forEachIndexed { i,value ->
            val view=key(value,if(emoji) 23 else 20) {
                insert(value)
                if(personal) prefs.set(recentKey,(listOf(value)+recents()).distinct().take(32).joinToString(" "))
            }
            grid.addView(view,GridLayout.LayoutParams(GridLayout.spec(i/8),GridLayout.spec(i%8,1f)).apply {
                width=0; height=dp(43); setMargins(dp(2),dp(2),dp(2),dp(2))
            })
        }
        scroll.scrollTo(0,0)
    }
}
