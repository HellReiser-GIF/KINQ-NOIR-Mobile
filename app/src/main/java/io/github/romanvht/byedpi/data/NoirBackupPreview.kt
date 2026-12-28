package io.github.romanvht.byedpi.data

/** Metadata only. Never formats names, values, domain contents, or command strings for display. */
data class NoirBackupPreview(
    val version: String?,
    val settingsCount: Int?,
    val historyCount: Int?,
    val appsCount: Int?,
    val domainListsCount: Int?
) {
    companion object {
        private val displayVersion = Regex("[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}(?:-debug|-rc[0-9]{1,3})?")
        fun from(settings: AppSettings): NoirBackupPreview = NoirBackupPreview(
            version = settings.version?.takeIf { it.length <= 40 && displayVersion.matches(it) },
            settingsCount = settings.settings?.size,
            historyCount = settings.history?.size,
            appsCount = settings.apps?.size,
            domainListsCount = settings.domainLists?.size
        )

        /** An empty imported section can clear existing data: require an intentional selection. */
        fun selectedByDefault(count: Int?): Boolean = count != null && count > 0
    }
}
