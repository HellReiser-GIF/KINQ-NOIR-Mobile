package io.github.romanvht.byedpi

import android.Manifest
import android.content.Context
import android.os.Build
import android.view.KeyEvent
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.romanvht.byedpi.activities.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Smoke tests for the actual update button and remote-control focus. Run on phone & TV emulators. */
@RunWith(AndroidJUnit4::class)
class NoirUpdateEntryPointTest {
    private fun prepare(mode: String): Context {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            test.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        context.getSharedPreferences("noir_presentation", Context.MODE_PRIVATE).edit().putString("mode",mode).commit()
        PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean("auto_connect",false).commit()
        return context
    }

    @Test fun phoneButtonOpensRealUpdateScreen() {
        prepare("phone")
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.noir_update_button)).perform(scrollTo(),click())
            onView(withId(R.id.noir_update_status)).check(matches(isDisplayed()))
            onView(withId(R.id.noir_update_action)).check(matches(isDisplayed()))
        }
    }

    @Test fun tvButtonIsFocusableAndDpadActivates() {
        prepare("tv")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val button = activity.findViewById<View>(R.id.noir_update_button)
                assertTrue(button.isFocusable)
                assertTrue(button.requestFocus())
            }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            onView(withId(R.id.noir_update_status)).check(matches(isDisplayed()))
            onView(withId(R.id.noir_update_action)).check(matches(isDisplayed()))
        }
    }
}
