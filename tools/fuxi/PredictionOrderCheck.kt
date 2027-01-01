package cn.fuxi.input.fuxi

fun main(){
    val first=listOf("珠","鸟","谁","什","在","山","位","一")
    val ranked=listOf("珠穆朗玛峰","珠","鸟","谁","什","在","山","位")
    check(predictionOrder(emptyList(),ranked)==ranked)
    val expanded=predictionOrder(first,ranked)
    check(expanded.take(3)==first.take(3))
    check(expanded[3]=="珠穆朗玛峰" && expanded.distinct().size==8)
    check(predictionOrder(first,first)==first)
    val words=listOf(" test"," the"," a"," an"," to"," as"," on"," of")
    check(predictionOrder(words.map{it.take(2)},words)==words)
    println("OK: first pass, stable tap targets, direct result, English completion")
}
