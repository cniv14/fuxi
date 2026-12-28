package cn.fuxi.input.fuxi

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** The pack cannot supply grant values. A new install also clears any orphan grants. */
internal class PackAccess private constructor(val prefix:String,val fingerprint:String,val domain:String?) {
    private fun key(flag:String)="$prefix$fingerprint/$flag"
    fun allows(c:Context,flag:String)=store(c).getBoolean(key(flag),false)
    fun set(c:Context,flag:String,on:Boolean){
        val edit=store(c).edit().putBoolean(key(flag),on)
        if(!on && flag=="run")edit.remove(key("interaction")).remove(key("network")).remove(key("color"))
        if(!on && flag=="network")edit.remove(key("color"))
        edit.apply()
    }
    fun tint(c:Context):Int?=if(allows(c,"network") && store(c).contains(key("color")))
        store(c).getInt(key("color"),0) else null
    fun saveTint(c:Context,color:Int){
        check(allows(c,"run") && allows(c,"network"))
        store(c).edit().putInt(key("color"),color).apply()
    }
    companion object {
        fun store(c:Context)=c.getSharedPreferences("fx_visual_grants",0)
        fun clear(c:Context,title:String){
            val p=store(c)
            val edit=p.edit()
            p.all.keys.filter { it.startsWith("$title/") }.forEach { edit.remove(it) }
            check(edit.commit()) { "无法清除旧授权" }
        }
        fun identify(dir:File,title:String,domain:String?):PackAccess {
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
            return PackAccess("$title/",digest.digest().joinToString("") { "%02x".format(it) },domain)
        }
    }
}
