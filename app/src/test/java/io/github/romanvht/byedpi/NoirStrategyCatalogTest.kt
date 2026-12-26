package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.NoirStrategyCatalog
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.MessageDigest
import java.util.Base64
import org.junit.Test
import org.junit.Assert.*

class NoirStrategyCatalogTest {
    private val key:KeyPair by lazy { KeyPairGenerator.getInstance("RSA").apply {initialize(3072)}.generateKeyPair() }
    private fun b64(value:ByteArray)=Base64.getEncoder().encodeToString(value)
    private fun sign(body:String,badSignature:Boolean=false,badHash:Boolean=false):ByteArray {
        val bytes=body.toByteArray()
        val signature=Signature.getInstance("SHA256withRSA").apply {initSign(key.private);update(bytes)}.sign()
        if(badSignature)signature[0]=(signature[0].toInt() xor 1).toByte()
        val hash=if(badHash)"0".repeat(64) else MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        return """{"payload":"${b64(bytes)}","sha256":"$hash","signature":"${b64(signature)}"}""".toByteArray()
    }
    private val recipe="""{"family":"split","position":2,"anchor":"bytes"}"""
    private fun payload(entries:String=recipe,sequence:Int=2)=
        """{"schema":1,"sequence":$sequence,"platform":"android","engine":"17.3.0","minApp":"1.3.3","maxApp":"1.3.9","entries":[$entries]}"""
    private fun reject(bytes:ByteArray,floor:Int=0,spki:String=b64(key.public.encoded)){
        try{NoirStrategyCatalog.verify(bytes,spki,floor,"1.3.3");fail("must reject")}
        catch(e:Exception){ /* fail closed */ }
    }
    @Test fun signedRecipeAndFallbackKeepSequence(){
        val pub=b64(key.public.encoded)
        val candidate=NoirStrategyCatalog.verify(sign(payload()),pub,1,"1.3.3")
        assertEquals(listOf("-s2 -a1"),candidate.commands)
        val restored=NoirStrategyCatalog.parseSaved(NoirStrategyCatalog.encodeSaved(NoirStrategyCatalog.save(candidate,false)),pub)
        assertFalse(restored.first.enabled)
        assertEquals(2,restored.first.sequence)
        reject(sign(payload()),restored.first.sequence)
        assertEquals(listOf("-s2 -a1","stock"),NoirStrategyCatalog.prioritize(listOf("stock"),candidate.commands,null))
        assertEquals(listOf("stock"),NoirStrategyCatalog.prioritize(listOf("stock"),emptyList(),null))
    }
    @Test fun wrongKeySignatureHashAndOversize(){
        reject(sign(payload(),badSignature=true))
        reject(sign(payload(),badHash=true))
        val wrong=KeyPairGenerator.getInstance("RSA").apply {initialize(3072)}.generateKeyPair()
        reject(sign(payload()),spki=b64(wrong.public.encoded))
        reject(ByteArray(NoirStrategyCatalog.MAX_BYTES+1))
        reject(sign(payload()),spki="")
        try{NoirStrategyCatalog.readBounded(java.io.ByteArrayInputStream(ByteArray(NoirStrategyCatalog.MAX_BYTES+1))){};fail("oversize")}
        catch(_:IllegalArgumentException){}
        try{NoirStrategyCatalog.readBounded(java.io.ByteArrayInputStream(ByteArray(1))){throw java.util.concurrent.CancellationException()};fail("cancel")}
        catch(_:java.util.concurrent.CancellationException){}
        try{NoirStrategyCatalog.readBounded(object:java.io.InputStream(){override fun read():Int=throw java.io.IOException("offline")}){};fail("offline")}
        catch(_:java.io.IOException){}
    }
    @Test fun newRecipesStrictlyBounded(){
        listOf(
            payload(recipe.replace("split","exec")),payload(recipe.replace("2","0")),payload(recipe.replace("2","9")),
            payload(recipe.replace("bytes","host;curl")),payload(recipe+","+recipe),
            payload(recipe.replace("}",",\"raw\":\"-w /tmp/file\"}")),
            payload(recipe.replace("}",",\"position\":3}")),
            payload().replace("android","windows"),payload().replace("17.3.0","17.3.1"),
            payload().replace("1.3.3","1.4.0"),payload(List(33){recipe}.joinToString(","))
        ).forEach {reject(sign(it))}
    }
}
