package cn.fuxi.input.fuxi

import java.text.BreakIterator
import java.util.Locale

/** Preserve grapheme clusters even on older Android versions with partial emoji support. */
internal fun typingUnits(text:String):List<String>{
    val breaks=BreakIterator.getCharacterInstance(Locale.ROOT)
    breaks.setText(text)
    val result=ArrayList<String>()
    var start=0
    var end=breaks.next()
    while(end!=BreakIterator.DONE){
        if(end<text.length){
            val before=text.codePointBefore(end)
            val after=text.codePointAt(end)
            val join=before==0x200d || after==0x200d || after in 0x1f3fb..0x1f3ff ||
                after in 0xfe00..0xfe0f || after in 0xe0020..0xe007f ||
                before==13 && after==10 ||
                before in 0x1f1e6..0x1f1ff && after in 0x1f1e6..0x1f1ff && text.codePointCount(start,end)==1
            if(join){end=breaks.next();continue}
        }
        result.add(text.substring(start,end))
        start=end
        end=breaks.next()
    }
    return result
}
