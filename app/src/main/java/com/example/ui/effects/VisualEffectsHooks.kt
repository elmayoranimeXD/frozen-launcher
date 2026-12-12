package com.example.ui.effects

import android.view.ViewGroup
import com.example.data.prefs.PerformanceProfile

/**
 * Ganchos de extensión para efectos visuales futuros (parallax en el escritorio,
 * partículas sutiles en perfil Completo) sin implementar ni reservar memoria extra en v2.
 */
interface VisualEffectsHook {
    fun onAttach(container: ViewGroup, profile: PerformanceProfile) {}
    fun onDetach() {}
    fun onScrollOrParallax(xOffset: Float, yOffset: Float, profile: PerformanceProfile) {}
    fun onDrawerPullProgress(progress: Float, profile: PerformanceProfile) {}
    fun onAmbientFrame(frameDeltaMs: Long, profile: PerformanceProfile) {}
}

/**
 * Implementación nula (cero asignaciones, cero hilos) utilizada en v2.
 */
object NoOpVisualEffectsHook : VisualEffectsHook
