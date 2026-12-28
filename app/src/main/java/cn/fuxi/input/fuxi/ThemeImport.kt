package cn.fuxi.input.fuxi

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Deliberately not a YAML interpreter. Consume only literal, indented color tables. */
internal object ThemeImport {
    fun convert(input:File,stage:File):String {
        require(input.length() in 1..524288L) { "请选择伏羲主题 ZIP、配色 JSON 或同文主题 YAML（512 KiB 内）" }
        return convertText(input.readBytes().decodeToString(throwOnInvalidSequence=true),stage)
    }
    fun convertText(raw:String,stage:File):String {
        val bytes=raw.toByteArray()
        val text=raw.removePrefix("\uFEFF").trim()
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).take(10).joinToString("") { "%02x".format(it.toInt() and 255) }
        val out=JSONObject().put("api",2).put("version",1)
        val themes=JSONArray()
        val report=if(text.startsWith("{")){
            if(text.contains("foxy.")){
                val doc=ResourcePacks.parseText(text,true)
                val type=doc.optString("type")
                if(type=="foxy.keyboard-layout" || type.startsWith("foxy.icon"))return FoxyTheme.convert(doc,stage)
            }
            require(bytes.size<=32768)
            val json=ResourcePacks.parseText(text)
            if(json.has("api")){
                File(stage,"pack.json").writeText(text)
                return "已读取伏羲主题清单。含素材的主题请导入 ZIP。"
            }
            require(json.optString("format")=="fuxi.v1") { "无法识别配色 JSON" }
            val colors=ThemeSpec.decode(text).colors
            themes.put(InterfaceTheme("原配色",colors).json())
            out.put("id","fuxi-$hash")
            "已转换伏羲九色配色。渐变强度沿用本机设置。"
        }else{
            val groups=linkedMapOf<String,MutableMap<String,String>>()
            var area=""
            var group=""
            var style=false
            var keys=false
            val letters=StringBuilder()
            val literal=Regex("""([a-z_]+):\s*['"]?0[xX]([a-fA-F0-9]{6}|[a-fA-F0-9]{8})['"]?""")
            val tap=Regex("""-\s*\{\s*click:\s*['"]?([a-z])['"]?\s*[,}]""")
            for(raw in text.lineSequence()){
                require(raw.length<=4096) { "同文主题行过长" }
                val line=raw.substringBefore('#').trimEnd()
                if(line.isBlank())continue
                val value=line.trimStart()
                when(line.length-value.length){
                    0->{area=value;group="";keys=false;if(area=="style:")style=true}
                    2->{
                        group=value.removeSuffix(":")
                        keys=false
                        if(area=="preset_color_schemes:" && value.endsWith(":") && group.matches(Regex("[一-鿿A-Za-z0-9_-]{1,24}"))){
                            require(groups.size<128 && group !in groups)
                            groups[group]=mutableMapOf()
                        }
                    }
                    4->if(area=="preset_color_schemes:"){
                        val colors=groups[group] ?: continue
                        val (_,field,hex)=literal.matchEntire(value)?.groupValues ?: continue
                        if(field.endsWith("_color"))colors[field]="#"+hex.takeLast(6)
                    }else if(area=="preset_keyboards:" && group=="qwerty"){
                        if(!value.startsWith("-"))keys=value=="keys:"
                        if(keys)tap.find(value)?.takeIf { it.range.first==0 }?.let { letters.append(it.groupValues[1]) }
                    }
                }
            }
            require(style && groups.isNotEmpty()) { "未识别主题。支持伏羲 ZIP、配色 JSON 和同文原始 YAML" }
            for((name,c) in groups){
                val bg=c["back_color"] ?: continue
                val ink=c["candidate_text_color"] ?: c["text_color"] ?: continue
                val focus=c["hilited_candidate_back_color"] ?: c["hilited_back_color"] ?: bg
                val accent=c["hilited_text_color"] ?: ink
                val comment=c["comment_text_color"] ?: ink
                val day=listOf(c["keyboard_back_color"] ?: bg,bg,ink,focus,accent,comment,accent,ink,c["text_color"] ?: ink)
                if(themes.length()==0 && "key_back_color" in c){
                    out.put("keys",JSONObject().put("face",c.getValue("key_back_color")).put("ink",c["key_text_color"] ?: ink)
                        .put("pressed",c["hilited_key_back_color"] ?: focus).put("pressedInk",c["hilited_key_text_color"] ?: ink).put("radius",8))
                }
                themes.put(JSONObject().put("name",name).put("day",JSONArray(day)))
                if(themes.length()==16)break
            }
            require(themes.length()>0) { "同文配色缺少可读取的 0xRRGGBB 背景或文字色" }
            val standard=letters.toString()=="qwertyuiopasdfghjklzxcvbnm"
            if(standard)out.put("pages",JSONObject().put("full",JSONObject().put("preset","qwerty")))
            out.put("id","trime-$hash")
            "同文 · 配色 "+themes.length()+"/"+groups.size+(if(out.has("keys"))" · 首套键帽" else "")+
                (if(standard)" · 标准 26 键" else " · 沿用本机布局")+"。不转换自定义动作、脚本、透明度、字体与图片。"
        }
        File(stage,"pack.json").writeText(out.put("themes",themes).toString())
        return report
    }
}
