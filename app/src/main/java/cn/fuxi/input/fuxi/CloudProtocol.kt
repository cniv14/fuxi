package cn.fuxi.input.fuxi

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal data class CloudPreset(val title:String,val endpoint:String,val model:String)
internal val providers=listOf(
    CloudPreset("通义千问","https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions","qwen-plus"),
    CloudPreset("DeepSeek","https://api.deepseek.com/chat/completions","deepseek-v4-flash"),
    CloudPreset("OpenAI","https://api.openai.com/v1/chat/completions","gpt-4o-mini"),
    CloudPreset("自定义","","")
)

internal object CloudProtocol {
    // Match /v1/scheme before uploading or opening a destination for overwrite.
    fun hasSchemeHeader(data:ByteArray)=data.size>=4 && data[0].toInt()==0x50 &&
        data[1].toInt()==0x4b && data[2].toInt()==3 && data[3].toInt()==4

    // Copying from chat can append a zero-width space after the port.
    // Only normalize the address and username; never change passwords.
    fun syncUser(input:String)=input.filterNot { it in "\u200b\u200c\u200d\u2060\ufeff" }
        .map { if(it in '！'..'～') it-0xfee0 else it }.joinToString("").trim()

    fun syncRoot(input:String):String {
        val raw=buildString {
            for(c in input) when(c) {
                in "\u200b\u200c\u200d\u2060\ufeff" -> Unit
                '。' -> append('.')
                in '！'..'～' -> append(c-0xfee0)
                else -> append(c)
            }
        }.trim()
        val clean=(if("://" in raw) raw else "https://$raw").replace(Regex("(?i)/v1(?:/account)?/?$"),"")
        require('*' !in clean) { "请输入完整 IP 地址或域名，不能含星号" }
        val message="请填写 HTTPS 根地址，例如 https://192.0.2.41:8788"
        require(clean.matches(Regex("""(?i:https)://(?:[a-zA-Z0-9.-]+|\[[0-9a-fA-F:.]+\])(?::[0-9]{1,5})?/?"""))) { message }
        val uri=try { URI(clean) } catch(_:java.net.URISyntaxException) { error(message) }
        val host=requireNotNull(uri.host) { message }
        require(uri.port==-1 || uri.port in 1..65535) { "端口范围为 1–65535" }
        if(host.all { it.isDigit() || it=='.' }) {
            val parts=host.split('.')
            require(parts.size==4 && parts.all { it.toIntOrNull()?.let { n -> n in 0..255 && n.toString()==it }==true }) {
                "请填写完整的四段 IPv4 地址"
            }
        }
        val port=if(uri.port==-1 || uri.port==443) "" else ":"+uri.port
        return "https://"+host.lowercase()+port
    }
    fun endpoint(value:String):String {
        val uri=URI(value.trim())
        require(uri.scheme=="https" && uri.host!=null && uri.userInfo==null &&
            uri.rawQuery==null && uri.rawFragment==null && uri.path.endsWith("/chat/completions")) {
            "请填写以 /chat/completions 结尾的 HTTPS 地址"
        }
        return uri.toASCIIString()
    }
    fun eligible(code:String,enabled:Boolean,personal:Boolean,latin:Boolean)=
        enabled && personal && !latin && code.matches(Regex("[a-z]{3,48}"))
    fun request(model:String,code:String,schemes:List<String>):String {
        require(eligible(code,true,true,false))
        val instruction="中文输入法候选生成。依据指定编码方案把整段编码转为最自然的中文，允许混输和改正误切分。只返回一至三个不同的中文候选，每行一个，不要解释、编号或标点。"
        val messages=JSONArray()
            .put(JSONObject().put("role","system").put("content",instruction))
            .put(JSONObject().put("role","user").put("content",schemes.joinToString("+")+"\n"+code))
        return JSONObject().put("model",model).put("messages",messages)
            .put("max_tokens",96).put("stream",false).apply {
                if(model.startsWith("deepseek-v4")) put("thinking",JSONObject().put("type","disabled"))
            }.toString()
    }
    fun parse(json:String,code:String):List<Segment> {
        val content=JSONObject(json).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        return content.lines().map { it.trim() }.filter { it.length in 1..minOf(32,code.length*2) &&
            it.all { c -> c in '㐀'..'䶿' || c in '一'..'鿿' } }.distinct().take(3).map { Segment(it,code,"cloud") }
    }
}
