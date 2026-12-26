package io.github.romanvht.byedpi.data

/** Focused HTTPS checks; neither playback nor Discord voice/UDP is established by a success. */
enum class NoirTestScope(val id: String, val builtinLimit: Int?, val sites: List<String>?) {
    YOUTUBE_QUICK("youtube_quick", NoirProfiles.quickProfileCount, youtubeTargets()),
    DISCORD_QUICK("discord_quick", NoirProfiles.quickProfileCount, discordTargets()),
    BOTH_QUICK("both_quick", NoirProfiles.quickProfileCount, youtubeTargets() + discordTargets()),
    YOUTUBE_FULL("youtube_full", null, youtubeTargets()),
    DISCORD_FULL("discord_full", null, discordTargets()),
    BOTH_FULL("both_full", null, youtubeTargets() + discordTargets()),
    ACTIVE("active", null, null);

    companion object {
        fun fromId(id: String?): NoirTestScope = entries.firstOrNull { it.id == id } ?: ACTIVE
    }
}

private fun youtubeTargets(): List<String> = listOf(
    "https://www.youtube.com/generate_204",
    "https://www.youtube.com/robots.txt",
    "https://www.youtube.com/",
)

private fun discordTargets(): List<String> = listOf(
    "https://discord.com/api/v10/gateway",
    "https://discord.com/robots.txt",
    "https://cdn.discordapp.com/embed/avatars/0.png",
)
