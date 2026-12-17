package com.example.ui.home

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * Contenedor de la pantalla principal que gestiona el gesto de deslizar hacia arriba
 * desde el espacio vacío o el dock para abrir el cajón de apps siguiendo al dedo.
 *
 * Reglas de no-interferencia:
 * - No intercepta toques simples ni pulsaciones largas (el movimiento debe superar `touchSlop`).
 * - Si el toque inicia dentro de `rvFolders` y las carpetas aún pueden hacer scroll hacia abajo
 *   (`canScrollVertically(1)`), cede el control al `RecyclerView` sin robarle el scroll.
 */
class SwipeUpHomeLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {

    interface DrawerDragCallback {
        fun canBeginDrawerDrag(): Boolean
        fun onDrawerDragStarted()
        fun onDrawerDragProgress(progress: Float)
        fun onDrawerDragReleased(shouldOpen: Boolean, velocityY: Float)
    }

    var foldersRecyclerView: RecyclerView? = null
    var drawerDragCallback: DrawerDragCallback? = null
    var isDragInProgressProvider: (() -> Boolean)? = null
    var canBeginSwipeDownControlPanel: ((rawX: Float, rawY: Float) -> Boolean)? = null
    var onSwipeDownControlPanelTriggered: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val topSystemEdgeExclusionPx = (64f * resources.displayMetrics.density)
    private val minFlingVelocityPx = (650f * resources.displayMetrics.density)
    private val hitRect = Rect()

    private var downX = 0f
    private var downY = 0f
    private var downRawX = 0f
    private var downRawY = 0f
    private var startedInsideScrollableFolders = false
    private var canSwipeDownThisGesture = false
    private var isDraggingDrawer = false
    private var swipeDownFiredThisGesture = false
    private var gestureBlockedByChildScroll = false
    private var velocityTracker: VelocityTracker? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isDragInProgressProvider?.invoke() == true) {
            isDraggingDrawer = false
            recycleVelocityTracker()
            return false
        }
        val callback = drawerDragCallback ?: return super.onInterceptTouchEvent(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                downRawX = ev.rawX
                downRawY = ev.rawY
                isDraggingDrawer = false
                swipeDownFiredThisGesture = false
                gestureBlockedByChildScroll = false
                startedInsideScrollableFolders = isPointOverView(foldersRecyclerView, ev.x, ev.y)
                // Reservar el borde superior (64 dp) para la cortina de notificaciones del sistema
                canSwipeDownThisGesture = !startedInsideScrollableFolders &&
                    downY >= topSystemEdgeExclusionPx &&
                    canBeginSwipeDownControlPanel?.invoke(downRawX, downRawY) == true
                recycleVelocityTracker()
                if (callback.canBeginDrawerDrag()) {
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDraggingDrawer) return true
                if (swipeDownFiredThisGesture) return true
                if (gestureBlockedByChildScroll || !callback.canBeginDrawerDrag()) return false

                velocityTracker?.addMovement(ev)
                val dx = ev.x - downX
                val dy = ev.y - downY

                // Movimiento horizontal dominante -> no es gesto vertical
                if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                    gestureBlockedByChildScroll = true
                    return false
                }

                // Deslizamiento hacia arriba (dy negativo) mayor que touchSlop -> cajón de apps
                if (dy < -touchSlop && abs(dy) > abs(dx) * 1.2f) {
                    val rv = foldersRecyclerView
                    if (startedInsideScrollableFolders && rv != null && rv.canScrollVertically(1)) {
                        // La lista de carpetas aún puede desplazarse hacia abajo: no robar el scroll
                        gestureBlockedByChildScroll = true
                        return false
                    }
                    isDraggingDrawer = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    callback.onDrawerDragStarted()
                    callback.onDrawerDragProgress(computeProgress(dy))
                    return true
                }

                // Deslizamiento hacia abajo en zona vacía del escritorio -> hoja flotante Panel de control
                if (canSwipeDownThisGesture &&
                    dy > touchSlop * 1.5f &&
                    abs(dy) > abs(dx) * 1.3f
                ) {
                    swipeDownFiredThisGesture = true
                    canSwipeDownThisGesture = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onSwipeDownControlPanelTriggered?.invoke()
                    return true
                }

                // Deslizamiento hacia abajo dentro de carpetas -> ceder al RecyclerView
                if (dy > touchSlop && startedInsideScrollableFolders) {
                    gestureBlockedByChildScroll = true
                    return false
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                recycleVelocityTracker()
                isDraggingDrawer = false
                swipeDownFiredThisGesture = false
                canSwipeDownThisGesture = false
                gestureBlockedByChildScroll = false
            }
        }

        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val callback = drawerDragCallback ?: return super.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!callback.canBeginDrawerDrag()) return false
                downX = event.x
                downY = event.y
                isDraggingDrawer = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                if (!isDraggingDrawer) {
                    if (dy < -touchSlop && abs(dy) > abs(dx) * 1.2f && callback.canBeginDrawerDrag()) {
                        isDraggingDrawer = true
                        callback.onDrawerDragStarted()
                    }
                }
                if (isDraggingDrawer) {
                    callback.onDrawerDragProgress(computeProgress(dy))
                    return true
                }
            }

            MotionEvent.ACTION_UP -> {
                if (isDraggingDrawer) {
                    velocityTracker?.addMovement(event)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    val dy = event.y - downY
                    val progress = computeProgress(dy)
                    val shouldOpen = progress >= OPEN_PROGRESS_THRESHOLD ||
                        (vy < -minFlingVelocityPx && dy < -touchSlop)
                    isDraggingDrawer = false
                    recycleVelocityTracker()
                    callback.onDrawerDragReleased(shouldOpen, vy)
                    return true
                }
                recycleVelocityTracker()
            }

            MotionEvent.ACTION_CANCEL -> {
                if (isDraggingDrawer) {
                    isDraggingDrawer = false
                    recycleVelocityTracker()
                    callback.onDrawerDragReleased(shouldOpen = false, velocityY = 0f)
                    return true
                }
                recycleVelocityTracker()
            }
        }
        return super.onTouchEvent(event)
    }

    private fun computeProgress(dy: Float): Float {
        if (dy >= 0f) return 0f
        val range = (height * 0.42f).coerceAtLeast(180f * resources.displayMetrics.density)
        return (-dy / range).coerceIn(0f, 1f)
    }

    private fun isPointOverView(view: View?, x: Float, y: Float): Boolean {
        if (view == null || view.visibility != View.VISIBLE) return false
        view.getHitRect(hitRect)
        return hitRect.contains(x.toInt(), y.toInt())
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    companion object {
        const val OPEN_PROGRESS_THRESHOLD = 0.25f
    }
}
