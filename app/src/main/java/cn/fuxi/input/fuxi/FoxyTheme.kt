package cn.fuxi.input.fuxi

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.CRC32

/** Static data only. Foxy app commands, scripts and external references are never invoked. */
internal object FoxyTheme {
    private val names=mapOf("backspace" to "⌫","delete" to "⌫","shift" to "⇧","return" to "↵",
        "enter" to "↵","space" to " ","spacebar" to " ","layoutnumpad" to "123","numpad" to "123",
        "layoutdefault" to "ABC","language" to "language","globe" to "language","comma" to "，",
        "period" to "。","decimal" to ".","add" to "+","subtract" to "-","multiply" to "*",
        "divide" to "/","equal" to "=","spacer" to "Spacer","symbols" to "符号")
    private fun tap(ref:String):String? {
        val key=ref.substringAfterLast('.').lowercase().removePrefix("kp_")
        return names[key] ?: key.takeIf { it.matches(Regex("[a-z0-9]")) }
    }
    fun archive(zip:ZipFile,stage:File):String? {
        val entries=zip.entries().asSequence().filterNot { it.isDirectory }.toList()
        val files=entries.filter { it.name.endsWith(".json",true) && it.size in 1L..524288L }
        val images=entries.filter { it.name.endsWith(".png",true) && it.size in 1L..65536L }
        if(files.isEmpty() && images.isEmpty())return null
        var left=2*1024*1024
        fun read(e:java.util.zip.ZipEntry):ByteArray {
            require(e.size<=left && e.method in listOf(0,8))
            val data=ByteArray(e.size.toInt())
            left-=data.size
            zip.getInputStream(e).use { input ->
                java.io.DataInputStream(input).readFully(data)
                require(input.read()==-1 && CRC32().apply { update(data) }.value==e.crc)
            }
            return data
        }
        var layout:JSONObject?=null
        val icons=JSONObject()
        for(e in files.sortedBy { !it.name.endsWith("default.json") }.take(12)){
            if(e.size>left)continue
            val raw=read(e).decodeToString().removePrefix("\uFEFF")
            if(!raw.contains("foxy."))continue
            val data=ResourcePacks.parseText(raw,true)
            if(data.optString("type")=="foxy.keyboard-layout" && layout==null)layout=data
            if(data.optString("type").startsWith("foxy.icon"))data.optJSONObject("icons")?.let { map ->
                for(key in map.keys())icons.put(key,map.get(key))
            }
        }
        if(layout==null && icons.length()==0 && images.none { tap(it.name.substringAfterLast('/').dropLast(4))!=null })return null
        val png=linkedMapOf<String,ByteArray>()
        for(e in images.take(40)){
            if(e.size>left)break
            png[e.name]=read(e)
        }
        return convert((layout ?: JSONObject()).apply { if(icons.length()>0)put("icons",icons) },stage,png)
    }

    fun convert(doc:JSONObject,stage:File,png:Map<String,ByteArray> = emptyMap()):String {
        val definitions=doc.optJSONObject("keys") ?: JSONObject()
        val pages=JSONObject()
        val aliases=mutableMapOf<String,String>()
        fun page(id:String,numeric:Boolean){
            val parts=doc.optJSONObject("layouts")?.optJSONObject(id)?.optJSONArray("sections") ?: return
            val rows=JSONArray()
            val seen=mutableSetOf<String>()
            fun row(keys:JSONArray,ratio:Double){
                val result=JSONArray()
                for(i in 0 until keys.length()){
                    val item=keys.optJSONObject(i) ?: JSONObject().put("ref",keys.optString(i))
                    val ref=item.optString("ref")
                    val def=definitions.optJSONObject(ref) ?: item
                    val override=item.optJSONObject("override") ?: item
                    val action=tap(def.optString("ref",ref)) ?: continue
                    if(action=="ABC" && !numeric)continue
                    val icon=override.optString("icon",def.optString("icon"))
                    if(icon.isNotBlank() && action!="ABC")aliases[icon]=action
                    val width=override.optDouble("weight",def.optDouble("weight",1.0)).coerceIn(.5,8.0)
                    result.put(JSONObject().put("tap",action).put("width",width))
                    seen.add(action)
                }
                if(result.length() in 1..14)rows.put(JSONObject().put("keys",result)
                    .put("inset",((1.0/ratio.coerceIn(.5,1.0)-1)*result.length()/2).coerceIn(0.0,3.0)))
                else if(result.length()>14)error("单行按键过多")
            }
            for(n in 0 until parts.length()){
                val part=parts.getJSONObject(n)
                if(part.optString("type")=="grid"){
                    val cells=part.getJSONArray("keys")
                    for(y in 0 until part.getInt("rows").coerceIn(0,7)){
                        val ordered=(0 until cells.length()).map { cells.getJSONObject(it) }
                            .filter { it.optInt("row")==y }.sortedBy { it.optInt("column") }
                        row(JSONArray(ordered),1.0)
                    }
                }else part.optJSONArray("rows")?.let { list ->
                    for(i in 0 until list.length()){
                        val r=list.optJSONObject(i)
                        row(r?.getJSONArray("keys") ?: list.getJSONArray(i),r?.optDouble("width",1.0) ?: 1.0)
                    }
                }
            }
            val required=if(numeric)"0123456789".map { it.toString() }+listOf("ABC","⌫","↵") else listOf(" ","⌫","↵","123")
            if(rows.length() in 1..7 && seen.containsAll(required))
                pages.put(if(numeric)"numbers" else "full",JSONObject().put("rows",rows))
        }
        page("default",false)
        page("numpad",true)
        val icons=JSONObject()
        val digest=MessageDigest.getInstance("SHA-256")
        fun add(name:String,bytes:ByteArray){
            val key=aliases[name] ?: tap(name) ?: return
            if(key=="ABC" || icons.has(key) || icons.length()>=11)return
            require(bytes.size in 1..65536)
            val file="icon"+icons.length()+".png"
            File(stage,file).writeBytes(bytes)
            digest.update(bytes)
            icons.put(key,file)
        }
        doc.optJSONObject("icons")?.let { map ->
            for(name in map.keys()){
                val value=map.optJSONObject(name)?.optString("src") ?: map.optString(name)
                if(value.startsWith("data:image/png;base64,"))add(name,Base64.decode(value.substringAfter(','),Base64.DEFAULT))
                else png[value]?.let { add(name,it) }
            }
        }
        for((path,bytes) in png)add(path.substringAfterLast('/').dropLast(4),bytes)
        require(icons.length()+pages.length()>0) { "未找到兼容的键盘行或 PNG 图标" }
        val out=JSONObject().put("api",2).put("version",1)
        if(pages.length()>0)out.put("pages",pages)
        if(icons.length()>0)out.put("pattern",JSONObject().put("icons",icons))
        val hash=digest.digest(out.toString().toByteArray()).take(10).joinToString("") { "%02x".format(it.toInt() and 255) }
        File(stage,"pack.json").writeText(out.put("id","foxy-$hash").toString())
        return "小狐狸 · "+pages.length()+" 页 · "+icons.length()+" 个图标。缺省项使用内置样式，未导入应用命令与脚本。"
    }
}
