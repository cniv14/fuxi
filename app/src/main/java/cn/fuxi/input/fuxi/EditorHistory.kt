package cn.fuxi.input.fuxi

/** Only committed text from this editor. Never persist it or use it for cloud requests. */
internal class EditorHistory {
    private var recent=""
    private var expected=-1
    private val pendingCursors=ArrayDeque<Int>()
    fun reset(cursor:Int=-1,end:Int=cursor){
        recent=""
        pendingCursors.clear()
        // commitText replaces the selection starting at the lower UTF-16 offset.
        expected=minOf(cursor,end)
    }
    fun committed(value:String,remember:Boolean=true){
        recent=if(remember)tail(recent+tail(value)) else ""
        if(expected>=0 && value.isNotEmpty()){
            expected+=value.length
            if(pendingCursors.size==LIMIT)pendingCursors.removeFirst()
            pendingCursors.addLast(expected)
        }
    }
    // A delayed acknowledgement of commitText is not a user navigation.
    fun moved(cursor:Int, end:Int):Boolean{
        if(cursor>=0 && cursor==end){
            // Android can acknowledge multiple commits separately or coalesce them.
            // Once acknowledged, an earlier position is a real backtrack again.
            val index=pendingCursors.indexOf(cursor)
            if(index>=0){
                repeat(index+1){pendingCursors.removeFirst()}
                return false
            }
            if(cursor==expected)return false
        }
        reset(cursor,end)
        return true
    }
    fun snapshot(before:CharSequence?):String =
        if(before==null)recent else tail(before.toString())

    // Keep a confirmed longer prefix if a subsequent read is empty or truncated.
    fun localPrefix(before:String?,commit:String):String {
        recent=predictionPrefix(before,recent,commit)
        return recent
    }
    // A later post-commit read may time out or return only the latest word.
    // Retain the confirmed editor prefix for that same session.
    fun localSnapshot(before:String?):String {
        if(!before.isNullOrEmpty() && !recent.endsWith(before))recent=tail(before)
        return recent
    }

    companion object {
        const val LIMIT=128

        // Only local inference may fall back to text from this same editor session.
        fun predictionPrefix(before:String?,recent:String,commit:String):String {
            val end=tail(commit)
            val local=if(recent.endsWith(end))tail(recent) else end
            if(before==null || !before.endsWith(end))return local
            return if(local.endsWith(before))local else tail(before)
        }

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
