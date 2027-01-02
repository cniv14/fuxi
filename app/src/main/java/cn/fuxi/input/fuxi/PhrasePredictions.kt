package cn.fuxi.input.fuxi

import kotlin.math.ln
import kotlin.math.pow

// Use only model probabilities. Keep an escape to a single character even
// when a long continuation is highly likely.
internal fun phrasePredictions(
    alphabet:String, roots:List<Int>, first:FloatArray, extensions:List<Int>,
    active:()->Boolean, preview:(List<String>)->Unit, scores:(String)->FloatArray
):List<String>{
    val singles=roots.map { alphabet[it].toString() }
    val phrases=mutableListOf<Pair<String,Float>>()
    fun ranked():List<String>{
        val words=phrases.sortedByDescending{it.second}.map{it.first}.distinct()
        if(words.isEmpty())return singles
        return (listOf(words.first(),singles.first())+words.drop(1).take(2)+singles).distinct().take(8)
    }
    var passes=0
    for(root in extensions){
        var text=alphabet[root].toString()
        var score=first[root]
        while(text.length<10 && passes<12){
            if(!active())return emptyList()
            val next=scores(text)
            passes++
            if(!active())return emptyList()
            var best=-1
            var runner=Float.NEGATIVE_INFINITY
            for(j in next.indices){
                if(best<0 || next[j]>next[best]){
                    if(best>=0)runner=next[best]
                    best=j
                }else if(next[j]>runner)runner=next[j]
            }
            val minProb=when(text.length){1->.15f;2,3->.30f;else->.45f}
            if(best<0 || alphabet[best] !in '一'..'鿿' || next[best]<ln(minProb) ||
                next[best]-runner<ln(1.5f))break
            val c=alphabet[best]
            if(text.endsWith("$c$c") || (text.length>=5 && (text+c).takeLast(6).let{it.take(3)==it.takeLast(3)}))break
            text+=c
            score+=next[best]
        }
        if(text.length>1){
            // Reward saved keystrokes, but do not force an unlikely alternate root to the front.
            val utility=score/text.length.toFloat().pow(.7f)+.3f*ln(text.length.toFloat())
            if(utility>=first[roots.first()]-2.5f){
                phrases.add(text to utility)
                if(phrases.size==1 && extensions.size>1 && active())preview(ranked())
            }
        }
    }
    return ranked()
}
