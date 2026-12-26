package cn.fuxi.input.fuxi

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.tanh

internal data class PathScore(val text: String, val decoder: Float, val parts: Int,
                              val raw: Int, val english: Int, val wubi: Int)

/** CPU port of student.py, for order-4 and order-5 checkpoints. All scoring stays on device. */
internal class Student(bytes: ByteArray) {
    val personal:PersonalRank?
    private val order:Int
    private val width:Int
    private val keys: IntArray
    private val counts: FloatArray
    private val mean: FloatArray
    private val scale: FloatArray
    private val weights: FloatArray
    private val bias: FloatArray
    private val output: FloatArray
    private val latin = Regex("[A-Za-z]+")

    init {
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        order=when(input.int) {
            0x34535846 -> 4
            0x35535846 -> 5
            else -> error("无效的模型标识")
        }
        width=12+6*order
        val n = input.int
        require(n > 0 && n <= input.remaining() / 8)
        keys = IntArray(n) { input.int }
        fun floats(count: Int) = FloatArray(count) { input.float }
        counts = floats(n)
        mean = floats(width*2)
        scale = floats(width*2)
        weights = floats(width*2 * 32)
        bias = floats(32)
        output = floats(32)
        personal=if(input.hasRemaining())PersonalRank(input) else null
        check(!input.hasRemaining())
        require((1 until n).all { keys[it]>keys[it-1] })
        require(scale.all { it>0 } && listOf(counts,mean,scale,weights,bias,output).all { row -> row.all { it.isFinite() } })
    }

    private fun features(p: PathScore): FloatArray {
        val text = p.text
        val s = "^" + latin.replace(text, "@") + "$"
        // Match Python's Unicode code points, including supplementary Han.
        val offsets = IntArray(s.codePointCount(0, s.length) + 1)
        for (i in 1..offsets.lastIndex)
            offsets[i] = s.offsetByCodePoints(offsets[i - 1], 1)
        val size = (offsets.lastIndex - 2).coerceAtLeast(1).toFloat()
        val x = floatArrayOf(
            p.decoder, p.decoder / size, p.parts / size, p.raw.toFloat(), p.english.toFloat(),
            p.wubi / size, text.codePointCount(0, text.length).toFloat(), size,
            text.count { it == '@' }.toFloat(), latin.findAll(text).count().toFloat(),
            if (s[1] == '@') 1f else 0f, if (s[s.lastIndex - 1] == '@') 1f else 0f
        ).copyOf(width)
        val crc = CRC32()
        var column = 12
        for (order in 1..this.order) {
            val freq = FloatArray((offsets.size - order).coerceAtLeast(1))
            for (i in 0 until offsets.size - order) {
                crc.reset()
                crc.update(s.substring(offsets[i], offsets[i + order]).encodeToByteArray())
                val index = keys.binarySearch(crc.value.toInt() xor Int.MIN_VALUE)
                if (index >= 0) freq[i] = counts[index]
            }
            x[column++] = freq.min()
            x[column++] = freq.max()
            x[column++] = freq.average().toFloat()
            x[column++] = freq.count { it == 0f }.toFloat() / freq.size
            x[column++] = freq.first()
            x[column++] = freq.last()
        }
        return x
    }

    private external fun compute(x:FloatArray,w:FloatArray,b:FloatArray,v:FloatArray):FloatArray?
    companion object {
        @Volatile var lastGpu:Boolean?=null
    }
    fun score(paths: List<PathScore>,gpu:Boolean=false): FloatArray {
        if (paths.size < 2) return FloatArray(paths.size)
        val rows = paths.map(::features)
        val center = FloatArray(width)
        for (row in rows) for (j in row.indices) center[j] += row[j]
        for (j in center.indices) center[j] = center[j] / rows.size
        val input=FloatArray(paths.size*mean.size) { index ->
            val j=index%mean.size
            val row=rows[index/mean.size]
            val x=if(j<width) row[j] else row[j-width]-center[j-width]
            ((x-mean[j])/scale[j]).coerceIn(-5f,5f)
        }
        if(gpu) {
            val scores=compute(input,weights,bias,output)
            lastGpu=scores!=null
            if(scores!=null) return scores
        }
        return FloatArray(paths.size) { i ->
            val hidden = bias.copyOf()
            for (j in mean.indices) {
                val z = input[i*mean.size+j]
                for (k in hidden.indices) hidden[k] += weights[j * 32 + k] * z
            }
            var total = 0f
            for (k in hidden.indices) total += tanh(hidden[k]) * output[k]
            total
        }
    }
}

/** FXP1 log-linear reranker. Frequencies are private and stay with the selected checkpoint. */
internal class PersonalRank(input:ByteBuffer){
    private val weights:FloatArray
    private val counts=HashMap<String,Int>()
    private val hidden:Int
    private val extra:FloatArray
    init {
        require(input.int==0x31505846)
        weights=FloatArray(20){input.float.also { require(it.isFinite() && kotlin.math.abs(it)<1000) }}
        repeat(input.int.also {require(it in 1..250000)}){
            val size=input.short.toInt()
            require(size in 1..1024)
            val key=ByteArray(size).also{input.get(it)}.decodeToString(throwOnInvalidSequence=true)
            counts[key]=input.int.also{require(it>0)}
        }
        hidden=if(input.hasRemaining()){
            require(input.int==0x31485846)
            input.int.also{require(it in 1..128)}
        }else 0
        extra=FloatArray(22*hidden){
            input.float.also { require(it.isFinite() && kotlin.math.abs(it)<1000) }
        }
    }
    fun order(code:String,words:List<Segment>):List<Segment>{
        if(words.size<2 || code.length>64)return words
        val n=counts["c$code"] ?: 0
        val head=words.take(24)
        val scores=head.mapIndexed { i,w->
            val t=w.text
            val pair=counts["p$code\t$t"] ?: 0
            var score=0.0
            val x=DoubleArray(20)
            fun term(k:Int,v:Double){score+=weights[k]*v;x[k]=v}
            fun flag(k:Int,v:Boolean){if(v)term(k,1.0)}
            flag(0,i==0);flag(1,i==1);term(2,kotlin.math.ln1p(i.toDouble()))
            term(3,kotlin.math.ln1p(pair.toDouble()))
            term(4,kotlin.math.ln1p((counts["w$t"] ?: 0).toDouble()))
            term(5,pair.toDouble()/maxOf(1,n));flag(6,pair>0);flag(7,pair>1)
            flag(8,pair==0 && n>2)
            val length=t.codePointCount(0,t.length)
            term(9,length.toDouble());flag(10,w.code!=code);flag(11,w.code.length!=code.length)
            flag(12,w.scheme=="wubi86");flag(13,w.scheme=="english");flag(14,w.scheme=="path")
            if(length<=64)for(k in 1..minOf(5,length)){
                var sum=0.0
                for(j in 0..length-k){
                    val g=t.substring(t.offsetByCodePoints(0,j),t.offsetByCodePoints(0,j+k))
                    sum+=kotlin.math.ln1p((counts["g$g"] ?: 0).toDouble())
                }
                term(14+k,sum/(length-k+1))
            }
            for(j in 0 until hidden){
                var z=extra[20*hidden+j].toDouble()
                for(k in 0 until 20)z+=x[k]*extra[j*20+k]
                score+=extra[21*hidden+j]*tanh(z)
            }
            score
        }
        return head.indices.sortedByDescending {scores[it]}.map{head[it]}+words.drop(24)
    }
}
