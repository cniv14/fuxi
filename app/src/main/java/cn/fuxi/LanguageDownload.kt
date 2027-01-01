package cn.fuxi

import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal object LanguageDownload {
    data class Entry(val name:String,val size:Long,val sha:String)
    fun list():List<Entry>{
        val api=URL("https://api.github.com/repos/cniv14/fuxi/releases/tags/models").openConnection() as HttpsURLConnection
        try {
            api.connectTimeout=12000
            api.readTimeout=15000
            api.setRequestProperty("User-Agent","Fuxi-Android")
            check(api.responseCode==200){"GitHub HTTP ${api.responseCode}"}
            val assets=api.inputStream.bufferedReader().use { org.json.JSONObject(it.readText()).getJSONArray("assets") }
            return (0 until assets.length()).mapNotNull { index ->
                val a=assets.getJSONObject(index)
                val hash=a.optString("digest")
                val name=a.optString("name")
                val size=a.optLong("size")
                if(name.matches(Regex("FuxiLang[a-zA-Z0-9._-]{1,50}[.]fxlm")) && size in 20L..104857600L &&
                    hash.matches(Regex("sha256:[0-9a-f]{64}")) && a.optString("state")=="uploaded")
                    Entry(name,size,hash.substringAfter(':')) else null
            }.sortedByDescending{it.name}
        } finally {api.disconnect()}
    }

    fun fetch(entry:Entry,tmp:File, progress:(Long)->Unit) {
        val (_,size,sha)=entry
        val connection=URL("https://github.com/cniv14/fuxi/releases/download/models/${entry.name}").openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout=15000
            connection.readTimeout=20000
            connection.setRequestProperty("Accept-Encoding","identity")
            check(connection.responseCode==200 && connection.url.protocol=="https"){"GitHub HTTP ${connection.responseCode}"}
            val digest=MessageDigest.getInstance("SHA-256")
            var total=0L
            connection.inputStream.buffered().use { input ->
                tmp.outputStream().buffered().use { out ->
                    val buf=ByteArray(65536)
                    while(true){
                        val n=input.read(buf)
                        if(n<0)break
                        total+=n
                        check(total<=size){"文件过大"}
                        progress(total)
                        digest.update(buf,0,n)
                        out.write(buf,0,n)
                    }
                }
            }
            check(total==size && digest.digest().joinToString(""){"%02x".format(it)}==sha){"模型校验失败"}
        } finally { connection.disconnect() }
    }
}
