package cn.fuxi.input.fuxi

/** Only contiguous Chinese segments from one actual encoder can form a phrase.
 * A source ID for an imported schema includes its package, so two Rime packages
 * using the same schema_id cannot borrow each other's words. */
internal fun Segment.canJoin():Boolean {
    if(scheme=="natural" && code.length%2!=0) return false
    if(scheme in listOf("","english","raw","literal","phrase","cloud","bundle","path","whole") ||
        code.length !in 1..48 || text.isEmpty() || code.any { it !in 'a'..'z' }) return false
    var at=0
    while(at<text.length) {
        val point=text.codePointAt(at)
        if(point !in 0x3400..0x4dbf && point !in 0x4e00..0x9fff &&
            point !in 0x20000..0x323af) return false
        at+=Character.charCount(point)
    }
    return true
}

internal data class PhraseSpan(val start:Int,val end:Int,val segment:Segment)

/** Mirrors fork/learned_phrases.h. Never filter barriers out of the original sequence. */
internal fun phraseSpans(parts:List<Segment>,previous:Int=0):List<PhraseSpan> = buildList {
    for(end in maxOf(2,previous+1)..parts.size) {
        val last=parts[end-1]
        if(!last.canJoin()) continue
        var code=last.code
        var text=last.text
        for(start in end-2 downTo maxOf(0,end-4)) {
            val left=parts[start]
            if(left.scheme!=last.scheme || !left.canJoin()) break
            code=left.code+code
            text=left.text+text
            val chars=text.codePointCount(0,text.length)
            if(code.length>48 || chars>8 || (end-start>2 && chars>end-start)) break
            add(PhraseSpan(start,end,Segment(text,code,last.scheme)))
        }
    }
}

internal data class Learned(val part:Segment,val count:Int,val custom:Boolean)

internal fun personalize(code:String,base:Choices,learned:List<Learned>,spans:List<PhraseSpan>):Choices {
    if(learned.isEmpty()) return base
    val original=base.sentence
    val mixed=original.map { it.scheme }.distinct().size>1
    val whole=learned.filter { it.part.code==code && (!mixed || !it.custom) }
    val full=whole.firstOrNull { it.count>=2 }
    val sentence=if(full!=null) listOf(full.part) else buildList {
        var i=0
        while(i<original.size) {
            val hit=spans.filter { it.start==i }.sortedByDescending { it.end }.firstNotNullOfOrNull { span ->
                learned.firstOrNull { entry ->
                    entry.custom && entry.part.scheme==span.segment.scheme && entry.part.code==span.segment.code &&
                        (entry.count>=2 || entry.part.text==span.segment.text)
                }?.let { span.end to it.part }
            }
            if(hit==null) add(original[i++])
            else { add(hit.second); i=hit.first }
        }
    }
    return base.copy(sentence=sentence,words=(sentence.take(1)+whole.map { it.part }+base.words).distinctBy { it.text to it.code })
}
