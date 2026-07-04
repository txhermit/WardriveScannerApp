package com.wardrive.scanner

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.wardrive.scanner.data.WifiScan
import com.wardrive.scanner.databinding.ItemScanBinding

class ScanAdapter : ListAdapter<WifiScan, ScanAdapter.ViewHolder>(DiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemScanBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(private val binding: ItemScanBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(scan: WifiScan) {
            binding.tvSsid.text = scan.ssid
            binding.tvBssid.text = scan.bssid
            binding.tvChannel.text = "CH:${scan.channel}"
            binding.tvSecurity.text = scan.security
            binding.tvRssi.text = "${scan.signalLevel} dBm"
            binding.tvLocation.text = when {
                scan.latitude != null && scan.longitude != null ->
                    "%.5f, %.5f".format(scan.latitude, scan.longitude)
                else -> "No GPS"
            }
            binding.tvSeen.text = "${scan.timesSeen}x"

            val colorRes = when (scan.security) {
                "OPEN" -> R.color.open_network
                "WEP" -> R.color.wep_network
                else -> R.color.secure_network
            }
            binding.tvSecurity.setTextColor(ContextCompat.getColor(binding.root.context, colorRes))
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<WifiScan>() {
        override fun areItemsTheSame(old: WifiScan, new: WifiScan) = old.bssid == new.bssid
        override fun areContentsTheSame(old: WifiScan, new: WifiScan) = old == new
    }
}
