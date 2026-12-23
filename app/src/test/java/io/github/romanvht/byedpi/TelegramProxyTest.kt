package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.*
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.IvParameterSpec
import java.io.DataInputStream
import java.io.ByteArrayInputStream
import java.util.Base64
import java.security.MessageDigest

class TelegramProxyTest {
    private val secret = "0123456789abcdef0123456789abcdef"
    private fun link(host: String="1.1.1.1", port: String="443", key: String=secret) = "tg://proxy?server=$host&port=$port&secret=$key"
    @Test fun deepLinkRoundtrip() {
        val p=TelegramProxy.parse(link())!!
        assertEquals(link(),p.deepLink()); assertEquals(TelegramProxy.Kind.CLASSIC,p.kind)
        assertEquals(p,TelegramProxy.parse("https://t.me/proxy?server=1.1.1.1&port=443&secret=$secret"))
        assertEquals(TelegramProxy.Kind.PADDED,TelegramProxy.parse(link(key="dd$secret"))!!.kind)
        val ee="ee${secret}7777772e6578616d706c652e636f6d"
        assertEquals(TelegramProxy.Kind.FAKE_TLS,TelegramProxy.parse(link(key=ee))!!.kind)
    }
    @Test fun rejectsMalformedAndPrivate() {
        for (host in listOf("127.0.0.1","10.0.0.8","192.168.1.1","172.16.0.2","100.64.0.1","169.254.169.254","0.0.0.0","224.1.1.1","192.0.2.1","198.51.100.1","203.0.113.1","localhost","test.local","%5B%3A%3A1%5D","1.1.1.01")) assertNull(host,TelegramProxy.parse(link(host=host)))
        for (port in listOf("0","65536","-1","abc","1%26secret")) assertNull(TelegramProxy.parse(link(port=port)))
        for(key in listOf("","a","gg".repeat(16),"ee$secret","ee${secret}00","dd${secret}12")) assertNull(TelegramProxy.parse(link(key=key)))
        assertNull(TelegramProxy.parse(link()+"&server=8.8.8.8")); assertNull(TelegramProxy.parse(link()+"&unexpected=1")); assertNull(TelegramProxy.parse(link().replace("tg://proxy","https://evil.example/proxy")))
    }
    @Test fun ipv6AndDnsBoundaries() {
        assertTrue(TelegramProxy.isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")))
        for (host in listOf("::1","fc00::1","fe80::a","2001:db8::1","::ffff:127.0.0.1")) assertFalse(host,TelegramProxy.isPublicAddress(InetAddress.getByName(host)))
        assertNotNull(TelegramProxy.parse(link(host="proxy.example.com")))
    }
    @Test fun feedDedupAndRanking() {
        val p=TelegramProxy.parse(link())!!; val q=TelegramProxy.parse(link(host="8.8.8.8"))!!
        assertEquals(listOf(p,q), TelegramProxyCatalog.parseLines("${link()}\n${link()}\ninvalid\n${q.deepLink()}"))
        val good = TelegramProxyResult(p,190,true); val tcpOnly=TelegramProxyResult(q,3,false)
        assertEquals(listOf(good,tcpOnly), TelegramProxyProbe.ranked(listOf(tcpOnly,good)))
        val more=(1..30).map { TelegramProxy("1.1.1.$it",443,secret) }
        assertEquals(30,TelegramProxyCatalog.candidates(more,more).size)
    }
    @Test fun checksMtprotoResponseNonceAndLength() {
        val p=TelegramProxy.parse(link(key="dd$secret"))!!; val req=TelegramProxyProbe.request(p)
        assertTrue(req.padded); assertTrue(req.wire.size in 108..123); assertEquals(16,req.nonce.size)
        val payload=ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN).putLong(0).putLong(1).putInt(60).putInt(0x05162463).put(req.nonce).array()
        assertTrue(TelegramProxyProbe.validResponse(payload,req.nonce))
        assertFalse(TelegramProxyProbe.validResponse(payload,ByteArray(16))); assertFalse(TelegramProxyProbe.validResponse(payload.copyOf(30),req.nonce))
        payload[20]=0; assertFalse(TelegramProxyProbe.validResponse(payload,req.nonce))
    }
    @Test fun rotatedDiversifiedSearchDoesNotRepeat() {
        val a=(1..200).map { TelegramProxy("1.1.1.$it",443,secret) }
        val b=(1..200).map { TelegramProxy("8.8.8.$it",8443,"dd$secret") }
        val c=(1..200).map { TelegramProxy("proxy$it.example.com",80,"ee${secret}7777772e6578616d706c652e636f6d") }
        val sources=listOf(a,b,c)
        val first=TelegramProxyCatalog.plan(sources,emptySet(),17)
        assertEquals(240,first.size); assertEquals(3,first.map { it.kind }.toSet().size)
        val second=TelegramProxyCatalog.plan(sources,first.map { it.identity }.toSet(),19)
        assertEquals(240,second.size); assertTrue(first.intersect(second.toSet()).isEmpty())
    }
    @Test fun base64SecretIsNormalized() {
        val base64=Base64.getUrlEncoder().withoutPadding().encodeToString(TelegramProxy.decodeHex("ee${secret}7777772e6578616d706c652e636f6d"))
        assertEquals(TelegramProxy.Kind.FAKE_TLS,TelegramProxy.parse(link(key=base64))!!.kind)
    }
    @Test fun streamingCtrMatchesJceEvenForPartialReads() {
        val key=ByteArray(32){it.toByte()}; val iv=ByteArray(16){(31-it).toByte()}; val input=ByteArray(113){(it*7).toByte()}
        val reference=Cipher.getInstance("AES/CTR/NoPadding").apply{init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"),IvParameterSpec(iv))}.doFinal(input)
        val stream=TelegramProxyProbe.Ctr(key,iv)
        val actual=stream.update(input.copyOfRange(0,1))+stream.update(input.copyOfRange(1,4))+stream.update(input.copyOfRange(4,input.size))
        assertArrayEquals(reference,actual)
    }
    @Test fun fakeTlsClientAndServerHmacFixture() {
        val key=TelegramProxy.decodeHex(secret); val now=1_700_000_000L
        val (hello,digest)=FakeTlsCheck.clientHello("www.example.com",key,now)
        assertArrayEquals(digest,hello.copyOfRange(11,43))
        val copy=hello.copyOf();copy.fill(0,11,43)
        fun mac(b:ByteArray)=Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key,"HmacSHA256")) }.doFinal(b)
        val expected=mac(copy); val stamp=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(now.toInt()).array()
        for(i in 0..3) expected[28+i]=(expected[28+i].toInt() xor stamp[i].toInt()).toByte()
        assertArrayEquals(expected,digest)
        val body=ByteArray(40);body[0]=2; val handshake=FakeTlsCheck.record(0x16,body)
        val ccs=FakeTlsCheck.record(0x14,byteArrayOf(1));val cert=FakeTlsCheck.record(0x17,ByteArray(60){1})
        val server=handshake+ccs+cert;val serverMac=mac(digest+server);serverMac.copyInto(server,11)
        FakeTlsCheck.verifyServer(DataInputStream(ByteArrayInputStream(server)),key,digest)
        server[11]=(server[11].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java){FakeTlsCheck.verifyServer(DataInputStream(ByteArrayInputStream(server)),key,digest)}
    }
}
