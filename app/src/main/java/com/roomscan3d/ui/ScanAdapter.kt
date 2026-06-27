package com.roomscan3d.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.roomscan3d.R
import com.roomscan3d.data.ScanItem
import com.roomscan3d.data.ScanType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScanAdapter(
    private val onOpen: (ScanItem) -> Unit,
    private val onShare: (ScanItem) -> Unit,
    private val onDelete: (ScanItem) -> Unit
) : RecyclerView.Adapter<ScanAdapter.VH>() {

    private val items = mutableListOf<ScanItem>()
    private val dateFmt = SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())

    fun submit(newItems: List<ScanItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_scan, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.name.text = dateFmt.format(Date(item.dateMillis))
        val ctx = holder.itemView.context
        if (item.type == ScanType.PANO) {
            holder.thumb.setImageResource(R.drawable.ic_panorama)
            holder.thumb.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.blue))
            holder.meta.text = "360° photo · ${formatSize(item.sizeBytes)}"
        } else {
            holder.thumb.setImageResource(R.drawable.ic_layers)
            holder.thumb.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.accent))
            holder.meta.text = "${formatCount(item.pointCount)} points · ${formatSize(item.sizeBytes)}"
        }
        holder.share.setOnClickListener { onShare(item) }
        holder.delete.setOnClickListener { onDelete(item) }
        holder.itemView.setOnClickListener { onOpen(item) }
    }

    override fun getItemCount() = items.size

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumbIcon)
        val name: TextView = v.findViewById(R.id.scanName)
        val meta: TextView = v.findViewById(R.id.scanMeta)
        val share: ImageButton = v.findViewById(R.id.shareBtn)
        val delete: ImageButton = v.findViewById(R.id.deleteBtn)
    }

    private fun formatCount(n: Int): String = String.format(Locale.US, "%,d", n)

    private fun formatSize(bytes: Long): String {
        val kb = bytes / 1024.0
        return if (kb < 1024) String.format(Locale.US, "%.0f KB", kb)
        else String.format(Locale.US, "%.1f MB", kb / 1024.0)
    }
}
