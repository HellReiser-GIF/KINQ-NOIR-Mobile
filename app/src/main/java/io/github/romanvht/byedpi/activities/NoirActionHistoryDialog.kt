package io.github.romanvht.byedpi.activities

import android.content.Context
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.NoirActionEvent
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

    fun show(context: Context) {
        val actionJournal = NoirActionJournalStore(context)
        val events = try { actionJournal.read() } catch (_: Exception) { null }
        val text = when {
            events == null -> context.getString(R.string.noir_action_history_unavailable)
            events.isEmpty() -> context.getString(R.string.noir_action_history_empty)
            else -> events.joinToString("\n") { "• " + context.getString(historyLabel(it)) }
        }
        val builder = AlertDialog.Builder(context).setTitle(R.string.noir_action_history_title)
            .setMessage(context.getString(R.string.noir_action_history_help) + "\n\n" + text)
            .setPositiveButton(android.R.string.ok, null)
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
