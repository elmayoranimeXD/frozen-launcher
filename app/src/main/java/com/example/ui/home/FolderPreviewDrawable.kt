package com.example.ui.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.theme.ResolvedFrostTheme
import com.example.theme.ThemeWidgetsSpec

/**
 * Drawable ligero que dibuja la vista previa de una carpeta cerrada en el escritorio
 * adaptándose al tamaño de celdas (1x1 = 2x2 iconos, 2x1 = 3x2 o 4x1, 2x2 = 3x3 iconos más grandes)
 * directamente en el Canvas sin inflar vistas hijas ni copiar bitmaps.
 */
class FolderPreviewDrawable(
    private val apps: List<AppEntryEntity>,
    private val iconCache: AppIconCache,
    private val theme: ResolvedFrostTheme,
    private val density: Float,
    private val spanX: Int = 1,
    private val spanY: Int = 1,
    val isLocked: Boolean = false,
    private val lockDrawable: Drawable? = null
) : Drawable() {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        val widthDp = maxOf(theme.folderBorderWidthDp, if (theme.widgetStyle == ThemeWidgetsSpec.STYLE_GLASS) theme.glassBorderWidthDp else 0f)
        strokeWidth = if (widthDp <= 0f) 0f else (widthDp * density).coerceAtLeast(1f)
    }
    private val miniBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val outerRect = RectF()
    private val slotRect = RectF()
    private val clipPath = Path()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return

        val folderAlpha = maxOf(theme.foldersAlpha, 190).coerceIn(0, 255)
        if (theme.widgetStyle == ThemeWidgetsSpec.STYLE_GLASS) {
            val topColor = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(theme.cardSurfaceColor, Color.WHITE, (0.06f + theme.glassGlow * if (theme.isDark) 0.14f else 0.22f).coerceIn(0f, 0.30f)),
                folderAlpha
            )
            val botColor = ColorUtils.setAlphaComponent(theme.cardSurfaceColor, folderAlpha)
            bgPaint.shader = LinearGradient(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.left.toFloat(),
                bounds.bottom.toFloat(),
                topColor,
                botColor,
                Shader.TileMode.CLAMP
            )
            if (borderPaint.strokeWidth > 0f) {
                val topRim = if (theme.isDark) theme.glassBorderHighlightColor else theme.glassBorderColor
                borderPaint.shader = LinearGradient(
                    bounds.left.toFloat(),
                    bounds.top.toFloat(),
                    bounds.left.toFloat(),
                    bounds.bottom.toFloat(),
                    intArrayOf(
                        topRim,
                        theme.folderBorderColor,
                        ColorUtils.setAlphaComponent(theme.folderBorderColor, 78)
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        } else {
            bgPaint.shader = null
            bgPaint.color = ColorUtils.setAlphaComponent(theme.cardSurfaceColor, folderAlpha)
            borderPaint.shader = null
            borderPaint.color = theme.folderBorderColor
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return

        val halfStroke = borderPaint.strokeWidth * 0.5f
        outerRect.set(
            b.left + halfStroke,
            b.top + halfStroke,
            b.right - halfStroke,
            b.bottom - halfStroke
        )

        val maxCorner = (minOf(w, h) * 0.32f).coerceAtLeast(6f * density)
        val cornerPx = (theme.folderCornerRadiusDp * density).coerceIn(6f * density, maxCorner)
        canvas.drawRoundRect(outerRect, cornerPx, cornerPx, bgPaint)
        if (borderPaint.strokeWidth > 0f) {
            canvas.drawRoundRect(outerRect, cornerPx, cornerPx, borderPaint)
        }

        if (isLocked) {
            drawLockedPadlock(canvas, b, w, h)
            return
        }

        val gridCols: Int
        val gridRows: Int
        when {
            spanX >= 2 && spanY >= 2 -> {
                gridCols = 3
                gridRows = 3
            }
            spanX >= 2 -> {
                val aspect = w / h.coerceAtLeast(1f)
                if (aspect > 2.35f || h < 66f * density) {
                    gridCols = 4
                    gridRows = 1
                } else {
                    gridCols = 3
                    gridRows = 2
                }
            }
            else -> {
                gridCols = 2
                gridRows = 2
            }
        }

        val padH = (minOf(w, h) * if (spanX > 1 || spanY > 1) 0.11f else 0.14f)
            .coerceAtLeast(5f * density)
        val padV = padH
        val gap = (minOf(w, h) * if (gridCols >= 3) 0.065f else 0.08f)
            .coerceIn(3f * density, 10f * density)

        val availW = (w - padH * 2f - gap * (gridCols - 1)).coerceAtLeast(4f)
        val availH = (h - padV * 2f - gap * (gridRows - 1)).coerceAtLeast(4f)
        val cellSize = minOf(availW / gridCols, availH / gridRows).coerceAtLeast(2f)

        val totalGridW = cellSize * gridCols + gap * (gridCols - 1)
        val totalGridH = cellSize * gridRows + gap * (gridRows - 1)
        val startX = b.left + (w - totalGridW) * 0.5f
        val startY = b.top + (h - totalGridH) * 0.5f

        val concentricMax = com.example.ui.util.concentricInnerRadiusDp(cornerPx / density, padH / density) * density
        val miniCorner = minOf(
            (theme.iconCornerRadiusDp * 0.36f * density).coerceIn(2f * density, cellSize * 0.35f),
            concentricMax.coerceAtLeast(2f * density)
        )

        val maxSlots = gridCols * gridRows
        val previewCount = minOf(maxSlots, apps.size)
        for (i in 0 until previewCount) {
            val app = apps[i]
            val col = i % gridCols
            val row = i / gridCols
            val left = startX + col * (cellSize + gap)
            val top = startY + row * (cellSize + gap)
            slotRect.set(left, top, left + cellSize, top + cellSize)

            val alpha = if (app.isSuspended) 138 else 255
            val preloaded = iconCache.getPreloaded(app.packageName)
            var tempCopy: Bitmap? = null
            val drawBmp: Bitmap? = when {
                preloaded == null || preloaded.isRecycled -> null
                canvas.isHardwareAccelerated || preloaded.config != Bitmap.Config.HARDWARE -> preloaded
                else -> {
                    val pair = iconCache.obtainSoftwareBitmapForCanvas(app.packageName)
                    if (pair != null) {
                        if (pair.second) tempCopy = pair.first
                        pair.first
                    } else {
                        null
                    }
                }
            }
            if (drawBmp != null && !drawBmp.isRecycled) {
                try {
                    bitmapPaint.alpha = alpha
                    val saveCount = canvas.save()
                    clipPath.reset()
                    clipPath.addRoundRect(slotRect, miniCorner, miniCorner, Path.Direction.CW)
                    canvas.clipPath(clipPath)
                    canvas.drawBitmap(drawBmp, null, slotRect, bitmapPaint)
                    canvas.restoreToCount(saveCount)
                } finally {
                    if (tempCopy != null && !tempCopy.isRecycled) {
                        tempCopy.recycle()
                    }
                }
            } else {
                miniBgPaint.color = ColorUtils.setAlphaComponent(
                    iconCache.getDominantColor(app.packageName),
                    alpha
                )
                canvas.drawRoundRect(slotRect, miniCorner, miniCorner, miniBgPaint)
            }
        }
    }

    private fun drawLockedPadlock(canvas: Canvas, b: Rect, w: Float, h: Float) {
        val iconSide = (minOf(w, h) * 0.44f).toInt().coerceAtLeast((16f * density).toInt())
        val left = b.left + ((w - iconSide) * 0.5f).toInt()
        val top = b.top + ((h - iconSide) * 0.5f).toInt()

        val circleRadius = iconSide * 0.72f
        miniBgPaint.color = ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 52 else 40)
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), circleRadius.coerceAtMost(minOf(w, h) * 0.36f), miniBgPaint)

        val d = lockDrawable?.mutate()
        if (d != null) {
            d.setTint(theme.accentColor)
            d.setBounds(left, top, left + iconSide, top + iconSide)
            d.draw(canvas)
        }
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        bitmapPaint.alpha = alpha
        miniBgPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bitmapPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
