package io.github.romanvht.byedpi

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.romanvht.byedpi.activities.NoirServiceDiagnosticsActivity
import io.github.romanvht.byedpi.data.*
import io.github.romanvht.byedpi.utility.NoirDiagnosticHistoryStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Fixture-only screen test; never initiates a network request. Run only on a dedicated QA emulator. */
@RunWith(AndroidJUnit4::class)
class NoirDiagnosticTimelineEntryTest {
    @Test fun existingFullObservationRendersThreeAccessibleCountSegments() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("noir_diagnostic_history_v1", Context.MODE_PRIVATE)
        val original = prefs.all
        val service = NoirService.YOUTUBE
        try {
            prefs.edit().clear().commit()
            val rows = NoirServiceDiagnostics.targets(service).mapIndexed { i, target ->
                when (i) {
                    0 -> NoirServiceResult(target, "restricted", elapsedMs = 0)
                    1 -> NoirServiceResult(target, "timeout", elapsedMs = 7000)
                    else -> NoirServiceResult(target, "ok", 200, 125)
                }
            }
            val snapshot = NoirDiagnosticHistory.create(service, NoirDiagnosticSlot.A,
                NoirDiagnosticRouteKind.DIRECT, rows, 1000)!!
            NoirDiagnosticHistoryStore(context).save(snapshot)
            ActivityScenario.launch(NoirServiceDiagnosticsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val timeline = activity.findViewById<LinearLayout>(R.id.noirDiagnosticTimeline)
                    val bars = (0 until timeline.childCount).map { timeline.getChildAt(it) }.filterIsInstance<LinearLayout>()
                    assertEquals(1, bars.size)
                    val bar = bars.single()
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, bar.importantForAccessibility)
                    assertFalse(bar.isFocusable)
                    assertEquals(3, bar.childCount)
                    val weights = (0 until bar.childCount).map { (bar.getChildAt(it).layoutParams as LinearLayout.LayoutParams).weight }
                    assertEquals(listOf((rows.size - 2).toFloat(), 1f, 1f), weights)
                    val labels = (0 until timeline.childCount).map { timeline.getChildAt(it) }.filterIsInstance<android.widget.TextView>()
                    assertTrue(labels.any { it.text.toString() == activity.getString(R.string.noir_timeline_row, rows.size - 2, 1, 1, "125 ms") })
                    assertTrue(activity.findViewById<View>(R.id.noirServiceYouTube).isFocusable)
                }
            }
        } finally {
            val edit = prefs.edit().clear()
            // Store schema exclusively uses string values. Restore fixture-independent pre-test history.
            for ((key, value) in original) if (value is String) edit.putString(key, value)
            edit.commit()
        }
    }
}
