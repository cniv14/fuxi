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
    val predictSlot get()=if(url("predict").isEmpty())"default" else "predict"
    val predictGrant get()=store.getString("predict.allow",null)
    fun predictConsent(on:Boolean){
        store.edit().putString("predict.allow",if(on)java.util.UUID.randomUUID().toString() else null).apply()
    }
    val rankSlot get()=if(url("rank").isEmpty())"default" else "rank"
    val rankGrant get()=store.getString("rank.allow",null)
    fun rankConsent(on:Boolean){
        store.edit().putString("rank.allow",if(on)java.util.UUID.randomUUID().toString() else null).apply()
    }
    val studio get()=if(url("studio").isEmpty())"default" else "studio"
    private fun disableLinkedCandidates(slot:String){
        if(slot=="predict" || slot=="default")predictConsent(false)
        if(slot=="rank" || slot=="default")rankConsent(false)
        if(slot!="default")return
        val p=FuxiPrefs(context)
        if(p.string("cloud_key")=="@default")p.set("cloud_on",false)
    }
    fun clear(slot:String){
        disableLinkedCandidates(slot)
        store.edit().remove("$slot.url").remove("$slot.model").remove("$slot.token").apply()
    }
    fun save(slot:String,raw:String,model:String,key:String){
        val url=CloudProtocol.endpoint(raw)
        require(model.length in 1..128 && model.isNotBlank())
        val inherit=(slot=="studio" || slot=="rank" || slot=="predict") && key.isEmpty() && (this.url(slot)!=url || store.getString("$slot.token",null)=="@default")
        val token=key.ifBlank { token(if(inherit)"default" else slot,url) }
        require(token.length in 1..4096 && token.all { it.code in 33..126 })
        disableLinkedCandidates(slot)
        val pair=JSONArray().put(url).put(token).toString()
        val encrypted=Base64.encodeToString(SyncCipher.crypt(vault,pair.toByteArray(),true),Base64.NO_WRAP)
        check(store.edit().putString("$slot.url",url).putString("$slot.model",model).putString("$slot.token",if(inherit)"@default" else encrypted).commit())
    }
    fun token(slot:String,address:String):String {
        val message="请先为此地址配置密钥"
        require(address.isNotEmpty() && url(slot)==address) { message }
        val stored=requireNotNull(store.getString("$slot.token",null)){message}
        if((slot=="studio" || slot=="rank" || slot=="predict") && stored=="@default")return token("default",address)
        val bytes=Base64.decode(stored,Base64.NO_WRAP)
        val pair=JSONArray(SyncCipher.crypt(vault,bytes,false).decodeToString())
        require(pair.getString(0)==address) { message }
        return pair.getString(1)
    }
}
