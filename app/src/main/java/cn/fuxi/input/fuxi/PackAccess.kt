package cn.fuxi.input.fuxi

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** The pack cannot supply grant values. A new install also clears any orphan grants. */
internal class PackAccess private constructor(val prefix:String,val fingerprint:String,val domain:String?,val remote:RemoteVisual,val resourcePath:String) {
    private fun key(flag:String)="$prefix$fingerprint/$flag"
    fun allows(c:Context,flag:String)=store(c).getBoolean(key(flag),false)
    // Bind each refresh to the grant at click time, even across revoke + re-enable.
    fun networkGrant(c:Context):String? {
        val p=store(c)
        if(!allows(c,"run") || !allows(c,"network") || allows(c,"interaction"))return null
        return p.getString(key("networkGrant"),"legacy")
    }
    fun affectsOverlay(changed:String?)=changed==null || changed==key("asset") ||
        changed==key("color") || changed==key("network") || changed==key("interaction")
    fun set(c:Context,flag:String,on:Boolean){
        val edit=store(c).edit().putBoolean(key(flag),on)
        if(on && flag=="network")edit.remove(key("interaction")).putString(key("networkGrant"),java.util.UUID.randomUUID().toString())
        if((!on && (flag=="network" || flag=="run")) || (on && flag=="interaction"))edit.remove(key("networkGrant"))
        if(on && flag=="interaction")edit.remove(key("network")).remove(key("color")).remove(key("asset"))
        if(!on && flag=="run")edit.remove(key("interaction")).remove(key("network")).remove(key("color")).remove(key("asset"))
        if(!on && flag=="studio")edit.remove(key("wallPng"))
        if(!on && flag=="keys")edit.remove(key("atlas")).remove(key("geometry"))
        if(!on && flag=="network")edit.remove(key("color")).remove(key("asset"))
        edit.apply()
    }
    fun overlay(c:Context):android.graphics.drawable.Drawable? {
        if(networkGrant(c)==null)return null
        val prefs=store(c)
        val data=prefs.getString(key("asset"),null)
        if(data!=null)return runCatching { remote.drawable(c,data) }.getOrNull()
        if(remote==RemoteVisual.COLOR && prefs.contains(key("color")))
            return android.graphics.drawable.ColorDrawable((prefs.getInt(key("color"),0) and 0xffffff) or 0x48000000)
        return null
    }
    fun saveAsset(c:Context,grant:String,data:String){
        check(networkGrant(c)==grant) { "联网授权已变化，请重新获取" }
        store(c).edit().remove(key("color")).putString(key("asset"),data).apply()
    }
    private fun image(encoded:String,panel:Boolean):android.graphics.Bitmap? {
        if(encoded.length !in 1..(if(panel)524288 else 65536))return null
        val data=android.util.Base64.decode(encoded,android.util.Base64.NO_WRAP)
        val opts=android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds=true }
        android.graphics.BitmapFactory.decodeByteArray(data,0,data.size,opts)
        if(opts.outMimeType!="image/png" || opts.outWidth!=(if(panel)960 else 192) || opts.outHeight!=(if(panel)400 else 96))return null
        return android.graphics.BitmapFactory.decodeByteArray(data,0,data.size)
    }
    fun saveBackground(c:Context,encoded:String):Boolean {
        if(!allows(c,"studio"))return false
        val checked=runCatching { image(encoded,true) }.getOrNull() ?: return false
        checked.recycle()
        store(c).edit().putString(key("wallPng"),encoded).apply()
        return true
    }
    fun background(c:Context):android.graphics.Bitmap? {
        if(!allows(c,"studio"))return null
        val encoded=store(c).getString(key("wallPng"),null) ?: return null
        return runCatching { image(encoded,true) }.getOrNull()
    }
    fun saveAtlas(c:Context,encoded:String,geometry:String?):Boolean {
        if(!allows(c,"keys"))return false
        val checked=runCatching { image(encoded,geometry!=null) }.getOrNull() ?: return false
        checked.recycle()
        store(c).edit().putString(key("atlas"),encoded).putString(key("geometry"),geometry).apply()
        return true
    }
    fun atlas(c:Context,template:KeyHtml):KeyAtlas? {
        if(!allows(c,"keys"))return null
        val data=store(c).getString(key("atlas"),null) ?: return null
        val geometry=store(c).getString(key("geometry"),null)
        if((geometry!=null)!=(template.panel!=null))return null
        return runCatching { image(data,geometry!=null)?.let { KeyAtlas(it,template.ink,template.pressedInk,geometry) } }.getOrNull()
    }
    companion object {
        fun store(c:Context)=c.getSharedPreferences("fx_visual_grants",0)
        fun clear(c:Context,title:String){
            val p=store(c)
            val edit=p.edit()
            p.all.keys.filter { it.startsWith("$title/") }.forEach { edit.remove(it) }
            check(edit.commit()) { "无法清除旧授权" }
        }
        fun identify(dir:File,title:String,domain:String?,remote:RemoteVisual,path:String):PackAccess {
            val digest=MessageDigest.getInstance("SHA-256")
            digest.update("visual-policy-1/".toByteArray())
            val buffer=ByteArray(16384)
            for(file in requireNotNull(dir.listFiles()).sortedBy { it.name }){
                digest.update("${file.name}:${file.length()}:".toByteArray())
                file.inputStream().use { stream ->
                    while(true){
                        val n=stream.read(buffer)
                        if(n<0)break
                        digest.update(buffer,0,n)
                    }
                }
            }
            return PackAccess("$title/",digest.digest().joinToString("") { "%02x".format(it) },domain,remote,path)
        }
    }
}
