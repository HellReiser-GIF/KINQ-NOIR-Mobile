package io.github.romanvht.byedpi.data

import java.net.URI
import java.util.Locale

/** HTTPS strategy probes: one request per endpoint in full service scopes, never a playback/voice guarantee. */
enum class NoirTestScope(
    val id: String, val builtinLimit: Int?, val sites: List<String>?, private val listIds: Set<String> = emptySet()
) {
    YOUTUBE_QUICK("youtube_quick", NoirProfiles.quickProfileCount, quickYoutube()),
    DISCORD_QUICK("discord_quick", NoirProfiles.quickProfileCount, quickDiscord()),
    BOTH_QUICK("both_quick", NoirProfiles.quickProfileCount, quickYoutube() + quickDiscord()),
    YOUTUBE_FULL("youtube_full", null, fullTargets(NoirService.YOUTUBE), setOf("youtube","googlevideo")),
    DISCORD_FULL("discord_full", null, fullTargets(NoirService.DISCORD), setOf("discord")),
    BOTH_FULL("both_full", null, fullTargets(NoirService.YOUTUBE) + fullTargets(NoirService.DISCORD), setOf("youtube","googlevideo","discord")),
    ACTIVE("active", null, null);

    val fullFocused: Boolean get() = listIds.isNotEmpty()

    fun resolveSites(lists: List<DomainList>): List<String> {
        if (this == ACTIVE) return lists.filter { it.isActive && !it.isDeleted }.flatMap { it.domains }.distinct()
        val preferred = sites.orEmpty()
        if (!fullFocused) return preferred
        // Explicit service selection includes visible corresponding lists, even if not active in custom scope.
        // List entries are hostnames only: never carry user paths, credentials, query strings or literal IPs.
        val listed = lists.filter { it.id in listIds && !it.isDeleted }.flatMap { it.domains }
            .mapNotNull(::safeListedHost).map { "https://$it/" }
        return (preferred + listed).distinctBy { URI(it).host.lowercase(Locale.ROOT) }
    }

    companion object {
        const val COVERAGE_REVISION = 3
        fun fromId(id: String?): NoirTestScope = entries.firstOrNull { it.id == id } ?: ACTIVE
    }
}

private fun safeListedHost(raw: String): String? {
    val host = raw.trim().lowercase(Locale.ROOT).removeSuffix(".")
    val labels = host.split('.')
    if (host.length > 253 || labels.size < 2 || labels.last().length < 2 ||
        !labels.last().all { it in 'a'..'z' } ||
        labels.last() in setOf("local","localhost","internal","test","example","invalid","home","onion") ||
        labels.any { !it.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) }) return null
    return host
}

private fun target(service: NoirService, ids: List<String>): List<String> {
    val available = NoirServiceDiagnostics.targets(service).associateBy { it.id }
    return ids.map { id -> available.getValue(id).let { "https://" + it.host + it.path } }
}

private fun quickYoutube() = target(NoirService.YOUTUBE,listOf("youtube-connectivity","youtube-root","youtube-mobile",
    "youtube-short","youtube-image-cdn","youtube-app-api"))
private fun quickDiscord() = target(NoirService.DISCORD,listOf("discord-discovery","discord-cdn","discord-media",
    "discord-updates","discord-invites","discord-legacy"))

private fun fullTargets(service: NoirService): List<String> {
    val quick = if (service == NoirService.YOUTUBE) quickYoutube() else quickDiscord()
    // WebSocket-labeled diagnostic target is HTTPS only in this test, not an upgrade or UDP measurement.
    return (quick + NoirServiceDiagnostics.targets(service).map { "https://" + it.host + it.path })
        .distinctBy { URI(it).host.lowercase(Locale.ROOT) }
}
