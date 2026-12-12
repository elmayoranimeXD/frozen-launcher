package com.example.theme

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.graphics.ColorUtils
import com.example.R
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WallpaperColorSnapshot(
    val primaryColor: Int,
    val secondaryColor: Int?,
    val tertiaryColor: Int?,
    val supportsDarkText: Boolean = false
)

/**
 * Resuelve colores dinámicos desde:
 * 1) WallpaperManager.getWallpaperColors(FLAG_SYSTEM) + OnColorsChangedListener (API 27+)
 * 2) Material You DynamicColors en Android 12+ cuando están disponibles
 * Con contraste garantizado para modo claro/oscuro.
 */
class WallpaperColorResolver(context: Context) {

    private val appContext = context.applicationContext
    private val wallpaperManager: WallpaperManager? = try {
        WallpaperManager.getInstance(appContext)
    } catch (_: Throwable) {
        null
    }

    private val _wallpaperColors = MutableStateFlow<WallpaperColorSnapshot?>(sampleCurrentWallpaperColors())
    val wallpaperColors: StateFlow<WallpaperColorSnapshot?> = _wallpaperColors.asStateFlow()

    private var listenerRegistered = false
    private var colorsChangedListener: Any? = null

    fun startListening() {
        if (listenerRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
        val wm = wallpaperManager ?: return
        try {
            val listener = WallpaperManager.OnColorsChangedListener { colors, which ->
                if ((which and WallpaperManager.FLAG_SYSTEM) != 0) {
                    updateFromWallpaperColors(colors)
                }
            }
            colorsChangedListener = listener
            wm.addOnColorsChangedListener(listener, Handler(Looper.getMainLooper()))
            listenerRegistered = true
            refreshNow()
        } catch (_: Throwable) {
        }
    }

    fun stopListening() {
        if (!listenerRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
        val wm = wallpaperManager ?: return
        val listener = colorsChangedListener as? WallpaperManager.OnColorsChangedListener ?: return
        try {
            wm.removeOnColorsChangedListener(listener)
        } catch (_: Throwable) {
        } finally {
            listenerRegistered = false
            colorsChangedListener = null
        }
    }

    fun refreshNow() {
        _wallpaperColors.value = sampleCurrentWallpaperColors()
    }

    fun updateFromWallpaperColors(colors: WallpaperColors?) {
        _wallpaperColors.value = colors?.toSnapshot()
    }

    internal fun setSnapshotForTest(snapshot: WallpaperColorSnapshot?) {
        _wallpaperColors.value = snapshot
    }

    private fun sampleCurrentWallpaperColors(): WallpaperColorSnapshot? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
        return try {
            wallpaperManager?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.toSnapshot()
        } catch (_: Throwable) {
            null
        }
    }

    fun resolveDynamicPalette(isDark: Boolean): ResolvedDynamicPalette {
        val wp = _wallpaperColors.value

        // En Android 12+, DynamicColors genera contexto Material You si el dispositivo lo soporta
        val dynamicCtx = createModeAwareContext(isDark)
        val hasDynamicYou = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            DynamicColors.isDynamicColorAvailable()

        val monetPrimary = if (hasDynamicYou) {
            MaterialColors.getColor(dynamicCtx, com.google.android.material.R.attr.colorPrimary, Color.TRANSPARENT)
        } else Color.TRANSPARENT
        val monetSurface = if (hasDynamicYou) {
            MaterialColors.getColor(dynamicCtx, com.google.android.material.R.attr.colorSurface, Color.TRANSPARENT)
        } else Color.TRANSPARENT
        val monetOnSurface = if (hasDynamicYou) {
            MaterialColors.getColor(dynamicCtx, com.google.android.material.R.attr.colorOnSurface, Color.TRANSPARENT)
        } else Color.TRANSPARENT

        val baseAccent = when {
            wp != null && monetPrimary != Color.TRANSPARENT ->
                ColorUtils.blendARGB(monetPrimary, wp.primaryColor, 0.25f)
            wp != null -> wp.primaryColor
            monetPrimary != Color.TRANSPARENT -> monetPrimary
            isDark -> 0xFF56CCF2.toInt()
            else -> 0xFF0B6E8C.toInt()
        }

        val accent = tuneAccentForMode(baseAccent, isDark)

        val defaultSurface = if (isDark) 0xFF101922.toInt() else 0xFFF2F8FC.toInt()
        val surface = when {
            monetSurface != Color.TRANSPARENT && wp != null ->
                ColorUtils.blendARGB(monetSurface, wp.primaryColor, if (isDark) 0.08f else 0.05f)
            monetSurface != Color.TRANSPARENT -> monetSurface
            wp != null -> ColorUtils.blendARGB(defaultSurface, wp.primaryColor, if (isDark) 0.14f else 0.09f)
            else -> defaultSurface
        }

        val text = when {
            monetOnSurface != Color.TRANSPARENT -> monetOnSurface
            ColorUtils.calculateContrast(0xFFEEF5FA.toInt(), surface) >= 4.5 -> 0xFFEEF5FA.toInt()
            else -> 0xFF141C22.toInt()
        }

        val scrimBase = wp?.secondaryColor ?: wp?.primaryColor ?: surface
        val scrim = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(surface, scrimBase, 0.25f),
            if (isDark) 0xC4 else 0xCC
        )

        return ResolvedDynamicPalette(
            accent = accent,
            surface = surface,
            text = text,
            scrim = scrim
        )
    }

    private fun createModeAwareContext(isDark: Boolean): Context {
        val config = Configuration(appContext.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (isDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val themed = appContext.createConfigurationContext(config).apply {
            setTheme(R.style.Theme_FrostLauncher)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            DynamicColors.wrapContextIfAvailable(themed)
        } else {
            themed
        }
    }

    private fun tuneAccentForMode(color: Int, isDark: Boolean): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[1] = hsl[1].coerceIn(0.35f, 0.88f)
        hsl[2] = if (isDark) {
            hsl[2].coerceIn(0.58f, 0.78f)
        } else {
            hsl[2].coerceIn(0.30f, 0.48f)
        }
        return ColorUtils.HSLToColor(hsl)
    }

    private fun WallpaperColors.toSnapshot(): WallpaperColorSnapshot {
        val supportsDarkText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0
        } else {
            false
        }
        return WallpaperColorSnapshot(
            primaryColor = primaryColor.toArgb(),
            secondaryColor = secondaryColor?.toArgb(),
            tertiaryColor = tertiaryColor?.toArgb(),
            supportsDarkText = supportsDarkText
        )
    }
}

data class ResolvedDynamicPalette(
    val accent: Int,
    val surface: Int,
    val text: Int,
    val scrim: Int
)
