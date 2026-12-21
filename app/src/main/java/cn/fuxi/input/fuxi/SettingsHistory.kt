package cn.fuxi.input.fuxi

/** Each saved pair is a page and its own vertical offset. Guide steps share one entry. */
internal class SettingsHistory(start:Int, saved:IntArray?=null) {
    private data class Entry(val page:Int,val y:Int)
    private val stack=mutableListOf(Entry(-1,0))
    val page get()=stack.last().page
    val offset get()=stack.last().y

    init {
        if(saved!=null && saved.size>=2 && saved.size%2==0 && saved[0]==-1) {
            stack.clear()
            for(i in saved.indices step 2) stack.add(Entry(saved[i],saved[i+1]))
        } else open(start,0)
    }

    private fun remember(y:Int) { stack[stack.lastIndex]=Entry(page,y) }
    fun save(y:Int):IntArray {
        remember(y)
        return stack.flatMap { listOf(it.page,it.y) }.toIntArray()
    }

    fun open(next:Int,y:Int) {
        remember(y)
        val index=stack.indexOfLast { it.page==next }
        when {
            index>=0 -> stack.subList(index+1,stack.size).clear()
            page in 8..12 && next in 8..12 -> stack[stack.lastIndex]=Entry(next,0)
            else -> stack.add(Entry(next,0))
        }
    }
    fun back():Boolean {
        if(stack.size==1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }
}
