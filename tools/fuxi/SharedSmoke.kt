package cn.fuxi.input.fuxi

import java.io.File

/** Exercise the Android reader and both consumers with the very same checkpoint instance. */
fun main(args:Array<String>){
    val model=NextTransformer(File(args.single()).readBytes())
    compareRows(File(args.single()).name,model)
    if(File(args.single()).name=="demo.bin"){
        compareRows("legacy",NextTransformer(legacyWeights()))
        for(file in listOf("fuxi_next.bin","fuxi_next_large.bin"))
            compareRows(file,NextTransformer(File("app/src/main/res/raw",file).readBytes()))
    }
    val left="天气"
    val before=listOf(Segment("苹果","xy","test"),Segment("晴朗","xy","test"))
    val base=Choices(listOf(before.first()),before)
    val ranked=RankedMenu(base).rank(model.semantic(left,before){true})
    check(ranked.words.first()===before.last() && ranked.sentence===base.sentence)
    check(model.semantic(left,before){false}===before)
    val next=model.causalWords(left){true}
    check("晴朗" in next)
    check(model.localPrediction(left,"",true){true}==next)
    val traditional=model.suggest(left)
    check(traditional.isNotEmpty() && model.localPrediction(left,"",false){true}==traditional)
    // Reproduce the former ifEmpty fallback when a causal job is cancelled.
    var unnecessary=0
    model.causalWords(left){false}.ifEmpty { unnecessary++;model.suggest(left) }
    check(unnecessary==1)
    var cancelled=0
    check(model.localPrediction(left,"",true){ ++cancelled==1 }.isEmpty())
    check(cancelled==3) // entry, causal rejection, fallback guard
    val repeated="天".repeat(32768)
    var fullChecks=0
    check(model.suggest(repeated,repeated){fullChecks++;true}.isNotEmpty())
    var stopped=0
    check(model.suggest(repeated,repeated){++stopped<6}.isEmpty())
    check(stopped<10 && fullChecks>1000)
    println("Prediction cancellation: redundant fallback 1 -> 0, active checks $fullChecks -> $stopped")
    val locked=Segment("天气","tq","test")
    val split=listOf(Segment("晴","x","test"),Segment("朗","y","test"))
    val illegal=listOf(Segment("晴朗","zz","test"))
    val pending=base.copy(paths=listOf(split))
    check(model.refine(base,"xy",locked.text){true}===base)
    check(model.refine(base.copy(paths=listOf(illegal)),"xy",locked.text){true}.sentence==base.sentence)
    check(model.refine(pending,"xy",locked.text){false}===pending)
    val revised=model.refine(pending,"xy",locked.text){true}
    check(revised.sentence==split && base.sentence in revised.paths)
    check(locked.text=="天气" && base.sentence==listOf(before.first()))
    check(model.refine(revised,"xy",locked.text){true}===revised)
    // Replay x -> xy. The first frame may have no alternative. Only reuse when the
    // current graph independently supplies the exact previous edge (including scheme).
    val first=Choices(split.take(1),split.take(1))
    val history=NextTransformer.Frame("x",left,model)
    check(model.refine(first,"x",left,output=history){true}===first)
    fun replay(input:Choices,keys:String,context:String,previous:NextTransformer.Frame,hits:Int):NextTransformer.Frame {
        val frame=NextTransformer.Frame(keys,context,model)
        val incremental=model.refine(input,keys,context,previous,frame){true}
        val cold=NextTransformer.Frame(keys,context,model)
        check(incremental==model.refine(input,keys,context,output=cold){true})
        check(frame.branches==cold.branches && frame.reused==hits)
        return frame
    }
    val full=replay(pending.copy(tailScores=mapOf(split to 3.5)),"xy",left,history,1)
    check(full.branches.single { it.parts==split }.nativeScore==3.5)
    replay(first,"x",left,full,0) // delete
    replay(pending,"xy","早餐吃",history,0)
    replay(pending.copy(paths=listOf(split.map { it.copy(scheme="other") })),"xy",left,history,0)
    replay(base,"xy",left,history,0) // graph dropped the old branch
    replay(pending,"xy",left,NextTransformer.Frame("x",left,NextTransformer(File(args.single()).readBytes())).also {
        it.branches.addAll(history.branches)
    },0)
    // Current native menu dropped the complete path. Its constituents are
    // still present at exactly the right offsets in different native hypotheses.
    val edges=listOf(GraphEdge(0,before.first(),2.0),GraphEdge(0,split.first(),1.0),
        GraphEdge(1,split.last(),1.0))
    val lattice=base.copy(graph=edges)
    check(model.refine(lattice,"xy",left){true}===lattice)
    val expanded=NextTransformer.Frame("xy",left,model)
    val winner=model.refine(lattice,"xy",left,history,expanded){true}
    check(winner.sentence==split && split !in lattice.paths && expanded.reused==1)
    check(winner==model.refine(lattice,"xy",left,history,reuseScores=false){true})
    for(bad in listOf(edges.dropLast(1),edges.drop(1),edges.take(2)+edges.last().copy(begin=0),
        edges.take(2)+edges.last().copy(score= -5.0),
        listOf(edges.first(),edges[1].copy(segment=split.first().copy(scheme="other")),edges.last()))){
        val rejected=base.copy(graph=bad)
        check(model.refine(rejected,"xy",left,history){true}===rejected)
    }
    check(model.refine(lattice,"xy",left,history){false}===lattice)
    check(model.refine(lattice,"xy","",history){true}===lattice)
    println("Graph-only extension: promoted new path, rejected missing/shifted/weak/wrong-scheme evidence")
    // Synthetic ambiguous code. The challenger has higher likelihood but
    // insufficient margin on the first key. Only the second key disambiguates.
    val a=Segment("吃","x","pinyin")
    val b=Segment("餐","x","pinyin")
    val c=Segment("吃","y","pinyin")
    val ambiguous=Choices(listOf(a),listOf(a,b),listOf(listOf(b)))
    val unresolved=NextTransformer.Frame("x","",model)
    check(model.refine(ambiguous,"x","",output=unresolved){true}===ambiguous)
    val delta=unresolved.branches[1].likelihood-unresolved.branches[0].likelihood
    check(delta in 0.0..1.0)
    val continued=Choices(listOf(a,c),listOf(a),graph=listOf(
        GraphEdge(0,a,1.0),GraphEdge(0,b,1.0),GraphEdge(1,c,1.0)))
    check(model.refine(continued,"xy",""){true}===continued)
    check(model.refine(continued,"xy","",unresolved){true}.sentence==listOf(b,c))
    println("Ambiguity replay: first delta=$delta deferred, later evidence changed unconfirmed prefix")
    val sameText=base.copy(paths=listOf(listOf(Segment("苹","x","test"),Segment("果","y","test"))))
    check(model.refine(sameText,"xy",left){true}===sameText)
    println("Frame replay: exact reuse 1, cold equivalence 6/6, same-text boundary stable")
    val samples=LongArray(30){
        val start=System.nanoTime()
        model.semantic(left,before){true}
        model.causalWords(left){true}
        System.nanoTime()-start
    }.sorted()
    println("Same FXT2: rank target 2 -> 1, next=$next, split fallback/revision OK")
    println("JVM semantic + next (30 pairs), p50=${samples[14]/1000} us p95=${samples[28]/1000} us")
}

// Compare every raw logit. The full-window branch is never selected by the keyboard.
private fun compareRows(name:String,model:NextTransformer){
    val scores=NextTransformer::class.java.getDeclaredMethod("scores",String::class.java,
        String::class.java,java.lang.Boolean.TYPE).apply { isAccessible=true }
    val cases=listOf("" to "", "天" to "气", "今天天气" to "，晴朗", "伏羲输入法测" to "测试",
        "0123456789天气" to "超过六个字符的右侧", "🌱" to "。")
    val bean=java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
    val thread=Thread.currentThread().id
    fun allocated()=if(bean?.isThreadAllocatedMemoryEnabled==true)bean.getThreadAllocatedBytes(thread) else 0L
    val time=Array(2){mutableListOf<Long>()}
    val memory=Array(2){mutableListOf<Long>()}
    var compared=0
    repeat(36){ round ->
        val (left,right)=cases[round%cases.size]
        fun run(mode:Int):FloatArray{
            val before=allocated()
            val start=System.nanoTime()
            val row=scores.invoke(model,left,right,mode==1) as FloatArray
            val elapsed=System.nanoTime()-start
            val bytes=allocated()-before
            if(round>=12){
                time[mode].add(elapsed/1000)
                memory[mode].add(bytes)
            }
            return row
        }
        val first=run(round%2)
        val second=run(1-round%2)
        check(first.size==second.size && first.indices.all {
            first[it].isFinite() && first[it].toRawBits()==second[it].toRawBits()
        }) { "$name logit mismatch at $round" }
        compared+=first.size
    }
    fun medians(values:Array<MutableList<Long>>)=values.map { it.sorted()[it.size/2] }
    println("Rows $name: $compared identical logits, full/last median us=${medians(time)} bytes=${medians(memory)}")
}

private fun legacyWeights():ByteArray{
    val vocab="伏羲输入法测天气"
    val d=64
    val floats=(vocab.length+10)*d+2*(8*d*d+11*d)+(d+1)*vocab.length
    val random=java.util.Random(19)
    return java.nio.ByteBuffer.allocate(8+2*vocab.length+4*floats)
        .order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("FXT1".toByteArray());putInt(vocab.length)
            vocab.forEach { putChar(it) }
            repeat(floats){ putFloat((random.nextFloat()-.5f)*.2f) }
        }.array()
}
