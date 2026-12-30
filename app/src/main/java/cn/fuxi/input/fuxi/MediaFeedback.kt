package cn.fuxi.input.fuxi

/** A mounted layer can lose access immediately. New layers still require a remount. */
internal class MediaFeedback(
    private val owner:String, private val mounted:Int, private val panelHash:String?,
    private val defaultVolume:Int, private val number:(String,Int)->Int,
    private val enabled:(String)->Boolean, private val text:(String)->String?
) {
    private val maskKey="$owner/media"
    private val volumeKey="$owner/volume"
    private val panelKey="$owner/panel"
    private val hashKey="$owner/panelHash"
    private val beatKey="$owner/beat/$panelHash"

    inline fun dispatch(currentOwner:String?, play:(Int)->Unit, beat:()->Unit) {
        if(currentOwner!=owner)return
        val active=mounted and number(maskKey,0)
        if(active and 16!=0){
            val volume=number(volumeKey,defaultVolume).coerceIn(0,100)
            if(volume>0)play(volume)
        }
        if(panelHash!=null && active and 1!=0 && enabled(panelKey) &&
            text(hashKey)==panelHash && enabled(beatKey))beat()
    }
}
