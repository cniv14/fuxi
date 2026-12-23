package cn.fuxi.input.fuxi

/** A crossed key counts only after dwelling, or when it is the release target. */
internal class SpellPath(private val dwell:Int) {
    private var pending=-1
    private var since=0L
    var current=-1
        private set
    var code=""
        private set
    fun start(index:Int,letter:String) {
        pending=-1
        current=index
        code=letter
    }
    fun move(index:Int,letter:String,time:Long,release:Boolean=false):Boolean {
        if(index<0 || index==current || code.length>=48) {
            pending=-1
            return false
        }
        if(pending!=index) {
            pending=index
            since=time
        }
        if(!release && time-since<dwell) return false
        code+=letter
        current=index
        pending=-1
        return true
    }
}
