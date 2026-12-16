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

internal data class WheelBounds(val left:Int,val top:Int,val size:Int)

internal fun wheelBounds(x:Float,y:Float,count:Int,density:Float,percent:Int,dx:Int,dy:Int,
                         left:Int,top:Int,right:Int,bottom:Int):WheelBounds {
    val base=if(count>7) 226 else 202
    val size=minOf((base*density*percent.coerceIn(WheelSettings.scale)/100).roundToInt(),
        right-left,bottom-top).coerceAtLeast(0)
    fun origin(touch:Float,shift:Int,start:Int,end:Int)=
        (touch+shift*density-size/2f).roundToInt().coerceIn(start,maxOf(start,end-size))
    return WheelBounds(origin(x,dx.coerceIn(WheelSettings.horizontal),left,right),
        origin(y,dy.coerceIn(WheelSettings.vertical),top,bottom),size)
}

internal fun wheelSector(x:Float,y:Float,radius:Float,count:Int):Int {
    val distance=kotlin.math.hypot(x,y)
    if(count<=0 || distance<radius*.39f || distance>radius*1.45f) return -1
    val fraction=kotlin.math.atan2(x.toDouble(),-y.toDouble())/(2*Math.PI)
    return ((fraction+1)*count).roundToInt()%count
}
