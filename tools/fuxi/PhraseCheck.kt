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
    var warmed=false
    val forks=phrasePredictions(alphabet,roots,first,roots.take(1),{true},{},warm={stem,pair->
        warmed=stem=="珠" && pair.size==2
    }){text->
        val options=when(text){"珠"->"穆中";"珠穆"->"朗";"珠中"->"山";else->"。"}
        FloatArray(alphabet.length){if(alphabet[it] in options) -kotlin.math.ln(options.length.toFloat()) else -15f}
    }
    check(warmed && forks.containsAll(listOf("珠穆朗","珠中山","珠","珠穆","珠中")) && forks.size==8)
    val boundary=phrasePredictions(alphabet,roots,first,roots.take(1),{true},{}){text->
        val next=if(path.startsWith(text)&&text.length<path.length)path[text.length] else '。'
        FloatArray(alphabet.length){if(alphabet[it]==next)-.3f else if(text=="珠穆" && alphabet[it]=='。')-1.6f else -8f}
    }
    check(path in boundary && "珠穆" in boundary && "珠" in boundary)
    val abc="abcdefghij "
    var calls=0
    var early=false
    val english=latinPredictions(abc,roots,first," ",{true},{early=it.first()==" abc"}){text->
        calls++
        val next=when(text){" a"->'b';" ab"->'c';else->' '}
        FloatArray(abc.length){if(abc[it]==next)0f else -10f}
    }
    check(early && english.first()==" abc" && english.size==8 && calls<=24)
    val repeating=phrasePredictions(alphabet,roots,first,roots.take(1),{true},{}){text->
        val next=if(text.last()=='珠')'穆' else '珠'
        FloatArray(alphabet.length){if(alphabet[it]==next)0f else -10f}
    }
    check(repeating.none{it.contains("珠穆珠穆珠穆")})
    val echo=phrasePredictions(alphabet,roots,first,roots.take(1),{true},{},context=path+"是"){text->
        val next=if(path.startsWith(text)&&text.length<path.length)path[text.length] else '。'
        FloatArray(alphabet.length){if(alphabet[it]==next)-.05f else -8f}
    }
    check(path in echo && echo.first()!=path)
    val digits="12345678月"
    val date=phrasePredictions(digits,roots,first,roots.take(1),{true},{}){text->
        val next=if(text=="1")'2' else '月'
        FloatArray(digits.length){if(digits[it]==next)-.05f else -8f}
    }
    check(date.first()=="12月" && "1" in date)
    val weak=phrasePredictions(alphabet,roots,first,roots.take(3),{true},{error("weak")}){FloatArray(alphabet.length){-3f}}
    check(weak==roots.map{alphabet[it].toString()})
    check(phrasePredictions(alphabet,roots,first,roots,{false},{}){error("cancel")}.isEmpty())
    println("OK: long phrase, single fallback, eight choices, weak scores and cancellation")
}
