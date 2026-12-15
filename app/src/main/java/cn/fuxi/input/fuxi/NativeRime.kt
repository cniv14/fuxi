package cn.fuxi.input.fuxi

internal object NativeRime {
    init { System.loadLibrary("fuxi") }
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
