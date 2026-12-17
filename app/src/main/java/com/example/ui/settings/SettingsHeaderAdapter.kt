package com.example.ui.settings

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.example.databinding.ItemSettingsHeaderBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.concentricInnerRadiusDp
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup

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
            binding.cardSmartDesktop,
            binding.cardPrivacy,
            binding.cardControlPanel,
            binding.cardOrganization,
            binding.cardExecutor,
            binding.cardSafety,
            binding.cardCrashReports,
            binding.cardSuspendListHeader
        ).forEach {
            BlurHelper.applyGlassSurface(
                view = it,
                theme = theme,
                cornerRadiusDp = theme.folderCornerRadiusDp,
                alpha = theme.settingsAlpha,
                shadowElevationDp = 4f,
                tier = GlassSurfaceTier.BASE
            )
        }

        val innerRadius = concentricInnerRadiusDp(theme.folderCornerRadiusDp, 16f).coerceAtLeast(10f)
        BlurHelper.applyThemedSurfaceCard(
            view = binding.llSuspendSearchBar,
            surfaceColor = theme.surfaceColor,
            outlineColor = theme.outlineColor,
            cornerRadiusDp = innerRadius,
            alpha = maxOf(theme.settingsAlpha, 195).coerceIn(0, 255),
            borderWidthDp = 1f,
            isDark = theme.isDark
        )
        binding.ivSuspendSearchIcon.imageTintList = ColorStateList.valueOf(theme.textSecondaryColor)
        binding.btnClearSuspendSearch.imageTintList = ColorStateList.valueOf(theme.textColor)

        BlurHelper.applyThemedSurfaceCard(
            view = binding.layoutSafeModeCard,
            surfaceColor = ColorUtils.blendARGB(theme.surfaceColor, 0xFFB00020.toInt(), if (theme.isDark) 0.25f else 0.12f),
            outlineColor = ColorUtils.setAlphaComponent(0xFFD32F2F.toInt(), 120),
            cornerRadiusDp = innerRadius,
            alpha = 235,
            borderWidthDp = 1f,
            isDark = theme.isDark
        )

        BlurHelper.applyThemedSurfaceCard(
            view = binding.layoutPrivacySystemNotice,
            surfaceColor = ColorUtils.blendARGB(theme.surfaceColor, theme.accentColor, if (theme.isDark) 0.16f else 0.10f),
            outlineColor = ColorUtils.setAlphaComponent(theme.accentColor, 115),
            cornerRadiusDp = innerRadius,
            alpha = maxOf(theme.settingsAlpha, 210).coerceIn(0, 255),
            borderWidthDp = 1f,
            isDark = theme.isDark
        )
        binding.ivPrivacyNoticeIcon.imageTintList = ColorStateList.valueOf(theme.accentColor)

        val regularTf = theme.typeface ?: Typeface.DEFAULT
        val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD
        val captionSp = (FrostTypographySp.CAPTION * theme.textScale).coerceIn(10f, 16f)

        binding.tvDesktopGridSummary.setTextColor(theme.textSecondaryColor)
        binding.tvDesktopGridSummary.typeface = regularTf

        binding.tvSmartDesktopSubtitle.setTextColor(theme.textSecondaryColor)
        binding.tvSmartDesktopSubtitle.typeface = regularTf
        binding.tvSmartExcludedSummary.setTextColor(theme.textSecondaryColor)
        binding.tvSmartExcludedSummary.typeface = regularTf

        binding.tvPrivacySystemNotice.setTextColor(theme.textColor)
        binding.tvPrivacySystemNotice.typeface = boldTf
        binding.tvUnlockTimeoutLabel.setTextColor(theme.textColor)
        binding.tvUnlockTimeoutLabel.typeface = regularTf
        binding.tvPrivateGestureLabel.setTextColor(theme.textColor)
        binding.tvPrivateGestureLabel.typeface = regularTf
        binding.tvHideLabelsScopeLabel.setTextColor(theme.textSecondaryColor)
        binding.tvHideLabelsScopeLabel.typeface = regularTf
        binding.tvQuickPrivacyModeHint.setTextColor(theme.textSecondaryColor)
        binding.tvQuickPrivacyModeHint.typeface = regularTf

        binding.tvControlPanelGestureLabel.setTextColor(theme.textColor)
        binding.tvControlPanelGestureLabel.typeface = regularTf
        binding.tvControlPanelGestureHint.setTextColor(theme.textSecondaryColor)
        binding.tvControlPanelGestureHint.typeface = regularTf

        binding.tvSuspendedCountInfo.setTextColor(theme.textSecondaryColor)
        binding.tvSuspendedCountInfo.typeface = regularTf

        binding.tvBlurSupportHint.setTextColor(theme.textSecondaryColor)
        binding.tvBlurSupportHint.typeface = regularTf
        binding.tvBlurSupportHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, captionSp)

        binding.tvPerformanceHint.setTextColor(theme.textSecondaryColor)
        binding.tvPerformanceHint.typeface = regularTf
        binding.tvPerformanceHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, captionSp)

        binding.tvTextScaleValue.setTextColor(theme.accentColor)
        binding.tvTextScaleValue.typeface = boldTf
        styleSlider(binding.sliderDesktopTextScale, theme)

        binding.tvDefaultFolderSizeLabel.setTextColor(theme.textColor)
        binding.tvDefaultFolderSizeLabel.typeface = regularTf
        binding.tvFolderTitleScaleLabel.setTextColor(theme.textColor)
        binding.tvFolderTitleScaleLabel.typeface = regularTf
        binding.tvFolderTitleScaleValue.setTextColor(theme.accentColor)
        binding.tvFolderTitleScaleValue.typeface = boldTf
        styleSlider(binding.sliderFolderTitleScale, theme)

        binding.tvActiveThemeSummary.setTextColor(theme.textColor)
        binding.tvActiveThemeSummary.typeface = boldTf
        binding.tvThemePssStats.setTextColor(theme.textSecondaryColor)
        binding.tvThemePssStats.typeface = regularTf
        binding.tvThemePssStats.setTextSize(TypedValue.COMPLEX_UNIT_SP, captionSp)

        binding.tvScrimIntensityLabel.setTextColor(theme.textColor)
        binding.tvScrimIntensityLabel.typeface = regularTf
        binding.tvScrimIntensityValue.setTextColor(theme.accentColor)
        binding.tvScrimIntensityValue.typeface = boldTf
        styleSlider(binding.sliderWallpaperScrimIntensity, theme)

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

        val switchThumb = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                if (theme.isDark) 0xFF0A121C.toInt() else 0xFFFFFFFF.toInt(),
                ColorUtils.blendARGB(theme.textSecondaryColor, theme.surfaceColor, 0.25f)
            )
        )
        val switchTrack = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                theme.accentColor,
                ColorUtils.setAlphaComponent(theme.outlineColor, if (theme.isDark) 80 else 95)
            )
        )
        listOf(
            binding.switchBlur,
            binding.switchHaptics,
            binding.switchAllowWidgetOverlap,
            binding.switchSmartDesktopEnabled,
            binding.switchHideAppLabels,
            binding.switchQuickPrivacyMode,
            binding.switchAllowSystemApps
        ).forEach { sw ->
            sw.setTextColor(theme.textColor)
            sw.typeface = regularTf
            sw.thumbTintList = switchThumb
            sw.trackTintList = switchTrack
        }

        val chipBg = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 52 else 36),
                ColorUtils.setAlphaComponent(theme.surfaceColor, if (theme.isDark) 130 else 170)
            )
        )
        val chipStroke = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(theme.accentColor, theme.outlineColor)
        )
        val chipText = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(theme.accentColor, theme.textColor)
        )
        listOf(
            binding.chipGroupTheme,
            binding.chipGroupPerformanceProfile,
            binding.chipGroupDesktopCols,
            binding.chipGroupDesktopRows,
            binding.chipGroupDefaultFolderSize,
            binding.chipGroupUnlockTimeout,
            binding.chipGroupPrivateGesture,
            binding.chipGroupHideLabelsScope,
            binding.chipGroupControlPanelGesture,
            binding.chipGroupExecutor,
            binding.chipGroupMethod,
            binding.chipGroupDefaultTiming,
            binding.chipGroupScreenOffTiming
        ).forEach { group ->
            styleChipGroup(group, chipBg, chipStroke, chipText, regularTf)
        }

        val tonalBg = ColorStateList.valueOf(ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 44 else 32))
        val accentTint = ColorStateList.valueOf(theme.accentColor)
        val outlineTint = ColorStateList.valueOf(theme.outlineColor)
        listOf(
            binding.btnSettingsUnsuspendAll,
            binding.btnImportThemeZip,
            binding.btnImportThemeJson,
            binding.btnCopyAiInstructions,
            binding.btnSettingsPrivateSpace,
            binding.btnSettingsOpenControlPanel,
            binding.btnGrantShizuku,
            binding.btnImportDisabledApps,
            binding.btnExitSafeMode,
            binding.btnAddAppToSuspendList
        ).forEach { btn ->
            btn.typeface = boldTf
            btn.backgroundTintList = tonalBg
            btn.setTextColor(theme.textColor)
            btn.iconTint = accentTint
        }
        listOf(
            binding.btnOpenOptimizationCenter,
            binding.btnExportCurrentTheme,
            binding.btnPickThemeBackground,
            binding.btnShareThemeTemplate,
            binding.btnOpenStyleGallery,
            binding.btnSmartExcludedApps,
            binding.btnClearSmartHistory,
            binding.btnSettingsLockedFolders,
            binding.btnSettingsAddPrivateWidget,
            binding.btnSettingsAddControlWidget,
            binding.btnSettingsReorganize,
            binding.btnOpenAccessibility,
            binding.btnOpenExactAlarms,
            binding.btnViewBlocklist,
            binding.btnDeleteAllReports,
            binding.btnToggleMultiSelect
        ).forEach { btn ->
            styleOutlinedButton(btn, theme, boldTf, outlineTint, accentTint)
        }
    }

    private fun styleSlider(slider: com.google.android.material.slider.Slider, theme: ResolvedFrostTheme) {
        val accentTint = ColorStateList.valueOf(theme.accentColor)
        slider.thumbTintList = accentTint
        slider.trackActiveTintList = accentTint
        slider.trackInactiveTintList = ColorStateList.valueOf(
            ColorUtils.setAlphaComponent(theme.outlineColor, if (theme.isDark) 78 else 96)
        )
        slider.haloTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(theme.accentColor, 48))
    }

    private fun styleChipGroup(
        group: ChipGroup,
        bg: ColorStateList,
        stroke: ColorStateList,
        text: ColorStateList,
        tf: Typeface
    ) {
        for (i in 0 until group.childCount) {
            val chip = group.getChildAt(i) as? Chip ?: continue
            chip.chipBackgroundColor = bg
            chip.chipStrokeColor = stroke
            chip.setTextColor(text)
            chip.checkedIconTint = text
            chip.typeface = tf
        }
    }

    private fun styleOutlinedButton(
        btn: MaterialButton,
        theme: ResolvedFrostTheme,
        tf: Typeface,
        outlineTint: ColorStateList,
        accentTint: ColorStateList
    ) {
        btn.typeface = tf
        btn.strokeColor = outlineTint
        btn.setTextColor(theme.textColor)
        btn.iconTint = accentTint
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
