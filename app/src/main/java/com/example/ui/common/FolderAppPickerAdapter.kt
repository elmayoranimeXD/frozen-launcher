package com.example.ui.common

import android.content.res.ColorStateList
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.databinding.ItemFolderPickerRowBinding
import com.example.theme.ResolvedFrostTheme

data class FolderPickerRow(
    val app: AppEntryEntity,
    val isSelected: Boolean,
    val currentFolderName: String?
)

class FolderAppPickerAdapter(
    private val iconCache: AppIconCache,
    private var theme: ResolvedFrostTheme,
    private val onToggleRow: (String) -> Unit
) : ListAdapter<FolderPickerRow, FolderAppPickerAdapter.PickerViewHolder>(DiffCallback) {

    private val suspendedFilter = ColorMatrixColorFilter(
        ColorMatrix().apply { setSaturation(0.18f) }
    )

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long =
        currentList.getOrNull(position)?.app?.packageName?.hashCode()?.toLong() ?: RecyclerView.NO_ID

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PickerViewHolder {
        val binding = ItemFolderPickerRowBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PickerViewHolder(binding, iconCache, suspendedFilter, onToggleRow)
    }

    override fun onBindViewHolder(holder: PickerViewHolder, position: Int) {
        val item = currentList.getOrNull(position) ?: return
        holder.bind(item, theme)
    }

    class PickerViewHolder(
        private val binding: ItemFolderPickerRowBinding,
        private val iconCache: AppIconCache,
        private val suspendedFilter: ColorMatrixColorFilter,
        private val onToggleRow: (String) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundPackage: String? = null

        init {
            binding.root.setOnClickListener {
                boundPackage?.let(onToggleRow)
            }
        }

        fun bind(row: FolderPickerRow, theme: ResolvedFrostTheme) {
            val app = row.app
            boundPackage = app.packageName

            binding.tvPickerAppLabel.text = app.label
            binding.tvPickerAppLabel.setTextColor(theme.textColor)
            binding.tvPickerAppLabel.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD

            val metaParts = ArrayList<String>(2)
            if (app.isSuspended) metaParts.add("Congelada")
            if (!row.currentFolderName.isNullOrBlank()) metaParts.add("En: ${row.currentFolderName}")
            val metaText = if (metaParts.isEmpty()) app.packageName else metaParts.joinToString(" • ")
            binding.tvPickerAppMeta.text = metaText
            binding.tvPickerAppMeta.setTextColor(theme.textSecondaryColor)
            binding.tvPickerAppMeta.typeface = theme.typeface ?: Typeface.DEFAULT

            binding.cbPickerAppSelected.isChecked = row.isSelected
            binding.cbPickerAppSelected.buttonTintList = ColorStateList.valueOf(theme.accentColor)

            if (app.isSuspended) {
                binding.ivPickerAppIcon.colorFilter = suspendedFilter
                binding.ivPickerAppIcon.alpha = 0.65f
                binding.ivPickerFrozenBadge.visibility = View.VISIBLE
                binding.ivPickerFrozenBadge.imageTintList = ColorStateList.valueOf(theme.accentColor)
            } else {
                binding.ivPickerAppIcon.clearColorFilter()
                binding.ivPickerAppIcon.alpha = 1.0f
                binding.ivPickerFrozenBadge.visibility = View.GONE
            }
            iconCache.applyIconCornerOutline(binding.ivPickerAppIcon, theme.iconCornerRadiusDp)
            iconCache.bindIcon(binding.ivPickerAppIcon, app.packageName)
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<FolderPickerRow>() {
        override fun areItemsTheSame(oldItem: FolderPickerRow, newItem: FolderPickerRow): Boolean =
            oldItem.app.packageName == newItem.app.packageName

        override fun areContentsTheSame(oldItem: FolderPickerRow, newItem: FolderPickerRow): Boolean =
            oldItem == newItem
    }
}
