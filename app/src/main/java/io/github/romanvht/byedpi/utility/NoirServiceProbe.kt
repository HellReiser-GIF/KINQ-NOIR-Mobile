package io.github.romanvht.byedpi.utility

import io.github.romanvht.byedpi.data.NoirService
import io.github.romanvht.byedpi.data.NoirServiceDiagnostics
import io.github.romanvht.byedpi.data.NoirServiceResult
import io.github.romanvht.byedpi.data.NoirServiceTarget
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.resume

/** One manual, bounded operation only. No cookie store, account token, redirects or response bodies. */
object NoirServiceProbe {
    // DNS can be non-interruptible. Keep a bounded, shared pool/queue even after cancellation.
    private val worker = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8)) { task ->
        Thread(task, "NoirServiceProbe").apply { isDaemon = true }
    }
    private const val TIMEOUT_MS = 7000L
    private const val MAX_HEADER_BYTES = 16 * 1024
    private val random = SecureRandom()

    suspend fun check(service: NoirService, proxy: Proxy): List<NoirServiceResult> =
        checkTargets(service, proxy, NoirServiceDiagnostics.targets(service))

    /** Retry only a caller-selected subset of the fixed public endpoints. */
    suspend fun checkTargets(service: NoirService, proxy: Proxy, targets: List<NoirServiceTarget>): List<NoirServiceResult> = coroutineScope {
        require(targets.isNotEmpty() && targets.distinct().size == targets.size &&
            targets.all { it in NoirServiceDiagnostics.targets(service) })
        val limit = Semaphore(2)
        targets.map { endpoint ->
            async { limit.withPermit { checkOne(endpoint, proxy) } }
        }.awaitAll()
    }

    private suspend fun checkOne(target: NoirServiceTarget, proxy: Proxy): NoirServiceResult =
        withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val socketRef = AtomicReference<Socket?>()
                val future = try {
                    worker.submit {
                        val started = System.nanoTime()
                        fun elapsed() = (System.nanoTime() - started) / 1_000_000
                        val result = try {
                            val addresses = InetAddress.getAllByName(target.host)
                            if (addresses.isEmpty()) NoirServiceResult(target, "dns-error", elapsedMs = elapsed())
                            else if (addresses.any { !NoirServiceDiagnostics.isPublicAddress(it) })
                                NoirServiceResult(target, "restricted", elapsedMs = elapsed())
                            else {
                                val address = addresses.firstOrNull { it.address.size == 4 } ?: addresses[0]
                                val raw = Socket(proxy)
                                socketRef.set(raw)
                                if (!continuation.isActive) throw IOException("cancelled")
                                raw.use {
                                    raw.connect(InetSocketAddress(address, 443), 4500)
                                    raw.soTimeout = 4500
                                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                                    (factory.createSocket(raw, target.host, 443, true) as SSLSocket).use { tls ->
                                        tls.soTimeout = 4500
                                        tls.sslParameters = tls.sslParameters.apply {
                                            endpointIdentificationAlgorithm = "HTTPS"
                                            serverNames = listOf(SNIHostName(target.host))
                                        }
                                        tls.startHandshake()
                                        val nonce = if (target.websocket) ByteArray(16).also(random::nextBytes)
                                            .let { Base64.getEncoder().encodeToString(it) } else null
                                        val request = buildString {
                                            append(if (target.websocket) "GET " else "HEAD ")
                                            append(target.path).append(" HTTP/1.1\r\nHost: ").append(target.host).append("\r\n")
                                            append("User-Agent: KINQ-NOIR-Diagnostics\r\n")
                                            if (nonce != null) {
                                                append("Connection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\n")
                                                append("Sec-WebSocket-Key: ").append(nonce).append("\r\n")
                                            } else append("Connection: close\r\n")
                                            append("\r\n")
                                        }
                                        tls.outputStream.apply { write(request.toByteArray(Charsets.US_ASCII)); flush() }
                                        val headers = ByteArrayOutputStream()
                                        val input = tls.inputStream
                                        var tail = 0
                                        var done = false
                                        while (headers.size() < MAX_HEADER_BYTES) {
                                            val value = input.read()
                                            if (value == -1) break
                                            headers.write(value)
                                            tail = (tail shl 8) or value
                                            if (tail == 0x0d0a0d0a) { done = true; break }
                                        }
                                        if (done) NoirServiceDiagnostics.classify(target, headers.toString("US-ASCII"), nonce, elapsed())
                                        else NoirServiceResult(target, "protocol-error", elapsedMs = elapsed())
                                    }
                                }
                            }
                        } catch (_: UnknownHostException) {
                            NoirServiceResult(target, "dns-error", elapsedMs = elapsed())
                        } catch (_: SocketTimeoutException) {
                            NoirServiceResult(target, "timeout", elapsedMs = elapsed())
                        } catch (_: SSLException) {
                            NoirServiceResult(target, "tls-error", elapsedMs = elapsed())
                        } catch (_: NoRouteToHostException) {
                            NoirServiceResult(target, "no-route", elapsedMs = elapsed())
                        } catch (_: ConnectException) {
                            NoirServiceResult(target, "connection-refused", elapsedMs = elapsed())
                        } catch (_: Exception) {
                            NoirServiceResult(target, "network-error", elapsedMs = elapsed())
                        } finally {
                            runCatching { socketRef.getAndSet(null)?.close() }
                        }
                        if (continuation.isActive) continuation.resume(result)
                    }
                } catch (_: RejectedExecutionException) {
                    continuation.resume(NoirServiceResult(target, "worker-busy"))
                    return@suspendCancellableCoroutine
                }
                continuation.invokeOnCancellation {
                    runCatching { socketRef.getAndSet(null)?.close() }
                    future.cancel(true)
                }
            }
        } ?: NoirServiceResult(target, "timeout", elapsedMs = TIMEOUT_MS)
}
