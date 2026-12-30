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

/** Only in-flight work needs an identity. Never persist or export it. */
internal class SuggestionConsent {
    @Volatile private var generation = Any()
    fun changed() { generation = Any() }

    class Ticket internal constructor(private val current: () -> Boolean) {
        fun valid() = current()
    }

    fun capture(allowed: () -> Boolean): Ticket? {
        val expected = generation
        if (!allowed()) return null
        return Ticket { allowed() && generation === expected }
    }
}

internal object CloudProtocol {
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

// No editor identifiers, raw codes or generated text cross this boundary.
internal object CandidateRank {
    fun enabled(mode:String,grant:Boolean,personal:Boolean,length:Int,threshold:Int)=
        grant && personal && (mode=="llm" || mode=="auto" && length>=threshold.coerceIn(8,128))

    fun context(text:String):String {
        val line=text.substringAfterLast('\n').substringAfterLast('\r')
        return line.substring(line.offsetByCodePoints(line.length,-minOf(128,line.codePointCount(0,line.length))))
            .trimStart { Character.isLowSurrogate(it) }
    }

    private val special=setOf("raw","path","whole","cloud")
    fun slots(words:List<Segment>)=words.indices.asSequence().filter {
        val w=words[it]
        w.scheme !in special && w.text.length in 1..32 &&
            w.text.all { ch -> ch in '一'..'鿿' || ch in '㐀'..'䶿' }
    }.take(8).toList()

    fun endpoint(chat:String):String {
        val source=CloudProtocol.endpoint(chat)
        require(source.endsWith("/chat/completions"))
        return source.removeSuffix("/chat/completions")+"/completions"
    }

    fun prefix(text:String)=context(text).ifEmpty { "\n" }

    fun request(model:String,left:String,values:List<String>):String {
        require(values.size in 2..8)
        return JSONObject().put("model",model).put("prompt",JSONArray(values.map { prefix(left)+it }))
            .put("echo",true).put("logprobs",1).put("max_tokens",0).put("temperature",0).toString()
    }

    suspend fun resolve(words:List<Segment>,left:String,current:()->Boolean,timeout:Long=2600,
                        fetch:suspend ()->String):List<Segment>? {
        if(!current())return null
        return try {
            val raw=kotlinx.coroutines.withTimeoutOrNull(timeout){ fetch() } ?: return null
            if(current())reorder(words,left,raw) else null
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
          catch(_:Exception){null}
    }

    // Legacy Completions echo. Reject a token straddling the prefix rather than
    // charging candidate A for context bytes that candidate B did not score.
    fun reorder(words:List<Segment>,left:String,response:String):List<Segment> {
        val ids=slots(words)
        val prefix=prefix(left)
        val rows=JSONObject(response).getJSONArray("choices")
        require(ids.size>=2 && rows.length()==ids.size)
        val scores=DoubleArray(ids.size){Double.NaN}
        for(i in ids.indices){
            val row=rows.getJSONObject(i)
            val index=row.get("index") as Int
            require(index in ids.indices && scores[index].isNaN())
            val expected=prefix+words[ids[index]].text
            require(row.get("text")==expected)
            val logs=row.getJSONObject("logprobs")
            val tokens=logs.getJSONArray("tokens")
            val probs=logs.getJSONArray("token_logprobs")
            require(tokens.length()==probs.length() && tokens.length() in 2..512)
            var offset=0
            var sum=0.0
            var count=0
            for(j in 0 until tokens.length()){
                val token=tokens.get(j) as String
                require(token.isNotEmpty() && expected.startsWith(token,offset))
                if(offset>=prefix.length){
                    sum+=probability(probs.get(j))
                    count++
                }else require(offset+token.length<=prefix.length)
                offset+=token.length
            }
            require(count>0 && offset==expected.length && sum.isFinite())
            scores[index]=sum/count
        }
        val order=ids.indices.sortedByDescending { scores[it] }
        return words.toMutableList().apply { ids.forEachIndexed { i,id -> this[id]=words[ids[order[i]]] } }
    }
}

private fun probability(value:Any)=(value as Number).toDouble().also { require(it.isFinite() && it<=0) }

internal object NextWordLlm {
    fun request(model:String,left:String)=JSONObject().put("model",model)
        .put("prompt",CandidateRank.prefix(left)).put("temperature",0)
        .put("max_tokens",4).put("logprobs",5).put("echo",false).toString()

    // Top-k continuations at each step are conditioned only on the actual greedy path.
    // Use the installed lexicon for multi-character boundaries, never commit a free-form reply.
    fun parse(response:String,known:(String)->Boolean):List<String> {
        val rows=JSONObject(response).getJSONArray("choices")
        require(rows.length()==1)
        val logs=rows.getJSONObject(0).getJSONObject("logprobs")
        val tokens=logs.getJSONArray("tokens")
        val probs=logs.getJSONArray("token_logprobs")
        val top=logs.getJSONArray("top_logprobs")
        require(tokens.length() in 1..4 && tokens.length()==probs.length() && top.length()==tokens.length())
        val scores=mutableMapOf<String,Double>()
        var path=""
        var sum=0.0
        val han=Regex("[一-鿿㐀-䶿]{1,6}")
        for(i in 0 until tokens.length()){
            val options=top.getJSONObject(i)
            require(options.length() in 1..5)
            for(token in options.keys()){
                val score=(sum+probability(options.get(token)))/(i+1)
                val word=path+token
                if(token.isNotEmpty() && han.matches(word) && (word.length==1 || known(word)))
                    scores[word]=maxOf(scores[word] ?: Double.NEGATIVE_INFINITY,score)
            }
            val next=tokens.get(i) as String
            sum+=probability(probs.get(i))
            if(next.isEmpty() || !han.matches(path+next))break
            path+=next
        }
        return scores.keys.sortedByDescending { scores[it]!! }.take(8).also { require(it.isNotEmpty()) }
    }
}

/** Two independent jobs may finish in either order. Only permute surviving
 * original segments; leave cloud insertions and unrelated slots untouched. */
internal class RankedMenu(val base:Choices,priorities:Priorities?=null){
    // Mirror focusWords: never move across a decoder boundary. Keep the
    // original scheme, correction slots and the decoded sentence intact.
    val eligible:List<Segment> by lazy {
        val target=base.sentence.lastOrNull()
        // Short Wubi codes share slots with completions. Keep native shortcut order.
        if(target==null || target.code.isEmpty() ||
            (target.scheme=="wubi86" && target.code.length<4))emptyList() else {
            val exact=base.words.filter { it.code==target.code && it.scheme==target.scheme && it !in base.alternatives }
            CandidateRank.slots(exact).map { exact[it] }.filterNot { priorities?.explicit(it)==true }
        }
    }
    private var augmented=base
    private var order:List<Segment>?=null
    var shown=base
        private set
    fun cloud(menu:Choices):Choices { augmented=menu;return merge() }
    fun rank(words:List<Segment>):Choices {
        require(words.size==eligible.size && eligible.all { original -> words.count { it===original }==1 })
        order=words
        return merge()
    }
    private fun merge():Choices {
        val ranked=order ?: return augmented.also { shown=it }
        val slots=augmented.words.indices.filter { i -> eligible.any { it===augmented.words[i] } }
        val retained=ranked.filter { word -> slots.any { augmented.words[it]===word } }
        if(retained.size!=slots.size)return shown
        val words=augmented.words.toMutableList()
        slots.forEachIndexed { i,id -> words[id]=retained[i] }
        return augmented.copy(words=words).also { shown=it }
    }
}
