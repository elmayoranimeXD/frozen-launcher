package com.example.ui.home

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextClock
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.example.R
import com.example.databinding.ViewDesktopWidgetBinding
import com.example.monitor.SystemTelemetrySnapshot
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.BlurHelper
import com.example.ui.util.MarkdownSpannableParser
import kotlin.math.roundToInt

/**
 * Contenedor nativo de widgets propios en el escritorio (sin AppWidgetHost).
 * Reutiliza la estética GlassCardDrawable + asa de redimensionado en esquina.
 */
@SuppressLint("ClickableViewAccessibility")
class DesktopWidgetView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val binding = ViewDesktopWidgetBinding.inflate(LayoutInflater.from(context), this, true)

    var boundTile: DesktopTileModel.WidgetTile? = null
        private set

    var onWidgetResizeCommitted: ((widgetId: String, newSpanX: Int, newSpanY: Int) -> Unit)? = null
    var onResizeModeExited: ((widgetId: String) -> Unit)? = null

    private var activeType: DesktopWidgetType? = null
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()
    private var gridColumns: Int = 4
    private var gridRows: Int = 6
    private var isResizeMode: Boolean = false

    // Vistas cacheadas por tipo para evitar re-inflar al reciclar o actualizar cada 10 s
    private var clockRoot: View? = null
    private var tvClockTime: TextClock? = null
    private var tvClockDate: TextClock? = null
    private var tvClockPhrase: TextView? = null

    private var notesRoot: View? = null
    private var tvNotesHeader: TextView? = null
    private var ivNotesEdit: ImageView? = null
    private var tvNotesBody: TextView? = null

    private var perfRoot: View? = null
    private var tvPerfTitle: TextView? = null
    private var tvPerfBattery: TextView? = null
    private var tvPerfCurrentMa: TextView? = null
    private var tvPerfRamFree: TextView? = null
    private var tvPerfRamTotal: TextView? = null
    private var pbPerfRam: ProgressBar? = null
    private var tvPerfFreedLabel: TextView? = null
    private var tvPerfFreedValue: TextView? = null

    private var lastRenderedMarkdown: String? = null
    private var lastRenderedTextColor: Int = 0
    private var lastRenderedAccentColor: Int = 0

    init {
        isClickable = true
        isLongClickable = true
        isFocusable = true
        clipChildren = false
        clipToPadding = false
        setupCornerResizeHandle()
        binding.btnWidgetResizeDone.setOnClickListener {
            setResizeMode(false)
            boundTile?.id?.let { id -> onResizeModeExited?.invoke(id) }
        }
    }

    fun bind(
        tile: DesktopTileModel.WidgetTile,
        theme: ResolvedFrostTheme,
        columns: Int,
        rows: Int,
        telemetry: SystemTelemetrySnapshot,
        resizeModeActive: Boolean
    ) {
        boundTile = tile
        currentTheme = theme
        gridColumns = columns.coerceIn(3, 6)
        gridRows = rows.coerceIn(4, 8)

        ensureContentForType(tile.widgetType)
        applyGlassTheme(theme)
        bindWidgetContent(tile, theme, telemetry)
        setResizeMode(resizeModeActive)
    }

    fun updateTelemetry(telemetry: SystemTelemetrySnapshot) {
        val tile = boundTile ?: return
        when (tile.widgetType) {
            DesktopWidgetType.PERFORMANCE -> bindPerformanceValues(telemetry, currentTheme)
            DesktopWidgetType.CLOCK -> {
                // TextClock se actualiza solo, pero forzamos coherencia si hubo cambios de formato
                tvClockTime?.refreshTime()
                tvClockDate?.refreshTime()
            }
            DesktopWidgetType.NOTES -> Unit
        }
    }

    fun setResizeMode(active: Boolean) {
        isResizeMode = active
        binding.widgetResizeOverlay.visibility = if (active) View.VISIBLE else View.GONE
        val tile = boundTile
        if (active && tile != null) {
            binding.tvWidgetResizeBadge.text = "${tile.spanX}×${tile.spanY}"
        }
    }

    fun unbind() {
        boundTile = null
        isResizeMode = false
        binding.widgetResizeOverlay.visibility = View.GONE
        setOnClickListener(null)
        setOnLongClickListener(null)
        onWidgetResizeCommitted = null
        onResizeModeExited = null
    }

    fun renderDragGhostBitmap(widthPx: Int, heightPx: Int): Bitmap {
        val safeW = widthPx.coerceAtLeast(48)
        val safeH = heightPx.coerceAtLeast(48)
        val bmp = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        measure(
            MeasureSpec.makeMeasureSpec(safeW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(safeH, MeasureSpec.EXACTLY)
        )
        layout(0, 0, safeW, safeH)
        draw(canvas)
        return bmp
    }

    private fun ensureContentForType(type: DesktopWidgetType) {
        if (activeType == type && binding.widgetContentSlot.childCount > 0) {
            return
        }
        activeType = type
        binding.widgetContentSlot.removeAllViews()
        lastRenderedMarkdown = null

        val inflater = LayoutInflater.from(context)
        when (type) {
            DesktopWidgetType.CLOCK -> {
                val root = clockRoot ?: inflater.inflate(R.layout.widget_clock, binding.widgetContentSlot, false).also {
                    clockRoot = it
                    tvClockTime = it.findViewById(R.id.widgetClockTime)
                    tvClockDate = it.findViewById(R.id.widgetClockDate)
                    tvClockPhrase = it.findViewById(R.id.widgetClockPhrase)
                }
                binding.widgetContentSlot.addView(root)
            }
            DesktopWidgetType.NOTES -> {
                val root = notesRoot ?: inflater.inflate(R.layout.widget_notes, binding.widgetContentSlot, false).also {
                    notesRoot = it
                    tvNotesHeader = it.findViewById(R.id.widgetNotesHeader)
                    ivNotesEdit = it.findViewById(R.id.widgetNotesEditIcon)
                    tvNotesBody = it.findViewById(R.id.widgetNotesBody)
                }
                binding.widgetContentSlot.addView(root)
            }
            DesktopWidgetType.PERFORMANCE -> {
                val root = perfRoot ?: inflater.inflate(R.layout.widget_performance, binding.widgetContentSlot, false).also {
                    perfRoot = it
                    tvPerfTitle = it.findViewById(R.id.widgetPerfTitle)
                    tvPerfBattery = it.findViewById(R.id.widgetPerfBatteryValue)
                    tvPerfCurrentMa = it.findViewById(R.id.widgetPerfCurrentMa)
                    tvPerfRamFree = it.findViewById(R.id.widgetPerfRamFree)
                    tvPerfRamTotal = it.findViewById(R.id.widgetPerfRamTotal)
                    pbPerfRam = it.findViewById(R.id.widgetPerfRamBar)
                    tvPerfFreedLabel = it.findViewById(R.id.widgetPerfFreedLabel)
                    tvPerfFreedValue = it.findViewById(R.id.widgetPerfFreedValue)
                }
                binding.widgetContentSlot.addView(root)
            }
        }
    }

    private fun applyGlassTheme(theme: ResolvedFrostTheme) {
        val alpha = theme.widgetsAlpha.coerceIn(72, 255)
        BlurHelper.applyGlassSurface(
            view = binding.widgetGlassCard,
            theme = theme,
            cornerRadiusDp = theme.widgetCornerRadiusDp,
            alpha = alpha,
            shadowElevationDp = 7f
        )

        val textTint = ColorStateList.valueOf(theme.textColor)
        binding.btnWidgetResizeHandle.imageTintList = ColorStateList.valueOf(theme.accentColor)
        binding.btnWidgetResizeDone.imageTintList = textTint
        BlurHelper.applyGlassSurface(
            view = binding.tvWidgetResizeBadge,
            theme = theme,
            cornerRadiusDp = 12f,
            alpha = maxOf(alpha, 215).coerceIn(0, 255),
            shadowElevationDp = 2f
        )
        binding.tvWidgetResizeBadge.setTextColor(theme.accentColor)
    }

    private fun bindWidgetContent(
        tile: DesktopTileModel.WidgetTile,
        theme: ResolvedFrostTheme,
        telemetry: SystemTelemetrySnapshot
    ) {
        val baseFace = theme.typeface ?: Typeface.DEFAULT
        val boldFace = theme.typeface ?: Typeface.DEFAULT_BOLD
        val textScale = theme.textScale.coerceIn(0.8f, 1.35f)

        when (tile.widgetType) {
            DesktopWidgetType.CLOCK -> {
                val timeSp = when {
                    tile.spanY <= 1 -> 24f
                    tile.spanX <= 2 -> 28f
                    else -> 38f
                } * textScale
                tvClockTime?.apply {
                    setTextColor(theme.textColor)
                    typeface = boldFace
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, timeSp.coerceIn(20f, 46f))
                }
                tvClockDate?.apply {
                    setTextColor(theme.textSecondaryColor)
                    typeface = baseFace
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, (13f * textScale).coerceIn(11f, 17f))
                }
                tvClockPhrase?.apply {
                    setTextColor(theme.accentColor)
                    typeface = baseFace
                    text = tile.config.clockPhrase.ifBlank { context.getString(R.string.widget_clock_tap_phrase) }
                    visibility = if (tile.spanY <= 1 && tile.spanX <= 2) View.GONE else View.VISIBLE
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, (13.5f * textScale).coerceIn(11f, 18f))
                }
            }
            DesktopWidgetType.NOTES -> {
                tvNotesHeader?.apply {
                    setTextColor(theme.accentColor)
                    typeface = boldFace
                }
                ivNotesEdit?.imageTintList = ColorStateList.valueOf(theme.textSecondaryColor)

                val md = tile.config.notesMarkdown
                val bodyView = tvNotesBody
                if (bodyView != null && (
                        lastRenderedMarkdown != md ||
                            lastRenderedTextColor != theme.textColor ||
                            lastRenderedAccentColor != theme.accentColor
                        )
                ) {
                    lastRenderedMarkdown = md
                    lastRenderedTextColor = theme.textColor
                    lastRenderedAccentColor = theme.accentColor
                    val spanned = MarkdownSpannableParser.parse(
                        markdown = md,
                        textColor = theme.textColor,
                        secondaryTextColor = theme.textSecondaryColor,
                        accentColor = theme.accentColor,
                        density = resources.displayMetrics.density
                    )
                    bodyView.text = spanned
                }
                bodyView?.apply {
                    setTextColor(theme.textColor)
                    typeface = baseFace
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, (12.5f * textScale).coerceIn(10.5f, 16.5f))
                    maxLines = when {
                        tile.spanY <= 1 -> 2
                        tile.spanY == 2 -> 6
                        tile.spanY == 3 -> 11
                        else -> 16
                    }
                }
            }
            DesktopWidgetType.PERFORMANCE -> {
                tvPerfTitle?.apply {
                    setTextColor(theme.accentColor)
                    typeface = boldFace
                }
                tvPerfBattery?.apply {
                    setTextColor(theme.textColor)
                    typeface = boldFace
                }
                tvPerfCurrentMa?.apply {
                    setTextColor(theme.accentColor)
                    typeface = boldFace
                }
                tvPerfRamFree?.apply {
                    setTextColor(theme.textColor)
                    typeface = baseFace
                }
                tvPerfRamTotal?.apply {
                    setTextColor(theme.textSecondaryColor)
                    typeface = baseFace
                }
                tvPerfFreedLabel?.apply {
                    setTextColor(theme.textSecondaryColor)
                    typeface = baseFace
                }
                tvPerfFreedValue?.apply {
                    setTextColor(theme.textColor)
                    typeface = boldFace
                }
                pbPerfRam?.apply {
                    progressTintList = ColorStateList.valueOf(theme.accentColor)
                    progressBackgroundTintList = ColorStateList.valueOf(
                        ColorUtils.setAlphaComponent(theme.textColor, 38)
                    )
                }
                bindPerformanceValues(telemetry, theme)
            }
        }
    }

    private fun bindPerformanceValues(snapshot: SystemTelemetrySnapshot, theme: ResolvedFrostTheme) {
        tvPerfBattery?.text = snapshot.battery.formatPercentAndState()
        tvPerfCurrentMa?.text = snapshot.battery.formatCurrentMa()

        val ramFree = snapshot.memory.formatFreeSummary()
        val ramTotal = snapshot.memory.formatTotalMb()
        tvPerfRamFree?.text = ramFree
        tvPerfRamTotal?.text = ramTotal

        val usedPercent = (100 - snapshot.memory.freePercent).coerceIn(0, 100)
        pbPerfRam?.progress = usedPercent

        tvPerfFreedValue?.text = snapshot.formatFreedRamToday()
        tvPerfFreedValue?.setTextColor(
            if (snapshot.hasPrivilegedExecutor && (snapshot.freedRamTodayKb ?: 0L) > 0L) {
                theme.accentColor
            } else {
                theme.textSecondaryColor
            }
        )
    }

    private fun setupCornerResizeHandle() {
        var startRawX = 0f
        var startRawY = 0f
        var startSpanX = 1
        var startSpanY = 1
        var previewSpanX = 1
        var previewSpanY = 1
        var cellWPx = 1f
        var cellHPx = 1f

        binding.btnWidgetResizeHandle.setOnTouchListener { handleView, ev ->
            val tile = boundTile ?: return@setOnTouchListener false
            val pageView = parent as? DesktopGridPageView ?: return@setOnTouchListener false

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handleView.parent?.requestDisallowInterceptTouchEvent(true)
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    startSpanX = tile.spanX
                    startSpanY = tile.spanY
                    previewSpanX = tile.spanX
                    previewSpanY = tile.spanY

                    val availW = (pageView.width - pageView.paddingLeft - pageView.paddingRight).coerceAtLeast(gridColumns)
                    val availH = (pageView.height - pageView.paddingTop - pageView.paddingBottom).coerceAtLeast(gridRows)
                    cellWPx = (availW.toFloat() / gridColumns).coerceAtLeast(24f)
                    cellHPx = (availH.toFloat() / gridRows).coerceAtLeast(24f)

                    pageView.updateAccentColor(currentTheme.accentColor)
                    pageView.setDropHighlight(
                        col = tile.column,
                        row = tile.row,
                        isMergeTarget = false,
                        spanX = previewSpanX,
                        spanY = previewSpanY
                    )
                    binding.tvWidgetResizeBadge.text = "${previewSpanX}×${previewSpanY}"
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaCols = ((ev.rawX - startRawX) / cellWPx).roundToInt()
                    val deltaRows = ((ev.rawY - startRawY) / cellHPx).roundToInt()
                    val maxSpanXFromPos = (gridColumns - tile.column).coerceAtLeast(1)
                    val maxSpanYFromPos = (gridRows - tile.row).coerceAtLeast(1)
                    val (clampedX, clampedY) = tile.widgetType.clampSpan(
                        startSpanX + deltaCols,
                        startSpanY + deltaRows,
                        minOf(gridColumns, maxSpanXFromPos),
                        minOf(gridRows, maxSpanYFromPos)
                    )
                    if (clampedX != previewSpanX || clampedY != previewSpanY) {
                        previewSpanX = clampedX
                        previewSpanY = clampedY
                        binding.tvWidgetResizeBadge.text = "${previewSpanX}×${previewSpanY}"
                        pageView.setDropHighlight(
                            col = tile.column,
                            row = tile.row,
                            isMergeTarget = false,
                            spanX = previewSpanX,
                            spanY = previewSpanY
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handleView.parent?.requestDisallowInterceptTouchEvent(false)
                    pageView.clearDropHighlight()
                    if (ev.actionMasked == MotionEvent.ACTION_UP &&
                        (previewSpanX != tile.spanX || previewSpanY != tile.spanY)
                    ) {
                        onWidgetResizeCommitted?.invoke(tile.id, previewSpanX, previewSpanY)
                    }
                    true
                }
                else -> false
            }
        }
    }
}
