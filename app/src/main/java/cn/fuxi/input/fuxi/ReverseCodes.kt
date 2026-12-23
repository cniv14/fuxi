package cn.fuxi.input.fuxi

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Word hash buckets point into the existing FXP1 pool. Verify bytes on every hit.
 * Natural code rows reference that same pool via the secondary index. */
internal class ReverseCodes(tsv:String,source:ByteBuffer?=null,secondary:ByteBuffer?=null) {
    private val extra=HashMap<String,String>()
    private val data=source?.duplicate()?.order(ByteOrder.LITTLE_ENDIAN)
    private val natural=secondary?.duplicate()?.order(ByteOrder.LITTLE_ENDIAN)
    private val count=(natural ?: data)?.getInt(4) ?: 0
    private val pool=8+12*(data?.getInt(4) ?: 0)
    private val mask=if(count==0) 0 else 262143
    private val heads=IntArray(mask+1) { -1 }
    private val next=IntArray(count)
    private fun record(i:Int)=8+12*(natural?.getInt(12+i*8) ?: i)
    init {
        tsv.lineSequence().forEach { line ->
            val parts=line.split('\t',limit=4)
            if(parts.size>=3 && parts[1].isNotEmpty()) {
                val code=parts[0]
                val old=extra[parts[1]]
                if(old==null || code.length>old.length) extra[parts[1]]=code
            }
        }
        if(data!=null) for(i in 0 until count) {
            val at=record(i)
            if(data.get(at+9).toInt()!=0) continue
            val start=pool+data.getInt(at)+(data.get(at+8).toInt() and 255)
            val size=data.getShort(at+10).toInt() and 65535
            var hash=1
            for(j in start until start+size) hash=31*hash+data.get(j)
            val bucket=hash and mask
            next[i]=heads[bucket]
            heads[bucket]=i
        }
    }
    private fun exact(text:String):String? {
        val bytes=text.toByteArray()
        var code=extra[text]
        val base=data ?: return code
        var best=Float.NEGATIVE_INFINITY
        var index=heads[bytes.contentHashCode() and mask]
        while(index>=0) {
            val i=index
            index=next[i]
            val at=record(i)
            if((base.getShort(at+10).toInt() and 65535)!=bytes.size) continue
            val start=pool+base.getInt(at)
            val size=base.get(at+8).toInt() and 255
            if(bytes.indices.any { bytes[it]!=base.get(start+size+it) }) continue
            val score=base.getFloat(at+4)
            if(score<=best) continue
            best=score
            code=if(natural==null) base.ascii(start,size).replace('`',' ')
            else {
                val pos=8+8*count+natural.getInt(8+i*8)
                val end=if(i+1==count) natural.limit() else 8+8*count+natural.getInt(16+i*8)
                natural.ascii(pos,end-pos)
            }
        }
        return code
    }
    private fun ByteBuffer.ascii(start:Int,size:Int)=String(ByteArray(size) { get(start+it) },Charsets.US_ASCII)
    fun find(text:String):String? {
        if(text.isEmpty() || text.length>24) return null
        exact(text)?.let { return it }
        val parts=mutableListOf<String>()
        var i=0
        while(i<text.length) {
            val end=text.offsetByCodePoints(i,1)
            parts.add(exact(text.substring(i,end)) ?: return null)
            i=end
        }
        return parts.joinToString(" · ")
    }
}
