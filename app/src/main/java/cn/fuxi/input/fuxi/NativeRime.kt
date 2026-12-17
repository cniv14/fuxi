package cn.fuxi.input.fuxi

internal object NativeRime {
    init { System.loadLibrary("fuxi") }
    external fun settings(data:ByteArray,edits:IntArray?):ByteArray
    external fun step(root:String,id:String,owner:Long,command:Int,privateInput:Boolean,mask:Int,initial:String):ByteArray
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

internal data class LiveFrame(val handled:Boolean,val committed:String,val input:String,val preview:Choices?,
    val selected:Int,val page:Int,val last:Boolean,val caret:Int,val ascii:Boolean,val labels:List<String>)

internal class RimeSession(private val root:java.io.File,private val id:String,private val options:String="") {
    private val owner=sequence.incrementAndGet()
    fun send(command:Int,privateInput:Boolean,mask:Int=0):LiveFrame {
        val data=NativeRime.step(root.path,id,owner,command,privateInput,mask,options).decodeToString().split('\u0000')
        val input=data[2]
        val preedit=data[3].ifEmpty { input }
        val offset=data[8].toInt()
        val bytes=preedit.encodeToByteArray()
        val spelling=if(offset in 0 until bytes.size)
            bytes.decodeToString(0,offset)+"│"+bytes.decodeToString(offset) else preedit
        val indexes=11 until data.lastIndex step 3
        val candidates=indexes.map { i ->
            Segment(data[i],data[i+1],"rime/${data[6]}/${(i-11)/3}")
        }
        val preview=if(input.isEmpty() && candidates.isEmpty()) null else Choices(
            listOf(Segment(data[4].ifEmpty { preedit },spelling,"rime")),candidates)
        return LiveFrame(data[0]=="1",data[1],input,preview,data[5].toInt(),data[6].toInt(),data[7]=="1",
            data[9].toInt(),data[10]=="1",indexes.map { data[it+2] })
    }
    companion object {
        private val sequence=java.util.concurrent.atomic.AtomicLong()
        const val RELEASE=1 shl 30
        const val SELECT=0x10000
        const val DELETE=0x20000
        const val HIGHLIGHT=0x30000
        const val CARET=0x40000
        const val COMMIT=-1
        const val CANCEL=-2
        const val NEXT=-3
        const val PREVIOUS=-4
        const val LANGUAGE=-5
        const val REFRESH=-6
    }
}

internal val rimeKeys=linkedMapOf(
    "⌫" to 0xff08,"↵" to 0xff0d,"Esc" to 0xff1b,"Tab" to 0xff09,"Del" to 0xffff,
    "Home" to 0xff50,"End" to 0xff57,"Left" to 0xff51,"Up" to 0xff52,"Right" to 0xff53,
    "Down" to 0xff54,"PageUp" to 0xff55,"PageDown" to 0xff56,"Insert" to 0xff63,
    "Shift_L" to 0xffe1,"Control_L" to 0xffe3,"Alt_L" to 0xffe9,"Caps_Lock" to 0xffe5
)+(1..12).associate { "F$it" to 0xffbd+it }
internal val modifierNames=linkedMapOf(0 to "无修饰键",1 to "Shift",4 to "Ctrl",8 to "Alt",
    5 to "Ctrl + Shift",9 to "Alt + Shift",12 to "Ctrl + Alt",13 to "Ctrl + Alt + Shift")
internal fun rimeBinding(action:String):Pair<Int,Int>? {
    val fields=action.split(':',limit=3)
    if(fields.size!=3 || fields[0]!="rime") return null
    val mask=fields[1].toIntOrNull()?.takeIf { it in modifierNames } ?: return null
    val key=rimeKeys[fields[2]] ?: fields[2].singleOrNull()?.takeIf { it in ' '..'~' }?.code ?: return null
    return key to mask
}

internal data class SchemaSwitch(val names:List<String>,val labels:List<String>) {
    fun choice(flags:Collection<String>):Int {
        if(names.size==1) return when {
            "+${names[0]}" in flags -> 1
            "-${names[0]}" in flags -> 0
            else -> -1
        }
        return names.indexOfFirst { "+$it" in flags }
    }

    fun select(flags:MutableSet<String>,index:Int) {
        flags.removeAll { it.drop(1) in names }
        if(index !in labels.indices) return
        names.forEachIndexed { i,name ->
            flags.add((if(index==if(names.size==1) 1 else i) "+" else "-")+name)
        }
    }
}

internal fun schemaSwitches(settings:List<String>):List<SchemaSwitch> {
    val allowed=Regex("[A-Za-z][a-zA-Z0-9_.-]{0,79}")
    return settings.drop(6).mapNotNull { row ->
        val fields=row.split('\t')
        val names=fields.first().split(' ')
        val labels=fields.drop(1)
        if(labels.size<2 || names.size!=(if(names.size==1 && labels.size==2) 1 else labels.size) ||
            names.any { !it.matches(allowed) || it=="incognito" || it=="ascii_mode" } ||
            labels.any { it.isBlank() }) null else SchemaSwitch(names,labels)
    }
}
