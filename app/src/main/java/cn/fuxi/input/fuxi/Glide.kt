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

internal data class TraceKey(val key:Char,var x:Float,var y:Float,val time:Long,var end:Long=time)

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
        // Stable expansion order breaks equal-cost ties. Avoid a list per prefix.
        val expanded=ArrayList<Pair<String,Float>>(beam.size*2)
        for((s,cost) in beam) {
            expanded.add(s+b.key to (cost+1-keep))
            if(keep<1) expanded.add(s to (cost+keep))
        }
        expanded.sortBy { it.second }
        val seen=HashSet<String>()
        beam=buildList(64) {
            for(entry in expanded) {
                if(seen.add(entry.first))add(entry)
                if(size==64)break
            }
        }
    }
    val codes=LinkedHashSet<String>()
    for(i in 0 until minOf(16,beam.size))codes.add(beam[i].first)
    codes.add(buildString { for(sample in path)append(sample.key) })
    for(i in 0 until minOf(5,beam.size)) {
        val s=beam[i].first
        for(j in s.indices) {
            codes.add(s.take(j)+s[j]+s.drop(j))
            if(codes.size==128)return codes.toList()
        }
    }
    for(i in 16 until beam.size) {
        codes.add(beam[i].first)
        if(codes.size==128)break
    }
    return codes.toList()
}

/** Keep short case flicks and boundary jitter separate from word gestures. */
internal class GlideTrack {
    private val samples=ArrayList<TraceKey>(48)
    private var originX=0f
    private var originY=0f
    private var range=0f
    private var width=1f
    private var height=1f
    private var letters=0
    private var enterX=0f
    private var enterY=0f
    val empty get()=samples.isEmpty()

    fun clear() {
        samples.clear()
        range=0f
        letters=0
    }

    fun record(key:Char,cell:Slot,x:Float,y:Float,time:Long) {
        if(empty) {
            originX=x
            originY=y
            width=(cell.right-cell.left).coerceAtLeast(1).toFloat()
            height=(cell.bottom-cell.top).coerceAtLeast(1).toFloat()
        }
        range=max(range,hypot((x-originX)/width,(y-originY)/height))
        val last=samples.lastOrNull()
        if(last?.key==key) {
            last.end=time
            // Use the real path through the key. Staggered rows otherwise create
            // artificial corners even on a perfectly straight stroke.
            last.x=(enterX+x)*.5f
            last.y=(enterY+y)*.5f
        } else {
            // Keep both endpoints. Prefer dropping a brief transit point, avoiding
            // adjacent duplicate keys when the finger doubles back.
            if(samples.size==48) {
                var drop=1
                var shortest=Long.MAX_VALUE
                for(i in 1 until samples.lastIndex) {
                    val duration=samples[i].end-samples[i].time
                    if(duration<shortest && samples[i-1].key!=samples[i+1].key){
                        shortest=duration
                        drop=i
                    }
                }
                samples.removeAt(drop)
                if(samples[drop-1].key==samples[drop].key)samples.removeAt(drop)
            }
            letters=letters or (1 shl (key-'a'))
            enterX=x
            enterY=y
            samples.add(TraceKey(key,x,y,time))
        }
    }

    fun ready(percent:Int)=letters.countOneBits()>=3 && range*100>=percent.coerceIn(80,250)
    fun finish()=samples.toList().also { clear() }
}

/** Keep the first screen of exact results stable, including after cloud refresh. */
internal fun Choices.withSuggestions(exact:List<Segment>,suggestions:List<Segment>):Choices {
    if(suggestions.isEmpty()) return copy(words=exact,alternatives=emptySet())
    val known=exact.mapTo(mutableSetOf(text)) { it.text }
    val extra=suggestions.filter { known.add(it.text) }
    val ordered=exact.take(5)+extra.take(2)+exact.drop(5)+extra.drop(2)
    return copy(words=ordered,alternatives=extra.toSet())
}
