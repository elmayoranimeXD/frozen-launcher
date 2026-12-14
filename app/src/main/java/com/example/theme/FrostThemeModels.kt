package com.example.theme

import android.graphics.Typeface
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.ThemeMode
import java.io.File

sealed interface ThemeColorSource {
    data object Wallpaper : ThemeColorSource
    data class Fixed(val argb: Int) : ThemeColorSource
}

data class ThemeColorsSpec(
    val accent: ThemeColorSource = ThemeColorSource.Wallpaper,
    val surface: ThemeColorSource = ThemeColorSource.Wallpaper,
    val text: ThemeColorSource = ThemeColorSource.Wallpaper,
    val scrim: ThemeColorSource = ThemeColorSource.Wallpaper,
    val folderBorder: ThemeColorSource? = null,
    val glassBorder: ThemeColorSource? = null,
    val appBarTint: ThemeColorSource? = null
)

data class ThemeTransparencySpec(
    val dock: Float = 0.18f,
    val drawer: Float = 0.24f,
    val settings: Float = 0.16f,
    val folders: Float = 0.20f,
    val widgets: Float? = null
)

data class ThemeBlurSpec(
    val enabled: Boolean = true,
    val maxRadiusPx: Int = 56
)

data class ThemeShapesSpec(
    val iconCornerRadiusDp: Float = 14f,
    val folderCornerRadiusDp: Float = 24f,
    val dockCornerRadiusDp: Float = 26f,
    val floatingFolderCornerRadiusDp: Float? = null,
    val widgetCornerRadiusDp: Float? = null,
    val appBarCornerRadiusDp: Float? = null,
    val folderBorderWidthDp: Float = 1.2f,
    val glassBorderWidthDp: Float = 1.25f,
    val glassGlow: Float = 0.55f,
    val glassShadowAlpha: Float = 0.26f
)

data class ThemeWidgetsSpec(
    val style: String = STYLE_GLASS
) {
    companion object {
        const val STYLE_GLASS = "glass"
        const val STYLE_SOLID = "solid"
        const val STYLE_MINIMAL = "minimal"
    }
}

data class ThemeTypographySpec(
    val fontFile: String? = null,
    val textScale: Float = 1.0f
)

data class ThemeAnimationsSpec(
    val profile: PerformanceProfile = PerformanceProfile.BALANCED,
    val drawerDurationMs: Int = 220,
    val folderDurationMs: Int = 190,
    val launchDurationMs: Int = 200,
    val folderOpenStyle: String = STYLE_EXPAND,
    val folderOpenDurationMs: Int? = null
) {
    companion object {
        const val STYLE_EXPAND = "expand"
        const val STYLE_SPRING = "spring"
        const val STYLE_FADE = "fade"
    }
}

data class ThemeBackgroundSpec(
    val imageFile: String? = null,
    val scaleType: String = SCALE_CENTER_CROP,
    val focusX: Float = 0.5f,
    val focusY: Float = 0.5f
) {
    companion object {
        const val SCALE_CENTER_CROP = "centerCrop"
        const val SCALE_FIT_CENTER = "fitCenter"
    }
}

data class ThemeIconsSpec(
    val glassGrain: Float = 0.03f
)

data class BackgroundBandLuminance(
    val top: Float = 0.5f,
    val middle: Float = 0.5f,
    val bottom: Float = 0.5f,
    val isCustomBackground: Boolean = false
) {
    fun forNormalizedY(y: Float): Float {
        val clamped = y.coerceIn(0f, 1f)
        return when {
            clamped < 0.333f -> top
            clamped < 0.667f -> middle
            else -> bottom
        }
    }
}

data class FrostThemeSpec(
    val schemaVersion: Int = ThemeJsonCodec.CURRENT_SCHEMA_VERSION,
    val id: String = "frost_light_default",
    val name: String = "Frost Claro",
    val version: String = "1.0.0",
    val mode: ThemeMode = ThemeMode.LIGHT,
    val colors: ThemeColorsSpec = ThemeColorsSpec(),
    val transparency: ThemeTransparencySpec = ThemeTransparencySpec(),
    val blur: ThemeBlurSpec = ThemeBlurSpec(),
    val shapes: ThemeShapesSpec = ThemeShapesSpec(),
    val widgets: ThemeWidgetsSpec = ThemeWidgetsSpec(),
    val typography: ThemeTypographySpec = ThemeTypographySpec(),
    val animations: ThemeAnimationsSpec = ThemeAnimationsSpec(),
    val background: ThemeBackgroundSpec = ThemeBackgroundSpec(),
    val icons: ThemeIconsSpec = ThemeIconsSpec()
)

data class InstalledThemeEntry(
    val spec: FrostThemeSpec,
    val isBuiltIn: Boolean,
    val installDir: File? = null
) {
    val id: String get() = spec.id
}

data class ResolvedFrostTheme(
    val themeId: String = "frost_light_default",
    val name: String = "Frost Claro",
    val version: String = "1.0.0",
    val isDark: Boolean = false,
    val accentColor: Int = 0xFF0B6E8C.toInt(),
    val onAccentColor: Int = 0xFFFFFFFF.toInt(),
    val surfaceColor: Int = 0xFFF4F9FC.toInt(),
    val cardSurfaceColor: Int = 0xFFFFFFFF.toInt(),
    val textColor: Int = 0xFF161D21.toInt(),
    val textSecondaryColor: Int = 0xFF404B52.toInt(),
    val scrimColor: Int = 0xCCEFF6FA.toInt(),
    val homeScrimColor: Int = 0x260A1520,
    val outlineColor: Int = 0x3378909C,
    val folderBorderColor: Int = 0x3378909C,
    val appBarTintColor: Int? = null,
    val dockAlpha: Int = 209,
    val drawerAlpha: Int = 194,
    val settingsAlpha: Int = 214,
    val foldersAlpha: Int = 204,
    val widgetsAlpha: Int = 204,
    val blurEnabled: Boolean = true,
    val blurMaxRadiusPx: Int = 56,
    val iconCornerRadiusDp: Float = 14f,
    val folderCornerRadiusDp: Float = 24f,
    val floatingFolderCornerRadiusDp: Float = 24f,
    val widgetCornerRadiusDp: Float = 24f,
    val appBarCornerRadiusDp: Float = 24f,
    val folderBorderWidthDp: Float = 1.2f,
    val dockCornerRadiusDp: Float = 26f,
    val widgetStyle: String = ThemeWidgetsSpec.STYLE_GLASS,
    val glassBorderColor: Int = 0x66FFFFFF,
    val glassBorderHighlightColor: Int = 0xB8FFFFFF.toInt(),
    val glassBorderWidthDp: Float = 1.25f,
    val glassGlow: Float = 0.55f,
    val glassShadowAlpha: Float = 0.26f,
    val textScale: Float = 1.0f,
    val typeface: Typeface? = null,
    val performanceProfile: PerformanceProfile = PerformanceProfile.BALANCED,
    val drawerDurationMs: Long = 220L,
    val folderDurationMs: Long = 190L,
    val folderOpenStyle: String = ThemeAnimationsSpec.STYLE_EXPAND,
    val launchDurationMs: Long = 200L,
    val backgroundImagePath: String? = null,
    val backgroundScaleType: String = ThemeBackgroundSpec.SCALE_CENTER_CROP,
    val backgroundFocusX: Float = 0.5f,
    val backgroundFocusY: Float = 0.5f,
    val glassGrainAlpha: Float = 0.03f,
    val backgroundBandLuminance: BackgroundBandLuminance = BackgroundBandLuminance(),
    val allowParallaxHook: Boolean = false,
    val allowParticlesHook: Boolean = false
) {
    companion object {
        fun alphaFromTransparency(transparency: Float): Int {
            val clamped = transparency.coerceIn(0f, 1f)
            return ((1f - clamped) * 255f).toInt().coerceIn(0, 255)
        }
    }
}
