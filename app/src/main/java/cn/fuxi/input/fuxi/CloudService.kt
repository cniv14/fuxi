package cn.fuxi.input.fuxi

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*

internal object CloudService {
    // In-memory service health only, bound to a single consent generation.
    var rankStatus:Pair<String,Boolean>?=null
    var predictStatus:Pair<String,Boolean>?=null
    private val requests=Dispatchers.IO.limitedParallelism(2)
    private const val alias="cn.fuxi.cloud"
    private fun secret(create:Boolean):SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias,null) as? SecretKey)?.let { return it }
        check(create)
        val spec=KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance("AES","AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    fun save(p:FuxiPrefs,url:String,model:String,key:String) {
        val endpoint=CloudProtocol.endpoint(url)
        require(model.isNotBlank() && model.length<=128)
        val token=if(key.isEmpty() && endpoint==p.string("cloud_url") && p.string("cloud_key").isNotEmpty())
            p.string("cloud_key")
        else {
            require(key.isNotBlank() && key.all { it.code in 33..126 }) { "请输入此地址的 API 密钥" }
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,secret(true))
            cipher.updateAAD(endpoint.toByteArray())
            Base64.encodeToString(cipher.iv+cipher.doFinal(key.toByteArray()),Base64.NO_WRAP)
        }
        p.store.edit().putString("cloud_url",endpoint).putString("cloud_model",model)
            .putString("cloud_key",token).putBoolean("cloud_on",false).apply()
    }
    fun model(p:FuxiPrefs)=if(p.string("cloud_key")=="@default" && p.string("cloud_model").isEmpty())
        AiProfiles(p.context).model() else p.string("cloud_model")
    fun link(p:FuxiPrefs){
        val profiles=AiProfiles(p.context)
        val url=CloudProtocol.endpoint(profiles.url())
        profiles.token("default",url)
        p.store.edit().putString("cloud_url",url).remove("cloud_model")
            .putString("cloud_key","@default").putBoolean("cloud_on",false).apply()
    }
    fun clear(p:FuxiPrefs) {
        p.store.edit().remove("cloud_key").remove("cloud_url").remove("cloud_model").remove("cloud_on").apply()
    }

    private val consent=SuggestionConsent()
    fun enableSuggestions(p:FuxiPrefs, enabled:Boolean) {
        consent.changed()
        p.set("cloud_on",enabled)
    }
    fun ticket(p:FuxiPrefs, test:Boolean=false)=consent.capture {
        p.flag("cloud_on",false) && !p.flag("private",false) && (test || !p.pure)
    }

    suspend fun suggest(p:FuxiPrefs,code:String,schemes:List<String>,ticket:SuggestionConsent.Ticket):List<Segment> = withContext(requests) {
        check(ticket.valid())
        val url=CloudProtocol.endpoint(p.string("cloud_url"))
        val saved=p.string("cloud_key")
        val key=if(saved=="@default")AiProfiles(p.context).token("default",url) else {
            val data=Base64.decode(saved,Base64.NO_WRAP)
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,secret(false),GCMParameterSpec(128,data.copyOfRange(0,12)))
            cipher.updateAAD(url.toByteArray())
            cipher.doFinal(data,12,data.size-12).decodeToString()
        }
        val payload=CloudProtocol.request(model(p),code,schemes)
        val response=post(url,key,payload,false,ticket::valid)
        check(ticket.valid())
        CloudProtocol.parse(response,code)
    }

    suspend fun rank(p:FuxiPrefs,grant:String,context:String,words:List<Segment>):String = withContext(requests) {
        val profiles=AiProfiles(p.context)
        val slot=profiles.rankSlot
        val url=CloudProtocol.endpoint(profiles.url(slot))
        val model=profiles.model(slot)
        val key=profiles.token(slot,url)
        val payload=CandidateRank.request(model,context,CandidateRank.slots(words).map { words[it].text })
        post(CandidateRank.endpoint(url),key,payload,true){
            profiles.rankGrant==grant && profiles.rankSlot==slot && profiles.url(slot)==url &&
                profiles.model(slot)==model && p.student && !p.flag("private",false) &&
                CandidateRank.enabled(p.string("rank_mode"),true,true,context.codePointCount(0,context.length),p.number("rank_limit",48))
        }
    }

    suspend fun predict(p:FuxiPrefs,grant:String,left:String,modelWords:NextTransformer?):List<String> = withContext(requests){
        val ai=AiProfiles(p.context)
        val slot=ai.predictSlot
        val url=CloudProtocol.endpoint(ai.url(slot))
        val model=ai.model(slot)
        val key=ai.token(slot,url)
        NextWordLlm.parse(post(CandidateRank.endpoint(url),key,NextWordLlm.request(model,left),true){
            ai.predictGrant==grant && ai.predictSlot==slot && ai.url(slot)==url && ai.model(slot)==model &&
                p.flag("next_enabled") && !p.flag("private",false) &&
                CandidateRank.enabled(p.string("predict_mode"),true,true,left.codePointCount(0,left.length),p.number("predict_limit",48))
        },{ word -> modelWords?.knownWord(word) ?: false })
    }

    private suspend fun post(url:String,key:String,payload:String,ranking:Boolean,allowed:()->Boolean):String {
        return send(URL(url).openConnection() as HttpsURLConnection,key,payload,ranking,allowed)
    }

    internal suspend fun send(connection:HttpsURLConnection,key:String,payload:String,ranking:Boolean,allowed:()->Boolean):String {
        try {
            currentCoroutineContext().ensureActive()
            connection.apply {
                connectTimeout=if(ranking)1200 else 3000
                readTimeout=if(ranking)1800 else 5500
                instanceFollowRedirects=false
                useCaches=false
                requestMethod="POST"
                doOutput=true
                setRequestProperty("Content-Type","application/json")
                setRequestProperty("Authorization","Bearer $key")
            }
            check(allowed())
            connection.outputStream.use {
                currentCoroutineContext().ensureActive()
                check(allowed())
                it.write(payload.toByteArray())
            }
            currentCoroutineContext().ensureActive()
            check(allowed() && connection.responseCode in 200..299)
            val bytes=ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buf=ByteArray(4096)
                while(true) {
                    currentCoroutineContext().ensureActive()
                    check(allowed())
                    val n=input.read(buf)
                    if(n<0) break
                    require(bytes.size()+n<=65536)
                    bytes.write(buf,0,n)
                }
            }
            check(allowed())
            return bytes.toString("UTF-8")
        } finally { connection.disconnect() }
    }
}
