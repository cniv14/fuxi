package cn.fuxi.input.fuxi

import java.io.File
import java.nio.channels.FileChannel
import kotlinx.coroutines.runBlocking

private data class Outcome(val recalled:Boolean,val scoreable:Boolean,val baseline:Boolean,val shared:Boolean)

private fun compareMenu(model:NextTransformer,graph:Choices,left:String,gold:String):Outcome {
    val menu=RankedMenu(graph)
    val positions=model.semanticPositions(menu.eligible)
    val first=graph.words.firstOrNull()
    // Only count coverage when the displayed first slot actually participates.
    val scoreable=positions.size>=2 && positions.any { menu.eligible[it]===first }
    val ranked=menu.rank(model.semantic(left,menu.eligible){true})
    if(!scoreable)check(ranked.words.firstOrNull()===first)
    return Outcome(graph.words.any { it.text==gold },scoreable,first?.text==gold,
        ranked.words.firstOrNull()?.text==gold)
}

private fun report(label:String,rows:List<Outcome>){
    fun ratio(test:(Outcome)->Boolean)="${rows.count(test)}/${rows.size}"
    println("Coverage $label recall=${ratio{it.recalled}} scoreable=${ratio{it.scoreable}} "+
        "student=${ratio{it.baseline}} shared=${ratio{it.shared}} "+
        "fixed=${rows.count{!it.baseline && it.shared}} lost=${rows.count{it.baseline && !it.shared}}")
}

private fun syntheticCoverage(model:NextTransformer){
    fun synthetic(gold:String,vararg options:String):Outcome{
        val words=options.map { Segment(it,"xy","test") }
        return compareMenu(model,Choices(words.take(1),words),"天气",gold)
    }
    val cases=listOf(
        synthetic("晴朗","苹果","晴朗"), synthetic("苹果","苹果","晴朗"),
        synthetic("雪","雪","晴朗"), synthetic("雪","苹果","晴朗"))
    check(cases==listOf(Outcome(true,true,false,true),Outcome(true,true,true,false),
        Outcome(true,false,true,true),Outcome(false,true,false,false)))
    report("synthetic",cases)

}

private fun coverage(label:String,model:NextTransformer){
    val queries=listOf(
        Triple(Scheme.Pinyin,"ni","你"),Triple(Scheme.Pinyin,"tian","天"),
        Triple(Scheme.Pinyin,"tianqi","天气"),Triple(Scheme.Pinyin,"qinglang","晴朗"),
        Triple(Scheme.Pinyin,"pingguo","苹果"),Triple(Scheme.Pinyin,"jintiantianqi","今天天气"),
        Triple(Scheme.Pinyin,"tianqii","天气"),Triple(Scheme.Pinyin,"nihao","你好"),
        Triple(Scheme.Wubi,"wq","你"),Triple(Scheme.Wubi,"wqvb","你好"),
        Triple(Scheme.Mixed,"n","你"),Triple(Scheme.Mixed,"zhongguo","中国"),
        Triple(Scheme.Mixed,"wqvbshurufa","你好输入法"))
    val results=queries.map { (scheme,code,gold) ->
        val graph=FuxiEngine.lookup(code,scheme,true,lattice=true)
        val left=when(code){"tianqi"->"今天";"qinglang"->"天气";"pingguo"->"早餐吃";else->""}
        val length=when(code.length){in 1..2->"1-2";in 3..5->"3-5";else->"6+"}
        "$scheme/$length" to compareMenu(model,graph,left,gold)
    }
    report(label,results.map { it.second })
    results.groupBy({it.first},{it.second}).forEach { (group,rows)->report("$label/$group",rows) }
}

/** Real dictionary and Student weights, deliberately tiny synthetic FXT2 models. */
fun main(args:Array<String>)=runBlocking {
    val root=File(args[0],"builtin")
    File("app/src/main/assets/builtin").copyRecursively(File(root,"source"))
    File(root,"user").mkdirs()
    val raw=File("app/src/main/res/raw")
    fun bytes(name:String)=File(raw,name).readBytes()
    fun index(name:String)=File(raw,"fuxi_$name.fxd").inputStream().channel.use {
        it.map(FileChannel.MapMode.READ_ONLY,0,it.size())
    }
    FuxiEngine.prepare {
        FuxiEngine.Tables(bytes("fuxi_wubi86.tsv")+bytes("extra_wubi.tsv"),index("pinyin"),
            index("natural"),bytes("fuxi_english.tsv"),root.absolutePath,bytes("extra_pinyin.tsv"),
            bytes("extra_natural.tsv"),bytes("fuxi_student.bin"))
    }
    val base=NextTransformer(File(args[1]).readBytes())
    syntheticCoverage(base)
    coverage("native-demo",base)
    val pref=NextTransformer(File(args[2]).readBytes())
    for((code,target) in listOf("tianqi" to "天气","qinglang" to "晴朗","pingguo" to "苹果")){
        val left=when(code){"tianqi"->"今天";"qinglang"->"天气";else->"早餐吃"}
        val inputs=(1..code.length).map { code.take(it) }+listOf(code.dropLast(1),code)
        val rawFrames=inputs.map { FuxiEngine.lookup(it,Scheme.Pinyin,false) }
        val frames=inputs.map { FuxiEngine.lookup(it,Scheme.Pinyin,true,lattice=true) }
        for(mode in listOf("native","student","shared","incremental","feedback")){
            val model=if(mode=="feedback")pref else base
            var history:NextTransformer.Frame?=null
            var hits=0
            var eligible=0
            val replay=inputs.mapIndexed { i,keys ->
                if(mode=="native")return@mapIndexed rawFrames[i]
                if(mode=="student")return@mapIndexed frames[i]
                val graph=if(mode=="shared")frames[i] else {
                    val frame=NextTransformer.Frame(keys,left,model)
                    val result=model.refine(frames[i],keys,left,history,frame){true}
                    check(result==model.refine(frames[i],keys,left,history,reuseScores=false){true})
                    check(result.sentence==frames[i].sentence || result.sentence in frames[i].paths || frame.branches.any { it.parts==result.sentence })
                    history=frame
                    hits+=frame.reused
                    result
                }
                val menu=RankedMenu(graph)
                eligible+=menu.eligible.size
                val ranked=menu.rank(model.semantic(left,menu.eligible){true})
                check(ranked.words.size==graph.words.size && ranked.words.all { w -> graph.words.any { it===w } })
                ranked
            }
            check(replay.last()==replay[code.lastIndex])
            val rank=replay.last().words.indexOfFirst { it.text==target }+1
            println("Graph $code $mode rank=$rank sentence=${replay.last().text} reuse=$hits eligible=$eligible")
            check(rank>0)
            if(frames.last().words.first().text==target && mode!="native")check(rank==1)
        }
    }
    // Probe genuine one-letter extensions separately with a wider bundled vocabulary.
    val bundled=NextTransformer(bytes("fuxi_next.bin"))
    coverage("native-bundled",bundled)
    var hits=0
    var count=0
    var extended=0
    for(code in listOf("nihao","tianqi","zhongguo")){
        val first=NextTransformer.Frame(code,"",bundled)
        bundled.refine(FuxiEngine.lookup(code,Scheme.Pinyin,true,lattice=true),code,"",output=first){true}
        for(c in "aeomdshw"){
            val keys=code+c
            val graph=FuxiEngine.lookup(keys,Scheme.Pinyin,true,lattice=true)
            val frame=NextTransformer.Frame(keys,"",bundled)
            val warm=bundled.refine(graph,keys,"",first,frame){true}
            val cold=NextTransformer.Frame(keys,"",bundled)
            check(warm==bundled.refine(graph,keys,"",first,output=cold,reuseScores=false){true})
            check(frame.branches==cold.branches)
            check(graph.graph.size<=48 && frame.branches.size<=4)
            extended+=frame.branches.count { it.parts!=graph.sentence && it.parts !in graph.paths }
            hits+=frame.reused
            count++
        }
    }
    for(keys in listOf("n","nihao","wqvb","wqvbshurufa","wqvbPythonxiedaima","zhongguo")){
        val plain=FuxiEngine.lookup(keys,Scheme.Mixed,true)
        val detailed=FuxiEngine.lookup(keys,Scheme.Mixed,true,lattice=true)
        check(plain.graph.isEmpty() && detailed.graph.size<=48)
        check(detailed.copy(graph=emptyList())==plain)
        check(detailed.graph.all { keys.startsWith(it.segment.code,it.begin) })
    }
    check(hits>0) { "No genuine decoder branch was reused" }
    println("Bundled FXT: $count native extensions, $hits reused branch prefixes, $extended non-menu paths retained")
}
