package cn.fuxi.input.fuxi

/** The width shortcut also chooses the usual punctuation. The second switch is independent. */
internal data class TypingMode(val wide:Boolean=false,val chinese:Boolean=wide) {
    fun forLanguage(english:Boolean)=if(english) TypingMode() else copy(chinese=true)
    fun toggleWidth()=TypingMode(!wide)
    fun togglePunctuation()=copy(chinese=!chinese)
    fun text(value:String):String=buildString {
        for(c in value) {
            val ascii=when(c) {
                '　' -> ' '
                in '０'..'９', in 'ａ'..'ｚ', in 'Ａ'..'Ｚ' -> c-0xfee0
                else -> c
            }
            append(when {
                !wide -> ascii
                ascii==' ' -> '　'
                ascii in 'a'..'z' || ascii in 'A'..'Z' || ascii in '0'..'9' -> ascii+0xfee0
                else -> ascii
            })
        }
    }

    fun key(value:String,numberPage:Boolean=false):String {
        // A decimal separator belongs to the number even with Chinese punctuation.
        if(numberPage && value==".") return if(wide) "．" else "."
        return text(punctuation(value,chinese))
    }
}

internal fun punctuation(value:String,full:Boolean):String {
    val c=value.singleOrNull() ?: return value
    val half=when(c) {
        '。','．' -> '.'
        '“','”' -> '"'
        '‘','’' -> '\''
        '【' -> '['
        '】' -> ']'
        '《' -> '<'
        '》' -> '>'
        '、' -> '\\'
        '￥' -> '$'
        else -> if(c in '！'..'～' && !(c-0xfee0).isLetterOrDigit()) c-0xfee0 else c
    }
    if(!full) return half.toString()
    if(c in "“”‘’") return value
    return when(half) {
        '.' -> "。"
        '[' -> "【"
        ']' -> "】"
        '<' -> "《"
        '>' -> "》"
        '\\' -> "、"
        '$' -> "￥"
        '^' -> "……"
        '"' -> "“"
        '\'' -> "‘"
        else -> if(half in '!'..'~' && !half.isLetterOrDigit()) (half+0xfee0).toString() else value
    }
}

/** Long-press choices are literal. Their order and output never depend on TypingMode. */
internal fun longPressValues(group:String,letters:Boolean):List<String> {
    val values=linkedSetOf<String>()
    var at=0
    while(at<group.length) {
        val end=group.offsetByCodePoints(at,1)
        val value=group.substring(at,end)
        at=end
        val c=value.singleOrNull()
        val ascii=if(c!=null && c in '！'..'～') c-0xfee0 else c
        if(!letters && ascii!=null && ascii in '!'..'~' && !ascii.isLetterOrDigit()) {
            values.add(ascii.toString())
            values.add((ascii+0xfee0).toString())
            values.add(punctuation(ascii.toString(),true))
        } else values.add(value)
    }
    return values.toList()
}

private val symbolNames=mapOf(
    '!' to "感叹号", '@' to "艾特符", '#' to "井号", '$' to "美元符", '%' to "百分号",
    '^' to "脱字符", '&' to "与号", '*' to "星号", '(' to "左圆括号", ')' to "右圆括号",
    '`' to "反引号", '~' to "波浪号", '-' to "连字符", '_' to "下划线", '=' to "等号",
    '+' to "加号", '\\' to "反斜杠", '|' to "竖线", '/' to "斜杠", ';' to "分号",
    ':' to "冒号", '\'' to "单引号", '"' to "双引号", '[' to "左方括号", ']' to "右方括号",
    '{' to "左花括号", '}' to "右花括号", ',' to "逗号", '.' to "点号", '<' to "小于号",
    '>' to "大于号", '?' to "问号", '。' to "句号", '、' to "顿号", '…' to "单省略号",
    '⋯' to "居中省略号", '—' to "破折号", '–' to "短破折号", '·' to "间隔号",
    '‘' to "左单引号", '’' to "右单引号", '“' to "左双引号", '”' to "右双引号",
    '《' to "左书名号", '》' to "右书名号", '〈' to "左单书名号", '〉' to "右单书名号",
    '【' to "左方头括号", '】' to "右方头括号", '〔' to "左六角括号", '〕' to "右六角括号",
    '「' to "左直角引号", '」' to "右直角引号", '『' to "左双直角引号", '』' to "右双直角引号",
    '￥' to "人民币符", '¥' to "日元符", '€' to "欧元符", '£' to "英镑符", '¢' to "美分符",
    '×' to "乘号", '÷' to "除号", '±' to "正负号", '−' to "减号", '≈' to "约等号",
    '≠' to "不等号", '‰' to "千分号", '©' to "版权符", '®' to "注册商标", '™' to "商标符",
    '℃' to "摄氏度", '°' to "度数符", '✓' to "对勾", '✔' to "粗对勾", '✗' to "叉号",
    '‼' to "双感叹号", '¡' to "倒感叹号", '¿' to "倒问号", '№' to "编号符", '§' to "章节符",
    '¦' to "断竖线", '✳' to "八辐星号", '•' to "项目符号"
)

internal fun symbolHint(value:String):String {
    if(value=="……") return "省略号"
    val greek=greekLetters.indexOf(value.lowercase())
    if(greek>=0) return (if(value==value.lowercase()) "小写" else "大写")+"\n"+greekNames[greek]
    val c=value.singleOrNull()
    val ascii=if(c!=null && c in '！'..'～') c-0xfee0 else c
    val name=symbolNames[ascii] ?: return Character.getName(value.codePointAt(0)) ?: value
    return when {
        c!=ascii -> "全角\n$name"
        c!=null && c in '!'..'~' -> "半角\n$name"
        else -> name
    }
}

internal val greekLetters="αβγδεζηθικλμνξοπρστυφχψω"
private val greekKeys="abgdezhqiklmncoprstufxyw".zip(greekLetters).toMap()
private val greekNames="阿尔法 贝塔 伽马 德尔塔 艾普西龙 泽塔 伊塔 西塔 约塔 卡帕 拉姆达 缪 纽 克西 奥密克戎 派 柔 西格玛 陶 宇普西龙 斐 希 普西 欧米伽".split(" ")
private val toneForms=mapOf("a" to "āáǎà","o" to "ōóǒò","e" to "ēéěè","i" to "īíǐì","u" to "ūúǔù")

internal data class WheelItem(val label:String,val action:String?=null,val tones:String="")

/** The first four entries are up, right, down and left. Extra symbols fill the gaps. */
internal fun validWheel(actions:List<String>):Boolean = actions.size in 4..16 &&
    actions.all { it.isNotEmpty() && it!="text:" } && actions.distinct().size==actions.size &&
    actions.count { it.startsWith("tones:") || it.startsWith("sub:") }<=1 &&
    actions.withIndex().all { (index,value) ->
        if(!value.startsWith("tones:") && !value.startsWith("sub:")) true
        else index>=4 && value.substringAfter(':').let { it.length==4 && it.none { c -> c.isSurrogate() || c.isWhitespace() } }
    }

internal fun keyWheel(key:Key,up:String,down:String,shifted:Boolean,face:(String)->String={ it }):List<WheelItem> {
    if(key.wheel.isNotEmpty()) return key.wheel.map { action ->
        when {
            action.startsWith("tones:") -> WheelItem("声调",tones=action.drop(6).let { if(shifted) it.uppercase() else it })
            action.startsWith("sub:") -> WheelItem("更多",tones=action.drop(4))
            action.startsWith("text:") -> WheelItem(action.drop(5))
            else -> WheelItem(face(action).ifEmpty { "·" },action)
        }
    }
    val letters=key.main.startsWith("letters:") && key.main.drop(8)==key.more
    val choices=linkedMapOf<String,WheelItem>()
    fun add(item:WheelItem) {
        if(item.label.isNotEmpty() && item.label!=up && item.label!=down)
            choices.getOrPut(item.label) { item }
    }
    for(value in longPressValues(key.more,letters)) {
        add(if(letters) WheelItem(if(shifted) value.uppercase() else value,value) else WheelItem(value))
    }
    val greek=greekKeys[key.main.singleOrNull()]?.let { if(shifted) it.uppercase() else it.toString() }
    if(greek!=null) add(WheelItem(greek))
    val top=up.takeIf { it.isNotEmpty() }?.let { WheelItem(it,key.up) }
    val bottom=down.takeIf { it.isNotEmpty() && it!=up }?.let { WheelItem(it,key.down) }
    val latin=key.main.takeIf { it.length==1 && it[0] in 'a'..'z' && top!=null && bottom!=null }
    val left=latin?.let { WheelItem(it) } ?: greek?.let { choices.remove(it) } ?: choices.values.firstOrNull()?.also { choices.remove(it.label) }
    val right=latin?.let { WheelItem(it.uppercase()) } ?: choices.values.firstOrNull()?.also { choices.remove(it.label) }
    val pinned=listOfNotNull(top,right,bottom,left)
    val tones=toneForms[key.main]?.let { if(shifted) it.uppercase() else it }
    return pinned+listOfNotNull(tones?.let { WheelItem("声调",tones=it) })+choices.values
}

/** Unicode number variants. Roman numerals start at one and have no zero. */
internal fun numberForms(digit:Int):Map<String,List<String>> {
    require(digit in 0..9)
    fun at(vararg alphabets:String)=alphabets.map { it[digit].toString() }
    val roman=if(digit==0) emptyList() else at(" ⅠⅡⅢⅣⅤⅥⅦⅧⅨ"," ⅰⅱⅲⅳⅴⅵⅶⅷⅸ")
    return linkedMapOf(
        "上下标" to at("⁰¹²³⁴⁵⁶⁷⁸⁹","₀₁₂₃₄₅₆₇₈₉")+listOf("⁺","⁻","₊","₋"),
        "罗马" to (roman+listOf("Ⅹ","Ⅺ","Ⅻ","Ⅼ","Ⅽ","Ⅾ","Ⅿ","ⅹ","ⅺ","ⅻ","ⅼ","ⅽ","ⅾ","ⅿ")),
        "圈号" to (at("⓪①②③④⑤⑥⑦⑧⑨","⓿❶❷❸❹❺❻❼❽❾")+
            if(digit==0) listOf("⑩","❿") else at(" ➀➁➂➃➄➅➆➇➈"," ➊➋➌➍➎➏➐➑➒"," ⑴⑵⑶⑷⑸⑹⑺⑻⑼"," ⒈⒉⒊⒋⒌⒍⒎⒏⒐")),
        "中文" to (at("〇一二三四五六七八九","零壹贰叁肆伍陆柒捌玖")+listOf("十","拾","百","佰","千","仟","万","亿")),
        "字形" to (at("0123456789","０１２３４５６７８９")+
            listOf(0x1d7ce,0x1d7d8,0x1d7e2,0x1d7ec,0x1d7f6).map { String(Character.toChars(it+digit)) }+
            listOf("$digit\uFE0F\u20E3")),
        "分数" to "½ ⅓ ⅔ ¼ ¾ ⅕ ⅖ ⅗ ⅘ ⅙ ⅚ ⅛ ⅜ ⅝ ⅞ ％ ‰ ‱".split(" ")
    )
}
