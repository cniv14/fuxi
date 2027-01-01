package cn.fuxi.input.fuxi

fun main(){
    val cache=PredictionCache()
    val model=Any()
    var calls=0
    fun infer(s:String)=floatArrayOf(s.length.toFloat(),(++calls).toFloat())
    cache.begin(model,"我")
    cache.scores("我",::infer)
    val saved=cache.scores("我们",::infer)
    cache.scores("我们的",::infer)
    cache.scores("我想",::infer)
    cache.begin(model,"我们")
    check(cache.scores("我们",::infer)===saved)
    cache.scores("我们的",::infer)
    check(calls==4)
    cache.scores("我想",::infer)
    check(calls==5)
    cache.begin(Any(),"我们")
    check(cache.scores("我们",::infer)!==saved)
    val other=PredictionCache()
    other.begin(model,"我们")
    other.scores("我们",::infer)
    check(calls==7)
    val long="我".repeat(128)+"们"
    cache.begin(model,long.take(128))
    cache.scores(long,::infer)
    cache.begin(model,long.takeLast(128))
    cache.scores(long.takeLast(128),::infer)
    check(calls==9)
    println("OK: prefix hits, branch pruning, model/editor isolation, sliding window")
}
