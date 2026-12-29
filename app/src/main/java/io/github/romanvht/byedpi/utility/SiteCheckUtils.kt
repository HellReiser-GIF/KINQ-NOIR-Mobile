package io.github.romanvht.byedpi.utility

import android.util.Log
import io.github.romanvht.byedpi.data.SiteResult
import io.github.romanvht.byedpi.data.NoirHttpResponse
import io.github.romanvht.byedpi.data.median
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.coroutineContext

class SiteCheckUtils(
    private val proxyIp: String,
    private val proxyPort: Int
) {

    suspend fun checkSitesAsync(
        sites: List<String>,
        requestsCount: Int,
        requestTimeout: Long,
        concurrentRequests: Int = 20,
        fullLog: Boolean,
        onSiteChecked: (suspend (SiteResult) -> Unit)? = null
    ): List<SiteResult> {
        val semaphore = Semaphore(concurrentRequests)
        return withContext(Dispatchers.IO) {
            val sslSocketFactory = SSLContext.getInstance("TLS").apply {
                init(null, null, null)
            }.socketFactory

            sites.map { site ->
                async {
                    semaphore.withPermit {
                        val result = checkSiteAccess(site, requestsCount, requestTimeout, sslSocketFactory)
                        coroutineContext.ensureActive()
                        if (fullLog) {
                            onSiteChecked?.invoke(result)
                        }
                        result
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun checkSiteAccess(
        site: String,
        requestsCount: Int,
        timeout: Long,
        sslSocketFactory: SSLSocketFactory
    ): SiteResult = withContext(Dispatchers.IO) {
        var responseCount = 0
        val responseTimes = mutableListOf<Long>()
        val httpCodes = mutableListOf<Int>()

        val formattedUrl = if (site.startsWith("http://") || site.startsWith("https://")) site
        else "https://$site"

        val url = try {
            URL(formattedUrl)
        } catch (_: Exception) {
            Log.e("SiteChecker", "Invalid URL: $formattedUrl")
            return@withContext SiteResult(site, 0, requestsCount, httpCodes = emptyList())
        }

        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(proxyIp, proxyPort))

        repeat(requestsCount) { attempt ->
            coroutineContext.ensureActive()
            Log.i("SiteChecker", "Attempt ${attempt + 1}/$requestsCount for $site")

            var connection: HttpURLConnection? = null
            val startTime = System.nanoTime()
            try {
                connection = url.openConnection(proxy) as HttpURLConnection
                if (connection is HttpsURLConnection) {
                    connection.sslSocketFactory = sslSocketFactory
                }
                connection.connectTimeout = (timeout * 1000).toInt()
                connection.readTimeout = (timeout * 1000).toInt()
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("Connection", "close")

                val responseCode = connection.responseCode
                if (responseCode in 100..599) httpCodes.add(responseCode)
                val reachable = NoirHttpResponse.reachable(responseCode, url, connection.getHeaderField("Location"))
                // Download at most a small initial fragment. Never read a full video/CDN body.
                // A failed read on an expected nonempty body is not a successful check.
                var valid = reachable
                if (reachable && responseCode in 200..299 && responseCode != 204 && responseCode != 205) {
                    val declaredLength = connection.contentLengthLong
                    if (declaredLength != 0L) {
                        val count = connection.inputStream.use { it.read(ByteArray(4096)) }
                        if (declaredLength > 0L && count <= 0) valid = false
                    }
                }
                if (valid) {
                    val responseTime = (System.nanoTime() - startTime) / 1_000_000
                    Log.i("SiteChecker", "Reachable $site: HTTP $responseCode in $responseTime ms")
                    responseTimes.add(responseTime)
                    responseCount++
                } else {
                    Log.w("SiteChecker", "Not reachable for $site: HTTP $responseCode")
                }

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SiteChecker", "Error accessing $site: ${e.message}")
            } finally {
                connection?.disconnect()
            }
        }

        SiteResult(site, responseCount, requestsCount, responseTimes.median(), httpCodes.distinct())
    }
}
