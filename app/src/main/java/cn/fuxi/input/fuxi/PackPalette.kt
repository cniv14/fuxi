package cn.fuxi.input.fuxi

import android.content.Context
import java.net.*
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Only invoked from the explicit Settings refresh action. No URL or headers supplied by JS. */
internal object PackPalette {
    fun domain(name:String):String {
        val labels=name.split('.')
        require(name.length<=253 && labels.size>=2 && labels.all {
            it.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) && !it.startsWith("xn--")
        } && labels.last().matches(Regex("[a-z]{2,63}")) &&
            labels.last() !in setOf("localhost","local","internal","lan","home","arpa","onion")) { "资源域名无效" }
        return name
    }
    private fun publicAddress(address:InetAddress):Boolean {
        if(address !is Inet4Address)return false
        val (a,b,d)=address.address.map { it.toInt() and 255 }
        return a !in setOf(0,10,127) && a<224 && !(a==100 && b in 64..127) &&
            !(a==169 && b==254) && !(a==172 && b in 16..31) &&
            !(a==192 && (b==168 || b==0 || b==88 && d==99)) &&
            !(a==198 && (b in 18..19 || b==51 && d==100)) &&
            !(a==203 && b==0 && d==113)
    }

    @android.annotation.TargetApi(29)
    fun fetch(c:Context,access:PackAccess,grant:String):String {
        val asset=access.remote
        val host=domain(requireNotNull(access.domain))
        fun authorized()=access.networkGrant(c)==grant
        check(authorized())
        val addresses=InetAddress.getAllByName(host).filterIsInstance<Inet4Address>()
        require(addresses.isNotEmpty() && addresses.all(::publicAddress)) { "仅允许公网 IPv4 地址" }
        Socket(Proxy.NO_PROXY).use { socket ->
            check(authorized())
            require(NetworkInterface.getByInetAddress(addresses.first())==null) { "禁止访问本机地址" }
            socket.connect(InetSocketAddress(addresses.first(),443),4000)
            socket.soTimeout=4000
            val factory=SSLSocketFactory.getDefault() as SSLSocketFactory
            (factory.createSocket(socket,host,443,true) as SSLSocket).use { tls ->
                tls.soTimeout=4000
                tls.sslParameters=tls.sslParameters.apply { endpointIdentificationAlgorithm="HTTPS" }
                tls.startHandshake()
                check(authorized())
                val request="GET ${access.resourcePath} HTTP/1.1\r\nHost: $host\r\nAccept: ${asset.mime}\r\nConnection: close\r\n\r\n"
                tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                val input=tls.inputStream.buffered()
                val deadline=android.os.SystemClock.elapsedRealtime()+5000L
                val header=StringBuilder()
                while(!header.endsWith("\r\n\r\n")){
                    val remaining=deadline-android.os.SystemClock.elapsedRealtime()
                    require(header.length<8192 && remaining>0)
                    if(input.available()==0){
                        check(authorized())
                        tls.soTimeout=remaining.toInt()
                    }
                    val ch=input.read()
                    require(ch in 32..126 || ch==10 || ch==13)
                    header.append(ch.toChar())
                }
                val lines=header.dropLast(4).split("\r\n")
                require(lines.first().matches(Regex("HTTP/1\\.[01] 200( .*)?"))) { "仅允许 200 响应，不跟随重定向" }
                val fields=mutableMapOf<String,String>()
                for(line in lines.drop(1)){
                    val name=line.substringBefore(':').lowercase()
                    require(':' in line && name.matches(Regex("[a-z0-9-]+")))
                    require(name !in setOf("transfer-encoding","content-encoding","location","set-cookie"))
                    require(fields.put(name,line.substringAfter(':').trim())==null)
                }
                val mime=fields["content-type"]?.lowercase()
                require(mime==asset.mime || asset!=RemoteVisual.IMAGE && mime==asset.mime+"; charset=utf-8") { "资源类型不匹配" }
                val length=requireNotNull(fields["content-length"])
                require(length.matches(Regex("[1-9][0-9]{0,5}")) && length.toInt()<=asset.limit) { "资源长度超限" }
                val body=ByteArray(length.toInt())
                var pos=0
                while(pos<body.size){
                    val remaining=deadline-android.os.SystemClock.elapsedRealtime()
                    require(remaining>0 && authorized())
                    tls.soTimeout=remaining.toInt()
                    val n=input.read(body,pos,body.size-pos)
                    require(n>0) { "资源响应不完整" }
                    pos+=n
                }
                check(authorized())
                return asset.validate(body)
            }
        }
    }
}
