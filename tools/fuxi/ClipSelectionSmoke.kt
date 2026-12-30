package cn.fuxi.input.fuxi

fun main(){
    val selection=ClipSelection()
    check(!selection.toggle("\uD83D") && selection.size==0)
    selection.next()
    selection.next()
    val first="😀".repeat(16383)
    check(selection.toggle(first) && selection.toggle("汉a"))
    check(selection.joined().toByteArray().size==65536)
    selection.next()
    check(selection.joined().fitsClipboard()) { "separator made the existing selection unpasteable" }
    check(selection.label=="连写" && selection.size==2 && selection.position("汉a")==2)
    check(selection.toggle("汉a") && selection.toggle("汉"))
    selection.next()
    check(selection.joined()==first+"\n汉" && selection.joined().fitsClipboard())
    selection.next()
    check(selection.joined()==first+" 汉" && !selection.toggle("a"))
    selection.clear()
    repeat(50){check(selection.toggle(it.toString()))}
    check(!selection.toggle("extra") && selection.size==50)
    check(selection.toggle("0") && selection.toggle("extra") && selection.position("extra")==50)
    println("Clipboard selection: UTF-8 limit, separator rejection, removal, clear and count OK")
}
