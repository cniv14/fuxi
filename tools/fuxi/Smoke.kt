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
        val natural = File(raw, "fuxi_natural.fxd").inputStream().channel.use {
            it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())
        }
        FuxiEngine.Tables(File(raw, "fuxi_wubi86.tsv").readBytes(), mapped, natural,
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
    for (code in listOf("nihk","vsgo","uurufa","vswf","pnyn","uijx")) {
        println("自然码 $code → "+FuxiEngine.lookup(code,Scheme.Natural,true).text)
    }
    check(FuxiEngine.lookup("nihk",Scheme.Natural,true).text=="你好")
    check(FuxiEngine.lookup("vsgo",Scheme.Natural,true).text=="中国")
    check(FuxiEngine.lookup("uijx",Scheme.Natural,true).text=="世界")
    check(FuxiEngine.lookup("uurufa",Scheme.Natural,true).text=="输入法")
    check(FuxiEngine.lookup("vswf",Scheme.Natural,true).text=="中文")
    check(FuxiEngine.lookup("nihk",Scheme.Mixed,true,9).words.any { it.scheme=="natural" && it.text=="你好" })
    check(FuxiEngine.lookup("nihk",Scheme.Mixed,true,8).text=="你好")
    check(FuxiEngine.lookup("nihk",Scheme.Mixed,true,7).words.none { it.scheme=="natural" })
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
        if (i==0) pack.add("test.tsv","fx\t伏羲输入法\nabc\t甲乙丙\n".byteInputStream())
        else pack.add("test.zip",data.toByteArray().inputStream())
        val id = pack.prepare().keys.single()
        NativeRime.run(r.path,id,"",true)
        val result = NativeRime.lookup(r.path,id,"fx")
        println("Rime $i → "+result.text)
        check(result.text == "伏羲输入法")
        if (i==0) pack.export(data)
        check(FuxiEngine.lookup("wqvb",Scheme.Mixed,true).text=="你好")
    }
    check(runCatching { SchemeFiles(root).add("../escape.yaml","".byteInputStream()) }.isFailure)
    check(punctuation(",",true)=="，" && punctuation("。",false)==".")
    val example=listOf(Segment("世","an","wubi86"),Segment("界","lw","wubi86"),
        Segment("你","ni","pinyin"),Segment("好","hao","pinyin"),
        Segment("中","vs","natural"),Segment("国","go","natural"))
    val spans=phraseSpans(example)
    println("分段自造词 "+spans.map { it.segment })
    check(spans.map { it.segment.text }==listOf("世界","你好","中国"))
    check(spans.map { it.segment.scheme }==listOf("wubi86","pinyin","natural"))
    check(phraseSpans(example,4).single().segment.text=="中国")
    val learned=spans.map { Learned(it.segment,2,true) }+
        Learned(Segment("旧混合词","anlwnihaovsgo","pinyin"),18,true)
    check(personalize("anlwnihaovsgo",Choices(example,emptyList()),learned,spans)
        .sentence==spans.map { it.segment })
    for (barrier in listOf(Segment("A","a","english"),Segment("!","!","literal"),
        Segment("a","a","raw"),Segment("。","o","pinyin"),Segment("。","o","wubi86"))) {
        check(phraseSpans(listOf(example[0],barrier,example[1])).isEmpty())
    }
    check(phraseSpans(listOf(example[2].copy(scheme="one/test"),example[3].copy(scheme="two/test"))).isEmpty())
    check(phraseSpans(listOf(example[2].copy(scheme="one/test"),example[3].copy(scheme="one/test"))).single().segment.text=="你好")
    check(phraseSpans(List(6) { example[2] }).maxOf { it.end-it.start }==4)
    check(punctuation("?",true)=="？" && punctuation("？",false)=="?")
    check(wideText("a2!你")=="ａ２!你")
    val packDir=File(args.first(),"multiple")
    val source=File(packDir,"source").apply { mkdirs() }
    File(packDir,"user").mkdirs()
    val bundle=java.io.ByteArrayOutputStream()
    java.util.zip.ZipOutputStream(bundle).use { zip ->
        fun entry(name:String,text:String) {
            zip.putNextEntry(java.util.zip.ZipEntry("repo-main/"+name))
            zip.write(text.encodeToByteArray())
            zip.closeEntry()
        }
        entry("README.txt","Test nested autodiscovery")
        for((id,name) in listOf("first" to "甲方案","second" to "乙方案")) {
            entry("$id/pkg.schema.yaml","""
                schema:
                  schema_id: $id
                  name: "$name"
                  version: "1"
                engine:
                  processors: [speller, selector, express_editor]
                  segmentors: [abc_segmentor, fallback_segmentor]
                  translators: [table_translator]
                speller:
                  alphabet: "abcdefghijklmnopqrstuvwxyz"
                translator:
                  dictionary: $id
                  enable_user_dict: false
            """.trimIndent())
            entry("$id/$id.dict.yaml","---\nname: $id\nversion: '1'\nsort: original\ncolumns: [text, code]\n...\n$name\tfx\n${name}词\tfx\n")
        }
    }
    val multi=SchemeFiles(source)
    multi.add("bundle.zip",bundle.toByteArray().inputStream())
    val detected=multi.prepare()
    check(detected==mapOf("first" to "甲方案","second" to "乙方案"))
    val groups=detected.map { (id,name) ->
        NativeRime.run(packDir.path,id,"",true)
        NativeRime.lookup(packDir.path,id,"fx").also { check(it.words.any { item -> item.text==name }) }
    }
    val combined=FuxiEngine.rankSources("fx",groups,true,false)
    check(combined.words.map { it.scheme }.toSet()==detected.keys)
    check(FuxiEngine.rankSources("fx",groups,false,false)==mergeChoices("fx",groups))
    val before=Segment("你好","nihk","natural")
    val parts=listOf(before,combined.sentence.first())
    val last=FuxiEngine.focusWords(parts,1,combined.words,true,false)
    val first=FuxiEngine.focusWords(parts,0,FuxiEngine.lookup("nihk",Scheme.Natural,true).words,true,false)
    check(last.any { it.text=="甲方案" } && last.any { it.text=="乙方案" })
    check(first.any { it==before } && first.none { it.code=="fx" })
    val swap=before.copy(text="你号")
    val middle=revise(parts,"nihkfx",0,swap)!!
    check(middle.confirmed==listOf(swap) && middle.keep==parts.takeLast(1) && middle.pending=="fx")
    val done=revise(middle.confirmed+middle.keep,"nihkfx",1,last.last())!!
    check(done.pending.isEmpty() && done.confirmed==listOf(swap,last.last()))
    check(revise(parts,"nihkfx",0,Segment("你","ni","natural"))?.pending=="hkfx")
    check(revise(parts,"nihkfx",0,last.first())==null)
    println("ZIP + Student + focus: $detected / ${last.map { it.text }}")
    NativeRime.run("","","",false)
    println("OK")
}
