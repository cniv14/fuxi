package cn.fuxi.input.fuxi

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.*

/** FXL1. One shared decoder and a prefix KV cache, no text or prompt serialization. */
internal object OfflineLM {
    private external fun openNative(bytes:ByteBuffer):Long
    private external fun resetNative(handle:Long)
    @Synchronized fun resetEditor(){
        if(handle!=0L)resetNative(handle)
    }
    private external fun closeNative(handle:Long)
    private external fun warmRootsNative(handle:Long,parent:IntArray,roots:IntArray)
    private external fun logitsNative(handle:Long,ids:IntArray):FloatArray
    private external fun adaptNative(bytes:ByteBuffer,sample:String):Int
    private external fun searchNative(handle:Long,ticket:Long,input:String,left:ByteArray,personal:Array<String>,session:Long):ByteArray?
    @Synchronized fun search(file:File,ticket:Long,code:String,left:String,personal:Array<String>,session:Long,
                              active:()->Boolean):List<List<Segment>>{
        if(!active())return emptyList()
        load(file)
        if(!active())return emptyList()
        val data=searchNative(handle,ticket,code,EditorHistory.modelText(left).toByteArray(),personal,session) ?: return emptyList()
        val rows=org.json.JSONArray(data.decodeToString())
        return List(rows.length()){i->
            val segments=rows.getJSONObject(i).getJSONArray("segments")
            var at=0
            val path=List(segments.length()){j->
                val edge=segments.getJSONObject(j)
                val end=edge.getInt("end")
                require(edge.getInt("begin")==at && end in at+1..code.length)
                Segment(edge.getString("text"),code.substring(at,end),edge.getString("scheme")).also{at=end}
            }
            require(at==code.length)
            path
        }.distinct()
    }
    private var window=32
    private var english=false
    private var handle=0L
    private var current:File?=null
    private var generation=Any()
    private var alphabet=""
    private var hanPool=emptyList<Int>()
    private var latinPool=emptyList<Int>()
    private val ids=IntArray(65536)
    private val spellings=mutableMapOf<String,Map<String,List<Int>>>()
    @Synchronized fun release(){
        if(handle!=0L)closeNative(handle)
        handle=0;current=null;spellings.clear()
        generation=Any()
        hanPool=emptyList();latinPool=emptyList()
    }
    private fun open(file:File):Triple<Long,String,Int>{
        System.loadLibrary("fuxi")
        return file.inputStream().channel.use {
            require(it.size() in 20L..512L*1024*1024)
            val bytes=it.map(FileChannel.MapMode.READ_ONLY,0,it.size()).order(ByteOrder.LITTLE_ENDIAN)
            val n=bytes.getInt(4)
            require(n in 64..16384 && 20+2*n<=bytes.limit())
            val chars=String(CharArray(n){i->bytes.getChar(20+2*i)})
            require(chars.startsWith("_^$?") && chars.drop(4).all { c->c in '一'..'鿿' || c in 'a'..'z' || c in '0'..'9' || c in " ，。？！、；：,.!:'-" } && chars.toSet().size==n)
            val pointer=openNative(bytes)
            require(pointer!=0L){"不兼容的 FuxiLang 模型"}
            Triple(pointer,chars,bytes.getInt(12))
        }
    }
    fun verify(file:File){closeNative(open(file).first)}
    fun train(base:File,output:File,rows:List<String>):Int{
        require(base.canonicalFile!=output.canonicalFile && !output.exists())
        verify(base)
        val sample=rows.asSequence().map{it.trim().take(512)}.filter{it.length>=2}
            .take(2048).joinToString("\n").take(32768)
        require(sample.isNotBlank()){"请先收集上屏整句"}
        val tmp=File.createTempFile("personal-", ".part",output.parentFile)
        try {
            base.copyTo(tmp,overwrite=true)
            val steps=java.io.RandomAccessFile(tmp,"rw").use { file ->
                val map=file.channel.map(FileChannel.MapMode.READ_WRITE,0,file.length())
                val count=adaptNative(map,sample)
                require(count>=8){"可训练的文字不足，请继续收集"}
                map.force()
                count
            }
            verify(tmp)
            check(!output.exists() && tmp.renameTo(output)){"无法保存个人模型"}
            return steps
        }finally{tmp.delete()}
    }
    private fun load(file:File){
        if(current==file)return
        val (native,chars,positions)=open(file)
        release()
        handle=native;current=file;alphabet=chars;window=positions;english=chars.contains("abcdefghijklmnopqrstuvwxyz")
        ids.fill(3)
        for(i in 4 until alphabet.length)ids[alphabet[i].code]=i
        hanPool=(4 until alphabet.length).filter{alphabet[it] in '一'..'鿿' || alphabet[it] in "，。？！、；："}
        latinPool=(4 until alphabet.length).filter{alphabet[it] in 'a'..'z'}
    }
    private fun inputIds(context:String):IntArray{
        val text=context.takeLast(window-1)
        return IntArray(1+text.length){if(it==0)1 else ids[text[it-1].code]}
    }
    private fun logp(context:String):FloatArray{
        val z=logitsNative(handle,inputIds(context))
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
    // No code graph, reverse lookup or dictionary backoff after a commit.
    @Synchronized fun predict(file:File,left:String,cache:PredictionCache,firstPass:(List<String>)->Unit,active:()->Boolean):List<String>{
        if(!active() || left.isEmpty())return emptyList()
        load(file)
        val context=EditorHistory.modelText(left)
        if(!active())return emptyList()
        cache.begin(generation,context)
        val scores=cache.scores(context,::logp)
        if(!active())return emptyList()
        val latin=english && context.trimEnd().lastOrNull()?.let{it in 'a'..'z'}==true
        val pool=if(latin)latinPool else hanPool
        if(pool.isEmpty())return emptyList()
        val prefix=if(latin && context.last()!=' ' && scores[ids[' '.code]]>pool.maxOf{scores[it]})" " else ""
        val first=if(prefix.isEmpty())scores else cache.scores(context+prefix,::logp)
        val roots=first.best(pool,8)
        firstPass(roots.map{prefix+alphabet[it]})
        val candidates=roots.map{prefix+alphabet[it] to first[it]}.toMutableList()
        val extensions=if(latin)roots else roots.take(3).filter {
            alphabet[it] in '一'..'鿿' && first[it]>=first[roots.first()]-ln(20f)
        }
        if(!active())return emptyList()
        // First characters are already visible. Only prefill eligible, uncached
        // Chinese continuations; the native path requires an exact resident KV.
        if(!latin && extensions.size>=2 && context.length+1<window){
            val missing=extensions.filterNot{cache.contains(context+alphabet[it])}
            if(missing.size>=2)warmRootsNative(handle,inputIds(context),missing.toIntArray())
        }
        for(i in extensions){
            var text=prefix+alphabet[i]
            var score=first[i]
            for(step in 1..(if(latin)10 else 4)){
                if(!active())return emptyList()
                val next=cache.scores(context+text,::logp)
                if(!active())return emptyList()
                val id=next.indices.maxBy{next[it]}
                if(if(latin)alphabet[id] !in 'a'..'z' else alphabet[id] !in '一'..'鿿')break
                if(!latin){
                    // Extend only on a confident next token. Further steps need clearer evidence.
                    if(next[id]<ln(if(step==1).15f else .35f))break
                    var runner=Float.NEGATIVE_INFINITY
                    for(j in next.indices)if(j!=id && next[j]>runner)runner=next[j]
                    if(next[id]-runner<ln(1.5f))break
                }
                text+=alphabet[id]
                score+=next[id]
            }
            if(text.length>prefix.length+1){
                val normalized=score/(text.length-prefix.length).toFloat().pow(.65f)
                if(latin)candidates[roots.indexOf(i)]=text to normalized
                else candidates.add(text to normalized)
            }
        }
        return candidates.sortedByDescending{it.second}.take(8).map{it.first}
    }

    @Synchronized fun generate(file:File,left:String,code:String,schemes:List<String>,
        reverse:(String,String)->String?,active:()->Boolean):List<String>{
        if(code.isEmpty() || !active())return emptyList()
        load(file)
        val context=if(window==32)left.takeLastWhile { it in '一'..'鿿' }.takeLast(31)
            else EditorHistory.modelText(left)
        val all=(4 until alphabet.length).filter{alphabet[it] in '一'..'鿿'}
        val memo=mutableMapOf<String,FloatArray>()
        fun z(text:String)=memo.getOrPut(text){logp(context+text)}
        val complete=mutableListOf<Beam>()
        if(code.length>MAX_SENTENCE_KEYS)return emptyList()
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
            for(depth in 0 until 128){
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
        return complete.sortedByDescending{it.score/it.text.length.toFloat().pow(.65f)}
            .distinctBy{it.text}.take(8).map{it.text}
    }
}
