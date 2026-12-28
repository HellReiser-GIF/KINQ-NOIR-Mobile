package io.github.romanvht.byedpi.activities

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Typeface
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.AppSettings
import io.github.romanvht.byedpi.data.NoirBackupPreview
import io.github.romanvht.byedpi.fragments.ByeDpiCMDSettingsFragment
import io.github.romanvht.byedpi.fragments.ByeDpiUISettingsFragment
import io.github.romanvht.byedpi.fragments.MainSettingsFragment
import io.github.romanvht.byedpi.utility.SettingsUtils
import io.github.romanvht.byedpi.utility.SettingsUtils.Section
import java.io.File

class SettingsActivity : BaseActivity() {
    private var exportSections = Section.entries.toSet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        exportSections = savedInstanceState
            ?.getStringArrayList("export_sections")
            ?.map(Section::valueOf)
            ?.toSet()
            ?: Section.entries.toSet()

        setContentView(R.layout.activity_settings)
        setupToolbar()

        if (savedInstanceState == null) {
            val openFragment = intent.getStringExtra("open_fragment")

            when (openFragment) {
                "cmd" -> {
                    supportFragmentManager
                        .beginTransaction()
                        .replace(R.id.settings, ByeDpiCMDSettingsFragment())
                        .commit()
                }
                "ui" -> {
                    supportFragmentManager
                        .beginTransaction()
                        .replace(R.id.settings, ByeDpiUISettingsFragment())
                        .commit()
                }
                else -> {
                    supportFragmentManager
                        .beginTransaction()
                        .replace(R.id.settings, MainSettingsFragment())
                        .commit()
                }
            }
        }

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(
            "export_sections",
            ArrayList(exportSections.map { it.name })
        )
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_settings, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            onBackPressedDispatcher.onBackPressed()
            true
        }

        R.id.action_reset_settings -> {
            SettingsUtils.resetSettings(this) {
                recreate()
            }
            true
        }

        R.id.action_export_settings -> {
            showSectionSelectionDialog(
                title = R.string.export_settings,
                availableSections = Section.entries.toSet(),
                headerNote = getString(R.string.noir_backup_export_notice)
            ) { sections ->
                exportSections = sections
                openFile(FileActivity.MODE_CREATE)
            }
            true
        }

        R.id.action_import_settings -> {
            openFile(FileActivity.MODE_OPEN)
            true
        }

        else -> super.onOptionsItemSelected(item)
    }

    private val fileLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
        ::handleFileResult
    )

    private fun handleFileResult(result: ActivityResult) {
        if (result.resultCode != RESULT_OK) return
        val data = result.data ?: return
        val mode = data.getStringExtra(FileActivity.EXTRA_MODE)
        val uri = data.data
        val path = data.getStringExtra(FileActivity.EXTRA_PATH)
        val file = if (path == null) null else File(path)

        when (mode) {
            FileActivity.MODE_OPEN -> {
                val settings = when {
                    uri != null -> SettingsUtils.readSettings(this, uri)
                    file != null -> SettingsUtils.readSettings(this, file)
                    else -> null
                } ?: return
                val availableSections = SettingsUtils.getAvailableSections(settings)
                if (availableSections.isNotEmpty()) {
                    showImportDialog(settings, availableSections)
                }
            }

            FileActivity.MODE_CREATE -> when {
                uri != null -> SettingsUtils.exportSettings(this, uri, exportSections)
                file != null -> SettingsUtils.exportSettings(this, file, exportSections)
            }
        }
    }

    private fun openFile(mode: String) {
        val intent = Intent(this, FileActivity::class.java)
        intent.putExtra(FileActivity.EXTRA_MODE, mode)
        intent.putExtra(FileActivity.EXTRA_TYPE, FileActivity.TYPE_SETTINGS)
        fileLauncher.launch(intent)
    }

    private fun showImportDialog(settings: AppSettings, availableSections: Set<Section>) {
        val preview = NoirBackupPreview.from(settings)
        val counts = mapOf(
            Section.SETTINGS to preview.settingsCount,
            Section.HISTORY to preview.historyCount,
            Section.APPS to preview.appsCount,
            Section.DOMAIN_LISTS to preview.domainListsCount
        )
        showSectionSelectionDialog(
            title = R.string.import_settings,
            availableSections = availableSections,
            headerNote = getString(R.string.noir_backup_source_version,
                preview.version ?: getString(R.string.noir_backup_version_unknown)) + "\n" +
                getString(R.string.noir_backup_import_notice),
            previewCounts = counts
        ) { sections ->
            SettingsUtils.importSettings(this, settings, sections) {
                recreate()
            }
        }
    }

    private fun showSectionSelectionDialog(
        @StringRes title: Int,
        availableSections: Set<Section>,
        headerNote: String,
        previewCounts: Map<Section, Int?>? = null,
        onConfirmed: (Set<Section>) -> Unit
    ) {
        val sections = Section.entries.filter { it in availableSections }
        val checkedItems = BooleanArray(sections.size) { index ->
            previewCounts == null || NoirBackupPreview.selectedByDefault(previewCounts[sections[index]])
        }
        val labels = sections.map { section ->
            val label = getString(section.label)
            val count = previewCounts?.get(section)
            when {
                count == null -> label
                count == 0 -> getString(R.string.noir_backup_empty_section, label)
                else -> getString(R.string.noir_backup_section_count, label, count)
            }
        }.toTypedArray()
        val margin = (24 * resources.displayMetrics.density).toInt()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin, margin, margin / 2)
            addView(TextView(context).apply {
                setText(title)
                textSize = 20f
                setTypeface(typeface, Typeface.BOLD)
                isAccessibilityHeading = true
            })
            addView(TextView(context).apply {
                text = headerNote
                textSize = 16f
                setPadding(0, margin / 3, 0, 0)
            })
        }

        lateinit var dialog: AlertDialog
        dialog = AlertDialog.Builder(this)
            .setCustomTitle(header)
            .setMultiChoiceItems(labels, checkedItems) { _, which, isChecked ->
                checkedItems[which] = isChecked
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = checkedItems.any { it }
            }
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            val positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)

            positiveButton.setOnClickListener {
                val selected = sections
                    .filterIndexed { index, _ -> checkedItems[index] }
                    .toSet()

                if (selected.isNotEmpty()) {
                    dialog.dismiss()
                    onConfirmed(selected)
                }
            }

            positiveButton.isEnabled = checkedItems.any { it }
        }

        dialog.show()
    }

    @get:StringRes
    private val Section.label: Int
        get() = when (this) {
            Section.SETTINGS -> R.string.backup_settings
            Section.HISTORY -> R.string.backup_command_history
            Section.APPS -> R.string.backup_selected_apps
            Section.DOMAIN_LISTS -> R.string.backup_domain_lists
        }

}
