package com.example.ui.home

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import androidx.core.widget.TextViewCompat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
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
import com.example.control.ControlPanelState
import com.example.data.db.AppEntryEntity
import com.example.databinding.ViewDesktopWidgetBinding
import com.example.monitor.SystemTelemetrySnapshot
import com.example.smart.SmartDesktopSnapshot
import com.example.theme.ResolvedFrostTheme
import com.example.ui.control.ControlPanelContentView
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
    var onControlPanelListener: ControlPanelContentView.Listener? = null
        set(value) {
            field = value
            controlPanelContentView?.listener = value
        }

    private var activeType: DesktopWidgetType? = null
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()
    private var gridColumns: Int = 4
    private var gridRows: Int = 6
    private var isResizeMode: Boolean = false
    private var boundIconCache: AppIconCache? = null
    private var boundAppsByPkg: Map<String, AppEntryEntity> = emptyMap()
    private var boundSmartSnapshot: SmartDesktopSnapshot = SmartDesktopSnapshot()
    private var boundDisplayedSlotPackages: List<String> = emptyList()
    private var boundHideAppLabels: Boolean = false
    private var boundQuickPrivacyMode: Boolean = false
    private var boundPrivateHiddenCount: Int = 0
    private var boundControlPanelState: ControlPanelState = ControlPanelState()
    private var smartWidgetCompactHeightActive: Boolean = false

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

    private var smartRoot: View? = null
    private var tvSmartTitle: TextView? = null
    private var tvSmartBadge: TextView? = null
    private var smartRows: LinearLayout? = null
    private var smartRow1: LinearLayout? = null
    private var smartRow2: LinearLayout? = null
    private var tvSmartEmptyMessage: TextView? = null
    private val smartSlots = ArrayList<SmartAppSlotViews>(DesktopWidgetConfig.MAX_SMART_APP_COUNT)

    private var privateRoot: View? = null
    private var privateCompactContainer: View? = null
    private var privateCompactBadge: View? = null
    private var ivPrivateCompactIcon: ImageView? = null
    private var tvPrivateCompactLabel: TextView? = null
    private var privateDrawerContainer: View? = null
    private var privateDrawerBadge: View? = null
    private var ivPrivateDrawerIcon: ImageView? = null
    private var tvPrivateTitle: TextView? = null
    private var tvPrivateSubtitle: TextView? = null
    private var ivPrivateChevron: ImageView? = null
    private var privateVaultContainer: View? = null
    private var privateVaultBadge: View? = null
    private var ivPrivateVaultIcon: ImageView? = null
    private var tvPrivateVaultChip: TextView? = null
    private var tvPrivateVaultTitle: TextView? = null
    private var tvPrivateVaultSubtitle: TextView? = null

    private var controlPanelContentView: ControlPanelContentView? = null

    private var lastRenderedMarkdown: String? = null
    private var lastRenderedTextColor: Int = 0
    private var lastRenderedAccentColor: Int = 0
    private var lastRenderedNotesPrivacyMasked: Boolean = false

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
        appsByPkg: Map<String, AppEntryEntity> = emptyMap(),
        smartSnapshot: SmartDesktopSnapshot = SmartDesktopSnapshot(),
        hideAppLabels: Boolean = false,
        quickPrivacyMode: Boolean = false,
        privateHiddenCount: Int = 0,
        controlPanelState: ControlPanelState = ControlPanelState()
    ) {
        boundTile = tile
        currentTheme = theme
        gridColumns = columns.coerceIn(3, 6)
        gridRows = rows.coerceIn(4, 8)
        boundIconCache = iconCache
        boundAppsByPkg = appsByPkg
        boundSmartSnapshot = smartSnapshot
        boundHideAppLabels = hideAppLabels
        boundQuickPrivacyMode = quickPrivacyMode
        boundPrivateHiddenCount = privateHiddenCount.coerceAtLeast(0)
        boundControlPanelState = controlPanelState

        ensureContentForType(tile.widgetType)
        setResizeMode(resizeModeActive)
        applyGlassTheme(theme, tile.widgetType, tile.spanX, tile.spanY)
        bindWidgetContent(tile, theme, telemetry, iconCache, appsByPkg, smartSnapshot)
    }

    fun isCompactHeightActive(): Boolean = smartWidgetCompactHeightActive

    fun refreshAppBarIcons(iconCache: AppIconCache, appsByPkg: Map<String, AppEntryEntity>) {
        val tile = boundTile ?: return
        boundIconCache = iconCache
        if (appsByPkg.isNotEmpty()) {
            boundAppsByPkg = appsByPkg
        }
        when {
            tile.widgetType == DesktopWidgetType.APP_BAR -> {
                bindAppBarContent(tile, currentTheme, iconCache, boundAppsByPkg)
            }
            tile.widgetType.isSmartWidget -> {
                bindSmartAppsContent(tile, currentTheme, iconCache, boundAppsByPkg, boundSmartSnapshot)
            }
        }
    }

    fun updateSmartDesktop(
        smartSnapshot: SmartDesktopSnapshot,
        iconCache: AppIconCache?,
        appsByPkg: Map<String, AppEntryEntity>
    ) {
        val tile = boundTile ?: return
        if (!tile.widgetType.isSmartWidget) return
        boundSmartSnapshot = smartSnapshot
        if (iconCache != null) {
            boundIconCache = iconCache
        }
        if (appsByPkg.isNotEmpty()) {
            boundAppsByPkg = appsByPkg
        }
        bindSmartAppsContent(tile, currentTheme, boundIconCache, boundAppsByPkg, smartSnapshot)
    }

    fun updatePrivateSpaceCount(hiddenCount: Int) {
        val tile = boundTile ?: return
        if (tile.widgetType != DesktopWidgetType.PRIVATE_SPACE) return
        val safeCount = hiddenCount.coerceAtLeast(0)
        if (boundPrivateHiddenCount == safeCount) return
        boundPrivateHiddenCount = safeCount
        bindPrivateSpaceContent(tile, currentTheme)
    }

    fun updateControlPanelState(state: ControlPanelState) {
        val tile = boundTile ?: return
        if (tile.widgetType != DesktopWidgetType.CONTROL_PANEL) return
        boundControlPanelState = state
        controlPanelContentView?.renderState(state, currentTheme)
    }

    fun displayedSmartOrBarPackages(): List<String> = boundDisplayedSlotPackages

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
            DesktopWidgetType.APP_BAR,
            DesktopWidgetType.RECENT_APPS,
            DesktopWidgetType.MOST_USED_APPS,
            DesktopWidgetType.SUGGESTED_APPS,
            DesktopWidgetType.PRIVATE_SPACE,
            DesktopWidgetType.CONTROL_PANEL -> Unit
        }
    }

    fun setResizeMode(active: Boolean) {
        isResizeMode = active
        binding.widgetResizeOverlay.visibility = if (active) View.VISIBLE else View.GONE
        val tile = boundTile
        if (active && tile != null) {
            binding.tvWidgetResizeBadge.text = "${tile.spanX}×${tile.spanY}"
        }
        applyGlassCardHeightMode(compact = !active && smartWidgetCompactHeightActive)
    }

    fun unbind() {
        boundTile = null
        boundIconCache = null
        boundAppsByPkg = emptyMap()
        boundDisplayedSlotPackages = emptyList()
        boundHideAppLabels = false
        boundQuickPrivacyMode = false
        smartWidgetCompactHeightActive = false
        isResizeMode = false
        binding.widgetResizeOverlay.visibility = View.GONE
        applyGlassCardHeightMode(compact = false)
        for (slot in appBarSlots) {
            slot.container.animate().cancel()
            slot.container.scaleX = 1f
            slot.container.scaleY = 1f
            slot.container.setOnClickListener(null)
            slot.container.setOnLongClickListener(null)
            slot.iconView.setImageDrawable(null)
        }
        for (slot in smartSlots) {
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

    private fun applyGlassCardHeightMode(compact: Boolean) {
        val targetH = if (compact) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        val cardLp = binding.widgetGlassCard.layoutParams as? FrameLayout.LayoutParams
        if (cardLp != null && cardLp.height != targetH) {
            cardLp.height = targetH
            cardLp.gravity = Gravity.TOP
            binding.widgetGlassCard.layoutParams = cardLp
        }
        val slotLp = binding.widgetContentSlot.layoutParams
        if (slotLp != null && slotLp.height != targetH) {
            slotLp.height = targetH
            binding.widgetContentSlot.layoutParams = slotLp
        }
    }

    fun renderDragGhostBitmap(widthPx: Int, heightPx: Int): Bitmap {
        val safeW = widthPx.coerceAtLeast(48)
        val safeH = heightPx.coerceAtLeast(48)
        return try {
            renderWidgetTreeToSoftwareBitmap(safeW, safeH)
        } catch (_: Throwable) {
            renderGlassFallbackGhost(safeW, safeH)
        }
    }

    private fun renderWidgetTreeToSoftwareBitmap(safeW: Int, safeH: Int): Bitmap {
        val bmp = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val restores = ArrayList<Pair<ImageView, Drawable?>>()
        val tempSoftwareCopies = ArrayList<Bitmap>()
        return try {
            swapHardwareDrawablesForSoftwareCanvas(this, restores, tempSoftwareCopies)
            val saveCount = canvas.save()
            val curW = width
            val curH = height
            if (curW > 0 && curH > 0) {
                if (curW != safeW || curH != safeH) {
                    canvas.scale(safeW.toFloat() / curW.toFloat(), safeH.toFloat() / curH.toFloat())
                }
            } else {
                measure(
                    MeasureSpec.makeMeasureSpec(safeW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(safeH, MeasureSpec.EXACTLY)
                )
                layout(0, 0, safeW, safeH)
            }
            draw(canvas)
            canvas.restoreToCount(saveCount)
            bmp
        } catch (t: Throwable) {
            if (!bmp.isRecycled) bmp.recycle()
            throw t
        } finally {
            for (i in restores.indices.reversed()) {
                val (iv, origDrawable) = restores[i]
                iv.setImageDrawable(origDrawable)
            }
            for (copy in tempSoftwareCopies) {
                if (!copy.isRecycled) {
                    copy.recycle()
                }
            }
        }
    }

    private fun swapHardwareDrawablesForSoftwareCanvas(
        node: View,
        restores: MutableList<Pair<ImageView, Drawable?>>,
        tempCopies: MutableList<Bitmap>
    ) {
        if (node is ImageView) {
            val origDrawable = node.drawable
            val bd = origDrawable as? BitmapDrawable
            val bmp = bd?.bitmap
            if (bmp != null && !bmp.isRecycled && bmp.config == Bitmap.Config.HARDWARE) {
                restores.add(node to origDrawable)
                val swPair = AppIconCache.copyHardwareToSoftwareIfNeeded(bmp)
                    ?: findPackageForAppBarSlotIcon(node)?.let { pkg ->
                        boundIconCache?.obtainSoftwareBitmapForCanvas(pkg)
                    }
                if (swPair != null) {
                    val (swBmp, shouldRecycle) = swPair
                    if (shouldRecycle) {
                        tempCopies.add(swBmp)
                    }
                    node.setImageDrawable(BitmapDrawable(resources, swBmp))
                } else {
                    val pkg = findPackageForAppBarSlotIcon(node)
                    val fallbackColor = if (pkg != null) {
                        boundIconCache?.getDominantColor(pkg) ?: currentTheme.accentColor
                    } else {
                        currentTheme.accentColor
                    }
                    node.setImageDrawable(ColorDrawable(fallbackColor))
                }
            }
        }
        if (node is ViewGroup) {
            for (i in 0 until node.childCount) {
                swapHardwareDrawablesForSoftwareCanvas(node.getChildAt(i), restores, tempCopies)
            }
        }
    }

    private fun findPackageForAppBarSlotIcon(iconView: ImageView): String? {
        val barIdx = appBarSlots.indexOfFirst { it.iconView === iconView }
        if (barIdx >= 0) {
            return boundDisplayedSlotPackages.getOrNull(barIdx)
                ?: boundTile?.config?.appBarPackages?.getOrNull(barIdx)
        }
        val smartIdx = smartSlots.indexOfFirst { it.iconView === iconView }
        if (smartIdx >= 0) {
            return boundDisplayedSlotPackages.getOrNull(smartIdx)
        }
        return null
    }

    private fun renderGlassFallbackGhost(widthPx: Int, heightPx: Int): Bitmap {
        val safeW = widthPx.coerceAtLeast(48)
        val safeH = heightPx.coerceAtLeast(48)
        val bmp = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val density = resources.displayMetrics.density
        val card = GlassCardDrawable(
            surfaceColor = currentTheme.cardSurfaceColor,
            alpha = currentTheme.widgetsAlpha.coerceIn(90, 230),
            cornerRadiusPx = (currentTheme.widgetCornerRadiusDp * density).coerceAtLeast(8f),
            borderWidthPx = (currentTheme.glassBorderWidthDp * density).coerceAtLeast(1f),
            borderColor = currentTheme.glassBorderColor,
            borderHighlightColor = currentTheme.glassBorderHighlightColor,
            glowStrength = currentTheme.glassGlow,
            isDark = currentTheme.isDark,
            tier = GlassSurfaceTier.BASE,
            glassGrainAlpha = 0f
        )
        card.setBounds(0, 0, safeW, safeH)
        card.draw(canvas)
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
            DesktopWidgetType.RECENT_APPS,
            DesktopWidgetType.MOST_USED_APPS,
            DesktopWidgetType.SUGGESTED_APPS -> {
                val root = smartRoot ?: inflater.inflate(R.layout.widget_smart_apps, binding.widgetContentSlot, false).also {
                    smartRoot = it
                    tvSmartTitle = it.findViewById(R.id.widgetSmartTitle)
                    tvSmartBadge = it.findViewById(R.id.widgetSmartBadge)
                    smartRows = it.findViewById(R.id.widgetSmartRows)
                    smartRow1 = it.findViewById(R.id.widgetSmartRow1)
                    smartRow2 = it.findViewById(R.id.widgetSmartRow2)
                    tvSmartEmptyMessage = it.findViewById(R.id.widgetSmartEmptyMessage)
                }
                binding.widgetContentSlot.addView(root)
            }
            DesktopWidgetType.PRIVATE_SPACE -> {
                val root = privateRoot ?: inflater.inflate(R.layout.widget_private_space, binding.widgetContentSlot, false).also {
                    privateRoot = it
                    privateCompactContainer = it.findViewById(R.id.widgetPrivateCompactContainer)
                    privateCompactBadge = it.findViewById(R.id.widgetPrivateCompactBadge)
                    ivPrivateCompactIcon = it.findViewById(R.id.widgetPrivateCompactIcon)
                    tvPrivateCompactLabel = it.findViewById(R.id.widgetPrivateCompactLabel)
                    privateDrawerContainer = it.findViewById(R.id.widgetPrivateDrawerContainer)
                    privateDrawerBadge = it.findViewById(R.id.widgetPrivateDrawerBadge)
                    ivPrivateDrawerIcon = it.findViewById(R.id.widgetPrivateDrawerIcon)
                    tvPrivateTitle = it.findViewById(R.id.widgetPrivateTitle)
                    tvPrivateSubtitle = it.findViewById(R.id.widgetPrivateSubtitle)
                    ivPrivateChevron = it.findViewById(R.id.widgetPrivateChevron)
                    privateVaultContainer = it.findViewById(R.id.widgetPrivateVaultContainer)
                    privateVaultBadge = it.findViewById(R.id.widgetPrivateVaultBadge)
                    ivPrivateVaultIcon = it.findViewById(R.id.widgetPrivateVaultIcon)
                    tvPrivateVaultChip = it.findViewById(R.id.widgetPrivateVaultChip)
                    tvPrivateVaultTitle = it.findViewById(R.id.widgetPrivateVaultTitle)
                    tvPrivateVaultSubtitle = it.findViewById(R.id.widgetPrivateVaultSubtitle)
                }
                binding.widgetContentSlot.addView(root)
            }
            DesktopWidgetType.CONTROL_PANEL -> {
                val panelView = controlPanelContentView ?: ControlPanelContentView(context).also {
                    it.layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_VERTICAL
                    )
                    it.listener = onControlPanelListener
                    controlPanelContentView = it
                }
                panelView.listener = onControlPanelListener
                binding.widgetContentSlot.addView(panelView)
            }
        }
    }

    private fun applyGlassTheme(
        theme: ResolvedFrostTheme,
        widgetType: DesktopWidgetType,
        spanX: Int,
        spanY: Int
    ) {
        val alpha = theme.widgetsAlpha.coerceIn(72, 255)
        when {
            widgetType == DesktopWidgetType.APP_BAR -> {
                val hPad = dp(8)
                val vPad = dp(6)
                binding.widgetGlassCard.setPadding(hPad, vPad, hPad, vPad)
                BlurHelper.applyBlueLiquidGlassSurface(
                    view = binding.widgetGlassCard,
                    theme = theme,
                    cornerRadiusDp = theme.appBarCornerRadiusDp
                )
            }
            widgetType == DesktopWidgetType.CONTROL_PANEL -> {
                val hPad = dp(10)
                val vPad = dp(if (spanY <= 2) 8 else 12)
                binding.widgetGlassCard.setPadding(hPad, vPad, hPad, vPad)
                BlurHelper.applyBlueLiquidGlassSurface(
                    view = binding.widgetGlassCard,
                    theme = theme,
                    cornerRadiusDp = theme.appBarCornerRadiusDp
                )
            }
            widgetType.isSmartWidget -> {
                val hPad = dp(10)
                val vPad = dp(if (spanY <= 1) 6 else 10)
                binding.widgetGlassCard.setPadding(hPad, vPad, hPad, vPad)
                BlurHelper.applyGlassSurface(
                    view = binding.widgetGlassCard,
                    theme = theme,
                    cornerRadiusDp = theme.widgetCornerRadiusDp,
                    alpha = alpha,
                    shadowElevationDp = 7f,
                    tier = GlassSurfaceTier.BASE
                )
            }
            widgetType == DesktopWidgetType.PRIVATE_SPACE -> {
                val hPad = dp(if (spanX <= 1 && spanY <= 1) 6 else if (spanY <= 1) 10 else 12)
                val vPad = dp(if (spanX <= 1 && spanY <= 1) 6 else if (spanY <= 1) 8 else 12)
                binding.widgetGlassCard.setPadding(hPad, vPad, hPad, vPad)
                BlurHelper.applyGlassSurface(
                    view = binding.widgetGlassCard,
                    theme = theme,
                    cornerRadiusDp = theme.widgetCornerRadiusDp,
                    alpha = alpha,
                    shadowElevationDp = 7f,
                    tier = GlassSurfaceTier.BASE
                )
            }
            else -> {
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
        appsByPkg: Map<String, AppEntryEntity>,
        smartSnapshot: SmartDesktopSnapshot
    ) {
        val baseFace = theme.typeface ?: Typeface.DEFAULT
        val boldFace = theme.typeface ?: Typeface.DEFAULT_BOLD
        val textScale = theme.textScale.coerceIn(0.8f, 1.35f)

        if (!tile.widgetType.isSmartWidget) {
            smartWidgetCompactHeightActive = false
            applyGlassCardHeightMode(compact = false)
        }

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
                    maxLines = 1
                    val fmt = if (tile.spanX <= 2) "EEE, d MMM" else "EEEE, d MMM"
                    format12Hour = fmt
                    format24Hour = fmt
                    val maxDateSp = (13f * textScale).roundToInt().coerceIn(11, 16)
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                        this,
                        10,
                        maxDateSp,
                        1,
                        TypedValue.COMPLEX_UNIT_SP
                    )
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

                val bodyView = tvNotesBody
                if (boundQuickPrivacyMode) {
                    lastRenderedNotesPrivacyMasked = true
                    bodyView?.apply {
                        text = context.getString(R.string.widget_notes_privacy_masked)
                        setTextColor(theme.textSecondaryColor)
                        typeface = baseFace
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.BODY * 0.90f * textScale).coerceIn(10.5f, 16.5f))
                        maxLines = 3
                    }
                } else {
                    val md = tile.config.notesMarkdown
                    if (bodyView != null && (
                            lastRenderedNotesPrivacyMasked ||
                                lastRenderedMarkdown != md ||
                                lastRenderedTextColor != theme.textColor ||
                                lastRenderedAccentColor != theme.accentColor
                            )
                    ) {
                        lastRenderedNotesPrivacyMasked = false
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
            DesktopWidgetType.RECENT_APPS,
            DesktopWidgetType.MOST_USED_APPS,
            DesktopWidgetType.SUGGESTED_APPS -> {
                bindSmartAppsContent(tile, theme, iconCache, appsByPkg, smartSnapshot)
            }
            DesktopWidgetType.PRIVATE_SPACE -> {
                bindPrivateSpaceContent(tile, theme)
            }
            DesktopWidgetType.CONTROL_PANEL -> {
                contentDescription = context.getString(R.string.control_panel_title)
                controlPanelContentView?.apply {
                    listener = onControlPanelListener
                    configureDisplay(
                        showMediaCard = tile.config.controlShowMediaCard,
                        compactMode = tile.spanY <= 2,
                        quickPrivacyMode = boundQuickPrivacyMode
                    )
                    renderState(boundControlPanelState, theme)
                }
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
        boundDisplayedSlotPackages = resolvedApps.map { it.packageName }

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

        populateMosaicIconRows(
            row1 = row1,
            row2 = row2,
            resolvedApps = resolvedApps,
            theme = theme,
            iconCache = iconCache,
            useTwoRows = useTwoRows,
            iconSizeDp = iconSizeDp,
            trailingSlot = if (showAddSlot) {
                ensureAppBarAddSlot(dp(iconSizeDp), theme).apply {
                    setOnClickListener {
                        if (isResizeMode) return@setOnClickListener
                        onAppBarAddClick?.invoke(tile)
                    }
                    setOnLongClickListener {
                        this@DesktopWidgetView.performLongClick()
                    }
                }
            } else {
                null
            }
        )
    }

    private fun bindSmartAppsContent(
        tile: DesktopTileModel.WidgetTile,
        theme: ResolvedFrostTheme,
        iconCache: AppIconCache?,
        appsByPkg: Map<String, AppEntryEntity>,
        smartSnapshot: SmartDesktopSnapshot
    ) {
        val rowsContainer = smartRows ?: return
        val row1 = smartRow1 ?: return
        val row2 = smartRow2 ?: return
        val emptyMsg = tvSmartEmptyMessage ?: return
        val textScale = theme.textScale.coerceIn(0.8f, 1.35f)
        val baseFace = theme.typeface ?: Typeface.DEFAULT
        val boldFace = theme.typeface ?: Typeface.DEFAULT_BOLD

        val titleRes = when (tile.widgetType) {
            DesktopWidgetType.RECENT_APPS -> R.string.widget_smart_recent_title
            DesktopWidgetType.MOST_USED_APPS -> R.string.widget_smart_most_used_title
            else -> R.string.widget_smart_suggested_title
        }
        tvSmartTitle?.apply {
            text = context.getString(titleRes)
            setTextColor(theme.accentColor)
            typeface = boldFace
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (11.5f * textScale).coerceIn(10f, 15f))
        }
        tvSmartBadge?.apply {
            if (tile.widgetType == DesktopWidgetType.MOST_USED_APPS && !boundQuickPrivacyMode) {
                visibility = View.VISIBLE
                text = if (tile.config.mostUsedPeriodDays >= DesktopWidgetConfig.MOST_USED_PERIOD_30_DAYS) {
                    context.getString(R.string.widget_smart_period_30d)
                } else {
                    context.getString(R.string.widget_smart_period_7d)
                }
                setTextColor(theme.textSecondaryColor)
                typeface = baseFace
                setTextSize(TypedValue.COMPLEX_UNIT_SP, (10.5f * textScale).coerceIn(9.5f, 14f))
            } else {
                visibility = View.GONE
            }
        }

        if (boundQuickPrivacyMode) {
            boundDisplayedSlotPackages = emptyList()
            rowsContainer.visibility = View.GONE
            row1.removeAllViews()
            row2.removeAllViews()
            emptyMsg.visibility = View.VISIBLE
            emptyMsg.setTextColor(theme.textSecondaryColor)
            emptyMsg.typeface = baseFace
            emptyMsg.setTextSize(TypedValue.COMPLEX_UNIT_SP, (11.5f * textScale).coerceIn(10f, 15f))
            emptyMsg.text = context.getString(R.string.widget_smart_privacy_masked)
            smartWidgetCompactHeightActive = true
            applyGlassCardHeightMode(compact = !isResizeMode)
            return
        }

        val maxCount = tile.config.smartAppCount.coerceIn(
            DesktopWidgetConfig.MIN_SMART_APP_COUNT,
            DesktopWidgetConfig.MAX_SMART_APP_COUNT
        )
        val rawPackages: List<String> = if (!smartSnapshot.enabled) {
            emptyList()
        } else {
            when (tile.widgetType) {
                DesktopWidgetType.RECENT_APPS -> smartSnapshot.recentPackages
                DesktopWidgetType.MOST_USED_APPS -> {
                    if (tile.config.mostUsedPeriodDays >= DesktopWidgetConfig.MOST_USED_PERIOD_30_DAYS) {
                        smartSnapshot.mostUsed30DaysPackages
                    } else {
                        smartSnapshot.mostUsed7DaysPackages
                    }
                }
                DesktopWidgetType.SUGGESTED_APPS -> {
                    if (smartSnapshot.hasEnoughSuggestionData) {
                        smartSnapshot.suggestedNowPackages
                    } else {
                        emptyList()
                    }
                }
                else -> emptyList()
            }
        }

        val resolvedApps = rawPackages
            .mapNotNull { appsByPkg[it] }
            .take(maxCount)
        boundDisplayedSlotPackages = resolvedApps.map { it.packageName }

        if (!smartSnapshot.enabled || resolvedApps.isEmpty()) {
            rowsContainer.visibility = View.GONE
            row1.removeAllViews()
            row2.removeAllViews()
            emptyMsg.visibility = View.VISIBLE
            emptyMsg.setTextColor(theme.textSecondaryColor)
            emptyMsg.typeface = baseFace
            emptyMsg.setTextSize(TypedValue.COMPLEX_UNIT_SP, (11.5f * textScale).coerceIn(10f, 15f))
            emptyMsg.text = when {
                !smartSnapshot.enabled -> context.getString(R.string.widget_smart_disabled_message)
                tile.widgetType == DesktopWidgetType.RECENT_APPS ->
                    context.getString(R.string.widget_smart_recent_empty)
                tile.widgetType == DesktopWidgetType.MOST_USED_APPS ->
                    context.getString(R.string.widget_smart_most_used_empty, tile.config.mostUsedPeriodDays)
                else -> context.getString(R.string.widget_smart_suggested_insufficient)
            }
            smartWidgetCompactHeightActive = true
            applyGlassCardHeightMode(compact = !isResizeMode)
            return
        }

        emptyMsg.visibility = View.GONE
        rowsContainer.visibility = View.VISIBLE

        // Slots fijos alineados a la izquierda: el ancho de columna depende de la cuadrícula/configuración, no de cuántas apps haya.
        val showLabels = !boundHideAppLabels && !boundQuickPrivacyMode
        val fixedColsPerRow = if (tile.spanY >= 2) {
            maxOf(4, (maxCount + 1) / 2).coerceIn(4, 6)
        } else {
            maxCount.coerceIn(4, 6)
        }
        val useTwoRows = tile.spanY >= 2 && resolvedApps.size > fixedColsPerRow
        smartWidgetCompactHeightActive = !useTwoRows
        applyGlassCardHeightMode(compact = !isResizeMode && smartWidgetCompactHeightActive)

        val iconSizeDp = if (tile.spanY <= 1) {
            when {
                fixedColsPerRow <= 4 -> if (showLabels) 32 else 36
                fixedColsPerRow == 5 -> if (showLabels) 28 else 32
                else -> if (showLabels) 26 else 28
            }
        } else {
            when {
                fixedColsPerRow <= 4 -> if (showLabels) 36 else 40
                fixedColsPerRow <= 5 -> if (showLabels) 32 else 36
                else -> if (showLabels) 28 else 32
            }
        }

        populateSmartLeftAlignedSlots(
            row1 = row1,
            row2 = row2,
            resolvedApps = resolvedApps,
            fixedColsPerRow = fixedColsPerRow,
            useTwoRows = useTwoRows,
            iconSizeDp = iconSizeDp,
            showLabels = showLabels,
            theme = theme,
            iconCache = iconCache
        )
    }

    private fun populateSmartLeftAlignedSlots(
        row1: LinearLayout,
        row2: LinearLayout,
        resolvedApps: List<AppEntryEntity>,
        fixedColsPerRow: Int,
        useTwoRows: Boolean,
        iconSizeDp: Int,
        showLabels: Boolean,
        theme: ResolvedFrostTheme,
        iconCache: AppIconCache?
    ) {
        row1.removeAllViews()
        row2.removeAllViews()
        row2.visibility = if (useTwoRows) View.VISIBLE else View.GONE

        val iconSizePx = dp(iconSizeDp)
        val badgeSizePx = dp((iconSizeDp * 0.36f).roundToInt().coerceIn(11, 16))
        val textScale = theme.textScale.coerceIn(0.8f, 1.35f)
        val labelSp = (10.5f * textScale).coerceIn(9f, 13.5f)
        val labelTypeface = theme.typeface ?: Typeface.DEFAULT

        while (smartSlots.size < resolvedApps.size) {
            smartSlots.add(createSmartAppSlot())
        }

        val maxDisplay = if (useTwoRows) fixedColsPerRow * 2 else fixedColsPerRow
        val items = resolvedApps.take(maxDisplay)

        fun addSlotsForRow(targetRow: LinearLayout, rowStartIndex: Int) {
            for (col in 0 until fixedColsPerRow) {
                val itemIdx = rowStartIndex + col
                if (itemIdx < items.size) {
                    val entry = items[itemIdx]
                    val slot = smartSlots[itemIdx]
                    (slot.container.parent as? ViewGroup)?.removeView(slot.container)

                    val frameLp = slot.iconFrame.layoutParams
                    frameLp.width = iconSizePx
                    frameLp.height = iconSizePx
                    slot.iconFrame.layoutParams = frameLp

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
                    }
                    slot.badgeView.layoutParams = badgeLp
                    slot.badgeView.imageTintList = ColorStateList.valueOf(theme.accentColor)

                    slot.labelView.visibility = if (showLabels) View.VISIBLE else View.GONE
                    slot.labelView.text = entry.label
                    slot.labelView.setTextColor(theme.textColor)
                    slot.labelView.typeface = labelTypeface
                    slot.labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)

                    val slotState = AppStateStyler.stateForApp(isSuspended = entry.isSuspended)
                    AppStateStyler.applyIconState(
                        iconView = slot.iconView,
                        labelView = if (showLabels) slot.labelView else null,
                        badgeView = slot.badgeView,
                        containerView = slot.container,
                        state = slotState,
                        theme = theme
                    )
                    slot.container.contentDescription =
                        if (entry.isSuspended) "${entry.label}, congelada" else entry.label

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

                    targetRow.addView(
                        slot.container,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    )
                } else {
                    // Espaciador invisible de igual peso para mantener slots fijos alineados a la izquierda
                    val spacer = View(context).apply {
                        visibility = View.INVISIBLE
                        isClickable = false
                        isFocusable = false
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    targetRow.addView(
                        spacer,
                        LinearLayout.LayoutParams(0, 1, 1f)
                    )
                }
            }
        }

        addSlotsForRow(row1, 0)
        if (useTwoRows) {
            addSlotsForRow(row2, fixedColsPerRow)
        }
    }

    private fun createSmartAppSlot(): SmartAppSlotViews {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            isFocusable = true
            isLongClickable = true
            clipChildren = false
            clipToPadding = false
            val padH = dp(2)
            val padV = dp(2)
            setPadding(padH, padV, padH, padV)
            val outValue = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)) {
                foreground = ContextCompat.getDrawable(context, outValue.resourceId)
            }
            AppStateStyler.attachFocusFeedback(this) { currentTheme }
        }
        val iconFrame = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val icon = ImageView(context).apply {
            id = R.id.ivAppIcon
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
        iconFrame.addView(icon, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
        iconFrame.addView(badge, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.BOTTOM or Gravity.END))

        val label = TextView(context).apply {
            id = R.id.tvAppLabel
            gravity = Gravity.CENTER_HORIZONTAL
            ellipsize = TextUtils.TruncateAt.END
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setShadowLayer(3f, 0f, 1f, 0x66000000)
        }
        container.addView(iconFrame, LinearLayout.LayoutParams(dp(36), dp(36)))
        container.addView(
            label,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3)
            }
        )
        return SmartAppSlotViews(container, iconFrame, icon, badge, label)
    }

    private fun populateMosaicIconRows(
        row1: LinearLayout,
        row2: LinearLayout,
        resolvedApps: List<AppEntryEntity>,
        theme: ResolvedFrostTheme,
        iconCache: AppIconCache?,
        useTwoRows: Boolean,
        iconSizeDp: Int,
        trailingSlot: View?
    ) {
        row1.removeAllViews()
        row2.removeAllViews()
        row2.visibility = if (useTwoRows) View.VISIBLE else View.GONE

        val iconSizePx = dp(iconSizeDp)
        val badgeSizePx = dp((iconSizeDp * 0.36f).roundToInt().coerceIn(11, 16))

        while (appBarSlots.size < resolvedApps.size) {
            appBarSlots.add(createAppBarSlot())
        }

        val slotViews = ArrayList<View>(resolvedApps.size + if (trailingSlot != null) 1 else 0)
        resolvedApps.forEachIndexed { idx, entry ->
            val slot = appBarSlots[idx]
            (slot.container.parent as? ViewGroup)?.removeView(slot.container)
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
                val offset = (iconSizePx * 0.10f).toInt()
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

        if (trailingSlot != null) {
            (trailingSlot.parent as? ViewGroup)?.removeView(trailingSlot)
            slotViews.add(trailingSlot)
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

    private data class SmartAppSlotViews(
        val container: LinearLayout,
        val iconFrame: FrameLayout,
        val iconView: ImageView,
        val badgeView: ImageView,
        val labelView: TextView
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

    private fun bindPrivateSpaceContent(
        tile: DesktopTileModel.WidgetTile,
        theme: ResolvedFrostTheme
    ) {
        val baseFace = theme.typeface ?: Typeface.DEFAULT
        val boldFace = theme.typeface ?: Typeface.DEFAULT_BOLD
        val textScale = theme.textScale.coerceIn(0.8f, 1.35f)
        val displayTitle = tile.config.privateSpaceLabel.ifBlank {
            context.getString(R.string.privacy_private_space_title)
        }
        val showCount = !boundQuickPrivacyMode && tile.config.privateSpaceShowCount && boundPrivateHiddenCount > 0
        val drawerSubtitle = when {
            boundQuickPrivacyMode -> context.getString(R.string.widget_private_subtitle_privacy_masked)
            showCount && boundPrivateHiddenCount == 1 -> context.getString(R.string.widget_private_subtitle_count_one)
            showCount -> context.getString(R.string.widget_private_subtitle_count_many, boundPrivateHiddenCount)
            else -> context.getString(R.string.widget_private_subtitle_locked)
        }
        val vaultChipText = when {
            boundQuickPrivacyMode -> context.getString(R.string.widget_private_chip_locked)
            showCount -> context.getString(R.string.widget_private_chip_count, boundPrivateHiddenCount)
            else -> context.getString(R.string.widget_private_chip_locked)
        }
        val vaultHintText = if (boundQuickPrivacyMode) {
            context.getString(R.string.widget_private_subtitle_privacy_masked)
        } else {
            context.getString(R.string.widget_private_vault_hint)
        }

        contentDescription = context.getString(R.string.widget_private_content_desc, displayTitle)

        val badgeBg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(
                concentricInnerRadiusDp(theme.widgetCornerRadiusDp, 10f)
                    .coerceIn(10f, 16f)
                    .roundToInt()
            ).toFloat()
            setColor(ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 48 else 34))
            setStroke(
                dp(1),
                ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 115 else 95)
            )
        }
        val accentTint = ColorStateList.valueOf(theme.accentColor)
        val isCompactShortcut = tile.spanX <= 1 && tile.spanY <= 1
        val isTallVault = tile.spanY >= 2

        privateCompactContainer?.visibility = if (isCompactShortcut) View.VISIBLE else View.GONE
        privateDrawerContainer?.visibility = if (!isCompactShortcut && !isTallVault) View.VISIBLE else View.GONE
        privateVaultContainer?.visibility = if (!isCompactShortcut && isTallVault) View.VISIBLE else View.GONE

        if (isCompactShortcut) {
            privateCompactBadge?.background = badgeBg
            ivPrivateCompactIcon?.imageTintList = accentTint
            tvPrivateCompactLabel?.apply {
                text = displayTitle
                setTextColor(theme.textColor)
                typeface = boldFace
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    (FrostTypographySp.ICON_LABEL * 0.92f * textScale).coerceIn(9.5f, 14f)
                )
                visibility = if (boundHideAppLabels || boundQuickPrivacyMode) View.GONE else View.VISIBLE
            }
        } else if (!isTallVault) {
            privateDrawerBadge?.background = badgeBg
            ivPrivateDrawerIcon?.imageTintList = accentTint
            tvPrivateTitle?.apply {
                text = displayTitle
                setTextColor(theme.textColor)
                typeface = boldFace
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    (FrostTypographySp.WIDGET_TITLE * textScale).coerceIn(11.5f, 18f)
                )
            }
            tvPrivateSubtitle?.apply {
                text = drawerSubtitle
                setTextColor(theme.textSecondaryColor)
                typeface = baseFace
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    (FrostTypographySp.CAPTION * textScale).coerceIn(9.5f, 14f)
                )
            }
            ivPrivateChevron?.imageTintList = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(theme.textSecondaryColor, 195)
            )
        } else {
            privateVaultBadge?.background = badgeBg
            ivPrivateVaultIcon?.imageTintList = accentTint
            tvPrivateVaultChip?.apply {
                text = vaultChipText
                setTextColor(theme.accentColor)
                typeface = boldFace
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    (FrostTypographySp.CAPTION * textScale).coerceIn(9.5f, 14f)
                )
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = dp(99).toFloat()
                    setColor(ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 42 else 28))
                    setStroke(dp(1), ColorUtils.setAlphaComponent(theme.accentColor, 90))
                }
            }
            tvPrivateVaultTitle?.apply {
                text = displayTitle
                setTextColor(theme.textColor)
                typeface = boldFace
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    (FrostTypographySp.WIDGET_TITLE * 1.12f * textScale).coerceIn(13f, 20f)
                )
            }
            tvPrivateVaultSubtitle?.apply {
                text = vaultHintText
                setTextColor(theme.textSecondaryColor)
                typeface = baseFace
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    (FrostTypographySp.BODY * 0.88f * textScale).coerceIn(10.5f, 15.5f)
                )
            }
        }
    }
}
