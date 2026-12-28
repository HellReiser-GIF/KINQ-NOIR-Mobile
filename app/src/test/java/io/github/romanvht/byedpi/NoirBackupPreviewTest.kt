package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.*
import org.junit.Assert.*
import org.junit.Test

class NoirBackupPreviewTest {
    private fun backup(version: String = "1.3.5") = AppSettings(
        app = "fixture",
        version = version,
        history = listOf(Command("PRIVATE_COMMAND", name = "PRIVATE_NAME")),
        apps = emptyList(),
        domainLists = listOf(DomainList("id","PRIVATE_LIST", listOf("private.example"))),
        settings = mapOf("PRIVATE_KEY" to "PRIVATE_VALUE")
    )

    @Test fun previewContainsOnlyVersionAndCounts() {
        val result = NoirBackupPreview.from(backup())
        assertEquals(NoirBackupPreview("1.3.5",1,1,0,1), result)
        assertFalse(result.toString().contains("PRIVATE"))
        assertFalse(result.toString().contains("private.example"))
    }

    @Test fun malformedOrLongVersionIsNeverEchoed() {
        for (invalid in listOf("PRIVATE_TOKEN", "1.3.5\nsecret", "1.3.5" + "0".repeat(100), "1.3.5-<x>", "1.3.5-private"))
            assertNull(NoirBackupPreview.from(backup(invalid)).version)
        assertEquals("1.3.5-debug", NoirBackupPreview.from(backup("1.3.5-debug")).version)
    }

    @Test fun missingIsDistinctFromEmptyAndEmptyRequiresExplicitSelection() {
        val b = backup().copy(history = null, apps = emptyList())
        val result = NoirBackupPreview.from(b)
        assertNull(result.historyCount)
        assertEquals(0, result.appsCount)
        assertFalse(NoirBackupPreview.selectedByDefault(null))
        assertFalse(NoirBackupPreview.selectedByDefault(0))
        assertTrue(NoirBackupPreview.selectedByDefault(1))
    }
}
