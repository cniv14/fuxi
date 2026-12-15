package cn.fuxi.input.fuxi

import kotlin.math.abs

internal data class Key(
    val main: String, val up: String = "", val down: String = "",
    val width: Float = 1f, val more: String = "",
    val caption:String = "", val hold:String = ""
) {
    val cursor get()=main==" " && up=="↑" && down=="↓"
    fun withTap(action:String)=when {
        action==" " -> copy(main=action,up="↑",down="↓")
        cursor -> copy(main=action,up="",down="")
        else -> copy(main=action)
    }
    fun swipe(dx: Float, dy: Float, density: Float): String {
        if (abs(dy) < 13 * density || abs(dy) <= abs(dx) * .75f) return ""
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
        listOf(Key("123", "Tab", width = 1.5f), Key("，", "符号", ",", more = "，,、；：…—"),
            Key(" ", "↑", "↓", 5f), Key("。", "Emoji", ".", more = "。.!！?？…"),
            Key("↵", width = 1.5f))
    )

    val numbers = listOf("1234567890", "@#￥%&-+()", "*\"'：；！？").mapIndexed { i, row ->
        val symbols = row.map { Key(it.toString()) }
        if (i == 2) symbols + Key("⌫", "Esc", width = 1.5f) else symbols
    } + listOf(rows.last().map { if (it.main == "123") it.copy(main = "ABC") else it })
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
