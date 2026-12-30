package cn.fuxi.input.fuxi

import kotlin.math.abs

fun main(){
    // Reference implementation for ordinary distances and direction changes.
    fun original(d:Float,moves:List<Float>)=buildList {
        var x=if(moves.first()>0)-5*d else 5*d
        for(dx in moves)while(abs(dx-x)>=20*d){
            val forward=dx>x
            x+=if(forward)20*d else -20*d
            add(forward)
        }
    }
    for(d in listOf(1f,1.5f,2.625f,3f))for(sign in listOf(-1,1)){
        val moves=listOf(16,34,35,92,92,31,0,-42,-42).map { it*d*sign }
        val drag=DeleteDrag(d)
        val sent=mutableListOf<Boolean>()
        for(dx in moves)drag.move(dx,sent::add)
        check(sent==original(d,moves))
    }
    val drag=DeleteDrag(1f)
    val sent=mutableListOf<Boolean>()
    drag.move(-150f){ sent.add(it);drag.cancel() }
    drag.move(-150f,sent::add)
    check(sent==listOf(false))
    val burst=DeleteDrag(1f)
    sent.clear()
    for(dx in listOf(Float.NaN,Float.POSITIVE_INFINITY,-1000f,-1000f))burst.move(dx,sent::add)
    check(sent==List(16){false})
    burst.move(-980f,sent::add)
    check(sent.size==17 && sent.last())
    println("Delete drag: ordinary equivalence 8/8, cancel 7 -> 1, burst 50 -> 16, no UP replay")
}
