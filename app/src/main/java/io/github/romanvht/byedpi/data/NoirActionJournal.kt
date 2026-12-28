package io.github.romanvht.byedpi.data

/** Only fixed event codes, no timestamps, versions, raw errors, addresses or user settings. */
enum class NoirActionEvent {
    UPDATE_CURRENT, UPDATE_VERIFIED, CHECK_FAILED, CHECK_CANCELLED,
    VERIFY_FAILED, VERIFY_CANCELLED, INSTALL_PERMISSION_DENIED, INSTALLER_UNAVAILABLE,
    INSTALL_REPORTED_SUCCESS, INSTALL_NOT_COMPLETED,
    DIAGNOSTIC_COMPLETED, DIAGNOSTIC_FAILED, DIAGNOSTIC_CANCELLED
}

object NoirActionJournal {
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
