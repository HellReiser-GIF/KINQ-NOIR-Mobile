package io.github.romanvht.byedpi.utility

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.NoirDashboard
import io.github.romanvht.byedpi.data.NoirDashboardMode
import io.github.romanvht.byedpi.data.NoirDashboardSection
import io.github.romanvht.byedpi.data.NoirPresentation

/** Shared rendering and persistence for presentation settings only. */
object NoirDashboardUi {
    private const val KEY = "layout_v1"
    private fun prefs(context: Context) = context.getSharedPreferences("noir_dashboard", Context.MODE_PRIVATE)

    private fun isTvLayout(context: Context): Boolean {
        val deviceTv = (context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        val mode = try {
            context.getSharedPreferences("noir_presentation", Context.MODE_PRIVATE).getString("mode", null)
        } catch (_: ClassCastException) { null }
        return NoirPresentation.resolve(mode, deviceTv) == NoirPresentation.TV
    }

    fun read(context: Context): NoirDashboard = try {
        NoirDashboard.decode(prefs(context).getString(KEY, null))
    } catch (_: ClassCastException) {
        NoirDashboard()
    }

    private fun save(context: Context, next: NoirDashboard, reset: Boolean = false): Boolean {
        val dashboardPrefs = prefs(context)
        // A single, small UI-only record. A failed disk write must not become an
        // apparent successful save; never clear general app preferences.
        val previous = try { dashboardPrefs.getString(KEY, null) } catch (_: ClassCastException) { null }
        val editor = dashboardPrefs.edit()
        if (reset) editor.remove(KEY) else editor.putString(KEY, next.encode())
        if (!editor.commit()) {
            // SharedPreferences can update its in-memory map before a failed disk write.
            // Restore the previous value on a best-effort basis, without touching other keys.
            val rollback = dashboardPrefs.edit()
            if (previous == null) rollback.remove(KEY) else rollback.putString(KEY, previous)
            rollback.commit()
            Toast.makeText(context, R.string.noir_dashboard_save_error, Toast.LENGTH_LONG).show()
            return false
        }
        return true
    }

    fun show(activity: Activity, televisionLayout: Boolean = isTvLayout(activity), onApplied: (NoirDashboard) -> Unit = {}) = with(activity) {
        val dashboard = read(activity)
        fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val modes = RadioGroup(this).apply { orientation = LinearLayout.VERTICAL }
        val modeIds = mapOf(NoirDashboardMode.SIMPLE to R.id.noir_dashboard_mode_simple,
            NoirDashboardMode.ADVANCED to R.id.noir_dashboard_mode_advanced,
            NoirDashboardMode.CUSTOM to R.id.noir_dashboard_mode_custom)
        val modeLabels = mapOf(NoirDashboardMode.SIMPLE to R.string.noir_dashboard_simple,
            NoirDashboardMode.ADVANCED to R.string.noir_dashboard_advanced,
            NoirDashboardMode.CUSTOM to R.string.noir_dashboard_custom)
        modeIds.forEach { (mode, id) ->
            modes.addView(RadioButton(this).apply {
                this.id = id
                setText(modeLabels.getValue(mode))
                minHeight = dp(56)
                textSize = 16f
                isFocusable = true
            }, RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        container.addView(modes)
        container.addView(TextView(this).apply { setText(R.string.noir_dashboard_hint); textSize = 14f })
        val optionContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val optionIds = mapOf(NoirDashboardSection.EDITOR to R.id.noir_dashboard_opt_editor,
            NoirDashboardSection.TEST to R.id.noir_dashboard_opt_test, NoirDashboardSection.DOMAINS to R.id.noir_dashboard_opt_domains,
            NoirDashboardSection.TELEGRAM to R.id.noir_dashboard_opt_telegram, NoirDashboardSection.SERVICE_DIAGNOSTICS to R.id.noir_dashboard_opt_service_diagnostics,
            NoirDashboardSection.CATALOG to R.id.noir_dashboard_opt_catalog, NoirDashboardSection.DIAGNOSTICS to R.id.noir_dashboard_opt_diagnostics)
        val optionLabels = mapOf(NoirDashboardSection.EDITOR to R.string.noir_profiles,
            NoirDashboardSection.TEST to R.string.noir_test, NoirDashboardSection.DOMAINS to R.string.noir_domains,
            NoirDashboardSection.TELEGRAM to R.string.noir_tg_title, NoirDashboardSection.SERVICE_DIAGNOSTICS to R.string.noir_service_diagnostics,
            NoirDashboardSection.CATALOG to R.string.noir_catalog_title, NoirDashboardSection.DIAGNOSTICS to R.string.noir_dashboard_tv_diagnostics)
        val options = NoirDashboardSection.entries.associateWith { section ->
            CheckBox(this).apply {
                id = optionIds.getValue(section)
                setText(optionLabels.getValue(section))
                minHeight = dp(56)
                textSize = 16f
                isFocusable = true
                isChecked = section in dashboard.custom
                optionContainer.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        container.addView(optionContainer)
        modes.check(modeIds.getValue(dashboard.mode))
        optionContainer.visibility = if (dashboard.mode == NoirDashboardMode.CUSTOM) View.VISIBLE else View.GONE
        modes.setOnCheckedChangeListener { _, id -> optionContainer.visibility = if (id == R.id.noir_dashboard_mode_custom) View.VISIBLE else View.GONE }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.noir_dashboard_customize)
            .setView(ScrollView(this).apply { addView(container) })
            .setPositiveButton(R.string.noir_choose_apply) { _, _ ->
                val mode = modeIds.entries.firstOrNull { it.value == modes.checkedRadioButtonId }?.key ?: NoirDashboardMode.SIMPLE
                val next = NoirDashboard(mode, options.filterValues { it.isChecked }.keys)
                if (save(activity, next)) onApplied(next)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.noir_dashboard_reset) { _, _ ->
                val reset = NoirDashboard()
                if (save(activity, reset, reset = true)) onApplied(reset)
            }
            .create()
        dialog.setOnShowListener {
            if (televisionLayout) {
                listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
                    .forEach { dialog.getButton(it)?.minimumHeight = dp(56) }
                modes.findViewById<View>(modes.checkedRadioButtonId)?.requestFocus()
            }
        }
        dialog.show()
    }

}
