package io.github.romanvht.byedpi.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.NoirActionEvent
import io.github.romanvht.byedpi.data.NoirUpdateException
import io.github.romanvht.byedpi.data.NoirVersion
import io.github.romanvht.byedpi.utility.NoirActionJournalStore
import io.github.romanvht.byedpi.utility.NoirUpdateArchive
import io.github.romanvht.byedpi.utility.NoirUpdateClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A deliberate user tap is the only entry. Download is cancelable and installation always needs Android approval. */
class NoirUpdateActivity : BaseActivity() {
    private data class Staged(val file: File, val version: NoirVersion, val sha: String)
    private val cacheFolder get() = File(cacheDir, "noir-updates")
    private val client = NoirUpdateClient()
    private val actionJournal by lazy { NoirActionJournalStore(this) }
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var action: MaterialButton
    private lateinit var verifiedVersion: TextView
    private var running: Job? = null
    private var staged: Staged? = null
    private var permissionPending = false
    private var installerPending = false

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        permissionPending = false
        if (staged != null && packageManager.canRequestPackageInstalls()) verifyAndOpenInstaller()
        else {
            record(NoirActionEvent.INSTALL_PERMISSION_DENIED)
            idle(R.string.noir_update_permission_denied)
        }
    }
    private val installerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        installerPending = false
        if (result.resultCode == RESULT_OK) {
            staged?.file?.delete(); staged = null
            verifiedVersion.visibility = View.GONE
            record(NoirActionEvent.INSTALL_REPORTED_SUCCESS)
            idle(R.string.noir_update_installed)
        } else {
            record(NoirActionEvent.INSTALL_NOT_COMPLETED)
            idle(R.string.noir_update_install_not_done)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_noir_update)
        setupToolbar()
        supportActionBar?.title = getString(R.string.noir_update_check)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        status = findViewById(R.id.noir_update_status)
        progress = findViewById(R.id.noir_update_progress)
        action = findViewById(R.id.noir_update_action)
        verifiedVersion = findViewById(R.id.noir_update_verified_version)
        val current = findViewById<TextView>(R.id.noir_update_current)
        current.text = getString(R.string.noir_update_current_version, runCatching { NoirUpdateArchive.installed(this).versionName }.getOrNull() ?: "?")
        action.setOnClickListener {
            if (running?.isActive == true) { running?.cancel(); return@setOnClickListener }
            if (!permissionPending && !installerPending) {
                if (staged == null) startCheck() else verifyAndOpenInstaller()
            }
        }
        findViewById<MaterialButton>(R.id.noir_update_action_history).setOnClickListener { NoirActionHistoryDialog.show(this) }
        action.requestFocus()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                running?.cancel()
                if (!permissionPending && !installerPending) staged?.file?.delete()
                finish()
            }
        })
        restoreStage(savedInstanceState)
        if (savedInstanceState == null) startCheck()
        else if (permissionPending || installerPending) busy(R.string.noir_update_confirm_system, determinate = false, cancelable = false)
        else if (staged != null) idle(R.string.noir_update_verified)
        else idle(R.string.noir_update_cancelled)
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun startCheck() {
        if (running?.isActive == true || permissionPending || installerPending) return
        staged?.file?.delete(); staged = null
        verifiedVersion.visibility = View.GONE
        running = lifecycleScope.launch {
            try {
                busy(R.string.noir_update_checking)
                withContext(Dispatchers.IO) { cacheFolder.listFiles()?.filter { it.isFile && System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() } }
                val installed = withContext(Dispatchers.IO) { NoirUpdateArchive.installed(this@NoirUpdateActivity) }
                val current = installed.versionName?.let(NoirVersion::parse) ?: throw NoirUpdateException(NoirUpdateException.Reason.VERSION)
                val release = client.findNewer(current)
                if (release == null) { record(NoirActionEvent.UPDATE_CURRENT); idle(R.string.noir_update_latest); return@launch }
                progress.visibility = View.INVISIBLE
                progress.isIndeterminate = false
                progress.setProgressCompat(0, false)
                progress.visibility = View.VISIBLE
                status.text = getString(R.string.noir_update_downloading, release.version.toString(), 0)
                val (file, sha) = client.downloadVerified(release, cacheFolder) { pct ->
                    withContext(Dispatchers.Main) {
                        progress.setProgressCompat(pct, true)
                        status.text = getString(R.string.noir_update_downloading, release.version.toString(), pct)
                    }
                }
                staged = Staged(file, release.version, sha)
                busy(R.string.noir_update_verifying)
                withContext(Dispatchers.IO) { NoirUpdateArchive.verify(this@NoirUpdateActivity, file, release.version) }
                record(NoirActionEvent.UPDATE_VERIFIED)
                showVerifiedVersion(release.version)
                // The user requested this download by pressing Check updates. No silent install.
                openInstallerOrSettings()
            } catch (e: CancellationException) {
                record(NoirActionEvent.CHECK_CANCELLED)
                staged?.file?.delete(); staged = null
                if (!isFinishing && !isDestroyed) idle(R.string.noir_update_cancelled)
                throw e
            } catch (e: Exception) {
                record(NoirActionEvent.CHECK_FAILED)
                staged?.file?.delete(); staged = null
                idle(errorMessage(e))
            } finally { running = null }
        }
    }

    private fun verifyAndOpenInstaller() {
        if (running?.isActive == true || permissionPending || installerPending) return
        val item = staged ?: return
        running = lifecycleScope.launch {
            try {
                busy(R.string.noir_update_verifying)
                val valid = client.verifyFile(item.file, item.sha)
                if (!valid) throw NoirUpdateException(NoirUpdateException.Reason.CHECKSUM)
                withContext(Dispatchers.IO) { NoirUpdateArchive.verify(this@NoirUpdateActivity, item.file, item.version) }
                showVerifiedVersion(item.version)
                openInstallerOrSettings()
            } catch (e: CancellationException) {
                record(NoirActionEvent.VERIFY_CANCELLED)
                if (!isFinishing && !isDestroyed) idle(R.string.noir_update_cancelled)
                throw e
            } catch (e: Exception) {
                record(NoirActionEvent.VERIFY_FAILED)
                item.file.delete(); staged = null
                verifiedVersion.visibility = View.GONE
                idle(errorMessage(e))
            } finally { running = null }
        }
    }

    private fun record(event: NoirActionEvent) {
        // The journal never controls the updater or sends any data.
        try { actionJournal.append(event) } catch (_: Exception) { }
    }

    private fun showVerifiedVersion(version: NoirVersion) {
        verifiedVersion.text = getString(R.string.noir_update_verified_version_label, version.toString())
        verifiedVersion.visibility = View.VISIBLE
    }

    private fun openInstallerOrSettings() {
        val item = staged ?: return
        progress.visibility = View.GONE
        // Settings page is an explicit OS permission request and can be refused, including on TV.
        try {
            if (!packageManager.canRequestPackageInstalls()) {
                idle(R.string.noir_update_permission_required)
                permissionPending = true
                action.isEnabled = false
                permissionLauncher.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                return
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.noirupdates", item.file)
            @Suppress("DEPRECATION") // system package installer intent; requires user confirmation
            val install = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_RETURN_RESULT, true)
            }
            // Launch system installer; Android checks signature and asks for installation consent.
            installerPending = true
            idle(R.string.noir_update_confirm_system)
            action.isEnabled = false
            installerLauncher.launch(install)
        } catch (_: Exception) {
            permissionPending = false; installerPending = false
            record(NoirActionEvent.INSTALLER_UNAVAILABLE)
            idle(R.string.noir_update_installer_unavailable)
        }
    }

    private fun busy(@StringRes text: Int, determinate: Boolean = false, cancelable: Boolean = true) {
        status.setText(text)
        progress.visibility = View.INVISIBLE
        progress.isIndeterminate = !determinate
        progress.visibility = View.VISIBLE
        action.setText(R.string.noir_update_cancel)
        action.isEnabled = cancelable
    }
    private fun idle(@StringRes text: Int) {
        progress.visibility = View.GONE
        status.setText(text)
        action.setText(if (staged == null) R.string.noir_update_check else R.string.noir_update_install)
        action.isEnabled = true
    }
    @StringRes private fun errorMessage(e: Exception): Int = when ((e as? NoirUpdateException)?.reason) {
        NoirUpdateException.Reason.RATE_LIMIT -> R.string.noir_update_rate_limit
        NoirUpdateException.Reason.INVALID_METADATA -> R.string.noir_update_metadata_error
        NoirUpdateException.Reason.CHECKSUM -> R.string.noir_update_checksum_error
        NoirUpdateException.Reason.SIGNATURE -> R.string.noir_update_signature_error
        NoirUpdateException.Reason.PACKAGE -> R.string.noir_update_package_error
        NoirUpdateException.Reason.VERSION -> R.string.noir_update_version_error
        NoirUpdateException.Reason.STORAGE -> R.string.noir_update_storage_error
        NoirUpdateException.Reason.INSTALLER -> R.string.noir_update_installer_unavailable
        else -> R.string.noir_update_network_error
    }
    private fun restoreStage(saved: Bundle?) {
        if (saved == null) return
        val name = saved.getString("apk") ?: return
        val version = saved.getString("version")?.let(NoirVersion::parse) ?: return
        val sha = saved.getString("sha")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return
        // Never reconstruct an arbitrary path or trust data from an Intent.
        if (!name.matches(Regex("update-[a-zA-Z0-9_-]+\\.apk"))) return
        val file = File(cacheFolder, name)
        if (!file.isFile) return
        staged = Staged(file, version, sha)
        permissionPending = saved.getBoolean("permission")
        installerPending = saved.getBoolean("installer")
    }
    override fun onSaveInstanceState(outState: Bundle) {
        staged?.let {
            outState.putString("apk", it.file.name)
            outState.putString("version", it.version.toString())
            outState.putString("sha", it.sha)
            outState.putBoolean("permission", permissionPending)
            outState.putBoolean("installer", installerPending)
        }
        super.onSaveInstanceState(outState)
    }
}
