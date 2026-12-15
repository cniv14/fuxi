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
    val words=result?.words.orEmpty().filter { it.scheme!="raw" }
    if(!single) return words
    val parts=fixed+result?.sentence.orEmpty()
    if(parts.isEmpty() || parts.size==1 && fixed.isEmpty()) return words
    val sentence=Segment(parts.joinToString("") { it.text },parts.joinToString("") { it.code },"whole")
    return listOf(sentence)+words.filterNot { it.text==sentence.text && it.code==sentence.code }
}
