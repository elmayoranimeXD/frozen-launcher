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

/**
 * Drawable ligero de estilo cristal (sin RenderEffect por elemento):
 * - Relleno translúcido con sutil degradado diagonal superior-izquierdo cuando widgetStyle == "glass".
 * - Borde fino con degradado y brillo en la esquina superior izquierda.
 * - Solo actualiza los LinearGradient en onBoundsChange (0 asignaciones durante el dibujado).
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
    private val liquidHighlight: Boolean = false
) : Drawable() {

    private var cornerPx: Float = cornerRadiusPx.coerceAtLeast(0f)
    private var strokePx: Float = borderWidthPx.coerceAtLeast(0f)

    private val styleKey: String = widgetStyle
    private val effectiveGlow: Float = glowStrength.coerceIn(0f, 1f)
    private val baseFillColor: Int
    private val topLeftFillColor: Int
    private val bottomRightFillColor: Int
    private val rimStartColor: Int
    private val rimMidColor: Int
    private val rimEndColor: Int
    private val liquidHighlightCenterColor: Int = if (isDark) 0x5CE0F4FF.toInt() else 0x85FFFFFF.toInt()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }
    private val topSpecularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val fillRect = RectF()
    private val borderRect = RectF()
    private val specularRect = RectF()

    init {
        val safeAlpha = alpha.coerceIn(0, 255)
        when (styleKey) {
            ThemeWidgetsSpec.STYLE_SOLID -> {
                baseFillColor = ColorUtils.setAlphaComponent(surfaceColor, maxOf(safeAlpha, 238))
                topLeftFillColor = baseFillColor
                bottomRightFillColor = baseFillColor
                rimStartColor = borderColor
                rimMidColor = borderColor
                rimEndColor = ColorUtils.setAlphaComponent(borderColor, (Color.alpha(borderColor) * 0.7f).toInt())
            }
            ThemeWidgetsSpec.STYLE_MINIMAL -> {
                val minimalAlpha = (safeAlpha * 0.65f).toInt().coerceIn(36, 170)
                baseFillColor = ColorUtils.setAlphaComponent(surfaceColor, minimalAlpha)
                topLeftFillColor = baseFillColor
                bottomRightFillColor = baseFillColor
                rimStartColor = ColorUtils.setAlphaComponent(borderHighlightColor, (60 + effectiveGlow * 60f).toInt())
                rimMidColor = ColorUtils.setAlphaComponent(borderColor, 36)
                rimEndColor = ColorUtils.setAlphaComponent(borderColor, 18)
                strokePx = (strokePx * 0.75f)
                borderPaint.strokeWidth = strokePx
            }
            else -> {
                baseFillColor = ColorUtils.setAlphaComponent(surfaceColor, safeAlpha)
                val sheenMix = (0.06f + effectiveGlow * if (isDark) 0.14f else 0.24f).coerceIn(0f, 0.36f)
                val topColorOpaque = ColorUtils.blendARGB(surfaceColor, Color.WHITE, sheenMix)
                val topAlpha = (safeAlpha + (22f * effectiveGlow).toInt()).coerceIn(0, 255)
                topLeftFillColor = ColorUtils.setAlphaComponent(topColorOpaque, topAlpha)
                bottomRightFillColor = baseFillColor

                val rimAlphaTop = (Color.alpha(borderHighlightColor) * (0.45f + 0.55f * effectiveGlow))
                    .toInt().coerceIn(48, 245)
                rimStartColor = ColorUtils.setAlphaComponent(borderHighlightColor, rimAlphaTop)
                rimMidColor = ColorUtils.setAlphaComponent(
                    borderColor,
                    (Color.alpha(borderColor) * 0.75f).toInt().coerceIn(24, 180)
                )
                rimEndColor = ColorUtils.setAlphaComponent(
                    borderColor,
                    (Color.alpha(borderColor) * 0.35f).toInt().coerceIn(12, 110)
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

        if ((styleKey == ThemeWidgetsSpec.STYLE_GLASS || liquidHighlight) && topLeftFillColor != bottomRightFillColor) {
            fillPaint.shader = LinearGradient(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.right.toFloat(),
                bounds.bottom.toFloat(),
                topLeftFillColor,
                bottomRightFillColor,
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
                bounds.right.toFloat(),
                bounds.bottom.toFloat(),
                intArrayOf(rimStartColor, rimMidColor, rimEndColor),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            borderPaint.shader = null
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
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
