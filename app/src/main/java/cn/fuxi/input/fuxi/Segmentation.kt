package cn.fuxi.input.fuxi

import kotlin.math.roundToInt

internal data class Join(val start:Int,val end:Int)
internal data class Boundaries(val cuts:Set<Int>,val joins:Set<Join>)

/** Offsets count input keys, including a locked prefix. Never split inside that prefix. */
internal fun Boundaries.reshape(parts:List<Segment>,locked:Int,index:Int,split:Boolean,fraction:Float):Boundaries? {
    if(index !in locked..parts.lastIndex) return null
    val left=parts.take(index).sumOf { it.code.length }
    val size=parts[index].code.length
    if(split) {
        if(size<2) return null
        val at=left+(size*fraction).roundToInt().coerceIn(1,size-1)
        return Boundaries(cuts+at,joins.filterNot { at>it.start && at<it.end }.toSet())
    }
    if(parts.size-locked<2) return null
    val span=if(index<parts.lastIndex) Join(left,left+size+parts[index+1].code.length)
        else Join(left-parts[index-1].code.length,left+size)
    return Boundaries(cuts.filterNot { it>span.start && it<span.end }.toSet(),
        joins.filterNot { it.start<span.end && it.end>span.start }.toSet()+span)
}

internal fun Choices.joined(code:String):Choices {
    val exact=words.firstOrNull { it.code.length==code.length && it.scheme!="raw" }
    val combined=exact ?: Segment(text+code.drop(sentence.sumOf { it.code.length }),code,"bundle")
    return Choices(listOf(combined),(listOf(combined)+words).distinct())
}

internal fun List<Segment>.pathWord()=Segment(joinToString("") { it.text },joinToString("") { it.code },"path")

internal fun Choices.menuWithPaths(local:List<Segment>):List<Segment> {
    val end=sentence.lastOrNull()?.code?.length ?: return local
    val variants=paths.filter { it.lastOrNull()?.code?.length!=end }
        .map { it.pathWord() }.distinctBy { it.text }.filter { it.text!=text }
    return (local.take(3)+variants.take(2)+local.drop(3)+variants.drop(2)).distinctBy { it.text to it.code }
}

internal enum class WordAction(val title:String) {
    Raise("提高"), Pin("置顶"), Pick("选中"), Lower("降低"), Forget("忘记"), Reset("还原")
}

internal fun nextPriority(current:Int,action:WordAction)=when(action) {
    WordAction.Raise -> if(current==100) 100 else current.coerceAtMost(8)+1
    WordAction.Lower -> if(current==100) 0 else (current-1).coerceAtLeast(-9)
    WordAction.Pin -> 100
    WordAction.Reset,WordAction.Forget -> 0
    WordAction.Pick -> current
}

internal class Priorities(private val scores:Map<Segment,Int>) {
    fun raised(word:Segment)=(scores[word] ?: 0)>0
    fun explicit(word:Segment)=(scores[word] ?: 0)!=0
    fun order(words:List<Segment>)=if(scores.isEmpty()) words else words.sortedByDescending { scores[it] ?: 0 }
    fun apply(base:Choices):Choices {
        if(scores.isEmpty() || base.sentence.isEmpty()) return base
        val first=base.sentence.first()
        val code=base.sentence.joinToString("") { it.code }
        val whole=base.sentence.pathWord()
        val matches=(listOf(first)+base.words).filter { it.code==first.code && it.scheme!="raw" }
        val replacement=order(matches).firstOrNull() ?: first
        val exact=base.words.filter { it.code==code && (scores[it] ?: 0)>0 }
        val current=scores[whole] ?: 0
        val preferred=order(exact+base.paths.map { it.pathWord() })
            .firstOrNull { (scores[it] ?: 0)>current }
        val parts=when {
            preferred==null -> listOf(replacement)+base.sentence.drop(1)
            preferred.scheme=="path" -> base.paths.first { it.pathWord()==preferred }
            else -> listOf(preferred)
        }
        return base.copy(sentence=parts,words=order(base.words))
    }
}

internal object WheelSettings {
    val scale = 70..150
    val horizontal = -60..60
    val vertical = -100..100
}

internal data class WheelSlice(val angle:Float,val start:Float,val width:Float,val inner:Float,val outer:Float) {
    val middle get()=(inner+outer)/2
    fun contains(degrees:Float)=(degrees-start+720f)%360f<=width
}

internal data class WheelFan(val cx:Float,val cy:Float,val radius:Float,val start:Float,val sweep:Float,
                            val slices:List<WheelSlice>,val tones:List<WheelSlice>) {
    fun hit(angle:Float,fraction:Float):Int {
        if(fraction<.38f || fraction>1.48f) return -1
        return slices.indexOfFirst { it.contains(angle) && (if(it.outer<.9f) fraction<.66f else it.inner<.6f || fraction>=.66f) }
    }
}

internal fun wheelTravel(percent:Int)=percent.coerceIn(20,100)/100f

/** Find the largest arc that fits the visible window, keeping the pivot at the press. */
internal fun wheelFan(x:Float,y:Float,density:Float,percent:Int,dx:Int,dy:Int,
                      left:Int,top:Int,right:Int,bottom:Int,angles:List<Float>,toneIndex:Int,numeric:Boolean=false):WheelFan {
    val cx=(x+dx.coerceIn(WheelSettings.horizontal)*density).coerceIn(left.toFloat(),right.toFloat())
    val cy=(y+dy.coerceIn(WheelSettings.vertical)*density).coerceIn(top.toFloat(),bottom.toFloat())
    // Secondary choices need space only along their own arc. Allow a small
    // reduction in scale to keep a whole ring when it almost fits.
    val shortest=minOf(right-left,bottom-top).toFloat()
    val requested=(if(numeric) 148 else if(angles.size>7) 113 else 101)*density*percent.coerceIn(WheelSettings.scale)/100
    val margin=minOf(cx-left,right-cx,cy-top,bottom-cy)
    val room=minOf(maxOf(cx-left,right-cx),maxOf(cy-top,bottom-cy))
    val limit=minOf(requested,shortest*.5f,if(toneIndex>=0) room/1.24f else room)
    val radius=if(margin>=limit*.90f) minOf(margin,limit) else limit
    fun arc(reach:Float):Pair<Float,Float> {
        if(margin>=reach) return 0f to 360f
        val fits=BooleanArray(360) { i ->
            val rad=Math.toRadians(i.toDouble())
            val px=cx+kotlin.math.sin(rad)*reach
            val py=cy-kotlin.math.cos(rad)*reach
            px>=left && px<=right && py>=top && py<=bottom
        }
        var run=0
        var longest=0
        var from=0
        for(i in 0 until 720) {
            run=if(fits[i%360]) run+1 else 0
            if(run>longest) { longest=run; from=(i-run+1)%360 }
        }
        return from.toFloat() to (longest-1).coerceIn(0,360).toFloat()
    }
    val (start,sweep)=arc(radius)
    val full=sweep==360f
    val slots=if(full) angles.map { a ->
        val before=angles.minOf { if(it==a) 360f else (a-it+360f)%360f }/2f
        val after=angles.minOf { if(it==a) 360f else (it-a+360f)%360f }/2f
        WheelSlice(a,a-before,before+after,.515f,.925f)
    } else {
        // Rotate the order, preserving clockwise neighbours even across the zero angle.
        val first=start+(sweep-360f)/2f
        val order=angles.indices.sortedBy { (angles[it]-first+720f)%360f }.toMutableList()
        val inner=if(sweep/angles.size*radius<1950f*density) (angles.size*.4f).roundToInt() else 0
        if(toneIndex in order.take(inner)) { order.remove(toneIndex); order.add(toneIndex) }
        angles.indices.map { i ->
            val j=order.indexOf(i)
            val inside=j<inner
            val width=sweep/(if(inside) inner else angles.size-inner)
            val a=start+width*(if(inside) j else j-inner)
            WheelSlice((a+width/2f)%360f,a,width,if(inside) .355f else if(inner>0) .68f else .49f,
                if(inside) .64f else .97f)
        }
    }
    val tones=if(toneIndex<0) emptyList() else {
        val center=slots[toneIndex].angle
        // Use a smaller outer annulus only on narrow displays. Reposition
        // the submenu independently instead of clipping the first ring.
        var outer=1.445f
        var available=arc(radius*outer)
        while(available.second<75f && outer>1.20f) {
            outer-=.045f
            available=arc(radius*outer)
        }
        val (from,span)=available
        val width=minOf(span,180f)
        val delta=(center-from-span/2+900f)%360f-180f
        val first=if(span==360f) center-90f else from+((span-width)/2+delta).coerceIn(0f,span-width)
        List(4) { i -> WheelSlice((first+(i+.5f)*width/4)%360f,first+i*width/4,width/4,1.005f,outer-.012f) }
    }
    return WheelFan(cx,cy,radius,start,sweep,slots,tones)
}

// Screen angles, clockwise from the top. Each quadrant shares its space equally.
internal fun wheelAngles(count:Int):List<Float> {
    if(count<4) return List(count) { it*360f/count }
    val angles=mutableListOf(0f,90f,180f,270f)
    val quadrants=listOf(0,2,1,3)
    for(i in 0 until count-4) {
        val steps=2+(count-5-i%4)/4
        angles.add(90f*(quadrants[i%4]+(i/4+1f)/steps))
    }
    return angles
}

internal fun wheelAngle(x:Float,y:Float) =
    (Math.toDegrees(kotlin.math.atan2(x.toDouble(),-y.toDouble())).toFloat()+360f)%360f
internal fun swipeDirection(dx:Float,dy:Float,density:Float,up:Int,down:Int):Int {
    if(kotlin.math.abs(dx)>kotlin.math.abs(dy))
        return if(kotlin.math.abs(dx)<16*density) -1 else if(dx>0) 1 else 3
    val sensitivity=if(dy<0) up else down
    if(kotlin.math.abs(dy)<(13+2*(5-sensitivity.coerceIn(1,9)))*density) return -1
    return if(dy<0) 0 else 2
}

/** Concentric number menus use the same arc for painting and hit testing. */
internal fun WheelFan.numberRing(count:Int,inner:Boolean):List<WheelSlice> {
    val tracks=if(!inner && count*22f>sweep) 2 else 1
    val split=if(tracks==2) (count*.44f).roundToInt() else count
    return List(count) { i ->
        val first=i<split
        val step=sweep/(if(first) split else count-split)
        val from=start+step*(if(first) i else i-split)
        WheelSlice((from+step/2)%360,from,step,
            if(inner) .235f else if(first) .56f else .79f,
            if(inner) .535f else if(first && tracks==2) .77f else .985f)
    }
}

internal fun List<WheelSlice>.numberHit(angle:Float,reach:Float)=indexOfFirst {
    it.contains(angle) && reach>=it.inner-.015f && reach<=it.outer+.015f
}
