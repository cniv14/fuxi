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
