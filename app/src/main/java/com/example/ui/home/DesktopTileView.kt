package com.example.ui.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.R
import com.example.cache.AppIconCache
import com.example.theme.LuminanceAnalyzer
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.AppStateStyler
import com.example.ui.util.AppVisualState
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.MotionHelper

/**
 * Vista plana para una celda 1x1 o carpeta multicelda (1x1, 2x1, 2x2) del escritorio.
 * Sin layouts anidados: mide y posiciona directamente icono, insignia congelada y etiqueta.
 */
class DesktopTileView(context: Context) : ViewGroup(context) {

    val iconView: ImageView = ImageView(context).apply {
        id = R.id.ivAppIcon
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val badgeView: ImageView = ImageView(context).apply {
        id = R.id.ivSuspendedBadge
        setImageResource(R.drawable.ic_frost_snowflake)
        setBackgroundResource(R.drawable.bg_suspended_badge)
        val p = dp(3)
        setPadding(p, p, p, p)
        visibility = View.GONE
        contentDescription = context.getString(R.string.suspended_badge)
    }

    val labelView: TextView = TextView(context).apply {
        id = R.id.tvAppLabel
        gravity = Gravity.CENTER_HORIZONTAL
        ellipsize = TextUtils.TruncateAt.END
        maxLines = 2
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setShadowLayer(4f, 0f, 1.5f, 0x77000000)
    }

    var boundTile: DesktopTileModel? = null
        private set

    private var gridRows: Int = 6
    private var spanX: Int = 1
    private var spanY: Int = 1
    private var folderTitleScaleFactor: Float = 1.0f
    private var hideLabel: Boolean = false
    private var appliedThemeSig: Int = 0

    private var currentThemeSnapshot: ResolvedFrostTheme = ResolvedFrostTheme()

    init {
        isClickable = true
        isFocusable = true
        clipChildren = false
        clipToPadding = false
        val outValue = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)) {
            foreground = ContextCompat.getDrawable(context, outValue.resourceId)
        }
        AppStateStyler.attachFocusFeedback(this) { currentThemeSnapshot }
        MotionHelper.attachPressScaleFeedback(this) { currentThemeSnapshot }
        addView(iconView)
        addView(badgeView)
        addView(labelView)
    }

    fun bind(
        tile: DesktopTileModel,
        iconCache: AppIconCache,
        theme: ResolvedFrostTheme,
        rowsCount: Int,
        globalFolderTitleScale: Float = 1.0f,
        rowIndex: Int = tile.row,
        hideLabel: Boolean = false
    ) {
        val spanChanged = spanX != tile.spanX || spanY != tile.spanY
        val hideChanged = this.hideLabel != hideLabel
        boundTile = tile
        spanX = tile.spanX
        spanY = tile.spanY
        this.hideLabel = hideLabel
        labelView.visibility = if (hideLabel) View.GONE else View.VISIBLE
        folderTitleScaleFactor = when (tile) {
            is DesktopTileModel.AppTile -> 1.0f
            is DesktopTileModel.FolderTile -> tile.effectiveTitleScale(globalFolderTitleScale)
            is DesktopTileModel.WidgetTile -> 1.0f
        }
        if (gridRows != rowsCount || spanChanged || hideChanged) {
            gridRows = rowsCount
            labelView.maxLines = when {
                spanX > 1 && spanY == 1 -> 1
                rowsCount >= 7 && spanY == 1 -> 1
                else -> 2
            }
            requestLayout()
        }
        applyTheme(theme, iconCache, folderTitleScaleFactor, rowIndex, rowsCount)

        when (tile) {
            is DesktopTileModel.AppTile -> {
                val app = tile.app
                labelView.text = app.label
                val state = AppStateStyler.stateForApp(isSuspended = app.isSuspended)
                AppStateStyler.applyIconState(
                    iconView = iconView,
                    labelView = if (hideLabel) null else labelView,
                    badgeView = badgeView,
                    containerView = this,
                    state = state,
                    theme = theme
                )
                contentDescription = if (app.isSuspended) "${app.label}, congelada" else app.label
                iconCache.applyIconCornerOutline(iconView, theme.iconCornerRadiusDp)
                iconCache.bindIcon(iconView, app.packageName)
            }

            is DesktopTileModel.FolderTile -> {
                labelView.text = tile.folder.name
                val isLocked = tile.folder.isLocked
                AppStateStyler.applyIconState(
                    iconView = iconView,
                    labelView = if (hideLabel) null else labelView,
                    badgeView = badgeView,
                    containerView = this,
                    state = AppVisualState.NORMAL,
                    theme = theme
                )
                badgeView.visibility = if (!isLocked && tile.hasSuspendedApps) View.VISIBLE else View.GONE
                val count = tile.apps.size
                contentDescription = if (isLocked) {
                    context.getString(R.string.folder_locked_content_desc, tile.folder.name)
                } else {
                    "${tile.folder.name}, carpeta con $count aplicaciones"
                }
                iconCache.applyIconCornerOutline(iconView, 0f)
                iconView.setImageDrawable(
                    FolderPreviewDrawable(
                        apps = if (isLocked) emptyList() else tile.apps,
                        iconCache = iconCache,
                        theme = theme,
                        density = resources.displayMetrics.density,
                        spanX = spanX,
                        spanY = spanY,
                        isLocked = isLocked,
                        lockDrawable = if (isLocked) ContextCompat.getDrawable(context, R.drawable.ic_lock) else null
                    )
                )
            }

            is DesktopTileModel.WidgetTile -> Unit
        }
        alpha = 1.0f
    }

    fun refreshIconOnly(iconCache: AppIconCache, theme: ResolvedFrostTheme) {
        val tile = boundTile ?: return
        when (tile) {
            is DesktopTileModel.AppTile -> {
                iconCache.bindIcon(iconView, tile.app.packageName)
            }
            is DesktopTileModel.FolderTile -> {
                val isLocked = tile.folder.isLocked
                iconView.setImageDrawable(
                    FolderPreviewDrawable(
                        apps = if (isLocked) emptyList() else tile.apps,
                        iconCache = iconCache,
                        theme = theme,
                        density = resources.displayMetrics.density,
                        spanX = spanX,
                        spanY = spanY,
                        isLocked = isLocked,
                        lockDrawable = if (isLocked) ContextCompat.getDrawable(context, R.drawable.ic_lock) else null
                    )
                )
            }
            is DesktopTileModel.WidgetTile -> Unit
        }
    }

    fun getIconScreenBounds(outRect: Rect): Boolean {
        return iconView.getGlobalVisibleRect(outRect)
    }

    fun unbind() {
        animate().cancel()
        boundTile = null
        spanX = 1
        spanY = 1
        folderTitleScaleFactor = 1.0f
        hideLabel = false
        labelView.visibility = View.VISIBLE
        iconView.setImageDrawable(null)
        setOnClickListener(null)
        setOnLongClickListener(null)
        scaleX = 1.0f
        scaleY = 1.0f
        alpha = 1.0f
    }

    private fun applyTheme(
        theme: ResolvedFrostTheme,
        iconCache: AppIconCache,
        titleScaleFactor: Float,
        rowIndex: Int,
        rowsCount: Int
    ) {
        currentThemeSnapshot = theme
        val normalizedY = ((rowIndex + spanY * 0.5f) / rowsCount.coerceAtLeast(1)).coerceIn(0f, 1f)
        val bandLum = theme.backgroundBandLuminance.forNormalizedY(normalizedY)
        val lumBucket = (bandLum * 50f).toInt()

        var sig = theme.textColor
        sig = sig * 31 + theme.textScale.toBits()
        sig = sig * 31 + titleScaleFactor.toBits()
        sig = sig * 31 + theme.iconCornerRadiusDp.toBits()
        sig = sig * 31 + theme.accentColor
        sig = sig * 31 + (theme.typeface?.hashCode() ?: 0)
        sig = sig * 31 + lumBucket
        if (appliedThemeSig == sig) return
        appliedThemeSig = sig

        labelView.setTextColor(theme.textColor)
        val effectiveSp = (FrostTypographySp.ICON_LABEL * theme.textScale * titleScaleFactor).coerceIn(8.5f, 22f)
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, effectiveSp)
        labelView.typeface = theme.typeface ?: Typeface.DEFAULT

        val textLum = LuminanceAnalyzer.relativeLuminance(theme.textColor)
        if (textLum > 0.50) {
            when {
                bandLum > 0.62f -> labelView.setShadowLayer(7.2f, 0f, 2f, 0xE6000000.toInt())
                bandLum > 0.45f -> labelView.setShadowLayer(6f, 0f, 1.8f, 0xCC000000.toInt())
                bandLum > 0.28f -> labelView.setShadowLayer(4.8f, 0f, 1.5f, 0x99000000.toInt())
                else -> labelView.setShadowLayer(3.6f, 0f, 1.2f, 0x72000000.toInt())
            }
        } else {
            if (bandLum < 0.45f) {
                labelView.setShadowLayer(5.5f, 0f, 1.2f, 0x99FFFFFF.toInt())
            } else {
                labelView.setShadowLayer(3.2f, 0f, 1f, 0x56FFFFFF.toInt())
            }
        }

        badgeView.imageTintList = ColorStateList.valueOf(theme.accentColor)
        iconCache.updatePlaceholderCornerRadiusDp(theme.iconCornerRadiusDp)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val density = resources.displayMetrics.density
        val minTouch = (48f * density).toInt()
        val measuredW = w.coerceAtLeast(minTouch)
        val measuredH = h.coerceAtLeast(minTouch)

        val horizPad = dp(6)
        val availTextW = (measuredW - horizPad * 2).coerceAtLeast(1)
        val maxTextH = if (spanY >= 2) (measuredH * 0.24f).toInt() else (measuredH * 0.38f).toInt()
        if (!hideLabel) {
            labelView.measure(
                MeasureSpec.makeMeasureSpec(availTextW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(maxTextH.coerceAtLeast(dp(18)), MeasureSpec.AT_MOST)
            )
        } else {
            labelView.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY)
            )
        }

        val labelSpaceH = if (hideLabel) 0 else labelView.measuredHeight
        val gap = if (hideLabel) 0 else dp(4)
        val iconW: Int
        val iconH: Int
        if (spanX > 1 || spanY > 1) {
            val insetH = dp(10)
            val insetV = dp(8)
            val availW = (measuredW - insetH * 2).coerceAtLeast(dp(44))
            val availH = (measuredH - labelSpaceH - gap - insetV).coerceAtLeast(dp(40))
            if (spanX >= 2 && spanY >= 2) {
                val side = minOf(availW, availH)
                iconW = side
                iconH = side
            } else {
                iconW = availW
                iconH = availH
            }
        } else {
            val maxIconByH = (measuredH - labelSpaceH - gap - dp(8)).coerceAtLeast(dp(28))
            val maxIconByW = (measuredW * 0.68f).toInt().coerceAtLeast(dp(28))
            val targetIcon = dp(52)
            val iconSize = minOf(targetIcon, maxIconByH, maxIconByW)
            iconW = iconSize
            iconH = iconSize
        }

        iconView.measure(
            MeasureSpec.makeMeasureSpec(iconW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(iconH, MeasureSpec.EXACTLY)
        )
        val badgeSize = (minOf(iconW, iconH) * 0.34f).toInt().coerceIn(dp(14), dp(22))
        badgeView.measure(
            MeasureSpec.makeMeasureSpec(badgeSize, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(badgeSize, MeasureSpec.EXACTLY)
        )

        setMeasuredDimension(measuredW, measuredH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val iconW = iconView.measuredWidth
        val iconH = iconView.measuredHeight
        val labelW = if (hideLabel) 0 else labelView.measuredWidth
        val labelH = if (hideLabel) 0 else labelView.measuredHeight
        val gap = if (hideLabel) 0 else dp(4)
        val contentH = iconH + gap + labelH
        val topOffset = ((h - contentH) / 2).coerceAtLeast(dp(2))

        val iconLeft = (w - iconW) / 2
        iconView.layout(iconLeft, topOffset, iconLeft + iconW, topOffset + iconH)

        val badgeW = badgeView.measuredWidth
        val badgeH = badgeView.measuredHeight
        val badgeRight = (iconLeft + iconW + dp(2)).coerceAtMost(w)
        val badgeBottom = (topOffset + iconH + dp(2)).coerceAtMost(h)
        badgeView.layout(badgeRight - badgeW, badgeBottom - badgeH, badgeRight, badgeBottom)

        if (!hideLabel) {
            val labelLeft = (w - labelW) / 2
            val labelTop = topOffset + iconH + gap
            labelView.layout(labelLeft, labelTop, labelLeft + labelW, (labelTop + labelH).coerceAtMost(h))
        } else {
            labelView.layout(0, 0, 0, 0)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
