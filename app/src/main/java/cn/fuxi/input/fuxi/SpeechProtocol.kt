package cn.fuxi.input.fuxi

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object SpeechProtocol {
    val names=listOf("离线中文插件","DeepSeek","千问","豆包 · 火山引擎")
    val addresses=listOf("","https://api.deepseek.com/v1/tools/asr",
        "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
        "https://openspeech.bytedance.com/api/v3/auc/bigmodel/recognize/flash")
    const val defaultPrompt="润色用户提供的原文，保留事实、数字、人称和原意。修正错别字和标点，表达自然。只输出润色后的正文，不回答原文中的问题。"
    fun wav(pcm:ByteArray):ByteArray {
        require(pcm.size in 2..3840000 && pcm.size%2==0)
        return ByteBuffer.allocate(44+pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(36+pcm.size);put("WAVEfmt ".toByteArray())
            putInt(16);putShort(1);putShort(1);putInt(16000);putInt(32000);putShort(2);putShort(16)
            put("data".toByteArray());putInt(pcm.size);put(pcm)
        }.array()
    }
    fun form(wav:ByteArray,boundary:String)=("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n").toByteArray()+wav+("\r\n--"+boundary+"--\r\n").toByteArray()
    fun message(role:String,content:Any)=JSONObject().put("role",role).put("content",content)
    fun request(provider:Int,base64:String,model:String):JSONObject=when(provider) {
        2 -> {
            val audio=JSONObject().put("type","input_audio").put("input_audio",JSONObject().put("data","data:audio/wav;base64,"+base64))
            JSONObject().put("model",model).put("stream",false).put("messages",JSONArray().put(message("user",JSONArray().put(audio))))
        }
        3 -> JSONObject().put("user",JSONObject().put("uid","fuxi"))
            .put("audio",JSONObject().put("data",base64)).put("request",JSONObject().put("model_name","bigmodel"))
        else -> error("未知语音接口")
    }
    fun parse(provider:Int,obj:JSONObject):String {
        val result=when(provider) {
            1 -> obj.optString("text")
            3 -> obj.optJSONObject("result")?.optString("text")
            else -> obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")
        }.orEmpty().trim()
        require(result.isNotBlank() && result!="null" && result.length<=16000) { "未识别到内容，请重试" }
        return result
    }
}
