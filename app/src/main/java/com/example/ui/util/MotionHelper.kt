package com.example.ui.util

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.example.data.prefs.PerformanceProfile
import com.example.theme.ResolvedFrostTheme

/**
 * Microinteracciones discretas basadas exclusivamente en transform (`scaleX`/`scaleY`) y `alpha`,
 * con curvas de desaceleración suaves y respeto estricto al `PerformanceProfile` del tema.
 */
object MotionHelper {

    private val pressDecelerate = DecelerateInterpolator(1.35f)
    private val recedeDecelerate = DecelerateInterpolator(1.45f)

    /**
     * Retroalimentación táctil visual de pulsación (`0.96f`) sin interferir con click,
     * long-click ni arrastre (siempre devuelve `false`). Desactivada en perfil Ligero.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachPressScaleFeedback(
        view: View,
        themeProvider: () -> ResolvedFrostTheme
    ) {
        view.setOnTouchListener { v, event ->
            val profile = themeProvider().performanceProfile
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (profile != PerformanceProfile.LIGHT) {
                        v.animate().cancel()
                        v.animate()
                            .scaleX(0.96f)
                            .scaleY(0.96f)
                            .alpha(0.90f)
                            .setDuration(75L)
                            .setInterpolator(pressDecelerate)
                            .start()
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    if (profile == PerformanceProfile.LIGHT) {
                        v.scaleX = 1f
                        v.scaleY = 1f
                        v.alpha = 1f
                    } else {
                        v.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(120L)
                            .setInterpolator(pressDecelerate)
                            .start()
                    }
                }
            }
            false
        }
    }

    /**
     * Retroceso discreto del escritorio (`0.97f` escala + `0.92f` opacidad) al abrir carpeta
     * flotante, cajón de apps o ajustes. En perfil Ligero permanece fijo en `1.0f`.
     */
    fun setDesktopReceded(
        homeContent: View?,
        receded: Boolean,
        theme: ResolvedFrostTheme
    ) {
        val target = homeContent ?: return
        target.animate().cancel()

        if (theme.performanceProfile == PerformanceProfile.LIGHT) {
            target.scaleX = 1.0f
            target.scaleY = 1.0f
            target.alpha = 1.0f
            return
        }

        val targetScale = if (receded) 0.97f else 1.0f
        val targetAlpha = if (receded) 0.92f else 1.0f
        val duration = if (receded) 200L else 180L
        target.animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .alpha(targetAlpha)
            .setDuration(duration)
            .setInterpolator(recedeDecelerate)
            .start()
    }
}
