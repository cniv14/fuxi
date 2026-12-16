package cn.fuxi.input.fuxi

internal object NativeRime {
    init { System.loadLibrary("fuxi") }
    external fun settings(data:ByteArray,edits:IntArray?):ByteArray
    external fun step(root:String,id:String,owner:Long,command:Int,privateInput:Boolean):ByteArray
    external fun references(header:ByteArray):ByteArray
    external fun run(root: String, id: String, input: String, deploy: Boolean): ByteArray?

    fun deploy(root:java.io.File,id:String) {
        run(root.path,id,"",true)
        check(java.io.File(root,"user/build/$id.schema.yaml").length()>0) { "Rime 未生成方案配置 · $id" }
    }

    fun lookup(root: String, id: String, code: String): Choices {
        val list = run(root, id, code, false)!!.decodeToString().split('\u0000')
            .filter { it.isNotEmpty() }.map {
                Segment(it.substringAfter(':'), code.take(it.substringBefore(':').toInt()), id)
            }.distinctBy { it.text to it.code }
        val first = list.firstOrNull() ?: Segment(code,code,"raw")
        return Choices(listOf(first), list)
    }
}

internal data class LiveFrame(val handled:Boolean,val committed:String,val input:String,val preview:Choices?,val selected:Int)

internal class RimeSession(private val root:java.io.File,private val id:String) {
    private val owner=sequence.incrementAndGet()
    fun send(command:Int,privateInput:Boolean):LiveFrame {
        val data=NativeRime.step(root.path,id,owner,command,privateInput).decodeToString().split('\u0000')
        val input=data[2]
        val spelling=data[3].ifEmpty { input }
        val candidates=(6 until data.lastIndex step 2).map { i ->
            Segment(data[i],data[i+1].ifBlank { spelling },"rime/${(i-6)/2}")
        }
        val preview=if(input.isEmpty()) null else Choices(
            listOf(Segment(data[4].ifEmpty { spelling },spelling,"rime")),candidates)
        return LiveFrame(data[0]=="1",data[1],input,preview,data[5].toInt())
    }
    companion object {
        private val sequence=java.util.concurrent.atomic.AtomicLong()
        const val SELECT=65536
        const val COMMIT=-1
        const val CANCEL=-2
    }
}
