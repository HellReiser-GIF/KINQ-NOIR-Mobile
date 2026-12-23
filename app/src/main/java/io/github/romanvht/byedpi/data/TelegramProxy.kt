package io.github.romanvht.byedpi.data

import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.Base64
import javax.crypto.Mac
import javax.net.ssl.SSLContext
import javax.net.ssl.SNIHostName
import kotlin.random.Random
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection

/** Public, operator-advertised MTProxy links only. No account data, no background polling. */
data class TelegramProxy(val host: String, val port: Int, val secret: String) {
    enum class Kind { CLASSIC, PADDED, FAKE_TLS }
    val kind: Kind get() = when {
        secret.length == 32 -> Kind.CLASSIC
        secret.startsWith("dd") -> Kind.PADDED
        else -> Kind.FAKE_TLS
    }
    val endpointKey: String get() = "$host:$port"
    val identity: String by lazy { MessageDigest.getInstance("SHA-256").digest(deepLink().toByteArray()).joinToString("") { "%02x".format(it) } }
    fun deepLink(): String = "tg://proxy?server=${URLEncoder.encode(host, "UTF-8")}&port=$port&secret=$secret"

    companion object {
        private val hex = Regex("[0-9a-f]+")
        private val domain = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+")
        fun parse(text: String): TelegramProxy? = try {
            require(text.length <= 2048)
            val uri = URI(text.trim())
            require(uri.rawUserInfo == null && uri.port == -1 && uri.rawFragment == null)
            require((uri.scheme == "tg" && uri.host == "proxy" && uri.path.orEmpty().isEmpty()) ||
                    (uri.scheme == "https" && uri.host == "t.me" && uri.path == "/proxy"))
            val params = linkedMapOf<String, String>()
            for (p in uri.rawQuery.orEmpty().split('&')) {
                val a = p.split('=', limit = 2); require(a.size == 2)
                val key = URLDecoder.decode(a[0], "UTF-8")
                require(key in setOf("server", "port", "secret") && !params.containsKey(key))
                params[key] = URLDecoder.decode(a[1], "UTF-8")
            }
            val h = params.getValue("server").lowercase(Locale.ROOT).removeSurrounding("[", "]")
            require(h.length in 3..253 && !h.contains('%'))
            if (h.contains(':')) {
                require(h.all { it in "0123456789abcdef:." } && isPublicAddress(InetAddress.getByName(h)))
            } else {
                require(domain.matches(h) && !h.endsWith(".local") && !h.endsWith(".internal") && !h.endsWith(".localhost") && !h.endsWith(".test") && !h.endsWith(".invalid"))
                if (h.all { it.isDigit() || it == '.' }) {
                    val octets = h.split('.'); require(octets.size == 4 && octets.all { it.length in 1..3 && (it.length == 1 || !it.startsWith('0')) && (it.toIntOrNull() ?: -1) in 0..255 })
                    require(isPublicAddress(InetAddress.getByName(h)))
                }
            }
            val portString = params.getValue("port"); require(portString.all(Char::isDigit))
            val port = portString.toInt(); require(port in 1..65535)
            val supplied = params.getValue("secret")
            require(supplied.length in 20..700)
            val secret = if (supplied.length % 2 == 0 && hex.matches(supplied.lowercase(Locale.ROOT)) && supplied.length >= 32) supplied.lowercase(Locale.ROOT) else {
                val decoded = Base64.getUrlDecoder().decode(supplied); decoded.joinToString("") { "%02x".format(it) }
            }
            require(secret.length in 32..512 && secret.length % 2 == 0 && hex.matches(secret))
            require(secret.length == 32 || (secret.length == 34 && secret.startsWith("dd")) || (secret.length > 34 && secret.startsWith("ee") && validFakeHost(secret.substring(34))))
            TelegramProxy(h, port, secret)
        } catch (_: Exception) { null }

        private fun validFakeHost(s: String): Boolean {
            val raw = decodeHex(s)
            return raw.size in 3..253 && raw.all { (it.toInt() and 255) in 33..126 } && domain.matches(String(raw, Charsets.US_ASCII).lowercase(Locale.ROOT))
        }
        fun decodeHex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(i*2, i*2+2).toInt(16).toByte() }

        /** Refuse private/local/reserved destinations even when a feed supplies a DNS name. */
        fun isPublicAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
            val b = address.address.map { it.toInt() and 255 }
            if (b.size == 4) {
                val (a,c,d) = b
                return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 169 && c == 254 || a == 100 && c in 64..127 || a == 172 && c in 16..31 || a == 192 && c == 168 || a == 192 && c == 0 || a == 192 && c == 88 && d == 99 || a == 198 && c in 18..19 || a == 198 && c == 51 && d == 100 || a == 203 && c == 0 && d == 113)
            }
            if (b.size != 16 || b[0] !in 0x20..0x3f) return false
            // No documentation, transition or special-use ranges.
            return !(b[0] == 0x20 && b[1] == 0x01 && (b[2] == 0x0d && b[3] == 0xb8 || b[2] == 0x00) || b[0] == 0x20 && b[1] == 0x02)
        }
    }
}

object TelegramProxyCatalog {
    const val PRIMARY = "https://iwizard7.github.io/MTProxy_list/best.txt"
    const val SECONDARY = "https://iwizard7.github.io/MTProxy_list/working.txt"
    const val HOURLY = "https://tgmtproxy.github.io/mtproxy/proxies.txt"
    const val COLLECTOR = "https://raw.githubusercontent.com/kort0881/telegram-proxy-collector/main/verified/proxy_links_tme_clean.txt"
    const val DAILY = "https://raw.githubusercontent.com/ALIILAPRO/MTProtoProxy/main/mtproto.txt"
    val feeds = listOf(PRIMARY, SECONDARY, HOURLY, COLLECTOR, DAILY)
    const val QUICK_CHECKS = 72
    const val MAX_CHECKS = 240
    const val MAX_RESULTS = 20
    const val MAX_BYTES = 512_000
    const val MAX_POOL = 4000
    fun parseLines(text: String): List<TelegramProxy> = text.lineSequence().mapNotNull { TelegramProxy.parse(it.trim().replace("&amp;", "&")) }.distinct().take(MAX_POOL).toList()
    fun getFeed(url: String): List<TelegramProxy> {
        require(url in feeds)
        val conn = URI(url).toURL().openConnection() as HttpsURLConnection
        try {
            conn.connectTimeout = 6500; conn.readTimeout = 6500
            conn.instanceFollowRedirects = false; conn.useCaches = false
            conn.setRequestProperty("Accept", "text/plain")
            require(conn.responseCode == 200)
            val content = conn.inputStream.use { it.readBounded(MAX_BYTES + 1) }
            require(content.size <= MAX_BYTES)
            return parseLines(String(content, Charsets.UTF_8))
        } finally { conn.disconnect() }
    }
    private fun InputStream.readBounded(limit: Int): ByteArray {
        val out = ByteArrayOutputStream(); val b = ByteArray(4096)
        while (out.size() < limit) {
            val n = read(b, 0, minOf(b.size, limit - out.size())); if (n < 0) break
            if (n > 0) out.write(b, 0, n)
        }
        return out.toByteArray()
    }
    /** Interleave source, transport and port classes, rotate the rest on later searches. */
    fun plan(sources: List<List<TelegramProxy>>, alreadyTried: Set<String>, seed: Int, limit: Int = MAX_CHECKS): List<TelegramProxy> {
        val rng = Random(seed)
        val buckets = sources.flatMapIndexed { i, list ->
            list.filter { it.identity !in alreadyTried }.groupBy { Triple(it.kind, if(it.port == 443) 0 else if(it.port == 80 || it.port == 8443 || it.port == 5222) 1 else 2, if(it.host.first().isDigit()) 0 else 1) }
                .values.map { group -> ArrayDeque(if(i == 0) group else group.shuffled(rng)) }
        }.shuffled(rng)
        val selected = mutableListOf<TelegramProxy>(); val seen = hashSetOf<TelegramProxy>(); val endpointCounts = mutableMapOf<String,Int>()
        while (selected.size < limit && buckets.any { it.isNotEmpty() }) {
            for (bucket in buckets) {
                while (bucket.isNotEmpty()) {
                    val x = bucket.removeFirst()
                    // Up to two distinct secrets on the same advertised endpoint, never a repeated probe.
                    val count = endpointCounts[x.endpointKey] ?: 0
                    if (count < 2 && seen.add(x)) { selected.add(x); endpointCounts[x.endpointKey] = count+1; break }
                }
                if (selected.size >= limit) break
            }
        }
        return selected
    }
    fun candidates(first: List<TelegramProxy>, second: List<TelegramProxy>): List<TelegramProxy> = plan(listOf(first,second),emptySet(),0)
}

/** A successful TCP handshake is not a successful Telegram relay. */
data class TelegramProxyResult(val proxy: TelegramProxy, val milliseconds: Long, val verified: Boolean, val tlsVerified: Boolean = false)
enum class ProxyFailure { DNS, TCP, UNSAFE, PROTOCOL }
data class TelegramProbeAttempt(val proxy: TelegramProxy, val result: TelegramProxyResult?, val failure: ProxyFailure? = null)

object TelegramProxyProbe {
    private val random = SecureRandom()
    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    /** Streaming byte-exact CTR: Android providers need not emit a partial block from Cipher.update. */
    internal class Ctr(key: ByteArray, iv: ByteArray) {
        private val counter = iv.copyOf()
        private val aes = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key,"AES")) }
        private var block = ByteArray(16); private var offset = 16
        fun update(input: ByteArray): ByteArray = ByteArray(input.size) { i ->
            if(offset == 16) {
                block = aes.doFinal(counter); offset = 0
                for(j in counter.indices.reversed()) { counter[j] = (counter[j]+1).toByte(); if(counter[j] != 0.toByte()) break }
            }
            (input[i].toInt() xor block[offset++].toInt()).toByte()
        }
    }
    private fun cipher(header: ByteArray, secret: ByteArray): Ctr {
        val key = MessageDigest.getInstance("SHA-256").digest(header.copyOfRange(8,40) + secret)
        return Ctr(key, header.copyOfRange(40,56))
    }
    private fun nextBytes(n: Int) = ByteArray(n).also(random::nextBytes)
    private fun header(padded: Boolean): ByteArray {
        var h: ByteArray
        do { h = nextBytes(64) } while (h[0] == 0xef.toByte() || h.copyOfRange(4,8).all { it == 0.toByte() } ||
            ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).int in setOf(0x44414548,0x54534f50,0x20544547,0x4954504f,0x02010316,0xdddddddd.toInt(),0xeeeeeeee.toInt()))
        h.fill((if(padded) 0xdd else 0xef).toByte(),56,60); h[60] = 2; h[61] = 0
        return h
    }
    internal data class Request(val wire: ByteArray, val decrypt: Ctr, val nonce: ByteArray, val padded: Boolean)
    internal fun request(proxy: TelegramProxy, millis: Long = System.currentTimeMillis()): Request {
        val padded = proxy.kind != TelegramProxy.Kind.CLASSIC
        val secret = TelegramProxy.decodeHex(if(padded) proxy.secret.substring(2,34) else proxy.secret)
        val h = header(padded); val send = cipher(h,secret); val receive = cipher(h.reversedArray(),secret)
        val encHeader = send.update(h); val wireHeader = h.copyOfRange(0,56) + encHeader.copyOfRange(56,64)
        val nonce = nextBytes(16)
        val msgId = ((millis/1000) shl 32) or (((millis%1000)*(1L shl 32)/1000) and -4L)
        val payload = le(40).putLong(0).putLong(msgId).putInt(20).putInt(0xbe7e8ef1.toInt()).put(nonce).array()
        val frame = if(padded) { val body = payload + nextBytes(random.nextInt(16)); le(4).putInt(body.size).array() + body } else byteArrayOf((payload.size/4).toByte()) + payload
        return Request(wireHeader + send.update(frame),receive,nonce,padded)
    }
    internal fun validResponse(payload: ByteArray, nonce: ByteArray): Boolean {
        if(payload.size < 56 || nonce.size != 16) return false
        val b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        if (b.long != 0L || (b.long and 1L) != 1L) return false
        val len=b.int
        return len in 36..(payload.size-20) && b.int == 0x05162463 && MessageDigest.isEqual(payload.copyOfRange(24,40),nonce)
    }
    /** Bound every socket operation, try both IPv4 and IPv6 when available. TCP-only is not reported as MTProto. */
    fun attempt(proxy: TelegramProxy): TelegramProbeAttempt {
        val addresses = try { InetAddress.getAllByName(proxy.host).toList() } catch (_: Exception) { return TelegramProbeAttempt(proxy,null,ProxyFailure.DNS) }
        if(addresses.isEmpty()) return TelegramProbeAttempt(proxy,null,ProxyFailure.DNS)
        if(addresses.any { !TelegramProxy.isPublicAddress(it) }) return TelegramProbeAttempt(proxy,null,ProxyFailure.UNSAFE)
        val chosen = addresses.distinctBy { it.address.size }.take(2)
        val start = System.nanoTime()
        for (addr in chosen) {
            var connected = false; var tls = false; var tcpTime = 0L
            try {
                Socket(Proxy.NO_PROXY).use { socket ->
                    socket.connect(InetSocketAddress(addr,proxy.port),2500)
                    connected = true; tcpTime = (System.nanoTime()-start)/1_000_000
                    socket.tcpNoDelay=true; socket.soTimeout=4000
                    val deadline = System.nanoTime()+4_000_000_000L
                    val raw = DataInputStream(object: InputStream() {
                        private val input = socket.getInputStream()
                        override fun read(): Int { adjust(); return input.read() }
                        override fun read(b: ByteArray,off: Int,len:Int): Int { adjust(); return input.read(b,off,len) }
                        private fun adjust() { val remain=(deadline-System.nanoTime())/1_000_000; if(remain<=0) throw SocketTimeoutException(); socket.soTimeout=remain.coerceIn(1,4000).toInt() }
                    })
                    val req = request(proxy); val output=socket.getOutputStream()
                    val input = if(proxy.kind==TelegramProxy.Kind.FAKE_TLS) {
                        val secret=TelegramProxy.decodeHex(proxy.secret.substring(2,34)); val host=String(TelegramProxy.decodeHex(proxy.secret.substring(34)),Charsets.US_ASCII)
                        val hello = FakeTlsCheck.clientHello(host,secret)
                        output.write(hello.first); output.flush()
                        FakeTlsCheck.verifyServer(raw,secret,hello.second); tls = true
                        output.write(FakeTlsCheck.record(0x14,byteArrayOf(1))); output.write(FakeTlsCheck.record(0x17,req.wire)); output.flush()
                        DataInputStream(FakeTlsCheck.applicationData(raw))
                    } else { output.write(req.wire); output.flush(); raw }
                    fun readDecoded(n:Int) = ByteArray(n).also(input::readFully).let(req.decrypt::update)
                    val size = if (req.padded) ByteBuffer.wrap(readDecoded(4)).order(ByteOrder.LITTLE_ENDIAN).int else {
                        val first=readDecoded(1)[0].toInt() and 255
                        if(first==127) { val l=readDecoded(3); ((l[0].toInt() and 255) or ((l[1].toInt() and 255) shl 8) or ((l[2].toInt() and 255) shl 16))*4 } else first*4
                    }
                    require(size in 56..4096 && validResponse(readDecoded(size),req.nonce))
                    return TelegramProbeAttempt(proxy,TelegramProxyResult(proxy,(System.nanoTime()-start)/1_000_000,true,tls))
                }
            } catch (_: Exception) {
                // A failed protocol test after a successful TCP handshake is a useful possible option;
                // Telegram itself may support a different data center or TLS implementation.
                if(connected) return TelegramProbeAttempt(proxy,TelegramProxyResult(proxy,tcpTime,false,tls),ProxyFailure.PROTOCOL)
            }
        }
        return TelegramProbeAttempt(proxy,null,ProxyFailure.TCP)
    }
    fun check(proxy: TelegramProxy): TelegramProxyResult? = attempt(proxy).result
    fun ranked(results: List<TelegramProxyResult>) = results.sortedWith(compareByDescending<TelegramProxyResult> { it.verified }.thenByDescending { it.tlsVerified }.thenBy { it.milliseconds }).take(TelegramProxyCatalog.MAX_RESULTS)
}

/** Fake TLS check follows the public Telegram/TDLib wire format. No actual TLS session or account login. */
internal object FakeTlsCheck {
    private fun hmac(secret: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret,"HmacSHA256")) }.doFinal(data)
    fun clientHello(host:String, secret: ByteArray, now:Long=System.currentTimeMillis()/1000): Pair<ByteArray,ByteArray> {
        val engine=SSLContext.getInstance("TLS").apply { init(null,null,null) }.createSSLEngine(host,443)
        engine.useClientMode=true; engine.sslParameters=engine.sslParameters.apply { serverNames=listOf(SNIHostName(host)) }
        engine.beginHandshake(); val output=ByteBuffer.allocate(65536); engine.wrap(ByteBuffer.allocate(0),output)
        val packet=output.array().copyOf(output.position())
        require(packet.size>=43 && packet[0]==0x16.toByte() && packet[5]==1.toByte())
        val recordLen=((packet[3].toInt() and 255) shl 8) or (packet[4].toInt() and 255)
        require(recordLen+5<=packet.size)
        val hello=packet.copyOf(recordLen+5); hello.fill(0,11,43)
        val digest=hmac(secret,hello); val timestamp=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(now.toInt()).array()
        for(i in 0..3) digest[28+i]=(digest[28+i].toInt() xor timestamp[i].toInt()).toByte()
        digest.copyInto(hello,11); return hello to digest
    }
    fun record(type:Int,data:ByteArray):ByteArray { require(data.size<=16384); return byteArrayOf(type.toByte(),3,3,(data.size shr 8).toByte(),data.size.toByte())+data }
    private fun readRecord(input: DataInputStream):Pair<Int,ByteArray> {
        val header=ByteArray(5).also(input::readFully); require(header[1]==3.toByte())
        val n=((header[3].toInt() and 255) shl 8) or (header[4].toInt() and 255); require(n in 1..18432)
        return (header[0].toInt() and 255) to (header+ByteArray(n).also(input::readFully))
    }
    fun verifyServer(input: DataInputStream,secret: ByteArray,clientRandom:ByteArray) {
        val first=readRecord(input); require(first.first==0x16 && first.second.size>=43 && first.second[5]==2.toByte())
        val all=ByteArrayOutputStream(); all.write(first.second)
        var ccs=false
        repeat(16) { if(!ccs) { val (type,bytes)=readRecord(input); require(type==0x16 || type==0x14); all.write(bytes); ccs=type==0x14 } }
        require(ccs); val (type,bytes)=readRecord(input); require(type==0x17); all.write(bytes)
        val packet=all.toByteArray(); val got=packet.copyOfRange(11,43); packet.fill(0,11,43)
        require(MessageDigest.isEqual(got,hmac(secret,clientRandom+packet)))
    }
    fun applicationData(input: DataInputStream):InputStream = object: InputStream() {
        private var buffer=ByteArray(0); private var position=0
        private fun next() { while(position>=buffer.size) { val (type,bytes)=readRecord(input); if(type==0x14) continue; require(type==0x17); buffer=bytes.copyOfRange(5,bytes.size); position=0 } }
        override fun read():Int { next(); return buffer[position++].toInt() and 255 }
        override fun read(b:ByteArray,off:Int,len:Int):Int { if(len==0)return 0; next(); val n=minOf(len,buffer.size-position); buffer.copyInto(b,off,position,position+n); position+=n; return n }
    }
}
