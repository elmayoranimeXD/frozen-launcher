package com.example.ui.home

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * Contenedor raíz de MainActivity que intercepta de forma limpia todos los MotionEvent
 * únicamente cuando hay un arrastre de icono/carpeta activo en el escritorio.
 * Así, aunque cambie de página o se oculte la capa de carpeta abierta, el arrastre nunca se corta.
 */
class DragHostFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var dragTouchInterceptor: ((MotionEvent) -> Boolean)? = null
    var isDragActiveProvider: (() -> Boolean)? = null

    private var lastRawX: Float = 0f
    private var lastRawY: Float = 0f

    fun getLastPointerScreenCoords(): Pair<Float, Float> = lastRawX to lastRawY

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_MOVE) {
            lastRawX = ev.rawX
            lastRawY = ev.rawY
        }
        if (isDragActiveProvider?.invoke() == true) {
            val handled = dragTouchInterceptor?.invoke(ev) == true
            if (handled) return true
        }
        return super.dispatchTouchEvent(ev)
    }
}
