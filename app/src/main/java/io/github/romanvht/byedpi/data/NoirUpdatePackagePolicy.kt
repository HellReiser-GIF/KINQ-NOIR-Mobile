package io.github.romanvht.byedpi.data

/** Archive must be a strict upgrade of the installed app signed by exactly the same signer(s). */
object NoirUpdatePackagePolicy {
    data class Identity(val packageName: String, val versionName: String?, val versionCode: Long, val signers: Set<String>)

    fun verify(installed: Identity, archive: Identity, expected: NoirVersion) {
        fun fail(reason: NoirUpdateException.Reason): Nothing = throw NoirUpdateException(reason)
        if (installed.packageName != archive.packageName) fail(NoirUpdateException.Reason.PACKAGE)
        val installedVersion = installed.versionName?.let(NoirVersion::parse) ?: fail(NoirUpdateException.Reason.VERSION)
        if (expected <= installedVersion || archive.versionName != expected.toString() || archive.versionCode <= installed.versionCode) fail(NoirUpdateException.Reason.VERSION)
        if (installed.signers.isEmpty() || archive.signers.isEmpty() || installed.signers != archive.signers) fail(NoirUpdateException.Reason.SIGNATURE)
    }
}
