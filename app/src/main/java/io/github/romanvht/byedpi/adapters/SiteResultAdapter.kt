package io.github.romanvht.byedpi.adapters

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.SiteResult
import io.github.romanvht.byedpi.utility.formatTestResult

class SiteResultAdapter : RecyclerView.Adapter<SiteResultAdapter.SiteViewHolder>() {

    private val sites = mutableListOf<SiteResult>()

    class SiteViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val siteTextView: TextView = view.findViewById(R.id.siteTextView)
        val resultTextView: TextView = view.findViewById(R.id.siteResultTextView)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SiteViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_site_result, parent, false)
        return SiteViewHolder(view)
    }

    override fun onBindViewHolder(holder: SiteViewHolder, position: Int) {
        val site = sites[position]
        holder.siteTextView.text = site.site
        val ctx = holder.itemView.context
        val summary = ctx.formatTestResult(site.successCount, site.totalCount, site.responseTimeMs)
        holder.resultTextView.text = site.httpCodes?.let { codes ->
            summary + " · " + ctx.getString(R.string.noir_http_codes, codes.joinToString(", ").ifEmpty { "—" })
        } ?: summary
    }

    override fun getItemCount(): Int {
        return sites.size
    }

    @SuppressLint("NotifyDataSetChanged")
    fun updateSites(newSites: List<SiteResult>) {
        sites.clear()
        sites.addAll(newSites)
        notifyDataSetChanged()
    }
}
