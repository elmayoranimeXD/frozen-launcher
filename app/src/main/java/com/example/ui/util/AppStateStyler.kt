package com.example.ui.util

import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.example.theme.ResolvedFrostTheme

/**
 * Unifica la representación visual de los 6 estados de apps e iconos (`AppVisualState`)
 * entre el escritorio, cajón de apps, barra de apps y Galería de estilo.
 */
object AppStateStyler {

    private val frozenFilter = ColorMatrixColorFilter(
        ColorMatrix().apply { setSaturation(0.18f) }
    )

    private val disabledFilter = ColorMatrixColorFilter(
        ColorMatrix().apply { setSaturation(0.35f) }
    )

    fun stateForApp(
        isSuspended: Boolean,
        isEnabled: Boolean = true,
        isDragging: Boolean = false,
        isFocused: Boolean = false,
        isPressed: Boolean = false
    ): AppVisualState = when {
        isDragging -> AppVisualState.DRAGGING
        !isEnabled -> AppVisualState.DISABLED
        isSuspended -> AppVisualState.FROZEN
        isPressed -> AppVisualState.PRESSED
        isFocused -> AppVisualState.FOCUSED
        else -> AppVisualState.NORMAL
    }

    fun applyIconState(
        iconView: ImageView,
        labelView: TextView? = null,
        badgeView: View? = null,
        containerView: View? = null,
        state: AppVisualState,
        theme: ResolvedFrostTheme? = null
    ) {
        when (state) {
            AppVisualState.NORMAL -> {
                iconView.clearColorFilter()
                iconView.alpha = 1.0f
                labelView?.alpha = 1.0f
                badgeView?.visibility = View.GONE
                containerView?.alpha = 1.0f
                containerView?.scaleX = 1.0f
                containerView?.scaleY = 1.0f
                clearFocusRing(containerView)
            }
            AppVisualState.PRESSED -> {
                iconView.clearColorFilter()
                iconView.alpha = 0.92f
                labelView?.alpha = 1.0f
                badgeView?.visibility = View.GONE
                containerView?.alpha = 1.0f
                containerView?.scaleX = 0.96f
                containerView?.scaleY = 0.96f
            }
            AppVisualState.FOCUSED -> {
                iconView.clearColorFilter()
                iconView.alpha = 1.0f
                labelView?.alpha = 1.0f
                badgeView?.visibility = View.GONE
                containerView?.alpha = 1.0f
                if (containerView != null && theme != null) {
                    applyFocusRing(containerView, theme)
                }
            }
            AppVisualState.DRAGGING -> {
                iconView.clearColorFilter()
                iconView.alpha = 0.55f
                labelView?.alpha = 0.45f
                badgeView?.visibility = View.GONE
                containerView?.alpha = 0.28f
                containerView?.scaleX = 1.06f
                containerView?.scaleY = 1.06f
            }
            AppVisualState.DISABLED -> {
                iconView.colorFilter = disabledFilter
                iconView.alpha = 0.38f
                labelView?.alpha = 0.48f
                badgeView?.visibility = View.GONE
                containerView?.alpha = 0.72f
            }
            AppVisualState.FROZEN -> {
                iconView.colorFilter = frozenFilter
                iconView.alpha = 0.62f
                labelView?.alpha = 0.76f
                badgeView?.visibility = View.VISIBLE
                containerView?.alpha = 1.0f
            }
        }
    }

    fun attachFocusFeedback(
        view: View,
        themeProvider: () -> ResolvedFrostTheme
    ) {
        view.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                applyFocusRing(v, themeProvider())
            } else {
                clearFocusRing(v)
            }
        }
    }

    fun applyFocusRing(view: View, theme: ResolvedFrostTheme) {
        val density = view.resources.displayMetrics.density
        val strokePx = (2f * density).toInt().coerceAtLeast(2)
        val radiusPx = (theme.iconCornerRadiusDp + 4f) * density
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(ColorUtils.setAlphaComponent(theme.accentColor, 26))
            setStroke(strokePx, theme.accentColor)
        }
    }

    fun clearFocusRing(view: View?) {
        if (view == null) return
        if (view.background is GradientDrawable) {
            view.setBackgroundColor(Color.TRANSPARENT)
        }
    }
}
