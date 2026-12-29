package io.github.romanvht.byedpi
import io.github.romanvht.byedpi.data.NoirProfiles
import io.github.romanvht.byedpi.data.NoirPresentation
import io.github.romanvht.byedpi.data.NoirTestScope
import io.github.romanvht.byedpi.data.NoirHttpResponse
import io.github.romanvht.byedpi.data.Command
import io.github.romanvht.byedpi.data.StrategyResult
import io.github.romanvht.byedpi.data.SiteResult
import java.io.File
import java.net.URL
import io.github.romanvht.byedpi.utility.shellSplit
import org.junit.Assert.*
import org.junit.Test

class NoirUnitTest {
    @Test fun deviceRecommendsTvAndPhone() {
        assertEquals(NoirPresentation.TV, NoirPresentation.resolve(null, true))
        assertEquals(NoirPresentation.PHONE, NoirPresentation.resolve(null, false))
    }
    @Test fun explicitlyStoredModeOverridesDetection() {
        assertEquals(NoirPresentation.TV, NoirPresentation.resolve("tv", false))
        assertEquals(NoirPresentation.PHONE, NoirPresentation.resolve("phone", true))
    }
    @Test fun invalidModeDefaultsSafely() {
        assertNull(NoirPresentation.stored("invalid"))
        assertEquals(NoirPresentation.TV, NoirPresentation.resolve("invalid", true))
    }
    @Test fun startsWithDefaultEvenWithoutAsset() {
        val list = NoirProfiles.initial(emptyList())
        assertEquals(1, list.size)
        assertEquals(NoirProfiles.defaultCommand, list.first().text)
        assertTrue(list.first().pinned)
    }
    @Test fun noUnresolvedTemplatesOrDuplicates() {
        val list = NoirProfiles.initial(listOf("", "comment", "-a1", "-a1", "-n {sni}", "-d2", NoirProfiles.defaultCommand))
        assertEquals(3, list.size)
        assertTrue(list.all { it.pinned && it.name!!.startsWith("NOIR /") && !it.text.contains("{") })
    }
    @Test fun profileCountIsBounded() {
        assertEquals(160, NoirProfiles.initial((1..200).map { "-s$it" }).size)
    }
    @Test fun profileMigrationPreservesUserCommandAndPin() {
        val user = Command("-s1", false, "my custom name")
        val merged = NoirProfiles.mergeInitial(listOf(user), listOf("-s1", "-r1+s"))
        assertEquals(user, merged.first())
        assertEquals(1, merged.count { it.text == user.text })
        assertTrue(merged.any { it.text == "-r1+s" })
        assertEquals(merged, NoirProfiles.mergeInitial(merged, listOf("-s1", "-r1+s")))
    }
    private fun bundledCommands(): List<String> = listOf(
        File("src/main/assets/proxytest_strategies.list"),
        File("app/src/main/assets/proxytest_strategies.list")
    ).first { it.isFile }.readLines()

    @Test fun actualAssetExposesAllConcreteProfilesAndEveryTestVariant() {
        val lines = bundledCommands()
        val manual = NoirProfiles.initial(lines)
        assertEquals(101, manual.size)
        assertEquals(101, manual.map { it.text }.distinct().size)
        assertTrue(manual.none { it.text.contains("{") || it.text.contains("}") })
        val expanded = lines.map { it.replace("{sni}", "google.com") }
        val full = NoirProfiles.testCommands(expanded, null)
        assertEquals(117, full.size)
        assertEquals(NoirProfiles.defaultCommand, full.first())
        assertTrue(manual.all { it.text in full })
        val quick = NoirProfiles.testCommands(expanded, NoirProfiles.quickProfileCount)
        assertEquals(36, quick.size)
        assertEquals(36, quick.distinct().size)
        assertTrue(quick.all { it in full })
        assertTrue(listOf("-s", "-r", "-d", "-o", "-q", "-f", "-n").all { family ->
            quick.any { it.startsWith(family) }
        })
        assertTrue(quick.any { it.contains(" -At") })
    }

    @Test fun migrationAddsNewChoicesWithoutRestoringDeletedLegacyProfiles() {
        val lines = bundledCommands()
        val all = NoirProfiles.initial(lines)
        val old = all.take(NoirProfiles.legacyStarterCount).drop(1)
        val edited = old.first().copy(name = "my name", pinned = false)
        val history = listOf(edited) + old.drop(1)
        val migrated = NoirProfiles.mergeInitial(history, lines, legacySeeded = true)
        assertEquals(history, migrated.take(history.size))
        assertEquals(100, migrated.size)
        assertTrue(migrated.none { it.text == NoirProfiles.defaultCommand })
        assertEquals(migrated, NoirProfiles.mergeInitial(migrated, lines, legacySeeded = true))
    }

    @Test fun recommendedProfileRequiresComparableCompletedSuccessAndRanksLatency() {
        fun row(command: String, ok: Int, latency: Long, complete: Boolean = true, site: String = "example.com") =
            StrategyResult(command, ok, 2, 2, complete, mutableListOf(SiteResult(site, ok, 2, latency)))
        val fast = row("fast", 2, 100)
        val slow = row("slow", 2, 200)
        val partial = row("partial", 1, 50)
        assertEquals(fast, StrategyResult.bestVerified(listOf(slow, fast, partial)))
        assertNull(StrategyResult.bestVerified(listOf(partial)))
        assertNull(StrategyResult.bestVerified(listOf(fast, row("unfinished", 0, 0, false))))
        assertNull(StrategyResult.bestVerified(listOf(fast, row("other scope", 2, 50, site = "other.com"))))
    }

    @Test fun focusedChecksAreDistinctAndBounded() {
        assertEquals(36, NoirTestScope.YOUTUBE_QUICK.builtinLimit)
        assertNull(NoirTestScope.YOUTUBE_FULL.builtinLimit)
        assertEquals(6, NoirTestScope.YOUTUBE_QUICK.sites!!.size)
        assertEquals(6, NoirTestScope.DISCORD_QUICK.sites!!.size)
        assertEquals(12, NoirTestScope.BOTH_QUICK.sites!!.distinct().size)
        assertNull(NoirTestScope.ACTIVE.sites)
        assertEquals(NoirTestScope.ACTIVE, NoirTestScope.fromId("unknown"))
    }
    @Test fun fullCoverageIncludesVisibleListedDomainsAndDedupesHosts() {
        val lists = listOf(
            io.github.romanvht.byedpi.data.DomainList("youtube","YouTube",listOf("YouTube.com","jnn-pa.googleapis.com","https://bad.example","127.0.0.1","router.local"),false,true),
            io.github.romanvht.byedpi.data.DomainList("googlevideo","CDN",listOf("rr1---sn-test.googlevideo.com"),false,true),
            io.github.romanvht.byedpi.data.DomainList("discord","Discord",listOf("discord.com","discordcdn.com"),false,true))
        val yt = NoirTestScope.YOUTUBE_FULL.resolveSites(lists)
        val dc = NoirTestScope.DISCORD_FULL.resolveSites(lists)
        assertTrue(yt.contains("https://jnn-pa.googleapis.com/"))
        assertTrue(yt.contains("https://rr1---sn-test.googlevideo.com/"))
        assertTrue(dc.contains("https://discordcdn.com/"))
        assertTrue(yt.none { it.contains("bad.example") || it.contains("127.0.0.1") || it.contains("router.local") })
        assertEquals(yt.size, yt.map { java.net.URI(it).host }.distinct().size)
        assertEquals(yt.size + dc.size, NoirTestScope.BOTH_FULL.resolveSites(lists).size)
        assertTrue(NoirTestScope.YOUTUBE_FULL.fullFocused)
        assertFalse(NoirTestScope.ACTIVE.fullFocused)
    }
    @Test fun bestMeasuredPartialRequiresFreshCompletedComparableResults() {
        fun row(command: String, ok: Int, code: Int, rev: Int? = NoirTestScope.COVERAGE_REVISION, site: String = "youtube.com") =
            StrategyResult(command, ok, 2, 2, true,
                mutableListOf(SiteResult(site, ok, 2, 120L, listOf(code))), coverageRevision=rev)
        val best = row("best",1,200)
        val responseOnly = row("responseOnly",0,403)
        assertEquals(best, StrategyResult.bestObserved(listOf(responseOnly,best)))
        assertNull(StrategyResult.bestObserved(listOf(responseOnly)))
        assertNull(StrategyResult.bestObserved(listOf(row("old",2,200,null))))
        assertNull(StrategyResult.bestObserved(listOf(best,row("incomparable",1,200,site="discord.com"))))
        assertEquals(1,best.respondingTargets)
        assertNull(StrategyResult.bestVerified(listOf(best)))
    }
    @Test fun reachabilityRequiresSuccessOrSafeRedirect() {
        val requested = URL("https://discord.com/api/v10/gateway")
        assertTrue(NoirHttpResponse.reachable(200, requested, null))
        assertTrue(NoirHttpResponse.reachable(204, requested, null))
        assertTrue(NoirHttpResponse.reachable(302, requested, "/login"))
        assertTrue(NoirHttpResponse.reachable(301, requested, "https://www.discord.com/"))
        for (code in listOf(401, 403, 404, 429, 451, 502, 503)) {
            assertFalse(NoirHttpResponse.reachable(code, requested, null))
        }
        assertFalse(NoirHttpResponse.reachable(302, requested, "https://discord.com.evil.example/"))
        assertFalse(NoirHttpResponse.reachable(302, requested, "http://discord.com/"))
        assertFalse(NoirHttpResponse.reachable(302, requested, null))
    }
    @Test fun parserPreservesQuotedTokens() {
        assertEquals(listOf("--hosts", "a.example b.example", "-p", "1080"), shellSplit("""--hosts "a.example b.example" -p 1080"""))
    }
    @Test fun parserSupportsDefaultProfile() {
        assertEquals(listOf("-o1", "-a1", "-r-5+se"), shellSplit(NoirProfiles.defaultCommand))
    }
}
