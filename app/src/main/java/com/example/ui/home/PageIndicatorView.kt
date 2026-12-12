package com.example.ui.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils

/**
 * Indicador ligero de páginas en Canvas (sin child Views extra).
 */
class PageIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var pageCount: Int = 1
    private var currentPage: Int = 0
    private var activeColor: Int = 0xFFFFFFFF.toInt()
    private var inactiveColor: Int = 0x77FFFFFF

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val dotSize = 6f * resources.displayMetrics.density
    private val activeWidth = 18f * resources.displayMetrics.density
    private val gap = 6f * resources.displayMetrics.density

    fun setPages(total: Int, current: Int) {
        val safeTotal = total.coerceAtLeast(1)
        val safeCurrent = current.coerceIn(0, safeTotal - 1)
        if (pageCount != safeTotal || currentPage != safeCurrent) {
            pageCount = safeTotal
            currentPage = safeCurrent
            visibility = if (safeTotal <= 1) GONE else VISIBLE
            requestLayout()
            invalidate()
        } else {
            visibility = if (safeTotal <= 1) GONE else VISIBLE
        }
    }

    fun setColors(active: Int, inactive: Int) {
        val nextInactive = ColorUtils.setAlphaComponent(inactive, 110)
        if (activeColor != active || inactiveColor != nextInactive) {
            activeColor = active
            inactiveColor = nextInactive
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalWidth = if (pageCount <= 1) {
            0
        } else {
            (activeWidth + (pageCount - 1) * (dotSize + gap) + paddingLeft + paddingRight).toInt()
        }
        val desiredH = (dotSize + dp(8) + paddingTop + paddingBottom).toInt()
        setMeasuredDimension(
            resolveSize(totalWidth, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (pageCount <= 1) return

        val contentW = activeWidth + (pageCount - 1) * (dotSize + gap)
        var x = (width - contentW) * 0.5f
        val cy = height * 0.5f
        val r = dotSize * 0.5f

        for (i in 0 until pageCount) {
            val isSelected = i == currentPage
            val w = if (isSelected) activeWidth else dotSize
            paint.color = if (isSelected) activeColor else inactiveColor
            rect.set(x, cy - r, x + w, cy + r)
            canvas.drawRoundRect(rect, r, r, paint)
            x += w + gap
        }
    }

    private fun dp(v: Int): Float = v * resources.displayMetrics.density
}
