package cn.fuxi.input.fuxi

import kotlin.math.abs

internal data class Key(
    val main: String, val up: String = "", val down: String = "",
    val width: Float = 1f, val more: String = "",
    val caption:String = "", val hold:String = "", val before:Float=0f,
    // null follows the action, empty hides the legend.
    val upperCaption:String?=null, val lowerCaption:String?=null
) {
    val holdAction get()=if(main==" " && hold.isEmpty() && more.isEmpty()) "language" else hold
    val cursor get()=main==" " && up=="↑" && down=="↓"
    fun withTap(action:String)=when {
        action==" " -> copy(main=action,up="↑",down="↓")
        cursor -> copy(main=action,up="",down="")
        else -> copy(main=action)
    }
    fun swipe(dx:Float,dy:Float,density:Float,upLevel:Int=5,downLevel:Int=5):String {
        val level=if(dy<0) upLevel else downLevel
        val threshold=13+2*(5-level.coerceIn(1,9))
        if (abs(dy) < threshold * density || abs(dy) <= abs(dx) * .75f) return ""
        return if (dy < 0) up else down
    }
}

internal object FuxiLayout {
    private fun letters(keys: String, up: String, down: String, groups: List<String>) =
        keys.mapIndexed { i, c -> Key(c.toString(), up[i].toString(), down[i].toString(), more = groups[i]) }

    val rows = listOf(
        letters("qwertyuiop", "1234567890", "!@#$%^&*()", listOf(
            "！!‼¡", "@＠©®", "#＃№", "$¥￥€£¢", "%％‰", "^…⋯～~", "&＆§", "*×✳·•",
            "(（【《「『", ")）】》」』"
        )),
        listOf(Key("a", "`", "Sel", more = "`~～·")) +
            letters("sdfghjkl", "-=\\/;'[]", "_+|÷:\"{}", listOf(
                "-_—–−", "=+±≠≈", "\\|｜¦", "/÷／×", ";:；：", "'\"‘’“”", "[{【〔「『", "]}】〕」』"
            )),
        listOf(
            Key("⇧", "Redo", width = 1.5f), Key("z", "Edit", "Undo", more = "…—～·"),
            Key("x", "Home", "Cut", more = "×÷±≠≈"), Key("c", "End", "Copy", more = "©®™℃°"), Key("v", "Del", "Paste", more = "✓✔✗×"),
            Key("b", ",", "<", more = ",，、<《〈"), Key("n", ".", ">", more = ".。…>》〉"),
            Key("m", "/", "?", more = "/?？、¿"), Key("⌫", "Esc", width = 1.5f)
        ),
        listOf(Key("123", "Tab", width = 1.5f, hold="t9"), Key("，", "符号", ",", more = "，,、；：…—"),
            Key(" ", "↑", "↓", 5f), Key("。", "Emoji", ".", more = "。.!！?？…"),
            Key("↵", width = 1.5f))
    )

    fun group(letters:String,digit:String="")=Key("letters:"+letters,digit,width=1.5f,more=letters)
    val nine=listOf(
        listOf(Key("分词"), Key("，","1","。",1.5f,"，,。.!?"),group("abc","2"),group("def","3"),Key("⌫","Esc")),
        listOf(Key("锁定"),group("ghi","4"),group("jkl","5"),group("mno","6"),Key("符号")),
        listOf(Key("⇧"),group("pqrs","7"),group("tuv","8"),group("wxyz","9"),Key("Emoji")),
        listOf(Key("123"),Key("qwerty",width=1.5f),Key(" ","↑","↓",1.5f,caption="空格"),Key("。","0","?",1.5f),Key("↵"))
    )

    val classicNumbers = listOf("1234567890", "@#￥%&-+()", "*\"'：；！？").mapIndexed { i, row ->
        val symbols = row.map { Key(it.toString()) }
        if (i == 2) symbols + Key("⌫", "Esc", width = 1.5f) else symbols
    } + listOf(rows.last().map { if (it.main == "123") it.copy(main = "ABC",hold="") else it })

    private fun numberRow(left:Key,digits:String,right:Key)=
        listOf(left)+digits.map { Key(it.toString(),width=1.4f) }+right
    val numbers=listOf(
        numberRow(Key("+","%","="),"123",Key("⌫","Esc")),
        numberRow(Key("-","×","÷"),"456",Key("符号")),
        numberRow(Key("/",":","@"),"789",Key(" ","↑","↓",caption="空格")),
        listOf(Key("ABC"),Key("*",width=1.4f),Key("0",width=1.4f),
            Key(".",",","?",1.4f),Key("↵"))
    )
}

internal enum class Direction { Left, Right, Up, Down }

// Track displacement since the last step, discarding minor perpendicular jitter.
// Once a drag has started it must never turn back into a space on release.
internal class CursorDrag(private val step: Float) {
    private var x = 0f
    private var y = 0f
    var moved = false
        private set

    fun move(dx: Float, dy: Float, send: (Direction) -> Unit) {
        val horizontal = abs(dx - x) >= abs(dy - y)
        val delta = if (horizontal) dx - x else dy - y
        val count = (abs(delta) / step).toInt()
        if (count == 0) return
        moved = true
        val distance = if (delta > 0) step * count else -step * count
        val direction = if (horizontal) {
            x += distance
            y = dy
            if (delta > 0) Direction.Right else Direction.Left
        } else {
            y += distance
            x = dx
            if (delta > 0) Direction.Down else Direction.Up
        }
        repeat(count.coerceAtMost(16)) { send(direction) }
    }
}
