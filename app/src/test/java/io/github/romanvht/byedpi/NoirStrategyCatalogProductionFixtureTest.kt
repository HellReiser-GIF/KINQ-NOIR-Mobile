package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.NoirStrategyCatalog
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

/** The actual owner-signed candidate file, not a synthetic signature fixture. */
class NoirStrategyCatalogProductionFixtureTest {
    private fun locate(vararg paths: String): File = paths.map(::File).first { it.isFile }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun productionSequenceTwoIsAuthenticFor133And134() {
        val file = locate("../updates/strategy-catalog.json", "updates/strategy-catalog.json")
        val bytes = file.readBytes()
        // This is the exact current edition qualification test. Review/update expected edition when
        // qualifying a future signed catalog data update, without modifying verifier rules.
        assertEquals("8161aea1ea640f4808c290ab62ba7224f4963f33a82ed73b7a84637c6736c2ac", sha(bytes))
        val pin = NoirStrategyCatalog.TRUSTED_SPKI
        assertEquals("206c55adcb341440ac2de7272a3b0a5f8fbeb41e4783620bb779e5421f6f4908", sha(Base64.getDecoder().decode(pin)))
        val verified = NoirStrategyCatalog.verify(bytes, pin, 1, "1.3.4")
        assertEquals(2, verified.sequence)
        assertEquals(32, verified.commands.size)
        assertEquals(32, verified.commands.distinct().size)
        val bundled = locate("src/main/assets/proxytest_strategies.list", "app/src/main/assets/proxytest_strategies.list")
            .readLines().map(String::trim).toSet()
        assertTrue(verified.commands.none { it in bundled })
        assertTrue(verified.commands.all { Regex("-(s|d|r)[1-8](\\+s)? -a1").matches(it) })
        assertEquals(16, verified.commands.count { "+s" in it })
        assertThrows(IllegalArgumentException::class.java) {
            NoirStrategyCatalog.verify(bytes, pin, 2, "1.3.3")
        }
        listOf("1.3.2", "1.3.5").forEach { version ->
            assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(bytes, pin, 0, version) }
        }
        assertEquals(2, NoirStrategyCatalog.verify(bytes, pin, 1, "1.3.3").sequence)
        val fallback = NoirStrategyCatalog.parseSaved(
            NoirStrategyCatalog.encodeSaved(NoirStrategyCatalog.save(verified, false)), pin)
        assertEquals(2, fallback.first.sequence)
        assertFalse(fallback.first.enabled)
        assertEquals(verified.commands, fallback.second.commands)
    }
}
