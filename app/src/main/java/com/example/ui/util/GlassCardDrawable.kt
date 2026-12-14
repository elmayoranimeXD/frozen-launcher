package com.example.ui.util

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import com.example.theme.ThemeWidgetsSpec
import kotlin.math.roundToInt

/**
 * Drawable de cristal con 3 niveles de superficie (BASE, ELEVATED, FLOATING):
 * - Relleno translúcido con degradado vertical leve cuando widgetStyle == "glass".
 * - Borde exterior definido (con contraste nítido tanto en modo oscuro como en claro).
 * - Borde interior fino + reflejo especular superior cuando widgetStyle == "glass".
 * - Grano sutil monocromo compartido (GlassGrainShader, 0 asignaciones por frame).
 * - Todos los shaders se construyen únicamente en init/onBoundsChange.
 */
class GlassCardDrawable(
    surfaceColor: Int,
    alpha: Int,
    cornerRadiusPx: Float,
    borderWidthPx: Float,
    borderColor: Int,
    borderHighlightColor: Int,
    glowStrength: Float,
    isDark: Boolean,
    widgetStyle: String = ThemeWidgetsSpec.STYLE_GLASS,
    private val liquidHighlight: Boolean = false,
    val tier: GlassSurfaceTier = GlassSurfaceTier.BASE,
    glassGrainAlpha: Float = 0f
) : Drawable() {

    private var cornerPx: Float = cornerRadiusPx.coerceAtLeast(0f)
    private var strokePx: Float = borderWidthPx.coerceAtLeast(0f)

    private val styleKey: String = widgetStyle
    private val effectiveGlow: Float = glowStrength.coerceIn(0f, 1f)
    private val effectiveGrainAlpha: Float = if (styleKey == ThemeWidgetsSpec.STYLE_MINIMAL) {
        0f
    } else {
        glassGrainAlpha.coerceIn(0f, 0.08f)
    }
    private val baseFillColor: Int
    private val topFillColor: Int
    private val bottomFillColor: Int
    private val rimStartColor: Int
    private val rimMidColor: Int
    private val rimEndColor: Int
    private val innerRimColor: Int
    private val topEdgeColor: Int = if (isDark) 0x80FFFFFF.toInt() else 0xC8FFFFFF.toInt()
    private val liquidHighlightCenterColor: Int = if (isDark) 0x5CE0F4FF.toInt() else 0x85FFFFFF.toInt()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        if (effectiveGrainAlpha > 0.001f) {
            shader = GlassGrainShader.shader
            this.alpha = (effectiveGrainAlpha * 255f).roundToInt().coerceIn(1, 24)
        }
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = maxOf(0.75f, strokePx * 0.55f)
    }
    private val topSpecularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val topRimSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val fillRect = RectF()
    private val borderRect = RectF()
    private val innerRimRect = RectF()
    private val specularRect = RectF()
    private val topRimRect = RectF()

    init {
        val rawAlpha = alpha.coerceIn(0, 255)
        val tierAlphaFloor = when (tier) {
            GlassSurfaceTier.BASE -> rawAlpha
            GlassSurfaceTier.ELEVATED -> maxOf(rawAlpha, 212)
            GlassSurfaceTier.FLOATING -> maxOf(rawAlpha, 232)
        }
        val tierBorderBoost = when (tier) {
            GlassSurfaceTier.BASE -> 1.0f
            GlassSurfaceTier.ELEVATED -> 1.15f
            GlassSurfaceTier.FLOATING -> 1.30f
        }

        when (styleKey) {
            ThemeWidgetsSpec.STYLE_SOLID -> {
                baseFillColor = ColorUtils.setAlphaComponent(surfaceColor, maxOf(tierAlphaFloor, 238))
                topFillColor = baseFillColor
                bottomFillColor = baseFillColor
                rimStartColor = borderColor
                rimMidColor = borderColor
                rimEndColor = ColorUtils.setAlphaComponent(borderColor, (Color.alpha(borderColor) * 0.72f).toInt())
                innerRimColor = ColorUtils.setAlphaComponent(borderHighlightColor, if (isDark) 32 else 90)
            }
            ThemeWidgetsSpec.STYLE_MINIMAL -> {
                val minimalAlpha = (tierAlphaFloor * 0.65f).toInt().coerceIn(36, 185)
                baseFillColor = ColorUtils.setAlphaComponent(surfaceColor, minimalAlpha)
                topFillColor = baseFillColor
                bottomFillColor = baseFillColor
                rimStartColor = ColorUtils.setAlphaComponent(borderHighlightColor, (56 + effectiveGlow * 54f).toInt())
                rimMidColor = ColorUtils.setAlphaComponent(borderColor, 40)
                rimEndColor = ColorUtils.setAlphaComponent(borderColor, 20)
                innerRimColor = Color.TRANSPARENT
                strokePx = (strokePx * 0.75f)
                borderPaint.strokeWidth = strokePx
            }
            else -> {
                baseFillColor = ColorUtils.setAlphaComponent(surfaceColor, tierAlphaFloor)
                val sheenMix = (0.04f + effectiveGlow * if (isDark) 0.12f else 0.20f).coerceIn(0f, 0.30f)
                val bottomShadeMix = if (isDark) 0.04f else 0.03f
                val topColorOpaque = ColorUtils.blendARGB(surfaceColor, Color.WHITE, sheenMix)
                val bottomColorOpaque = ColorUtils.blendARGB(surfaceColor, 0xFF0A141E.toInt(), bottomShadeMix)
                val topAlpha = (tierAlphaFloor + (20f * effectiveGlow).toInt()).coerceIn(0, 255)
                topFillColor = ColorUtils.setAlphaComponent(topColorOpaque, topAlpha)
                bottomFillColor = ColorUtils.setAlphaComponent(bottomColorOpaque, tierAlphaFloor)

                val rimAlphaTop = (Color.alpha(borderHighlightColor) * (0.45f + 0.55f * effectiveGlow) * tierBorderBoost)
                    .toInt().coerceIn(52, 248)
                rimStartColor = if (isDark) {
                    ColorUtils.setAlphaComponent(borderHighlightColor, rimAlphaTop)
                } else {
                    // En modo claro, el borde exterior mantiene definición ink sutil mientras el brillo vive en el borde interior y superior
                    ColorUtils.setAlphaComponent(borderColor, (Color.alpha(borderColor) * 0.92f * tierBorderBoost).toInt().coerceIn(54, 170))
                }
                rimMidColor = ColorUtils.setAlphaComponent(
                    borderColor,
                    (Color.alpha(borderColor) * 0.78f * tierBorderBoost).toInt().coerceIn(32, 195)
                )
                rimEndColor = ColorUtils.setAlphaComponent(
                    borderColor,
                    (Color.alpha(borderColor) * 0.42f * tierBorderBoost).toInt().coerceIn(18, 128)
                )
                innerRimColor = ColorUtils.setAlphaComponent(
                    borderHighlightColor,
                    (Color.alpha(borderHighlightColor) * (if (isDark) 0.36f else 0.72f)).toInt().coerceIn(28, 210)
                )
            }
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return

        val halfStroke = strokePx * 0.5f
        fillRect.set(bounds)
        borderRect.set(
            bounds.left + halfStroke,
            bounds.top + halfStroke,
            bounds.right - halfStroke,
            bounds.bottom - halfStroke
        )
        val innerInset = strokePx + innerRimPaint.strokeWidth * 0.5f + 0.5f
        innerRimRect.set(
            bounds.left + innerInset,
            bounds.top + innerInset,
            bounds.right - innerInset,
            bounds.bottom - innerInset
        )

        if ((styleKey == ThemeWidgetsSpec.STYLE_GLASS || liquidHighlight) && topFillColor != bottomFillColor) {
            fillPaint.shader = LinearGradient(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.left.toFloat(),
                bounds.bottom.toFloat(),
                topFillColor,
                bottomFillColor,
                Shader.TileMode.CLAMP
            )
        } else {
            fillPaint.shader = null
            fillPaint.color = baseFillColor
        }

        if (strokePx > 0f) {
            borderPaint.shader = LinearGradient(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.left.toFloat(),
                bounds.bottom.toFloat(),
                intArrayOf(rimStartColor, rimMidColor, rimEndColor),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            borderPaint.shader = null
        }

        if (styleKey == ThemeWidgetsSpec.STYLE_GLASS && innerRimColor != Color.TRANSPARENT && w > 8f && h > 8f) {
            innerRimPaint.shader = LinearGradient(
                innerRimRect.left,
                innerRimRect.top,
                innerRimRect.left,
                innerRimRect.bottom,
                intArrayOf(
                    innerRimColor,
                    ColorUtils.setAlphaComponent(innerRimColor, (Color.alpha(innerRimColor) * 0.25f).toInt()),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.4f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            innerRimPaint.shader = null
        }

        if (styleKey == ThemeWidgetsSpec.STYLE_GLASS && w > 16f && h > 10f && effectiveGlow > 0.05f) {
            val hInset = (cornerPx * 0.55f).coerceIn(6f, w * 0.28f)
            val rimTop = bounds.top + strokePx + 0.75f
            val rimThickness = 1.8f.coerceAtMost(h * 0.08f)
            topRimRect.set(bounds.left + hInset, rimTop, bounds.right - hInset, rimTop + rimThickness)
            val rimSheenCenter = ColorUtils.setAlphaComponent(
                topEdgeColor,
                (Color.alpha(topEdgeColor) * (0.4f + effectiveGlow * 0.6f)).toInt().coerceIn(32, 235)
            )
            topRimSheenPaint.shader = LinearGradient(
                topRimRect.left,
                topRimRect.top,
                topRimRect.right,
                topRimRect.top,
                intArrayOf(Color.TRANSPARENT, rimSheenCenter, Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            topRimSheenPaint.shader = null
        }

        if (liquidHighlight && w > 12f && h > 8f) {
            val hInset = (cornerPx * 0.45f).coerceIn(4f, w * 0.25f)
            val topY = bounds.top + strokePx + 1.5f
            val bandH = (h * 0.14f).coerceIn(2f, 8f)
            specularRect.set(bounds.left + hInset, topY, bounds.right - hInset, topY + bandH)
            topSpecularPaint.shader = LinearGradient(
                specularRect.left,
                specularRect.top,
                specularRect.right,
                specularRect.top,
                intArrayOf(Color.TRANSPARENT, liquidHighlightCenterColor, Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            topSpecularPaint.shader = null
        }
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return

        val clampedRadius = cornerPx.coerceAtMost(minOf(w, h) * 0.5f)
        canvas.drawRoundRect(fillRect, clampedRadius, clampedRadius, fillPaint)

        if (effectiveGrainAlpha > 0.001f) {
            canvas.drawRoundRect(fillRect, clampedRadius, clampedRadius, grainPaint)
        }

        if (styleKey == ThemeWidgetsSpec.STYLE_GLASS && innerRimPaint.shader != null && innerRimRect.width() > 4f && innerRimRect.height() > 4f) {
            val innerInset = innerRimRect.left - bounds.left
            val innerRadius = (clampedRadius - innerInset).coerceAtLeast(0f)
            canvas.drawRoundRect(innerRimRect, innerRadius, innerRadius, innerRimPaint)
        }

        if (topRimSheenPaint.shader != null) {
            val rimRadius = topRimRect.height() * 0.5f
            canvas.drawRoundRect(topRimRect, rimRadius, rimRadius, topRimSheenPaint)
        }

        if (liquidHighlight && topSpecularPaint.shader != null) {
            val specRadius = specularRect.height() * 0.5f
            canvas.drawRoundRect(specularRect, specRadius, specRadius, topSpecularPaint)
        }

        if (strokePx > 0f) {
            val rimRadius = (clampedRadius - strokePx * 0.5f).coerceAtLeast(0f)
            canvas.drawRoundRect(borderRect, rimRadius, rimRadius, borderPaint)
        }
    }

    override fun getOutline(outline: Outline) {
        if (!bounds.isEmpty) {
            val clampedRadius = cornerPx.coerceAtMost(minOf(bounds.width(), bounds.height()) * 0.5f)
            outline.setRoundRect(bounds, clampedRadius)
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        borderPaint.alpha = alpha
        innerRimPaint.alpha = alpha
        topRimSheenPaint.alpha = alpha
        if (effectiveGrainAlpha > 0.001f) {
            grainPaint.alpha = ((alpha / 255f) * effectiveGrainAlpha * 255f).roundToInt().coerceIn(0, 24)
        }
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        innerRimPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
