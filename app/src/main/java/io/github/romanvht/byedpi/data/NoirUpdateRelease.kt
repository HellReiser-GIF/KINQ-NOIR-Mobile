package io.github.romanvht.byedpi.data

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.util.Locale

/** Only numeric application versions and official stable/RC release tags are accepted. */
data class NoirVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<NoirVersion> {
    override fun compareTo(other: NoirVersion): Int = compareValuesBy(this, other, NoirVersion::major, NoirVersion::minor, NoirVersion::patch)
    override fun toString(): String = "$major.$minor.$patch"
    companion object {
        fun parse(text: String): NoirVersion? {
            val m = Regex("(0|[1-9]\\d{0,8})\\.(0|[1-9]\\d{0,8})\\.(0|[1-9]\\d{0,8})").matchEntire(text) ?: return null
            return NoirVersion(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
    }
}

data class NoirUpdateAsset(val name: String, val url: URI, val size: Long, val apiDigest: String?)
data class NoirUpdateRelease(val version: NoirVersion, val tag: String, val apk: NoirUpdateAsset, val manifest: NoirUpdateAsset, val preRelease: Boolean)

class NoirUpdateException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason { NETWORK, RATE_LIMIT, INVALID_METADATA, CHECKSUM, SIGNATURE, PACKAGE, VERSION, STORAGE, INSTALLER }
}

object NoirUpdateReleasePolicy {
    const val REPO = "HellReiser-GIF/KINQ-NOIR-Mobile"
    const val API_URL = "https://api.github.com/repos/$REPO/releases?per_page=30"
    const val MAX_APK_BYTES = 100L * 1024 * 1024
    const val MAX_MANIFEST_BYTES = 64L * 1024
    const val MAX_API_BYTES = 2L * 1024 * 1024
    private val hashRegex = Regex("[a-fA-F0-9]{64}")
    private val tagRegex = Regex("v([0-9]+\\.[0-9]+\\.[0-9]+)(?:-rc\\.([1-9][0-9]{0,8}))?")
    private val redirectHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")

    private data class Candidate(val json: JsonObject, val tag: String, val version: NoirVersion, val rc: Int?)

    /** Public in-app updater is stable-only. Prerelease opt-in is available to offline test fixtures only. */
    fun select(json: String, installed: NoirVersion, includePrereleases: Boolean = false): NoirUpdateRelease? {
        try {
            val candidates = JsonParser.parseString(json).asJsonArray.mapNotNull { entry ->
                val r = entry.asJsonObject
                if (r.get("draft")?.asBoolean != false || r.get("published_at")?.isJsonNull != false) return@mapNotNull null
                val tag = r.get("tag_name")?.asString ?: return@mapNotNull null
                val m = tagRegex.matchEntire(tag) ?: return@mapNotNull null
                val version = NoirVersion.parse(m.groupValues[1]) ?: return@mapNotNull null
                val rc = m.groupValues[2].takeIf(String::isNotEmpty)?.toIntOrNull()
                if (r.get("prerelease")?.asBoolean != (rc != null) || version <= installed) return@mapNotNull null
                if (rc != null && !includePrereleases) return@mapNotNull null
                Candidate(r, tag, version, rc)
            }
            // Stable wins over RC of the same version; among RCs prefer highest suffix.
            val newest = candidates.maxWithOrNull(compareBy<Candidate> { it.version }.thenBy { it.rc ?: Int.MAX_VALUE }) ?: return null
            val apkName = "KINQ-NOIR-Mobile-${newest.version}.apk"
            val list = newest.json.getAsJsonArray("assets") ?: invalid()
            val apkJson = list.filter { it.asJsonObject["name"]?.asString == apkName }.singleOrNull()?.asJsonObject ?: invalid()
            val manifestJson = list.filter { it.asJsonObject["name"]?.asString in setOf("SHA256SUMS", "SHA256SUMS.txt") }.singleOrNull()?.asJsonObject ?: invalid()
            val apk = parseAsset(newest.tag, apkJson, MAX_APK_BYTES)
            val manifest = parseAsset(newest.tag, manifestJson, MAX_MANIFEST_BYTES)
            return NoirUpdateRelease(newest.version, newest.tag, apk, manifest, newest.rc != null)
        } catch (e: NoirUpdateException) { throw e }
        catch (e: Exception) { throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA, e) }
    }

    private fun parseAsset(tag: String, asset: JsonObject, maxBytes: Long): NoirUpdateAsset {
        val name = asset["name"]?.asString ?: invalid()
        if (asset["state"]?.asString != "uploaded") invalid()
        val size = asset["size"]?.asLong ?: invalid()
        if (size !in 1..maxBytes) invalid()
        val expected = "https://github.com/$REPO/releases/download/$tag/$name"
        if (asset["browser_download_url"]?.asString != expected) invalid()
        val digest = asset["digest"]?.takeUnless { it.isJsonNull }?.asString?.let {
            if (!it.startsWith("sha256:") || !hashRegex.matches(it.substringAfter(":"))) invalid()
            it.substringAfter(":").lowercase(Locale.ROOT)
        }
        return NoirUpdateAsset(name, URI(expected), size, digest)
    }

    /** Standard sha256sum format. Missing, duplicate or conflicting entries fail closed. */
    fun parseChecksum(manifest: String, expectedName: String): String {
        val matches = manifest.lineSequence().mapNotNull { line ->
            val m = Regex("^([a-fA-F0-9]{64})[ \\t]+\\*?(.+?)\\s*$").matchEntire(line.trimEnd()) ?: return@mapNotNull null
            if (m.groupValues[2] == expectedName) m.groupValues[1].lowercase(Locale.ROOT) else null
        }.toList()
        return matches.singleOrNull() ?: throw NoirUpdateException(NoirUpdateException.Reason.CHECKSUM)
    }

    fun expectedChecksum(manifest: String, release: NoirUpdateRelease): String {
        val sha = parseChecksum(manifest, release.apk.name)
        if (release.apk.apiDigest != null && release.apk.apiDigest != sha) throw NoirUpdateException(NoirUpdateException.Reason.CHECKSUM)
        return sha
    }

    /** GitHub redirects asset downloads to its own release CDN. Never follow arbitrary hosts or HTTP. */
    fun assetRedirectAllowed(uri: URI): Boolean = uri.scheme == "https" && uri.userInfo == null &&
        (uri.port == -1 || uri.port == 443) && uri.fragment == null &&
        (uri.host?.lowercase(Locale.ROOT) in redirectHosts)

    private fun invalid(): Nothing = throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA)
}
