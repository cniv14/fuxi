package cn.fuxi.input.fuxi

import kotlin.math.ln
import kotlin.math.pow

internal fun continuationPool(chars:String)=(4 until chars.length).filter{
    chars[it] in '一'..'鿿' || chars[it] in '0'..'9' || chars[it] in "，。？！、；："
}
internal fun continuationRoots(chars:String,roots:List<Int>,scores:FloatArray)=roots.take(3).filter{
    (chars[it] in '一'..'鿿' || chars[it] in '0'..'9') && scores[it]>=scores[roots.first()]-ln(20f)
}

// Use only model probabilities. Keep an escape to a single character even
// when a long continuation is highly likely.
internal fun phrasePredictions(
    alphabet:String, roots:List<Int>, first:FloatArray, extensions:List<Int>,
    active:()->Boolean, preview:(List<String>)->Unit, warm:(String,IntArray)->Unit={_,_->}, context:String="", scores:(String)->FloatArray
):List<String>{
    // Reject only degenerate loops. Two-character reduplication is normal.
    fun repeats(text:String,c:Char):Boolean {
        if(text.endsWith("$c$c"))return true
        val next=text+c
        for(n in 2..3)if(next.length>=3*n && next.endsWith(next.takeLast(n).repeat(3)))return true
        return false
    }
    val boundaries=mutableListOf<String>()
    val singles=roots.map { alphabet[it].toString() }
    // Keep recently copied text available, but let a fresh continuation lead.
    fun echoed(s:String)=s.length>=4 && context.takeLast(20).contains(s)
    val phrases=mutableListOf<Pair<String,Float>>()
    fun ranked():List<String>{
        val words=phrases.sortedByDescending{it.second}.map{it.first}.distinct()
        if(words.isEmpty())return singles
        val fresh=words.filterNot(::echoed).toMutableList()
        // Keep a confident completion of the leading character ahead of
        // more speculative long alternatives from lower-ranked roots.
        val primary=fresh.firstOrNull{it.startsWith(singles.first())}
        if(primary!=null && fresh.first()!=primary){
            fresh.remove(primary)
            fresh.add(0,primary)
        }
        val old=words.filter(::echoed)
        val head=if(fresh.isEmpty())singles.take(3)
            else listOf(fresh.first(),singles.first())+fresh.drop(1).take(2)
        return (head+boundaries.take(1)+old.take(1)+singles).distinct().take(8)
    }
    val alternatives=mutableListOf<Pair<String,Float>>()
    var passes=0
    var shown=false
    for(root in extensions){
        var text=alphabet[root].toString()
        val numeric=alphabet[root] in '0'..'9'
        var score=first[root]
        while(text.length<(if(numeric)5 else 10) && passes<12){
            if(!active())return emptyList()
            val next=scores(text)
            passes++
            if(!active())return emptyList()
            var best=-1
            var second=-1
            for(j in next.indices){
                if(best<0 || next[j]>next[best]){
                    second=best
                    best=j
                }else if(second<0 || next[j]>next[second])second=j
            }
            val runner=if(second<0)Float.NEGATIVE_INFINITY else next[second]
            if(numeric){
                // Only use digits emitted by the model. Stop at a predicted
                // unit or before an ambiguous digit, never invent a suffix.
                val c=alphabet[best]
                if(next[best]<ln(.32f) || next[best]-runner<ln(1.5f))break
                if(c !in '0'..'9' && c !in "年月日点分秒个次天岁元")break
                text+=c
                score+=next[best]
                if(c !in '0'..'9')break
                continue
            }
            // Two credible endings for the same first character are useful
            // even when neither wins by enough for automatic continuation.
            if(text.length<=3 && second>=0 && runner>=ln(.16f) &&
                next[best]-runner<ln(1.5f) && alphabet[best] in '一'..'鿿' &&
                alphabet[second] in '一'..'鿿' && root==extensions.first()){
                for(id in listOf(best,second)){
                    val option=text+alphabet[id]
                    if(!repeats(text,alphabet[id]))
                        alternatives.add(option to (score+next[id])/option.length.toFloat().pow(.7f))
                }
                if(alternatives.size==2 && active()){
                    preview((listOf(alternatives[0].first,singles.first(),alternatives[1].first)+singles).distinct().take(8))
                    shown=true
                    if(active())warm(text,intArrayOf(best,second))
                    // Resolve both endings before spending more passes on
                    // unrelated roots. Keep the two short tap targets available.
                    val completed=mutableListOf<String>()
                    for((option,_) in alternatives){
                        var full=option
                        while(full.length<option.length+3 && passes<12){
                            if(!active())return emptyList()
                            val row=scores(full)
                            passes++
                            if(!active())return emptyList()
                            val id=row.indices.maxBy{row[it]}
                            val c=alphabet[id]
                            if(c !in '一'..'鿿' || row[id]<ln(.52f) || repeats(full,c))break
                            full+=c
                        }
                        if(full!=option)completed.add(full)
                    }
                    if(completed.isNotEmpty()){
                        val choices=alternatives.map{it.first}
                        return (completed.take(1)+singles.first()+completed.drop(1)+choices+singles).distinct().take(8)
                    }
                }
                break
            }
            // A plausible stop after a short word is also a useful tap target.
            // Retain it while exploring a higher-probability longer continuation.
            if(text.length>=2 && second>=0 && alphabet[second] in " ，。？！、；：,.!?" &&
                runner>=ln(.12f) && alphabet[best] in '一'..'鿿' && root==extensions.first()){
                boundaries.add(text)
            }
            val minProb=when(text.length){1->.15f;2,3->.30f;else->.45f}
            if(best<0 || alphabet[best] !in '一'..'鿿' || next[best]<ln(minProb) ||
                next[best]-runner<ln(1.5f))break
            val c=alphabet[best]
            if(repeats(text,c))break
            text+=c
            score+=next[best]
        }
        if(text.length>1){
            // Reward saved keystrokes, but do not force an unlikely alternate root to the front.
            val utility=score/text.length.toFloat().pow(.7f)+.3f*ln(text.length.toFloat())+
                .45f*(first[root]-first[roots.first()])
            if(utility>=first[roots.first()]-2.5f){
                phrases.add(text to utility)
                if(!shown && !echoed(text) && extensions.size>1 && active()){
                    preview(ranked())
                    shown=true
                }
            }
        }
    }
    if(alternatives.isNotEmpty()){
        val options=alternatives.sortedByDescending{it.second}.map{it.first}
        return (listOf(options.first(),singles.first(),options.last())+ranked()+singles).distinct().take(8)
    }
    return ranked()
}


// Publish likely English completions without waiting for every low-probability
// branch. Preserve the original eight root slots and never emit a repeated loop.
internal fun latinPredictions(
    alphabet:String, roots:List<Int>, first:FloatArray, prefix:String, active:()->Boolean,
    preview:(List<String>)->Unit, scores:(String)->FloatArray
):List<String>{
    val choices=roots.map{prefix+alphabet[it]}.toMutableList()
    var budget=24
    var shown=false
    for((index,root) in roots.withIndex()){
        if(budget==0 || first[root]<first[roots.first()]-ln(40f))break
        var text=choices[index]
        for(step in 1..10){
            if(!active())return emptyList()
            if(budget==0)break
            budget--
            val z=scores(text)
            if(!active())return emptyList()
            val id=z.indices.maxBy{z[it]}
            val c=alphabet[id]
            if(c !in 'a'..'z' || z[id]<ln(.13f) || text.endsWith("$c$c"))break
            val longer=text+c
            if(longer.length>=6 && longer.endsWith(longer.takeLast(2).repeat(3)))break
            text=longer
        }
        if(text!=choices[index]){
            choices[index]=text
            if(!shown && active()){
                preview(choices.toList())
                shown=true
            }
        }
    }
    return choices
}
