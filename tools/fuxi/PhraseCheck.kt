package cn.fuxi.input.fuxi
fun main(){
    val alphabet="珠鸟谁什在山位一穆朗玛峰。中"
    val roots=(0..7).toList()
    val first=FloatArray(alphabet.length){-1f-it}
    val path="珠穆朗玛峰"
    val previews=mutableListOf<List<String>>()
    val result=phrasePredictions(alphabet,roots,first,roots.take(3),{true},{previews.add(it)}){text->
        val next=if(path.startsWith(text)&&text.length<path.length)path[text.length] else '。'
        FloatArray(alphabet.length){if(alphabet[it]==next)-.05f else -8f}
    }
    check(result.first()==path && "珠" in result && result.distinct().size==8)
    check(previews.first().first()==path)
    val tied=phrasePredictions(alphabet,roots,first,roots.take(1),{true},{}) {
        FloatArray(alphabet.length){if(alphabet[it] in "穆中")-.95f else -8f}
    }
    check(tied.take(3).toSet()==setOf("珠","珠穆","珠中") && tied.size==8)
    val weak=phrasePredictions(alphabet,roots,first,roots.take(3),{true},{error("weak")}){FloatArray(alphabet.length){-3f}}
    check(weak==roots.map{alphabet[it].toString()})
    check(phrasePredictions(alphabet,roots,first,roots,{false},{}){error("cancel")}.isEmpty())
    println("OK: long phrase, single fallback, eight choices, weak scores and cancellation")
}
