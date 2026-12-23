package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.*
import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class NoirUpdatePolicyTest {
    private val digest = "a".repeat(64)
    private val current = NoirVersion(1,2,0)
    private fun release(version: String, suffix: String = "-rc.1", draft: Boolean = false, foreign: Boolean = false,
                        manifest: Boolean = true, digestValue: String = "sha256:$digest", size: Long = 5120000): String {
        val tag = "v$version$suffix"
        val name = "KINQ-NOIR-Mobile-$version.apk"
        val prefix = if (foreign) "https://evil.example/" else "https://github.com/${NoirUpdateReleasePolicy.REPO}/releases/download/$tag/"
        val hash = if (manifest) ", {\"name\":\"SHA256SUMS.txt\",\"state\":\"uploaded\",\"size\":78,\"browser_download_url\":\"${prefix}SHA256SUMS.txt\"}" else ""
        return """{"tag_name":"$tag","draft":$draft,"prerelease":${suffix.isNotEmpty()},"published_at":"2026-01-01T00:00:00Z","assets":[{"name":"$name","state":"uploaded","size":$size,"browser_download_url":"$prefix$name","digest":"$digestValue"}$hash]}"""
    }
    private fun pick(vararg rows: String) = NoirUpdateReleasePolicy.select(rows.joinToString(",", "[", "]"), current, includePrereleases = true)
    private fun expectReason(reason: NoirUpdateException.Reason, block: () -> Unit) {
        val ex = assertThrows(NoirUpdateException::class.java) { block() }
        assertEquals(reason, ex.reason)
    }

    @Test fun comparesNumericVersionsStrictly() {
        assertTrue(NoirVersion.parse("1.10.0")!! > NoirVersion.parse("1.9.9")!!)
        listOf("v1.2.3", "1.2.3-rc.1", "1.02.3", "-1.2.3", "1.2", "1.2.2147483648").forEach { assertNull(it, NoirVersion.parse(it)) }
    }
    @Test fun selectsLatestNumericAndPrefersStable() {
        assertEquals("v1.3.0", pick(release("1.2.0"), release("1.3.0","-rc.2"), release("1.9.0", draft=true), release("1.3.0",""))!!.tag)
        assertEquals("v1.3.0-rc.3", pick(release("1.3.0","-rc.3"), release("1.3.0","-rc.2"))!!.tag)
        assertNull(pick(release("1.2.0",""), release("1.1.0"), release("1.5.0", draft=true)))
    }
    @Test fun productionDefaultNeverOffersPrereleases() {
        fun stableOnly(vararg rows: String) = NoirUpdateReleasePolicy.select(rows.joinToString(",", "[", "]"), current)
        assertNull(stableOnly(release("1.9.0", "-rc.3"), release("1.2.0", "")))
        assertEquals("v1.3.0", stableOnly(release("1.9.0", "-rc.3"), release("1.3.0", ""))!!.tag)
        assertNull(stableOnly(release("1.9.0", "", draft=true)))
    }
    @Test fun blocksArbitraryDownloadsAndOversizedMetadata() {
        expectReason(NoirUpdateException.Reason.INVALID_METADATA) { pick(release("1.3.0", foreign=true)) }
        expectReason(NoirUpdateException.Reason.INVALID_METADATA) { pick(release("1.3.0", manifest=false)) }
        expectReason(NoirUpdateException.Reason.INVALID_METADATA) { pick(release("1.3.0", digestValue="sha256:abc")) }
        expectReason(NoirUpdateException.Reason.INVALID_METADATA) { pick(release("1.3.0", size=NoirUpdateReleasePolicy.MAX_APK_BYTES+1)) }
    }
    @Test fun verifiesExactNamedChecksumAndApiAgreement() {
        val selected = pick(release("1.3.0"))!!
        val name = selected.apk.name
        assertEquals(digest, NoirUpdateReleasePolicy.expectedChecksum("$digest  $name\n${"b".repeat(64)}  SOURCE.zip\n", selected))
        assertEquals(digest, NoirUpdateReleasePolicy.parseChecksum("${digest.uppercase()} *$name\r\n", name))
        expectReason(NoirUpdateException.Reason.CHECKSUM) { NoirUpdateReleasePolicy.expectedChecksum("${"b".repeat(64)}  $name", selected) }
        expectReason(NoirUpdateException.Reason.CHECKSUM) { NoirUpdateReleasePolicy.parseChecksum("$digest  $name\n$digest *$name", name) }
        expectReason(NoirUpdateException.Reason.CHECKSUM) { NoirUpdateReleasePolicy.parseChecksum("$digest  $name.old", name) }
    }
    @Test fun onlyHttpsGitHubCdnRedirectsAccepted() {
        assertTrue(NoirUpdateReleasePolicy.assetRedirectAllowed(URI("https://release-assets.githubusercontent.com/assets/file?sig=foo")))
        listOf("http://release-assets.githubusercontent.com/a", "https://release-assets.githubusercontent.com.evil.example/a", "https://user@release-assets.githubusercontent.com/a", "https://objects.githubusercontent.com:8443/a", "https://localhost/a", "https://github.com/HellReiser-GIF/KINQ-NOIR-Mobile/releases/download/elsewhere").forEach {
            assertFalse(it, NoirUpdateReleasePolicy.assetRedirectAllowed(URI(it)))
        }
    }
    @Test fun packageVersionAndSignerMustMatch() {
        val old = NoirUpdatePackagePolicy.Identity("com.kinq.noir.mobile", "1.2.0", 120, setOf("a"))
        val next = old.copy(versionName="1.3.0",versionCode=130)
        val expected = NoirVersion(1,3,0)
        NoirUpdatePackagePolicy.verify(old,next,expected)
        expectReason(NoirUpdateException.Reason.PACKAGE) { NoirUpdatePackagePolicy.verify(old,next.copy(packageName="com.evil"),expected) }
        expectReason(NoirUpdateException.Reason.SIGNATURE) { NoirUpdatePackagePolicy.verify(old,next.copy(signers=setOf("a","b")),expected) }
        expectReason(NoirUpdateException.Reason.SIGNATURE) { NoirUpdatePackagePolicy.verify(old,next.copy(signers=emptySet()),expected) }
        expectReason(NoirUpdateException.Reason.VERSION) { NoirUpdatePackagePolicy.verify(old,next.copy(versionCode=120),expected) }
        expectReason(NoirUpdateException.Reason.VERSION) { NoirUpdatePackagePolicy.verify(old,next.copy(versionName="1.4.0"),expected) }
        expectReason(NoirUpdateException.Reason.VERSION) { NoirUpdatePackagePolicy.verify(old,next,current) }
    }
}
