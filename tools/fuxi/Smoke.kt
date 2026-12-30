package cn.fuxi.input.fuxi

import java.io.File
import java.nio.channels.FileChannel
import kotlinx.coroutines.runBlocking
import kotlin.math.abs

private fun deferredKeys(){
    val queue=DeferredInput()
    val output=mutableListOf<Int>()
    var busy=true
    var attempts=0
    fun key(i:Int){
        attempts++
        if(busy || queue.isNotEmpty()){ queue.add { key(i) };return }
        output.add(i)
        busy=true
    }
    repeat(256){ i -> queue.add { key(i) } }
    repeat(256){
        busy=false
        queue.resumeNative { busy }
        check(busy && output.size==it+1)
    }
    check(attempts==256 && output==(0..255).toList())
    queue.add {
        key(256)
        queue.add { key(258) }
        queue.addFirst { key(257) }
    }
    queue.add { key(259) }
    repeat(4){ busy=false;queue.resumeNative { busy } }
    check(output.takeLast(4)==listOf(256,257,258,259))
    queue.add { queue.add { error("stale continuation") };queue.clear() }
    queue.add { error("stale physical key") }
    queue.resumeNative { false }
    check(!queue.isNotEmpty())
    queue.add { output.add(260) }
    val batch=queue.takeBatch()
    check(!queue.isNotEmpty())
    batch.single().invoke()
    check(output.last()==260)
}

private fun backgrounds() {
    fun spec(json:String)=FeedbackSpec.parse(org.json.JSONObject(json))
    val defaults=spec(File("app/src/main/assets/defaultpack/pack.json").readText())
    check(spec("{}").inherit(defaults)==defaults)
    val muted=spec("""{"feedback":{"version":1,"taps":[]}}""").inherit(defaults)
    check(muted.taps!!.isEmpty() && muted.motions==defaults.motions)
    for(extra in listOf("""{"version":2,"taps":[]}""","""{"version":1,"network":true}""","""{"version":1,"motions":false}""",
        """{"version":1,"taps":[{"name":"x","ms":41,"strength":1}]}""",
        """{"version":1,"taps":[],"src":"pack.json"}"""))check(runCatching { spec("""{"feedback":$extra}""") }.isFailure)
    for((index,recipe) in defaults.motions!!.withIndex()){
        val mode=index+1
        val frames=(0..360).map { recipe.pulse(it/360f) }
        check(frames.first()==0f && frames.last()==0f && frames.all { abs(it)<=1.2f })
        if(mode<=1)check(frames.all { it==0f })
        else check(frames.max()>0.4f && frames.min()<0f)
    }
    val feedback=VisualPress()
    check(!feedback.accept(false,0))
    check(feedback.accept(true,0) && feedback.accept(false,1))
    check(!feedback.accept(true,74) && !feedback.accept(false,75))
    check(feedback.accept(true,75))
    feedback.reset() // hidden or authorization withdrawn while held
    check(!feedback.accept(false,200))
    check(feedback.accept(true,201) && !feedback.accept(true,301))
    check(feedback.accept(false,302) && !feedback.accept(false,303))

    val water=WaterVolume()
    water.impulse(0,0)
    repeat(40){water.step()}
    check(abs(water.sample(10,6))>0f)
    repeat(170){water.step()}
    check(water.left==0 && water.sample(0,0)==0f)
    fun texture(format:Int,data:ByteArray,packed:Boolean=false):ByteArray {
        val b=java.nio.ByteBuffer.allocate(256).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("TEXV0005\u0000TEXI0001\u0000".toByteArray())
        listOf(format,0,4,4,4,4,0).forEach { b.putInt(it) }
        b.put("TEXB0002\u0000".toByteArray())
        listOf(1,1,4,4,if(packed) 1 else 0,8,data.size).forEach { b.putInt(it) }
        b.put(data)
        return b.array().copyOf(b.position())
    }
    val red=byteArrayOf(0,-8,0,0,0,0,0,0)
    for(tex in listOf(texture(4,red),texture(4,byteArrayOf(-128)+red,true),
        texture(5,ByteArray(8){ -1 }+red),texture(6,ByteArray(8){ -1 }+red),
        texture(0,ByteArray(64){ if(it%4==0 || it%4==3) -1 else 0 }))) {
        check(SceneTexture.decode(tex).colors!!.all { it==0xffff0000.toInt() })
        check(runCatching { SceneTexture.decode(tex.copyOf(tex.size-1)) }.isFailure)
    }
    for((id,v,e) in listOf(Triple("solid6",8,12),Triple("solid4",5,10),Triple("solid8",24,96),Triple("solid12",600,1200),Triple("solid20",120,720),Triple("cube4",16,32))){
        val shape=SolidMesh(id)
        check(shape.vertices.size==v && shape.edges.size==e)
        val degree=IntArray(v)
        for((i,j) in shape.edges){ degree[i]++;degree[j]++ }
        check(degree.all { it==2*e/v })
        check(shape.vertices.all { a -> abs(a.sumOf { it*it }-1)<1e-8 })
        shape.project(0.0,720f)
        val initial=shape.lines.clone()
        repeat(64){ frame ->
            shape.project(frame*.37,720f)
            check(shape.lines.size==4*e && shape.lines.all { it.isFinite() && abs(it)<720f })
        }
        check(!shape.lines.contentEquals(initial))
        check(SolidMesh(id).projected!==shape.projected)
    }
    val dir=java.nio.file.Files.createTempDirectory("scene").toFile()
    try {
        val data=linkedMapOf(
            "scene.json" to """{"objects":[{"image":"models/a.json","origin":"960 540 0","size":"1920 1080"}]}""",
            "models/a.json" to """{"material":"materials/a.json"}""",
            "materials/a.json" to """{"passes":[{"textures":["a"]}]}""",
            "materials/a.png" to "pixels"
        )
        val file=File(dir,"scene.pkg")
        val b=java.nio.ByteBuffer.allocate(4096).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun string(v:String) { b.putInt(v.length); b.put(v.toByteArray()) }
        string("PKGV0001")
        b.putInt(data.size)
        var offset=0
        for((key,v) in data) { string(key); b.putInt(offset); b.putInt(v.length); offset+=v.length }
        data.values.forEach { b.put(it.toByteArray()) }
        file.writeBytes(b.array().copyOf(b.position()))
        val zip=File(dir,"pack.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(java.util.zip.ZipEntry("wall/scene.pkg"))
            it.write(file.readBytes())
        }
        for(input in listOf(file,zip)) {
            val layer=ScenePack(dir).read(input).single()
            check(layer.image.readText()=="pixels" && layer.x==.5f && layer.y==.5f && layer.w==1f)
        }
        file.writeBytes(file.readBytes().dropLast(2).toByteArray())
        check(runCatching { ScenePack(dir).read(file) }.isFailure)
    } finally { dir.deleteRecursively() }
}

private fun checkStudent(model:ByteArray):FloatArray {
    // A replacement can have the same filename, size and timestamp.
    val importedFile=File.createTempFile("rank-test",".bin")
    try {
        var reads=0
        var selected=importedFile.name
        fun loadRank()=FuxiEngine.model(importedFile.name) { reads++; importedFile.readBytes() }
        importedFile.writeBytes(model)
        loadRank()
        ModelFiles.predictors.changed()
        loadRank()
        check(reads==1)
        check(ModelFiles.ranking.remove(importedFile) { selected="builtin" })
        check(selected=="builtin")
        val revision=ModelFiles.ranking.revision
        check(!ModelFiles.ranking.remove(importedFile) { error("reset on failed delete") })
        check(ModelFiles.ranking.revision===revision)
        importedFile.writeBytes(model)
        loadRank()
        loadRank()
        check(reads==2)
        FuxiEngine.model("builtin") { model }
    } finally { importedFile.delete() }
    val actual = Student(model).score(listOf(
        PathScore("你好Python", 1.45f, 2, 0, 1, 1),
        PathScore("你号Python", -2.34f, 3, 0, 1, 0),
        PathScore("你好𠮷", -.5f, 2, 0, 0, 1)
    ))
    // Original student.py, run-20261214-133100-943615.
    val expected = floatArrayOf(1.6308873f, -2.6916625f, -1.7043833f)
    println(actual.toList())
    check(actual.indices.all { abs(actual[it] - expected[it]) < .0001f })
    return expected
}

fun main(args: Array<String>) = runBlocking {
    deferredKeys()
    backgrounds()
    check(cloudMenuAvailable(0,-1,false))
    check(!cloudMenuAvailable(0,0,false) && !cloudMenuAvailable(0,2,false))
    check(!cloudMenuAvailable(1,-1,false) && !cloudMenuAvailable(0,-1,true))
    check(canMoveHighlight(0,2,3,false) && canMoveHighlight(2,0,3,false))
    check(!canMoveHighlight(0,2,3,true) && !canMoveHighlight(-1,0,3,false))
    check(!canMoveHighlight(2,3,3,false) && !canMoveHighlight(0,0,3,false))
    check(runCatching { SchemeZip.validate(byteArrayOf(80,75,3,4)) }.isFailure)
    check(CloudProtocol.syncUser(" ｕｓｅｒ\u200b ")=="user")
    check(CloudProtocol.syncRoot("１９２。０。２。４１：８７８８/v1/account/")=="https://192.0.2.41:8788")
    check(CloudProtocol.syncRoot("sync.example.org/v1")=="https://sync.example.org")
    check(ClipKinds.code("【伏羲】验证码为 004267，2 分钟内有效")=="004267")
    check(ClipKinds.code("593023 is your verification code")=="593023")
    check(ClipKinds.code("验证码 1234567890")==null)
    check(ClipKinds.code("x".repeat(503)+"验证码1234567890")==null)
    check(ClipKinds.code("x".repeat(503)+"验证码123456。")=="123456")
    check("a😀b".clipPrefix(2)=="a" && "a😀b".clipPrefix(3)=="a😀")
    check(ClipKinds.kind("https://example.com")==2 && ClipKinds.kind("alice@example.org")==3)
    check(ClipKinds.kind("13812345678")==4 && ClipKinds.kind("文字")==5)
    check(Bindings.spoken("⌫","⌫")=="退格" && Bindings.spoken("↵","↵")=="回车")
    check(Bindings.spoken(" ","EN")=="空格，EN" && Bindings.spoken("a","A")=="A")
    check(FuxiLayout.rows[2].first().swipe(0f,24f,1f)=="Voice")
    check(FuxiLayout.rows[2].last().swipe(0f,24f,1f)=="Polish")
    val wav=SpeechProtocol.wav(ByteArray(32000))
    check(wav.size==32044 && wav.decodeToString(0,4)=="RIFF" && wav.decodeToString(8,12)=="WAVE")
    val form=SpeechProtocol.form(wav,"test").decodeToString()
    check("name=\"file\"" in form && form.endsWith("--test--\r\n"))
    check(SpeechProtocol.parse(1,org.json.JSONObject("""{"text":"语音"}"""))=="语音")
    check(SpeechProtocol.parse(2,org.json.JSONObject("""{"choices":[{"message":{"content":"你好"}}]}"""))=="你好")
    check(SpeechProtocol.parse(3,org.json.JSONObject("""{"result":{"text":"语音"}}"""))=="语音")
    check("input_audio" in SpeechProtocol.request(2,"YWJj","qwen3-asr-flash").toString())
    check(SpeechProtocol.request(3,"YWJj","").getJSONObject("audio").getString("data")=="YWJj")
    println("OTP extraction, categories, swipe bindings, WAV and three ASR protocols OK")
    val rootAddress="https://192.0.2.41:8788"
    check(CloudProtocol.syncRoot(rootAddress+"\u200b")==rootAddress)
    check(CloudProtocol.syncRoot(" ＨＴＴＰＳ：／／１９２。０。２。４１：８７８８／\ufeff")==rootAddress)
    check(CloudProtocol.syncRoot("HTTPS://EXAMPLE.com:443/")=="https://example.com")
    check(CloudProtocol.syncRoot("https://[2001:db8::7]:8788/")=="https://[2001:db8::7]:8788")
    for(bad in listOf("http://example.com","https://192.0.＊＊.41:8788",rootAddress+"/path",rootAddress+"0",
        "https://example.com:0","https://example.com:","https://user@host","https://example.com?x=1","https://127.1"))
        check(runCatching { CloudProtocol.syncRoot(bad) }.isFailure)
    println("Private sync HTTPS, IPv4, IPv6, ports, pasted invisible characters and invalid roots OK")
    run {
        val tree=File(args.first(),"portable").apply { mkdirs() }
        val source=File(tree,"source").apply { mkdirs() }
        val restore=File(tree,"restore").apply { mkdirs() }
        val zip=File(tree,"first.zip")
        val reopened=File(tree,"second.zip")
        val packetFile=File(tree,"backup.fxb")
        val sample="模型与词库".repeat(2000)
        BackupArchive.records.filterNot { it=="clipboard" }.forEach { File(source,it).writeText(sample) }
        File(source,"rime/test/source").mkdirs()
        File(source,"rime/test/source/test.schema.yaml").writeText("schema: test")
        File(source,"models").mkdir()
        val modelBytes=java.util.Random(44).let { rng -> ByteArray(600000).also { rng.nextBytes(it) } }
        File(source,"models/test").writeBytes(modelBytes)
        val media="skin_media/0123456789abcdef0123456789abcdef"
        val bytes=byteArrayOf(0,1,-1,42)
        File(source,"sync_local").writeText("never export")
        File(source,"config.json").writeText("{}")
        val predictor="predictors/custom.bin"
        // Smallest valid FXT1 vocabulary, ten positions and two zero-weight attention blocks.
        val vocab="伏羲输入法测"
        val d=64
        val block=8*d*d+11*d
        val floats=(vocab.length+10)*d+2*block+(d+1)*vocab.length
        val fxt1=java.nio.ByteBuffer.allocate(8+2*vocab.length+4*floats)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("FXT1".toByteArray());putInt(vocab.length)
                vocab.forEach { putChar(it) }
            }.array()
        val fxt2=File("app/src/main/res/raw/fuxi_next.bin").readBytes()
        fun install(stage:File,target:File):List<String> {
            val old=File(stage,"old").apply { check(mkdir()) }
            val moved=mutableListOf<String>()
            BackupArchive.installFolders(target,stage,old,moved)
            return moved
        }
        // Legacy archives contain no predictor entries, even when the destination has a model.
        for(hasMedia in listOf(false,true)) {
            if(hasMedia) File(source,media).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
            for(isConfig in listOf(false,true)) {
                val legacy=File(tree,"legacy-$isConfig-$hasMedia.zip")
                val records=File(tree,"records-$isConfig-$hasMedia").apply { mkdir() }
                for(name in listOf("settings","presets","profile",if(isConfig)"config.json" else "clipboard"))
                    File(records,name).writeText(sample)
                BackupArchive.pack(source,records,legacy,isConfig)
                val stage=File(tree,"legacy-stage-$isConfig-$hasMedia").apply { mkdir() }
                BackupArchive.unpack(legacy,stage,isConfig)
                val target=File(tree,"existing-$isConfig-$hasMedia")
                val local=File(target,predictor).apply { parentFile!!.mkdirs(); writeBytes(fxt1) }
                val skin=File(target,media).apply { parentFile!!.mkdirs(); writeBytes(modelBytes) }
                val moved=install(stage,target)
                check("predictors" !in moved && ("skin_media" in moved)==hasMedia)
                check(skin.readBytes().contentEquals(if(hasMedia) bytes else modelBytes))
                check(local.readBytes().contentEquals(fxt1))
                check(File(target,"models/test").readBytes().contentEquals(modelBytes))
            }
        }
        File(source,predictor).apply { parentFile!!.mkdirs(); writeBytes(fxt1) }
        File(source,"predictors/second.bin").writeBytes(fxt2)
        val stored=File(tree,"stored.zip")
        java.util.zip.ZipOutputStream(stored.outputStream()).use { output ->
            for(name in listOf("settings","presets","profile","config.json")) {
                val payload="{}".toByteArray()
                output.putNextEntry(java.util.zip.ZipEntry(name).apply {
                    method=java.util.zip.ZipEntry.STORED
                    size=payload.size.toLong()
                    crc=java.util.zip.CRC32().apply { update(payload) }.value
                })
                output.write(payload)
                output.closeEntry()
            }
        }
        BackupArchive.unpack(stored,File(tree,"stored-ok"),true)
        val damaged=stored.readBytes()
        val zipHeader=java.nio.ByteBuffer.wrap(damaged).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val offset=30+zipHeader.getShort(26).toInt()+zipHeader.getShort(28).toInt()
        check(damaged[offset]=='{'.code.toByte())
        damaged[offset]='['.code.toByte()
        stored.writeBytes(damaged)
        check(runCatching { BackupArchive.unpack(stored,File(tree,"stored-bad"),true) }.isFailure)
        val config=File(tree,"config.zip")
        val dest=File(tree,"config").apply { mkdir() }
        val metadata=File(source,"config.json")
        java.io.RandomAccessFile(metadata,"rw").use { file ->
            file.setLength(16777216L)
            BackupArchive.checkMetadata(source)
            file.setLength(16777217L)
            check(runCatching { BackupArchive.checkMetadata(source) }.isFailure)
            file.setLength(2L)
        }
        BackupArchive.pack(source,source,config,true)
        BackupArchive.unpack(config,dest,true)
        check(File(dest,media).readBytes().contentEquals(bytes))
        check(!File(dest,"clipboard").exists() && !File(dest,"sync_local").exists())
        check(File(dest,"settings").readText()==sample && File(dest,"models/test").length()==600000L)
        check(runCatching { BackupArchive.unpack(config,File(tree,"bad")) }.isFailure)
        File(source,"clipboard").writeText(sample)
        val invalidName=File(source,"models/bad\\name")
        invalidName.writeText("invalid")
        check(runCatching { BackupArchive.pack(source,source,zip) }.isFailure)
        check(invalidName.delete())
        BackupArchive.pack(source,source,zip)
        val salt=BackupArchive.salt()
        val password="测试备份密码1234"
        val derived=BackupArchive.key(password,salt)
        packetFile.outputStream().use { BackupArchive.seal(zip,it,salt,derived) }
        fun unpackPacket(data:ByteArray,pass:String=password)=BackupArchive.open(data.inputStream(),reopened,pass)
        val sealed=packetFile.readBytes()
        check(runCatching { unpackPacket(sealed,"bad-pass") }.isFailure)
        check(runCatching { unpackPacket(sealed.copyOf(sealed.size-32)) }.isFailure)
        check(runCatching { unpackPacket(sealed.clone().apply { this[400000]=(this[400000]+1).toByte() }) }.isFailure)
        check(unpackPacket(sealed).second.contentEquals(derived))
        BackupArchive.unpack(reopened,restore)
        check(File(restore,media).readBytes().contentEquals(bytes))
        check(File(restore,"profile").readText()==sample && !File(restore,"sync_local").exists())
        check(File(restore,"models/test").readBytes().contentEquals(modelBytes))
        check(File(restore,"rime/test/source/test.schema.yaml").readText()=="schema: test")
        for(stage in listOf(dest,restore)){
            val clean=File(tree,"clean-"+stage.name).apply { check(mkdir()) }
            val moved=install(stage,clean)
            check("predictors" in moved && "skin_media" in moved)
            check(File(clean,media).readBytes().contentEquals(bytes))
            for((path,expected) in listOf(predictor to fxt1,"predictors/second.bin" to fxt2)) {
                val actual=File(clean,path).readBytes()
                check(actual.contentEquals(expected))
                NextTransformer(actual)
            }
        }
        println("Predictor files restored from config and encrypted backup, legacy restores preserve local files OK")
        println("Portable archive, multi-block restore, wrong password, truncation, integrity and exclusions OK")
    }
    val packet=("00".repeat(12)+"cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919")
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    val zeroKey=javax.crypto.spec.SecretKeySpec(ByteArray(32),"AES")
    check(ClipKey.check(ClipKey.derive("  ClipKey unit test 你好🎨  ","test"))=="970F7416")
    check(runCatching { ClipKey.derive("short","test") }.isFailure)
    check(SyncCipher.crypt(zeroKey,packet,false).contentEquals(ByteArray(16)))
    val sampleText="伏羲 · 🐧".toByteArray()
    val encrypted=SyncCipher.crypt(zeroKey,sampleText,true)
    check(!encrypted.contentEquals(SyncCipher.crypt(zeroKey,sampleText,true)))
    check(SyncCipher.crypt(zeroKey,encrypted,false).contentEquals(sampleText))
    encrypted[15]=(encrypted[15]+1).toByte()
    check(runCatching { SyncCipher.crypt(zeroKey,encrypted,false) }.isFailure)
    println("Clipboard AES-GCM interop vector, nonce rotation and integrity OK")
    check(CodeDraft("nihao",2).erase().insert("i").move(10)==CodeDraft("nihao",5))
    val en=englishChoices("Fu",listOf("FuXi","FuXi","符"),listOf("future","other"),Priorities(emptyMap()))
    check(en.words.map { it.text }==listOf("Fu","FuXi","Future") && en.words.all { it.scheme=="english" })
    val rankedEnglish=listOf("FuXi","fun","future","out","FUTURE","fuzzy","Other")
    val prefixesEnglish=EnglishPrefixes(rankedEnglish)
    for(code in listOf("F","fu","FU","FuT","zz","ou")) {
        fun complete(words:List<String>)=englishChoices(code,listOf("FuXi"),words,Priorities(emptyMap()))
        check(complete(prefixesEnglish.candidates(code))==complete(rankedEnglish))
    }
    val history=SettingsHistory(-1)
    history.open(3,840)
    history.open(5,153)
    val restored=SettingsHistory(-1,history.save(420))
    check(restored.page==5 && restored.offset==420)
    check(restored.back() && restored.page==3 && restored.offset==153)
    check(restored.back() && restored.page==-1 && restored.offset==840)
    check(!restored.back())
    history.open(-1,62)
    check(history.offset==840)
    history.open(8,387)
    history.open(9,21)
    history.open(10,20)
    check(history.back() && history.page==-1 && history.offset==387)
    val shortcut=SettingsHistory(15)
    shortcut.open(15,19)
    check(shortcut.offset==19 && shortcut.back() && shortcut.page==-1)
    println("Settings history OK")
    val root = File(args.first(), "builtin")
    File("app/src/main/assets/builtin").copyRecursively(File(root,"source"))
    File(root,"user").mkdirs()
    val raw = File("app/src/main/res/raw")
    for(rows in listOf(FuxiLayout.rows,FuxiLayout.nine)) {
        val keys=rows.flatten()
        check(keys.single { it.main=="，" }.lowerAction=="language")
        check(keys.single { it.main=="。" }.lowerAction==".")
        check(keys.single { it.main==" " }.holdAction=="Voice")
    }
    check(unicodeScalar("4F60")=="你" && unicodeScalar("1f600")=="😀")
    check(listOf("","D800","DFFF","110000","-1","xyz").all { unicodeScalar(it)==null })
    check(unicodeScalar("10ffff")?.length==2)
    val spelling=SpellPath(60)
    spelling.start(0,"n")
    check(!spelling.move(1,"k",10) && !spelling.move(2,"i",20))
    check(spelling.move(2,"i",80) && !spelling.move(2,"i",180))
    check(spelling.move(3,"h",200,true) && spelling.code=="nih")
    check(FuxiLayout.rows.last().first().down=="Unicode" && FuxiLayout.nine.last().first().down=="Unicode")
    val reverseWubi=ReverseCodes(File(raw,"fuxi_wubi86.tsv").readText())
    check(reverseWubi.find("你")=="wqiy" && reverseWubi.find("你好")=="wqvb" && reverseWubi.find("好")=="vbg")
    fun index(name:String)=java.nio.ByteBuffer.wrap(File(raw,"fuxi_$name.fxd").readBytes())
    val phonetics=index("pinyin")
    check(ReverseCodes("",phonetics).find("你好")?.replace(" ","")=="nihao")
    check(ReverseCodes("",phonetics,index("natural")).find("你好")=="nihk")
    val model = File(raw, "fuxi_student.bin").readBytes()
    val expected = checkStudent(model)
    FuxiEngine.prepare {
        val mapped = File(raw, "fuxi_pinyin.fxd").inputStream().channel.use {
            it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())
        }
        val natural = File(raw, "fuxi_natural.fxd").inputStream().channel.use {
            it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())
        }
        FuxiEngine.Tables(File(raw, "fuxi_wubi86.tsv").readBytes()+File(raw,"extra_wubi.tsv").readBytes(), mapped, natural,
            File(raw, "fuxi_english.tsv").readBytes(), root.absolutePath, File(raw,"extra_pinyin.tsv").readBytes(),File(raw,"extra_natural.tsv").readBytes(),model)
    }
    run {
        val saved=CustomLayout.nine.copy(toolbar=listOf("settings"),wallpaper="scene:"+"a".repeat(32))
        val encoded=saved.encode()
        val doc=org.json.JSONObject(File("app/src/main/assets/defaultpack/pack.json").readText())
        val mixed=org.json.JSONObject("""{"layout":{"preset":"nine"},"pages":{"minimal26":{"preset":"qwerty"},"numbers":{"preset":"numbers"}}}""")
        val normalized=DefaultPages.normalize(mixed)
        check(!mixed.has("layout") && normalized.length()==3)
        check(DefaultPages.normalize(mixed).getJSONObject("numbers").getString("preset")=="numbers")
        val reloaded=DefaultPages.parse(org.json.JSONObject(mixed.toString()))
        check(reloaded["full"]==CustomLayout.nine.letters && reloaded["minimal26"]==CustomLayout.forInput("",true).letters)
        check(reloaded["numbers"]==CustomLayout.default.numbers)
        check(runCatching { DefaultPages.normalize(mixed.put("layout",org.json.JSONObject())) }.isFailure)
        val pages=DefaultPages.parse(doc)
        check(pages.keys==setOf("full","minimal9","minimal26","numbers"))
        for(minimal in listOf(false,true))for(nine in listOf(false,true))for(value in listOf("",encoded)){
            check(DefaultPages.resolve(pages,value,minimal,nine)==CustomLayout.forInput(value,minimal,nine))
        }
        val alternate=pages+("full" to DefaultPages.preset("full","nine"))
        check(DefaultPages.resolve(alternate,"",false,false).letters==CustomLayout.nine.letters)
        check(DefaultPages.resolve(alternate,encoded,false,false)==saved)
        check(runCatching { DefaultPages.preset("minimal9","qwerty") }.isFailure)
        val simple=DefaultPages.resolve(pages,encoded,true,false)
        val rows=simple.letters.rows.map { row -> row.keys.map { it.main } }
        check(rows.size==4 && rows.flatten().filter { it.length==1 && it[0] in 'a'..'z' }
            .joinToString("")=="qwertyuiopasdfghjklzxcvbnm")
        check(rows[2].first()=="⇧" && rows[2].last()=="⌫")
        check(rows.last()==listOf("123","符号","，"," ","。","language","↵"))
        val digits=simple.numbers.rows.flatMap { it.keys }.map { it.main }
        check(digits.containsAll((0..9).map { it.toString() }+listOf("ABC","⌫","↵","符号")))
        val nineKey=CustomLayout.forInput(encoded,true,true)
        check(nineKey.letters.rows.flatMap { it.keys }.map { it.main }.filter { it.startsWith("letters:") }==
            CustomLayout.nine.letters.rows.flatMap { it.keys }.map { it.main }.filter { it.startsWith("letters:") })
        check(nineKey.letters.rows.last().keys.any { it.main=="qwerty" })
        check(simple.letters.rows.first().keys.joinToString("") { it.hold }=="1234567890")
        check(simple.toolbar.containsAll(listOf("tools","Layouts","hide")))
        check(CustomLayout.forInput(encoded,false,true)==saved)
        for(full in listOf(CustomLayout.default,saved,CustomLayout.starter())) {
            val views=full.heatPages()
            check(views.take(4).map { it.keys }==listOf(full.letters,
                if(full.letters==CustomLayout.nine.letters) CustomLayout.default.letters else CustomLayout.nine.letters,
                full.numbers,full.edit))
            val light=views.takeLast(2)
            check(light.map { it.title }==listOf("极简 26 键","极简九宫格"))
            check(light.map { it.keys }==listOf(simple.letters,nineKey.letters))
            check(light.map { it.kind }==listOf(simple,nineKey).map { it.letters.usageKind(KeyboardPage.Letters) })
            check(views.map { it.kind }.distinct().size==6)
        }
        println("Minimal keyboard heatmaps match recorded layout IDs and preserve existing pages OK")
        for(page in listOf(simple.letters,simple.numbers,nineKey.letters)) {
            check(page.rows.flatMap { it.keys }.all { !it.hasWheel && it.up==it.hold && it.down.isEmpty() })
            check(page.slots(320,200).all { it.left>=0 && it.right<=320 && it.right-it.left>=32 })
        }
        check(CustomLayout.forInput(encoded,false)==saved)
        check(CustomLayout.forInput("",false)==CustomLayout.default)
    }
    val layoutKeys=CustomLayout.default.letters
    val nearby=layoutKeys.neighbours(layoutKeys.slots(1000,560))
    val fixes=nearSpellings("nihao".replace("h","j"),nearby)
    check("nihao" in fixes && fixes.all { it.zip("nijao").count { (a,b) -> a!=b }==1 })
    check(FuxiEngine.alternatives(fixes,Scheme.Pinyin.bit).any { it.code=="nihao" && it.text=="你好" })
    check(FuxiEngine.alternatives(fixes,Scheme.Wubi.bit).none { it.scheme=="pinyin" })
    val trace="helo".mapIndexed { i,c -> TraceKey(c,i*20f,if(i%2==0) 0f else 40f,i*100L) }
    check("hello" in glideSpellings(trace))
    check(FuxiEngine.alternatives(glideSpellings(trace),Scheme.English.bit).any { it.text=="hello" })
    val stroke=DrawStroke()
    for(direction in listOf(1,-1)) {
        stroke.clear()
        for(i in 0..60) {
            val a=direction*i*Math.PI/30
            stroke.add(120f+60f*Math.cos(a).toFloat(),84f+46f*Math.sin(a).toFloat())
        }
        check(stroke.bent() && stroke.recognize(66)==DrawGesture.Circle && stroke.recognize(110)==null)
        for(n in 3..4) {
            stroke.clear()
            for(i in 0..n*15) {
                val angle=direction*2*Math.PI/n
                val a=(i/15)*angle
                val t=i%15/15.0
                stroke.add((80+74*((1-t)*Math.cos(a)+t*Math.cos(a+angle))).toFloat(),
                    (80+74*((1-t)*Math.sin(a)+t*Math.sin(a+angle))).toFloat())
            }
            check(stroke.recognize(66)==if(n==3) DrawGesture.Triangle else DrawGesture.Box)
        }
    }
    stroke.clear()
    for(i in 0..30) stroke.add(i*6f,i*4f)
    check(!stroke.bent() && stroke.recognize(66)==null)
    val track=GlideTrack()
    val testCell=Slot(Position(0,0),0,0,40,60)
    fun point(c:Char,x:Int) = track.record(c,testCell,x.toFloat(),20f,x.toLong())
    point('a',20); point('s',41); point('a',39); point('s',60)
    check(!track.ready(80))
    point('d',81)
    check(track.ready(135) && !track.ready(210))
    val samples=track.finish()
    check(track.empty && samples.size==5)
    point('a',20); point('s',60); point('d',100)
    check(glideSpellings(track.finish()).first()=="ad")
    for(pattern in listOf("as","asdfgh","qwertyuiop")){
        repeat(100){ i -> point(pattern[i%pattern.length],i*40) }
        point('z',4000)
        point('z',4020)
        check(track.ready(135))
        val longPath=track.finish()
        check(longPath.size<=48 && longPath.first().key==pattern.first())
        check(longPath.last().key=='z' && longPath.last().end==4020L)
        check(longPath.zipWithNext().none { (a,b)->a.key==b.key })
        val variants=glideSpellings(longPath)
        check(variants.size in 1..128 && variants.distinct()==variants)
        check(variants.all { it.first()==pattern.first() && it.last()=='z' })
        check(track.empty && !track.ready(80))
    }
    val regular=(0..8).map { Segment("exact$it","ni","pinyin") }
    val alternative=Segment("你","ni","pinyin")
    val original=Choices(regular.take(1),regular)
    val amended=original.withSuggestions(regular,listOf(regular.last(),alternative,alternative))
    check(amended.words.take(5)==regular.take(5) && amended.alternatives==setOf(alternative))
    check(amended.words.filterNot { it in amended.alternatives }==regular && amended.sentence==original.sentence)
    check(amended.withSuggestions(regular,emptyList())==original)
    println("Glide and adjacent-key probes OK")
    for (code in listOf("nihao","wqvb","wqvbshurufa","yij","wqvbPythonxiedaima",
        "qjbfkcqriijsjpingguo","zhongguo","Python","wo","a","b","shijieshang","rengrancunzai")) {
        val a = FuxiEngine.lookup(code, Scheme.Mixed, false)
        val b = FuxiEngine.lookup(code, Scheme.Mixed, true)
        println("$code ${a.text} → ${b.text}")
    }
    check(FuxiEngine.lookup("qtdn",Scheme.Wubi,true).words.any { it.text=="键盘布局" })
    check(FuxiEngine.lookup("abeierqun",Scheme.Pinyin,false).words.any { it.text=="阿贝尔群" })
    check(FuxiEngine.lookup("aabidaer",Scheme.Natural,false).words.any { it.text=="阿比达尔" })
    check(FuxiEngine.lookup("aabidaer",Scheme.English,false).words.none { it.scheme=="natural" })
    replayPrefixes()
    val splitWords=listOf(Segment("你","ni","pinyin"),Segment("好","hao","pinyin"),Segment("吗","ma","pinyin"))
    val hello=Segment("你好","nihao","pinyin")
    val extended=revise(splitWords,"nihaoma",0,hello,"nihaoma".map { it.toString() })!!
    check(extended.confirmed==listOf(hello) && extended.pending=="ma" && extended.keep==splitWords.takeLast(1))
    check(revise(splitWords,"nihaoma",0,hello,listOf("n","i"))==null)
    val initial=Boundaries(emptySet(),emptySet())
    val joined=initial.reshape(splitWords,0,0,false,.5f)!!
    check(joined.joins==setOf(Join(0,5)))
    check(initial.reshape(splitWords,1,0,false,.5f)==null)
    check(initial.reshape(splitWords,0,2,false,.5f)?.joins==setOf(Join(2,7)))
    val cutAgain=joined.reshape(listOf(hello,splitWords.last()),0,0,true,.4f)!!
    check(cutAgain.cuts==setOf(2) && cutAgain.joins.isEmpty())
    check(Choices(splitWords.take(2),listOf(hello)).joined("nihao").sentence==listOf(hello))
    check(!Choices(splitWords,emptyList()).joined("nihaoma").sentence.first().canJoin())
    val paths=FuxiEngine.lookup("nihao",Scheme.Pinyin,true)
    check(paths.paths.map { it.last().code.length }.distinct().size>=2)
    check(paths.paths.all { it.joinToString("") { seg -> seg.code }=="nihao" })
    check(paths.menuWithPaths(listOf(hello)).any { it.scheme=="path" })
    val pathChoice=paths.menuWithPaths(listOf(hello)).first { it.scheme=="path" }
    check(Priorities(mapOf(pathChoice to 100)).apply(paths).text==pathChoice.text)
    check(nextPriority(100,WordAction.Raise)==100 && nextPriority(100,WordAction.Lower)==0)
    val secondChoice=hello.copy(text="你号")
    val options=Choices(listOf(hello),listOf(hello,secondChoice))
    check(Priorities(mapOf(hello to -1)).apply(options).text==secondChoice.text)
    check(Priorities(mapOf(secondChoice to 100)).apply(options).text==secondChoice.text)
    check(nextPriority(1,WordAction.Forget)==0 && nextPriority(3,WordAction.Lower)==2)
    run {
        val r=CandidateRank
        check(!r.enabled("local",true,true,100,48) && !r.enabled("auto",true,true,47,48))
        check(r.enabled("auto",true,true,48,48) && r.enabled("llm",true,true,0,48))
        check(!r.enabled("llm",false,true,100,48) && !r.enabled("llm",true,false,100,48))
        check(r.context("不可见\n"+"🌙".repeat(130))=="🌙".repeat(128))
        val words=listOf(Segment("苹果","secret","imported"),Segment("abc","xyz","raw"),Segment("晴朗","secret","imported"))
        val payload=r.request("test","天气",r.slots(words).map { words[it].text })
        check("secret" !in payload && "xyz" !in payload && "天气" in payload)
        check(r.endpoint("https://example.org/v1/chat/completions")=="https://example.org/v1/completions")
        check("messages" !in payload && org.json.JSONObject(payload).getBoolean("echo"))
        val ok="""{"choices":[
            {"index":1,"text":"天气晴朗","logprobs":{"tokens":["天气","晴","朗"],"token_logprobs":[null,-0.1,-0.5]}},
            {"index":0,"text":"天气苹果","logprobs":{"tokens":["天气","苹果"],"token_logprobs":[null,-0.4]}}]}"""
        val moved=checkNotNull(r.resolve(words,"天气",{true}){ok})
        check(moved[0]===words[2] && moved[1]===words[1] && moved[2]===words[0])
        val baseMenu=Choices(listOf(words.first()),words)
        val remote=Segment("云端","code","cloud")
        val augmented=baseMenu.copy(words=listOf(words[0],remote,words[1],words[2]))
        val merged=listOf(words[2],remote,words[1],words[0])
        RankedMenu(baseMenu).apply { rank(listOf(moved[0],moved[2]));check(cloud(augmented).words==merged) }
        RankedMenu(baseMenu).apply { cloud(augmented);check(rank(listOf(moved[0],moved[2])).words==merged) }
        val other=listOf(Segment("短","s","imported"),Segment("长","secretZ","imported"),
            Segment("异","secret","pinyin"),Segment("错","secret","imported"))
        val mixed=baseMenu.copy(words=listOf(words[0])+other+words[2],alternatives=setOf(other.last()))
        val protected=RankedMenu(mixed).rank(listOf(words[2],words[0]))
        check(protected.words==listOf(words[2])+other+words[0] && protected.sentence===mixed.sentence)
        for(bad in listOf(ok.replace("index\":1","index\":0"),ok.replace("晴朗","晴空"),
            ok.replace("-0.5","0.1"),ok.replace("天气\",\"晴","天气晴\",\""), "{}"))
            check(r.resolve(words,"天气",{true}){bad}==null)
        val dist="""{"choices":[{"logprobs":{"tokens":["晴","朗"],"token_logprobs":[-0.1,-0.02],
            "top_logprobs":[{"晴":-0.1,"热":-1.5,"<script>":-0.5},{"朗":-0.02,"天":-1.1}]}}]}"""
        val suggestions=NextWordLlm.parse(dist){it=="晴朗"}
        check(suggestions==listOf("晴朗","晴","热"))
        val follow=org.json.JSONObject(NextWordLlm.request("test","天气"+suggestions.first()))
        check(follow.getString("prompt")=="天气晴朗" && !follow.has("messages"))
        check(runCatching { NextWordLlm.parse(ok){true} }.isFailure)
        var active=true
        check(r.resolve(words,"天气",{active}){active=false;ok}==null)
        check(r.resolve(words,"天气",{false}){active=true;ok}==null && !active)
        check(r.resolve(words,"天气",{true},10){kotlinx.coroutines.delay(100);ok}==null)
        check(r.resolve(words,"天气",{true}){error("offline")}==null)
        println("LLM rank: threshold, minimal request, permutation, stale, timeout and fallback OK")
    }
    check(CloudProtocol.eligible("nihao",true,true,false))
    check(!CloudProtocol.eligible("nihao",true,false,false) && !CloudProtocol.eligible("nihao",true,true,true))
    check(!CloudProtocol.eligible("nihao",false,true,false) && !CloudProtocol.eligible("a123b",true,true,false))
    for(provider in providers.dropLast(1)) {
        check(CloudProtocol.endpoint(provider.endpoint)==provider.endpoint)
        val obj=org.json.JSONObject(CloudProtocol.request(provider.model,"nihao",listOf("全拼")))
        check(obj.getJSONArray("messages").getJSONObject(1).getString("content")=="全拼\nnihao")
    }
    for(url in listOf("http://example.org/chat/completions","https://bad@example.org/chat/completions","https://example.org/chat/completions?secret=1"))
        check(runCatching { CloudProtocol.endpoint(url) }.isFailure)
    val answerJson="""{"choices":[{"message":{"content":"你好\n你好\n<script>\n你号\n1.你好"}}]}"""
    check(CloudProtocol.parse(answerJson,"nihao").map { it.text }==listOf("你好","你号"))
    check(!Segment("你好","nihao","cloud").canJoin())
    println("Supplement, forward revisions, alternative tails, wheel, ranking and cloud protocol OK")
    System.getenv("FUXI_TRIALS")?.let { filename ->
        var seen=0
        var varied=0
        var long=0
        File(filename).forEachLine { line ->
            val code=org.json.JSONObject(line).getString("input")
            if(code.isNotEmpty()) {
                val lookup=FuxiEngine.lookup(code,Scheme.Mixed,true,7,0)
                check(lookup.sentence.joinToString("") { it.code }.equals(code,true)) { "incomplete trial #$seen" }
                if(lookup.paths.map { it.last().code.length }.distinct().size>1) varied++
                if(code.length>4) long++
                seen++
            }
        }
        println("Local replay: $seen commits, $long long inputs, $varied with distinct tail lengths")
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
    for(enabled in listOf(false,true)) {
        fun natural(code:String)=FuxiEngine.lookup(code,Scheme.Natural,enabled,Scheme.Natural.bit)
        for(c in 'a'..'z') {
            val result=natural(c.toString())
            check(result.words.any { it.scheme=="natural" && it.code==c.toString() }) { "Missing initial $c" }
        }
        for(full in listOf("nihkvsgo","uurufa","uijx","vswf","zv")) {
            for(i in (1..full.length)+(full.length-1 downTo 1)) {
                val code=full.take(i)
                val x=natural(code)
                val last=x.sentence.last()
                val pool=if(last.code==code) x else natural(last.code)
                val menu=FuxiEngine.focusWords(x.sentence,x.sentence.lastIndex,pool.words,enabled,false)
                check(last.scheme=="natural" && menu.isNotEmpty()) { "No candidates for $code: $x" }
                if(i%2==1) check(last.code.length==1 && !last.canJoin()) { "Incomplete $code: $last" }
                if(code=="nih") check(menu.any { it.text=="好" })
                if(code=="nihk") check(x.text=="你好")
            }
        }
        check(natural("n").words.any { it.text=="你" })
        check(natural("ni").words.none { it.text=="年" })
    }
    check(FuxiEngine.lookup("n",Scheme.Mixed,false,9).words.none { it.scheme=="natural" })
    check(defaultMask==6)
    check(FuxiEngine.lookup("nihao",Scheme.Mixed,true,defaultMask).text=="你好")
    check(FuxiEngine.lookup("Python",Scheme.Mixed,true,defaultMask).words.any { it.scheme=="english" })
    println("Natural initial, completion, backspace and default schemes OK")
    check(FuxiEngine.lookup("nihk",Scheme.Mixed,true,9).words.any { it.scheme=="natural" && it.text=="你好" })
    check(FuxiEngine.lookup("nihk",Scheme.Mixed,true,8).text=="你好")
    check(FuxiEngine.lookup("nihk",Scheme.Mixed,true,7).words.none { it.scheme=="natural" })
    check(schemeCaption(listOf(Scheme.Natural to "自然码双拼"))=="自然码双拼")
    val defaults=listOf(Scheme.Pinyin to "白霜全拼",Scheme.English to "英文")
    check(schemeCaption(defaults)=="拼音&英语")
    check(schemeCaption(defaults,listOf("白霜","英文"))=="白霜&英文")
    check(schemeCaption(defaults+(Scheme.Wubi to "五笔 86"))=="五笔&拼音&英语")
    check(schemeCaption(defaults+(Scheme.Natural to "自然码双拼")+(null to "仓颉五代"))=="拼音&双拼&英语&仓颉")
    check(Bindings.blocked('z',true,false) && !Bindings.blocked('z',true,true) && !Bindings.blocked('z',false,false))
    val layout=CustomLayout.default
    check(CustomLayout.read(layout.encode())==layout && CustomLayout.read("{")==layout)
    val top=Position(0,0)
    val letters=layout.letters
    val withLegends=layout.copy(letters=letters.replace(top,letters[top].copy(upperCaption="数字",lowerCaption="")))
    check(CustomLayout.read(withLegends.encode())==withLegends)
    check(withLegends.letters[top].swipe(0f,-30f,1f)=="1" && withLegends.letters[top].swipe(0f,30f,1f)=="!")
    check(CustomLayout.read(org.json.JSONObject(layout.encode()).put("version",4).toString())==layout)
    check(withLegends.letters.usageKind(KeyboardPage.Letters)==letters.usageKind(KeyboardPage.Letters))
    for(n in 4..16) for(x in listOf(5f,200f,395f)) for(y in listOf(28f,400f,775f)) {
        val fan=wheelFan(x,y,1f,100,0,0,0,24,400,780,wheelAngles(n),3)
        check(fan.cx==x && fan.cy==y && fan.tones.size==4)
        check((fan.sweep==360f)==(x==200f && y==400f))
        check(fan.hit(0f,.1f)==-1 && fan.hit(0f,1.8f)==-1)
        for((i,slice) in fan.slices.withIndex()) {
            check(fan.hit(slice.angle,slice.middle)==i) { "$i $slice $fan" }
            val travel=slice.middle*fan.radius*.30f
            check(fan.hit(slice.angle,travel/(fan.radius*wheelTravel(30)))==i)
        }
        for(slice in fan.slices+fan.tones) {
            val rad=Math.toRadians(slice.angle.toDouble())
            val px=x+kotlin.math.sin(rad)*slice.outer*fan.radius
            val py=y-kotlin.math.cos(rad)*slice.outer*fan.radius
            check(px in 0.0..400.0 && py in 24.0..780.0)
        }
        fan.tones.forEachIndexed { i,t -> check(fan.tones.indexOfFirst { it.contains(t.angle) }==i) }
    }
    val centered=wheelFan(160f,260f,1f,100,0,0,0,0,320,640,wheelAngles(12),3)
    check(centered.sweep==360f && centered.radius>100)
    // A close fit keeps the primary wheel whole. The tone ring may face another direction.
    val near=wheelFan(105f,260f,1f,100,0,0,0,0,360,640,wheelAngles(12),3)
    check(near.sweep==360f && near.radius==105f)
    val larger=wheelFan(105f,260f,1f,150,0,0,0,0,360,640,wheelAngles(12),3)
    check(larger.sweep<360f && larger.radius>near.radius)
    for(scale in listOf(70,100,125,150)) for(width in listOf(270,420,820)) {
        val height=if(width==820) 320 else 640
        for(x in listOf(0f,width*.14f,width*.4f,width*.5f,width*.85f,width.toFloat()))
        for(y in listOf(0f,height*.5f,height*.94f,height.toFloat()))
        for(dx in listOf(-40,0,40)) for(tone in listOf(-1,3)) {
            val fan=wheelFan(x,y,1f,scale,dx,-dx,8,24,width-8,height-12,wheelAngles(16),tone)
            check(fan.sweep in 88f..360f)
            for((index,s) in fan.slices.withIndex()) check(fan.hit(s.angle,s.middle)==index)
            for(s in fan.slices+fan.tones) for(k in 0..12) {
                val angle=Math.toRadians((s.start+s.width*k/12.0))
                val xx=fan.cx+kotlin.math.sin(angle)*fan.radius*s.outer
                val yy=fan.cy-kotlin.math.cos(angle)*fan.radius*s.outer
                check(xx>=7.99 && xx<=width-7.99 && yy>=23.99 && yy<=height-11.99) { "$xx $yy $fan" }
            }
        }
    }
    println("Finger-centered wheel, edges, corners, tone sectors and 30% gesture gain OK")
    for(n in 4..16) {
        val positions=wheelAngles(n)
        check(positions.size==n && positions.distinct().size==n && positions.all { it>=0 && it<360 })
        check(positions.take(4)==listOf(0f,90f,180f,270f))
    }
    check(swipeDirection(0f,-18f,1f,5,5)==0 && swipeDirection(18f,0f,1f,5,5)==1)
    check(swipeDirection(0f,18f,1f,5,5)==2 && swipeDirection(-18f,0f,1f,5,5)==3)
    check(swipeDirection(2f,2f,1f,5,5)==-1)
    for(mode in listOf(TypingMode(),TypingMode(true),TypingMode(false,true),TypingMode(true,false))) {
        val alphabet=FuxiLayout.rows.flatten().filter { it.main.length==1 && it.main[0] in 'a'..'z' }
        val greek=mutableSetOf<Char>()
        for(k in alphabet) {
            val menu=keyWheel(k,mode.key(k.up),mode.key(k.down),false)
            check(menu.size in 4..16 && menu.distinctBy { it.label }.size==menu.size) { menu.toString() }
            check(menu[0].action==k.up && menu[2].action==k.down)
            check(menu[3].label==k.main && menu[1].label==k.main.uppercase())
            check(k.directSwipe(3,true)==k.main && k.directSwipe(1,false)==k.main.uppercase())
            check(k.directSwipe(0,false)=="" && k.directSwipe(2,false)=="")
            menu.mapNotNull { it.label.singleOrNull() }.filterTo(greek) { it in greekLetters }
            val tones=menu.singleOrNull { it.tones.isNotEmpty() }
            if(k.main in listOf("a","o","e","i","u")) check(tones?.tones?.length==4) else check(tones==null)
        }
        check(greek==greekLetters.toSet())
    }
    for(k in FuxiLayout.nine.flatten().filter { it.main.startsWith("letters:") }) {
        val values=listOf(3,0,1,2).joinToString("") { k.directSwipe(it,false) }
        check(values==k.more.padEnd(4,k.up.single()))
        check(listOf(3,0,1,2).joinToString("") { k.directSwipe(it,true) }==values.uppercase())
    }
    println("Legends, cardinal swipes, Greek letters, wheel positions and tone arcs OK")
    val home=letters.slots(1000,400).filter { it.pos.row==1 }
    check(home.map { letters[it.pos].main }==listOf("分词","a","s","d","f","g","h","j","k","l","锁定"))
    check(home.drop(1).dropLast(1).map { it.center.toInt() }==(100..900 step 100).toList())
    val stock=letters.change(1,KeyRow(FuxiLayout.rows[1],.5f)).replace(Position(3,0),Key("123","Tab",width=1.5f))
    val legacy=org.json.JSONObject(layout.copy(letters=stock).encode()).put("version",2)
    check(CustomLayout.read(legacy.toString())==layout)
    val beforeUnicode=layout.copy(letters=letters.replace(Position(3,0),Key("123","Tab",width=1.5f,hold="t9")))
    check(CustomLayout.read(beforeUnicode.encode())==layout)
    val mapped123=layout.copy(letters=letters.replace(Position(3,0),Key("123","Tab","Edit",1.5f,hold="t9")))
    check(CustomLayout.read(mapped123.encode())==mapped123)
    val nine=CustomLayout.nine
    check(CustomLayout.read(nine.encode())==nine)
    check(nine.letters.rows.flatMap { it.keys }.filter { it.main.startsWith("letters:") }
        .joinToString("") { it.main.drop(8) }=="abcdefghijklmnopqrstuvwxyz")
    val customKey=Key("mode:abc/id","pick:1","code:nihk",1.25f,caption="方案",hold="text:你好")
    val altered=layout.copy(letters=letters.replace(top,customKey))
    check(CustomLayout.read(altered.encode())==altered)
    check(Bindings.name(customKey.main,mapOf("abc/id" to "自定义方案"))=="自定义方案")
    check(customKey.withTap(" ").cursor && !customKey.withTap(" ").withTap("a").cursor)
    check(letters.snap(top,999f,0f,1000,400)==Position(0,9))
    val across=letters.snap(top,0f,155f,1000,400)
    check(across==Position(1,0))
    val (moved,selected)=letters.move(top,across)
    check(moved[selected].main=="q" && moved.rows[0].keys.size==9 && moved.rows[1].keys.size==12)
    val extra=KeyPage(listOf(KeyRow(listOf(customKey)))+letters.rows)
    val (merged,dest)=extra.move(top,Position(1,10))
    check(merged[dest]==customKey && dest==Position(0,10) && merged.rows.size==4)
    for(w in listOf(320,1080,1507)) for(page in listOf(letters,moved,merged,layout.numbers)) {
        val slots=page.slots(w,719)
        check(slots.first().left==0 && slots.last().right==w && slots.last().bottom==719)
        for(row in slots.groupBy { it.pos.row }.values) check(row.zipWithNext().all { (x,y) -> x.right==y.left })
    }
    println("Space captions, gesture bindings, layout save and snap OK")
    for((digits,code) in listOf("64426" to "nihao","94664486" to "zhongguo","746946" to "pinyin","43556" to "hello")) {
        val groups=digits.map { listOf("abc","def","ghi","jkl","mno","pqrs","tuv","wxyz")[it-'2'] }
        check(groups.accepts(code))
        val raw=groups.joinToString("") { it.take(1) }
        for(mask in listOf(2,6)) {
            val answer=FuxiEngine.lookup(raw,Scheme.Mixed,true,mask,keys=groups)
            println("T9 $digits $mask "+answer.text)
            if(code=="nihao") {
                val spellings=groups.spellings(raw,answer)
                check(code in spellings && spellings.size<=64 && spellings.all { groups.accepts(it) })
                val menu=FuxiEngine.focusWords(answer.sentence,0,answer.words,true,false,groups)
                val change=menu.first { it.code=="nigan" && it.text=="你敢" }
                check(revise(answer.sentence,code,0,change,groups)?.confirmed==listOf(change))
                check(revise(answer.sentence,code,0,change)==null)
                check(FuxiEngine.lookup(code,Scheme.Pinyin,true).words.none { it.code=="nigan" })
            }
            if(code!="hello" || mask==6) check(answer.words.any { it.code==code })
        }
    }
    for((scheme,code) in listOf(Scheme.Natural to "nihk",Scheme.Wubi to "wqvb",Scheme.Pinyin to "nihao")) {
        val options=code.map { c -> listOf("abc","def","ghi","jkl","mno","pqrs","tuv","wxyz").first { c in it } }
        var typed=""
        for(i in (1..code.length)+(code.length-1 downTo 1)+(2..code.length)) {
            val current=options.take(i)
            typed=if(i>typed.length) typed+current.last().first() else typed.take(i)
            val answer=FuxiEngine.lookup(typed,scheme,true,scheme.bit,keys=current)
            typed=answer.sentence.joinToString("") { it.code }
            check(typed.length==i && current.accepts(typed))
            if(i==code.length) check(answer.words.any { it.text=="你好" && it.code==code }) { "$scheme $typed "+answer.words.take(8) }
        }
    }
    val sections=splitRanges(3,setOf(2,3)).map { "yij".substring(it) }
    check(sections==listOf("yi","j"))
    val pair=listOf(Segment("你","ni","pinyin"),Segment("好","hao","pinyin"))
    val locked=lockPrefix(pair,0,"nihao")!!
    check(locked.first==pair.take(1) && locked.second=="hao")
    check(lockPrefix(pair,1,"nihao")==(pair to ""))
    val remaining=Choices(pair.drop(1),pair.drop(1))
    check(candidateWords(true,locked.first,remaining).first()==Segment("你好","nihao","whole"))
    check(candidateWords(false,locked.first,remaining)==pair.drop(1))
    check(candidateWords(true,locked.first,null).single().text=="你")
    val mixedMenu=remaining.copy(words=listOf(Segment("x","x","raw"),Segment("你好","nihao","pinyin"))+pair)
    check(candidateWords(true,locked.first,mixedMenu)==listOf(Segment("你好","nihao","whole"))+pair)
    check(candidateWords(false,locked.first,mixedMenu)==mixedMenu.words.drop(1))
    println("T9 alternatives, boundaries, locks, migration and single/double menus OK")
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
    val q=all.getValue("q")
    for(density in listOf(1f,2f,3.5f)) {
        check(q.swipe(0f,-6*density,density,9,1)=="1")
        check(q.swipe(0f,6*density,density,9,1).isEmpty())
        check(q.swipe(0f,6*density,density,1,9)=="!")
        check(q.swipe(0f,-6*density,density,1,9).isEmpty())
        check(q.swipe(0f,-21*density,density,1,1)=="1")
        check(q.swipe(18*density,-6*density,density,9,9).isEmpty())
    }
    check(keepCandidates(true,true) && !keepCandidates(false,true) && !keepCandidates(true,false))
    run {
        val word=Segment("测试","ceshi","test")
        val plain=Choices(emptyList(),listOf(word))
        check(!candidatePresentationChanged(plain,plain.copy(),false,false))
        check(candidatePresentationChanged(plain,plain,false,true))
        check(candidatePresentationChanged(plain,plain,true,false))
        check(candidatePresentationChanged(plain,plain.copy(alternatives=setOf(word)),false,false))
        check(candidatePresentationChanged(plain,plain.copy(paths=listOf(listOf(word))),false,false))
    }
    CandidateSwipe().apply {
        begin(); cancel(); check(!finish(200f,0f,100,1f))
        begin(); check(finish(-100f,0f,120,2f))
        check(!finish(-100f,0f,120,2f))
        begin(); check(!finish(100f,80f,100,1f))
        begin(); check(!finish(100f,0f,400,1f))
    }
    check(revealWord(100,320,680,230,370,false)==100)
    check(revealWord(100,320,680,390,455,true)==135)
    check(revealWord(230,320,680,60,112,false)==60)
    check(revealWord(120,320,200,0,80,true)==0)
    check(revealWord(0,320,640,100,530,true)==210)
    check(revealWord(0,320,640,100,530,false)==100)
    check(longPressValues("！!",false)==listOf("!","！"))
    check(longPressValues("^…⋯～~",false)==listOf("^","＾","……","…","⋯","~","～"))
    check(longPressValues("abc",true)==listOf("a","b","c"))
    check(longPressValues("😀",false)==listOf("😀"))
    check(symbolHint(",")=="半角\n逗号" && symbolHint("，")=="全角\n逗号" && symbolHint("……")=="省略号")
    for(key in (FuxiLayout.rows+FuxiLayout.nine).flatten().filter { it.more.isNotEmpty() && !it.main.startsWith("letters:") }) {
        val menu=longPressValues(key.more,false)
        check(menu.size in 2..10) { menu.toString() }
        check(menu.all { symbolHint(it).any { ch -> ch in '一'..'龥' } }) { menu.toString() }
    }
    val halfMode=TypingMode()
    val wideMode=halfMode.toggleWidth()
    check(!halfMode.chinese && wideMode.chinese && wideMode.toggleWidth()==halfMode)
    check(wideMode.togglePunctuation().toggleWidth()==halfMode)
    check(halfMode.togglePunctuation().toggleWidth()==wideMode)
    for(wide in listOf(true,false)) {
        val english=TypingMode(wide,false)
        val chinese=english.togglePunctuation()
        check(chinese.key("^")=="……" && chinese.key("＾")=="……")
        check(english.key("^")=="^" && english.key("＾")=="^")
        check(chinese.key(FuxiLayout.rows.first().first { it.main=="y" }.down)=="……")
        for((half,full) in listOf("," to "，","." to "。","?" to "？",";" to "；","'" to "‘","\"" to "“",
            "[" to "【","]" to "】","<" to "《",">" to "》","`" to "｀")) {
            check(chinese.key(half)==full && english.key(full)==half)
        }
        for(mode in listOf(english,chinese)) {
            val expected=if(wide) "伏羲Ａｂ　０１２３４５６７８９" else "伏羲Ab 0123456789"
            check(mode.text("伏羲Ab 0123456789")==expected && mode.text("伏羲Ａｂ　０１２３４５６７８９")==expected)
            check(mode.key("😀")=="😀")
            val decimal="3.14".map { mode.key(it.toString(),true) }.joinToString("")
            check(decimal==if(wide) "３．１４" else "3.14")
            check(mode.text(FuxiEngine.lookup("Python",Scheme.English,true).text)==if(wide) "Ｐｙｔｈｏｎ" else "Python")
            check(FuxiLayout.rows.first().map { mode.key(it.up) }.joinToString("")==mode.text("1234567890"))
        }
    }
    val old3=org.json.JSONObject(altered.encode()).apply { remove("edit"); put("version",3) }
    check(CustomLayout.read(old3.toString())==altered)
    val changed=altered.replace(KeyboardPage.Edit,altered.edit.replace(top,Key("Clipboard")))
    check(changed.letters==altered.letters && changed.numbers==altered.numbers && changed.edit!=altered.edit)
    check(CustomLayout.read(changed.encode())==changed)
    check(layout.edit.rows.flatMap { it.keys }.map { it.main }.containsAll(listOf("Clipboard","Copy","ABC","Stick")))
    check(layout.edit.rows.flatMap { it.keys }.none { it.main in listOf("Left","Right","Up","Down") })
    check(stickDirection(2f,-3f,6f)==null && stickDirection(12f,-8f,6f)==Direction.Right)
    check(stickDirection(-10f,-12f,6f)==Direction.Up && stickDirection(-15f,1f,6f)==Direction.Left)
    check(stickDirection(1f,11f,6f)==Direction.Down)
    val theme=ThemeSpec.decode("#123456 08090A 00ccff #ebbdee #111111 222222 333333 444444 555555")
    check(theme.colors.size==9 && ThemeSpec.decode(theme.encode())==theme)
    check(ThemeSpec.hex(theme.colors[0])=="#123456" && ThemeSpec.hex(theme.colors[2])=="#00CCFF")
    check(runCatching { ThemeSpec.decode("bad theme") }.isFailure)
    check(runCatching { ThemeSpec.decode(theme.encode().replace("#123456","xx")) }.isFailure)
    val configured=listOf("Copy","text:！","Phrases","mode:example","sub:甲乙丙丁")
    check(validWheel(configured) && !validWheel(configured+configured[0]) && !validWheel(configured+"sub:abcd"))
    val customWheelKey=letters[top].copy(wheel=configured)
    val wheelLayout=layout.copy(letters=letters.replace(top,customWheelKey))
    check(CustomLayout.read(wheelLayout.encode())==wheelLayout)
    check(customWheelKey.upperAction=="Copy" && customWheelKey.lowerAction=="Phrases")
    val customItems=keyWheel(customWheelKey,"1","!",false)
    check(customItems[1].label=="！" && customItems[4].tones=="甲乙丙丁" && customItems[2].action=="Phrases")
    for(digit in 0..9) {
        val forms=numberForms(digit)
        for(x in listOf(8f,180f,352f)) for(y in listOf(320f,715f)) for(scale in listOf(70,100,150)) {
            val fan=wheelFan(x,y,1f,scale,0,0,4,20,356,720,wheelAngles(6),-1,true)
            for(items in listOf(forms.keys.toList())+forms.values) {
                val ring=fan.numberRing(items.size,items==forms.keys.toList())
                check(ring.numberHit(0f,0f)==-1)
                ring.forEachIndexed { i,slot ->
                    check(ring.numberHit(slot.angle,slot.middle)==i)
                    val rad=Math.toRadians(slot.angle.toDouble())
                    check(fan.cx+Math.sin(rad)*slot.middle*fan.radius in 4.0..356.0)
                    check(fan.cy-Math.cos(rad)*slot.middle*fan.radius in 20.0..720.0)
                }
            }
        }
        check(forms.size==6 && forms.values.all { it.isNotEmpty() && it.distinct()==it })
        check(forms.getValue("上下标").take(2).joinToString("")=="⁰¹²³⁴⁵⁶⁷⁸⁹"[digit].toString()+"₀₁₂₃₄₅₆₇₈₉"[digit])
        check(forms.getValue("字形").first()==digit.toString())
    }
    check(numberForms(4).getValue("罗马").take(2)==listOf("Ⅳ","ⅳ"))
    check(numberForms(0).getValue("圈号").first()=="⓪")
    println("Theme round trip, invalid themes, configurable wheels and digit variants OK")
    val pictured=customKey.copy(image="0".repeat(32))
    val art=layout.copy(letters=letters.replace(top,pictured))
    check(CustomLayout.read(art.encode())==art)
    check(CustomLayout.imported(art.encode())==art)
    for(bad in listOf("","{","{}")) {
        check(CustomLayout.read(bad)==layout)
        check(runCatching { CustomLayout.imported(bad) }.isFailure)
    }
    val validPresets=org.json.JSONObject().put("测试",art.encode())
    CustomLayout.checkRestore(org.json.JSONObject().put("key_layout",""),validPresets)
    for(key in listOf("checked","private","minimal_keyboard","key_layout")) {
        check(runCatching { CustomLayout.checkRestore(org.json.JSONObject().put(key,1),validPresets) }.isFailure)
    }
    check(runCatching { CustomLayout.checkRestore(org.json.JSONObject(),org.json.JSONObject().put("bad","{}")) }.isFailure)
    val iconPage=letters.replace(top,pictured.copy(caption=pictured.image,main="text:"+pictured.image))
    val remappedArt=art.copy(screens=mapOf("user" to iconPage)).remapIcons(mapOf(pictured.image to "1".repeat(32)))
    check(remappedArt.letters[top].image=="1".repeat(32))
    check(remappedArt.screens.getValue("user")[top]==iconPage[top].copy(image="1".repeat(32)))
    val oldPad=layout.copy(numbers=KeyPage(FuxiLayout.previousNumbers.map { KeyRow(it) }))
    check(CustomLayout.read(org.json.JSONObject(oldPad.encode()).put("version",5).toString())==layout)
    check(CustomLayout.read(org.json.JSONObject(art.encode()).put("version",5).toString())==art)
    check(CustomLayout.read(CustomLayout.starter().encode())==CustomLayout.starter())
    val collect=ClipSelection()
    check(collect.toggle("乙") && collect.toggle("甲") && collect.joined()=="乙\n甲")
    collect.next()
    check(collect.joined()=="乙 甲" && collect.toggle("乙") && collect.position("甲")==1)
    collect.next()
    check(collect.toggle("丙") && collect.joined()=="甲丙")
    check(!collect.toggle("汉".repeat(22000)) && collect.size==2)
    collect.clear()
    repeat(50) { check(collect.toggle(it.toString())) }
    check(!collect.toggle("extra") && collect.size==50)
    var clips=ClipHistory().add("置顶",true)
    for(i in 0..35) clips=clips.add("保存 $i")
    check(clips.items.size==30 && clips.items.first().pinned)
    check(clips.add("保存 35")==clips)
    val longText="字".repeat(4097)
    check(clips.add(longText).items[1].text==longText)
    check("😀".repeat(16384).fitsClipboard() && !("😀".repeat(16384)+"a").fitsClipboard())
    check(clips.add("字".repeat(23000))==clips)
    check(clipUpdate("置顶",false,"新复制",false)==ClipUpdate.Publish)
    check(clipUpdate("置顶",true,"置顶",false)==ClipUpdate.Keep)
    check(clipUpdate("下一条",true,"已删除",false)==ClipUpdate.Publish)
    check(clipUpdate(null,true,"已删除",false)==ClipUpdate.Clear)
    check(clipUpdate(null,false,"其他应用",false)==ClipUpdate.Keep)
    check(clipUpdate("旧内容",false,"新复制",true)==ClipUpdate.Keep)
    println("Clipboard one-item projection, race handling and long UTF-8 text OK")
    check(ClipHistory.read(clips.encode())==clips)
    val clipBatch=ClipHistory().add("常驻",true).capture(listOf("甲","乙","乙",""),5).capture(listOf("丙","丁"),5)
    check(clipBatch.items.map { it.text }==listOf("常驻","丙","丁","甲","乙"))
    check(clipBatch.capture(listOf("乙"),3).items.map { it.text }==listOf("常驻","乙","丙"))
    check(clipBatch.capture(listOf("甲"),1).items.single().pinned)
    check(ClipHistory().capture((1..350).map { it.toString() },300).items.size==300)
    check(clips.remove("置顶").items.none { it.pinned })
    val entry=TypingEntry(300L,"conversion",TypingMode(false,true),"Pinyin","你好","nihao",pair,pair,142L,11L,2,true)
    val json=org.json.JSONObject(entry.line())
    check(json.getString("committed")=="你好" && json.getInt("chosen")==1 && json.getInt("decode_ms")==11)
    check(json.getJSONArray("parts").length()==2 && json.getBoolean("chinese_symbols") && !json.getBoolean("wide"))
    check(!entry.copy(result="a\nb").line().contains('\n'))
    check(wideMode.forLanguage(true)==TypingMode())
    check(halfMode.forLanguage(false)==TypingMode(false,true))
    for(page in listOf(layout.letters,nine.letters,layout.edit,layout.numbers)) {
        val space=page.rows.flatMap { it.keys }.first { it.main==" " }
        check(space.holdAction=="Voice" && space.cursor)
        check(space.copy(hold="Clipboard").holdAction=="Clipboard")
    }
    check(heatScale.size==256 && heatScale.distinct().size==256 && heatScale.all { it ushr 24 == 255 })
    check(listOf(0,43,85,128,170,213,255).map { heatScale[it] and 0xffffff } ==
        listOf(0x0000ff,0x00ffff,0x00ff00,0xffff00,0xff8000,0xff0000,0x000000))
    val ratios=(0L..65025L).map { heatLevel(it,65025) }
    check(ratios.distinct()==(0..255).toList() && ratios==ratios.sorted())
    check(heatLevel(0,0)==0 && heatLevel(1,4)==128 && heatLevel(25,100)==128)
    check(heatLevel(1,Long.MAX_VALUE)==1 && heatLevel(999999,1000000)==254 && heatLevel(1,1)==255)
    val usageProbe=KeyPage(listOf(KeyRow(listOf(Key("a"),Key("中")))))
    check(usageProbe.usageKind(KeyboardPage.Letters)=="key/Letters/902d27baa369f1b1869f59eb")
    check(usageProbe.usageKind(KeyboardPage.Edit)=="key/Edit/902d27baa369f1b1869f59eb")
    check(usageProbe.replace(Position(0,0),Key("b")).usageKind(KeyboardPage.Edit)!=usageProbe.usageKind(KeyboardPage.Edit))
    check(letters.usageKind(KeyboardPage.Letters)!=nine.letters.usageKind(KeyboardPage.Letters))
    check(letters.usageKind(KeyboardPage.Letters)==CustomLayout.read(layout.encode()).letters.usageKind(KeyboardPage.Letters))
    println("Width and punctuation matrix, edit page, clipboard history and JSONL OK")
    println("Space voice input, cursor bindings, heat scale and layout IDs OK")
    val numeric=layout.numbers
    check(numeric.rows.map { row -> row.keys.map { it.main }.filter { it.singleOrNull()?.isDigit()==true }.joinToString("") }
        ==listOf("123","456","789","0"))
    val grid=numeric.slots(1080,800)
    check(grid.filter { it.pos.column==2 }.all { it.center==540f })
    val firstKey=numeric[top].copy(before=.75f)
    val adjusted=numeric.replace(top,firstKey)
    val weighted=adjusted.change(0,adjusted.rows.first().copy(weight=2f))
    val geometry=weighted.slots(1080,800)
    check(geometry.first().bottom==320 && geometry.first().left>0)
    check(weighted.snap(top,20f,301f,1080,800).row==0 && weighted.snap(top,20f,321f,1080,800).row==1)
    val personalized=layout.copy(numbers=weighted)
    check(CustomLayout.read(personalized.encode())==personalized)
    check(CustomLayout.read(CustomLayout.classic.encode())==CustomLayout.classic)
    val oldFormat=org.json.JSONObject(CustomLayout.classic.encode()).apply { remove("version") }
    check(CustomLayout.read(oldFormat.toString())==CustomLayout.default)
    println("Stable viewport, independent swipes and punctuation, keypad, presets and migration OK")
    check(all.getValue("c").swipe(0f, 36f, 2f) == "Copy")
    check(all.getValue("123").swipe(2f, -36f, 2f) == "Tab")
    val directions = mutableListOf<Direction>()
    val drag = CursorDrag(10f)
    drag.move(5f,3f,0,directions::add)
    check(!drag.moved)
    drag.move(9f,0f,10,directions::add)
    drag.move(31f,0f,20,directions::add)
    drag.move(31f,0f,100,directions::add)
    check(directions==listOf(Direction.Right))
    drag.move(52f,0f,120,directions::add)
    drag.move(52f,11f,150,directions::add)
    drag.move(30f,11f,190,directions::add)
    drag.move(30f,0f,210,directions::add)
    check(drag.moved && directions==listOf(Direction.Right,Direction.Right,Direction.Down,Direction.Left,Direction.Up))
    val flick=CursorDrag(14f)
    val steps=mutableListOf<Direction>()
    flick.move(-68f,0f,0,steps::add)
    flick.move(-68f,0f,72,steps::add)
    check(steps==listOf(Direction.Left))
    check(FuxiLayout.rows.map { it.size } == listOf(10, 9, 9, 5))
    val tsvRoot=File(args.first(),"windows-tsv").apply { check(mkdirs()) }
    val tsvPack=SchemeFiles(tsvRoot)
    tsvPack.add("z.tsv","z\t末行\n".byteInputStream())
    tsvPack.add("a.TSV","\uFEFFa\t首行\r\nb\t第二行\r\n".byteInputStream())
    check(tsvPack.prepare().keys.toList()==listOf("table_0","table_1"))
    check(File(tsvRoot,"table_0.dict.yaml").readText().endsWith("首行\ta\n第二行\tb\n"))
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
    val baseNi=Choices(listOf(example[2]),listOf(example[2]))
    val otherNi=example[2].copy(text="泥")
    fun ranked(n:Int,m:Int)=personalize("ni",baseNi,listOf(Learned(otherNi,n,false),
        Learned(example[2],m,false)),emptyList()).sentence.single()
    check(ranked(1,0)==example[2] && ranked(2,2)==example[2] && ranked(3,2)==otherNi)
    val folderGate=FolderSyncGate()
    check(!folderGate.claim("",0) && folderGate.claim("one",0))
    check(!folderGate.claim("two",10))
    folderGate.finish()
    check(!folderGate.claim("one",59999) && folderGate.claim("one",60000))
    folderGate.finish()
    check(folderGate.claim("two",60001))
    val oldSync="h\ns\tc\tw\t1\n"
    val newSync="out\ns\tc\tw\t2\n"
    check(SyncDelta.patch(oldSync,"1\n",oldSync)=="")
    check(SyncDelta.patch(oldSync,"1\n",newSync)==newSync)
    check(SyncDelta.patch(oldSync,"0\n"+newSync,newSync)=="")
    check(SyncDelta.patch(oldSync,"1\n"+newSync,oldSync)==oldSync)
    check(SyncDelta.patch(oldSync,"0\n",oldSync)==oldSync)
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
    check(TypingMode(true).text("a2!你")=="ａ２!你")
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
    val onlyFirst=SchemeImport(listOf(source))
    val subset=onlyFirst.resolve(listOf("first"))
    check(subset.missing.isEmpty() && subset.schemas==listOf("first"))
    check("first.dict.yaml" in subset.files && subset.files.keys.none { it.startsWith("second.") })
    val primary=File(args.first(),"primary").apply { mkdirs() }
    val supplemental=File(args.first(),"more").apply { mkdirs() }
    val donor=File(args.first(),"donor").apply { mkdirs() }
    File(primary,"first.schema.yaml").writeText(File(source,"first.schema.yaml").readText()
        .replace("schema_id: first","schema_id: first\n  dependencies: [second]")+
        "\nkey_binder:\n  import_preset: shortcuts\n")
    File(primary,"first.dict.yaml").writeText(File(source,"first.dict.yaml").readText()
        .replace("sort: original","sort: original\nimport_tables:\n  - words/extra"))
    File(source,"second.schema.yaml").copyTo(File(donor,"second.schema.yaml"))
    File(source,"second.dict.yaml").copyTo(File(donor,"second.dict.yaml"))
    File(primary,"shortcuts.yaml").writeText("key_binder:\n  __include: keys:/bindings\n")
    File(primary,"keys.yaml").writeText("bindings: {bindings: []}\n")
    val partial=SchemeImport(listOf(primary,donor)).resolve(listOf("first"))
    check(partial.missing==setOf("words/extra.dict.yaml")) { partial.toString() }
    check("keys.yaml" in partial.files && partial.schemas==listOf("second","first"))
    val extraZip=java.io.ByteArrayOutputStream()
    java.util.zip.ZipOutputStream(extraZip).use { zip ->
        zip.putNextEntry(java.util.zip.ZipEntry("wrapper/words/extra.dict.yaml"))
        zip.write("---\nname: words/extra\nversion: '1'\nsort: original\ncolumns: [text, code]\n...\n补充词\tbc\n".encodeToByteArray())
        zip.closeEntry()
    }
    val supplementPack=SchemeFiles(supplemental)
    supplementPack.add("more.zip",extraZip.toByteArray().inputStream())
    supplementPack.prepare(true)
    val complete=SchemeImport(listOf(primary,supplemental,donor))
    val resolved=complete.resolve(listOf("first"))
    check(resolved.missing.isEmpty())
    val installed=File(args.first(),"installed")
    val visible=complete.install(resolved,installed,listOf("first"))
    check(visible.keys==setOf("first"))
    File(installed,"ready.json").writeText(org.json.JSONObject(visible).toString())
    check(NativeRime.lookup(installed.path,"first","bc").words.any { it.text=="补充词" })
    val installedConfig=File(installed,"source/first.schema.yaml")
    SchemeUpdate.change(installed,"first",installedConfig.readText().replace("甲方案","单选"))
    check(org.json.JSONObject(File(installed,"ready.json").readText()).length()==1)
    check(NativeRime.lookup(installed.path,"first","bc").words.any { it.text=="补充词" })
    // Removing a visible schema still required by a sibling must retain the dependency.
    File(installed,"ready.json").writeText(org.json.JSONObject(detected).toString())
    SchemeUpdate.change(installed,"second",null)
    check(File(installed,"source/second.schema.yaml").isFile)
    check(!org.json.JSONObject(File(installed,"ready.json").readText()).has("second"))
    check(NativeRime.lookup(installed.path,"first","bc").words.any { it.text=="补充词" })
    println("Single selection, dependency schema, local reuse, YAML includes, supplement and dictionary OK")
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
    File(packDir,"ready.json").writeText(org.json.JSONObject(detected).toString())
    val firstConfig=File(source,"first.schema.yaml")
    val originalConfig=firstConfig.readText()
    for(invalid in listOf(originalConfig.replace("schema_id: first","schema_id: wrong"),
        originalConfig.replace("dictionary: first","dictionary: ../outside"),
        originalConfig.replace("dictionary: first","dictionary: missing_file"),"bad yaml")) {
        check(runCatching { SchemeUpdate.change(packDir,"first",invalid) }.isFailure)
        check(firstConfig.readText()==originalConfig)
        check(NativeRime.lookup(packDir.path,"first","fx").words.any { it.text=="甲方案" })
    }
    SchemeUpdate.change(packDir,"first",originalConfig.replace("甲方案","修改后"))
    check(File(packDir,"ready.json").readText().contains("修改后"))
    check(NativeRime.lookup(packDir.path,"first","fx").words.any { it.text=="甲方案" })
    SchemeUpdate.change(packDir,"first",null)
    check(!firstConfig.exists() && File(source,"second.schema.yaml").exists())
    check(NativeRime.lookup(packDir.path,"second","fx").words.any { it.text=="乙方案" })
    val exported=java.io.ByteArrayOutputStream()
    SchemeFiles(source).export(exported)
    val again=SchemeFiles(File(args.first(),"after").apply { mkdirs() })
    again.add("edited.zip",exported.toByteArray().inputStream())
    check(again.prepare()==mapOf("second" to "乙方案"))
    NativeRime.run("","","",false)
    SchemeUpdate.prepareRestore(packDir)
    check(NativeRime.lookup(packDir.path,"second","fx").words.any { it.text=="乙方案" })
    println("Rime deployment after portable cache-free restore OK")
    println("Rime edit, rollback, individual deletion and ZIP round-trip OK")
    println("ZIP + Student + focus: $detected / ${last.map { it.text }}")
    repeat(2) {
        NativeRime.run("","","",false)
        NativeRime.deploy(root,"fuxi")
        check(FuxiEngine.lookup("nihao",Scheme.Pinyin,true).text=="你好")
        NativeRime.deploy(packDir,"second")
        check(NativeRime.lookup(packDir.path,"second","fx").words.any { it.text=="乙方案" })
        check(FuxiEngine.lookup("wqvb",Scheme.Wubi,true).text=="你好")
    }
    println("Forced close, redeploy and mixed built-in/imported reactivation OK")
    val loose=layout.letters.free()
    val bounds=requireNotNull(loose.boxes)
    check(bounds.size>14 && loose.grid().rows.size==layout.letters.rows.size)
    val movedBox=loose.dragBox(0,123,467,false,0,0)
    check(movedBox.boxes!!.first()==bounds.first().move(123,467))
    check(movedBox.boxes.drop(1)==bounds.drop(1))
    val resized=movedBox.dragBox(0,20000,-20000,true,0,0)
    check(resized.boxes!![0]==KeyBox(123,467,9877,300))
    check(loose.dragBox(0,3,2,false,10,10)==loose)
    val stack=resized.layer(0,bounds.lastIndex)
    check(stack.boxes!!.last()==resized.boxes.first())
    val manyKeys=(1..120).fold(stack) { page,_ -> page.insertFree(Key("q"),bounds.first()) }
    val canvas=layout.copy(letters=movedBox,numbers=layout.numbers.free(),screens=mapOf("test" to manyKeys))
    check(CustomLayout.read(canvas.encode())==canvas)
    check(manyKeys.slots(500,240).size==bounds.size+120)
    check(rimeBinding("rime:5:Left")==Pair(0xff51,5) && rimeBinding("rime:4:a")==Pair(97,4))
    check(rimeBinding("rime:99:a")==null)
    println("Free keyboard coordinates, layers, resize, snap, large layouts and key bindings OK")
    val expanded=layout.copy(screens=mapOf("常用_1" to CustomLayout.blankScreen()),toolbar=listOf("Clipboard","page:常用_1"),wallpaper="a".repeat(32))
    check(CustomLayout.read(expanded.encode())==expanded && expanded.links("常用_1"))
    check(ToolbarItems.read("unknown,page:gone,Clipboard,Clipboard")==listOf("Clipboard"))
    check(!CustomLayout.validId("../page") && CustomLayout.validId("nav-01"))
    val many=ClipHistory().add("顶",true).capture(List(10010) { "item-$it" },9999)
    check(many.items.size==9999 && many.items.first().pinned)
    println("Custom page IDs, toolbar, layout migration and clipboard limit OK")
    val optionData=NativeRime.settings("""
        switches:
          - {name: ascii_mode, states: [中, 英]}
          - {name: simplification, states: [繁體, 简体]}
          - {options: [first, second, third], states: [甲, 乙, 丙]}
          - {name: incognito, states: [写, 隐]}
    """.trimIndent().encodeToByteArray(),null).decodeToString().lines()
    val parsedSwitches=schemaSwitches(optionData)
    check(parsedSwitches.size==2)
    val switchFlags=mutableSetOf<String>()
    parsedSwitches[0].select(switchFlags,1)
    parsedSwitches[1].select(switchFlags,2)
    check(switchFlags==setOf("+simplification","-first","-second","+third"))
    check(parsedSwitches[1].choice(switchFlags)==2)
    parsedSwitches[0].select(switchFlags,-1)
    check(parsedSwitches[0].choice(switchFlags)==-1)
    val ccRoot=File(args.first(),"cc_test").apply { mkdirs() }
    val cc=SchemeFiles(ccRoot)
    cc.add("cc.schema.yaml","schema:\n  schema_id: cc\nsimplifier:\n  opencc_config: fx.json\ngrammar:\n  language: test_model".byteInputStream())
    cc.add("opencc/fx.json","""{"conversion_chain":[{"dict":{"type":"text","file":"foo.txt"}}]}""".byteInputStream())
    cc.add("test_model.gram","data".byteInputStream())
    cc.prepare()
    check(SchemeImport(listOf(ccRoot)).resolve(listOf("cc")).missing==setOf("opencc/foo.txt"))
    cc.add("opencc/foo.txt","繁體\t简体".byteInputStream())
    val ccPlan=SchemeImport(listOf(ccRoot)).resolve(listOf("cc"))
    check(ccPlan.missing.isEmpty() && "test_model.gram" in ccPlan.files && "opencc/foo.txt" in ccPlan.files)
    File(ccRoot,"opencc/fx.json").writeText("""{"file":"../secret.txt"}""")
    check(runCatching { SchemeImport(listOf(ccRoot)).resolve(listOf("cc")) }.isFailure)
    println("Rime option groups, offline OpenCC and grammar dependency checks OK")
    val changes=intArrayOf(0,0,1,0,5,8)
    SchemeUpdate.change(packDir,"second",null,changes)
    check(rimeValues(packDir,"second").take(6)==listOf("false","false","true","false","5","8"))
    check(NativeRime.lookup(packDir.path,"second","fx").words.any { it.text=="乙方案" })
    println("Visual patch with staged deployment OK")
    // A real imported schema with custom selection labels, a Ctrl binding,
    // a two-item page and a dictionary long enough to cross the old cap.
    val extensionRoot=File(args.first(),"native_pages")
    val fixture=File(extensionRoot,"source").apply { mkdirs() }
    File(extensionRoot,"user").mkdirs()
    File(fixture,"default.yaml").writeText("config_version: '1'\nschema_list: [{schema: pager}]\n")
    File(fixture,"pager.schema.yaml").writeText("""
        schema: {schema_id: pager, name: pager, version: "1"}
        engine:
          processors: [key_binder, speller, selector, navigator, express_editor]
          segmentors: [abc_segmentor, fallback_segmentor]
          translators: [table_translator]
        menu:
          page_size: 2
          alternative_select_labels: [甲, 乙]
        key_binder:
          bindings:
            - {when: has_menu, accept: "Control+j", send: Page_Down}
        speller: {alphabet: "abcdefghijklmnopqrstuvwxyz"}
        translator: {dictionary: pager, enable_user_dict: false}
    """.trimIndent())
    File(fixture,"pager.dict.yaml").writeText("---\nname: pager\nversion: '1'\nsort: original\ncolumns: [text, code]\n...\n"+
        (1..105).joinToString("") { "第${it}项\tfx\n" })
    NativeRime.deploy(extensionRoot,"pager")
    val pager=RimeSession(extensionRoot,"pager","-ascii_mode")
    pager.send(102,false)
    check(pager.send(120,false).labels==listOf("甲","乙"))
    check(pager.send(106,false,4).page==1)
    check(pager.send(106,false,4 or RimeSession.RELEASE).page==1)
    repeat(49) { pager.send(RimeSession.NEXT,false) }
    val beyond=pager.send(RimeSession.REFRESH,false)
    check(beyond.page==50 && beyond.preview!!.words.first().text=="第101项") { beyond.toString() }
    check(pager.send(RimeSession.SELECT+1,false).committed=="第102项")
    println("Native imported schema, Ctrl binding, key release, labels and selection beyond 100 OK")
    val dataHome=File(System.getenv("FUXI_NATIVE_TEST") ?: args.first(),"rime-stock").apply { mkdirs() }
    for((schema,code,wantedWord) in listOf(Triple(Scheme.English,"hello","hello"),Triple(Scheme.Wubi,"wqvb","你好"),
        Triple(Scheme.Pinyin,"nihao","你好"),Triple(Scheme.Natural,"nihk","你好"))) {
        val dir=NativeTables.prepare(dataHome,schema,{ File("app/src/main/assets/native/natural.txt").readText() },
            { File(raw,"fuxi_pinyin.fxd").inputStream().channel.use { it.map(FileChannel.MapMode.READ_ONLY,0,it.size()) } },
            { (if(schema==Scheme.Wubi) listOf("fuxi_wubi86.tsv","extra_wubi.tsv") else listOf("fuxi_english.tsv")).map { File(raw,it).inputStream() } })
        val live=RimeSession(dir,NativeTables.id(schema))
        val result=code.map { live.send(it.code,false) }.last()
        val order=result.preview?.words.orEmpty().map { it.text }
        println("Native $schema $code -> "+order.take(5))
        val pickAt=order.indexOf(wantedWord)
        check(pickAt>=0)
        val chosen=live.send(RimeSession.SELECT+pickAt,false)
        check(chosen.committed==wantedWord && chosen.input.isEmpty()) { chosen.toString() }
        check(live.send(code[0].code,true).input==code.take(1))
        check(live.send(0xff08,true).input.isEmpty())
        val prefix=StringBuilder()
        for(ch in code) {
            prefix.append(ch)
            check(live.send(ch.code,true).input==prefix.toString())
        }
        check(live.send(32,true).committed==wantedWord)
        check(live.send(code[0].code,true).input==code.take(1))
        check(live.send(RimeSession.CANCEL,true).input.isEmpty())
        if(schema==Scheme.Pinyin) {
            val firstPage="shi".map { live.send(it.code,false) }.last()
            check(!firstPage.last && firstPage.page==0 && firstPage.labels.size==7) { firstPage.toString() }
            val secondPage=live.send(RimeSession.NEXT,false)
            check(secondPage.page==1 && secondPage.preview!=firstPage.preview)
            check(live.send(RimeSession.HIGHLIGHT+2,false).selected==2)
            check(!live.send(RimeSession.DELETE+2,true).handled)
            check(live.send(RimeSession.PREVIOUS,true).page==0)
            check(live.send(RimeSession.CARET+1,true).caret==1)
            check(live.send(RimeSession.CANCEL,true).input.isEmpty())
            check(live.send(RimeSession.LANGUAGE,true).ascii)
            check(!live.send(RimeSession.LANGUAGE,true).ascii)
            println("Rime native pages, highlights, labels, caret, incognito and ascii_mode OK")
        }
        check(live.send(code[0].code,true).input==code.take(1))
        check(RimeSession(dir,NativeTables.id(schema)).send(code[1].code,true).input==code[1].toString())
    }
    check(FuxiEngine.lookup("nihao",Scheme.Pinyin,true).text=="你好")
    println("Pure Rime process_key, native selection, commit and input isolation OK")
    NativeRime.run("","","",false)
    println("OK")
}

private fun replayPrefixes(){
    // Query every prefix, including deletion and re-entry. Measure actual dictionary recall.
    for((scheme,keys,gold) in listOf(Triple(Scheme.Pinyin,"nihao","你好"),
        Triple(Scheme.Wubi,"qtdn","键盘布局"),Triple(Scheme.Natural,"aabidaer","阿比达尔"))){
        for(student in listOf(false,true)){
            val sequence=(1..keys.length).map { keys.take(it) } + listOf(keys.dropLast(1),keys)
            val frames=sequence.map { FuxiEngine.lookup(it,scheme,student) }
            val final=frames.last()
            check(final==frames[keys.lastIndex])
            val rank=final.words.indexOfFirst { it.text==gold }+1
            println("Replay $scheme student=$student frames=${frames.size} rank=$rank paths=${final.paths.size}")
            check(rank>0)
            frames.zip(sequence).forEach { (frame,typed) ->
                check(frame.paths.all { path -> path.joinToString("") { it.code }==typed })
            }
        }
    }
    val paths=FuxiEngine.lookup("nihao",Scheme.Pinyin,true)
    check(paths.paths.all { paths.tailScores[it]?.isFinite()==true })
}
