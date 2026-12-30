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

    @Test fun productionSequenceThreeIsAuthenticFor133Through135() {
        val file = locate("../qa/fixtures/strategy-catalog-seq3.json", "qa/fixtures/strategy-catalog-seq3.json")
        val bytes = file.readBytes()
        // This is the exact current edition qualification test. Review/update expected edition when
        // qualifying a future signed catalog data update, without modifying verifier rules.
        assertEquals("e67de6186d3e2607adb6135025dd0d0d617e5c2849f997d32f57a07080ecfc2a", sha(bytes))
        val pin = NoirStrategyCatalog.TRUSTED_SPKI
        assertEquals("206c55adcb341440ac2de7272a3b0a5f8fbeb41e4783620bb779e5421f6f4908", sha(Base64.getDecoder().decode(pin)))
        val verified = NoirStrategyCatalog.verify(bytes, pin, 2, "1.3.5")
        assertEquals(3, verified.sequence)
        assertEquals(32, verified.commands.size)
        assertEquals(32, verified.commands.distinct().size)
        val bundled = locate("src/main/assets/proxytest_strategies.list", "app/src/main/assets/proxytest_strategies.list")
            .readLines().map(String::trim).toSet()
        assertTrue(verified.commands.none { it in bundled })
        assertTrue(verified.commands.all { Regex("-(s|d|r)[1-8](\\+s)? -a1").matches(it) })
        assertEquals(16, verified.commands.count { "+s" in it })
        assertThrows(IllegalArgumentException::class.java) {
            NoirStrategyCatalog.verify(bytes, pin, 3, "1.3.3")
        }
        listOf("1.3.2", "1.3.6", "1.3.8").forEach { version ->
            assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(bytes, pin, 0, version) }
        }
        assertEquals(3, NoirStrategyCatalog.verify(bytes, pin, 2, "1.3.3").sequence)
        assertEquals(3, NoirStrategyCatalog.verify(bytes, pin, 2, "1.3.4").sequence)
        val fallback = NoirStrategyCatalog.parseSaved(
            NoirStrategyCatalog.encodeSaved(NoirStrategyCatalog.save(verified, false)), pin)
        assertEquals(3, fallback.first.sequence)
        assertFalse(fallback.first.enabled)
        assertEquals(verified.commands, fallback.second.commands)
    }

    @Test fun productionSequenceFourAuthenticFor133Through138() {
        val old = locate("../qa/fixtures/strategy-catalog-seq3.json", "qa/fixtures/strategy-catalog-seq3.json").readBytes()
        val bytes = locate("../qa/fixtures/strategy-catalog-seq4.json", "qa/fixtures/strategy-catalog-seq4.json").readBytes()
        assertEquals("8c98161b7b350de56116ce5989fdd2d6b68c5ff2c79d99f6f33fb9db22b287b2", sha(bytes))
        val pin = NoirStrategyCatalog.TRUSTED_SPKI
        val before = NoirStrategyCatalog.verify(old, pin, 2, "1.3.5")
        listOf("1.3.3","1.3.4","1.3.5","1.3.6","1.3.7","1.3.8").forEach { ver ->
            val after = NoirStrategyCatalog.verify(bytes, pin, 3, ver)
            assertEquals(4, after.sequence)
            assertEquals(32, after.commands.size)
            assertEquals(before.commands, after.commands)
        }
        assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(bytes,pin,4,"1.3.8") }
        listOf("1.3.2","1.3.9").forEach { ver ->
            assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(bytes,pin,3,ver) }
        }
        val env = com.google.gson.JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
        val sig = Base64.getDecoder().decode(env.get("signature").asString)
        sig[0] = (sig[0].toInt() xor 1).toByte()
        env.addProperty("signature", Base64.getEncoder().encodeToString(sig))
        assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(env.toString().toByteArray(),pin,3,"1.3.8") }
        val verified = NoirStrategyCatalog.verify(bytes,pin,3,"1.3.8")
        val saved = NoirStrategyCatalog.parseSaved(NoirStrategyCatalog.encodeSaved(NoirStrategyCatalog.save(verified,false)),pin)
        assertEquals(4,saved.first.sequence)
        assertEquals(verified.commands,saved.second.commands)
    }

}
