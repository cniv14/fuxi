package cn.fuxi.input.fuxi

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** First frame / largest mip only. No native plugins, shaders or scripts. */
internal object SceneTexture {
    data class Image(val w:Int,val h:Int,val colors:IntArray?,val embedded:ByteArray?)
    fun decode(bytes:ByteArray):Image {
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun header()=ByteArray(9).also { b.get(it) }.decodeToString().trimEnd('\u0000')
        require(header()=="TEXV0005" && header()=="TEXI0001")
        val format=b.int
        b.int // flags
        b.int; b.int // padded dimensions
        val width=b.int
        val height=b.int
        b.int
        val version=header()
        require(version in listOf("TEXB0001","TEXB0002","TEXB0003"))
        require(b.int>0)
        val encoded=version=="TEXB0003" && b.int!=-1
        require(b.int>0)
        val w=b.int
        val h=b.int
        require(w in 1..8192 && h in 1..8192 && w*h<=4194304)
        val packed=version!="TEXB0001" && b.int==1
        val length=if(version!="TEXB0001") b.int else 0
        val size=b.int
        require(size in 1..minOf(b.remaining(),16777216))
        val data=ByteArray(size).also { b.get(it) }
        val raw=if(packed) expand(data,length) else data
        if(encoded) return Image(w,h,null,raw)
        val pixels=IntArray(w*h)
        val src=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        if(format==0) {
            for(i in pixels.indices) {
                val c=src.int
                pixels[i]=(c and 0xff00ff00.toInt()) or ((c and 255) shl 16) or ((c ushr 16) and 255)
            }
        } else {
            require(format in 4..6)
            val colors=IntArray(4)
            val opacity=IntArray(8)
            for(y in 0 until h step 4) for(x in 0 until w step 4) {
                val bits=if(format==4) 0L else src.long
                if(format==6) {
                    opacity[0]=bits.toInt() and 255
                    opacity[1]=(bits.toInt() ushr 8) and 255
                    val n=if(opacity[0]>opacity[1]) 7 else 5
                    for(i in 1 until n) opacity[i+1]=((n-i)*opacity[0]+i*opacity[1])/n
                    if(n==5) { opacity[6]=0; opacity[7]=255 }
                }
                val a=src.short.toInt() and 65535
                val c=src.short.toInt() and 65535
                val transparent=format==4 && a<=c
                colors[0]=rgb(a); colors[1]=rgb(c)
                colors[2]=mix(colors[0],colors[1],if(transparent) 2 else 3)
                colors[3]=if(transparent) 0 else mix(colors[1],colors[0],3)
                val indices=src.int
                for(i in 0..15) {
                    val px=x+i%4
                    val py=y+i/4
                    if(px>=w || py>=h) continue
                    val idx=(indices ushr (2*i)) and 3
                    val alpha=when(format) {
                        5 -> ((bits ushr (4*i)).toInt() and 15)*17
                        6 -> opacity[(bits ushr (16+3*i)).toInt() and 7]
                        else -> if(transparent && idx==3) 0 else 255
                    }
                    pixels[py*w+px]=(alpha shl 24) or colors[idx]
                }
            }
        }
        return Image(width.coerceIn(1,w),height.coerceIn(1,h),
            if(width in 1 until w) IntArray(width*height.coerceIn(1,h)) { pixels[it/width*w+it%width] } else pixels,null)
    }
    private fun rgb(v:Int)=((v shr 11)*255/31 shl 16) or (((v shr 5) and 63)*255/63 shl 8) or ((v and 31)*255/31)
    private fun mix(a:Int,b:Int,n:Int):Int {
        var result=0
        for(s in 0..16 step 8) result=result or (((((a shr s) and 255)*(n-1)+((b shr s) and 255))/n) shl s)
        return result
    }
    // Independent LZ4 block, with strict output bounds.
    private fun expand(input:ByteArray,size:Int):ByteArray {
        require(size in 1..16777216)
        val out=ByteArray(size)
        var i=0
        var p=0
        fun byte()=input[i++].toInt() and 255
        fun length(n:Int):Int {
            var total=n
            if(n==15) do {
                val more=byte()
                total+=more
                require(total<=size)
            } while(more==255)
            return total
        }
        while(i<input.size) {
            val token=byte()
            val literals=length(token shr 4)
            input.copyInto(out,p,i,i+literals)
            p+=literals; i+=literals
            if(i==input.size) break
            val offset=byte()+byte()*256
            require(offset in 1..p)
            repeat(length(token and 15)+4) { out[p]=out[p-offset]; p++ }
        }
        require(p==size)
        return out
    }
}
