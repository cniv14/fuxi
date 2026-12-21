package cn.fuxi.input.fuxi

import kotlin.math.*

/** Derive neighbours from the current (possibly freeform) key rectangles. */
internal fun KeyPage.neighbours(slots:List<Slot>):Map<Char,String> {
    val letters=slots.mapNotNull { s -> this[s.pos].main.singleOrNull()?.takeIf { it in 'a'..'z' }?.let { it to s } }
    return letters.associate { (key,a) ->
        key to letters.mapNotNull { (letter,b) ->
            val dx=2f*(a.center-b.center)/(a.right-a.left+b.right-b.left).coerceAtLeast(1)
            val dy=(a.top+a.bottom-b.top-b.bottom).toFloat()/(a.bottom-a.top+b.bottom-b.top).coerceAtLeast(1)
            val dist=hypot(dx,dy)
            if(letter!=key && dist<=1.32f) letter to dist else null
        }.sortedBy { it.second }.take(6).joinToString("") { it.first.toString() }
    }
}

internal fun nearSpellings(code:String,neighbours:Map<Char,String>):List<String> {
    if(code.length !in 1..20 || code.any { it !in 'a'..'z' }) return emptyList()
    return buildList {
        for(rank in 0..5) for(i in code.indices.reversed()) {
            val c=neighbours[code[i]]?.getOrNull(rank) ?: continue
            add(code.replaceRange(i,i+1,c.toString()))
        }
    }
}

internal data class TraceKey(val key:Char,val x:Float,val y:Float,val time:Long,var end:Long=time)

/** Keep endpoints and favour bends/dwell points over keys crossed in transit. */
internal fun glideSpellings(path:List<TraceKey>):List<String> {
    if(path.size !in 2..48) return emptyList()
    var beam=listOf("" to 0f)
    for((i,b) in path.withIndex()) {
        val a=path.getOrNull(i-1)
        val c=path.getOrNull(i+1)
        val keep=if(a==null || c==null) 1f else {
            val dx=b.x-a.x
            val dy=b.y-a.y
            val ex=c.x-b.x
            val ey=c.y-b.y
            val turn=1f-(dx*ex+dy*ey)/(hypot(dx,dy)*hypot(ex,ey)).coerceAtLeast(.001f)
            (.1f+turn*.66f+(b.end-b.time)/150f).coerceIn(.1f,.96f)
        }
        beam=beam.flatMap { (s,cost) ->
            buildList {
                add(s+b.key to (cost+1-keep))
                if(keep<1) add(s to (cost+keep))
            }
        }.sortedBy { it.second }.distinctBy { it.first }.take(64)
    }
    val codes=beam.map { it.first }
    return (codes.take(16)+listOf(path.joinToString("") { it.key.toString() })+
        codes.take(5).flatMap { s -> s.indices.map { i -> s.take(i)+s[i]+s.drop(i) } }+codes.drop(16))
        .distinct().take(128)
}
