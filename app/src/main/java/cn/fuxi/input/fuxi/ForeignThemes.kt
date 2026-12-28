package cn.fuxi.input.fuxi

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** Read a bounded subset of foreign themes in memory. Never extract archive paths. */
internal object ForeignThemes {
    private val stylePath=Regex("""styles/[^/]+/main[.]lua""")
    private val title=Regex("""name\s*=\s*["']([一-鿿A-Za-z0-9 _-]{1,24})["']""")
    private val literal=Regex("""(background|text_color)\s*=\s*0[xX]([0-9a-fA-F]{8}|[0-9a-fA-F]{6}),?""")
    private val letter=Regex("""\{\s*click\s*=\s*["']([a-z])["']\s*[,}]""")
    private val digit=Regex("""\{\s*click\s*=\s*"([2-9])"\s*,\s*label\s*=\s*"([2-9]) ([A-Z]{3,4})"\s*[,}]""")

    fun convert(zip:ZipFile,stage:File):String {
        val entries=zip.entries().asSequence().filterNot { it.isDirectory }.associateBy { it.name }
        var remaining=2*1024*1024
        fun read(path:String):String {
            val e=entries.getValue(path)
            require(e.method in listOf(0,8) && e.size in 1L..minOf(remaining,524288).toLong())
            val bytes=ByteArray(e.size.toInt())
            remaining-=bytes.size
            zip.getInputStream(e).use { input ->
                var at=0
                while(at<bytes.size){
                    val n=input.read(bytes,at,bytes.size-at)
                    require(n>0)
                    at+=n
                }
                require(input.read()==-1 && CRC32().apply { update(bytes) }.value==e.crc)
            }
            return bytes.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF")
        }
        val roots=entries.keys.filter { it.substringAfterLast('/')=="main.lua" }
            .map { it.removeSuffix("main.lua") }.filter { root ->
                entries.keys.any { it.startsWith(root) && stylePath.matches(it.removePrefix(root)) }
            }
        if(roots.isEmpty()){
            FoxyTheme.archive(zip,stage)?.let { return it }
            val yaml=entries.keys.filter { it.endsWith(".yaml",true) || it.endsWith(".yml",true) }
                .filterNot { it.contains(".custom.") || "/build/" in "/"+it }
            val path=yaml.singleOrNull() ?: yaml.singleOrNull { it.substringAfterLast('/')=="trime.yaml" }
                ?: error("请选择单个同文 YAML 或含一个中文兔主题的 ZIP")
            return ThemeImport.convertText(read(path),stage)
        }
        val root=roots.singleOrNull() ?: error("一个 ZIP 只支持一个中文兔主题")
        val main=lines(read(root+"main.lua"))
        val themeName=name(main) ?: "中文兔"
        val styleName=Regex("""style\s*=\s*["']([一-鿿A-Za-z0-9 _-]{1,48})["']""")
        val preferred=main.firstNotNullOfOrNull { styleName.matchEntire(it)?.groupValues?.get(1) }
        require(preferred!=null || main.any { it=="style_base = {" || it=="keyboards = {" }) { "未识别中文兔主清单" }
        val styles=entries.keys.filter { it.startsWith(root) && stylePath.matches(it.removePrefix(root)) }
            .sortedWith(compareBy<String> { it!=root+"styles/"+preferred+"/main.lua" }.thenBy { it })
        val out=JSONObject().put("api",2).put("version",1)
        val themes=JSONArray()
        val names=mutableSetOf<String>()
        for(path in styles.take(32)){
            val lines=lines(read(path))
            val values=colors(lines)
            val bg=values["background"] ?: values["candidate.background"] ?: continue
            val ink=values["candidate.text_color"] ?: values["key.text_color"] ?: continue
            val face=values["key.background"] ?: bg
            val pressed=values["key.pressed.background"] ?: face
            val accent=values["key.pressed.text_color"] ?: ink
            val label=name(lines) ?: "配色"+(themes.length()+1)
            if(!names.add(label))continue
            val day=listOf(bg,values["candidate.background"] ?: bg,ink,pressed,accent,ink,ink,ink,ink)
            themes.put(JSONObject().put("name",label).put("day",JSONArray(day)))
            if(themes.length()==1 && "key.background" in values){
                out.put("keys",JSONObject().put("face",face).put("pressed",pressed).put("radius",8)
                    .put("ink",values["key.text_color"] ?: ink).put("pressedInk",accent))
            }
            if(themes.length()==16)break
        }
        require(themes.length()>0) { "中文兔主题未找到可转换的字面量配色" }
        out.put("themes",themes)
        val pages=JSONObject()
        fun rows(file:String):String {
            val path=root+"keyboards/"+file+".lua"
            if(path !in entries)return ""
            return lines(read(path)).dropWhile { !it.matches(Regex("""rows\s*=\s*\{""")) }
                .drop(1).takeWhile { !it.startsWith("}") }.joinToString("\n")
        }
        if(letter.findAll(rows("qwerty26")).joinToString("") { it.groupValues[1] }=="qwertyuiopasdfghjklzxcvbnm"){
            pages.put("full",JSONObject().put("preset","qwerty"))
            pages.put("minimal26",JSONObject().put("preset","qwerty"))
        }
        val groups=digit.findAll(rows("t9")).map { it.groupValues.drop(1).joinToString("") }.toList()
        if(groups==listOf("22ABC","33DEF","44GHI","55JKL","66MNO","77PQRS","88TUV","99WXYZ"))
            pages.put("minimal9",JSONObject().put("preset","nine"))
        if(pages.length()>0)out.put("pages",pages)
        val hash=MessageDigest.getInstance("SHA-256").digest((themeName+out.toString()).toByteArray())
            .take(10).joinToString("") { "%02x".format(it.toInt() and 255) }
        File(stage,"pack.json").writeText(out.put("id","rabbit-$hash").toString())
        return "中文兔 · $themeName · 配色 "+themes.length()+"/"+styles.size+" · 原生布局 "+pages.length()+
            " 页。仅转换静态颜色、首套键帽与标准键列。忽略动态脚本、服务配置、图片、自定义动作和尺寸。"
    }

    private fun lines(raw:String):List<String> {
        val result=mutableListOf<String>()
        for(line in raw.lineSequence()){
            require(line.length<=8192 && result.size<16384)
            if(line.trimStart().startsWith("--"))continue
            val text=line.substringBefore("--").trimEnd()
            if(text.isEmpty())continue
            if(text.startsWith("ai_config") || text.startsWith("asr_config"))break
            result.add(text)
        }
        return result
    }
    private fun name(lines:List<String>)=lines.take(12).firstNotNullOfOrNull {
        title.matchEntire(it)?.groupValues?.get(1)?.trim()?.replace(' ','_')?.takeIf(String::isNotEmpty)
    }
    private fun colors(lines:List<String>):Map<String,String> {
        val values=mutableMapOf<String,String>()
        var block=""
        var pressed=false
        for(raw in lines){
            val text=raw.trimStart()
            val indent=raw.length-text.length
            if(indent==0){
                block=when(text.replace(" ","")){
                    "key={"->"key."
                    "candidate={"->"candidate."
                    else->""
                }
                pressed=false
            }
            if(indent==4)pressed=text.replace(" ","")=="pressed={"
            val prefix=when {
                indent==0->""
                block.isEmpty()->continue
                indent==4->block
                indent==8 && pressed->block+"pressed."
                else->continue
            }
            val match=literal.matchEntire(text) ?: continue
            values[prefix+match.groupValues[1]]="#"+match.groupValues[2].takeLast(6)
        }
        return values
    }
}
