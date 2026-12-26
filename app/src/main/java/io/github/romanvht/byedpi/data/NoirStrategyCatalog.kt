package io.github.romanvht.byedpi.data

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Data-only signed recipes: all executable arguments are emitted by this reviewed local compiler.
 * The remote catalogue supplies enum values and bounded integers only; no shell, path, host or URL. */
object NoirStrategyCatalog {
    const val URL = "https://raw.githubusercontent.com/HellReiser-GIF/KINQ-NOIR-Mobile/main/updates/strategy-catalog.json"
    // Provision a distinct offline RSA-3072+ catalogue key before releasing the feature.
    // Never use build/signing keys, test fixtures or network-provided keys as the trusted key.
    const val TRUSTED_SPKI = "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEA1sP2H5ypR0aIRvdEPHgDBlhRAE9a8afU7oUXgciWFbFaO7fIxwBfx/qWAfiqgIFYeQmDS3UjOuPQFfwRiam8cewtKM+9AEJUBP94jCFPTjCL+hsmybiV9pEvIvagNWJwKBZuSJUmUefz/DHiSqS4HAkDRkMZlcF3WgKsalEXsS0TFjsIeJqP3TRlzGCtkd6Ri01U/7mnJNH9wHjbUEgB/OF74APhrcatBoq2kUq/b7zGL3r+G0Hj0t68EWq/i0ZvYvrHaShLUP7OEbVMn0Uk4ynggnHeLSZy2l0mZP83ETrYdSiwKMmgkQTPyTvbZOXGnpW6m3Bx/spxdbxTvWoGpaO9zjB/mztRsotBfHCs52qeJEpM4G9RBG6C+CEgsJ0RuH+i5k4zgtCcqBDT/dylgPo3jecpUhx6dxBiX5acrOxI79Rf/9U+SVp8WMzQPV/pR885EzGxu55ViIy4aaIqoEnrKTP+brtgzfKqvrTbGRgryQWeVeox8taPlAJb4yFmXF+5euHfBeCb9Jy+ayNyVfc0VPCUFdGu9J5koAobfTnkXUkxtxi4uTGRfPpZA4IqbNVdUC+XQTi3hsLdosYAJqqbqWnwU5xXOkOEPfRQQ/qje+12UsfaAGtZ80CRuS5kp4sDqGqu6nHiUtTCQFIyWLroGb2YJxLiI3leb1tBLCUCAwEAAQ=="
    const val ENGINE = "17.3.0"
    const val MAX_BYTES = 65536
    const val MAX_ENTRIES = 32
    val available get() = TRUSTED_SPKI.isNotEmpty()
    data class Verified(val sequence: Int, val commands: List<String>, val envelope: ByteArray)
    data class Saved(val sequence: Int, val enabled: Boolean, val envelope: String)
    private fun bad(): Nothing = throw IllegalArgumentException("Invalid or incompatible signed strategy catalogue")
    private fun decode(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
    private fun parse(bytes: ByteArray): Any? {
        val reader = JsonReader(StringReader(decode(bytes))).apply { strictness=Strictness.STRICT }
        fun read(depth: Int): Any? {
            if(depth>8)bad()
            return when(reader.peek()){
                JsonToken.BEGIN_OBJECT->{
                    reader.beginObject(); val map=linkedMapOf<String,Any?>()
                    while(reader.hasNext()){
                        val k=reader.nextName()
                        if(map.containsKey(k) || map.size>=16)bad()
                        map[k]=read(depth+1)
                    }
                    reader.endObject();map
                }
                JsonToken.BEGIN_ARRAY->{
                    reader.beginArray();val list=mutableListOf<Any?>()
                    while(reader.hasNext()){
                        if(list.size>=MAX_ENTRIES)bad()
                        list.add(read(depth+1))
                    }
                    reader.endArray();list
                }
                JsonToken.STRING->reader.nextString()
                JsonToken.NUMBER->reader.nextString().let { if(!Regex("0|[1-9][0-9]{0,8}").matches(it))bad() else it.toInt() }
                JsonToken.BOOLEAN->reader.nextBoolean()
                else->bad()
            }
        }
        reader.use {
            val value=read(0)
            if(reader.peek()!=JsonToken.END_DOCUMENT)bad()
            return value
        }
    }
    private fun obj(value:Any?,vararg keys:String):Map<*,*> {
        val m=value as? Map<*,*> ?:bad()
        if(m.keys!=keys.toSet())bad()
        return m
    }
    private fun str(m:Map<*,*>,key:String)=m[key] as? String ?:bad()
    private fun num(m:Map<*,*>,key:String)=m[key] as? Int ?:bad()
    private fun b64(value:String,max:Int):ByteArray {
        val bytes=Base64.getDecoder().decode(value)
        if(bytes.isEmpty()||bytes.size>max||Base64.getEncoder().encodeToString(bytes)!=value)bad()
        return bytes
    }
    private fun version(s:String)=NoirVersion.parse(s)?:bad()
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun verify(envelope:ByteArray,spki:String,floor:Int,clientVersion:String?):Verified {
        if(envelope.size !in 1..MAX_BYTES || spki.isEmpty())bad()
        val out=obj(parse(envelope),"payload","sha256","signature")
        val payload=b64(str(out,"payload"),MAX_BYTES/2)
        val digest=str(out,"sha256")
        if(!Regex("[a-f0-9]{64}").matches(digest)||!MessageDigest.isEqual(digest.toByteArray(),sha(payload).toByteArray()))bad()
        val key=KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(b64(spki,4096))) as? RSAPublicKey ?:bad()
        if(key.modulus.bitLength() !in 3072..4096)bad()
        val sig=Signature.getInstance("SHA256withRSA")
        sig.initVerify(key);sig.update(payload)
        if(!sig.verify(b64(str(out,"signature"),512)))bad()
        val m=obj(parse(payload),"schema","sequence","platform","engine","minApp","maxApp","entries")
        val seq=num(m,"sequence")
        val min=version(str(m,"minApp"));val max=version(str(m,"maxApp"))
        if(min>max)bad()
        if(clientVersion!=null){val client=version(clientVersion);if(client<min||client>max)bad()}
        if(num(m,"schema")!=1 || seq !in 1..999999999 || seq<=floor || str(m,"platform")!="android" ||
            str(m,"engine")!=ENGINE)bad()
        val entries=m["entries"] as? List<*> ?:bad()
        if(entries.size !in 1..MAX_ENTRIES)bad()
        val commands=entries.map {
            val r=obj(it,"family","position","anchor")
            val prefix=when(str(r,"family")){"split"->"-s";"disorder"->"-d";"tls-record"->"-r";else->bad()}
            val position=num(r,"position")
            if(position !in 1..8)bad()
            val suffix=when(str(r,"anchor")){"bytes"->"";"sni"->"+s";else->bad()}
            "$prefix$position$suffix -a1"
        }
        if(commands.distinct().size!=commands.size)bad()
        return Verified(seq,commands,envelope.copyOf())
    }
    fun save(candidate:Verified,enabled:Boolean)=Saved(candidate.sequence,enabled,Base64.getEncoder().encodeToString(candidate.envelope))
    fun parseSaved(bytes:ByteArray,spki:String):Pair<Saved,Verified>{
        if(bytes.size !in 1..MAX_BYTES*2)bad()
        val m=obj(parse(bytes),"sequence","enabled","envelope")
        val sequence=num(m,"sequence")
        if(sequence<1)bad()
        val enabled=m["enabled"] as? Boolean ?:bad()
        val encoded=str(m,"envelope")
        val verified=verify(b64(encoded,MAX_BYTES),spki,sequence-1,null)
        if(verified.sequence!=sequence)bad()
        return Saved(sequence,enabled,encoded) to verified
    }
    fun encodeSaved(state:Saved):ByteArray =
        """{"sequence":${state.sequence},"enabled":${state.enabled},"envelope":"${state.envelope}"}""".toByteArray()
    fun readBounded(input:java.io.InputStream,check:()->Unit):ByteArray {
        val out=java.io.ByteArrayOutputStream(); val buf=ByteArray(4096)
        while(true){
            check();val n=input.read(buf);if(n<0)break
            if(out.size()+n>MAX_BYTES)bad()
            out.write(buf,0,n)
        }
        check();return out.toByteArray()
    }
    /** Keep every bundled strategy in a full test; reserve eight quick slots for signed recipes. */
    fun prioritize(bundled:List<String>,catalog:List<String>,limit:Int?):List<String> =
        if(limit==null)(catalog+bundled).distinct()
        else (catalog.filter { it !in bundled }.take(minOf(8,limit)) + bundled).distinct().take(limit)
}
