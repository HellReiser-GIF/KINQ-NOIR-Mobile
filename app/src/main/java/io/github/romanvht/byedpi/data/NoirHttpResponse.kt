package io.github.romanvht.byedpi.data

import java.net.URL

/** Treat a short successful response as reachability, not streaming quality. Never count an error page. */
object NoirHttpResponse {
    fun reachable(code: Int, requested: URL, redirect: String?): Boolean {
        if (code in 200..299) return true
        if (code !in 300..399 || redirect.isNullOrBlank()) return false
        val next = runCatching { URL(requested, redirect) }.getOrNull() ?: return false
        if (!next.protocol.equals(requested.protocol, ignoreCase = true)) return false
        val origin = requested.host.lowercase().trimEnd('.')
        val target = next.host.lowercase().trimEnd('.')
        return origin.isNotEmpty() && (target == origin || target.endsWith(".$origin"))
    }
}
