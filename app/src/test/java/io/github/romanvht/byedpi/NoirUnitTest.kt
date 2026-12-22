package io.github.romanvht.byedpi
import io.github.romanvht.byedpi.data.NoirProfiles
import io.github.romanvht.byedpi.data.NoirPresentation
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
        assertEquals(6, NoirProfiles.initial((1..40).map { "-s$it" }).size)
    }
    @Test fun parserPreservesQuotedTokens() {
        assertEquals(listOf("--hosts", "a.example b.example", "-p", "1080"), shellSplit("""--hosts "a.example b.example" -p 1080"""))
    }
    @Test fun parserSupportsDefaultProfile() {
        assertEquals(listOf("-o1", "-a1", "-r-5+se"), shellSplit(NoirProfiles.defaultCommand))
    }
}
