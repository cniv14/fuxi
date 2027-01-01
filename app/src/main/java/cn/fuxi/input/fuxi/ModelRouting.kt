package cn.fuxi.input.fuxi

/** Count the traditional result, never the number of keys or dictionary edges. */
internal fun useTraditionalOnly(enabled:Boolean, locked:List<Segment>, pending:List<Segment>):Boolean {
    if(!enabled)return false
    var count=0
    for(part in locked.asSequence()+pending.asSequence()){
        if(part.scheme=="raw" || part.scheme=="literal")continue
        count+=part.text.codePointCount(0,part.text.length)
        if(count>1)return false
    }
    return count==1
}
