package cn.fuxi.input.fuxi

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlin.math.ln1p

/** Reads only the numeric, little-endian NPY arrays used by student.py. No pickled objects. */
internal object Checkpoint {
    fun convert(stream:InputStream):ByteArray {
        val arrays=mutableMapOf<String,Pair<String,ByteBuffer>>()
        val sizes=setOf("keys","counts","mean","scale","w","b","v")
        ZipInputStream(stream.buffered()).use { zip ->
            val chunk=ByteArray(8192)
            var left=20*1024*1024
            var count=0
            while(true) {
                val entry=zip.nextEntry ?: break
                require(++count<=16)
                val data=ByteArrayOutputStream()
                while(true) {
                    val n=zip.read(chunk)
                    if(n<0) break
                    left-=n
                    require(left>=0) { "模型解压后超过 20 MB" }
                    data.write(chunk,0,n)
                }
                val name=entry.name.removeSuffix(".npy")
                if(name !in sizes) continue
                val b=ByteBuffer.wrap(data.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
                require(b.int==0x4d554e93 && b.short.toInt()==0x5950 && b.short.toInt()==1)
                val header=ByteArray(b.short.toInt() and 65535).also { b.get(it) }.decodeToString()
                require("'fortran_order': False" in header && name !in arrays)
                arrays[name]=header to b
            }
        }
        val keys=arrays.getValue("keys").second
        val n=keys.remaining()/4
        require(n in 1..1800000)
        val width=arrays.getValue("mean").second.remaining()/4
        require(width==72 || width==84)
        val order=width/12-2
        fun array(name:String,shape:String,type:String):ByteBuffer {
            val (header,data)=arrays.getValue(name)
            require("'$type'" in header && "($shape)" in header) { "模型维度不匹配 · $name" }
            return data
        }
        val out=ByteBuffer.allocate(8+n*8+(width*34+64)*4).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(if(order==4) 0x34535846 else 0x35535846).putInt(n)
        array("keys","$n,","<u4")
        repeat(n) { out.putInt(keys.int xor Int.MIN_VALUE) }
        val counts=array("counts","$n,","<u2")
        repeat(n) { out.putFloat(ln1p((counts.short.toInt() and 65535).toFloat())) }
        for(name in listOf("mean","scale","w","b","v")) {
            val shape=when(name) {
                "mean","scale" -> "$width,"
                "w" -> "$width, 32"
                else -> "32,"
            }
            out.put(array(name,shape,"<f4"))
        }
        check(!out.hasRemaining())
        return out.array()
    }
}
