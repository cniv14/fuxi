package cn.fuxi.input.fuxi

import java.io.File
import java.nio.channels.FileChannel
import kotlinx.coroutines.runBlocking
import kotlin.math.abs

fun main(args: Array<String>) = runBlocking {
    val root = File(args.first(), "builtin")
    File("app/src/main/assets/builtin").copyRecursively(File(root,"source"))
    File(root,"user").mkdirs()
    val raw = File("app/src/main/res/raw")
    val model = File(raw, "fuxi_student.bin").readBytes()
    val actual = Student(model).score(listOf(
        PathScore("你好Python", 1.45f, 2, 0, 1, 1),
        PathScore("你号Python", -2.34f, 3, 0, 1, 0),
        PathScore("你好𠮷", -.5f, 2, 0, 0, 1)
    ))
    // Original student.py, run-20261214-133100-943615.
    val expected = floatArrayOf(1.6308873f, -2.6916625f, -1.7043833f)
    println(actual.toList())
    check(actual.indices.all { abs(actual[it] - expected[it]) < .0001f })
    FuxiEngine.prepare {
        val mapped = File(raw, "fuxi_pinyin.fxd").inputStream().channel.use {
            it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())
        }
        FuxiEngine.Tables(File(raw, "fuxi_wubi86.tsv").readBytes(), mapped,
            File(raw, "fuxi_english.tsv").readBytes(), root.absolutePath, model)
    }
    for (code in listOf("nihao","wqvb","wqvbshurufa","yij","wqvbPythonxiedaima",
        "qjbfkcqriijsjpingguo","zhongguo","Python","wo","a","b","shijieshang","rengrancunzai")) {
        val a = FuxiEngine.lookup(code, Scheme.Mixed, false)
        val b = FuxiEngine.lookup(code, Scheme.Mixed, true)
        println("$code ${a.text} → ${b.text}")
    }
    check(FuxiEngine.lookup("wqvb", Scheme.Wubi, true).text == "你好")
    check(FuxiEngine.lookup("nihao", Scheme.Pinyin, true).text == "你好")
    check(FuxiEngine.lookup("Python", Scheme.English, true).text == "Python")
    check(FuxiEngine.lookup("wqvbshurufa", Scheme.Mixed, true).text == "你好输入法")
    check(FuxiEngine.lookup("wqvbPythonxiedaima", Scheme.Mixed, true).text == "你好Python写代码")
    check(FuxiEngine.lookup("rengrancunzai", Scheme.Mixed, true).text == "仍然存在")
    check(FuxiEngine.lookup("Python", Scheme.English, false, 7, 1).text == "PYTHON")
    check(FuxiEngine.lookup("nihao", Scheme.Mixed, false, 2).text == "你好")
    check(FuxiEngine.lookup("nihao", Scheme.Mixed, false, 1).words.none { it.scheme == "pinyin" })
    val all = FuxiLayout.rows.flatten().associateBy { it.main }
    System.getenv("CHECKPOINT")?.let { path ->
        val imported = File(path).inputStream().use { Checkpoint.convert(it) }
        val model2 = Student(imported)
        val inputs = listOf(
            PathScore("你好Python", 1.45f, 2, 0, 1, 1),
            PathScore("你号Python", -2.34f, 3, 0, 1, 0),
            PathScore("你好𠮷", -.5f, 2, 0, 0, 1)
        )
        val cpu = model2.score(inputs)
        check(expected.indices.all { abs(cpu[it]-expected[it])<.0001f })
        if(System.getenv("GPU_TEST")=="1") {
            val gpu = model2.score(inputs,true)
            println("GPU ${Student.lastGpu} "+gpu.toList())
            check(Student.lastGpu==true && expected.indices.all { abs(gpu[it]-cpu[it])<.0001f })
            FuxiEngine.release()
            FuxiEngine.model("builtin") { model }
        }
    }
    for (i in "qwertyuiop".indices) {
        val key = all.getValue("qwertyuiop"[i].toString())
        check(key.swipe(0f, -14f, 1f) == "1234567890"[i].toString())
        check(key.swipe(1f, 14f, 1f) == "!@#$%^&*()"[i].toString())
        check(key.swipe(1f, 12f, 1f).isEmpty())
        check(key.swipe(25f, 14f, 1f).isEmpty())
    }
    for (letter in 'a'..'z') check(all.getValue(letter.toString()).more.isNotEmpty())
    check(all.getValue("c").swipe(0f, 36f, 2f) == "Copy")
    check(all.getValue("123").swipe(2f, -36f, 2f) == "Tab")
    val directions = mutableListOf<Direction>()
    val drag = CursorDrag(10f)
    drag.move(8f, 3f, directions::add)
    check(!drag.moved)
    for ((x,y) in listOf(22 to 0, 20 to 11, 8 to 11, 8 to 0))
        drag.move(x.toFloat(), y.toFloat(), directions::add)
    check(drag.moved && directions == listOf(Direction.Right, Direction.Right, Direction.Down,
        Direction.Left, Direction.Up))
    check(FuxiLayout.rows.map { it.size } == listOf(10, 9, 9, 5))
    val data = java.io.ByteArrayOutputStream()
    for (i in 0..1) {
        val r = File(args.first(),"custom$i")
        val source = File(r,"source").apply { mkdirs() }
        File(r,"user").mkdirs()
        val pack = SchemeFiles(source)
        if (i==0) pack.add("test.tsv","fx\t伏羲鹅\nabc\t甲乙丙\n".byteInputStream())
        else pack.add("test.zip",data.toByteArray().inputStream())
        val id = pack.prepare().keys.single()
        NativeRime.run(r.path,id,"",true)
        val result = NativeRime.lookup(r.path,id,"fx")
        println("Rime $i → "+result.text)
        check(result.text == "伏羲鹅")
        if (i==0) pack.export(data)
        check(FuxiEngine.lookup("wqvb",Scheme.Mixed,true).text=="你好")
    }
    check(runCatching { SchemeFiles(root).add("../escape.yaml","".byteInputStream()) }.isFailure)
    NativeRime.run("","","",false)
    println("OK")
}
