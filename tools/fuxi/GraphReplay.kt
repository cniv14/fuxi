package cn.fuxi.input.fuxi

import java.io.File
import java.nio.channels.FileChannel
import kotlinx.coroutines.runBlocking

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
