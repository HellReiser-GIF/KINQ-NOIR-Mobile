package io.github.romanvht.byedpi

import com.google.gson.JsonParser
import io.github.romanvht.byedpi.data.NoirStrategyCatalog
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

/** Exact maintainer-signed data fixture; never packaged as an asset or used as a live URL. */
class NoirStrategyCatalogSeq6ProductionFixtureTest {
    private val pin = NoirStrategyCatalog.TRUSTED_SPKI
    private fun fixture(name: String): ByteArray =
        listOf("../qa/fixtures/$name", "qa/fixtures/$name").map(::File).first { it.isFile }.readBytes()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun envelope(bytes: ByteArray) = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
    private fun payload(bytes: ByteArray) = Base64.getDecoder().decode(envelope(bytes).get("payload").asString)

    @Test fun exactSignedPayloadOnlySequenceAndCompatibilityChanged() {
        val old = fixture("strategy-catalog-seq5.json")
        val next = fixture("strategy-catalog-seq6.json")
        assertEquals("eb04d2b6ca2c09f46a046721c3e892c355504de190a49f99030ad01f57502ef5", sha(old))
        assertEquals("d4acf1f3e7b1eec7836322ce5390e8567f9e7cae49eb5011892c8d002a270586", sha(next))
        assertEquals("3e948bd0f8654a36354764c1d98e72e64eebdfb8cc3300cd3cde02bde3a60f8d", sha(payload(next)))
        assertEquals("206c55adcb341440ac2de7272a3b0a5f8fbeb41e4783620bb779e5421f6f4908", sha(Base64.getDecoder().decode(pin)))
        val previous = JsonParser.parseString(payload(old).toString(Charsets.UTF_8)).asJsonObject
        val proposed = JsonParser.parseString(payload(next).toString(Charsets.UTF_8)).asJsonObject
        assertEquals(5, previous.get("sequence").asInt)
        assertEquals("1.3.9", previous.get("maxApp").asString)
        assertEquals(6, proposed.get("sequence").asInt)
        assertEquals("1.4.0", proposed.get("maxApp").asString)
        previous.addProperty("sequence", 6); previous.addProperty("maxApp", "1.4.0")
        assertEquals(previous, proposed)
        assertEquals(32, proposed.getAsJsonArray("entries").size())
    }

    @Test fun productionParserAcceptsCompatibleVersionsAndExactSame32Commands() {
        val old = fixture("strategy-catalog-seq5.json")
        val next = fixture("strategy-catalog-seq6.json")
        val previous = NoirStrategyCatalog.verify(old, pin, 4, "1.3.9")
        val clients = listOf("1.3.3", "1.3.4", "1.3.5", "1.3.6", "1.3.7", "1.3.8", "1.3.9", "1.3.10", "1.4.0")
        for (client in clients) {
            for (floor in 0..5) {
                val actual = NoirStrategyCatalog.verify(next, pin, floor, client)
                assertEquals(6, actual.sequence)
                assertEquals(32, actual.commands.size)
                assertEquals(previous.commands, actual.commands)
                assertArrayEquals(next, actual.envelope)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(old, pin, 4, "1.4.0") }
        for (client in listOf("1.3.2", "1.4.1", "2.0.0")) {
            assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(next, pin, 5, client) }
        }
    }

    @Test fun tamperedPayloadEvenWithRehashedDigestAndBadSignatureRejected() {
        val bytes = fixture("strategy-catalog-seq6.json")
        val badSig = envelope(bytes)
        val sig = Base64.getDecoder().decode(badSig.get("signature").asString)
        sig[0] = (sig[0].toInt() xor 1).toByte()
        badSig.addProperty("signature", Base64.getEncoder().encodeToString(sig))
        assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(badSig.toString().toByteArray(), pin, 5, "1.4.0") }
        val badPayload = envelope(bytes)
        val changed = payload(bytes).toString(Charsets.UTF_8).replace("\"maxApp\":\"1.4.0\"", "\"maxApp\":\"1.4.1\"").toByteArray()
        assertFalse(changed.contentEquals(payload(bytes)))
        badPayload.addProperty("payload", Base64.getEncoder().encodeToString(changed))
        badPayload.addProperty("sha256", sha(changed))
        assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(badPayload.toString().toByteArray(), pin, 5, "1.4.0") }
        val badDigest = envelope(bytes)
        badDigest.addProperty("sha256", "0".repeat(64))
        assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(badDigest.toString().toByteArray(), pin, 5, "1.4.0") }
    }

    @Test fun savedMonotonicFloorCannotReplaySeqSixOrEarlierEvenAfterDisable() {
        val bytes = fixture("strategy-catalog-seq6.json")
        val actual = NoirStrategyCatalog.verify(bytes, pin, 5, "1.4.0")
        for (enabled in listOf(true, false)) {
            val state = NoirStrategyCatalog.parseSaved(NoirStrategyCatalog.encodeSaved(NoirStrategyCatalog.save(actual, enabled)), pin)
            assertEquals(6, state.first.sequence); assertEquals(enabled, state.first.enabled)
            assertEquals(actual.commands, state.second.commands)
            assertArrayEquals(bytes, state.second.envelope)
            assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(bytes, pin, state.first.sequence, "1.4.0") }
            for (prior in 3..5) {
                assertThrows(IllegalArgumentException::class.java) {
                    NoirStrategyCatalog.verify(fixture("strategy-catalog-seq$prior.json"), pin, state.first.sequence, "1.3.3")
                }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { NoirStrategyCatalog.verify(bytes, pin, 7, "1.4.0") }
    }
}
