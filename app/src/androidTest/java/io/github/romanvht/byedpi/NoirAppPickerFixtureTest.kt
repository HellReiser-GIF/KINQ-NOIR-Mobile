package io.github.romanvht.byedpi

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.romanvht.byedpi.adapters.AppSelectionAdapter
import io.github.romanvht.byedpi.data.AppInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Fixture packages only. Filtering does not perform clicks, write preferences, or launch network activity. */
@RunWith(AndroidJUnit4::class)
class NoirAppPickerFixtureTest {
    @Test fun selectedFilterAndSearchPublishCorrectCountsWithoutChangingSelection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val apps = listOf(
                AppInfo("Ёлка Фото", "fixture.photo", true),
                AppInfo("Notes", "fixture.notes", false),
                AppInfo("Browser", "fixture.browser", true)
            )
            var counts = Triple(-1, -1, -1)
            val adapter = AppSelectionAdapter(instrumentation.targetContext, apps) { shown, total, selected ->
                counts = Triple(shown, total, selected)
            }
            try {
                adapter.setFilter("", false)
                assertEquals(Triple(3, 3, 2), counts)
                assertEquals(3, adapter.getItemCount())
                adapter.setFilter("", true)
                assertEquals(Triple(2, 3, 2), counts)
                assertEquals(2, adapter.getItemCount())
                adapter.setFilter("елка PHOTO", true)
                assertEquals(Triple(1, 3, 2), counts)
                adapter.setFilter("notes", true)
                assertEquals(Triple(0, 3, 2), counts)
                adapter.setFilter("notes", false)
                assertEquals(Triple(1, 3, 2), counts)
                adapter.setFilter("", false)
                assertEquals(Triple(3, 3, 2), counts)
                adapter.setFilter("", false)
                assertEquals(Triple(3, 3, 2), counts)
                assertEquals(listOf(true, false, true), apps.map { it.isSelected })
            } finally { adapter.close() }
        }
    }
}
