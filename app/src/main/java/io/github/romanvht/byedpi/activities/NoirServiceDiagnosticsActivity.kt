package io.github.romanvht.byedpi.activities

import android.os.Bundle
import android.view.MenuItem
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.NoirService
import io.github.romanvht.byedpi.data.NoirServiceResult
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.services.TestService
import io.github.romanvht.byedpi.utility.NoirServiceProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.Proxy

class NoirServiceDiagnosticsActivity : BaseActivity() {
    private lateinit var baseline: CheckBox
    private lateinit var youtube: Button
    private lateinit var discord: Button
    private lateinit var cancel: Button
    private lateinit var status: TextView
    private lateinit var results: TextView
    private var running: Job? = null
    private val reports = linkedMapOf<NoirService, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_noir_service_diagnostics)
        setupToolbar()
        supportActionBar?.title = getString(R.string.noir_service_diagnostics)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        baseline = findViewById(R.id.noirServiceBaseline)
        youtube = findViewById(R.id.noirServiceYouTube)
        discord = findViewById(R.id.noirServiceDiscord)
        cancel = findViewById(R.id.noirServiceCancel)
        status = findViewById(R.id.noirServiceStatus)
        results = findViewById(R.id.noirServiceResults)
        baseline.isChecked = false // Direct path always requires explicit user selection.
        youtube.setOnClickListener { start(NoirService.YOUTUBE) }
        discord.setOnClickListener { start(NoirService.DISCORD) }
        cancel.setOnClickListener { abort() }
        youtube.requestFocus()
    }

    private fun start(service: NoirService) {
        if (running?.isActive == true || TestService.isRunning) {
            status.setText(R.string.noir_service_busy)
            return
        }
        val direct = baseline.isChecked
        val route = if (direct) null else ServiceManager.diagnosticsRoute()
        if (!direct && route == null) {
            status.setText(R.string.noir_service_route_unknown)
            return
        }
        val proxy = if (route == null) Proxy.NO_PROXY else Proxy(Proxy.Type.SOCKS, InetSocketAddress(route.host, route.port))
        val label = getString(if (direct) R.string.noir_service_direct else R.string.noir_service_proxy)
        reports.remove(service)
        renderReports()
        status.text = getString(R.string.noir_service_running, label)
        youtube.isEnabled = false
        discord.isEnabled = false
        baseline.isEnabled = false
        cancel.isEnabled = true
        cancel.requestFocus()
        running = lifecycleScope.launch {
            try {
                val rows = NoirServiceProbe.check(service, proxy)
                if (TestService.isRunning || (!direct && ServiceManager.diagnosticsRoute() != route)) {
                    status.setText(R.string.noir_service_route_changed)
                } else {
                    status.text = label
                    val name = if (service == NoirService.YOUTUBE) "YouTube" else "Discord"
                    val time = java.text.DateFormat.getDateTimeInstance().format(java.util.Date())
                    val hostCount = rows.map { it.target.host }.distinct().size
                    val responding = rows.filter { it.httpStatus != null }.map { it.target.host }.distinct().size
                    val wss = rows.filter { it.target.websocket }
                    val summary = getString(R.string.noir_service_summary, responding, hostCount, rows.count { it.status == "ok" }, rows.size - wss.size, rows.count { it.status == "http-error" })
                    val websocket = if (wss.isNotEmpty()) " · WSS ${wss.count { it.status == "ws-ok" }}/${wss.size}" else ""
                    reports[service] = "$name · $time\n$label\n$summary$websocket\n\n" + rows.joinToString("\n\n") { row -> format(row) }
                    renderReports()
                }
            } catch (e: CancellationException) {
                status.setText(R.string.noir_service_cancelled)
                throw e
            } finally {
                youtube.isEnabled = true
                discord.isEnabled = true
                baseline.isEnabled = true
                cancel.isEnabled = false
                (if (service == NoirService.YOUTUBE) youtube else discord).requestFocus()
            }
        }
    }

    private fun renderReports() { results.text = reports.values.joinToString("\n\n————\n\n") }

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
            else -> R.string.noir_service_network
        }
        return (label?.let { getString(it) } ?: row.target.host) + "\n" + row.target.endpoint + "\n" +
            getString(outcome) + " · " + getString(R.string.noir_service_code_time, row.httpStatus?.toString() ?: "—", row.elapsedMs?.toString() ?: "—")
    }

    private fun abort() {
        running?.cancel()
    }

    override fun onStop() {
        abort()
        super.onStop()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }
}
