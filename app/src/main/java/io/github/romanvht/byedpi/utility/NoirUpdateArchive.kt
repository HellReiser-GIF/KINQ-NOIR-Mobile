package io.github.romanvht.byedpi.utility

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import io.github.romanvht.byedpi.data.NoirUpdateException
import io.github.romanvht.byedpi.data.NoirUpdatePackagePolicy
import io.github.romanvht.byedpi.data.NoirVersion
import java.io.File
import java.security.MessageDigest

/** PackageManager additionally checks the APK archive, and Android still verifies on installation. */
object NoirUpdateArchive {
    @Suppress("DEPRECATION") // minSdk 31; flags overload introduced in API 33
    fun installed(context: Context): NoirUpdatePackagePolicy.Identity =
        identity(context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES))

    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, expected: NoirVersion) {
        val archiveInfo = context.packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw NoirUpdateException(NoirUpdateException.Reason.PACKAGE)
        NoirUpdatePackagePolicy.verify(installed(context), identity(archiveInfo), expected)
    }

    private fun identity(info: PackageInfo): NoirUpdatePackagePolicy.Identity {
        val signerHashes = info.signingInfo?.apkContentsSigners.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }.toSet()
        return NoirUpdatePackagePolicy.Identity(info.packageName, info.versionName, info.longVersionCode, signerHashes)
    }
}
