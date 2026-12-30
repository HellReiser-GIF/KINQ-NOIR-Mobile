package io.github.romanvht.byedpi.data

/** Presentation-only choices. No network, command, history or app-selection keys. */
enum class NoirDashboardMode(val key: String) {
    SIMPLE("simple"), ADVANCED("advanced"), CUSTOM("custom")
}

enum class NoirDashboardSection(val key: String, val requiresCmd: Boolean = false, val tvOnly: Boolean = false) {
    EDITOR("editor"), TEST("test", requiresCmd = true), DOMAINS("domains", requiresCmd = true),
    TELEGRAM("telegram"), SERVICE_DIAGNOSTICS("service_diagnostics"), CATALOG("catalog"),
    DIAGNOSTICS("diagnostics", tvOnly = true);

    fun available(cmd: Boolean, tv: Boolean): Boolean = (!requiresCmd || cmd) && (!tvOnly || tv)
}

data class NoirDashboard(val mode: NoirDashboardMode = NoirDashboardMode.SIMPLE,
                         val custom: Set<NoirDashboardSection> = emptySet()) {
    /** Required editor fallback is independent of the optional-card preference. */
    fun show(section: NoirDashboardSection, cmd: Boolean, tv: Boolean, critical: Boolean): Boolean {
        if (!section.available(cmd, tv)) return false
        if (section == NoirDashboardSection.EDITOR && !cmd) return true
        if (section == NoirDashboardSection.SERVICE_DIAGNOSTICS && critical) return true
        return when (mode) {
            NoirDashboardMode.SIMPLE -> false
            NoirDashboardMode.ADVANCED -> true
            NoirDashboardMode.CUSTOM -> section in custom
        }
    }

    /** Canonical bounded schema v1, stable keys, independent of display language. */
    fun encode(): String = "1|${mode.key}|" + NoirDashboardSection.entries
        .filter { it in custom }.joinToString(",") { it.key }

    companion object {
        fun decode(value: String?): NoirDashboard {
            if (value == null || value.length > 256) return NoirDashboard()
            val parts = value.split('|')
            if (parts.size != 3 || parts[0] != "1") return NoirDashboard()
            val mode = NoirDashboardMode.entries.firstOrNull { it.key == parts[1] } ?: return NoirDashboard()
            val keys = parts[2].split(',').toSet()
            return NoirDashboard(mode, NoirDashboardSection.entries.filter { it.key in keys }.toSet())
        }
    }
}
