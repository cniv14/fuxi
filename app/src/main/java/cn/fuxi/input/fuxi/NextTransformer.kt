package cn.fuxi.input.fuxi

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Causal attention blocks, four heads each. CPU-only, no editor access. */
internal class NextTransformer private constructor(bytes:ByteBuffer){
    constructor(bytes:ByteArray):this(ByteBuffer.wrap(bytes))
    companion object {
        private const val D=64
        const val MAX_BYTES=100*1024*1024
        fun fromFile(file:java.io.File):NextTransformer =
            file.inputStream().channel.use { channel ->
                val size=channel.size()
                require(size in 1L..MAX_BYTES.toLong()) { "预测模型须在 100 MiB 以内" }
                NextTransformer(channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY,0,size))
            }
        fun stage(input:java.io.InputStream,file:java.io.File){
            file.outputStream().buffered().use { out ->
                val buffer=ByteArray(65536)
                var total=0
                while(true){
                    val n=input.read(buffer)
                    if(n<0)break
                    total+=n
                    require(total<=MAX_BYTES) { "预测模型不能超过 100 MiB" }
                    out.write(buffer,0,n)
                }
            }
            try { fromFile(file) } catch(e:Exception) {
                throw IllegalArgumentException("需要有效的 FXT1 或 FXT2 预测模型",e)
            }
        }
    }
    private class Reader(bytes:ByteBuffer){
        val buf=bytes.order(ByteOrder.LITTLE_ENDIAN)
        fun floats(n:Int):FloatArray{
            require(n<=buf.remaining()/4)
            return FloatArray(n){buf.float.also { require(it.isFinite()) }}
        }
    }
    private class Linear(reader:Reader,val dim:Int,val out:Int){
        val w=reader.floats(dim*out)
        val b=reader.floats(out)
        operator fun invoke(x:FloatArray):FloatArray{
            val y=FloatArray(x.size/dim*out)
            for(i in 0 until x.size/dim)for(j in 0 until out){
                var v=b[j]
                for(k in 0 until dim)v+=x[i*dim+k]*w[j*dim+k]
                y[i*out+j]=v
            }
            return y
        }
    }
    private class Norm(reader:Reader){
        val scale=reader.floats(D)
        val bias=reader.floats(D)
        operator fun invoke(x:FloatArray,skip:FloatArray):FloatArray{
            for(i in 0 until x.size/D){
                val base=i*D
                var avg=0f
                for(k in 0 until D){x[base+k]+=skip[base+k];avg+=x[base+k]}
                avg/=D
                var sum=0f
                for(k in 0 until D){val d=x[base+k]-avg;sum+=d*d}
                val inv=1f/sqrt(sum/D+1e-5f)
                for(k in 0 until D)x[base+k]=(x[base+k]-avg)*inv*scale[k]+bias[k]
            }
            return x
        }
    }
    private class Block(r:Reader){
        val qkv=Linear(r,D,3*D)
        val projection=Linear(r,D,D)
        val norm=Norm(r)
        val up=Linear(r,D,D*2)
        val down=Linear(r,D*2,D)
        val end=Norm(r)
        operator fun invoke(input:FloatArray,lastOnly:Boolean):FloatArray{
            val N=input.size/D
            val q=qkv(input)
            // The final block still needs all keys and values. Only its last
            // query contributes to the output; projection, norms and FFN are row-local.
            val first=if(lastOnly)N-1 else 0
            val z=FloatArray((N-first)*D)
            val a=FloatArray(N)
            for(t in first until N)for(head in 0..3){
                val h=head*16
                var high=Float.NEGATIVE_INFINITY
                for(j in 0..t){
                    var dot=0f
                    for(k in h until h+16)dot+=q[3*t*D+k]*q[(3*j+1)*D+k]
                    a[j]=dot*.25f
                    high=max(high,a[j])
                }
                var total=0f
                for(j in 0..t){a[j]=exp(a[j]-high);total+=a[j]}
                for(j in 0..t)for(k in h until h+16)z[(t-first)*D+k]+=a[j]/total*q[(3*j+2)*D+k]
            }
            val x=norm(projection(z),if(lastOnly)input.copyOfRange(first*D,input.size) else input)
            val hidden=up(x)
            for(i in hidden.indices)hidden[i]=max(0f,hidden[i])
            return end(down(hidden),x)
        }
    }
    private val vocab:Array<String>
    private val boundaries by lazy { vocab.filter { it.length in 2..6 }.toHashSet() }
    fun knownWord(word:String)=word in boundaries
    private val ids=IntArray(65536)
    private val embedding:FloatArray
    private val position:FloatArray
    private val layers:Array<Block>
    private val output:Linear
    private val window:Int
    private val priorIndex=HashMap<String,Int>()
    private val priorData:ByteArray
    init {
        require(bytes.remaining() in 1..MAX_BYTES)
        val r=Reader(bytes)
        val version=r.buf.int
        require(version==0x31545846 || version==0x32545846)
        val legacy=version==0x31545846
        val size=r.buf.int.also { require(it in 6..(if(legacy)8192 else MAX_BYTES/(129*4))) }
        window=if(legacy)10 else 16
        val depth=if(legacy)2 else r.buf.int.also {require(it in 2..4)}
        vocab=Array(size){i->
            val word=if(legacy)r.buf.char.toString() else {
                val n=r.buf.get().toInt().also{require(it in 1..48)}
                ByteArray(n).also{r.buf.get(it)}.decodeToString(throwOnInvalidSequence=true)
            }
            require(word.isNotBlank() && word.none{it.isISOControl()})
            if(word.length==1)ids[word[0].code]=i
            word
        }
        require(vocab.distinct().size==size)
        embedding=r.floats(size*D)
        position=r.floats(window*D)
        layers=Array(depth){Block(r)}
        output=Linear(r,D,size)
        require(r.buf.remaining()<=1_500_000)
        priorData=ByteArray(r.buf.remaining()).also { r.buf.get(it) }
        if(priorData.isNotEmpty()){
            require(!legacy && priorData.size<=1_500_000)
            val b=ByteBuffer.wrap(priorData).order(ByteOrder.LITTLE_ENDIAN)
            require(b.int==0x31515846)
            repeat(b.int.also { require(it in 0..20000) }){
                val key=readWord(b)
                require(key.length in 3..10)
                priorIndex[key]=b.position()
                repeat(b.get().toInt().also {require(it in 1..16)}){
                    readWord(b)
                    b.get()
                }
            }
            require(!b.hasRemaining())
        }
    }
    private fun readWord(b:ByteBuffer):String{
        val len=b.get().toInt().also{require(it in 1..48)}
        return ByteArray(len).also{b.get(it)}.decodeToString(throwOnInvalidSequence=true).also{
            require(it.isNotBlank() && it.none { c->c.isISOControl() })
        }
    }
    private fun scores(left:String,right:String,lastOnly:Boolean=true):FloatArray{
        val seq=(if(window==16)right.take(6).padEnd(6,'_').reversed() else "")+left.takeLast(10).padStart(10,'_')
        var x=FloatArray(window*D){i->embedding[ids[seq[i/D].code]*D+i%D]+position[i]}
        for(i in layers.indices)x=layers[i](x,lastOnly && i==layers.lastIndex)
        return output(if(lastOnly)x else x.copyOfRange((window-1)*D,window*D))
    }
    private fun distribution(left:String):FloatArray {
        val logits=scores(left,"")
        val high=logits.maxOrNull()!!
        val norm=high+ln(logits.sumOf { exp((it-high).toDouble()) }).toFloat()
        require(norm.isFinite())
        for(i in logits.indices)logits[i]-=norm
        return logits
    }

    // Only the focused span reaches this method. Share prefix computations,
    // and leave unsupported words exactly where the original decoder put them.
    // Re-evaluate only decoder-supplied alternatives on the next lookup.
    // The baseline is the incumbent; no editor writes or synthetic splits.
    // One frame is consumed by at most one append. Carry likelihood only, never carry a
    // candidate or its graph prior into a new query without current decoder evidence.
    class Frame(val code:String,val left:String,val model:NextTransformer){
        data class Branch(val parts:List<Segment>,val likelihood:Double,val nativeScore:Double?)
        val branches=mutableListOf<Branch>()
        var reused=0
    }

    fun refine(base:Choices,code:String,left:String,previous:Frame?=null,
               output:Frame?=null,reuseScores:Boolean=true,active:()->Boolean):Choices {
        fun legal(path:List<Segment>)=path.isNotEmpty() && path.joinToString(""){it.code}==code &&
            path.all { it.code.isNotEmpty() && it.scheme !in listOf("raw","english","cloud","path") &&
                it.text.isNotEmpty() && it.text.all { c -> c in '一'..'鿿' && ids[c.code]!=0 } }
        if((base.paths.isEmpty() && output==null && previous==null) || base.text.length !in 1..8 || !legal(base.sentence))return base
        val prior=previous?.takeIf { it.model===this && left==it.left &&
            code.length==it.code.length+1 && code.startsWith(it.code) }
        val native=(listOf(base.sentence)+base.paths.filter { legal(it) && it.sumOf { s->s.text.length }<=8 })
            .distinctBy { it.joinToString("") { s->s.text } }.take(4)
        // A tail path contains only the best prefix for its boundary. Reconnect an
        // unresolved alternative only if every edge still exists at its exact offset.
        fun evidence(path:List<Segment>):Double? {
            var at=0
            var sum=0.0
            for(part in path){
                val edge=base.graph.firstOrNull { it.begin==at && it.segment==part } ?: return null
                at+=part.code.length
                sum+=edge.score
            }
            return sum.takeIf { it.isFinite() }
        }
        val reference=if(prior!=null && base.graph.isNotEmpty())evidence(base.sentence) else null
        val extra=linkedMapOf<List<Segment>,Double>()
        if(reference!=null && prior!=null){
            val seen=native.mapTo(mutableSetOf()){ it.joinToString(""){p->p.text} }
            for(old in prior.branches.take(4)){
                for(edge in base.graph){
                    if(edge.begin!=prior.code.length || edge.segment.code.length!=1)continue
                    val path=old.parts+edge.segment
                    val text=path.joinToString(""){ it.text }
                    if(text.length>8 || text in seen || !legal(path))continue
                    val score=evidence(path) ?: continue
                    if(score<reference-3.0)continue
                    extra[path]=score
                    seen.add(text)
                    break
                }
                if(extra.size==2)break
            }
        }
        val beam=native+extra.keys
        if(beam.size<2 && output==null)return base
        val cache=mutableMapOf<String,FloatArray>()
        val scores=beam.mapIndexed { rank,path ->
            val text=path.joinToString("") { it.text }
            val match=prior?.takeIf { reuseScores }?.branches?.firstOrNull { old ->
                path.size>old.parts.size && path.take(old.parts.size)==old.parts
            }
            val skip=match?.parts?.sumOf { it.text.length } ?: 0
            if(match!=null && output!=null)output.reused++
            var prefix=(left+text.take(skip)).takeLast(10)
            var sum=match?.likelihood ?: 0.0
            for(c in text.drop(skip)){
                if(!active())return base
                sum+=cache.getOrPut(prefix){distribution(prefix)}[ids[c.code]]
                prefix=(prefix+c).takeLast(10)
            }
            output?.branches?.add(Frame.Branch(path.toList(),sum,base.tailScores[path] ?: extra[path]))
            val deficit=extra[path]?.let { (reference!!-it).coerceAtLeast(0.0) } ?: 0.0
            sum/text.length-0.35*rank-0.25*deficit
        }
        if(beam.size<2)return base
        val order=scores.indices.sortedByDescending { scores[it] }
        val best=order.first()
        if(!active())return base
        if(output!=null && output.branches.size>4){
            val keep=(listOf(0)+order).distinct().take(4).map { output.branches[it] }
            output.branches.clear()
            output.branches.addAll(keep)
        }
        val margin=if(beam[best] in extra)1.25 else 0.75
        if(best==0 || scores[best]-scores[order[1]]<margin)return base
        return base.copy(sentence=beam[best],paths=(listOf(base.sentence)+base.paths).distinct())
    }

    internal fun semanticPositions(words:List<Segment>)=words.indices.filter { i ->
            val text=words[i].text
            text.length in 1..6 && text.all { ids[it.code]!=0 }
        }

    fun semantic(left:String,words:List<Segment>,active:()->Boolean):List<Segment>{
        val positions=semanticPositions(words)
        if(positions.size<2)return words
        val cache=mutableMapOf<String,FloatArray>()
        val scores=positions.associateWith { i ->
            val text=words[i].text
            var prefix=left.takeLast(10)
            var sum=0.0
            for(c in text){
                if(!active())return words
                sum+=cache.getOrPut(prefix){distribution(prefix)}[ids[c.code]]
                prefix=(prefix+c).takeLast(10)
            }
            sum/text.length
        }
        val sorted=positions.sortedByDescending { scores.getValue(it) }
        return words.toMutableList().apply { positions.forEachIndexed { i,pos -> this[pos]=words[sorted[i]] } }
    }

    fun causalWords(left:String,active:()->Boolean):List<String>{
        val found=mutableMapOf<String,Double>()
        var path=""
        var sum=0.0
        for(step in 1..4){
            if(!active())return emptyList()
            val logp=distribution(left+path)
            val best=java.util.PriorityQueue<Int>(5,compareBy { logp[it] })
            for(i in 1 until vocab.size){
                if(best.size<5 || logp[i]>logp[best.peek()]){
                    best.add(i)
                    if(best.size>5)best.poll()
                }
            }
            val next=best.maxBy { logp[it] }
            for(i in best){
                val word=path+vocab[i]
                if(word.length<=6 && word.all { it in '一'..'鿿' || it in '㐀'..'䶿' } &&
                    (word.length==1 || knownWord(word)))
                    found[word]=maxOf(found[word] ?: Double.NEGATIVE_INFINITY,(sum+logp[i])/step)
            }
            if(vocab[next].length!=1 || vocab[next][0] !in '一'..'鿿')break
            path+=vocab[next]
            sum+=logp[next]
        }
        return found.keys.sortedByDescending { found.getValue(it) }.take(8)
    }

    // An empty causal result may mean cancellation, not a request for another model pass.
    fun localPrediction(text:String,right:String,shared:Boolean,active:()->Boolean):List<String>{
        if(!active())return emptyList()
        val predicted=if(shared)causalWords(text,active) else emptyList()
        if(!active())return emptyList()
        return predicted.ifEmpty { suggest(text,right,active) }
    }

    fun suggest(text:String,right:String="",active:()->Boolean={true}):List<String>{
        if(text.isEmpty() || !active())return emptyList()
        val logits=scores(text,right)
        if(!active())return emptyList()
        val candidates=HashMap<String,Float>()
        var peak=Float.NEGATIVE_INFINITY
        for(i in 1 until logits.size)if(logits[i].isFinite()){
            val w=vocab[i]
            if(right.startsWith(w) && w.first() in "，。？！、：；")continue
            peak=max(peak,logits[i])
            candidates[w]=logits[i]
        }
        if(!peak.isFinite())return emptyList()
        // Match repeated phrases anywhere in the editor, including after the caret.
        // Only retain continuations, never persist the editor snapshot.
        val recall=HashMap<String,Float>()
        val suffix=text.takeLast(10)
        val after=right.take(6)
        // Back off to compressed Qwen probabilities when a public phrase matches.
        for(length in suffix.length downTo 3){
            val offset=priorIndex[suffix.takeLast(length)] ?: continue
            val b=ByteBuffer.wrap(priorData).apply{position(offset)}
            val bonus=HashMap<String,Float>()
            repeat(b.get().toInt()){
                val token=readWord(b)
                val gap=(b.get().toInt() and 255)/16f
                if(!right.startsWith(token)){
                    bonus[token]=max(bonus[token]?:0f,4.8f-.62f*gap)
                    if(token.length>1){
                        val first=token.take(1)
                        bonus[first]=max(bonus[first]?:0f,3.65f-.5f*gap)
                    }
                    val fromTeacher=peak-2.1f-.18f*gap
                    candidates[token]=max(candidates[token]?:Float.NEGATIVE_INFINITY,fromTeacher)
                }
            }
            for(entry in candidates.entries){
                val extra=bonus[entry.key] ?: if(entry.key.length>1)
                    max(0f,(bonus[entry.key.take(1)]?:0f)-.45f) else 0f
                entry.setValue(entry.value+extra*(if(right.isEmpty())1f else .75f))
            }
            peak=candidates.values.maxOrNull()?:peak
            break
        }
        fun scan(doc:String){
            if(doc.isEmpty())return
            var pos=doc.indexOf(suffix.last())
            var matches=0
            while(pos>=0 && pos+1<doc.length){
                if(matches++%64==0 && !active())return
                var k=1
                while(k<suffix.length && pos>=k && suffix[suffix.length-k-1]==doc[pos-k])k++
                val a=pos+1
                for(n in 1..min(6,doc.length-a)){
                    if(doc[a+n-1] !in '一'..'鿿')break
                    var r=0
                    while(r<after.length && a+n+r<doc.length && doc[a+n+r]==after[r])r++
                    if(k+r<2 || (n>1 && k<3 && r==0))continue
                    val word=doc.substring(a,a+n)
                    if(after.isNotEmpty() && (word.endsWith(after)||after.startsWith(word)))continue
                    val confidence=(k*.82f+r*1.8f).coerceAtMost(8f)-.30f*(n-1)
                    recall[word]=max(recall[word]?:-10f,confidence)
                }
                pos=doc.indexOf(suffix.last(),pos+1)
            }
        }
        if(!active())return emptyList()
        scan(text)
        if(!active())return emptyList()
        scan(right)
        if(!active())return emptyList()
        for((w,gain) in recall){
            val prior=candidates[w]?:peak-6f
            candidates[w]=max(prior+min(2.5f,gain*.4f),peak-5.1f+gain)
        }
        // Topic words can reappear far from the caret.
        val pre=candidates.entries.filter{it.key.length>1 && it.value>=peak-6f}.sortedByDescending{it.value}.take(40)
        for((w,s) in pre)if(w.length>1 && (text.contains(w)||right.contains(w)))candidates[w]=s+.65f
        // Keep the worst of the eight visible candidates at the head.
        val order=compareByDescending<Map.Entry<String,Float>> { it.value }.thenBy { it.key }
        val best=java.util.PriorityQueue<Map.Entry<String,Float>>(8,java.util.Collections.reverseOrder(order))
        for(entry in candidates.entries){
            if(best.size<8) best.add(entry)
            else if(order.compare(entry,best.element())<0){
                best.poll()
                best.add(entry)
            }
        }
        return if(active())best.sortedWith(order).map { it.key } else emptyList()
    }
}
