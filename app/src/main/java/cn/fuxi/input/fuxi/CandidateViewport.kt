package cn.fuxi.input.fuxi

/** Only move enough to expose the active word, even on a very long sentence. */
internal fun revealWord(current:Int,viewport:Int,content:Int,left:Int,right:Int,tail:Boolean):Int {
    val desired=when {
        right-left>viewport -> if(tail) right-viewport else left
        left<current -> left
        right>current+viewport -> right-viewport
        else -> current
    }
    return desired.coerceIn(0,(content-viewport).coerceAtLeast(0))
}

internal fun keepCandidates(resolving:Boolean,hasSnapshot:Boolean)=resolving && hasSnapshot

internal fun candidateWords(single:Boolean,fixed:List<Segment>,result:Choices?):List<Segment> {
    val words=result?.words.orEmpty()
    val tail=result?.sentence.orEmpty()
    if(!single || (fixed.isEmpty() && tail.size<=1)) {
        return if(words.none { it.scheme=="raw" }) words else words.filterNot { it.scheme=="raw" }
    }
    val parts=fixed+tail
    val sentence=Segment(parts.joinToString("") { it.text },parts.joinToString("") { it.code },"whole")
    return buildList(words.size+1) {
        add(sentence)
        words.filterTo(this) { it.scheme!="raw" && (it.text!=sentence.text || it.code!=sentence.code) }
    }
}

// A roll selects by position. Never insert suggestions under a moving selection.
internal fun cloudMenuAvailable(page:Int,rolling:Int,browsing:Boolean)=
    page==0 && rolling<0 && !browsing

internal fun canMoveHighlight(previous:Int,selected:Int,count:Int,reverse:Boolean)=
    !reverse && previous!=selected && previous in 0 until count && selected in 0 until count
