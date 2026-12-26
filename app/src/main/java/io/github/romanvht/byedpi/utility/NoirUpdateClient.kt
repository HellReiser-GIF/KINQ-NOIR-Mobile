package io.github.romanvht.byedpi.utility

import io.github.romanvht.byedpi.data.NoirUpdateAsset
import io.github.romanvht.byedpi.data.NoirUpdateException
import io.github.romanvht.byedpi.data.NoirUpdateRelease
import io.github.romanvht.byedpi.data.NoirUpdateReleasePolicy
import io.github.romanvht.byedpi.data.NoirVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext

/** Anonymous HTTPS, fixed official repo, bounded metadata and files. No tokens or user data. */
class NoirUpdateClient {
    suspend fun findNewer(installed: NoirVersion): NoirUpdateRelease? = withContext(Dispatchers.IO) {
        NoirUpdateReleasePolicy.selectSources(
            installed,
            catalog = { readMetadata(URI(NoirUpdateReleasePolicy.CATALOG_URL), NoirUpdateReleasePolicy.MAX_CATALOG_BYTES, false).toString(Charsets.UTF_8) },
            api = { readMetadata(URI(NoirUpdateReleasePolicy.API_URL), NoirUpdateReleasePolicy.MAX_API_BYTES, false).toString(Charsets.UTF_8) }
        )
    }

    suspend fun downloadVerified(release: NoirUpdateRelease, directory: File, onPercent: suspend (Int) -> Unit): Pair<File, String> = withContext(Dispatchers.IO) {
        val manifest = readMetadata(release.manifest.url, NoirUpdateReleasePolicy.MAX_MANIFEST_BYTES, true)
        verifyBytes(manifest, release.manifest)
        val expected = NoirUpdateReleasePolicy.expectedChecksum(manifest.toString(Charsets.UTF_8), release)
        if (!directory.exists() && !directory.mkdirs() || !directory.isDirectory) throw NoirUpdateException(NoirUpdateException.Reason.STORAGE)
        val file = try { File.createTempFile("update-", ".apk", directory) }
        catch (e: IOException) { throw NoirUpdateException(NoirUpdateException.Reason.STORAGE, e) }
        var completed = false
        try {
            val connection = open(release.apk.url, true)
            try {
                val declared = connection.contentLengthLong
                if (declared != -1L && declared != release.apk.size) throw NoirUpdateException(NoirUpdateException.Reason.CHECKSUM)
                val sha = MessageDigest.getInstance("SHA-256")
                var total = 0L
                var previous = -1
                connection.inputStream.use { input ->
                    FileOutputStream(file).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            total += count
                            if (total > release.apk.size || total > NoirUpdateReleasePolicy.MAX_APK_BYTES) throw NoirUpdateException(NoirUpdateException.Reason.CHECKSUM)
                            try { output.write(buffer, 0, count) }
                            catch (e: IOException) { throw NoirUpdateException(NoirUpdateException.Reason.STORAGE, e) }
                            sha.update(buffer, 0, count)
                            val pct = (total * 100 / release.apk.size).toInt()
                            if (pct != previous) { previous = pct; onPercent(pct) }
                        }
                        try { output.fd.sync() }
                        catch (e: IOException) { throw NoirUpdateException(NoirUpdateException.Reason.STORAGE, e) }
                    }
                }
                if (total != release.apk.size || sha.digest().hex() != expected) throw NoirUpdateException(NoirUpdateException.Reason.CHECKSUM)
                coroutineContext.ensureActive()
            } finally { connection.disconnect() }
            completed = true
            file to expected
        } finally { if (!completed) file.delete() }
    }

    suspend fun verifyFile(file: File, expected: String): Boolean = withContext(Dispatchers.IO) {
        if (!file.isFile || file.length() !in 1..NoirUpdateReleasePolicy.MAX_APK_BYTES) return@withContext false
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var bytes = 0L
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                bytes += n
                if (bytes > NoirUpdateReleasePolicy.MAX_APK_BYTES) return@withContext false
                sha.update(buffer, 0, n)
            }
        }
        sha.digest().hex() == expected
    }

    private fun verifyBytes(bytes: ByteArray, asset: NoirUpdateAsset) {
        if (bytes.size.toLong() != asset.size) throw NoirUpdateException(NoirUpdateException.Reason.CHECKSUM)
        val digest = asset.apiDigest
        if (digest != null && MessageDigest.getInstance("SHA-256").digest(bytes).hex() != digest) throw NoirUpdateException(NoirUpdateException.Reason.CHECKSUM)
    }

    private suspend fun readMetadata(uri: URI, max: Long, asset: Boolean): ByteArray {
        val connection = open(uri, asset)
        try {
            if (connection.contentLengthLong > max) throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA)
            return connection.inputStream.use { input ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var n: Int
                while (true) {
                    coroutineContext.ensureActive()
                    n = input.read(buffer)
                    if (n < 0) break
                    if (result.size().toLong() + n > max) throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA)
                    result.write(buffer, 0, n)
                }
                result.toByteArray()
            }
        } finally { connection.disconnect() }
    }

    private suspend fun open(original: URI, asset: Boolean): HttpsURLConnection {
        var uri = original
        repeat(5) { hops ->
            coroutineContext.ensureActive()
            // Initial URLs are fixed owner catalog/API or the exact same-repo parsed browser_download_url.
            if (hops == 0 && !asset && uri.toString() !in setOf(NoirUpdateReleasePolicy.API_URL, NoirUpdateReleasePolicy.CATALOG_URL)) throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA)
            if (hops == 0 && asset && (uri.scheme != "https" || uri.host != "github.com" || uri.userInfo != null || uri.port != -1 || uri.query != null || uri.fragment != null || !uri.path.startsWith("/${NoirUpdateReleasePolicy.REPO}/releases/download/"))) {
                throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA)
            }
            if (hops > 0 && (!asset || !NoirUpdateReleasePolicy.assetRedirectAllowed(uri))) throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA)
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            var returned = false
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", "KINQ-NOIR-Mobile-Update")
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (!asset && uri.toString() == NoirUpdateReleasePolicy.API_URL) {
                    connection.setRequestProperty("Accept", "application/vnd.github+json")
                    connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                } else if (!asset) {
                    connection.setRequestProperty("Accept", "application/json")
                }
                when (connection.responseCode) {
                    200 -> { returned = true; return connection }
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location") ?: throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA)
                        uri = uri.resolve(location)
                    }
                    404 -> {
                        if (!asset && uri.toString() == NoirUpdateReleasePolicy.CATALOG_URL) {
                            throw NoirUpdateException(NoirUpdateException.Reason.CATALOG_NOT_FOUND)
                        }
                        throw NoirUpdateException(NoirUpdateException.Reason.NETWORK)
                    }
                    429 -> throw NoirUpdateException(NoirUpdateException.Reason.RATE_LIMIT)
                    403 -> {
                        if (!asset && connection.getHeaderField("X-RateLimit-Remaining") == "0") throw NoirUpdateException(NoirUpdateException.Reason.RATE_LIMIT)
                        throw NoirUpdateException(NoirUpdateException.Reason.NETWORK)
                    }
                    else -> throw NoirUpdateException(NoirUpdateException.Reason.NETWORK)
                }
            } finally { if (!returned) connection.disconnect() }
        }
        throw NoirUpdateException(NoirUpdateException.Reason.NETWORK)
    }
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
