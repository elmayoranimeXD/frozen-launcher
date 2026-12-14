package com.example.ui.common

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
import com.example.ui.util.BlurHelper
import com.example.ui.util.concentricInnerRadiusDp
import com.example.ui.util.showFrostThemed
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Selector múltiple con casillas para "Añadir iconos" dentro de una carpeta abierta.
 * Incluye buscador, insignia visual de congeladas y opción "Ocultar iconos que ya están en carpetas".
 */
object FolderAddIconsDialogHelper {

    fun show(
        context: Context,
        folderName: String,
        folderId: String,
        allApps: List<AppEntryEntity>,
        folderNamesById: Map<String, String>,
        iconCache: AppIconCache,
        theme: ResolvedFrostTheme,
        onApplySelection: (Set<String>) -> Unit
    ) {
        val binding = DialogFolderAddIconsBinding.inflate(LayoutInflater.from(context))
        val selected = LinkedHashSet<String>()
        allApps.filterTo(LinkedHashSet()) { it.folderId == folderId }.forEach {
            selected.add(it.packageName)
        }

        var currentQuery = ""
        var hideAppsInOtherFolders = false
        lateinit var adapter: FolderAppPickerAdapter

        fun refreshList() {
            val q = currentQuery.lowercase()
            val filtered = allApps.filter { entry ->
                val matchesQuery = q.isBlank() ||
                    entry.label.lowercase().contains(q) ||
                    entry.packageName.lowercase().contains(q)
                if (!matchesQuery) return@filter false

                if (hideAppsInOtherFolders) {
                    val inOtherFolder = entry.folderId.isNotBlank() &&
                        entry.folderId != folderId &&
                        !selected.contains(entry.packageName)
                    !inOtherFolder
                } else {
                    true
                }
            }.sortedWith(
                compareByDescending<AppEntryEntity> { selected.contains(it.packageName) }
                    .thenBy { it.label.lowercase() }
            ).map { entry ->
                val currentFolderLabel = if (entry.folderId.isNotBlank() && entry.folderId != folderId) {
                    folderNamesById[entry.folderId] ?: "Otra carpeta"
                } else {
                    null
                }
                FolderPickerRow(
                    app = entry,
                    isSelected = selected.contains(entry.packageName),
                    currentFolderName = currentFolderLabel
                )
            }

            binding.tvPickerEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
            adapter.submitList(filtered)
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
        binding.switchHideInFolders.setTextColor(theme.textColor)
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

        binding.switchHideInFolders.setOnCheckedChangeListener { _, isChecked ->
            hideAppsInOtherFolders = isChecked
            refreshList()
        }

        refreshList()

        MaterialAlertDialogBuilder(context)
            .setTitle("Añadir iconos a \"$folderName\"")
            .setView(binding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                onApplySelection(selected.toSet())
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(theme)
    }
}
