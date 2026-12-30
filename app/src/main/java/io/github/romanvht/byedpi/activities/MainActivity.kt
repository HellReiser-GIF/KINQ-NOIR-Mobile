package io.github.romanvht.byedpi.activities

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.app.UiModeManager
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.BuildConfig
import io.github.romanvht.byedpi.data.*
import io.github.romanvht.byedpi.databinding.ActivityMainBinding
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.services.TestService
import io.github.romanvht.byedpi.services.appStatus
import io.github.romanvht.byedpi.utility.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import kotlin.system.exitProcess

class MainActivity : BaseActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var historyUtils: HistoryUtils
    private var dashboard = NoirDashboard()
    private var connectionProblem = false
    private var televisionLayout = false
    private val presentationPrefs get() = getSharedPreferences("noir_presentation", MODE_PRIVATE)
    private val deviceIsTv: Boolean get() = (getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION || packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    private val chosenPresentation get() = NoirPresentation.stored(presentationPrefs.getString("mode", null))

    companion object {
        private val TAG: String = MainActivity::class.java.simpleName
        private const val CONNECT_PROBLEM_STATE = "noir_dashboard_connection_problem"
        private const val BATTERY_OPTIMIZATION_REQUESTED = "battery_optimization_requested"

        private fun collectLogs(): String? {
            return try {
                val process = Runtime.getRuntime().exec("logcat *:D -d")
                process.inputStream.bufferedReader().use { reader ->
                    reader.readText()
                }
            } catch (exception: Exception) {
                Log.e(TAG, "Failed to collect logs", exception)
                null
            }
        }
    }

    private val vpnRegister =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                ServiceManager.start(this, Mode.VPN)
            } else {
                connectionProblem = true
                Toast.makeText(this, R.string.vpn_permission_denied, Toast.LENGTH_SHORT).show()
                updateStatus()
            }
        }

    private val logsRegister = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
        ::handleLogsFileResult
    )

    private fun handleLogsFileResult(result: ActivityResult) {
        if (result.resultCode != RESULT_OK) return
        val data = result.data ?: return
        val uri = data.data
        val path = data.getStringExtra(FileActivity.EXTRA_PATH)
        val file = if (path == null) null else File(path)
        if (uri == null && file == null) return

        lifecycleScope.launch(Dispatchers.IO) {
            val logs = collectLogs()
            if (logs == null) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, R.string.logs_failed, Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            try {
                val outputStream = when {
                    uri != null -> contentResolver.openOutputStream(uri)
                    file != null -> file.outputStream()
                    else -> null
                }
                if (outputStream == null) {
                    Log.e(TAG, "Failed to open output stream")
                } else {
                    outputStream.use { stream ->
                        stream.write(logs.toByteArray())
                    }
                }
            } catch (exception: Exception) {
                Log.e(TAG, "Failed to save logs", exception)
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            Log.d(TAG, "Received intent: ${intent?.action}")

            if (intent == null) {
                Log.w(TAG, "Received null intent")
                return
            }

            val senderOrd = intent.getIntExtra(SENDER, -1)
            val sender = Sender.entries.getOrNull(senderOrd)
            if (sender == null) {
                Log.w(TAG, "Received intent with unknown sender: $senderOrd")
                return
            }

            when (val action = intent.action) {
                STARTED_BROADCAST -> {
                    connectionProblem = false
                    updateStatus()
                }
                STOPPED_BROADCAST -> updateStatus()

                FAILED_BROADCAST -> {
                    connectionProblem = true
                    Toast.makeText(
                        context,
                        getString(R.string.failed_to_start, sender.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                    updateStatus()
                }

                else -> Log.w(TAG, "Unknown action: $action")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServiceManager.refresh(this)

        val presentation = NoirPresentation.resolve(presentationPrefs.getString("mode", null), deviceIsTv)
        if (chosenPresentation != null && !deviceIsTv) {
            val desired = if (presentation == NoirPresentation.TV) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (requestedOrientation != desired) requestedOrientation = desired
        }
        televisionLayout = presentation == NoirPresentation.TV
        dashboard = NoirDashboardUi.read(this)
        connectionProblem = savedInstanceState?.getBoolean(CONNECT_PROBLEM_STATE) == true
        val layout = if (presentation == NoirPresentation.TV) R.layout.activity_main_tv else R.layout.activity_main_phone
        binding = ActivityMainBinding.bind(layoutInflater.inflate(layout, null))
        setContentView(binding.root)
        val versionLabel = findViewById<TextView>(R.id.noir_version_label)
        val edition = if (presentation == NoirPresentation.TV) "ANDROID TV" else getString(R.string.noir_edition)
        versionLabel.text = "$edition / ${BuildConfig.VERSION_NAME}"
        setupToolbar()
        supportActionBar?.title = "KINQ NOIR"
        binding.noirAbout.setOnClickListener {
            AlertDialog.Builder(this).setTitle(R.string.noir_about).setMessage(R.string.noir_credit).setPositiveButton(android.R.string.ok, null).show()
        }

        historyUtils = HistoryUtils(this)
        seedMobileProfiles()

        val intentFilter = IntentFilter().apply {
            addAction(STARTED_BROADCAST)
            addAction(STOPPED_BROADCAST)
            addAction(FAILED_BROADCAST)
        }

        @SuppressLint("UnspecifiedRegisterReceiverFlag")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, intentFilter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, intentFilter)
        }

        binding.statusButtonCard.setOnClickListener {
            binding.statusButtonCard.isClickable = false

            val (status, _) = appStatus
            when (status) {
                AppStatus.Halted -> start()
                AppStatus.Running -> stop()
            }

            binding.statusButtonCard.postDelayed({
                binding.statusButtonCard.isClickable = true
            }, 1000)
        }

        binding.statusButtonCard.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                binding.statusButtonCard.strokeWidth = (4 * resources.displayMetrics.density).toInt()
                binding.statusButtonCard.strokeColor = android.graphics.Color.parseColor("#E4D5FF")
            } else {
                binding.statusButtonCard.strokeWidth = 0
            }
        }

        binding.settingsButton.setOnClickListener { openSettings() }
        binding.editorButton.setOnClickListener { openEditor() }
        findViewById<View>(R.id.noir_more_button).setOnClickListener { showDashboardMore() }

        findViewById<View>(R.id.noir_update_button).setOnClickListener {
            startActivity(Intent(this, NoirUpdateActivity::class.java))
        }

        findViewById<View>(R.id.noir_service_diagnostics_button).setOnClickListener {
            startActivity(Intent(this, NoirServiceDiagnosticsActivity::class.java))
        }

        findViewById<View>(R.id.noir_strategy_catalog_button).setOnClickListener {
            showStrategyCatalog()
        }

        // TV ScrollView can retain directional focus inside its content; diagnostics must
        // remain available with a remote that has only D-pad, OK and Back.
        findViewById<View>(R.id.noir_diagnostics_button)?.setOnClickListener {
            showDiagnostics()
        }

        findViewById<View>(R.id.telegram_proxy_button).setOnClickListener {
            startActivity(Intent(this, TelegramProxyActivity::class.java))
        }

        binding.testProxyButton.setOnClickListener {
            startActivity(Intent(this, TestActivity::class.java))
        }

        binding.domainListsButton.setOnClickListener { openDomainLists() }

        binding.strategyButton.setOnClickListener {
            showStrategyPicker()
        }

        if (chosenPresentation == null) {
            showPresentationPicker(firstLaunch = true)
        } else {
            if (!PermissionUtils.hasNotificationPermission(this)) {
                PermissionUtils.requestNotificationPermission(this, 1)
            }
            if (!TestService.isRunning && getPreferences().getBoolean("auto_connect", false) &&
                appStatus.first != AppStatus.Running) {
                this.start()
            }
        }

        refreshDashboardVisibility()
        ShortcutUtils.update(this)
    }

    override fun onResume() {
        super.onResume()
        dashboard = NoirDashboardUi.read(this)
        ServiceManager.refresh(this)
        updateStatus()
        updateStrategyButton()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(CONNECT_PROBLEM_STATE, connectionProblem)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(receiver)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)


    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_noir_dashboard -> {
                showDashboardSettings()
                true
            }
            R.id.action_noir_service_diagnostics -> {
                startActivity(Intent(this, NoirServiceDiagnosticsActivity::class.java))
                true
            }
            R.id.action_strategy_catalog -> {
                showStrategyCatalog()
                true
            }
            R.id.action_noir_update -> {
                startActivity(Intent(this, NoirUpdateActivity::class.java))
                true
            }
            R.id.action_telegram_proxy -> {
                startActivity(Intent(this, TelegramProxyActivity::class.java))
                true
            }
            R.id.action_noir_ui_mode -> {
                showPresentationPicker(firstLaunch = false)
                true
            }
            R.id.action_diagnostics -> {
                showDiagnostics()
                true
            }

            R.id.action_save_logs -> {
                val intent = Intent(this, FileActivity::class.java)
                intent.putExtra(FileActivity.EXTRA_MODE, FileActivity.MODE_CREATE)
                intent.putExtra(FileActivity.EXTRA_TYPE, FileActivity.TYPE_LOGS)
                logsRegister.launch(intent)
                true
            }

            R.id.action_close_app -> {
                TestService.stop()
                lifecycleScope.launch {
                    try {
                        TestService.awaitStopped()
                        ServiceManager.waitStop()
                    } catch (exception: Exception) {
                        Log.e(TAG, "Failed to stop service before closing", exception)
                        return@launch
                    }
                    finishAffinity()
                    android.os.Process.killProcess(android.os.Process.myPid())
                    exitProcess(0)
                }
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun refreshDashboardVisibility() {
        val cmd = getPreferences().getCmdEnable()
        val previouslyFocused = currentFocus
        fun show(view: View?, visible: Boolean) {
            view?.visibility = if (visible) View.VISIBLE else View.GONE
        }
        fun optional(section: NoirDashboardSection) = dashboard.show(section, cmd, televisionLayout, connectionProblem)
        show(binding.strategyButton, cmd)
        show(binding.editorButton, optional(NoirDashboardSection.EDITOR))
        show(binding.testProxyButton, optional(NoirDashboardSection.TEST))
        show(binding.domainListsButton, optional(NoirDashboardSection.DOMAINS))
        show(binding.cmdButtonsRow, optional(NoirDashboardSection.TEST) || optional(NoirDashboardSection.DOMAINS))
        balanceDashboardRow(binding.editorButton, binding.settingsButton)
        balanceDashboardRow(binding.testProxyButton, binding.domainListsButton)
        show(findViewById(R.id.telegram_proxy_button), optional(NoirDashboardSection.TELEGRAM))
        show(findViewById(R.id.noir_service_diagnostics_button), optional(NoirDashboardSection.SERVICE_DIAGNOSTICS))
        show(findViewById(R.id.noir_strategy_catalog_button), optional(NoirDashboardSection.CATALOG))
        show(findViewById(R.id.noir_diagnostics_button), optional(NoirDashboardSection.DIAGNOSTICS))
        show(findViewById(R.id.noir_dashboard_problem), connectionProblem)
        refreshDashboardFocus(previouslyFocused)
    }

    private fun balanceDashboardRow(left: View, right: View) {
        val gap = if (left.visibility == View.VISIBLE && right.visibility == View.VISIBLE) dp(6) else 0
        val lp = left.layoutParams as? LinearLayout.LayoutParams ?: return
        val rp = right.layoutParams as? LinearLayout.LayoutParams ?: return
        if (lp.marginEnd != gap) { lp.marginEnd = gap; left.layoutParams = lp }
        if (rp.marginStart != gap) { rp.marginStart = gap; right.layoutParams = rp }
    }

    private fun refreshDashboardFocus(previouslyFocused: View?) {
        // Rebuild every direction from actual visible controls, including when
        // command-mode, an error, or a user's saved layout changes at runtime.
        val rows = listOf(
            listOf(R.id.noir_diagnostics_button, R.id.noir_about),
            listOf(R.id.strategy_button),
            listOf(R.id.editor_button, R.id.settings_button),
            listOf(R.id.test_proxy_button, R.id.domain_lists_button),
            listOf(R.id.telegram_proxy_button),
            listOf(R.id.noir_update_button),
            listOf(R.id.noir_more_button),
            listOf(R.id.noir_service_diagnostics_button),
            listOf(R.id.noir_strategy_catalog_button)
        ).map { row -> row.mapNotNull { findViewById<View>(it) }
            .filter { it.visibility == View.VISIBLE && it.isEnabled && it.isFocusable } }
            .filter { it.isNotEmpty() }
        val status = binding.statusButtonCard
        val more = findViewById<View>(R.id.noir_more_button)
        val flat = rows.flatten()
        val firstTool = rows.getOrNull(1)?.firstOrNull() ?: more
        status.nextFocusRightId = firstTool.id
        status.nextFocusLeftId = rows.first().first().id
        status.nextFocusDownId = firstTool.id
        status.nextFocusUpId = rows.first().first().id
        status.nextFocusForwardId = rows.first().first().id
        rows.forEachIndexed { index, row ->
            row.forEachIndexed { col, view ->
                val above = rows.getOrNull(index - 1)
                val below = rows.getOrNull(index + 1)
                view.nextFocusUpId = above?.get(col.coerceAtMost(above.lastIndex))?.id ?: status.id
                view.nextFocusDownId = below?.get(col.coerceAtMost(below.lastIndex))?.id ?: status.id
                view.nextFocusLeftId = row.getOrNull(col - 1)?.id ?: status.id
                view.nextFocusRightId = row.getOrNull(col + 1)?.id ?: (below?.firstOrNull()?.id ?: status.id)
                view.nextFocusForwardId = flat.getOrNull(flat.indexOf(view) + 1)?.id ?: status.id
            }
        }
        if (previouslyFocused != null && previouslyFocused !== status &&
            previouslyFocused.id != View.NO_ID && !previouslyFocused.isShown) {
            more.requestFocus()
        }
    }

    private fun openSettings() {
        if (TestService.isRunning) {
            Toast.makeText(this, R.string.test_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        if (appStatus.first == AppStatus.Running) {
            Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun openEditor() {
        val useCmdSettings = getPreferences().getCmdEnable()
        if (!useCmdSettings && appStatus.first == AppStatus.Running) {
            Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this, SettingsActivity::class.java).putExtra("open_fragment", if (useCmdSettings) "cmd" else "ui"))
    }

    private fun openDomainLists() {
        startActivity(Intent(this, TestSettingsActivity::class.java).putExtra("open_fragment", "domain_lists"))
    }

    private fun showDashboardMore() {
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        fun add(label: Int, action: () -> Unit) { actions.add(label to action) }
        add(R.string.noir_dashboard_customize) { showDashboardSettings() }
        add(R.string.noir_profiles) { openEditor() }
        add(R.string.noir_route) { openSettings() }
        if (getPreferences().getCmdEnable()) {
            add(R.string.noir_test) { startActivity(Intent(this, TestActivity::class.java)) }
            add(R.string.noir_domains) { openDomainLists() }
        }
        add(R.string.noir_tg_title) { startActivity(Intent(this, TelegramProxyActivity::class.java)) }
        add(R.string.noir_service_diagnostics) { startActivity(Intent(this, NoirServiceDiagnosticsActivity::class.java)) }
        add(R.string.noir_catalog_title) { showStrategyCatalog() }
        add(R.string.diagnostics) { showDiagnostics() }
        add(R.string.noir_update_check) { startActivity(Intent(this, NoirUpdateActivity::class.java)) }
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1,
            actions.map { getString(it.first) }) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                super.getView(position, convertView, parent).apply { minimumHeight = dp(56) }
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.noir_dashboard_more)
            .setAdapter(adapter) { _, position -> actions[position].second() }
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener { dialog.listView?.requestFocus() }
        dialog.show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun showDashboardSettings() {
        NoirDashboardUi.show(this, televisionLayout) { next ->
            dashboard = next
            refreshDashboardVisibility()
        }
    }

    private fun showPresentationPicker(firstLaunch: Boolean) {
        val recommendation = NoirPresentation.recommended(deviceIsTv)
        val choices = NoirPresentation.entries
        val labels = choices.map { choice ->
            getString(if (choice == NoirPresentation.TV) R.string.noir_choose_tv else R.string.noir_choose_phone) +
                if (choice == recommendation) getString(R.string.noir_recommended) else ""
        }.toTypedArray()
        var selected = choices.indexOf(chosenPresentation ?: recommendation)
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.noir_choose_device)
            .setSingleChoiceItems(labels, selected) { _, position -> selected = position }
            .setPositiveButton(R.string.noir_choose_apply) { _, _ ->
                val old = chosenPresentation
                val mode = choices[selected]
                presentationPrefs.edit { putString("mode", mode.key) }
                if (old != mode) recreate()
            }
            .setCancelable(!firstLaunch)
        if (!firstLaunch) builder.setNegativeButton(android.R.string.cancel, null)
        val dialog = builder.create()
        dialog.setOnShowListener { dialog.listView?.requestFocus() }
        dialog.show()
    }

    private fun showDiagnostics() {
        val report = DiagnosticUtils.buildReport(this)
        val padding = (24 * resources.displayMetrics.density).toInt()

        val textView = TextView(this).apply {
            text = report
            setPadding(padding, padding / 2, padding, padding / 2)
        }

        val scrollView = ScrollView(this).apply {
            addView(textView)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.diagnostics)
            .setView(scrollView)
            .setPositiveButton(R.string.diagnostic_copy) { _, _ ->
                ClipboardUtils.copy(this, report, getString(R.string.diagnostics))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            val copyButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val cancelButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            copyButton.nextFocusLeftId = cancelButton.id
            copyButton.nextFocusRightId = cancelButton.id
            cancelButton.nextFocusLeftId = copyButton.id
            cancelButton.nextFocusRightId = copyButton.id
            copyButton.requestFocus()
        }
        dialog.show()
    }

    private fun start() {
        if (TestService.isRunning) {
            Toast.makeText(this, R.string.test_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        when (getPreferences().mode()) {
            Mode.VPN -> {
                val intentPrepare = VpnService.prepare(this)
                if (intentPrepare != null) {
                    vpnRegister.launch(intentPrepare)
                } else {
                    ServiceManager.start(this, Mode.VPN)
                }
            }

            Mode.Proxy -> ServiceManager.start(this, Mode.Proxy)
        }
    }

    private fun stop() {
        ServiceManager.stop()
    }

    private fun updateStatus() {
        val (status, mode) = appStatus

        Log.i(TAG, "Updating status: $status, $mode")

        val preferences = getPreferences()
        val ready = status == AppStatus.Running && ServiceManager.isReady
        binding.noirState.text = getString(if (ready) R.string.noir_status_active else if (status == AppStatus.Running) R.string.noir_status_starting else R.string.noir_status_stopped)
        val (ip, port) = preferences.getProxyIpAndPort()

        binding.proxyAddress.text = getString(R.string.proxy_address, ip, port)

        when (status) {
            AppStatus.Halted -> {
                binding.statusButtonCard.setCardBackgroundColor(com.google.android.material.color.MaterialColors.getColor(binding.statusButtonCard, androidx.appcompat.R.attr.colorPrimary))
                binding.statusButtonIcon.clearColorFilter()

                when (preferences.mode()) {
                    Mode.VPN -> {
                        binding.statusText.setText(R.string.vpn_disconnected)
                    }

                    Mode.Proxy -> {
                        binding.statusText.setText(R.string.proxy_down)
                    }
                }
            }

            AppStatus.Running -> {
                binding.statusButtonCard.setCardBackgroundColor(ContextCompat.getColor(this, R.color.green_active))
                binding.statusButtonIcon.setColorFilter(ContextCompat.getColor(this, android.R.color.white))

                when (mode) {
                    Mode.VPN -> {
                        binding.statusText.setText(R.string.vpn_connected)
                    }

                    Mode.Proxy -> {
                        binding.statusText.setText(R.string.proxy_up)
                    }
                }
            }
        }
        if (status == AppStatus.Running && !ready) {
            binding.statusText.setText(R.string.noir_status_starting)
            binding.statusButtonCard.setCardBackgroundColor(0xff7253BD.toInt())
        }
        binding.statusButtonIcon.contentDescription = getString(if (status == AppStatus.Running) R.string.vpn_disconnect else R.string.vpn_connect)
        if (ready) connectionProblem = false
        refreshDashboardVisibility()
    }

    private fun updateStrategyButton() {
        val useCmdSettings = getPreferences().getCmdEnable()

        if (!useCmdSettings) {
            refreshDashboardVisibility()
            return
        }

        val pinned = historyUtils.getPinnedHistory()
        val currentCmdArgs = getPreferences().getCmdArgs()

        val matched = pinned.find { it.text == currentCmdArgs }
        val name = matched?.name?.takeIf { it.isNotBlank() }

        if (name != null) {
            binding.strategyButtonName.text = name
            binding.strategyButtonName.visibility = View.VISIBLE
            binding.strategyButtonText.maxLines = 1
        } else {
            binding.strategyButtonName.visibility = View.GONE
            binding.strategyButtonText.maxLines = 2
        }

        binding.strategyButtonText.text = currentCmdArgs.ifBlank { getString(R.string.main_strategy_picker) }
        refreshDashboardVisibility()
    }

    private fun seedMobileProfiles() {
        val preferences = getPreferences()
        if (preferences.getBoolean("noir_profiles_v132", false)) return
        val items = assets.open("proxytest_strategies.list").bufferedReader().use { it.readLines() }
        val history = historyUtils.getHistory()
        // Add new built-in choices without altering the active command, user labels or pins.
        historyUtils.saveHistory(NoirProfiles.mergeInitial(history, items, preferences.getBoolean("noir_profiles_v12", false)))
        preferences.edit {
            putBoolean("noir_profiles_initialized", true)
            putBoolean("noir_profiles_v12", true)
            putBoolean("noir_profiles_v132", true)
        }
    }

    private fun showStrategyCatalog() {
        val store = NoirStrategyCatalogStore(this)
        if(!NoirStrategyCatalog.available){
            AlertDialog.Builder(this).setTitle(R.string.noir_catalog_title)
                .setMessage(R.string.noir_catalog_unpublished).setPositiveButton(android.R.string.ok,null).show()
            return
        }
        val state = try { store.load()?.first } catch(_:Exception){
            Toast.makeText(this,R.string.noir_catalog_error,Toast.LENGTH_LONG).show();return
        }
        val message=if(state?.enabled==true)getString(R.string.noir_catalog_active,state.sequence)
            else getString(R.string.noir_catalog_bundled)
        val builder=AlertDialog.Builder(this).setTitle(R.string.noir_catalog_title).setMessage(message)
            .setPositiveButton(R.string.noir_catalog_check){_,_->
                val progress=AlertDialog.Builder(this).setTitle(R.string.noir_catalog_check)
                    .setMessage(R.string.noir_catalog_wait).setNegativeButton(android.R.string.cancel,null).create()
                val job=lifecycleScope.launch {
                    try {
                        val candidate=store.check();progress.dismiss()
                        if(candidate==null){
                            Toast.makeText(this@MainActivity,R.string.noir_catalog_current,Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        AlertDialog.Builder(this@MainActivity).setTitle(R.string.noir_catalog_apply)
                            .setMessage(getString(R.string.noir_catalog_candidate,candidate.sequence,candidate.commands.size))
                            .setPositiveButton(R.string.noir_catalog_apply){_,_->
                                try { store.apply(candidate);updateStrategyButton();Toast.makeText(this@MainActivity,R.string.noir_catalog_saved,Toast.LENGTH_SHORT).show() }
                                catch(_:Exception){Toast.makeText(this@MainActivity,R.string.noir_catalog_error,Toast.LENGTH_LONG).show()}
                            }.setNegativeButton(android.R.string.cancel,null).show()
                    } catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:NoirStrategyCatalogStore.Unpublished){progress.dismiss();Toast.makeText(this@MainActivity,R.string.noir_catalog_unpublished,Toast.LENGTH_LONG).show()}
                    catch(_:Exception){progress.dismiss();Toast.makeText(this@MainActivity,R.string.noir_catalog_error,Toast.LENGTH_LONG).show()}
                }
                progress.setOnCancelListener{job.cancel()}
                progress.show()
                progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{job.cancel();progress.dismiss()}
            }.setNegativeButton(android.R.string.cancel,null)
        if(state?.enabled==true)builder.setNeutralButton(R.string.noir_catalog_restore){_,_->
            AlertDialog.Builder(this).setTitle(R.string.noir_catalog_restore).setMessage(R.string.noir_catalog_restore_confirmation)
                .setPositiveButton(android.R.string.ok){_,_->try{store.restoreBundled();updateStrategyButton()}catch(_:Exception){Toast.makeText(this,R.string.noir_catalog_error,Toast.LENGTH_LONG).show()}}
                .setNegativeButton(android.R.string.cancel,null).show()
        }
        builder.show()
    }

    private fun showStrategyPicker() {
        val history = historyUtils.getPinnedHistory()
        val extra = NoirStrategyCatalogStore(this).commands().filter { value -> history.none { it.text == value } }
            .mapIndexed { index, value -> Command(value,true,getString(R.string.noir_catalog_profile,index+1)) }
        val pinned = history + extra

        if (pinned.isEmpty()) {
            Toast.makeText(this, R.string.main_strategy_no_pinned, Toast.LENGTH_SHORT).show()
            return
        }

        val adapter = object : ArrayAdapter<Command>(
            this,
            R.layout.item_main_strategy,
            pinned
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: layoutInflater.inflate(
                    R.layout.item_main_strategy,
                    parent,
                    false
                )

                val command = getItem(position)!!

                val nameView = view.findViewById<TextView>(R.id.strategyName)
                val textView = view.findViewById<TextView>(R.id.strategyText)
                val dividerView = view.findViewById<View>(R.id.strategyDivider)

                val name = command.name?.takeIf { it.isNotBlank() }

                if (name != null) {
                    nameView.visibility = View.VISIBLE
                    nameView.text = name
                    textView.maxLines = 2
                } else {
                    nameView.visibility = View.GONE
                    textView.maxLines = 3
                }

                textView.text = command.text
                dividerView.visibility = if (position == count - 1) View.GONE else View.VISIBLE

                return view
            }
        }

        val listView = ListView(this).apply {
            divider = null
            setPadding(0, (10 * resources.displayMetrics.density).toInt(), 0, 0)
            this.adapter = adapter
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_strategy_picker))
            .setView(listView)
            .setNegativeButton(getString(android.R.string.cancel), null)
            .create()

        listView.setOnItemClickListener { _, _, position, _ ->
            applyStrategy(pinned[position].text)
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun applyStrategy(commandText: String) {
        getPreferences().edit { putString("byedpi_cmd_args", commandText) }

        updateStrategyButton()

        if (appStatus.first == AppStatus.Running) {
            val mode = getPreferences().mode()
            if (mode == Mode.VPN && VpnService.prepare(this) != null) {
                return
            }

            ServiceManager.restart(this, mode)
            Toast.makeText(this, R.string.service_restart, Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestBatteryOptimization() {
        val preferences = getPreferences()
        val alreadyRequested = preferences.getBoolean(BATTERY_OPTIMIZATION_REQUESTED, false)

        if (!alreadyRequested && !PermissionUtils.isBatteryOptimizationDisabled(this)) {
            PermissionUtils.requestBatteryOptimization(this)
            preferences.edit { putBoolean(BATTERY_OPTIMIZATION_REQUESTED, true) }
        }
    }
}
