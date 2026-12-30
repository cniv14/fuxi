package cn.fuxi.input.fuxi

import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking

private class OfflineConnection(val event:(String)->Unit) : HttpsURLConnection(URL("https://example.invalid/")) {
    val sent=ByteArrayOutputStream()
    var closed=false
    override fun connect()=error("network forbidden")
    override fun disconnect(){ closed=true }
    override fun usingProxy()=false
    override fun getCipherSuite()="test"
    override fun getLocalCertificates()=null
    override fun getServerCertificates()=null
    override fun getOutputStream()=sent.also { event("open") }
    override fun getResponseCode()=200
    override fun getInputStream()="ok".byteInputStream().also { event("reply") }
}

fun main()=runBlocking {
    val consent=SuggestionConsent()
    var enabled=false
    check(consent.capture { enabled }==null)
    enabled=true
    for(stage in listOf("queued","open","reply","unchanged")){
        val ticket=checkNotNull(consent.capture { enabled })
        fun change(at:String){
            if(stage==at){
                enabled=false
                consent.changed()
                enabled=true
            }
        }
        val connection=OfflineConnection(::change)
        change("queued")
        val result=runCatching { CloudService.send(connection,"fake","nihao",false,ticket::valid) }
        check(connection.closed && !connection.instanceFollowRedirects)
        check(connection.sent.size()==if(stage=="queued" || stage=="open")0 else 5)
        if(stage=="unchanged")check(result.getOrThrow()=="ok")
        else check(result.exceptionOrNull() is IllegalStateException && !ticket.valid())
    }
    println("Cloud consent: disabled, queued, pre-write, response and unchanged OK")
}
