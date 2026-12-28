package cn.fuxi.input.fuxi

import android.content.Context
import android.util.Base64
import org.json.JSONArray

/** Credentials stay in a local encrypted tuple bound to its exact destination. */
internal class AiProfiles(private val context:Context) {
    private val store=context.getSharedPreferences("ai_profiles_local",0)
    private val vault get()=PrivateSync(context).vault("cn.fuxi.profiles.v1")
    fun url(slot:String="default")=store.getString("$slot.url","").orEmpty()
    fun model(slot:String="default")=store.getString("$slot.model","").orEmpty()
    val studio get()=if(url("studio").isEmpty())"default" else "studio"
    fun clear(slot:String){
        store.edit().remove("$slot.url").remove("$slot.model").remove("$slot.token").apply()
    }
    fun save(slot:String,raw:String,model:String,key:String){
        val url=CloudProtocol.endpoint(raw)
        require(model.length in 1..128 && model.isNotBlank())
        val token=key.ifBlank { token(slot,url) }
        require(token.length in 1..4096 && token.all { it.code in 33..126 })
        val pair=JSONArray().put(url).put(token).toString()
        val encrypted=Base64.encodeToString(SyncCipher.crypt(vault,pair.toByteArray(),true),Base64.NO_WRAP)
        check(store.edit().putString("$slot.url",url).putString("$slot.model",model).putString("$slot.token",encrypted).commit())
    }
    fun token(slot:String,address:String):String {
        val message="请先为此地址配置密钥"
        require(address.isNotEmpty() && url(slot)==address) { message }
        val bytes=Base64.decode(requireNotNull(store.getString("$slot.token",null)){message},Base64.NO_WRAP)
        val pair=JSONArray(SyncCipher.crypt(vault,bytes,false).decodeToString())
        require(pair.getString(0)==address) { message }
        return pair.getString(1)
    }
}
