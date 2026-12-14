package com.example.ui.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.databinding.DialogFolderAddIconsBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.common.FolderAppPickerAdapter
import com.example.ui.common.FolderPickerRow
import com.example.ui.util.AppStateStyler
import com.example.ui.util.BlurHelper
import com.example.ui.util.concentricInnerRadiusDp
import com.example.ui.util.showFrostThemed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Collections

/**
 * Diálogos de edición para el widget Barra de apps (hasta 8 aplicaciones):
 * - Selector con buscador para añadir aplicaciones respetando el límite de 8.
 * - Lista con arrastre vertical (ItemTouchHelper) y botones para reordenar o quitar apps.
 */
object AppBarDialogsHelper {

    fun showAddAppsDialog(
        context: Context,
        currentPackages: List<String>,
        allApps: List<AppEntryEntity>,
        iconCache: AppIconCache,
        theme: ResolvedFrostTheme,
        onPackagesSelected: (List<String>) -> Unit
    ) {
        val currentClean = currentPackages.distinct().take(DesktopWidgetConfig.MAX_APP_BAR_APPS)
        val remaining = DesktopWidgetConfig.MAX_APP_BAR_APPS - currentClean.size
        if (remaining <= 0) {
            Toast.makeText(context, R.string.widget_app_bar_limit_reached, Toast.LENGTH_SHORT).show()
            return
        }

        val binding = DialogFolderAddIconsBinding.inflate(LayoutInflater.from(context))
        binding.switchHideInFolders.visibility = View.GONE

        val existingSet = currentClean.toSet()
        val newlySelected = LinkedHashSet<String>()
        var currentQuery = ""
        lateinit var adapter: FolderAppPickerAdapter

        val candidateApps = allApps
            .filter { !existingSet.contains(it.packageName) }
            .sortedBy { it.label.lowercase() }

        fun refreshList() {
            val q = currentQuery.lowercase()
            val rows = candidateApps.filter { entry ->
                q.isBlank() ||
                    entry.label.lowercase().contains(q) ||
                    entry.packageName.lowercase().contains(q)
            }.sortedWith(
                compareByDescending<AppEntryEntity> { newlySelected.contains(it.packageName) }
                    .thenBy { it.label.lowercase() }
            ).map { entry ->
                FolderPickerRow(
                    app = entry,
                    isSelected = newlySelected.contains(entry.packageName),
                    currentFolderName = null
                )
            }
            binding.tvPickerEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            adapter.submitList(rows)
        }

        adapter = FolderAppPickerAdapter(iconCache, theme) { pkg ->
            if (newlySelected.contains(pkg)) {
                newlySelected.remove(pkg)
                refreshList()
            } else if (currentClean.size + newlySelected.size >= DesktopWidgetConfig.MAX_APP_BAR_APPS) {
                Toast.makeText(context, R.string.widget_app_bar_limit_reached, Toast.LENGTH_SHORT).show()
            } else {
                newlySelected.add(pkg)
                refreshList()
            }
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
            .setTitle("Añadir apps (${currentClean.size}/${DesktopWidgetConfig.MAX_APP_BAR_APPS})")
            .setView(binding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                if (newlySelected.isNotEmpty()) {
                    val updated = (currentClean + newlySelected).take(DesktopWidgetConfig.MAX_APP_BAR_APPS)
                    onPackagesSelected(updated)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(theme)
    }

    fun showManageAppsDialog(
        context: Context,
        currentPackages: List<String>,
        appsByPkg: Map<String, AppEntryEntity>,
        iconCache: AppIconCache,
        theme: ResolvedFrostTheme,
        onSavePackages: (List<String>) -> Unit,
        onRequestAddApp: (List<String>) -> Unit
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val items = currentPackages
            .distinct()
            .filter { appsByPkg.containsKey(it) }
            .take(DesktopWidgetConfig.MAX_APP_BAR_APPS)
            .toMutableList()

        if (items.isEmpty()) {
            onRequestAddApp(emptyList())
            return
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        val hintView = TextView(context).apply {
            text = "Arrastra o usa los controles para reordenar (${items.size}/${DesktopWidgetConfig.MAX_APP_BAR_APPS})."
            setTextColor(theme.textSecondaryColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = theme.typeface ?: Typeface.DEFAULT
            setPadding(dp(4), 0, dp(4), dp(8))
        }
        root.addView(hintView)

        val recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(320)
            )
        }
        root.addView(recyclerView)

        lateinit var touchHelper: ItemTouchHelper
        lateinit var adapter: ReorderAdapter

        adapter = ReorderAdapter(
            packages = items,
            appsByPkg = appsByPkg,
            iconCache = iconCache,
            theme = theme,
            onStartDrag = { vh -> touchHelper.startDrag(vh) },
            onMoveUp = { idx ->
                if (idx > 0 && idx < items.size) {
                    Collections.swap(items, idx, idx - 1)
                    adapter.notifyItemMoved(idx, idx - 1)
                }
            },
            onRemove = { idx ->
                if (idx in items.indices) {
                    items.removeAt(idx)
                    adapter.notifyItemRemoved(idx)
                    hintView.text = "Arrastra o usa los controles para reordenar (${items.size}/${DesktopWidgetConfig.MAX_APP_BAR_APPS})."
                }
            }
        )

        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            override fun isLongPressDragEnabled(): Boolean = true

            override fun onMove(
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                Collections.swap(items, from, to)
                adapter.notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        })

        recyclerView.adapter = adapter
        touchHelper.attachToRecyclerView(recyclerView)

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.widget_app_bar_reorder)
            .setView(root)
            .setPositiveButton(R.string.save) { _, _ ->
                onSavePackages(items.toList())
            }
            .setNegativeButton(R.string.cancel, null)

        if (items.size < DesktopWidgetConfig.MAX_APP_BAR_APPS) {
            builder.setNeutralButton(R.string.widget_app_bar_add_app) { _, _ ->
                onRequestAddApp(items.toList())
            }
        }
        builder.showFrostThemed(theme)
    }

    private class ReorderAdapter(
        private val packages: MutableList<String>,
        private val appsByPkg: Map<String, AppEntryEntity>,
        private val iconCache: AppIconCache,
        private val theme: ResolvedFrostTheme,
        private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
        private val onMoveUp: (Int) -> Unit,
        private val onRemove: (Int) -> Unit
    ) : RecyclerView.Adapter<ReorderAdapter.Holder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val density = ctx.resources.displayMetrics.density
            fun dp(v: Int): Int = (v * density).roundToInt()

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(52)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val dragHandle = ImageView(ctx).apply {
                setImageResource(R.drawable.ic_sort)
                imageTintList = ColorStateList.valueOf(theme.textSecondaryColor)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                contentDescription = "Arrastrar para reordenar"
            }
            val icon = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
            }
            val label = TextView(ctx).apply {
                setTextColor(theme.textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val upBtn = ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_chevron_up)
                imageTintList = ColorStateList.valueOf(theme.textColor)
                val outVal = TypedValue()
                background = if (ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outVal, true)) {
                    androidx.core.content.ContextCompat.getDrawable(ctx, outVal.resourceId)
                } else {
                    null
                }
                contentDescription = "Subir"
            }
            val removeBtn = ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_delete)
                imageTintList = ColorStateList.valueOf(ColorUtils.blendARGB(theme.textColor, 0xFFE53935.toInt(), 0.55f))
                val outVal = TypedValue()
                background = if (ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outVal, true)) {
                    androidx.core.content.ContextCompat.getDrawable(ctx, outVal.resourceId)
                } else {
                    null
                }
                contentDescription = "Quitar"
            }

            row.addView(dragHandle, LinearLayout.LayoutParams(dp(40), dp(40)))
            row.addView(icon, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(10) })
            row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(upBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
            row.addView(removeBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
            return Holder(row, dragHandle, icon, label, upBtn, removeBtn)
        }

        override fun getItemCount(): Int = packages.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val pkg = packages.getOrNull(position) ?: return
            val entry = appsByPkg[pkg]
            holder.label.text = entry?.label ?: pkg
            val state = AppStateStyler.stateForApp(isSuspended = entry?.isSuspended == true)
            AppStateStyler.applyIconState(
                iconView = holder.icon,
                labelView = holder.label,
                state = state,
                theme = theme
            )
            iconCache.applyIconCornerOutline(holder.icon, theme.iconCornerRadiusDp)
            iconCache.bindIcon(holder.icon, pkg)

            holder.dragHandle.setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    onStartDrag(holder)
                }
                false
            }
            holder.upBtn.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onMoveUp(pos)
            }
            holder.removeBtn.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onRemove(pos)
            }
        }

        class Holder(
            itemView: View,
            val dragHandle: ImageView,
            val icon: ImageView,
            val label: TextView,
            val upBtn: ImageButton,
            val removeBtn: ImageButton
        ) : RecyclerView.ViewHolder(itemView)
    }

    private fun Float.roundToInt(): Int = kotlin.math.round(this).toInt()
}
