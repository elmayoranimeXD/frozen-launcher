package com.example.ui.home

import android.content.Context
import android.util.AttributeSet
import android.util.SparseArray
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.OverScroller
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.theme.ResolvedFrostTheme
import kotlin.math.abs

/**
 * Paginador horizontal ligero para el escritorio con cuadrícula:
 * - Crea y mantiene adjunta ÚNICAMENTE la página visible cuando está en reposo,
 *   e instancia la adyacente solo durante el deslizamiento, reciclando vistas de página y celda.
 * - Nunca intercepta gestos verticales (permite deslizar arriba para abrir el cajón).
 */
class DesktopPagerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ViewGroup(context, attrs, defStyleAttr) {

    var pageCount: Int = 1
        private set
    var currentPage: Int = 0
        private set
    var isPageSwipeLocked: Boolean = false

    var onPageChanged: ((Int) -> Unit)? = null
    var pageBinder: ((DesktopGridPageView, Int) -> Unit)? = null

    private val activePages = SparseArray<DesktopGridPageView>()
    private val recycledPages = ArrayDeque<DesktopGridPageView>()
    private val recycledTiles = ArrayDeque<DesktopTileView>()
    private val recycledWidgets = ArrayDeque<DesktopWidgetView>()

    private val scroller = OverScroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocityPx = (520f * resources.displayMetrics.density)

    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var isDraggingHorizontally = false

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun acquireTileView(): DesktopTileView {
        return recycledTiles.removeLastOrNull() ?: DesktopTileView(context)
    }

    fun acquireWidgetView(): DesktopWidgetView {
        return recycledWidgets.removeLastOrNull() ?: DesktopWidgetView(context)
    }

    fun releasePageChildren(pageView: DesktopGridPageView) {
        for (i in pageView.childCount - 1 downTo 0) {
            val child = pageView.getChildAt(i)
            pageView.removeViewAt(i)
            when (child) {
                is DesktopTileView -> {
                    child.unbind()
                    if (recycledTiles.size < 48) {
                        recycledTiles.addLast(child)
                    }
                }
                is DesktopWidgetView -> {
                    child.unbind()
                    if (recycledWidgets.size < 16) {
                        recycledWidgets.addLast(child)
                    }
                }
            }
        }
    }

    fun setPages(totalPages: Int, targetPage: Int? = null) {
        val safeCount = totalPages.coerceAtLeast(1)
        pageCount = safeCount
        val resolvedPage = (targetPage ?: currentPage).coerceIn(0, safeCount - 1)
        val pageChanged = resolvedPage != currentPage
        currentPage = resolvedPage

        if (!scroller.isFinished) {
            scroller.abortAnimation()
        }
        val pageW = width
        if (pageW > 0) {
            scrollTo(currentPage * pageW, 0)
        }
        syncVisiblePages(includeAdjacent = false, forceRebind = true)
        if (pageChanged) {
            onPageChanged?.invoke(currentPage)
        }
    }

    fun refreshVisiblePages() {
        syncVisiblePages(includeAdjacent = !scroller.isFinished || isDraggingHorizontally, forceRebind = true)
    }

    fun snapToPage(targetPage: Int, smooth: Boolean = true) {
        val clamped = targetPage.coerceIn(0, pageCount - 1)
        val pageW = width
        if (clamped != currentPage) {
            currentPage = clamped
            onPageChanged?.invoke(currentPage)
        }
        if (pageW <= 0) {
            syncVisiblePages(includeAdjacent = false, forceRebind = true)
            return
        }
        val targetX = clamped * pageW
        val dx = targetX - scrollX
        if (!smooth || dx == 0) {
            if (!scroller.isFinished) scroller.abortAnimation()
            scrollTo(targetX, 0)
            syncVisiblePages(includeAdjacent = false, forceRebind = false)
        } else {
            syncVisiblePages(includeAdjacent = true, forceRebind = false)
            scroller.startScroll(scrollX, 0, dx, 0, 220)
            postInvalidateOnAnimation()
        }
    }

    fun currentVisiblePageView(): DesktopGridPageView? = activePages.get(currentPage)

    fun attachedPageCount(): Int = activePages.size()

    fun notifyIconsReady(
        readyPackages: Set<String>,
        iconCache: AppIconCache,
        theme: ResolvedFrostTheme,
        appsByPkg: Map<String, AppEntryEntity> = emptyMap()
    ) {
        for (i in 0 until activePages.size()) {
            activePages.valueAt(i).notifyIconsReady(readyPackages, iconCache, theme, appsByPkg)
        }
    }

    fun updateWidgetTelemetry(snapshot: com.example.monitor.SystemTelemetrySnapshot) {
        for (i in 0 until activePages.size()) {
            activePages.valueAt(i).updateWidgetTelemetry(snapshot)
        }
    }

    fun updateSmartDesktop(
        snapshot: com.example.smart.SmartDesktopSnapshot,
        iconCache: AppIconCache?,
        appsByPkg: Map<String, AppEntryEntity>
    ) {
        for (i in 0 until activePages.size()) {
            activePages.valueAt(i).updateSmartDesktop(snapshot, iconCache, appsByPkg)
        }
    }

    fun updatePrivateSpaceCount(hiddenCount: Int) {
        for (i in 0 until activePages.size()) {
            activePages.valueAt(i).updatePrivateSpaceCount(hiddenCount)
        }
    }

    fun updateControlPanelState(state: com.example.control.ControlPanelState) {
        for (i in 0 until activePages.size()) {
            activePages.valueAt(i).updateControlPanelState(state)
        }
    }

    fun hasVisibleControlPanelWidgetOnCurrentPage(): Boolean {
        return currentVisiblePageView()?.hasVisibleControlPanelWidget() == true
    }

    fun isScreenPointOnEmptyDesktopSpace(rawX: Float, rawY: Float): Boolean {
        val page = currentVisiblePageView() ?: return false
        val loc = IntArray(2)
        page.getLocationOnScreen(loc)
        val localX = rawX - loc[0]
        val localY = rawY - loc[1]
        if (localX < 0f || localY < 0f || localX > page.width || localY > page.height) {
            return false
        }
        return page.isLocalPointOnEmptyCell(localX, localY)
    }

    fun hasVisibleSmartWidgetOnCurrentPage(): Boolean {
        return currentVisiblePageView()?.hasVisibleSmartWidget() == true
    }

    fun setActiveResizeWidgetId(widgetId: String?) {
        for (i in 0 until activePages.size()) {
            activePages.valueAt(i).setActiveResizeWidgetId(widgetId)
        }
    }

    fun clearPool() {
        for (i in 0 until activePages.size()) {
            releasePageChildren(activePages.valueAt(i))
        }
        activePages.clear()
        removeAllViews()
        recycledPages.clear()
        recycledTiles.clear()
        recycledWidgets.clear()
        onPageChanged = null
        pageBinder = null
    }

    private fun ensurePageAttached(pageIndex: Int, forceRebind: Boolean): DesktopGridPageView {
        val existing = activePages.get(pageIndex)
        if (existing != null) {
            if (forceRebind) {
                pageBinder?.invoke(existing, pageIndex)
            }
            return existing
        }
        val pageView = recycledPages.removeLastOrNull() ?: DesktopGridPageView(context)
        pageView.pageIndex = pageIndex
        activePages.put(pageIndex, pageView)
        addView(pageView)
        pageBinder?.invoke(pageView, pageIndex)
        return pageView
    }

    private fun syncVisiblePages(includeAdjacent: Boolean, forceRebind: Boolean) {
        val keep = HashSet<Int>(3)
        keep.add(currentPage)
        if (includeAdjacent) {
            if (currentPage - 1 >= 0) keep.add(currentPage - 1)
            if (currentPage + 1 < pageCount) keep.add(currentPage + 1)
            val w = width
            if (w > 0) {
                val leftIdx = (scrollX / w).coerceIn(0, pageCount - 1)
                val rightIdx = ((scrollX + w - 1) / w).coerceIn(0, pageCount - 1)
                keep.add(leftIdx)
                keep.add(rightIdx)
            }
        }

        // Retirar páginas no visibles para mantener solo las visibles en memoria/árbol de vistas
        for (i in activePages.size() - 1 downTo 0) {
            val idx = activePages.keyAt(i)
            if (!keep.contains(idx)) {
                val pv = activePages.valueAt(i)
                activePages.removeAt(i)
                removeView(pv)
                releasePageChildren(pv)
                pv.clearDropHighlight()
                if (recycledPages.size < 2) {
                    recycledPages.addLast(pv)
                }
            }
        }

        for (idx in keep) {
            ensurePageAttached(idx, forceRebind = forceRebind)
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val childWSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val childHSpec = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) {
            getChildAt(i).measure(childWSpec, childHSpec)
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until activePages.size()) {
            val pageIndex = activePages.keyAt(i)
            val pageView = activePages.valueAt(i)
            val left = pageIndex * w
            pageView.layout(left, 0, left + w, h)
        }
        if (w > 0 && scroller.isFinished && !isDraggingHorizontally) {
            val targetX = currentPage * w
            if (scrollX != targetX) {
                scrollTo(targetX, 0)
            }
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isPageSwipeLocked || pageCount <= 1) {
            return false
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastTouchX = ev.x
                isDraggingHorizontally = false
                if (!scroller.isFinished) {
                    scroller.abortAnimation()
                    isDraggingHorizontally = true
                    return true
                }
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDraggingHorizontally) return true
                velocityTracker?.addMovement(ev)
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.25f) {
                    isDraggingHorizontally = true
                    lastTouchX = ev.x
                    parent?.requestDisallowInterceptTouchEvent(true)
                    syncVisiblePages(includeAdjacent = true, forceRebind = false)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDraggingHorizontally = false
                recycleVelocityTracker()
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isPageSwipeLocked || pageCount <= 1) {
            return false
        }
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain()
        }
        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastTouchX = event.x
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = lastTouchX - event.x
                lastTouchX = event.x
                if (!isDraggingHorizontally && abs(event.x - downX) > touchSlop) {
                    isDraggingHorizontally = true
                    syncVisiblePages(includeAdjacent = true, forceRebind = false)
                }
                val maxScroll = ((pageCount - 1) * width).coerceAtLeast(0)
                val nextX = (scrollX + dx.toInt()).coerceIn(0, maxScroll)
                scrollTo(nextX, 0)
                syncVisiblePages(includeAdjacent = true, forceRebind = false)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pageW = width.coerceAtLeast(1)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val target = when {
                    vx <= -minFlingVelocityPx -> (currentPage + 1).coerceIn(0, pageCount - 1)
                    vx >= minFlingVelocityPx -> (currentPage - 1).coerceIn(0, pageCount - 1)
                    else -> ((scrollX + pageW / 2) / pageW).coerceIn(0, pageCount - 1)
                }
                isDraggingHorizontally = false
                recycleVelocityTracker()
                snapToPage(target, smooth = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, scroller.currY)
            postInvalidateOnAnimation()
        } else if (!isDraggingHorizontally && activePages.size() > 1) {
            syncVisiblePages(includeAdjacent = false, forceRebind = false)
        }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
