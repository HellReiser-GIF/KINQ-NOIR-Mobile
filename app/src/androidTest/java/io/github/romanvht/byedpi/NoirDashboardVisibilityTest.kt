package io.github.romanvht.byedpi

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.os.Build
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.romanvht.byedpi.activities.MainActivity
import io.github.romanvht.byedpi.data.FAILED_BROADCAST
import io.github.romanvht.byedpi.data.STARTED_BROADCAST
import io.github.romanvht.byedpi.data.SENDER
import io.github.romanvht.byedpi.data.Sender
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run ONLY in an isolated emulator with the synthetic QA app/account. No network connection is started. */
@RunWith(AndroidJUnit4::class)
class NoirDashboardVisibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val general get() = PreferenceManager.getDefaultSharedPreferences(context)
    private val appearance get() = context.getSharedPreferences("noir_dashboard", Context.MODE_PRIVATE)
    private val presentation get() = context.getSharedPreferences("noir_presentation", Context.MODE_PRIVATE)

    private fun snapshot(prefs: SharedPreferences): Map<String, Any?> = prefs.all.mapValues { (_, value) ->
        if (value is Set<*>) value.toSet() else value
    }

    private fun awaitVisibility(scenario: ActivityScenario<MainActivity>, id: Int, expected: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        var matched = false
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity -> matched = (activity.findViewById<View>(id)?.visibility == View.VISIBLE) == expected }
            if (matched) return
            SystemClock.sleep(70)
        }
        fail("Timed out waiting for visibility $id=$expected")
    }

    private fun prepare(form: String, cmd: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assertTrue(presentation.edit().putString("mode", form).commit())
        assertTrue(general.edit().putBoolean("auto_connect", false).putBoolean("byedpi_enable_cmd_settings", cmd).commit())
        assertTrue(appearance.edit().remove("layout_v1").commit())
    }

    private fun openCustomize() {
        onView(withId(R.id.noir_more_button)).perform(scrollTo(), click())
        onView(withText(context.getString(R.string.noir_dashboard_customize))).perform(click())
    }

    private fun assertVisible(activity: MainActivity, id: Int, expected: Boolean) {
        val view = activity.findViewById<View>(id)
        assertNotNull("Missing declared dashboard control: $id", view)
        assertEquals("Unexpected visibility of ${activity.resources.getResourceEntryName(id)}", expected, view.visibility == View.VISIBLE)
    }

    private fun assertMandatory(activity: MainActivity, cmd: Boolean) {
        listOf(R.id.status_button_card, R.id.noir_state, R.id.settings_button, R.id.noir_update_button, R.id.noir_more_button)
            .forEach { assertVisible(activity, it, true) }
        assertVisible(activity, R.id.strategy_button, cmd)
        if (!cmd) assertVisible(activity, R.id.editor_button, true)
    }

    private fun assertFocusTargets(activity: MainActivity) {
        val ids = listOf(R.id.status_button_card, R.id.noir_about, R.id.noir_diagnostics_button,
            R.id.strategy_button, R.id.editor_button, R.id.settings_button, R.id.test_proxy_button,
            R.id.domain_lists_button, R.id.telegram_proxy_button, R.id.noir_update_button,
            R.id.noir_more_button, R.id.noir_service_diagnostics_button, R.id.noir_strategy_catalog_button)
        for (id in ids) {
            val source = activity.findViewById<View>(id) ?: continue
            if (source.visibility != View.VISIBLE || !source.isEnabled) continue
            val targets = listOf(source.nextFocusUpId, source.nextFocusDownId, source.nextFocusLeftId,
                source.nextFocusRightId, source.nextFocusForwardId)
            for (target in targets) {
                val view = activity.findViewById<View>(target)
                assertNotNull("No explicit visible target $target from $id", view)
                assertTrue("Hidden/disabled focus target $target from $id", view.isShown && view.isEnabled && view.isFocusable)
            }
        }
    }

    @Test fun tvSimpleCustomRestartCriticalAndResetPreserveNonVisualPreferences() {
        prepare("tv", true)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Seed happens only during application start. Snapshot after the real Activity loaded.
            val before = snapshot(general)
            val beforePresentation = snapshot(presentation)
            scenario.onActivity { activity ->
                assertMandatory(activity, true)
                assertVisible(activity, R.id.telegram_proxy_button, false)
                assertVisible(activity, R.id.noir_service_diagnostics_button, false)
                assertVisible(activity, R.id.noir_diagnostics_button, false)
                assertFocusTargets(activity)
            }
            openCustomize()
            onView(withId(R.id.noir_dashboard_mode_custom)).perform(scrollTo(), click())
            onView(withId(R.id.noir_dashboard_opt_telegram)).perform(scrollTo(), click())
            onView(withId(android.R.id.button1)).perform(click())
            assertEquals("1|custom|telegram", appearance.getString("layout_v1", null))
            scenario.onActivity { activity ->
                assertMandatory(activity, true)
                assertVisible(activity, R.id.telegram_proxy_button, true)
                assertVisible(activity, R.id.noir_service_diagnostics_button, false)
                assertFocusTargets(activity)
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertVisible(activity, R.id.telegram_proxy_button, true)
                assertVisible(activity, R.id.noir_service_diagnostics_button, false)
                assertFocusTargets(activity)
            }
            // Explicit synthetic internal failure in an isolated test process; no service or VPN start.
            context.sendBroadcast(Intent(FAILED_BROADCAST).setPackage(context.packageName).putExtra(SENDER, Sender.entries.first().ordinal))
            awaitVisibility(scenario, R.id.noir_dashboard_problem, true)
            scenario.onActivity { activity ->
                assertVisible(activity, R.id.noir_dashboard_problem, true)
                assertVisible(activity, R.id.noir_service_diagnostics_button, true)
                assertFocusTargets(activity)
            }
            assertEquals("1|custom|telegram", appearance.getString("layout_v1", null))
            context.sendBroadcast(Intent(STARTED_BROADCAST).setPackage(context.packageName).putExtra(SENDER, Sender.entries.first().ordinal))
            awaitVisibility(scenario, R.id.noir_dashboard_problem, false)
            openCustomize()
            onView(withId(android.R.id.button3)).perform(click())
            assertFalse(appearance.contains("layout_v1"))
            scenario.onActivity { activity ->
                assertMandatory(activity, true)
                assertVisible(activity, R.id.telegram_proxy_button, false)
                assertVisible(activity, R.id.noir_service_diagnostics_button, false)
                assertFocusTargets(activity)
            }
            assertEquals(before, snapshot(general))
            assertEquals(beforePresentation, snapshot(presentation))
        }
    }

    @Test fun phoneSimpleEditorFallbackAndAdvancedDoNotBypassCommandGate() {
        prepare("phone", false)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertMandatory(activity, false)
                assertVisible(activity, R.id.test_proxy_button, false)
                assertVisible(activity, R.id.domain_lists_button, false)
            }
            // Exercise the new entry in the existing General settings screen as well as More.
            onView(withId(R.id.settings_button)).perform(scrollTo(), click())
            val before = snapshot(general)
            val beforePresentation = snapshot(presentation)
            onView(withText(context.getString(R.string.noir_dashboard_customize))).perform(click())
            onView(withId(R.id.noir_dashboard_mode_advanced)).perform(scrollTo(), click())
            onView(withId(android.R.id.button1)).perform(click())
            pressBack()
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertMandatory(activity, false)
                assertVisible(activity, R.id.telegram_proxy_button, true)
                assertVisible(activity, R.id.noir_service_diagnostics_button, true)
                assertVisible(activity, R.id.test_proxy_button, false)
                assertVisible(activity, R.id.domain_lists_button, false)
            }
            assertEquals(before, snapshot(general))
            assertEquals(beforePresentation, snapshot(presentation))
        }
    }
}
