package org.fcitx.fcitx5.android.input.fuxi

import java.io.File
import java.nio.channels.FileChannel
import kotlinx.coroutines.runBlocking
import kotlin.math.abs

fun main() = runBlocking {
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
            File(raw, "fuxi_english.tsv").readBytes(), model)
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
    val all = FuxiLayout.rows.flatten().associateBy { it.main }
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
    println("OK")
}
