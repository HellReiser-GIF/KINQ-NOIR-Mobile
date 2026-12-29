package io.github.romanvht.byedpi.fragments

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.SearchView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.adapters.AppSelectionAdapter
import io.github.romanvht.byedpi.data.AppInfo
import io.github.romanvht.byedpi.data.NoirAppVisibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class AppSelectionFragment : Fragment() {
    private lateinit var recyclerView: RecyclerView
    private lateinit var searchView: SearchView
    private lateinit var progressBar: ProgressBar
    private lateinit var selectedOnly: CheckBox
    private lateinit var resetFilters: Button
    private var resettingFilters = false
    private lateinit var counts: TextView
    private lateinit var empty: TextView
    private var adapter: AppSelectionAdapter? = null
    private lateinit var prefs: SharedPreferences

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.app_selection_layout, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        recyclerView = view.findViewById(R.id.recyclerView)
        searchView = view.findViewById(R.id.searchView)
        progressBar = view.findViewById(R.id.progressBar)
        selectedOnly = view.findViewById(R.id.noir_apps_selected_only)
        resetFilters = view.findViewById(R.id.noir_apps_reset_filters)
        counts = view.findViewById(R.id.noir_apps_counts)
        empty = view.findViewById(R.id.noir_apps_empty)
        recyclerView.layoutManager = LinearLayoutManager(context)
        searchView.setQuery(savedInstanceState?.getString("noir_apps_query").orEmpty(), false)
        selectedOnly.isChecked = savedInstanceState?.getBoolean("noir_apps_only_selected") ?: false
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false
            override fun onQueryTextChange(newText: String?): Boolean {
                applyFilter()
                return true
            }
        })
        selectedOnly.setOnCheckedChangeListener { _, _ -> applyFilter() }
        resetFilters.setOnClickListener { clearFilters() }
        loadApps()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::searchView.isInitialized) outState.putString("noir_apps_query", searchView.query.toString())
        if (::selectedOnly.isInitialized) outState.putBoolean("noir_apps_only_selected", selectedOnly.isChecked)
    }

    override fun onDestroyView() {
        searchView.setOnQueryTextListener(null)
        selectedOnly.setOnCheckedChangeListener(null)
        resetFilters.setOnClickListener(null)
        recyclerView.adapter = null
        adapter?.close()
        adapter = null
        super.onDestroyView()
    }

    private fun applyFilter() {
        if (resettingFilters) return
        val query = searchView.query.toString()
        resetFilters.isEnabled = adapter != null && NoirAppVisibility.hasActiveFilter(query, selectedOnly.isChecked)
        adapter?.setFilter(query, selectedOnly.isChecked)
    }

    private fun clearFilters() {
        if (!resetFilters.isEnabled) return
        // Both controls can fire listeners. Batch their changes, then refresh once.
        resettingFilters = true
        try {
            searchView.setQuery("", false)
            selectedOnly.isChecked = false
            // Preserve a valid D-pad focus destination before disabling the button.
            if (resetFilters.hasFocus()) selectedOnly.requestFocus()
        } finally {
            resettingFilters = false
        }
        applyFilter()
    }

    private fun loadApps() {
        progressBar.visibility = View.VISIBLE
        searchView.visibility = View.GONE
        selectedOnly.visibility = View.GONE
        resetFilters.visibility = View.GONE
        counts.visibility = View.GONE
        empty.visibility = View.GONE
        val context = requireContext().applicationContext
        val selected = prefs.getStringSet("selected_apps", emptySet()).orEmpty().toSet()
        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            try {
                val apps = withContext(Dispatchers.IO) { getInstalledApps(context, selected) }
                val loaded = AppSelectionAdapter(context, apps) { visible, total, selectedCount ->
                    counts.text = getString(R.string.noir_apps_counts, visible, total, selectedCount)
                    empty.setText(if (total == 0) R.string.noir_apps_none_available else R.string.noir_apps_no_matches)
                    empty.visibility = if (visible == 0) View.VISIBLE else View.GONE
                }
                adapter = loaded
                recyclerView.adapter = loaded
                applyFilter()
                searchView.visibility = View.VISIBLE
                selectedOnly.visibility = View.VISIBLE
                resetFilters.visibility = View.VISIBLE
                counts.visibility = View.VISIBLE
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                empty.setText(R.string.noir_apps_load_error)
                empty.visibility = View.VISIBLE
            } finally {
                if (owner.lifecycle.currentState != Lifecycle.State.DESTROYED) progressBar.visibility = View.GONE
            }
        }
    }

    private suspend fun getInstalledApps(context: Context, selectedApps: Set<String>): List<AppInfo> {
        val pm = context.packageManager
        return pm.getInstalledApplications(0)
            .filter { it.packageName != context.packageName }
            .map { app ->
                coroutineContext.ensureActive()
                createAppInfo(app, pm, selectedApps)
            }
            .sortedWith(compareBy({ !it.isSelected }, { it.appName.lowercase() }))
    }

    private fun createAppInfo(appInfo: ApplicationInfo, pm: PackageManager, selectedApps: Set<String>): AppInfo {
        val appName = try { pm.getApplicationLabel(appInfo).toString() } catch (_: Exception) { appInfo.packageName }
        return AppInfo(appName, appInfo.packageName, selectedApps.contains(appInfo.packageName), icon = null)
    }
}
