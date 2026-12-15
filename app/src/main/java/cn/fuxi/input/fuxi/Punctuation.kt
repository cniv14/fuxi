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
        '"' -> "“"
        '\'' -> "‘"
        else -> if(half in '!'..'~' && !half.isLetterOrDigit()) (half+0xfee0).toString() else value
    }
}
