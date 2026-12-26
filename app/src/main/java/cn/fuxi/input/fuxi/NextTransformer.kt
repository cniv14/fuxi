package cn.fuxi.input.fuxi

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Two causal attention blocks, four heads each. CPU-only, no editor access. */
internal class NextTransformer(bytes:ByteArray){
    private companion object {const val N=10;const val D=64}
    private class Reader(bytes:ByteArray){
        val buf=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun floats(n:Int)=FloatArray(n){buf.float.also { require(it.isFinite()) }}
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
            for(i in 0 until N){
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
        operator fun invoke(input:FloatArray):FloatArray{
            val q=qkv(input)
            val z=FloatArray(N*D)
            val a=FloatArray(N)
            for(t in 0 until N)for(head in 0..3){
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
                for(j in 0..t)for(k in h until h+16)z[t*D+k]+=a[j]/total*q[(3*j+2)*D+k]
            }
            val x=norm(projection(z),input)
            val hidden=up(x)
            for(i in hidden.indices)hidden[i]=max(0f,hidden[i])
            return end(down(hidden),x)
        }
    }
    private val vocab:CharArray
    private val ids=IntArray(65536)
    private val embedding:FloatArray
    private val position:FloatArray
    private val layers:Array<Block>
    private val output:Linear
    init{
        val r=Reader(bytes)
        require(r.buf.int==0x31545846)
        val size=r.buf.int.also { require(it in 6..8192) }
        vocab=CharArray(size){i->r.buf.char.also {ids[it.code]=i}}
        require(vocab.distinct().size==size)
        embedding=r.floats(size*D)
        position=r.floats(N*D)
        layers=Array(2){Block(r)}
        output=Linear(r,D,size)
        require(!r.buf.hasRemaining())
    }
    private fun top(text:String):List<Pair<Char,Float>>{
        val seq=text.takeLast(N).padStart(N,'_')
        var x=FloatArray(N*D){i->embedding[ids[seq[i/D].code]*D+i%D]+position[i]}
        for(layer in layers)x=layer(x)
        val scores=output(x.copyOfRange((N-1)*D,N*D))
        val best=IntArray(5)
        scores[0]=Float.NEGATIVE_INFINITY
        for(i in 1 until scores.size)for(j in best.indices)if(scores[i]>scores[best[j]]){
            for(k in best.lastIndex downTo j+1)best[k]=best[k-1]
            best[j]=i
            break
        }
        val peak=scores[best[0]]
        var total=0f
        for(s in scores)total+=exp(s-peak)
        return best.map{vocab[it] to exp(scores[it]-peak)/total}
    }
    fun suggest(text:String):List<String>{
        if(text.isEmpty() || ids[text.last().code]==0)return emptyList()
        val head=top(text)
        val words=head.map{it.first.toString()}.toMutableList()
        val more=top(text+words[0]).first()
        if(more.second>.24f)words.add(1,words[0]+more.first)
        return words.take(5)
    }
}
