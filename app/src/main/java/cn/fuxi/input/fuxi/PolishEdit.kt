package cn.fuxi.input.fuxi

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** One replacement, scoped to this editor. Recheck both offsets and content before mutation. */
internal class PolishEdit private constructor(val text:String,private val start:Int,private val selected:Boolean) {
    private var applied=""
    companion object {
        fun capture(ic:InputConnection):PolishEdit {
            val state=ic.getExtractedText(ExtractedTextRequest(),0) ?: error("此输入框无法安全替换文字")
            val left=minOf(state.selectionStart,state.selectionEnd)
            val right=maxOf(state.selectionStart,state.selectionEnd)
            require(left>=0 && right<=state.text.length && right-left<=4000) { "请选中不超过 4000 字的文字" }
            val selected=left!=right
            val text=if(selected) state.text.subSequence(left,right).toString()
                else state.text.subSequence(maxOf(0,left-4001),left).toString().substringAfterLast('\n')
            require(text.isNotBlank() && text.length<=4000) { "请先选择文字，或将光标放在段落末尾（最多 4000 字）" }
            return PolishEdit(text,state.startOffset+right-text.length,selected)
        }
    }
    private fun replace(ic:InputConnection,from:String,to:String,highlight:Boolean) {
        val state=ic.getExtractedText(ExtractedTextRequest(),0) ?: error("输入框已变化")
        val index=start-state.startOffset
        val end=index+from.length
        require(index>=0 && end<=state.text.length && minOf(state.selectionStart,state.selectionEnd)==(if(highlight) index else end)
            && maxOf(state.selectionStart,state.selectionEnd)==end && state.text.subSequence(index,end).toString()==from) {
            "文字或光标已变化，未替换"
        }
        ic.beginBatchEdit()
        try {
            check(ic.setSelection(start,start+from.length) && ic.getSelectedText(0)?.toString()==from) { "当前应用不支持安全替换" }
            check(ic.commitText(to,1)) { "当前应用拒绝了替换" }
        } finally { ic.endBatchEdit() }
    }
    fun apply(ic:InputConnection,value:String) {
        replace(ic,text,value,selected)
        applied=value
    }
    fun undo(ic:InputConnection) { replace(ic,applied,text,false) }
}
