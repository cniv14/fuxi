package cn.fuxi.input.fuxi

fun main(){
    val prefs=mutableMapOf<String,Any>("demo/media" to 17,"demo/panel" to true,
        "demo/panelHash" to "page","demo/beat/page" to true)
    fun mount(mask:Int)=MediaFeedback("demo",mask,"page",30,
        {k,d->prefs[k] as? Int ?: d},{prefs[it]==true},{prefs[it] as? String})
    val live=mount(17)
    fun expect(volume:Int,beats:Int,owner:String?="demo",layer:MediaFeedback=live){
        var gain=0
        var pulses=0
        layer.dispatch(owner,{gain+=it},{pulses++})
        check(gain==volume && beats==pulses)
    }
    expect(30,1)
    expect(0,0,null)
    expect(0,0,"other")
    expect(0,0,layer=mount(0))
    prefs["demo/media"]=1
    expect(0,1)
    prefs["demo/media"]=16
    expect(30,0)
    prefs["demo/media"]=17
    prefs["demo/volume"]=0
    expect(0,1)
    prefs["demo/volume"]=45
    prefs["demo/panel"]=false
    expect(45,0)
    prefs["demo/panel"]=true
    prefs["demo/panelHash"]="replacement"
    expect(45,0)
    prefs["demo/panelHash"]="page"
    prefs.remove("demo/beat/page")
    expect(45,0)
    prefs.clear()
    expect(0,0)
    println("Media feedback: 11 checks OK")
}
