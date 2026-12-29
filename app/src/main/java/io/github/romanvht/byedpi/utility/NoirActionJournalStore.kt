package io.github.romanvht.byedpi.utility

import android.content.Context
import androidx.core.content.edit
import io.github.romanvht.byedpi.data.NoirActionEvent
import io.github.romanvht.byedpi.data.NoirActionJournal

/** App-private, separate preferences; not part of settings export or network diagnostics. */
class NoirActionJournalStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("noir_action_journal_v1", Context.MODE_PRIVATE)

    fun read(): List<NoirActionEvent>? = synchronized(gate) {
        try { NoirActionJournal.decode(prefs.getString(KEY, null)) } catch (_: Exception) { null }
    }

    fun append(event: NoirActionEvent) = synchronized(gate) {
        try {
            val old = read() ?: return@synchronized
            prefs.edit { putString(KEY, NoirActionJournal.encode(NoirActionJournal.append(old, event))) }
        } catch (_: Exception) { /* A journal error must not affect updating. */ }
    }

    fun clear(): Boolean = synchronized(gate) {
        try {
            prefs.edit { remove(KEY) }
            // Verify visible local preference state, not the asynchronous disk flush.
            !prefs.contains(KEY)
        } catch (_: Exception) { false }
    }

    private companion object {
        const val KEY = "events"
        val gate = Any()
    }
}
