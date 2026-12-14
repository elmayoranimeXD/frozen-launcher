package com.example.ui.util

import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import com.example.data.prefs.PerformanceProfile
import com.example.theme.ResolvedFrostTheme
import com.example.theme.ThemeWidgetsSpec
import com.google.android.material.color.MaterialColors

object BlurHelper {

    fun isHardwareBlurSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        return wm.isCrossWindowBlurEnabled
    }

    /**
     * Aplica desenfoque real en Android 12+ y capa translúcida gobernada por el tema activo
     * y el perfil de rendimiento (apagado en Ligero).
     */
    fun applySingleWindowOverlayBlur(
        window: Window,
        homeContentView: View,
        overlayScrimView: View,
        overlayVisible: Boolean,
        theme: ResolvedFrostTheme,
        overlayAlpha: Int = theme.drawerAlpha
    ) {
        if (!overlayVisible) {
            clearWindowBlur(window)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                homeContentView.setRenderEffect(null)
            }
            overlayScrimView.visibility = View.GONE
            return
        }

        overlayScrimView.visibility = View.VISIBLE
        val baseSurface = theme.surfaceColor

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wm = window.windowManager
            val canBlur = theme.blurEnabled && theme.blurMaxRadiusPx > 0 && wm.isCrossWindowBlurEnabled
            if (canBlur) {
                val radiusPx = theme.blurMaxRadiusPx.coerceIn(1, 80)
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.setBackgroundBlurRadius(radiusPx)
                val lp = window.attributes
                lp.blurBehindRadius = (radiusPx * 0.68f).toInt()
                window.attributes = lp

                val homeEffectRadius = (radiusPx * 0.40f).coerceIn(4f, 28f)
                homeContentView.setRenderEffect(
                    RenderEffect.createBlurEffect(homeEffectRadius, homeEffectRadius, Shader.TileMode.CLAMP)
                )
                overlayScrimView.setBackgroundColor(
                    ColorUtils.setAlphaComponent(baseSurface, overlayAlpha.coerceAtMost(210))
                )
            } else {
                clearWindowBlur(window)
                homeContentView.setRenderEffect(null)
                val fallbackAlpha = maxOf(overlayAlpha, 212).coerceIn(0, 255)
                overlayScrimView.setBackgroundColor(ColorUtils.setAlphaComponent(baseSurface, fallbackAlpha))
            }
        } else {
            val fallbackAlpha = maxOf(overlayAlpha, 212).coerceIn(0, 255)
            overlayScrimView.setBackgroundColor(ColorUtils.setAlphaComponent(baseSurface, fallbackAlpha))
        }
    }

    fun applyWindowBlur(
        window: Window,
        backdropView: View,
        blurEnabled: Boolean,
        blurRadiusPx: Int = 42,
        surfaceColor: Int? = null,
        alpha: Int = 205
    ) {
        val resolvedSurface = surfaceColor ?: MaterialColors.getColor(
            backdropView,
            com.google.android.material.R.attr.colorSurface,
            0xFF101820.toInt()
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wm = window.windowManager
            val canBlur = blurEnabled && blurRadiusPx > 0 && wm.isCrossWindowBlurEnabled
            if (canBlur) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.setBackgroundBlurRadius(blurRadiusPx)
                val lp = window.attributes
                lp.blurBehindRadius = (blurRadiusPx * 0.68f).toInt()
                window.attributes = lp
                backdropView.setBackgroundColor(
                    ColorUtils.setAlphaComponent(resolvedSurface, alpha.coerceAtMost(200))
                )
            } else {
                clearWindowBlur(window)
                backdropView.setBackgroundColor(
                    ColorUtils.setAlphaComponent(resolvedSurface, maxOf(alpha, 216).coerceIn(0, 255))
                )
            }
        } else {
            backdropView.setBackgroundColor(
                ColorUtils.setAlphaComponent(resolvedSurface, maxOf(alpha, 216).coerceIn(0, 255))
            )
        }
    }

    /**
     * Aplica desenfoque de fondo fijo tras finalizar la animación (Equilibrado / Completo).
     * En perfil Ligero (blurEnabled=false) no aplica RenderEffect ni blur de ventana.
     */
    fun applyFloatingFolderBlurFixed(
        window: Window?,
        homeContentView: View?,
        theme: ResolvedFrostTheme
    ) {
        if (window == null || homeContentView == null) return
        if (!theme.blurEnabled || theme.blurMaxRadiusPx <= 0) {
            clearFloatingFolderBlur(window, homeContentView)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val radiusPx = theme.blurMaxRadiusPx.coerceIn(1, 80)
            val homeEffectRadius = (radiusPx * 0.42f).coerceIn(4f, 28f)
            homeContentView.setRenderEffect(
                RenderEffect.createBlurEffect(homeEffectRadius, homeEffectRadius, Shader.TileMode.CLAMP)
            )
            val wm = window.windowManager
            if (wm != null && wm.isCrossWindowBlurEnabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.setBackgroundBlurRadius(radiusPx)
                val lp = window.attributes
                lp.blurBehindRadius = (radiusPx * 0.65f).toInt()
                window.attributes = lp
            }
        }
    }

    /**
     * Aplica un paso de desenfoque animado (solo perfil Completo) únicamente sobre `homeContentView`
     * para evitar relayouts costosos de WindowManager durante los 60 fps de la animación.
     */
    fun applyFloatingFolderBlurStep(
        homeContentView: View?,
        radiusPx: Int
    ) {
        if (homeContentView == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (radiusPx <= 0) {
            homeContentView.setRenderEffect(null)
        } else {
            val safe = radiusPx.toFloat().coerceIn(1f, 28f)
            homeContentView.setRenderEffect(
                RenderEffect.createBlurEffect(safe, safe, Shader.TileMode.CLAMP)
            )
        }
    }

    fun clearFloatingFolderBlur(
        window: Window?,
        homeContentView: View?
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            homeContentView?.setRenderEffect(null)
            window?.let { clearWindowBlur(it) }
        }
    }

    private fun clearWindowBlur(window: Window) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.setBackgroundBlurRadius(0)
            val lp = window.attributes
            lp.blurBehindRadius = 0
            window.attributes = lp
        }
    }

    /**
     * Aplica el estilo cristal a dock, widgets propios y ventanas de carpeta flotante:
     * fondo translúcido, radio de esquina del tema, borde fino con degradado, brillo superior,
     * grano sutil compartido y sombra suave creciente según el nivel de superficie.
     */
    fun applyGlassSurface(
        view: View,
        theme: ResolvedFrostTheme,
        cornerRadiusDp: Float,
        alpha: Int,
        borderColor: Int = theme.glassBorderColor,
        borderHighlightColor: Int = theme.glassBorderHighlightColor,
        borderWidthDp: Float = theme.glassBorderWidthDp,
        shadowElevationDp: Float = 6f,
        tier: GlassSurfaceTier = GlassSurfaceTier.BASE
    ) {
        val density = view.resources.displayMetrics.density
        val effectiveStyle = theme.widgetStyle
        val drawable = GlassCardDrawable(
            surfaceColor = theme.cardSurfaceColor,
            alpha = alpha,
            cornerRadiusPx = cornerRadiusDp * density,
            borderWidthPx = borderWidthDp * density,
            borderColor = borderColor,
            borderHighlightColor = borderHighlightColor,
            glowStrength = theme.glassGlow,
            isDark = theme.isDark,
            widgetStyle = effectiveStyle,
            tier = tier,
            glassGrainAlpha = theme.glassGrainAlpha
        )
        view.background = drawable

        val tierElevationDp = when (tier) {
            GlassSurfaceTier.BASE -> shadowElevationDp
            GlassSurfaceTier.ELEVATED -> maxOf(shadowElevationDp, 10f)
            GlassSurfaceTier.FLOATING -> maxOf(shadowElevationDp, 14f)
        }
        val elevationDp = when {
            effectiveStyle == ThemeWidgetsSpec.STYLE_MINIMAL -> tierElevationDp * 0.35f
            theme.performanceProfile == PerformanceProfile.LIGHT -> tierElevationDp * 0.45f
            else -> tierElevationDp
        }
        view.elevation = elevationDp * density

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val tierShadowScale = when (tier) {
                GlassSurfaceTier.BASE -> 1.0f
                GlassSurfaceTier.ELEVATED -> 1.15f
                GlassSurfaceTier.FLOATING -> 1.30f
            }
            val shadowAlpha = (theme.glassShadowAlpha * 255f * tierShadowScale).toInt().coerceIn(0, 200)
            val shadowColor = ColorUtils.setAlphaComponent(Color.BLACK, shadowAlpha)
            view.outlineAmbientShadowColor = shadowColor
            view.outlineSpotShadowColor = shadowColor
        }
    }

    /**
     * Superficie cristal líquido azul para la Barra de apps:
     * usa GlassCardDrawable cacheado con tono azulado translúcido (personalizable por tema vía
     * colors.appBarTint y shapes.appBarCornerRadiusDp) y reflejo superior sutil sin RenderEffect ni animaciones.
     */
    fun applyBlueLiquidGlassSurface(
        view: View,
        theme: ResolvedFrostTheme,
        cornerRadiusDp: Float = theme.appBarCornerRadiusDp
    ) {
        val density = view.resources.displayMetrics.density
        val defaultBlue = if (theme.isDark) 0xFF145096.toInt() else 0xFF2884F0.toInt()
        val customTint = theme.appBarTintColor
        val tintColor = if (customTint != null) {
            ColorUtils.blendARGB(theme.cardSurfaceColor, customTint, 0.72f)
        } else {
            ColorUtils.blendARGB(theme.cardSurfaceColor, defaultBlue, if (theme.isDark) 0.54f else 0.44f)
        }
        val customAlpha = customTint?.let { Color.alpha(it) }?.takeIf { it in 40..255 }
        val liquidAlpha = customAlpha ?: (theme.widgetsAlpha * 0.88f).toInt().coerceIn(72, 218)
        val borderHighlight = ColorUtils.setAlphaComponent(
            0xFFD6EEFF.toInt(),
            if (theme.isDark) 175 else 225
        )
        val borderBase = ColorUtils.setAlphaComponent(
            0xFF8CC5FF.toInt(),
            if (theme.isDark) 120 else 160
        )

        val drawable = GlassCardDrawable(
            surfaceColor = tintColor,
            alpha = liquidAlpha,
            cornerRadiusPx = cornerRadiusDp * density,
            borderWidthPx = maxOf(theme.glassBorderWidthDp, 1.25f) * density,
            borderColor = borderBase,
            borderHighlightColor = borderHighlight,
            glowStrength = maxOf(theme.glassGlow, 0.65f),
            isDark = theme.isDark,
            widgetStyle = ThemeWidgetsSpec.STYLE_GLASS,
            liquidHighlight = true,
            tier = GlassSurfaceTier.BASE,
            glassGrainAlpha = theme.glassGrainAlpha
        )
        view.background = drawable
        val elevationDp = if (theme.performanceProfile == PerformanceProfile.LIGHT) 3.5f else 7.5f
        view.elevation = elevationDp * density

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val shadowAlpha = (theme.glassShadowAlpha * 255f).toInt().coerceIn(0, 180)
            val shadowColor = ColorUtils.setAlphaComponent(0xFF0A2444.toInt(), shadowAlpha)
            view.outlineAmbientShadowColor = shadowColor
            view.outlineSpotShadowColor = shadowColor
        }
    }

    fun applyThemedSurfaceCard(
        view: View,
        surfaceColor: Int,
        outlineColor: Int,
        cornerRadiusDp: Float,
        alpha: Int,
        borderWidthDp: Float = 1f,
        isDark: Boolean = true,
        tier: GlassSurfaceTier = GlassSurfaceTier.BASE,
        glassGrainAlpha: Float = 0f
    ) {
        val density = view.resources.displayMetrics.density
        if (tier != GlassSurfaceTier.BASE || glassGrainAlpha > 0.001f) {
            val borderHighlight = ColorUtils.setAlphaComponent(
                Color.WHITE,
                if (isDark) 130 else 210
            )
            view.background = GlassCardDrawable(
                surfaceColor = surfaceColor,
                alpha = alpha,
                cornerRadiusPx = cornerRadiusDp * density,
                borderWidthPx = borderWidthDp * density,
                borderColor = outlineColor,
                borderHighlightColor = borderHighlight,
                glowStrength = 0.42f,
                isDark = isDark,
                widgetStyle = ThemeWidgetsSpec.STYLE_GLASS,
                tier = tier,
                glassGrainAlpha = glassGrainAlpha
            )
            return
        }
        val strokePx = if (borderWidthDp <= 0f) 0 else (borderWidthDp * density).toInt().coerceAtLeast(1)
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusDp * density
            setColor(ColorUtils.setAlphaComponent(surfaceColor, alpha.coerceIn(0, 255)))
            if (strokePx > 0) {
                setStroke(strokePx, outlineColor)
            }
        }
        view.background = drawable
    }

    fun applyDynamicFrostedCard(view: View, cornerRadiusDp: Float = 24f, alpha: Int = 205) {
        val density = view.resources.displayMetrics.density
        val surfaceColor = MaterialColors.getColor(
            view,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            MaterialColors.getColor(view, com.google.android.material.R.attr.colorSurface, 0xFF1A2632.toInt())
        )
        val strokeColor = MaterialColors.getColor(
            view,
            com.google.android.material.R.attr.colorOutlineVariant,
            0x33FFFFFF
        )
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusDp * density
            setColor(ColorUtils.setAlphaComponent(surfaceColor, alpha))
            setStroke((1f * density).toInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(strokeColor, 95))
        }
        view.background = drawable
    }
}
