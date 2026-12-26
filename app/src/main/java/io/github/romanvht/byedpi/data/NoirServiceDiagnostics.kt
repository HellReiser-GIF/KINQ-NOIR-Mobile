package io.github.romanvht.byedpi.data

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

/** Fixed service targets, never arbitrary user-supplied URLs. */
enum class NoirService { YOUTUBE, DISCORD }

data class NoirServiceTarget(
    val id: String, val host: String, val path: String, val websocket: Boolean = false,
) {
    val endpoint: String get() = (if (websocket) "wss://" else "https://") + host + path
}

data class NoirServiceResult(
    val target: NoirServiceTarget, val status: String, val httpStatus: Int? = null, val elapsedMs: Long? = null,
)

/** Only reachability evidence. Voice, chat login, playback and streams require manual functional tests. */
object NoirServiceDiagnostics {
    fun targets(service: NoirService): List<NoirServiceTarget> = when (service) {
        NoirService.YOUTUBE -> listOf(
            NoirServiceTarget("youtube-site", "www.youtube.com", "/"),
            NoirServiceTarget("youtube-connectivity", "www.youtube.com", "/generate_204"),
            NoirServiceTarget("youtube-root", "youtube.com", "/"),
            NoirServiceTarget("youtube-mobile", "m.youtube.com", "/"),
            NoirServiceTarget("youtube-short", "youtu.be", "/"),
            NoirServiceTarget("youtube-embed", "www.youtube-nocookie.com", "/"),
            NoirServiceTarget("youtube-api", "youtube.googleapis.com", "/youtube/v3/videos?part=id"),
            NoirServiceTarget("youtube-app-api", "youtubei.googleapis.com", "/"),
            NoirServiceTarget("youtube-image-cdn", "i.ytimg.com", "/"),
            NoirServiceTarget("youtube-image-alt", "i9.ytimg.com", "/"),
            NoirServiceTarget("youtube-static", "s.ytimg.com", "/"),
            NoirServiceTarget("youtube-avatars", "yt3.ggpht.com", "/"),
            NoirServiceTarget("youtube-avatars-alt", "yt3.googleusercontent.com", "/"),
            NoirServiceTarget("youtube-video-redirector", "redirector.googlevideo.com", "/"),
            NoirServiceTarget("youtube-video-manifest", "manifest.googlevideo.com", "/"),
        )
        NoirService.DISCORD -> listOf(
            NoirServiceTarget("discord-web", "discord.com", "/"),
            NoirServiceTarget("discord-discovery", "discord.com", "/api/v10/gateway"),
            NoirServiceTarget("discord-gateway", "gateway.discord.gg", "/?v=10&encoding=json", true),
            NoirServiceTarget("discord-cdn", "cdn.discordapp.com", "/embed/avatars/0.png"),
            NoirServiceTarget("discord-media", "media.discordapp.net", "/"),
            NoirServiceTarget("discord-image-proxy-1", "images-ext-1.discordapp.net", "/"),
            NoirServiceTarget("discord-image-proxy-2", "images-ext-2.discordapp.net", "/"),
            NoirServiceTarget("discord-updates", "updates.discord.com", "/"),
            NoirServiceTarget("discord-invites", "discord.gg", "/"),
            NoirServiceTarget("discord-legacy", "discordapp.com", "/"),
            NoirServiceTarget("discord-download", "stable.dl2.discordapp.net", "/"),
            NoirServiceTarget("discord-attachments", "discord-attachments-uploads-prd.storage.googleapis.com", "/"),
            NoirServiceTarget("discord-status", "discordstatus.com", "/"),
        )
    }

    /** The configured engine must be local. No user-defined remote proxy is contacted. */
    fun localProxyHost(host: String): String? = when (host) {
        "127.0.0.1", "localhost", "0.0.0.0" -> "127.0.0.1"
        "::1", "::", "[::1]" -> "::1"
        else -> null
    }

    fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 255 }
        if (address is Inet4Address) {
            return !(b[0] in listOf(0, 10, 127) || b[0] >= 224 ||
                b[0] == 100 && b[1] in 64..127 || b[0] == 169 && b[1] == 254 ||
                b[0] == 172 && b[1] in 16..31 ||
                b[0] == 192 && (b[1] == 168 || b[1] == 0 && b[2] in listOf(0, 2) || b[1] == 88 && b[2] == 99) ||
                b[0] == 198 && (b[1] in listOf(18,19) || b[1] == 51 && b[2] == 100) ||
                b[0] == 203 && b[1] == 0 && b[2] == 113)
        }
        if (address !is Inet6Address || address.scopeId != 0 || (b[0] and 0xe0) != 0x20) return false
        return !(b[0] == 0x20 && b[1] == 0x02 || b[0] == 0x20 && b[1] == 0x01 &&
            (b[2] < 2 || b[2] == 0x0d && b[3] == 0xb8) || b[0] == 0x3f && b[1] == 0xff && b[2] < 0x10)
    }

    fun websocketAccept(nonce: String): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-1").digest((nonce + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
    )

    /** Accept only an actual RFC6455 upgrade; an arbitrary HTTPS response is not a WSS pass. */
    fun classify(target: NoirServiceTarget, headerText: String, nonce: String?, elapsedMs: Long): NoirServiceResult {
        val lines = headerText.split("\r\n")
        val code = Regex("^HTTP/1\\.[01] ([0-9]{3})(?: .*)?$").matchEntire(lines.firstOrNull().orEmpty())
            ?.groupValues?.get(1)?.toIntOrNull() ?: return NoirServiceResult(target, "protocol-error", elapsedMs = elapsedMs)
        if (code !in 100..599) return NoirServiceResult(target, "protocol-error", elapsedMs = elapsedMs)
        if (!target.websocket) return NoirServiceResult(target, if (code in 200..399) "ok" else "http-error", code, elapsedMs)
        val fields = lines.drop(1).mapNotNull { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) null else line.substring(0,idx).trim().lowercase(Locale.ROOT) to line.substring(idx+1).trim()
        }.groupBy({ it.first }, { it.second })
        val upgrade = fields["upgrade"]?.flatMap { it.split(',') }?.any { it.trim().equals("websocket",true) } == true
        val connection = fields["connection"]?.flatMap { it.split(',') }?.any { it.trim().equals("upgrade",true) } == true
        val accept = nonce != null && fields["sec-websocket-accept"]?.singleOrNull() == websocketAccept(nonce)
        return NoirServiceResult(target, if (code == 101 && upgrade && connection && accept) "ws-ok" else "ws-rejected", code, elapsedMs)
    }
}
