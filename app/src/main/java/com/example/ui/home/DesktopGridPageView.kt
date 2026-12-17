package com.example.ui.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.monitor.SystemTelemetrySnapshot
import com.example.smart.SmartDesktopSnapshot
import com.example.theme.ResolvedFrostTheme
import kotlin.math.hypot

/**
 * ViewGroup propio por página del escritorio.
 * Posiciona directamente cada elemento por su coordenada (column, row, spanX, spanY) sin anidar layouts.
 * Permite huecos libres arbitrarios y resalta la celda o bloque multicelda destino durante el arrastre.
 */
class DesktopGridPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ViewGroup(context, attrs, defStyleAttr) {

    class LayoutParams(
        val column: Int,
        val row: Int,
        val spanX: Int = 1,
        val spanY: Int = 1
    ) : ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)

    var columns: Int = 4
        private set
    var rows: Int = 6
        private set
    var pageIndex: Int = 0
    var onEmptySpaceLongPress: ((pageIndex: Int, col: Int, row: Int) -> Unit)? = null
    var onEmptySpaceDoubleTap: (() -> Unit)? = null

    private var highlightedCol: Int = -1
    private var highlightedRow: Int = -1
    private var highlightSpanX: Int = 1
    private var highlightSpanY: Int = 1
    private var highlightMergeTarget: Boolean = false
    private var accentColor: Int = 0xFF4F7CAC.toInt()

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
    private val doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong().coerceIn(220L, 380L)
    private val longPressHandler = Handler(Looper.getMainLooper())
    private var emptyDownX = 0f
    private var emptyDownY = 0f
    private var pendingEmptyCol = -1
    private var pendingEmptyRow = -1
    private var emptyLongPressFired = false
    private var lastEmptyTapMs = 0L
    private var lastEmptyTapX = 0f
    private var lastEmptyTapY = 0f
    private val emptyLongPressRunnable = Runnable {
        if (pendingEmptyCol >= 0 && pendingEmptyRow >= 0 && isAttachedToWindow) {
            emptyLongPressFired = true
            onEmptySpaceLongPress?.invoke(pageIndex, pendingEmptyCol, pendingEmptyRow)
        }
    }

    private val highlightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val highlightStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val highlightRect = RectF()

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    fun setGridDimensions(cols: Int, rowsCount: Int) {
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rowsCount.coerceIn(4, 8)
        if (columns != safeCols || rows != safeRows) {
            columns = safeCols
            rows = safeRows
            requestLayout()
        }
    }

    fun updateAccentColor(color: Int) {
        if (accentColor != color) {
            accentColor = color
            if (highlightedCol >= 0) invalidate()
        }
    }

    fun setDropHighlight(
        col: Int,
        row: Int,
        isMergeTarget: Boolean,
        spanX: Int = 1,
        spanY: Int = 1
    ) {
        val safeSx = spanX.coerceIn(1, columns)
        val safeSy = spanY.coerceIn(1, rows)
        if (highlightedCol == col &&
            highlightedRow == row &&
            highlightSpanX == safeSx &&
            highlightSpanY == safeSy &&
            highlightMergeTarget == isMergeTarget
        ) {
            return
        }
        highlightedCol = col
        highlightedRow = row
        highlightSpanX = safeSx
        highlightSpanY = safeSy
        highlightMergeTarget = isMergeTarget
        invalidate()
    }

    fun clearDropHighlight() {
        if (highlightedCol >= 0 || highlightedRow >= 0) {
            highlightedCol = -1
            highlightedRow = -1
            highlightSpanX = 1
            highlightSpanY = 1
            highlightMergeTarget = false
            invalidate()
        }
    }

    fun cellAtLocalPoint(x: Float, y: Float): Pair<Int, Int>? {
        val availW = (width - paddingLeft - paddingRight)
        val availH = (height - paddingTop - paddingBottom)
        if (availW <= 0 || availH <= 0) return null
        val relX = (x - paddingLeft)
        val relY = (y - paddingTop)
        if (relX < 0f || relY < 0f || relX > availW || relY > availH) return null
        val col = ((relX / availW) * columns).toInt().coerceIn(0, columns - 1)
        val row = ((relY / availH) * rows).toInt().coerceIn(0, rows - 1)
        return col to row
    }

    fun tileViewAtCell(col: Int, row: Int): DesktopTileView? {
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i) as? DesktopTileView ?: continue
            val lp = child.layoutParams as? LayoutParams ?: continue
            val sx = lp.spanX.coerceAtLeast(1)
            val sy = lp.spanY.coerceAtLeast(1)
            if (col in lp.column until (lp.column + sx) &&
                row in lp.row until (lp.row + sy)
            ) {
                return child
            }
        }
        return null
    }

    fun widgetViewAtCell(col: Int, row: Int): DesktopWidgetView? {
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            val lp = child.layoutParams as? LayoutParams ?: continue
            val sx = lp.spanX.coerceAtLeast(1)
            val sy = lp.spanY.coerceAtLeast(1)
            if (col in lp.column until (lp.column + sx) &&
                row in lp.row until (lp.row + sy)
            ) {
                return child
            }
        }
        return null
    }

    fun hasItemAtCell(col: Int, row: Int): Boolean =
        tileViewAtCell(col, row) != null || widgetViewAtCell(col, row) != null

    fun isLocalPointOnEmptyCell(x: Float, y: Float): Boolean {
        val cell = cellAtLocalPoint(x, y) ?: return false
        return !hasItemAtCell(cell.first, cell.second)
    }

    fun findTileViewById(itemId: String): DesktopTileView? {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopTileView ?: continue
            if (child.boundTile?.id == itemId) return child
        }
        return null
    }

    fun findWidgetViewById(itemId: String): DesktopWidgetView? {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            if (child.boundTile?.id == itemId) return child
        }
        return null
    }

    fun updateWidgetTelemetry(snapshot: SystemTelemetrySnapshot) {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            child.updateTelemetry(snapshot)
        }
    }

    fun updateSmartDesktop(
        snapshot: SmartDesktopSnapshot,
        iconCache: AppIconCache?,
        appsByPkg: Map<String, AppEntryEntity>
    ) {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            if (child.boundTile?.widgetType?.isSmartWidget == true) {
                child.updateSmartDesktop(snapshot, iconCache, appsByPkg)
            }
        }
    }

    fun updatePrivateSpaceCount(hiddenCount: Int) {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            if (child.boundTile?.widgetType == DesktopWidgetType.PRIVATE_SPACE) {
                child.updatePrivateSpaceCount(hiddenCount)
            }
        }
    }

    fun updateControlPanelState(state: com.example.control.ControlPanelState) {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            if (child.boundTile?.widgetType == DesktopWidgetType.CONTROL_PANEL) {
                child.updateControlPanelState(state)
            }
        }
    }

    fun hasVisibleControlPanelWidget(): Boolean {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            if (child.boundTile?.widgetType == DesktopWidgetType.CONTROL_PANEL) return true
        }
        return false
    }

    fun hasVisibleSmartWidget(): Boolean {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            if (child.boundTile?.widgetType?.isSmartWidget == true) return true
        }
        return false
    }

    fun setActiveResizeWidgetId(widgetId: String?) {
        for (i in 0 until childCount) {
            val child = getChildAt(i) as? DesktopWidgetView ?: continue
            child.setResizeMode(widgetId != null && child.boundTile?.id == widgetId)
        }
    }

    fun notifyIconsReady(
        readyPackages: Set<String>,
        iconCache: AppIconCache,
        theme: ResolvedFrostTheme,
        appsByPkg: Map<String, AppEntryEntity> = emptyMap()
    ) {
        if (readyPackages.isEmpty()) return
        for (i in 0 until childCount) {
            val view = getChildAt(i)
            when (view) {
                is DesktopTileView -> {
                    val tile = view.boundTile ?: continue
                    val touches = when (tile) {
                        is DesktopTileModel.AppTile -> readyPackages.contains(tile.app.packageName)
                        is DesktopTileModel.FolderTile -> tile.apps.take(9).any { readyPackages.contains(it.packageName) }
                        is DesktopTileModel.WidgetTile -> false
                    }
                    if (touches) {
                        view.refreshIconOnly(iconCache, theme)
                    }
                }
                is DesktopWidgetView -> {
                    val tile = view.boundTile ?: continue
                    val touches = when {
                        tile.widgetType == DesktopWidgetType.APP_BAR ->
                            tile.config.appBarPackages.any { readyPackages.contains(it) }
                        tile.widgetType.isSmartWidget ->
                            view.displayedSmartOrBarPackages().any { readyPackages.contains(it) }
                        else -> false
                    }
                    if (touches) {
                        view.refreshAppBarIcons(iconCache, appsByPkg)
                    }
                }
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val listener = onEmptySpaceLongPress ?: return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelEmptyLongPress()
                val cell = cellAtLocalPoint(event.x, event.y) ?: return false
                if (hasItemAtCell(cell.first, cell.second)) return false
                emptyDownX = event.x
                emptyDownY = event.y
                pendingEmptyCol = cell.first
                pendingEmptyRow = cell.second
                emptyLongPressFired = false
                longPressHandler.postDelayed(emptyLongPressRunnable, longPressTimeoutMs)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pendingEmptyCol >= 0) {
                    val dist = hypot((event.x - emptyDownX).toDouble(), (event.y - emptyDownY).toDouble())
                    if (dist > touchSlop) {
                        cancelEmptyLongPress()
                    }
                }
                return !emptyLongPressFired && pendingEmptyCol >= 0
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasPendingEmptyTap = !emptyLongPressFired && pendingEmptyCol >= 0
                val handled = emptyLongPressFired || pendingEmptyCol >= 0
                cancelEmptyLongPress()
                if (event.actionMasked == MotionEvent.ACTION_UP && wasPendingEmptyTap) {
                    val doubleTapCb = onEmptySpaceDoubleTap
                    if (doubleTapCb != null) {
                        val now = android.os.SystemClock.uptimeMillis()
                        val dist = hypot((event.x - lastEmptyTapX).toDouble(), (event.y - lastEmptyTapY).toDouble())
                        if (now - lastEmptyTapMs in 40L..doubleTapTimeoutMs && dist <= touchSlop * 2.6f) {
                            lastEmptyTapMs = 0L
                            doubleTapCb.invoke()
                        } else {
                            lastEmptyTapMs = now
                            lastEmptyTapX = event.x
                            lastEmptyTapY = event.y
                        }
                    }
                }
                return handled
            }
        }
        return super.onTouchEvent(event)
    }

    private fun cancelEmptyLongPress() {
        longPressHandler.removeCallbacks(emptyLongPressRunnable)
        pendingEmptyCol = -1
        pendingEmptyRow = -1
    }

    override fun onDetachedFromWindow() {
        cancelEmptyLongPress()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val availW = (width - paddingLeft - paddingRight).coerceAtLeast(columns)
        val availH = (height - paddingTop - paddingBottom).coerceAtLeast(rows)
        val cellW = availW / columns
        val cellH = availH / rows

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != GONE) {
                val lp = child.layoutParams as? LayoutParams
                val sx = (lp?.spanX ?: 1).coerceIn(1, columns)
                val sy = (lp?.spanY ?: 1).coerceIn(1, rows)
                child.measure(
                    MeasureSpec.makeMeasureSpec(cellW * sx, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(cellH * sy, MeasureSpec.EXACTLY)
                )
            }
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val availW = (r - l - paddingLeft - paddingRight).coerceAtLeast(columns)
        val availH = (b - t - paddingTop - paddingBottom).coerceAtLeast(rows)
        val cellW = availW / columns
        val cellH = availH / rows

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val lp = child.layoutParams as? LayoutParams ?: LayoutParams(0, 0)
            val sx = lp.spanX.coerceIn(1, columns)
            val sy = lp.spanY.coerceIn(1, rows)
            val c = lp.column.coerceIn(0, (columns - sx).coerceAtLeast(0))
            val row = lp.row.coerceIn(0, (rows - sy).coerceAtLeast(0))
            val left = paddingLeft + c * cellW
            val top = paddingTop + row * cellH
            child.layout(left, top, left + cellW * sx, top + cellH * sy)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (highlightedCol in 0 until columns && highlightedRow in 0 until rows) {
            val availW = (width - paddingLeft - paddingRight).toFloat()
            val availH = (height - paddingTop - paddingBottom).toFloat()
            if (availW <= 0f || availH <= 0f) return
            val cellW = availW / columns
            val cellH = availH / rows
            val sx = highlightSpanX.coerceIn(1, columns - highlightedCol)
            val sy = highlightSpanY.coerceIn(1, rows - highlightedRow)
            val inset = 4f * resources.displayMetrics.density
            val left = paddingLeft + highlightedCol * cellW + inset
            val top = paddingTop + highlightedRow * cellH + inset
            highlightRect.set(
                left,
                top,
                left + cellW * sx - inset * 2f,
                top + cellH * sy - inset * 2f
            )

            highlightFillPaint.color = ColorUtils.setAlphaComponent(
                accentColor,
                if (highlightMergeTarget) 78 else 42
            )
            highlightStrokePaint.color = ColorUtils.setAlphaComponent(
                accentColor,
                if (highlightMergeTarget) 220 else 155
            )
            val radius = (if (highlightMergeTarget) 22f else 18f) * resources.displayMetrics.density
            canvas.drawRoundRect(highlightRect, radius, radius, highlightFillPaint)
            canvas.drawRoundRect(highlightRect, radius, radius, highlightStrokePaint)
        }
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is LayoutParams

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = LayoutParams(0, 0, 1, 1)
}
