package io.github.romanvht.byedpi.data

/** Only fixed event codes, no timestamps, versions, raw errors, addresses or user settings. */
enum class NoirActionEvent {
    UPDATE_CURRENT, UPDATE_VERIFIED, CHECK_FAILED, CHECK_CANCELLED,
    VERIFY_FAILED, VERIFY_CANCELLED, INSTALL_PERMISSION_DENIED, INSTALLER_UNAVAILABLE,
    INSTALL_REPORTED_SUCCESS, INSTALL_NOT_COMPLETED,
    DIAGNOSTIC_COMPLETED, DIAGNOSTIC_FAILED, DIAGNOSTIC_CANCELLED
}

enum class NoirActionCategory { ALL, UPDATES, DIAGNOSTICS }

object NoirActionJournal {
    private fun categoryOf(event: NoirActionEvent): NoirActionCategory = when (event) {
        NoirActionEvent.DIAGNOSTIC_COMPLETED, NoirActionEvent.DIAGNOSTIC_FAILED,
        NoirActionEvent.DIAGNOSTIC_CANCELLED -> NoirActionCategory.DIAGNOSTICS
        NoirActionEvent.UPDATE_CURRENT, NoirActionEvent.UPDATE_VERIFIED,
        NoirActionEvent.CHECK_FAILED, NoirActionEvent.CHECK_CANCELLED,
        NoirActionEvent.VERIFY_FAILED, NoirActionEvent.VERIFY_CANCELLED,
        NoirActionEvent.INSTALL_PERMISSION_DENIED, NoirActionEvent.INSTALLER_UNAVAILABLE,
        NoirActionEvent.INSTALL_REPORTED_SUCCESS, NoirActionEvent.INSTALL_NOT_COMPLETED -> NoirActionCategory.UPDATES
    }

    fun filter(events: List<NoirActionEvent>, category: NoirActionCategory): List<NoirActionEvent> =
        events.filter { category == NoirActionCategory.ALL || categoryOf(it) == category }

    const val LIMIT = 24
    const val MAX_CHARS = 1024

    fun decode(raw: String?): List<NoirActionEvent>? {
        if (raw.isNullOrEmpty()) return emptyList()
        if (raw.length > MAX_CHARS) return null
        val lines = raw.split('\n')
        if (lines.size > LIMIT) return null
        return lines.map { name -> NoirActionEvent.entries.firstOrNull { it.name == name } ?: return null }
    }

    fun append(old: List<NoirActionEvent>, value: NoirActionEvent): List<NoirActionEvent> =
        (listOf(value) + old).take(LIMIT)

    fun encode(events: List<NoirActionEvent>): String =
        events.take(LIMIT).joinToString("\n") { it.name }
}
