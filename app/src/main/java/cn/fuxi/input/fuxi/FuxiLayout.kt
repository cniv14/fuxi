package cn.fuxi.input.fuxi

import kotlin.math.abs

internal data class Key(
    val main: String, val up: String = "", val down: String = "",
    val width: Float = 1f, val more: String = "",
    val caption:String = "", val hold:String = "", val before:Float=0f,
    // null follows the action, empty hides the legend.
    val upperCaption:String?=null, val lowerCaption:String?=null, val image:String="",
    val wheel:List<String> = emptyList()
) {
    // Cardinal order on the keycap is left, up, right, down.
    val nineDirections get()=if(main.startsWith("letters:") && more.length in 3..4 &&
        main.drop(8)==more && up.length==1 && up[0] in '2'..'9' && wheel.isEmpty())
        if(more.length==3) more+up else more
        else ""
    fun directSwipe(direction:Int,shifted:Boolean):String {
        if(direction !in 0..3) return ""
        if(nineDirections.isNotEmpty()) {
            val value=nineDirections[(direction+1)%4].toString()
            return if(shifted) value.uppercase() else value
        }
        if(main.length!=1 || main[0] !in 'a'..'z') return ""
        return when(direction) { 3 -> main; 1 -> main.uppercase(); else -> "" }
    }
    val upperAction get()=wheel.getOrNull(0) ?: up
    val lowerAction get()=wheel.getOrNull(2) ?: down
    val hasWheel get()=more.isNotEmpty() || wheel.isNotEmpty()
    val holdAction get()=if(main==" " && hold.isEmpty() && more.isEmpty()) "Voice" else hold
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
        return if (dy < 0) upperAction else lowerAction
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
            Key("⇧", "Redo","Voice", width = 1.5f), Key("z", "Edit", "Undo", more = "…—～·"),
            Key("x", "Home", "Cut", more = "×÷±≠≈"), Key("c", "End", "Copy", more = "©®™℃°"), Key("v", "Del", "Paste", more = "✓✔✗×"),
            Key("b", ",", "<", more = ",，、<《〈"), Key("n", ".", ">", more = ".。…>》〉"),
            Key("m", "/", "?", more = "/?？、¿"), Key("⌫", "Esc","Polish", width = 1.5f)
        ),
        listOf(Key("123", "Tab", "Unicode", width = 1.5f, hold="t9"), Key("，", "符号", "language", more = "，,、；：…—"),
            Key(" ", "↑", "↓", 5f), Key("。", "Emoji", ".", more = "。.!！?？…"),
            Key("↵", width = 1.5f))
    )

    fun group(letters:String,digit:String="")=Key("letters:"+letters,digit,width=1.5f,more=letters)
    val nine=listOf(
        listOf(Key("分词"), Key("，","1","language",1.5f,"，,。.!?"),group("abc","2"),group("def","3"),Key("⌫","Esc","Polish")),
        listOf(Key("锁定"),group("ghi","4"),group("jkl","5"),group("mno","6"),Key("符号")),
        listOf(Key("⇧",down="Voice"),group("pqrs","7"),group("tuv","8"),group("wxyz","9"),Key("Emoji")),
        listOf(Key("123",down="Unicode"),Key("qwerty",width=1.5f),Key(" ","↑","↓",1.5f,caption="空格"),Key("。","0",".",1.5f),Key("↵"))
    )

    val classicNumbers = listOf("1234567890", "@#￥%&-+()", "*\"'：；！？").mapIndexed { i, row ->
        val symbols = row.map { Key(it.toString()) }
        if (i == 2) symbols + Key("⌫", "Esc", width = 1.5f) else symbols
    } + listOf(rows.last().map { if (it.main == "123") it.copy(main = "ABC",down="",hold="") else it })

    private fun numberRow(left:Key,digits:String,right:Key)=
        listOf(left)+digits.map { Key(it.toString(),width=1.4f) }+right
    val previousNumbers=listOf(
        numberRow(Key("+","%","="),"123",Key("⌫","Esc")),
        numberRow(Key("-","×","÷"),"456",Key("符号")),
        numberRow(Key("/",":","@"),"789",Key(" ","↑","↓",caption="空格")),
        listOf(Key("ABC"),Key("*",width=1.4f),Key("0",width=1.4f),
            Key(".",",","?",1.4f),Key("↵"))
    )
    // Three equal digit columns flanked by arithmetic and editing controls.
    val numbers=listOf(
        numberRow(Key("+","%","="),"123",Key("⌫","Esc")),
        numberRow(Key("-","(",")"),"456",Key("符号","Clipboard","Phrases")),
        numberRow(Key("*",caption="×",up="^",down="#"),"789",Key(" ","↑","↓",caption="空格")),
        listOf(Key("/",caption="÷",up=":",down=";"),Key("ABC",width=1.4f),
            Key("0",width=1.4f),Key(".",",","?",1.4f),Key("↵"))
    )

}

internal enum class Direction { Left, Right, Up, Down }

internal fun stickDirection(dx:Float,dy:Float,deadZone:Float):Direction? = when {
    maxOf(abs(dx),abs(dy))<deadZone -> null
    abs(dx)>abs(dy) -> if(dx<0) Direction.Left else Direction.Right
    else -> if(dy<0) Direction.Up else Direction.Down
}

// Track displacement since the last step, discarding minor perpendicular jitter.
// Once a drag has started it must never turn back into a space on release.
internal class CursorDrag(private val step: Float) {
    private var x = 0f
    private var y = 0f
    var moved = false
        private set

    private var lastHorizontal:Long?=null
    fun move(dx:Float,dy:Float,timeMs:Long,send:(Direction)->Unit) {
        val horizontal = abs(dx - x) >= abs(dy - y)
        val delta = if (horizontal) dx - x else dy - y
        if(horizontal) {
            // First notch is light. Discard excess travel instead of queuing a jump on UP.
            val last=lastHorizontal
            if(abs(delta)<step*(if(last==null) .8f else 1.85f)) return
            x=dx
            y=dy
            if(last!=null && timeMs-last<55) return
            lastHorizontal=timeMs
            moved=true
            send(if(delta>0) Direction.Right else Direction.Left)
        } else {
            val count=(abs(delta)/step).toInt()
            if(count==0) return
            moved=true
            x=dx
            y+=if(delta>0) step*count else -step*count
            repeat(count.coerceAtMost(16)) { send(if(delta>0) Direction.Down else Direction.Up) }
        }
    }
}

/** One physical backspace drag. A coalesced MOVE must not queue an unbounded delete burst. */
internal class DeleteDrag(private val density:Float) {
    private var anchor=0f
    private var started=false
    private var cancelled=false
    fun cancel(){ cancelled=true }

    fun move(dx:Float,send:(Boolean)->Unit){
        if(cancelled || !dx.isFinite())return
        if(!started){
            anchor=if(dx>0) -5*density else 5*density
            started=true
        }
        val step=20*density
        repeat(16){
            if(cancelled || abs(dx-anchor)<step)return
            val forward=dx>anchor
            anchor+=if(forward)step else -step
            send(forward)
        }
        // Discard excess travel so UP at the same position cannot replay it.
        if(abs(dx-anchor)>=step)anchor=dx
    }
}
