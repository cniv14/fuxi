package cn.fuxi.input.fuxi

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

// Run with the path to phrase_logits and a little-endian FuxiLang FP32 model.
fun main(args:Array<String>){
    require(args.size==2)
    val child=ProcessBuilder(args[0],args[1]).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try{
        val input=DataInputStream(child.inputStream.buffered())
        val out=child.outputStream.bufferedWriter(Charsets.UTF_8)
        val count=Integer.reverseBytes(input.readInt())
        require(count in 64..16384)
        val chars=String(ByteArray(count*2).also{input.readFully(it)},Charsets.UTF_16LE)
        val pool=continuationPool(chars)
        fun scores(text:String):FloatArray{
            out.write(text+"\n");out.flush()
            val bytes=ByteArray(count*4)
            input.readFully(bytes)
            val z=FloatArray(count)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(z)
            val peak=z.maxOrNull()!!
            val norm=peak+ln(z.sumOf{exp((it-peak).toDouble())}).toFloat()
            for(i in z.indices)z[i]-=norm
            return z
        }
        val cases=listOf("我最喜欢的水果是","世界最高峰是","明天早上","今天晚上一起","中华人民共和国成立于","如果你有时间","谢谢你的","我现在正在","人工智能","我想问一下","我今天有点","我马上就","烨","鑫")
        for(context in cases){
            out.write("\n")
            val z=scores(context)
            val roots=pool.sortedByDescending{z[it]}.take(8)
            val ext=continuationRoots(chars,roots,z)
            val words=phrasePredictions(chars,roots,z,ext,{true},{},context=context){scores(context+it)}
            check(words.size==8 && words.distinct().size==8)
            println(context+" → "+words.joinToString(" "))
        }
        out.close()
        check(child.waitFor()==0)
    }finally{child.destroy()}
}
