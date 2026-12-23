package io.github.romanvht.byedpi
import io.github.romanvht.byedpi.data.NoirProfiles
import io.github.romanvht.byedpi.data.NoirPresentation
import io.github.romanvht.byedpi.data.NoirTestScope
import io.github.romanvht.byedpi.data.NoirHttpResponse
import io.github.romanvht.byedpi.data.Command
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
        assertEquals(16, NoirProfiles.initial((1..40).map { "-s$it" }).size)
    }
    @Test fun profileMigrationPreservesUserCommandAndPin() {
        val user = Command("-s1", false, "my custom name")
        val merged = NoirProfiles.mergeInitial(listOf(user), listOf("-s1", "-r1+s"))
        assertEquals(user, merged.first())
        assertEquals(1, merged.count { it.text == user.text })
        assertTrue(merged.any { it.text == "-r1+s" })
        assertEquals(merged, NoirProfiles.mergeInitial(merged, listOf("-s1", "-r1+s")))
    }
    @Test fun focusedChecksAreDistinctAndBounded() {
        assertEquals(24, NoirTestScope.YOUTUBE_QUICK.builtinLimit)
        assertNull(NoirTestScope.YOUTUBE_FULL.builtinLimit)
        assertEquals(3, NoirTestScope.YOUTUBE_QUICK.sites!!.size)
        assertEquals(3, NoirTestScope.DISCORD_QUICK.sites!!.size)
        assertEquals(6, NoirTestScope.BOTH_QUICK.sites!!.distinct().size)
        assertNull(NoirTestScope.ACTIVE.sites)
        assertEquals(NoirTestScope.ACTIVE, NoirTestScope.fromId("unknown"))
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
