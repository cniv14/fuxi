package cn.fuxi.input.fuxi

/** A filtered down must also suppress its up/cancel, including across grant changes. */
internal class VisualPress {
    private var held=false
    private var last=-75L

    fun reset(){ held=false }

    fun accept(down:Boolean,now:Long):Boolean {
        if(!down){
            val wasHeld=held
            held=false
            return wasHeld
        }
        if(held || now-last<75)return false
        held=true
        last=now
        return true
    }
}
