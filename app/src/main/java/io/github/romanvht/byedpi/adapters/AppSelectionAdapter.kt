package io.github.romanvht.byedpi.adapters

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.AppInfo
import io.github.romanvht.byedpi.data.NoirAppVisibility
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppSelectionAdapter(
    context: Context,
    allApps: List<AppInfo>,
    private val onCountsChanged: (visible: Int, total: Int, selected: Int) -> Unit
) : RecyclerView.Adapter<AppSelectionAdapter.ViewHolder>() {

    private val context = context.applicationContext
    private val pm = context.packageManager
    private val originalApps: List<AppInfo> = allApps
    private val filteredApps: MutableList<AppInfo> = allApps.toMutableList()
    private val adapterScope = CoroutineScope(Dispatchers.Main + Job())
    private var selectedOnly = false

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val appIcon: ImageView = view.findViewById(R.id.appIcon)
        val appName: TextView = view.findViewById(R.id.appName)
        val appPackageName: TextView = view.findViewById(R.id.appPackageName)
        val appCheckBox: CheckBox = view.findViewById(R.id.appCheckBox)
        var iconLoadJob: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.app_selection_item, parent, false)
        val holder = ViewHolder(view)

        holder.itemView.setOnClickListener {
            val position = holder.bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) {
                val app = filteredApps[position]
                app.isSelected = !app.isSelected
                updateSelectedApps()
                if (selectedOnly && !app.isSelected) {
                    filteredApps.removeAt(position)
                    notifyItemRemoved(position)
                } else notifyItemChanged(position)
                reportCounts()
            }
        }

        return holder
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val app = filteredApps[position]

        if (app.appName == app.packageName) {
            holder.appName.text = app.packageName
            holder.appPackageName.visibility = View.GONE
        } else {
            holder.appName.text = app.appName
            holder.appPackageName.text = app.packageName
            holder.appPackageName.visibility = View.VISIBLE
        }

        holder.appCheckBox.isChecked = app.isSelected

        holder.iconLoadJob?.cancel()

        if (app.icon != null) {
            holder.appIcon.setImageDrawable(app.icon)
        } else {
            holder.appIcon.setImageDrawable(pm.defaultActivityIcon)

            holder.iconLoadJob = adapterScope.launch {
                val icon = withContext(Dispatchers.IO) {
                    try {
                        pm.getApplicationIcon(app.packageName)
                    } catch (_: Exception) {
                        null
                    }
                }

                if (icon != null) {
                    app.icon = icon
                    holder.appIcon.setImageDrawable(icon)
                }
            }
        }
    }

    override fun getItemCount(): Int {
        return filteredApps.size
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.iconLoadJob?.cancel()
    }

    /** Main-thread view filtering; no async results may arrive out of order. */
    @SuppressLint("NotifyDataSetChanged")
    fun setFilter(query: String, selectedOnly: Boolean) {
        this.selectedOnly = selectedOnly
        filteredApps.clear()
        filteredApps.addAll(originalApps.filter {
            NoirAppVisibility.matches(it.appName, it.packageName, it.isSelected, query, selectedOnly)
        })
        notifyDataSetChanged()
        reportCounts()
    }

    private fun reportCounts() = onCountsChanged(
        filteredApps.size, originalApps.size, originalApps.count { it.isSelected }
    )

    fun close() { adapterScope.cancel() }

    private fun getAllSelectedPackages(): Set<String> {
        return originalApps.filter { it.isSelected }.map { it.packageName }.toSet()
    }

    private fun updateSelectedApps() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val selectedApps = getAllSelectedPackages()
        prefs.edit { putStringSet("selected_apps", selectedApps) }
    }
}