package cn.fuxi.input.fuxi
fun main(){
    val s=ClipSelection()
    val a="第二条👩🏽‍💻"
    val b="first🇨🇳"
    check(s.toggle(a)&&s.toggle(b))
    check(s.position(a)==1 && s.position(b)==2)
    for(gap in listOf("\n"," ","")){
        check(s.joined()==a+gap+b)
        check(typingUnits(s.joined()).joinToString("")==s.joined())
        check(s.next())
    }
    check(s.toggle(a)&&s.toggle(a)&&s.joined()==b+"\n"+a)
    val pieces=listOf("伏","羲","A","e\u0301","👩🏽‍💻","🇨🇳","👍🏼","👨‍👩‍👧‍👦","\r\n","𠮷","1️⃣")
    check(typingUnits(pieces.joinToString(""))==pieces)
    check(typingUnits("").isEmpty())
    s.clear()
    check(s.toggle("a".repeat(65536))&&!s.toggle("b"))
    println("OK: order, deselect/reselect, separators, graphemes, 64KiB limit")
}
