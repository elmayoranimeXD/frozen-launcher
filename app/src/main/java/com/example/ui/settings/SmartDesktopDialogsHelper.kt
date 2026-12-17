package com.example.ui.settings

import android.content.Context
import android.content.res.ColorStateList
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.R
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.databinding.DialogFolderAddIconsBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.common.FolderAppPickerAdapter
import com.example.ui.common.FolderPickerRow
import com.example.ui.util.BlurHelper
import com.example.ui.util.concentricInnerRadiusDp
import com.example.ui.util.showFrostThemed
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Diálogo buscable con casillas para gestionar la lista de apps excluidas del Escritorio inteligente.
 * Las apps marcadas nunca se registran ni se sugieren en Recientes, Más usadas o Sugeridas ahora.
 */
object SmartDesktopDialogsHelper {

    fun showExcludedAppsDialog(
        context: Context,
        currentExcluded: Set<String>,
        allApps: List<AppEntryEntity>,
        iconCache: AppIconCache,
        theme: ResolvedFrostTheme,
        onSaveExcluded: (Set<String>) -> Unit
    ) {
        val binding = DialogFolderAddIconsBinding.inflate(LayoutInflater.from(context))
        binding.switchHideInFolders.visibility = View.GONE

        val selected = LinkedHashSet<String>(currentExcluded)
        var currentQuery = ""
        lateinit var adapter: FolderAppPickerAdapter

        val sortedAll = allApps.sortedBy { it.label.lowercase() }

        fun refreshList() {
            val q = currentQuery.lowercase()
            val rows = sortedAll.filter { entry ->
                q.isBlank() ||
                    entry.label.lowercase().contains(q) ||
                    entry.packageName.lowercase().contains(q)
            }.sortedWith(
                compareByDescending<AppEntryEntity> { selected.contains(it.packageName) }
                    .thenBy { it.label.lowercase() }
            ).map { entry ->
                FolderPickerRow(
                    app = entry,
                    isSelected = selected.contains(entry.packageName),
                    currentFolderName = if (selected.contains(entry.packageName)) "Excluida" else null
                )
            }
            binding.tvPickerEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            adapter.submitList(rows)
        }

        adapter = FolderAppPickerAdapter(iconCache, theme) { pkg ->
            if (selected.contains(pkg)) {
                selected.remove(pkg)
            } else {
                selected.add(pkg)
            }
            refreshList()
        }

        binding.rvPickerApps.apply {
            layoutManager = LinearLayoutManager(context)
            this.adapter = adapter
            setItemViewCacheSize(24)
        }

        BlurHelper.applyThemedSurfaceCard(
            view = binding.llPickerSearchCard,
            surfaceColor = theme.surfaceColor,
            outlineColor = theme.outlineColor,
            cornerRadiusDp = concentricInnerRadiusDp(theme.floatingFolderCornerRadiusDp, 16f).coerceAtLeast(12f),
            alpha = maxOf(theme.settingsAlpha, 195).coerceIn(0, 255),
            borderWidthDp = 1f,
            isDark = theme.isDark
        )
        binding.ivPickerSearchIcon.imageTintList = ColorStateList.valueOf(theme.textSecondaryColor)
        binding.etPickerSearch.setTextColor(theme.textColor)
        binding.etPickerSearch.setHintTextColor(theme.textSecondaryColor)
        binding.tvPickerEmpty.setTextColor(theme.textSecondaryColor)
        binding.btnClearPickerSearch.imageTintList = ColorStateList.valueOf(theme.textColor)

        binding.etPickerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentQuery = s?.toString()?.trim().orEmpty()
                binding.btnClearPickerSearch.visibility =
                    if (currentQuery.isEmpty()) View.GONE else View.VISIBLE
                refreshList()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.btnClearPickerSearch.setOnClickListener {
            binding.etPickerSearch.setText("")
        }

        refreshList()

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.smart_desktop_excluded_dialog_title)
            .setMessage(R.string.smart_desktop_excluded_dialog_subtitle)
            .setView(binding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                onSaveExcluded(selected.toSet())
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(theme)
    }
}
