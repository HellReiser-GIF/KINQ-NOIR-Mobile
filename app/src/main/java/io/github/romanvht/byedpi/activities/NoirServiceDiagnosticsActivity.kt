package io.github.romanvht.byedpi.activities

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.*
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.services.TestService
import io.github.romanvht.byedpi.utility.NoirDiagnosticHistoryStore
import io.github.romanvht.byedpi.utility.NoirActionJournalStore
import io.github.romanvht.byedpi.utility.NoirServiceProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Proxy
import java.text.DateFormat
import java.util.Date

class NoirServiceDiagnosticsActivity : BaseActivity() {
    private lateinit var baseline: CheckBox
    private lateinit var slots: RadioGroup
    private lateinit var youtube: Button
    private lateinit var discord: Button
    private lateinit var retryYoutube: Button
    private lateinit var retryDiscord: Button
    private lateinit var export: Button
    private lateinit var shortReportButton: Button
    private lateinit var actionHistoryButton: Button
    private val actionJournal by lazy { NoirActionJournalStore(this) }
    private lateinit var clear: Button
    private lateinit var cancel: Button
    private lateinit var status: TextView
    private lateinit var results: TextView
    private lateinit var filterButton: Button
    private var detailFilter = NoirDiagnosticTimeline.DetailFilter.ALL
    private lateinit var timelineView: LinearLayout
    private lateinit var history: NoirDiagnosticHistoryStore
    private var running: Job? = null
    private var busy = false
    private var exporting = false

    /** Ephemeral route token never serialized or exported; activity recreation disables retries. */
    private data class RouteContext(
        val direct: Boolean, val route: ServiceManager.DiagnosticsRoute?, val network: Network?
    ) {
        val kind get() = if (direct) NoirDiagnosticRouteKind.DIRECT else NoirDiagnosticRouteKind.LOCAL_SOCKS
        fun canRetry() = network != null
    }
    private data class RetryContext(val snapshot: NoirDiagnosticSnapshot, val route: RouteContext)
    private val retryContexts = mutableMapOf<Pair<NoirService, NoirDiagnosticSlot>, RetryContext>()
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_noir_service_diagnostics)
        setupToolbar()
        supportActionBar?.title = getString(R.string.noir_service_diagnostics)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        history = NoirDiagnosticHistoryStore(this)
        baseline = findViewById(R.id.noirServiceBaseline)
        slots = findViewById(R.id.noirDiagnosticSlots)
        youtube = findViewById(R.id.noirServiceYouTube)
        discord = findViewById(R.id.noirServiceDiscord)
        retryYoutube = findViewById(R.id.noirRetryYouTube)
        retryDiscord = findViewById(R.id.noirRetryDiscord)
        export = findViewById(R.id.noirExportReport)
        shortReportButton = findViewById(R.id.noirShortReport)
        actionHistoryButton = findViewById(R.id.noirDiagnosticActionHistory)
        actionHistoryButton.setOnClickListener { NoirActionHistoryDialog.show(this) }
        clear = findViewById(R.id.noirClearHistory)
        cancel = findViewById(R.id.noirServiceCancel)
        status = findViewById(R.id.noirServiceStatus)
        results = findViewById(R.id.noirServiceResults)
        timelineView = findViewById(R.id.noirDiagnosticTimeline)
        filterButton = findViewById(R.id.noirDiagnosticDetailFilter)
        detailFilter = savedInstanceState?.getString("detailFilter")?.let {
            runCatching { NoirDiagnosticTimeline.DetailFilter.valueOf(it) }.getOrNull()
        } ?: NoirDiagnosticTimeline.DetailFilter.ALL
        updateFilterLabel()
        filterButton.setOnClickListener {
            val filters = NoirDiagnosticTimeline.DetailFilter.values()
            val choices = filters.map { getString(filterLabel(it)) }.toTypedArray()
            AlertDialog.Builder(this).setTitle(R.string.noir_detail_filter_title)
                .setSingleChoiceItems(choices, detailFilter.ordinal) { dialog, index ->
                    detailFilter = filters[index]
                    updateFilterLabel()
                    renderReports()
                    dialog.dismiss()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        baseline.isChecked = false // Direct path always requires explicit user selection.
        slots.check(R.id.noirDiagnosticSlotA)
        youtube.setOnClickListener { start(NoirService.YOUTUBE, false) }
        discord.setOnClickListener { start(NoirService.DISCORD, false) }
        retryYoutube.setOnClickListener { start(NoirService.YOUTUBE, true) }
        retryDiscord.setOnClickListener { start(NoirService.DISCORD, true) }
        export.setOnClickListener { exportReport() }
        shortReportButton.setOnClickListener { previewShortReport() }
        clear.setOnClickListener {
            AlertDialog.Builder(this).setMessage(R.string.noir_history_clear_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    history.clear()
                    retryContexts.clear()
                    status.setText(R.string.noir_history_cleared)
                    renderReports()
                    refreshControls()
                }.show()
        }
        baseline.setOnCheckedChangeListener { _, _ -> refreshControls() }
        slots.setOnCheckedChangeListener { _, _ -> renderReports(); refreshControls() }
        cancel.setOnClickListener { abort() }
        renderReports()
        refreshControls()
        youtube.requestFocus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("detailFilter", detailFilter.name)
        super.onSaveInstanceState(outState)
    }

    private fun filterLabel(filter: NoirDiagnosticTimeline.DetailFilter) = when (filter) {
        NoirDiagnosticTimeline.DetailFilter.ALL -> R.string.noir_detail_filter_all
        NoirDiagnosticTimeline.DetailFilter.SUCCESSFUL -> R.string.noir_detail_filter_successful
        NoirDiagnosticTimeline.DetailFilter.ATTENTION -> R.string.noir_detail_filter_attention
        NoirDiagnosticTimeline.DetailFilter.SKIPPED -> R.string.noir_detail_filter_skipped
    }

    private fun updateFilterLabel() {
        filterButton.text = getString(R.string.noir_detail_filter_button, getString(filterLabel(detailFilter)))
    }

    private fun selectedSlot() =
        if (slots.checkedRadioButtonId == R.id.noirDiagnosticSlotB) NoirDiagnosticSlot.B else NoirDiagnosticSlot.A

    private fun routeIfKnown(): RouteContext? {
        val direct = baseline.isChecked
        val route = if (direct) null else ServiceManager.diagnosticsRoute()
        if (!direct && route == null) return null
        return RouteContext(direct, route, connectivity?.activeNetwork)
    }

    private fun start(service: NoirService, retry: Boolean) {
        if (busy || exporting || TestService.isRunning) {
            status.setText(R.string.noir_service_busy)
            return
        }
        val route = routeIfKnown()
        if (route == null) {
            status.setText(R.string.noir_service_route_unknown)
            return
        }
        val slot = selectedSlot()
        val key = service to slot
        val previous = retryContexts[key]?.takeIf {
            it.route == route && route.canRetry() && it.snapshot.retryTargets.isNotEmpty() &&
                it.snapshot == history.get(service, slot)
        }
        if (retry && previous == null) {
            status.setText(R.string.noir_history_retry_unavailable)
            refreshControls()
            return
        }
        // Never initiate or modify a profile; exercise only the captured user-selected path.
        val proxy = route.route?.let { Proxy(Proxy.Type.SOCKS, InetSocketAddress(it.host, it.port)) } ?: Proxy.NO_PROXY
        val label = routeLabel(route.kind)
        status.text = getString(R.string.noir_service_running, label)
        busy = true
        refreshControls()
        cancel.requestFocus()
        running = lifecycleScope.launch {
            var outcome = NoirActionEvent.DIAGNOSTIC_FAILED
            try {
                val rows = if (retry && previous != null)
                    NoirServiceProbe.checkTargets(service, proxy, previous.snapshot.retryTargets)
                    else NoirServiceProbe.check(service, proxy)
                if (TestService.isRunning || routeIfKnown() != route) {
                    status.setText(R.string.noir_service_route_changed)
                    retryContexts.remove(key)
                } else {
                    val now = System.currentTimeMillis()
                    val snapshot = if (retry && previous != null)
                        NoirDiagnosticHistory.mergeRetry(previous.snapshot, rows, now)
                    else NoirDiagnosticHistory.create(service, slot, route.kind, rows, now)
                    if (snapshot == null) {
                        status.setText(R.string.noir_history_invalid)
                    } else {
                        history.save(snapshot)
                        retryContexts[key] = RetryContext(snapshot, route)
                        status.text = label
                        renderReports()
                        outcome = NoirActionEvent.DIAGNOSTIC_COMPLETED
                    }
                }
            } catch (e: CancellationException) {
                outcome = NoirActionEvent.DIAGNOSTIC_CANCELLED
                status.setText(R.string.noir_service_cancelled)
                throw e
            } catch (_: Exception) {
                status.setText(R.string.noir_history_invalid)
            } finally {
                try { actionJournal.append(outcome) } catch (_: Exception) { }
                busy = false
                refreshControls()
                (if (service == NoirService.YOUTUBE) youtube else discord).requestFocus()
            }
        }
    }

    private fun refreshControls() {
        val idle = !busy && !exporting
        actionHistoryButton.isEnabled = idle
        youtube.isEnabled = idle
        discord.isEnabled = idle
        baseline.isEnabled = idle
        for (i in 0 until slots.childCount) slots.getChildAt(i).isEnabled = idle
        cancel.isEnabled = busy
        val current = routeIfKnown()
        fun canRetry(service: NoirService): Boolean = idle && current != null && current.canRetry() &&
            retryContexts[service to selectedSlot()]?.let {
                it.route == current && it.snapshot.retryTargets.isNotEmpty() &&
                    it.snapshot == history.get(service, selectedSlot())
            } == true
        retryYoutube.isEnabled = canRetry(NoirService.YOUTUBE)
        retryDiscord.isEnabled = canRetry(NoirService.DISCORD)
        val hasRecords = history.latest().isNotEmpty()
        export.isEnabled = idle && hasRecords
        shortReportButton.isEnabled = idle && NoirService.values().any { history.full(it, selectedSlot()) != null }
        clear.isEnabled = idle && hasRecords
    }

    private fun routeLabel(route: NoirDiagnosticRouteKind): String = getString(
        if (route == NoirDiagnosticRouteKind.DIRECT) R.string.noir_service_direct else R.string.noir_service_proxy
    )

    private fun time(value: Long) = DateFormat.getDateTimeInstance().format(Date(value))
    private fun serviceName(service: NoirService) = if (service == NoirService.YOUTUBE) "YouTube" else "Discord"

    private fun summary(snapshot: NoirDiagnosticSnapshot): String {
        val rows = snapshot.observations.map { it.result }
        val websocket = rows.filter { it.target.websocket }
        return getString(R.string.noir_service_summary, snapshot.respondingHosts,
            rows.map { it.target.host }.distinct().size, rows.count { it.status == "ok" }, rows.size - websocket.size,
            rows.count { it.status == "http-error" }) + if (websocket.isEmpty()) "" else " · WSS ${websocket.count { it.status == "ws-ok" }}/${websocket.size}"
    }

    private fun renderReports() {
        val selected = selectedSlot()
        renderTimeline(selected)
        val sections = NoirService.values().mapNotNull { service ->
            val a = history.get(service, NoirDiagnosticSlot.A)
            val b = history.get(service, NoirDiagnosticSlot.B)
            if (a == null && b == null) return@mapNotNull null
            val snapshot = if (selected == NoirDiagnosticSlot.A) a else b
            buildString {
                appendLine(serviceName(service))
                for (record in listOfNotNull(a, b)) {
                    appendLine("${record.slot.name} · ${time(record.checkedAtMs)}")
                    appendLine(routeLabel(record.route))
                    appendLine(summary(record))
                    if (record.retried) appendLine(getString(R.string.noir_history_mixed_time))
                    appendLine(getString(R.string.noir_history_retry_count, record.retryTargets.size))
                    val success = history.get(service, record.slot, success = true)
                    appendLine(getString(R.string.noir_history_last_success,
                        success?.let { "${time(it.checkedAtMs)} · ${routeLabel(it.route)}" } ?: "—"))
                    if (success != null && success != record) appendLine(summary(success))
                }
                val fullA = history.full(service, NoirDiagnosticSlot.A)
                val fullB = history.full(service, NoirDiagnosticSlot.B)
                if (fullA != null && fullB != null) {
                    appendLine(getString(R.string.noir_history_comparison_times, time(fullA.checkedAtMs), time(fullB.checkedAtMs)))
                    appendLine("A · ${routeLabel(fullA.route)}")
                    appendLine(summary(fullA))
                    appendLine("B · ${routeLabel(fullB.route)}")
                    appendLine(summary(fullB))
                    val changes = NoirDiagnosticHistory.differences(fullA, fullB)
                    appendLine(getString(R.string.noir_history_comparison, changes.size))
                    for ((left, right) in changes) {
                        appendLine("${left.target.id}: A ${formatOutcome(left)} → B ${formatOutcome(right)}")
                    }
                }
                if (snapshot == null) appendLine(getString(R.string.noir_timeline_slot_empty, selected.name))
                if (snapshot != null) {
                    appendLine()
                    appendLine(getString(R.string.noir_history_details, selected.name))
                    val visible = NoirDiagnosticTimeline.filterDetails(snapshot.observations, detailFilter)
                    appendLine(getString(R.string.noir_detail_filter_count, visible.size, snapshot.observations.size))
                    if (visible.isEmpty()) appendLine(getString(R.string.noir_detail_filter_empty))
                    for (observation in visible) {
                        appendLine(format(observation.result))
                        appendLine(getString(R.string.noir_history_observed, time(observation.observedAtMs)))
                        appendLine()
                    }
                }
            }
        }
        results.text = if (sections.isEmpty()) getString(R.string.noir_history_empty)
            else sections.joinToString("\n————\n")
    }

    /** Local historical observations only. The numeric labels carry the same information as the decorative bars. */
    private fun renderTimeline(selected: NoirDiagnosticSlot) {
        timelineView.removeAllViews()
        fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
        fun text(value: String, heading: Boolean = false) = TextView(this).apply {
            this.text = value
            textSize = if (heading) 18f else 16f
            setPadding(0, dp(8), 0, dp(4))
            if (heading) {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isAccessibilityHeading = true
            }
        }
        timelineView.addView(text(getString(R.string.noir_timeline_heading, selected.name), true))
        timelineView.addView(text(getString(R.string.noir_timeline_explanation)))
        for (service in NoirService.values()) {
            timelineView.addView(text(serviceName(service), true))
            val records = history.timeline(service, selected).asReversed()
            if (records.isEmpty()) timelineView.addView(text(getString(R.string.noir_timeline_slot_empty, selected.name)))
            for (record in records) {
                val summary = NoirDiagnosticTimeline.summarize(record)
                timelineView.addView(text("${time(record.checkedAtMs)} · ${routeLabel(record.route)}"))
                // Screen readers announce the adjacent counts rather than this color-only graphic.
                val bar = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(12))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    isFocusable = false
                    isClickable = false
                }
                val segments = listOf(
                    summary.responses to R.color.noir_timeline_response,
                    summary.failed to R.color.noir_timeline_no_response,
                    summary.notTested to R.color.noir_timeline_not_tested
                )
                for ((count, color) in segments) {
                    if (count > 0) bar.addView(View(this).apply {
                        setBackgroundColor(ContextCompat.getColor(this@NoirServiceDiagnosticsActivity, color))
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, count.toFloat()))
                }
                timelineView.addView(bar)
                timelineView.addView(text(getString(R.string.noir_timeline_row, summary.responses, summary.failed,
                    summary.notTested, summary.medianResponseMs?.toString()?.plus(" ms") ?: "—")))
            }
        }
    }

    private fun formatOutcome(row: NoirServiceResult): String {
        val outcome = when (row.status) {
            "ok" -> R.string.noir_service_https_response
            "http-error" -> R.string.noir_service_http_error
            "ws-ok" -> R.string.noir_service_ws_ok
            "ws-rejected" -> R.string.noir_service_ws_rejected
            "timeout" -> R.string.noir_service_timeout
            "dns-error" -> R.string.noir_service_dns
            "tls-error" -> R.string.noir_service_tls
            "restricted" -> R.string.noir_service_restricted
            "protocol-error" -> R.string.noir_service_protocol
            "connection-refused" -> R.string.noir_history_connection_failed
            "no-route" -> R.string.noir_history_no_route
            "worker-busy" -> R.string.noir_history_worker_busy
            else -> R.string.noir_service_network
        }
        val category = when (NoirDiagnosticTimeline.outcome(row)) {
            NoirDiagnosticTimeline.Outcome.RESPONSE -> R.string.noir_outcome_response
            NoirDiagnosticTimeline.Outcome.HTTP_ERROR -> R.string.noir_outcome_http
            NoirDiagnosticTimeline.Outcome.WEBSOCKET_REJECTED -> R.string.noir_outcome_ws
            NoirDiagnosticTimeline.Outcome.NOT_TESTED -> R.string.noir_outcome_untested
            NoirDiagnosticTimeline.Outcome.DNS -> R.string.noir_outcome_dns
            NoirDiagnosticTimeline.Outcome.TLS -> R.string.noir_outcome_tls
            NoirDiagnosticTimeline.Outcome.TIMEOUT -> R.string.noir_outcome_timeout
            NoirDiagnosticTimeline.Outcome.CONNECTION -> R.string.noir_outcome_connection
            NoirDiagnosticTimeline.Outcome.PROTOCOL -> R.string.noir_outcome_protocol
            NoirDiagnosticTimeline.Outcome.OTHER -> R.string.noir_outcome_other
        }
        return getString(outcome) + " · " + getString(R.string.noir_service_code_time,
            row.httpStatus?.toString() ?: "—", row.elapsedMs?.toString() ?: "—") + "\n" + getString(category)
    }

    private fun format(row: NoirServiceResult): String {
        val label = when (row.target.id) {
            "youtube-site" -> R.string.noir_service_youtube_site
            "youtube-connectivity" -> R.string.noir_service_youtube_connectivity
            "youtube-image-cdn" -> R.string.noir_service_youtube_cdn
            "youtube-video-redirector" -> R.string.noir_service_youtube_redirector
            "discord-web" -> R.string.noir_service_discord_web
            "discord-discovery" -> R.string.noir_service_discord_discovery
            "discord-gateway" -> R.string.noir_service_discord_gateway
            "discord-cdn" -> R.string.noir_service_discord_cdn
            else -> null
        }
        // Only fixed built-in endpoint URLs are displayed locally; redacted export never includes them.
        return (label?.let { getString(it) } ?: row.target.id) + "\n" + row.target.endpoint + "\n" + formatOutcome(row)
    }

    /** Local preview first; copies only aggregate counts after the user presses Copy. */
    private fun previewShortReport() {
        if (busy || exporting) return
        val slot = selectedSlot()
        val records = NoirService.values().mapNotNull { history.full(it, slot) }
        val summaries = NoirDiagnosticTimeline.shortSummaries(records, slot)
        if (summaries.isEmpty()) return
        val report = buildString {
            appendLine(getString(R.string.noir_short_report_header, slot.name))
            for (service in NoirService.values()) {
                val summary = summaries.firstOrNull { it.service == service }
                if (summary == null) appendLine(getString(R.string.noir_short_report_no_data, serviceName(service)))
                else appendLine(getString(R.string.noir_short_report_line, serviceName(service), summary.targets,
                    summary.responses, summary.successful, summary.noResponse, summary.skipped))
            }
            append(getString(R.string.noir_short_report_limit))
        }
        AlertDialog.Builder(this).setTitle(R.string.noir_short_report_title).setMessage(report)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.noir_short_report_copy) { _, _ ->
                val copied = runCatching {
                    val manager = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return@runCatching false
                    manager.setPrimaryClip(ClipData.newPlainText("KINQ NOIR", report))
                    true
                }.getOrDefault(false)
                status.setText(if (copied) R.string.noir_short_report_copied else R.string.noir_short_report_copy_failed)
            }.show()
    }

    /** Explicit user action only; MediaStore works without a broad storage permission or picker. */
    private fun exportReport() {
        if (busy || exporting) return
        val snapshots = history.latest()
        if (snapshots.isEmpty()) return
        val report = NoirDiagnosticHistory.redactedReport(snapshots)
        exporting = true
        refreshControls()
        lifecycleScope.launch {
            try {
                val exported = withContext(Dispatchers.IO) {
                    val resolver = applicationContext.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, "KINQ-NOIR-diagnostics.txt")
                        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/KINQ NOIR")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
                    try {
                        resolver.openOutputStream(uri, "w")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(report) }
                            ?: error("No export stream")
                        check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1)
                        true
                    } catch (_: Exception) {
                        runCatching { resolver.delete(uri, null, null) }
                        false
                    }
                }
                status.setText(if (exported) R.string.noir_history_exported else R.string.noir_history_export_failed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status.setText(R.string.noir_history_export_failed)
            } finally {
                exporting = false
                refreshControls()
            }
        }
    }

    private fun abort() { running?.cancel() }

    override fun onResume() {
        super.onResume()
        if (::history.isInitialized) refreshControls()
    }

    override fun onStop() {
        abort()
        // Historical comparisons remain available, but an interrupted/later session cannot be retried.
        retryContexts.clear()
        super.onStop()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }
}
