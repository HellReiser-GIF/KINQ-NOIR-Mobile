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
    enum class Reason { NETWORK, RATE_LIMIT, CATALOG_NOT_FOUND, INVALID_METADATA, CHECKSUM, SIGNATURE, PACKAGE, VERSION, STORAGE, INSTALLER }
}

object NoirUpdateReleasePolicy {
    const val REPO = "HellReiser-GIF/KINQ-NOIR-Mobile"
    // First-party, small, owner-published metadata file. Do not query the rate-limited API on normal checks.
    const val CATALOG_URL = "https://raw.githubusercontent.com/$REPO/qa-phone-updater-e2e/qa-stage/catalog.json"
    const val API_URL = "https://api.github.com/repos/$REPO/releases?per_page=30"
    const val MAX_CATALOG_BYTES = 64L * 1024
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

    /**
     * The static release catalog contains either zero or one published stable release.
     * A malformed catalog is an error, never an apparent "up to date" result. The
     * publisher includes both actual GitHub SHA-256 digests and canonical asset URLs.
     */
    fun selectCatalog(json: String, installed: NoirVersion): NoirUpdateRelease? {
        try {
            val rows = JsonParser.parseString(json).asJsonArray
            if (rows.size() == 0) return null
            if (rows.size() != 1) invalid()
            val row = rows[0].asJsonObject
            if (row["draft"]?.asJsonPrimitive?.isBoolean != true || row["draft"].asBoolean ||
                row["prerelease"]?.asJsonPrimitive?.isBoolean != true || row["prerelease"].asBoolean) invalid()
            val published = row["published_at"]?.asJsonPrimitive ?: invalid()
            if (!published.isString) invalid()
            java.time.Instant.parse(published.asString)
            val assets = row.getAsJsonArray("assets") ?: invalid()
            if (assets.size() != 2) invalid()
            for (entry in assets) {
                val size = entry.asJsonObject["size"]?.asJsonPrimitive ?: invalid()
                if (!size.isNumber || !Regex("[1-9][0-9]{0,8}").matches(size.asString)) invalid()
            }
            // Validate even an older/current release before deciding it is not an update.
            val release = select(json, NoirVersion(0, 0, 0)) ?: invalid()
            if (release.preRelease || release.apk.apiDigest == null || release.manifest.apiDigest == null) invalid()
            return release.takeIf { it.version > installed }
        } catch (e: NoirUpdateException) { throw e }
        catch (e: Exception) { throw NoirUpdateException(NoirUpdateException.Reason.INVALID_METADATA, e) }
    }

    /**
     * Legacy API fallback is only for a not-yet-deployed catalog (HTTP 404). Never retry
     * throttled requests, use a proxy, silently accept corrupt data, or infer no update
     * from a network failure. An empty valid catalog denotes no published stable release.
     */
    internal suspend fun selectSources(installed: NoirVersion, catalog: suspend () -> String, api: suspend () -> String): NoirUpdateRelease? {
        val json = try { catalog() } catch (e: NoirUpdateException) {
            if (e.reason != NoirUpdateException.Reason.CATALOG_NOT_FOUND) throw e
            return select(api(), installed)
        }
        return selectCatalog(json, installed)
    }

    private fun parseAsset(tag: String, asset: JsonObject, maxBytes: Long): NoirUpdateAsset {
        val name = asset["name"]?.asString ?: invalid()
        if (asset["state"]?.asString != "uploaded") invalid()
        val size = asset["size"]?.asLong ?: invalid()
        if (size !in 1..maxBytes) invalid()
        val expected = "https://raw.githubusercontent.com/$REPO/qa-phone-updater-e2e/qa-stage/$tag/$name"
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
