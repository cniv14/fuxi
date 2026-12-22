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
    fun clear() { check(store.edit().clear().commit()) }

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
    fun login(address:String,user:String,password:String) {
        val host=CloudProtocol.syncRoot(address)
        require(user.matches(Regex("[a-zA-Z0-9_.-]{1,64}")) && password.isNotBlank()) { "请检查用户名和密码" }
        val old=if(account.isEmpty()) null else load()
        require(password!=old?.key) { "登录密码不能使用剪贴板密钥" }
        val a=Account(host,user,password,old?.takeIf { CloudProtocol.syncRoot(it.host)==host && it.user==user }?.key.orEmpty())
        request(a,"account")
        save(a)
    }
    fun key(value:String) {
        val a=load()
        require(value!=a.password && value.length==44 && Base64.decode(value,Base64.NO_WRAP).size==32)
            { "密钥应是独立的 32 字节 Base64 随机值" }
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
    private fun request(a:Account,slot:String,body:ByteArray?=null,revision:String?=null):Pair<ByteArray,String> {
        check(!FuxiPrefs(context).flag("private",false)) { "隐私模式下暂停同步" }
        val conn=URL(a.host+"/v1/"+slot).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.useCaches=false
            conn.connectTimeout=12000
            conn.readTimeout=45000
            conn.setRequestProperty("Authorization","Basic "+encode((a.user+":"+a.password).toByteArray()))
            if(body!=null) {
                require(body.size in 1..max)
                conn.requestMethod="PUT"
                conn.doOutput=true
                conn.setFixedLengthStreamingMode(body.size)
                if(revision!=null) conn.setRequestProperty("X-Revision",revision)
                conn.outputStream.use { it.write(body) }
            }
            when(val status=conn.responseCode) {
                200 -> Unit
                401 -> error("账号或密码错误")
                404 -> error("未找到同步接口，请检查 /v1/ 反向代理")
                409 -> error("其他设备已更新词库，请重新合并")
                else -> error("服务器响应 $status")
            }
            return read(conn.inputStream,if(slot=="clip") 65564 else max) to conn.getHeaderField("X-Revision").orEmpty()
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
    fun words() {
        val a=load()
        val (peer,rev)=request(a,"words")
        require(rev.toLongOrNull()!=null) { "无效的词库版本" }
        val merged=ProfileSync.exchange(context,peer.takeIf { it.isNotEmpty() })
        request(a,"words",merged,rev)
    }
    fun scheme(uri:Uri,upload:Boolean) {
        val a=load()
        val resolver=context.contentResolver
        if(upload) {
            val data=read(requireNotNull(resolver.openInputStream(uri)))
            require(data.size>=4 && data[0]==80.toByte() && data[1]==75.toByte()) { "请选择方案 ZIP" }
            request(a,"scheme",data)
        } else {
            val data=request(a,"scheme").first
            require(data.isNotEmpty()) { "云端暂无方案" }
            requireNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(data) }
        }
    }
    fun clip(text:String?=null):String {
        val a=load()
        check(a.key.isNotEmpty()) { "请先设置剪贴板专用密钥" }
        val secret=SecretKeySpec(Base64.decode(a.key,Base64.NO_WRAP),"AES")
        if(text!=null) {
            require(!text.contains(a.key)) { "不能发送剪贴板密钥" }
            val bytes=text.toByteArray()
            require(bytes.size in 1..65536) { "剪贴板限 64 KiB 文本" }
            request(a,"clip",crypt(secret,bytes,true))
            return ""
        }
        val packet=request(a,"clip").first
        require(packet.isNotEmpty()) { "暂无云剪贴板" }
        return crypt(secret,packet,false).decodeToString(throwOnInvalidSequence=true)
    }
}
