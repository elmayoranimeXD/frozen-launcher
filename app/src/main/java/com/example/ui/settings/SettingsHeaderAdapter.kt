package com.example.ui.settings

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.databinding.ItemSettingsHeaderBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.BlurHelper

/**
 * Adaptador de 1 elemento para las tarjetas superiores de Ajustes dentro del ConcatAdapter,
 * permitiendo que las 200+ filas de "Apps en auto-suspensión" se virtualicen de verdad
 * en el mismo RecyclerView sin usar NestedScrollView.
 */
class SettingsHeaderAdapter : RecyclerView.Adapter<SettingsHeaderAdapter.HeaderViewHolder>() {

    var onHeaderCreatedListener: ((ItemSettingsHeaderBinding) -> Unit)? = null
    var onHeaderBindListener: ((ItemSettingsHeaderBinding) -> Unit)? = null

    var currentBinding: ItemSettingsHeaderBinding? = null
        private set

    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()

    init {
        setHasStableIds(true)
    }

    override fun getItemCount(): Int = 1

    override fun getItemId(position: Int): Long = -1L

    fun updateTheme(theme: ResolvedFrostTheme) {
        currentTheme = theme
        currentBinding?.let { applyThemeToBinding(it, theme) }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HeaderViewHolder {
        val binding = ItemSettingsHeaderBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        applyThemeToBinding(binding, currentTheme)
        currentBinding = binding
        onHeaderCreatedListener?.invoke(binding)
        return HeaderViewHolder(binding)
    }

    override fun onBindViewHolder(holder: HeaderViewHolder, position: Int) {
        currentBinding = holder.binding
        applyThemeToBinding(holder.binding, currentTheme)
        onHeaderBindListener?.invoke(holder.binding)
    }

    private fun applyThemeToBinding(binding: ItemSettingsHeaderBinding, theme: ResolvedFrostTheme) {
        listOf(
            binding.cardEmergency,
            binding.cardAppearance,
            binding.cardThemes,
            binding.cardDesktopGrid,
            binding.cardOrganization,
            binding.cardExecutor,
            binding.cardSafety,
            binding.cardCrashReports,
            binding.cardSuspendListHeader
        ).forEach {
            BlurHelper.applyThemedSurfaceCard(
                view = it,
                surfaceColor = theme.cardSurfaceColor,
                outlineColor = theme.outlineColor,
                cornerRadiusDp = theme.folderCornerRadiusDp,
                alpha = theme.settingsAlpha
            )
        }

        val regularTf = theme.typeface ?: Typeface.DEFAULT
        val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD

        binding.tvDesktopGridSummary.setTextColor(theme.textSecondaryColor)
        binding.tvDesktopGridSummary.typeface = regularTf

        binding.tvSuspendedCountInfo.setTextColor(theme.textSecondaryColor)
        binding.tvSuspendedCountInfo.typeface = regularTf

        binding.tvBlurSupportHint.setTextColor(theme.textSecondaryColor)
        binding.tvBlurSupportHint.typeface = regularTf

        binding.tvPerformanceHint.setTextColor(theme.textSecondaryColor)
        binding.tvPerformanceHint.typeface = regularTf

        binding.tvTextScaleValue.setTextColor(theme.accentColor)
        binding.tvTextScaleValue.typeface = boldTf
        binding.sliderDesktopTextScale.thumbTintList = ColorStateList.valueOf(theme.accentColor)
        binding.sliderDesktopTextScale.trackActiveTintList = ColorStateList.valueOf(theme.accentColor)

        binding.tvDefaultFolderSizeLabel.setTextColor(theme.textColor)
        binding.tvDefaultFolderSizeLabel.typeface = regularTf
        binding.tvFolderTitleScaleLabel.setTextColor(theme.textColor)
        binding.tvFolderTitleScaleLabel.typeface = regularTf
        binding.tvFolderTitleScaleValue.setTextColor(theme.accentColor)
        binding.tvFolderTitleScaleValue.typeface = boldTf
        binding.sliderFolderTitleScale.thumbTintList = ColorStateList.valueOf(theme.accentColor)
        binding.sliderFolderTitleScale.trackActiveTintList = ColorStateList.valueOf(theme.accentColor)

        binding.tvActiveThemeSummary.setTextColor(theme.textColor)
        binding.tvActiveThemeSummary.typeface = boldTf
        binding.tvThemePssStats.setTextColor(theme.textSecondaryColor)
        binding.tvThemePssStats.typeface = regularTf

        binding.tvExecutorStatusBanner.setTextColor(theme.textColor)
        binding.tvExecutorStatusBanner.typeface = regularTf
        binding.tvAccessibilityStatus.setTextColor(theme.textSecondaryColor)
        binding.tvAccessibilityStatus.typeface = regularTf

        binding.tvCrashReportsSummary.setTextColor(theme.textSecondaryColor)
        binding.tvCrashReportsSummary.typeface = regularTf

        binding.tvSuspendListCount.setTextColor(theme.textSecondaryColor)
        binding.tvSuspendListCount.typeface = regularTf
        binding.tvSuspendListEmpty.setTextColor(theme.textSecondaryColor)
        binding.tvSuspendListEmpty.typeface = regularTf
        binding.etSuspendSearch.setTextColor(theme.textColor)
        binding.etSuspendSearch.setHintTextColor(theme.textSecondaryColor)
        binding.etSuspendSearch.typeface = regularTf

        binding.tvScreenOffTimingLabel.setTextColor(theme.textColor)
        binding.tvScreenOffTimingLabel.typeface = regularTf

        listOf(
            binding.switchBlur,
            binding.switchHaptics,
            binding.switchAllowWidgetOverlap,
            binding.switchAllowSystemApps
        ).forEach { sw ->
            sw.setTextColor(theme.textColor)
            sw.typeface = regularTf
        }
    }

    override fun onViewRecycled(holder: HeaderViewHolder) {
        if (currentBinding === holder.binding) {
            currentBinding = null
        }
        super.onViewRecycled(holder)
    }

    fun clearReferences() {
        onHeaderCreatedListener = null
        onHeaderBindListener = null
        currentBinding = null
    }

    class HeaderViewHolder(
        val binding: ItemSettingsHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root)
}
