package cn.fuxi.input.fuxi

/** Only committed text from this editor. Never persist it or use it for cloud requests. */
internal class EditorHistory {
    private var recent=""
    private var expected=-1
    fun reset(cursor:Int=-1){
        recent=""
        expected=cursor
    }
    fun committed(value:String){
        recent=tail(recent+tail(value))
        if(expected>=0)expected+=value.length
    }
    // A delayed acknowledgement of commitText is not a user navigation.
    fun moved(cursor:Int, end:Int):Boolean{
        if(cursor>=0 && cursor==end && cursor==expected)return false
        reset(if(cursor==end)cursor else -1)
        return true
    }
    fun snapshot(before:CharSequence?):String =
        if(before==null)recent else tail(before.toString())

    companion object {
        const val LIMIT=128
        // An Android cursor offset counts UTF-16 units. Count pairs as one character.
        fun tail(value:String):String {
            var start=value.length
            repeat(LIMIT){
                if(start==0)return value
                start--
                if(start>0 && value[start].isLowSurrogate() && value[start-1].isHighSurrogate())start--
            }
            return value.substring(start)
        }
        fun modelText(value:String):String = buildString {
            val recent=tail(value)
            var i=0
            while(i<recent.length){
                val c=recent[i++]
                if(c.isHighSurrogate() && i<recent.length && recent[i].isLowSurrogate())i++
                append(when {
                    c.isSurrogate() -> '\uFFFD'
                    c.isWhitespace() -> ' '
                    c in 'A'..'Z' -> c.lowercaseChar()
                    else -> c
                })
            }
        }
    }
}
