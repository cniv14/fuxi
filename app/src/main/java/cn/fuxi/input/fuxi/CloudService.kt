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

    suspend fun suggest(p:FuxiPrefs,code:String,schemes:List<String>):List<Segment> = withContext(requests) {
        if(!p.flag("cloud_on",false) || p.flag("private",false)) return@withContext emptyList()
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
        val connection=URL(url).openConnection() as HttpsURLConnection
        ensureActive()
        try {
            connection.apply {
                connectTimeout=3000
                readTimeout=5500
                instanceFollowRedirects=false
                useCaches=false
                requestMethod="POST"
                doOutput=true
                setRequestProperty("Content-Type","application/json")
                setRequestProperty("Authorization","Bearer $key")
            }
            connection.outputStream.use { it.write(payload.toByteArray()) }
            ensureActive()
            check(connection.responseCode in 200..299)
            val bytes=ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buf=ByteArray(4096)
                while(true) {
                    ensureActive()
                    val n=input.read(buf)
                    if(n<0) break
                    require(bytes.size()+n<=65536)
                    bytes.write(buf,0,n)
                }
            }
            CloudProtocol.parse(bytes.toString("UTF-8"),code)
        } finally { connection.disconnect() }
    }
}
