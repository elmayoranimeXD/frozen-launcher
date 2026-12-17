package com.example.ui.optimization

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.example.monitor.DailyFreedRamPoint
import com.example.monitor.SystemTelemetryProvider
import kotlin.math.max

/**
 * Gráfico ligero en Canvas nativo de barras diarias (últimos 7 días) para RAM liberada.
 */
class FreedRamBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var points: List<DailyFreedRamPoint> = emptyList()
    private var accentColor: Int = 0xFF64B5F6.toInt()
    private var mutedBarColor: Int = 0x5590CAF9
    private var labelColor: Int = 0xFFCFD8DC.toInt()
    private var primaryTextColor: Int = 0xFFFFFFFF.toInt()
    private var gridLineColor: Int = 0x26FFFFFF

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1f * resources.displayMetrics.density
    }
    private val dayLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11f * resources.displayMetrics.density
    }
    private val valueLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 10.5f * resources.displayMetrics.density
    }
    private val rect = RectF()

    fun setData(newPoints: List<DailyFreedRamPoint>) {
        points = newPoints
        updateAccessibilitySummary()
        invalidate()
    }

    fun applyTheme(
        accent: Int,
        textPrimary: Int,
        textSecondary: Int,
        outline: Int,
        typeface: Typeface?
    ) {
        accentColor = accent
        primaryTextColor = textPrimary
        labelColor = textSecondary
        mutedBarColor = ColorUtils.setAlphaComponent(accent, 115)
        gridLineColor = ColorUtils.setAlphaComponent(outline, 75)
        dayLabelPaint.typeface = typeface ?: Typeface.DEFAULT
        valueLabelPaint.typeface = typeface ?: Typeface.DEFAULT_BOLD
        invalidate()
    }

    private fun updateAccessibilitySummary() {
        if (points.isEmpty()) {
            contentDescription = "Gráfico semanal de RAM liberada sin datos"
            return
        }
        val summary = points.joinToString(", ") {
            "${it.dayLabel}: ${SystemTelemetryProvider.formatKb(it.freedKb)}"
        }
        contentDescription = "RAM liberada en los últimos 7 días: $summary"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val padH = 6f * density
        val topValueMargin = 18f * density
        val bottomLabelHeight = 20f * density
        val baselineY = (h - bottomLabelHeight).coerceAtLeast(topValueMargin + 12f * density)
        val chartHeight = (baselineY - topValueMargin).coerceAtLeast(8f * density)

        gridPaint.color = gridLineColor
        canvas.drawLine(padH, baselineY, w - padH, baselineY, gridPaint)
        canvas.drawLine(padH, baselineY - chartHeight * 0.5f, w - padH, baselineY - chartHeight * 0.5f, gridPaint)

        val items = if (points.isNotEmpty()) points else return
        val count = items.size.coerceAtLeast(1)
        val slotWidth = ((w - padH * 2f) / count).coerceAtLeast(8f * density)
        val barWidth = (slotWidth * 0.52f).coerceIn(8f * density, 26f * density)
        val barCorner = barWidth * 0.35f
        val minZeroHeight = 3.5f * density
        val maxValKb = max(1L, items.maxOf { it.freedKb })

        for (i in items.indices) {
            val point = items[i]
            val cx = padH + slotWidth * i + slotWidth * 0.5f
            val ratio = if (point.freedKb <= 0L) 0f else (point.freedKb.toFloat() / maxValKb.toFloat()).coerceIn(0f, 1f)
            val barH = if (point.freedKb <= 0L) minZeroHeight else max(minZeroHeight, chartHeight * ratio)
            val top = baselineY - barH

            rect.set(cx - barWidth * 0.5f, top, cx + barWidth * 0.5f, baselineY)
            barPaint.color = when {
                point.freedKb <= 0L -> ColorUtils.setAlphaComponent(gridLineColor, 95)
                point.isToday -> accentColor
                else -> mutedBarColor
            }
            canvas.drawRoundRect(rect, barCorner, barCorner, barPaint)

            dayLabelPaint.color = if (point.isToday) primaryTextColor else labelColor
            dayLabelPaint.isFakeBoldText = point.isToday
            canvas.drawText(point.dayLabel, cx, h - 4f * density, dayLabelPaint)

            if (point.freedKb > 0L && (point.isToday || point.freedKb == maxValKb)) {
                valueLabelPaint.color = if (point.isToday) accentColor else labelColor
                val text = compactKbLabel(point.freedKb)
                val labelY = (top - 5f * density).coerceAtLeast(11f * density)
                canvas.drawText(text, cx, labelY, valueLabelPaint)
            }
        }
    }

    private fun compactKbLabel(kb: Long): String {
        val mb = kb / 1024.0
        return when {
            mb >= 1024.0 -> String.format("%.1fG", mb / 1024.0)
            mb >= 10.0 -> "${mb.toInt()}M"
            mb >= 1.0 -> String.format("%.1fM", mb)
            else -> "${kb}K"
        }
    }
}
