package cn.fuxi.input.fuxi

/** One editor, one loaded model. Only prediction passes under OfflineLM's lock use these rows. */
internal class PredictionCache {
    private var owner:Any?=null
    private val rows=LinkedHashMap<String,FloatArray>()
    fun begin(model:Any,context:String){
        if(owner!==model){
            rows.clear()
            owner=model
        }else{
            // Keep only exact extensions of the committed prefix. Never rebase a
            // prediction onto a shifted 128-character context.
            val iter=rows.keys.iterator()
            while(iter.hasNext())if(!iter.next().startsWith(context))iter.remove()
        }
    }

    fun contains(text:String)=rows.containsKey(text)

    fun scores(text:String,compute:(String)->FloatArray):FloatArray {
        if(text.length>EditorHistory.LIMIT)return compute(text)
        rows[text]?.let{return it}
        val result=compute(text)
        // Limit speculative English branches as well as Chinese continuations.
        if(rows.size<16)rows[text]=result
        return result
    }
}
