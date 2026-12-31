package cn.fuxi.input.fuxi

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.*

/** FXL1. One shared decoder and a prefix KV cache, no text or prompt serialization. */
internal object OfflineLM {
    private external fun openNative(bytes:ByteBuffer):Long
    private external fun closeNative(handle:Long)
    private external fun logitsNative(handle:Long,ids:IntArray):FloatArray
    private var handle=0L
    private var current:File?=null
    private var alphabet=""
    private val ids=IntArray(65536)
    private val spellings=mutableMapOf<String,Map<String,List<Int>>>()
    @Synchronized fun release(){
        if(handle!=0L)closeNative(handle)
        handle=0;current=null;spellings.clear()
    }
    private fun open(file:File):Pair<Long,String>{
        System.loadLibrary("fuxi")
        return file.inputStream().channel.use {
            require(it.size() in 20L..100L*1024*1024)
            val bytes=it.map(FileChannel.MapMode.READ_ONLY,0,it.size()).order(ByteOrder.LITTLE_ENDIAN)
            val n=bytes.getInt(4)
            require(n in 64..16384 && 20+2*n<=bytes.limit())
            val chars=String(CharArray(n){i->bytes.getChar(20+2*i)})
            require(chars.startsWith("_^$?") && chars.drop(4).all { c->c in '一'..'鿿' } && chars.toSet().size==n)
            val pointer=openNative(bytes)
            require(pointer!=0L){"不兼容的 FuxiLang 模型"}
            pointer to chars
        }
    }
    fun verify(file:File){closeNative(open(file).first)}
    private fun load(file:File){
        if(current==file)return
        val (native,chars)=open(file)
        release()
        handle=native;current=file;alphabet=chars
        ids.fill(3)
        for(i in 4 until alphabet.length)ids[alphabet[i].code]=i
    }
    private fun logp(context:String):FloatArray{
        val text=context.takeLast(31)
        val z=logitsNative(handle,IntArray(1+text.length){if(it==0)1 else ids[text[it-1].code]})
        val high=z.maxOrNull()!!
        var total=0.0
        for(f in z)total+=exp((f-high).toDouble())
        val norm=high+ln(total).toFloat()
        for(i in z.indices)z[i]-=norm
        return z
    }
    private fun FloatArray.best(pool:Iterable<Int>,count:Int):List<Int>{
        val result=ArrayList<Int>(count+1)
        for(i in pool){
            if(result.size==count && this[i]<=this[result.last()])continue
            var at=result.size
            while(at>0 && this[i]>this[result[at-1]])at--
            result.add(at,i)
            if(result.size>count)result.removeAt(count)
        }
        return result
    }
    private data class Beam(val text:String,val pos:Int,val score:Float)
    @Synchronized fun generate(file:File,left:String,code:String,schemes:List<String>,
        reverse:(String,String)->String?,active:()->Boolean):List<String>{
        if(!active())return emptyList()
        load(file)
        val context=left.takeLastWhile { it in '一'..'鿿' }.takeLast(31)
        val all=4 until alphabet.length
        val memo=mutableMapOf<String,FloatArray>()
        fun z(text:String)=memo.getOrPut(text){logp(context+text)}
        val complete=mutableListOf<Beam>()
        if(code.isEmpty()){
            if(context.isEmpty())return emptyList()
            val scores=z("")
            for(i in scores.best(all,8))complete.add(Beam(alphabet[i].toString(),0,scores[i]))
        }else{
            if(code.length>40)return emptyList()
            for(scheme in schemes){
                val index=spellings[scheme] ?: run {
                    val map=mutableMapOf<String,MutableList<Int>>()
                    for(i in all){
                        if(i%64==0 && !active())return emptyList()
                        val key=reverse(alphabet[i].toString(),scheme) ?: continue
                        if(key.isNotEmpty() && key.all { it in 'a'..'z' })map.getOrPut(key){mutableListOf()}.add(i)
                    }
                    spellings[scheme]=map
                    map
                }
                var beam=listOf(Beam("",0,0f))
                for(depth in 0 until 10){
                    val next=mutableListOf<Beam>()
                    for(b in beam){
                        if(!active())return emptyList()
                        val scores=z(b.text)
                        for(end in b.pos+1..min(code.length,b.pos+7)){
                            val pool=index[code.substring(b.pos,end)] ?: continue
                            for(i in scores.best(pool,if(end==code.length)8 else 3)){
                                val item=Beam(b.text+alphabet[i],end,b.score+scores[i])
                                if(end==code.length)complete.add(item) else next.add(item)
                            }
                        }
                    }
                    if(next.isEmpty())break
                    beam=next.sortedByDescending{it.score}.take(3)
                }
            }
        }
        val ranked=complete.sortedByDescending{it.score/it.text.length.toFloat().pow(.65f)}.distinctBy{it.text}
        val out=linkedSetOf<String>()
        for((i,b) in ranked.take(8).withIndex()){
            if(!active())return emptyList()
            out.add(b.text)
            if(i<(if(code.isEmpty())3 else 1)){
                var text=b.text
                var word=""
                for(j in 1..4){
                    if(!active())return emptyList()
                    val scores=z(text)
                    val id=scores.best(all,1).first()
                    if(scores[id]<scores[2] || scores[id]<(if(j==1)-3.5f else -1.6f))break
                    text+=alphabet[id]
                    val match=reverse(text,"Pinyin")
                    if(match!=null && !match.contains(" · ") && (word.isEmpty() || text.length>=4 && text.last() !in "的了在是可我你他一"))word=text
                }
                if(word.isNotEmpty())out.add(word)
                else if(text!=b.text && text[b.text.length] !in "的了在是可我你他一")out.add(text.take(b.text.length+1))
            }
        }
        return out.take(8)
    }
}

