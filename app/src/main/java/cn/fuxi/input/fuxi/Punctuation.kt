package cn.fuxi.input.fuxi

/** Digits and Latin text are independent of the punctuation width. */
internal fun punctuation(value:String,full:Boolean):String {
    if(value.length!=1) return value
    val c=value[0]
    if(!full) return when(c) {
        '。','．' -> "."
        '，' -> ","
        '“','”' -> "\""
        '‘','’' -> "'"
        else -> if(c in '！'..'～' && !(c-0xfee0).isLetterOrDigit()) (c-0xfee0).toString() else value
    }
    return when(c) {
        '.' -> "。"
        else -> if(c in '!'..'~' && !c.isLetterOrDigit()) (c+0xfee0).toString() else value
    }
}

internal fun wideText(value:String):String=buildString {
    for(c in value) append(when {
        c==' ' -> '　'
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' -> c+0xfee0
        else -> c
    })
}

/** Ordinary punctuation is committed by the keyboard, never passed to Rime. */
internal fun keyOutput(value:String,symbolsFull:Boolean,latinFull:Boolean):String {
    val out=punctuation(value,symbolsFull)
    return if(latinFull) wideText(out) else out
}
