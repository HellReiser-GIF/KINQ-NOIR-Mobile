package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.NoirStrategyCatalog
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class NoirStrategyCatalogSeq5ProductionFixtureTest {
    private fun fixture(name:String): ByteArray =
        listOf("../qa/fixtures/$name","qa/fixtures/$name").map(::File).first{it.isFile}.readBytes()
    private fun sha(bytes:ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    @Test fun exactSignedSeq5CompatibleAndSameRecipes() {
        val old=fixture("strategy-catalog-seq4.json")
        val next=fixture("strategy-catalog-seq5.json")
        assertEquals("8c98161b7b350de56116ce5989fdd2d6b68c5ff2c79d99f6f33fb9db22b287b2",sha(old))
        assertEquals("eb04d2b6ca2c09f46a046721c3e892c355504de190a49f99030ad01f57502ef5",sha(next))
        val pin=NoirStrategyCatalog.TRUSTED_SPKI
        val prev=NoirStrategyCatalog.verify(old,pin,3,"1.3.8")
        listOf("1.3.3","1.3.4","1.3.5","1.3.6","1.3.7","1.3.8","1.3.9").forEach { ver ->
            val actual=NoirStrategyCatalog.verify(next,pin,4,ver)
            assertEquals(5,actual.sequence);assertEquals(32,actual.commands.size);assertEquals(prev.commands,actual.commands)
        }
    }
    @Test fun replayUnsupportedAndTamperedRejected() {
        val next=fixture("strategy-catalog-seq5.json");val pin=NoirStrategyCatalog.TRUSTED_SPKI
        listOf("1.3.2","1.3.10","1.4.0").forEach { ver -> assertThrows(IllegalArgumentException::class.java){NoirStrategyCatalog.verify(next,pin,4,ver)} }
        assertThrows(IllegalArgumentException::class.java){NoirStrategyCatalog.verify(next,pin,5,"1.3.9")}
        assertThrows(IllegalArgumentException::class.java){NoirStrategyCatalog.verify(fixture("strategy-catalog-seq4.json"),pin,5,"1.3.8")}
        val env=com.google.gson.JsonParser.parseString(next.toString(Charsets.UTF_8)).asJsonObject
        val sig=Base64.getDecoder().decode(env.get("signature").asString);sig[0]=(sig[0].toInt() xor 1).toByte()
        env.addProperty("signature",Base64.getEncoder().encodeToString(sig))
        assertThrows(IllegalArgumentException::class.java){NoirStrategyCatalog.verify(env.toString().toByteArray(),pin,4,"1.3.9")}
    }
    @Test fun savedFloorFiveSurvivesDisabledState() {
        val pin=NoirStrategyCatalog.TRUSTED_SPKI
        val next=NoirStrategyCatalog.verify(fixture("strategy-catalog-seq5.json"),pin,4,"1.3.9")
        val saved=NoirStrategyCatalog.parseSaved(NoirStrategyCatalog.encodeSaved(NoirStrategyCatalog.save(next,false)),pin)
        assertEquals(5,saved.first.sequence);assertFalse(saved.first.enabled)
        assertEquals(next.commands,saved.second.commands)
        assertThrows(IllegalArgumentException::class.java){NoirStrategyCatalog.verify(fixture("strategy-catalog-seq4.json"),pin,saved.first.sequence,"1.3.8")}
    }
}
