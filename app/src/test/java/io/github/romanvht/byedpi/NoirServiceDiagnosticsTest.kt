package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.NoirService
import io.github.romanvht.byedpi.data.NoirServiceDiagnostics
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class NoirServiceDiagnosticsTest {
    @Test fun targetsSeparateServiceAndHaveOneExplicitWss() {
        val yt = NoirServiceDiagnostics.targets(NoirService.YOUTUBE)
        val discord = NoirServiceDiagnostics.targets(NoirService.DISCORD)
        assertEquals(15, yt.size)
        assertEquals(13, discord.size)
        assertEquals(28, (yt + discord).map { it.id }.distinct().size)
        assertEquals(14, yt.map { it.host }.distinct().size)
        assertEquals(12, discord.map { it.host }.distinct().size)
        assertTrue((yt + discord).all { it.path.startsWith("/") && !it.path.startsWith("//") })
        assertTrue(yt.none { it.websocket })
        assertEquals("wss://gateway.discord.gg/?v=10&encoding=json", discord.single { it.websocket }.endpoint)
    }
    @Test fun responseEvidenceDoesNotPromoteErrorsOrRedirectsToActualPlayback() {
        val target = NoirServiceDiagnostics.targets(NoirService.YOUTUBE).last()
        assertEquals("http-error", NoirServiceDiagnostics.classify(target, "HTTP/1.1 404 Not Found\r\n\r\n", null, 10).status)
        assertEquals("ok", NoirServiceDiagnostics.classify(target, "HTTP/1.1 302 Found\r\n\r\n", null, 10).status)
        assertEquals("protocol-error", NoirServiceDiagnostics.classify(target, "garbage", null, 10).status)
    }
    @Test fun actualUpgradeNeeds101AndValidChallenge() {
        val target = NoirServiceDiagnostics.targets(NoirService.DISCORD).single { it.websocket }
        val nonce = "dGhlIHNhbXBsZSBub25jZQ=="
        val accept = NoirServiceDiagnostics.websocketAccept(nonce)
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", accept)
        val good = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
        assertEquals("ws-ok", NoirServiceDiagnostics.classify(target, good, nonce, 10).status)
        assertEquals("ws-rejected", NoirServiceDiagnostics.classify(target, good.replace(accept,"wrong"), nonce, 10).status)
        assertEquals("ws-rejected", NoirServiceDiagnostics.classify(target, "HTTP/1.1 200 OK\r\n\r\n", nonce, 10).status)
        assertEquals("ws-rejected", NoirServiceDiagnostics.classify(target, good.replace("Connection: Upgrade","Connection: close"), nonce, 10).status)
    }
    @Test fun rejectsLocalTargetsAndOnlyAllowsLocalProxy() {
        listOf("127.0.0.1","10.0.0.1","192.168.1.1","169.254.1.1","198.18.0.1","100.64.0.1","::1","fc00::1","2001:db8::1").forEach {
            assertFalse(it, NoirServiceDiagnostics.isPublicAddress(InetAddress.getByName(it)))
        }
        assertTrue(NoirServiceDiagnostics.isPublicAddress(InetAddress.getByName("8.8.8.8")))
        assertEquals("127.0.0.1",NoirServiceDiagnostics.localProxyHost("0.0.0.0"))
        assertNull(NoirServiceDiagnostics.localProxyHost("192.168.1.1"))
    }
}
