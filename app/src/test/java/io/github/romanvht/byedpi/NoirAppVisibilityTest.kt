package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.NoirAppVisibility
import org.junit.Assert.*
import org.junit.Test

class NoirAppVisibilityTest {
    @Test fun clearButtonAvailableForEitherControlAndWhitespace() {
        assertFalse(NoirAppVisibility.hasActiveFilter("", false))
        assertTrue(NoirAppVisibility.hasActiveFilter("", true))
        assertTrue(NoirAppVisibility.hasActiveFilter("notes", false))
        assertTrue(NoirAppVisibility.hasActiveFilter("  ", false))
        assertTrue(NoirAppVisibility.hasActiveFilter("notes", true))
    }
    @Test fun caseInsensitiveAndCyrillicAcrossLabelAndPackage() {
        assertTrue(NoirAppVisibility.matches("Ёлка Фото", "org.photo.app", false, "елка PHOTO", false))
        assertFalse(NoirAppVisibility.matches("Ёлка Фото", "org.photo.app", false, "unused", false))
    }
    @Test fun selectedOnlyPreservesSearchAndNeverMatchesUnselected() {
        assertTrue(NoirAppVisibility.matches("Telegram", "org.telegram", true, "telegram", true))
        assertFalse(NoirAppVisibility.matches("Telegram", "org.telegram", false, "telegram", true))
        assertFalse(NoirAppVisibility.matches("Telegram", "org.telegram", true, "discord", true))
    }
    @Test fun blankAndWhitespaceQueryShowEligibleApps() {
        assertTrue(NoirAppVisibility.matches("Any", "org.example", false, "  ", false))
        assertFalse(NoirAppVisibility.matches("Any", "org.example", false, "   ", true))
        assertTrue(NoirAppVisibility.matches("Any", "org.example", true, "   ", true))
    }
    @Test fun searchUsesLiteralTextNotRegularExpressions() {
        assertFalse(NoirAppVisibility.matches("Sample", "org.sample", true, ".*", false))
    }
}
