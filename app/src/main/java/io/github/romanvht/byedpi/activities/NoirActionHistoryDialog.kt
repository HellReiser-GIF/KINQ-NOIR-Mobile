package io.github.romanvht.byedpi.activities

import android.content.Context
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.NoirActionEvent
import io.github.romanvht.byedpi.data.NoirActionCategory
import io.github.romanvht.byedpi.data.NoirActionJournal
import io.github.romanvht.byedpi.utility.NoirActionJournalStore

/** Same local bounded journal from update and diagnostic screens. */
internal object NoirActionHistoryDialog {
    @StringRes private fun historyLabel(event: NoirActionEvent): Int = when (event) {
        NoirActionEvent.UPDATE_CURRENT -> R.string.noir_action_update_current
        NoirActionEvent.UPDATE_VERIFIED -> R.string.noir_action_update_verified
        NoirActionEvent.CHECK_FAILED -> R.string.noir_action_check_failed
        NoirActionEvent.CHECK_CANCELLED -> R.string.noir_action_check_cancelled
        NoirActionEvent.VERIFY_FAILED -> R.string.noir_action_verify_failed
        NoirActionEvent.VERIFY_CANCELLED -> R.string.noir_action_verify_cancelled
        NoirActionEvent.INSTALL_PERMISSION_DENIED -> R.string.noir_action_permission_denied
        NoirActionEvent.INSTALLER_UNAVAILABLE -> R.string.noir_action_installer_unavailable
        NoirActionEvent.INSTALL_REPORTED_SUCCESS -> R.string.noir_action_install_reported
        NoirActionEvent.INSTALL_NOT_COMPLETED -> R.string.noir_action_install_not_completed
        NoirActionEvent.DIAGNOSTIC_COMPLETED -> R.string.noir_action_diagnostic_completed
        NoirActionEvent.DIAGNOSTIC_FAILED -> R.string.noir_action_diagnostic_failed
        NoirActionEvent.DIAGNOSTIC_CANCELLED -> R.string.noir_action_diagnostic_cancelled
    }

    @StringRes private fun categoryLabel(category: NoirActionCategory): Int = when (category) {
        NoirActionCategory.ALL -> R.string.noir_action_filter_all
        NoirActionCategory.UPDATES -> R.string.noir_action_filter_updates
        NoirActionCategory.DIAGNOSTICS -> R.string.noir_action_filter_diagnostics
    }

    private fun selectFilter(context: Context, events: List<NoirActionEvent>, selected: NoirActionCategory) {
        val categories = NoirActionCategory.entries.toTypedArray()
        val labels = categories.map { category -> context.getString(R.string.noir_action_filter_option,
            context.getString(categoryLabel(category)), NoirActionJournal.filter(events, category).size) }.toTypedArray()
        AlertDialog.Builder(context).setTitle(R.string.noir_action_filter)
            .setSingleChoiceItems(labels, categories.indexOf(selected)) { dialog, index ->
                dialog.dismiss()
                if (index in categories.indices) show(context, categories[index])
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> show(context, selected) }
            .setOnCancelListener { show(context, selected) }
            .show()
    }

    fun show(context: Context, category: NoirActionCategory = NoirActionCategory.ALL) {
        val actionJournal = NoirActionJournalStore(context)
        val events = try { actionJournal.read() } catch (_: Exception) { null }
        val visible = events?.let { NoirActionJournal.filter(it, category) }
        val text = when {
            visible == null -> context.getString(R.string.noir_action_history_unavailable)
            events.isNullOrEmpty() -> context.getString(R.string.noir_action_history_empty)
            visible.isEmpty() -> context.getString(R.string.noir_action_filter_empty)
            else -> visible.joinToString("\n") { "• " + context.getString(historyLabel(it)) }
        }
        val summary = if (visible == null) "" else context.getString(R.string.noir_action_filter_summary,
            context.getString(categoryLabel(category)), visible.size, events.size) + "\n\n"
        val builder = AlertDialog.Builder(context).setTitle(R.string.noir_action_history_title)
            .setMessage(context.getString(R.string.noir_action_history_help) + "\n\n" + summary + text)
            .setPositiveButton(android.R.string.ok, null)
        if (!events.isNullOrEmpty()) builder.setNegativeButton(R.string.noir_action_filter) { _, _ ->
            selectFilter(context, events, category)
        }
        if (events == null || events.isNotEmpty()) builder.setNeutralButton(R.string.noir_action_history_clear) { _, _ ->
            AlertDialog.Builder(context).setMessage(R.string.noir_action_history_clear_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.noir_action_history_clear) { _, _ ->
                    val cleared = try { actionJournal.clear() } catch (_: Exception) { false }
                    android.widget.Toast.makeText(context, if (cleared) R.string.noir_action_history_cleared
                        else R.string.noir_action_history_unavailable, android.widget.Toast.LENGTH_SHORT).show()
                }.show()
        }
        builder.show()
    }

}
