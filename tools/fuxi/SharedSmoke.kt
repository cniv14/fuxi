package cn.fuxi.input.fuxi

import java.io.File

/** Exercise the Android reader and both consumers with the very same checkpoint instance. */
fun main(args:Array<String>){
    val model=NextTransformer(File(args.single()).readBytes())
    val left="天气"
    val before=listOf(Segment("苹果","xy","test"),Segment("晴朗","xy","test"))
    val base=Choices(listOf(before.first()),before)
    val ranked=RankedMenu(base).rank(model.semantic(left,before){true})
    check(ranked.words.first()===before.last() && ranked.sentence===base.sentence)
    check(model.semantic(left,before){false}===before)
    val next=model.causalWords(left){true}
    check("晴朗" in next)
    val locked=Segment("天气","tq","test")
    val split=listOf(Segment("晴","x","test"),Segment("朗","y","test"))
    val illegal=listOf(Segment("晴朗","zz","test"))
    val pending=base.copy(paths=listOf(split))
    check(model.refine(base,"xy",locked.text){true}===base)
    check(model.refine(base.copy(paths=listOf(illegal)),"xy",locked.text){true}.sentence==base.sentence)
    check(model.refine(pending,"xy",locked.text){false}===pending)
    val revised=model.refine(pending,"xy",locked.text){true}
    check(revised.sentence==split && base.sentence in revised.paths)
    check(locked.text=="天气" && base.sentence==listOf(before.first()))
    check(model.refine(revised,"xy",locked.text){true}===revised)
    val samples=LongArray(30){
        val start=System.nanoTime()
        model.semantic(left,before){true}
        model.causalWords(left){true}
        System.nanoTime()-start
    }.sorted()
    println("Same FXT2: rank target 2 -> 1, next=$next, split fallback/revision OK")
    println("JVM semantic + next (30 pairs), p50=${samples[14]/1000} us p95=${samples[28]/1000} us")
}
