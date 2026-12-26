package io.github.romanvht.byedpi.utility

import android.content.Context
import android.util.AtomicFile
import io.github.romanvht.byedpi.data.NoirStrategyCatalog
import io.github.romanvht.byedpi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext

/** No remote keys, redirects, cookies, tokens, private data or executable payloads. */
class NoirStrategyCatalogStore(context:Context) {
    // AtomicFile itself does not serialize concurrent readers and writers across instances.
    companion object { private val LOCK=Any() }
    class Unpublished : IllegalStateException("Catalogue not currently published")
    private val clientVersion=BuildConfig.VERSION_NAME.removeSuffix("-debug")
    private val state=AtomicFile(File(context.filesDir,"noir-strategy-catalog.json"))
    fun load():Pair<NoirStrategyCatalog.Saved,NoirStrategyCatalog.Verified>? = synchronized(LOCK) {
        if(!state.baseFile.exists()&&!File(state.baseFile.path+".bak").exists())return@synchronized null
        val bytes=state.openRead().use {
            val out=ByteArrayOutputStream()
            val buf=ByteArray(4096)
            while(true){val n=it.read(buf);if(n<0)break;if(out.size()+n>NoirStrategyCatalog.MAX_BYTES*2)throw IllegalArgumentException("Catalog state too large");out.write(buf,0,n)}
            out.toByteArray()
        }
        NoirStrategyCatalog.parseSaved(bytes,NoirStrategyCatalog.TRUSTED_SPKI)
    }
    fun commands():List<String> = if(!NoirStrategyCatalog.available)emptyList() else try {
        load()?.let { if(it.first.enabled)NoirStrategyCatalog.verify(it.second.envelope,NoirStrategyCatalog.TRUSTED_SPKI,it.first.sequence-1,clientVersion).commands else emptyList() } ?: emptyList()
    }catch(_:Exception){emptyList()}
    private fun save(s:NoirStrategyCatalog.Saved){
        val out=state.startWrite()
        try{out.write(NoirStrategyCatalog.encodeSaved(s));state.finishWrite(out)}
        catch(e:Exception){state.failWrite(out);throw e}
    }
    fun apply(candidate:NoirStrategyCatalog.Verified)=synchronized(LOCK){
        val existing=load()
        val verified=NoirStrategyCatalog.verify(candidate.envelope,NoirStrategyCatalog.TRUSTED_SPKI,(existing?.first?.sequence?:0)-1,clientVersion)
        if(existing!=null && verified.sequence==existing.first.sequence &&
            (existing.first.enabled || !verified.envelope.contentEquals(existing.second.envelope)))throw IllegalArgumentException("Catalogue already applied or changed")
        save(NoirStrategyCatalog.save(verified,true))
    }
    fun restoreBundled()=synchronized(LOCK){
        load()?.first?.let{ save(it.copy(enabled=false)) }
    }
    suspend fun check():NoirStrategyCatalog.Verified?=withContext(Dispatchers.IO){
        if(!NoirStrategyCatalog.available)throw IllegalStateException("Catalogue signing key not yet provisioned")
        val previous=load();val floor=previous?.first?.sequence?:0
        val connection=URI(NoirStrategyCatalog.URL).toURL().openConnection() as HttpsURLConnection
        try{
            connection.instanceFollowRedirects=false
            connection.connectTimeout=10000;connection.readTimeout=5000
            connection.setRequestProperty("Accept-Encoding","identity")
            connection.setRequestProperty("User-Agent","KINQ-NOIR-strategies")
            if(connection.responseCode==404)throw Unpublished()
            if(connection.responseCode!=200 || connection.contentLengthLong>NoirStrategyCatalog.MAX_BYTES)throw IllegalStateException("Catalogue unavailable")
            val context=coroutineContext
            val deadline=android.os.SystemClock.elapsedRealtime()+20000L
            val data=connection.inputStream.use{input->NoirStrategyCatalog.readBounded(input){
                context.ensureActive()
                if(android.os.SystemClock.elapsedRealtime()>deadline)throw IllegalStateException("Catalogue timeout")
            }}
            context.ensureActive()
            val candidate=NoirStrategyCatalog.verify(data,NoirStrategyCatalog.TRUSTED_SPKI,floor-1,clientVersion)
            if(previous!=null && candidate.sequence==floor){
                if(!candidate.envelope.contentEquals(previous.second.envelope))throw IllegalArgumentException("Catalogue edition changed")
                if(previous.first.enabled)null else candidate
            }else candidate
        }finally{connection.disconnect()}
    }
}
