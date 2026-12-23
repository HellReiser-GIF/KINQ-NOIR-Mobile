package io.github.romanvht.byedpi.activities

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.*
import kotlinx.coroutines.*

class TelegramProxyActivity : BaseActivity() {
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var scan: MaterialButton
    private lateinit var results: LinearLayout
    private var scanJob: Job? = null
    private val cache get() = getSharedPreferences("noir_telegram_search", MODE_PRIVATE)
    private var recent = linkedSetOf<String>()
    private val found = mutableListOf<TelegramProxyResult>()
    private val tried = mutableListOf<TelegramProbeAttempt>()
    private var sourceCount = 0
    private var poolCount = 0
    private var cached = false
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_telegram_proxy)
        setupToolbar()
        supportActionBar?.setTitle(R.string.noir_tg_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        status = findViewById(R.id.telegram_status)
        progress = findViewById(R.id.telegram_progress)
        scan = findViewById(R.id.telegram_scan)
        results = findViewById(R.id.telegram_results)
        scan.setOnClickListener { if (scanJob?.isActive == true) { scanJob?.cancel(); return@setOnClickListener }; beginScan() }
        recent = LinkedHashSet(cache.getStringSet("recent", emptySet()).orEmpty())
        scan.requestFocus()
    }
    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun beginScan() {
        results.removeAllViews(); found.clear(); tried.clear()
        status.setText(R.string.noir_tg_fetching); scan.setText(R.string.noir_tg_cancel)
        progress.visibility = View.VISIBLE; progress.isIndeterminate = true
        scanJob = lifecycleScope.launch {
            try {
                val fresh = coroutineScope { TelegramProxyCatalog.feeds.map { url -> async(Dispatchers.IO) { runCatching { TelegramProxyCatalog.getFeed(url) }.getOrDefault(emptyList()) } }.awaitAll() }
                sourceCount = fresh.count { it.isNotEmpty() }
                val cachedAt = cache.getLong("updated",0L)
                val saved = if(System.currentTimeMillis()-cachedAt in 0..172_800_000L) TelegramProxyCatalog.parseLines(cache.getString("catalog", "").orEmpty()) else emptyList()
                cached = sourceCount == 0 && saved.isNotEmpty()
                val merged = if(cached) listOf(saved) else fresh
                val full = merged.flatten().distinct().take(TelegramProxyCatalog.MAX_POOL)
                poolCount = full.size
                if(full.isEmpty()) { status.setText(R.string.noir_tg_feed_error); return@launch }
                if(!cached) cache.edit().putString("catalog",full.joinToString("\n") { it.deepLink() }).putLong("updated",System.currentTimeMillis()).apply()
                // Continue with new endpoints, rather than retesting the same 24. A completed cycle may restart.
                val remaining = withContext(Dispatchers.Default) { full.count { it.identity !in recent } }
                if(remaining == 0) recent.clear()
                val plan = withContext(Dispatchers.Default) { TelegramProxyCatalog.plan(merged, recent, kotlin.random.Random.nextInt()) }
                if(plan.isEmpty()) { status.setText(R.string.noir_tg_feed_error); return@launch }
                progress.isIndeterminate=false; progress.max=plan.size; progress.progress=0
                status.text = summary(0,plan.size,true)
                for(batch in plan.chunked(8)) {
                    ensureActive()
                    val list=coroutineScope { batch.map { candidate -> async(Dispatchers.IO) { TelegramProxyProbe.attempt(candidate) } }.awaitAll() }
                    tried += list; found += list.mapNotNull { it.result }; recent += batch.map { it.identity }
                    // Persist only hashed identities plus the public catalog; never any Telegram account info.
                    if(recent.size>TelegramProxyCatalog.MAX_POOL) recent=LinkedHashSet(recent.toList().takeLast(TelegramProxyCatalog.MAX_POOL))
                    cache.edit().putStringSet("recent",recent.toSet()).apply()
                    progress.progress=tried.size; status.text=summary(tried.size,plan.size,true)
                    if(list.any { it.result != null }) renderResults(false)
                    // Fast path: stop after 72 only if there are enough actual MTProto replies.
                    // Otherwise search all the way through up to 240 diverse candidates automatically.
                    if(tried.size>=TelegramProxyCatalog.QUICK_CHECKS && found.count { it.verified }>=8) break
                }
                status.text=summary(tried.size,plan.size,false); renderResults(true)
            } catch (e: CancellationException) {
                status.text=getString(R.string.noir_tg_stopped)+"\n"+summary(tried.size,tried.size,false)
                renderResults(true); throw e
            } catch (_: Exception) {
                status.setText(R.string.noir_tg_feed_error)
            } finally { progress.visibility=View.GONE; scan.setText(R.string.noir_tg_refresh) }
        }
    }

    private fun summary(checked:Int,total:Int,active:Boolean):String {
        val verified=found.count { it.verified }; val tls=found.count { !it.verified && it.tlsVerified }; val tcp=found.count { !it.verified && !it.tlsVerified }
        val header=getString(R.string.noir_tg_catalog, poolCount,sourceCount) + if(cached) " · "+getString(R.string.noir_tg_cached) else ""
        val step=if(active) getString(R.string.noir_tg_testing,checked,total) else getString(R.string.noir_tg_checked,checked)
        val counts=getString(R.string.noir_tg_counts,verified,tls,tcp)
        val fails=getString(R.string.noir_tg_failures,tried.count { it.failure==ProxyFailure.DNS },tried.count { it.failure==ProxyFailure.TCP },tried.count { it.failure==ProxyFailure.PROTOCOL })
        return "$header\n$step\n$counts\n$fails" + if(!active && found.isEmpty()) "\n"+getString(R.string.noir_tg_no_local) else ""
    }

    private fun renderResults(showFallback:Boolean) {
        results.removeAllViews()
        TelegramProxyProbe.ranked(found).forEachIndexed { index,r -> addResult(r,index==0) }
        // If a TCP check failed, Telegram may still take a different route (VPN/app filter).
        // Clearly show only a handful of previously advertised, public DNS-resolved candidates as unconfirmed.
        if(showFallback && found.none { it.verified || it.tlsVerified }) {
            val fallback=tried.filter { it.failure==ProxyFailure.TCP && it.result==null }.map { it.proxy }.distinctBy { it.endpointKey }.take(8)
            if(fallback.isNotEmpty()) {
                results.addView(TextView(this).apply { text=getString(R.string.noir_tg_fallback); textSize=15f; setPadding(0,dp(8),0,dp(12)) })
                fallback.forEach { addResult(TelegramProxyResult(it,-1,false),false) }
            }
        }
    }

    private fun addResult(result: TelegramProxyResult, first: Boolean) {
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
            radius = dp(18).toFloat(); strokeWidth = dp(1)
            val attrs = theme.obtainStyledAttributes(intArrayOf(com.google.android.material.R.attr.colorOutline))
            strokeColor = attrs.getColor(0, 0xFF776B88.toInt()); attrs.recycle()
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16),dp(14),dp(16),dp(14)) }
        fun label(text: String, size: Float, bold: Boolean = false) = TextView(this).apply {
            this.text = text; textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0,0,0,dp(6))
        }
        if(first && result.verified) row.addView(label(getString(R.string.noir_tg_best), 13f, true))
        row.addView(label("${result.proxy.host}:${result.proxy.port}", 17f, true))
        row.addView(label(when {
            result.verified -> getString(R.string.noir_tg_verified,result.milliseconds)
            result.tlsVerified -> getString(R.string.noir_tg_tls_verified,result.milliseconds)
            result.milliseconds>=0 -> getString(R.string.noir_tg_partial,result.milliseconds)
            else -> getString(R.string.noir_tg_unverified)
        }, 14f))
        row.addView(MaterialButton(this).apply {
            setText(R.string.noir_tg_open); isFocusable = true; isFocusableInTouchMode = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { if(result.milliseconds<0) AlertDialog.Builder(this@TelegramProxyActivity).setMessage(R.string.noir_tg_confirm_fallback).setPositiveButton(R.string.noir_tg_open) { _,_ -> openProxy(result.proxy) }.setNegativeButton(android.R.string.cancel,null).show() else openProxy(result.proxy) }
        })
        card.addView(row); results.addView(card)
    }

    private fun openProxy(proxy: TelegramProxy) {
        val uri = Uri.parse(proxy.deepLink())
        // Explicit official app variants when installed; never inject or send credentials to Telegram.
        for (pkg in listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")) {
            try { startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg)); return }
            catch (_: ActivityNotFoundException) { }
            catch (_: SecurityException) { }
        }
        try { startActivity(Intent(Intent.ACTION_VIEW, uri)); return }
        catch (_: ActivityNotFoundException) { }
        catch (_: SecurityException) { }
        AlertDialog.Builder(this).setTitle(R.string.noir_tg_missing)
            .setMessage(R.string.noir_tg_missing_hint)
            .setPositiveButton(R.string.noir_tg_copy) { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Telegram proxy",proxy.deepLink()))
                Toast.makeText(this, R.string.noir_tg_copied, Toast.LENGTH_SHORT).show()
            }.setNegativeButton(android.R.string.cancel,null).show()
    }
}
