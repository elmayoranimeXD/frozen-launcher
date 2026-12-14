package com.example.ui.home

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextClock
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.example.R
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.databinding.ViewDesktopWidgetBinding
import com.example.monitor.SystemTelemetrySnapshot
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.AppStateStyler
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.GlassCardDrawable
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.MarkdownSpannableParser
import com.example.ui.util.concentricInnerRadiusDp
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
    var onAppBarAppClick: ((AppEntryEntity, View) -> Unit)? = null
    var onAppBarAddClick: ((DesktopTileModel.WidgetTile) -> Unit)? = null

    private var activeType: DesktopWidgetType? = null
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()
    private var gridColumns: Int = 4
    private var gridRows: Int = 6
    private var isResizeMode: Boolean = false
    private var boundIconCache: AppIconCache? = null
    private var boundAppsByPkg: Map<String, AppEntryEntity> = emptyMap()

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

    private var appBarRoot: View? = null
    private var appBarRows: LinearLayout? = null
    private var appBarRow1: LinearLayout? = null
    private var appBarRow2: LinearLayout? = null
    private var appBarEmptyBtn: View? = null
    private var ivAppBarEmptyAdd: ImageView? = null
    private var tvAppBarEmptyLabel: TextView? = null
    private val appBarSlots = ArrayList<AppBarSlotViews>(DesktopWidgetConfig.MAX_APP_BAR_APPS)
    private var appBarAddSlot: FrameLayout? = null
    private var appBarAddIcon: ImageView? = null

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
        resizeModeActive: Boolean,
        iconCache: AppIconCache? = null,
        appsByPkg: Map<String, AppEntryEntity> = emptyMap()
    ) {
        boundTile = tile
        currentTheme = theme
        gridColumns = columns.coerceIn(3, 6)
        gridRows = rows.coerceIn(4, 8)
        boundIconCache = iconCache
        boundAppsByPkg = appsByPkg

        ensureContentForType(tile.widgetType)
        applyGlassTheme(theme, tile.widgetType)
        bindWidgetContent(tile, theme, telemetry, iconCache, appsByPkg)
        setResizeMode(resizeModeActive)
    }

    fun refreshAppBarIcons(iconCache: AppIconCache, appsByPkg: Map<String, AppEntryEntity>) {
        val tile = boundTile ?: return
        if (tile.widgetType != DesktopWidgetType.APP_BAR) return
        boundIconCache = iconCache
        if (appsByPkg.isNotEmpty()) {
            boundAppsByPkg = appsByPkg
        }
        bindAppBarContent(tile, currentTheme, iconCache, boundAppsByPkg)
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
            DesktopWidgetType.NOTES,
            DesktopWidgetType.APP_BAR -> Unit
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
        boundIconCache = null
        boundAppsByPkg = emptyMap()
        isResizeMode = false
        binding.widgetResizeOverlay.visibility = View.GONE
        for (slot in appBarSlots) {
            slot.container.animate().cancel()
            slot.container.scaleX = 1f
            slot.container.scaleY = 1f
            slot.container.setOnClickListener(null)
            slot.container.setOnLongClickListener(null)
            slot.iconView.setImageDrawable(null)
        }
        appBarAddSlot?.setOnClickListener(null)
        appBarAddSlot?.setOnLongClickListener(null)
        appBarEmptyBtn?.setOnClickListener(null)
        appBarEmptyBtn?.setOnLongClickListener(null)
        setOnClickListener(null)
        setOnLongClickListener(null)
        onWidgetResizeCommitted = null
        onResizeModeExited = null
        onAppBarAppClick = null
        onAppBarAddClick = null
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
            DesktopWidgetType.APP_BAR -> {
                val root = appBarRoot ?: inflater.inflate(R.layout.widget_app_bar, binding.widgetContentSlot, false).also {
                    appBarRoot = it
                    appBarRows = it.findViewById(R.id.widgetAppBarRows)
                    appBarRow1 = it.findViewById(R.id.widgetAppBarRow1)
                    appBarRow2 = it.findViewById(R.id.widgetAppBarRow2)
                    appBarEmptyBtn = it.findViewById(R.id.widgetAppBarEmptyBtn)
                    ivAppBarEmptyAdd = it.findViewById(R.id.ivAppBarEmptyAdd)
                    tvAppBarEmptyLabel = it.findViewById(R.id.tvAppBarEmptyLabel)
                }
                binding.widgetContentSlot.addView(root)
            }
        }
    }

    private fun applyGlassTheme(theme: ResolvedFrostTheme, widgetType: DesktopWidgetType) {
        val alpha = theme.widgetsAlpha.coerceIn(72, 255)
        if (widgetType == DesktopWidgetType.APP_BAR) {
            val hPad = dp(8)
            val vPad = dp(6)
            binding.widgetGlassCard.setPadding(hPad, vPad, hPad, vPad)
            BlurHelper.applyBlueLiquidGlassSurface(
                view = binding.widgetGlassCard,
                theme = theme,
                cornerRadiusDp = theme.appBarCornerRadiusDp
            )
        } else {
            val pad = dp(12)
            binding.widgetGlassCard.setPadding(pad, pad, pad, pad)
            BlurHelper.applyGlassSurface(
                view = binding.widgetGlassCard,
                theme = theme,
                cornerRadiusDp = theme.widgetCornerRadiusDp,
                alpha = alpha,
                shadowElevationDp = 7f,
                tier = GlassSurfaceTier.BASE
            )
        }

        val textTint = ColorStateList.valueOf(theme.textColor)
        binding.btnWidgetResizeHandle.imageTintList = ColorStateList.valueOf(theme.accentColor)
        binding.btnWidgetResizeDone.imageTintList = textTint
        BlurHelper.applyGlassSurface(
            view = binding.tvWidgetResizeBadge,
            theme = theme,
            cornerRadiusDp = concentricInnerRadiusDp(theme.widgetCornerRadiusDp, 12f).coerceIn(8f, 16f),
            alpha = maxOf(alpha, 215).coerceIn(0, 255),
            shadowElevationDp = 4f,
            tier = GlassSurfaceTier.FLOATING
        )
        binding.tvWidgetResizeBadge.setTextColor(theme.accentColor)
    }

    private fun bindWidgetContent(
        tile: DesktopTileModel.WidgetTile,
        theme: ResolvedFrostTheme,
        telemetry: SystemTelemetrySnapshot,
        iconCache: AppIconCache?,
        appsByPkg: Map<String, AppEntryEntity>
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
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.WIDGET_TITLE * textScale).coerceIn(11f, 18f))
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
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.BODY * 0.90f * textScale).coerceIn(10.5f, 16.5f))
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
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.WIDGET_TITLE * textScale).coerceIn(11f, 18f))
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
            DesktopWidgetType.APP_BAR -> {
                bindAppBarContent(tile, theme, iconCache, appsByPkg)
            }
        }
    }

    private fun bindAppBarContent(
        tile: DesktopTileModel.WidgetTile,
        theme: ResolvedFrostTheme,
        iconCache: AppIconCache?,
        appsByPkg: Map<String, AppEntryEntity>
    ) {
        val rowsContainer = appBarRows ?: return
        val row1 = appBarRow1 ?: return
        val row2 = appBarRow2 ?: return
        val emptyBtn = appBarEmptyBtn ?: return

        val resolvedApps = tile.config.appBarPackages
            .mapNotNull { appsByPkg[it] }
            .take(DesktopWidgetConfig.MAX_APP_BAR_APPS)

        if (resolvedApps.isEmpty()) {
            rowsContainer.visibility = View.GONE
            emptyBtn.visibility = View.VISIBLE
            ivAppBarEmptyAdd?.imageTintList = ColorStateList.valueOf(theme.accentColor)
            tvAppBarEmptyLabel?.apply {
                setTextColor(theme.textColor)
                typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
            }
            emptyBtn.setOnClickListener {
                if (isResizeMode) return@setOnClickListener
                onAppBarAddClick?.invoke(tile)
            }
            emptyBtn.setOnLongClickListener {
                this@DesktopWidgetView.performLongClick()
            }
            return
        }

        emptyBtn.visibility = View.GONE
        rowsContainer.visibility = View.VISIBLE
        row1.removeAllViews()
        row2.removeAllViews()

        val showAddSlot = resolvedApps.size < DesktopWidgetConfig.MAX_APP_BAR_APPS &&
            !(tile.spanX <= 2 && tile.spanY == 1 && resolvedApps.size >= 3)
        val totalSlots = resolvedApps.size + if (showAddSlot) 1 else 0
        val useTwoRows = tile.spanY >= 2 && totalSlots > 4
        val perRowCount = if (useTwoRows) (totalSlots + 1) / 2 else totalSlots
        val iconSizeDp = when {
            perRowCount <= 4 -> 40
            perRowCount <= 6 -> 34
            else -> 30
        }
        val iconSizePx = dp(iconSizeDp)
        val badgeSizePx = dp((iconSizeDp * 0.36f).roundToInt().coerceIn(12, 16))
        row2.visibility = if (useTwoRows) View.VISIBLE else View.GONE

        while (appBarSlots.size < resolvedApps.size) {
            appBarSlots.add(createAppBarSlot())
        }

        val slotViews = ArrayList<View>(totalSlots)
        resolvedApps.forEachIndexed { idx, entry ->
            val slot = appBarSlots[idx]
            val iconLp = (slot.iconView.layoutParams as FrameLayout.LayoutParams).apply {
                width = iconSizePx
                height = iconSizePx
                gravity = Gravity.CENTER
            }
            slot.iconView.layoutParams = iconLp

            val badgeLp = (slot.badgeView.layoutParams as FrameLayout.LayoutParams).apply {
                width = badgeSizePx
                height = badgeSizePx
                gravity = Gravity.BOTTOM or Gravity.END
                val offset = (iconSizePx * 0.12f).toInt()
                rightMargin = offset
                bottomMargin = offset
            }
            slot.badgeView.layoutParams = badgeLp
            slot.badgeView.imageTintList = ColorStateList.valueOf(theme.accentColor)

            val slotState = AppStateStyler.stateForApp(isSuspended = entry.isSuspended)
            AppStateStyler.applyIconState(
                iconView = slot.iconView,
                badgeView = slot.badgeView,
                containerView = slot.container,
                state = slotState,
                theme = theme
            )
            slot.container.contentDescription = if (entry.isSuspended) "${entry.label}, congelada" else entry.label

            if (iconCache != null) {
                iconCache.applyIconCornerOutline(slot.iconView, theme.iconCornerRadiusDp)
                iconCache.bindIcon(slot.iconView, entry.packageName)
            }

            slot.container.setOnClickListener { v ->
                if (isResizeMode) return@setOnClickListener
                v.animate().cancel()
                v.scaleX = 0.92f
                v.scaleY = 0.92f
                v.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(110L)
                    .start()
                onAppBarAppClick?.invoke(entry, slot.iconView)
            }
            slot.container.setOnLongClickListener {
                this@DesktopWidgetView.performLongClick()
            }
            slotViews.add(slot.container)
        }

        if (showAddSlot) {
            val addSlot = ensureAppBarAddSlot(iconSizePx, theme)
            addSlot.setOnClickListener {
                if (isResizeMode) return@setOnClickListener
                onAppBarAddClick?.invoke(tile)
            }
            addSlot.setOnLongClickListener {
                this@DesktopWidgetView.performLongClick()
            }
            slotViews.add(addSlot)
        }

        val splitAt = if (useTwoRows) (slotViews.size + 1) / 2 else slotViews.size
        slotViews.forEachIndexed { idx, slotView ->
            val targetRow = if (idx < splitAt) row1 else row2
            targetRow.addView(
                slotView,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            )
        }
    }

    private fun createAppBarSlot(): AppBarSlotViews {
        val container = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            isLongClickable = true
            clipChildren = false
            clipToPadding = false
            val outValue = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)) {
                foreground = ContextCompat.getDrawable(context, outValue.resourceId)
            }
            AppStateStyler.attachFocusFeedback(this) { currentTheme }
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val badge = ImageView(context).apply {
            setImageResource(R.drawable.ic_frost_snowflake)
            setBackgroundResource(R.drawable.bg_suspended_badge)
            val pad = dp(2)
            setPadding(pad, pad, pad, pad)
            visibility = View.GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        container.addView(icon, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        container.addView(badge, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.BOTTOM or Gravity.END))
        return AppBarSlotViews(container, icon, badge)
    }

    private fun ensureAppBarAddSlot(iconSizePx: Int, theme: ResolvedFrostTheme): FrameLayout {
        val existing = appBarAddSlot
        val iconView = appBarAddIcon ?: ImageView(context).apply {
            setImageResource(R.drawable.ic_add)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            appBarAddIcon = this
        }
        val container = existing ?: FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            isLongClickable = true
            contentDescription = context.getString(R.string.widget_app_bar_add_app)
            val outValue = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)) {
                foreground = ContextCompat.getDrawable(context, outValue.resourceId)
            }
            addView(iconView, FrameLayout.LayoutParams(iconSizePx, iconSizePx, Gravity.CENTER))
            appBarAddSlot = this
        }

        val size = (iconSizePx * 0.88f).toInt().coerceAtLeast(dp(26))
        val pad = (size * 0.22f).toInt().coerceAtLeast(dp(5))
        iconView.layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
        iconView.setPadding(pad, pad, pad, pad)
        iconView.imageTintList = ColorStateList.valueOf(theme.textColor)
        iconView.background = GlassCardDrawable(
            surfaceColor = ColorUtils.setAlphaComponent(theme.accentColor, 255),
            alpha = 72,
            cornerRadiusPx = size / 2f,
            borderWidthPx = 1f * resources.displayMetrics.density,
            borderColor = ColorUtils.setAlphaComponent(0xFFD6EEFF.toInt(), 110),
            borderHighlightColor = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 165),
            glowStrength = 0.35f,
            isDark = theme.isDark
        )
        return container
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private data class AppBarSlotViews(
        val container: FrameLayout,
        val iconView: ImageView,
        val badgeView: ImageView
    )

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
