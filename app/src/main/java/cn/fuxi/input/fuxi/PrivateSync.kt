package cn.fuxi.input.fuxi

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.*
import cn.fuxi.input.fuxi.SyncCipher.crypt
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray

internal class PrivateSync(private val context:Context) {
    private val store=context.getSharedPreferences("sync_local",Context.MODE_PRIVATE)
    private val alias="cn.fuxi.sync.v1"
    private val max=32*1024*1024
    private fun encode(b:ByteArray)=Base64.encodeToString(b,Base64.NO_WRAP)
    fun generate()=encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
    val account get()=store.getString("name","").orEmpty()
    val configured get()=store.getBoolean("key",false)
    private companion object { val networkLock=Any() }
    private class Conflict:java.io.IOException("其他设备刚更新，请稍后重试")
    var autoWords:Boolean
        get()=store.getBoolean("auto_words",false)
        set(value) { store.edit().putBoolean("auto_words",value).apply() }
    var autoClip:Boolean
        get()=configured && store.getBoolean("auto_clip",false)
        set(value) {
            store.edit().putBoolean("auto_clip",value).apply()
            if(!value) LiveSync.reset()
        }
    val needsLogin get()=store.getBoolean("needs_login",false)
    val enabled get()=!needsLogin && account.isNotEmpty() && (autoWords || autoClip)
    var status:String
        get()=store.getString("status","").orEmpty()
        set(value) { store.edit().putString("status",value).apply() }
    fun clear() { LiveSync.reset(); check(store.edit().clear().commit()) }

    internal fun vault(alias:String=this.alias):SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias,null) as? SecretKey)?.let { return it }
        val g=KeyGenerator.getInstance("AES","AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        return g.generateKey()
    }
    private data class Account(val host:String,val user:String,val password:String,val key:String)
    private fun save(a:Account) {
        val bytes=JSONArray(listOf(a.host,a.user,a.password,a.key)).toString().toByteArray()
        check(store.edit().putString("credentials",encode(crypt(vault(),bytes,true)))
            .putString("name",a.user+" @ "+a.host).putBoolean("key",a.key.isNotEmpty()).commit())
    }
    private fun load():Account {
        val data=store.getString("credentials",null) ?: error("请先登录")
        val j=JSONArray(String(crypt(vault(),Base64.decode(data,Base64.DEFAULT),false),Charsets.UTF_8))
        return Account(j.getString(0),j.getString(1),j.getString(2),j.getString(3))
    }
    fun probe(address:String):Long {
        val host=CloudProtocol.syncRoot(address)
        val start=android.os.SystemClock.elapsedRealtime()
        request(Account(host,"","",""),"account",probe=true)
        return android.os.SystemClock.elapsedRealtime()-start
    }
    fun login(address:String,user:String,password:String)=synchronized(networkLock) {
        val host=CloudProtocol.syncRoot(address)
        require(user.matches(Regex("[a-zA-Z0-9_.-]{1,64}")) && password.isNotBlank()) { "请检查用户名和密码" }
        val old=if(account.isEmpty()) null else load()
        require(password!=old?.key) { "登录密码不能使用剪贴板密钥" }
        val a=Account(host,user,password,old?.takeIf { CloudProtocol.syncRoot(it.host)==host && it.user==user }?.key.orEmpty())
        request(a,"account")
        if(old!=null && (old.user!=user || CloudProtocol.syncRoot(old.host)!=host)) clear()
        save(a)
        store.edit().remove("needs_login").remove("status").apply()
        LiveSync.trigger(context)
    }
    val keyCheck get()=if(configured) ClipKey.check(Base64.decode(load().key,Base64.NO_WRAP)) else ""
    fun key(input:String)=synchronized(networkLock) {
        val a=load()
        val raw=input.trim()
        require(raw!=a.password.trim()) { "请使用不同于登录密码的口令" }
        val value=if(Regex("[A-Za-z0-9+/]{43}=").matches(raw)) raw else {
            require(android.os.Build.VERSION.SDK_INT>=26) { "Android 8 以下请使用生成密钥" }
            encode(ClipKey.derive(raw,a.user))
        }
        if(value==a.key) return@synchronized
        LiveSync.reset()
        autoClip=false
        store.edit().remove("clip_rev").remove("clip_tag").apply()
        save(a.copy(key=value))
    }
    private fun read(stream:InputStream,limit:Int=max):ByteArray=stream.use {
        val out=ByteArrayOutputStream()
        val buffer=ByteArray(16384)
        while(true) {
            val n=it.read(buffer)
            if(n<0) break
            require(out.size()+n<=limit) { "数据过大" }
            out.write(buffer,0,n)
        }
        out.toByteArray()
    }
    private fun request(a:Account,slot:String,body:ByteArray?=null,revision:String?=null,probe:Boolean=false,stamp:String?=null,metadata:((String?)->Unit)?=null):Pair<ByteArray,String> {
        check(!FuxiPrefs(context).flag("private",false)) { "隐私模式下暂停同步" }
        val conn=URL(a.host+"/v1/"+slot).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.useCaches=false
            conn.connectTimeout=12000
            conn.readTimeout=if(slot=="account") 12000 else 45000
            if(!probe) conn.setRequestProperty("Authorization","Basic "+encode((a.user+":"+a.password).toByteArray()))
            if(stamp!=null) conn.setRequestProperty("X-Fuxi-Clip",stamp)
            if(revision!=null) conn.setRequestProperty("X-Revision",revision)
            if(body!=null) {
                require(body.size in 1..max)
                conn.requestMethod="PUT"
                conn.doOutput=true
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            when(val status=conn.responseCode) {
                200 -> if(slot=="account") check(!probe && conn.getHeaderField("X-Revision")=="0" && conn.contentLength<=0) {
                    "响应与伏羲接口不符，请检查 /v1/account 反向代理"
                }
                401 -> {
                    if(probe) {
                        check(conn.getHeaderField("X-Revision")=="0") { "已连接，未收到伏羲版本头，请检查反向代理" }
                        return ByteArray(0) to "0"
                    }
                    if(slot!="account" && account==a.user+" @ "+a.host) {
                        store.edit().putBoolean("needs_login",true).apply()
                        LiveSync.reset()
                    }
                    error("账号或密码错误，请重新登录")
                }
                403 -> error("服务器拒绝访问，请检查代理权限")
                429 -> error("请求过于频繁，请稍后重试")
                in 500..599 -> error("HTTP $status，请检查 Ubuntu 同步服务和反向代理")
                404 -> error(if(slot=="delta" || slot=="config") "请先升级 Ubuntu 同步服务 sync.py" else "未找到同步接口，请检查 /v1/ 反向代理")
                409 -> throw Conflict()
                422 -> error("词库校验失败，未覆盖云端数据")
                else -> error("服务器响应 $status")
            }
            metadata?.invoke(conn.getHeaderField("X-Fuxi-Clip"))
            // The delta status line precedes a full-sized snapshot.
            val limit=when(slot) { "clip" -> 65564; "delta" -> max+2; else -> max }
            return read(conn.inputStream,limit) to conn.getHeaderField("X-Revision").orEmpty()
        } catch(_:javax.net.ssl.SSLPeerUnverifiedException) {
            error("证书与地址不匹配，请使用证书包含的 IP 或域名")
        } catch(_:javax.net.ssl.SSLException) {
            error("HTTPS 验证失败，请检查证书信任、有效期及端口是否启用 TLS")
        } catch(_:java.net.UnknownHostException) {
            error("无法解析域名，请检查服务器地址")
        } catch(_:java.net.ConnectException) {
            error("连接失败，请检查端口 "+(if(conn.url.port<0) 443 else conn.url.port)+" 的 HTTPS 监听及防火墙")
        } catch(_:java.net.SocketTimeoutException) {
            error("连接或响应超时，请检查网络及服务器端口 "+(if(conn.url.port<0) 443 else conn.url.port))
        } finally { conn.disconnect() }
    }
    fun words(automatic:Boolean=false):String=synchronized(networkLock) {
        val a=load()
        repeat(3) { attempt ->
            if(automatic && (!autoWords || account!=a.user+" @ "+a.host)) return@synchronized ""
            val before=ProfileSync.baseline(context).decodeToString()
            val (data,rev)=request(a,"delta",revision=SyncDelta.base(before))
            require(rev.toLongOrNull()!=null) { "无效的词库版本" }
            val reply=data.decodeToString(throwOnInvalidSequence=true)
            val peer=SyncDelta.peer(reply)
            if(automatic && (!autoWords || account!=a.user+" @ "+a.host)) return@synchronized ""
            val merged=ProfileSync.exchange(context,peer.takeIf { it.isNotEmpty() }?.toByteArray()).decodeToString()
            val patch=SyncDelta.patch(before,reply,merged)
            if(automatic && (!autoWords || account!=a.user+" @ "+a.host)) return@synchronized ""
            if(patch.isEmpty()) return@synchronized if(reply=="1\n") "词库已是最新" else "词库已合并，无需上传"
            try {
                request(a,"delta",patch.toByteArray(),rev)
                return@synchronized "词库上传 ${patch.count { it=='\n' }-1} 条变动"
            } catch(e:Conflict) {
                if(attempt==2) throw e
                Thread.sleep(500L*(attempt+1))
            }
        }
        throw Conflict()
    }
    fun config(packet:ByteArray?):ByteArray=synchronized(networkLock) {
        val data=request(load(),"config",packet).first
        require(packet!=null || data.isNotEmpty()) { "云端暂无配置" }
        data
    }
    fun scheme(uri:Uri,upload:Boolean) {
        val a=load()
        val resolver=context.contentResolver
        if(upload) {
            val data=read(requireNotNull(resolver.openInputStream(uri)))
            require(CloudProtocol.hasSchemeHeader(data)) { "请选择方案 ZIP" }
            request(a,"scheme",data)
        } else {
            val data=request(a,"scheme").first
            require(data.isNotEmpty()) { "云端暂无方案" }
            require(CloudProtocol.hasSchemeHeader(data)) { "云端方案缺少 ZIP 文件头" }
            requireNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(data) }
        }
    }
    var receivedOrigin=ClipOrigin("其他设备",0L)
        private set
    fun clip(text:String?=null,automatic:Boolean=false):String=synchronized(networkLock) {
        val a=load()
        check(a.key.isNotEmpty()) { "请先设置剪贴板专用密钥" }
        if(automatic && !autoClip) return@synchronized ""
        val secret=SecretKeySpec(Base64.decode(a.key,Base64.NO_WRAP),"AES")
        fun tag(bytes:ByteArray)=encode(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
        val prior=if(automatic) store.getString("clip_rev","0") else "0"
        var stamp:String?=null
        val (packet,rev)=request(a,"clip",revision=prior,metadata={ stamp=it })
        require(rev.toLongOrNull()!=null) { "无效的剪贴板版本" }
        val remote=if(packet.isEmpty()) null else try { crypt(secret,packet,false) }
            catch(e:IllegalStateException) {
                if(automatic || text==null) error("无法解密。请核对两端校验码，换口令后手动发送一条新文本替换旧密文。")
                null
            }
        val bytes=text?.toByteArray() ?: remote
        if(bytes==null) {
            check(automatic) { "暂无云剪贴板" }
            return@synchronized ""
        }
        require(bytes.size in 1..65536) { "剪贴板限 64 KiB 文本" }
        if(automatic && (!autoClip || account!=a.user+" @ "+a.host)) return@synchronized ""
        var latest=rev
        if(text!=null) {
            require(!text.contains(a.key) && text!=a.password) { "不能发送剪贴板密钥或登录密码" }
            val equal=remote?.contentEquals(bytes) ?: (packet.isEmpty() && rev==prior && rev!="0" &&
                tag(bytes)==store.getString("clip_tag",null))
            if(!equal) {
                val body=crypt(secret,bytes,true)
                val info="FX1\n${tag(body)}\n${System.currentTimeMillis()}\n${android.os.Build.MODEL.take(80)}"
                latest=request(a,"clip",body,rev,stamp=encode(crypt(secret,info.toByteArray(),true))).second
            }
        }
        if(text==null) receivedOrigin=runCatching {
            val raw=stamp.orEmpty()
            require(raw.length in 1..1024)
            val f=crypt(secret,Base64.decode(raw,Base64.NO_WRAP),false).decodeToString().split('\n')
            require(f.size==4 && f[0]=="FX1" && f[1]==tag(packet) && f[3].length in 1..100 && f[3].none { it.isISOControl() })
            ClipOrigin(f[3],f[2].toLong())
        }.getOrElse { ClipOrigin("其他设备",System.currentTimeMillis()) }
        val result=if(text==null) bytes.decodeToString(throwOnInvalidSequence=true) else ""
        if(account==a.user+" @ "+a.host) store.edit().putString("clip_rev",latest).putString("clip_tag",tag(bytes)).apply()
        result
    }
}
