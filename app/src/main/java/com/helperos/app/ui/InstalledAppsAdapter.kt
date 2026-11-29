package com.helperos.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.helperos.app.databinding.ItemAppEntryBinding
import com.helperos.app.launcher.LauncherRepository
import com.helperos.app.model.InstalledAppInfo

class InstalledAppsAdapter(
    private val launcherRepository: LauncherRepository,
    private val onAppClick: (InstalledAppInfo) -> Unit
) : RecyclerView.Adapter<InstalledAppsAdapter.AppViewHolder>() {

    private val allApps = mutableListOf<InstalledAppInfo>()
    private val filteredApps = mutableListOf<InstalledAppInfo>()

    fun submitApps(apps: List<InstalledAppInfo>) {
        allApps.clear()
        allApps.addAll(apps)
        filter("")
    }

    fun filter(query: String) {
        val clean = query.trim().lowercase()
        filteredApps.clear()
        if (clean.isEmpty()) {
            filteredApps.addAll(allApps)
        } else {
            filteredApps.addAll(
                allApps.filter {
                    it.label.lowercase().contains(clean) || it.packageName.lowercase().contains(clean)
                }
            )
        }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAppEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val item = filteredApps[position]
        holder.binding.tvAppLabel.text = item.label
        holder.binding.tvAppPackage.text = item.packageName
        holder.binding.ivAppIcon.setImageDrawable(launcherRepository.loadAppIcon(item.packageName))
        holder.binding.root.setOnClickListener { onAppClick(item) }
    }

    override fun getItemCount(): Int = filteredApps.size

    class AppViewHolder(val binding: ItemAppEntryBinding) : RecyclerView.ViewHolder(binding.root)
}
