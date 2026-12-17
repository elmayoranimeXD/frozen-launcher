package com.example.ui.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.GlassCardDrawable
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.HapticHelper
import kotlin.math.hypot

sealed class DragPayload {
    data class DesktopTile(val tile: DesktopTileModel) : DragPayload()
    data class FolderApp(val sourceFolderId: String, val app: AppEntryEntity) : DragPayload()
}

class DesktopDragController(
    private val hostView: DragHostFrameLayout,
    private val pagerView: DesktopPagerView,
    private val pageIndicator: PageIndicatorView,
    private val ghostIcon: ImageView,
    private val dragTopBar: View,
    private val removeZone: View,
    private val optionsZone: View,
    private val iconCache: AppIconCache,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun getTheme(): ResolvedFrostTheme
        fun isHapticsEnabled(): Boolean
        fun getBasePageCount(): Int
        fun getTileAt(page: Int, col: Int, row: Int): DesktopTileModel?
        fun getTilesInFootprint(
            page: Int,
            col: Int,
            row: Int,
            spanX: Int,
            spanY: Int,
            excludeId: String?
        ): List<DesktopTileModel>
        fun getOpenFolderCardBounds(outRect: Rect): Boolean
        fun onHideOpenFolderForDragOut()
        fun onFolderInternalDragMove(sourceFolderId: String, rawX: Float, rawY: Float)
        fun onFolderInternalDragEnd(sourceFolderId: String, commit: Boolean)
        fun onOpenContextMenu(payload: DragPayload, anchorView: View)
        fun onRemoveFromDesktop(payload: DragPayload)
        fun onDropOnCell(payload: DragPayload, targetPage: Int, targetCol: Int, targetRow: Int)
        fun onDragEnded(pageCountToRestore: Int)
    }

    companion object {
        private const val EDGE_FLIP_DELAY_MS = 460L
        private const val EDGE_FLIP_COOLDOWN_MS = 650L
    }

    var isDragging: Boolean = false
        private set

    private val touchSlop = ViewConfiguration.get(hostView.context).scaledTouchSlop
    private val edgeZonePx = 38f * hostView.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    private var activePayload: DragPayload? = null
    private var sourceAnchorView: View? = null
    private var startRawX = 0f
    private var startRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var hasMovedBeyondSlop = false
    private var hasExitedFolderBounds = false
    private var hasShownInFolderGhost = false
    private var tempAddedTrailingPage = false
    private var overRemoveZone = false
    private var overOptionsZone = false
    private var pendingEdgeDirection: Int = 0 // -1 left, +1 right, 0 none
    private var lastEdgeFlipMs: Long = 0L
    private var ghostSoftwareBitmap: Bitmap? = null

    private var hoveredPage: Int = -1
    private var hoveredCol: Int = -1
    private var hoveredRow: Int = -1

    private val hostLoc = IntArray(2)
    private val pagerLoc = IntArray(2)
    private val zoneRect = Rect()
    private val folderBounds = Rect()

    private val edgeFlipRunnable = Runnable {
        if (!isDragging || pendingEdgeDirection == 0) return@Runnable
        val now = System.currentTimeMillis()
        if (now - lastEdgeFlipMs < EDGE_FLIP_COOLDOWN_MS) return@Runnable

        val dir = pendingEdgeDirection
        val cur = pagerView.currentPage
        if (dir < 0 && cur > 0) {
            lastEdgeFlipMs = now
            pagerView.snapToPage(cur - 1, smooth = true)
            updateHoverAt(lastRawX, lastRawY)
        } else if (dir > 0) {
            val baseCount = callbacks.getBasePageCount()
            if (cur + 1 < pagerView.pageCount) {
                lastEdgeFlipMs = now
                pagerView.snapToPage(cur + 1, smooth = true)
                updateHoverAt(lastRawX, lastRawY)
            } else if (!tempAddedTrailingPage && cur == baseCount - 1) {
                tempAddedTrailingPage = true
                lastEdgeFlipMs = now
                val nextTotal = baseCount + 1
                pagerView.setPages(nextTotal, targetPage = baseCount)
                pageIndicator.setPages(nextTotal, baseCount)
                updateHoverAt(lastRawX, lastRawY)
            }
        }
        if (pendingEdgeDirection != 0) {
            scheduleEdgeFlip(pendingEdgeDirection)
        }
    }

    fun startDesktopTileDrag(tile: DesktopTileModel, tileView: View): Boolean {
        if (isDragging) return false
        val (rx, ry) = hostView.getLastPointerScreenCoords()
        val startCoords = if (rx == 0f && ry == 0f) {
            val loc = IntArray(2)
            tileView.getLocationOnScreen(loc)
            (loc[0] + tileView.width * 0.5f) to (loc[1] + tileView.height * 0.5f)
        } else {
            rx to ry
        }
        return beginDrag(
            payload = DragPayload.DesktopTile(tile),
            anchorView = tileView,
            initialRawX = startCoords.first,
            initialRawY = startCoords.second,
            insideOpenFolder = false
        )
    }

    fun startFolderAppDrag(sourceFolderId: String, app: AppEntryEntity, itemView: View): Boolean {
        if (isDragging) return false
        val (rx, ry) = hostView.getLastPointerScreenCoords()
        val startCoords = if (rx == 0f && ry == 0f) {
            val loc = IntArray(2)
            itemView.getLocationOnScreen(loc)
            (loc[0] + itemView.width * 0.5f) to (loc[1] + itemView.height * 0.5f)
        } else {
            rx to ry
        }
        return beginDrag(
            payload = DragPayload.FolderApp(sourceFolderId, app),
            anchorView = itemView,
            initialRawX = startCoords.first,
            initialRawY = startCoords.second,
            insideOpenFolder = true
        )
    }

    private fun beginDrag(
        payload: DragPayload,
        anchorView: View,
        initialRawX: Float,
        initialRawY: Float,
        insideOpenFolder: Boolean
    ): Boolean {
        isDragging = true
        activePayload = payload
        sourceAnchorView = anchorView
        startRawX = initialRawX
        startRawY = initialRawY
        lastRawX = initialRawX
        lastRawY = initialRawY
        hasMovedBeyondSlop = false
        hasExitedFolderBounds = !insideOpenFolder
        hasShownInFolderGhost = false
        tempAddedTrailingPage = false
        overRemoveZone = false
        overOptionsZone = false
        hoveredPage = -1
        hoveredCol = -1
        hoveredRow = -1

        pagerView.isPageSwipeLocked = true
        HapticHelper.longPress(anchorView, callbacks.isHapticsEnabled())

        if (!insideOpenFolder) {
            anchorView.alpha = 0.25f
            showDragChromeAndGhost(payload, initialRawX, initialRawY, showTopBar = true)
        }
        return true
    }

    fun handleTouchEvent(ev: MotionEvent): Boolean {
        if (!isDragging) return false
        val payload = activePayload ?: return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                lastRawX = ev.rawX
                lastRawY = ev.rawY
                val dist = hypot((ev.rawX - startRawX).toDouble(), (ev.rawY - startRawY).toDouble())
                if (!hasMovedBeyondSlop && dist > touchSlop * 1.15f) {
                    hasMovedBeyondSlop = true
                }

                if (!hasExitedFolderBounds && payload is DragPayload.FolderApp) {
                    val hasBounds = callbacks.getOpenFolderCardBounds(folderBounds)
                    if (!hasBounds || !folderBounds.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                        hasExitedFolderBounds = true
                        hasMovedBeyondSlop = true
                        if (hasShownInFolderGhost) {
                            callbacks.onFolderInternalDragEnd(payload.sourceFolderId, commit = false)
                        }
                        callbacks.onHideOpenFolderForDragOut()
                        showDragChromeAndGhost(payload, ev.rawX, ev.rawY, showTopBar = true)
                    } else if (hasMovedBeyondSlop) {
                        if (!hasShownInFolderGhost) {
                            hasShownInFolderGhost = true
                            sourceAnchorView?.alpha = 0.25f
                            showDragChromeAndGhost(payload, ev.rawX, ev.rawY, showTopBar = false)
                        } else {
                            positionGhost(ev.rawX, ev.rawY)
                        }
                        callbacks.onFolderInternalDragMove(payload.sourceFolderId, ev.rawX, ev.rawY)
                    }
                    return true
                }

                positionGhost(ev.rawX, ev.rawY)
                updateHoverAt(ev.rawX, ev.rawY)
                return true
            }

            MotionEvent.ACTION_UP -> {
                val moved = hasMovedBeyondSlop
                val anchor = sourceAnchorView ?: hostView
                val dropOverRemove = overRemoveZone
                val dropOverOptions = overOptionsZone
                val dropPage = hoveredPage
                val dropCol = hoveredCol
                val dropRow = hoveredRow
                val exitedFolder = hasExitedFolderBounds
                val showedInFolder = hasShownInFolderGhost

                endDragVisuals()

                if (!moved) {
                    callbacks.onOpenContextMenu(payload, anchor)
                } else if (payload is DragPayload.FolderApp && !exitedFolder) {
                    if (showedInFolder) {
                        HapticHelper.drop(hostView, callbacks.isHapticsEnabled())
                        callbacks.onFolderInternalDragEnd(payload.sourceFolderId, commit = true)
                    }
                } else if (dropOverRemove) {
                    HapticHelper.drop(hostView, callbacks.isHapticsEnabled())
                    callbacks.onRemoveFromDesktop(payload)
                } else if (dropOverOptions) {
                    callbacks.onOpenContextMenu(payload, anchor)
                } else if (dropPage >= 0 && dropCol >= 0 && dropRow >= 0) {
                    HapticHelper.drop(hostView, callbacks.isHapticsEnabled())
                    callbacks.onDropOnCell(payload, dropPage, dropCol, dropRow)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (payload is DragPayload.FolderApp && !hasExitedFolderBounds && hasShownInFolderGhost) {
                    callbacks.onFolderInternalDragEnd(payload.sourceFolderId, commit = false)
                }
                endDragVisuals()
                return true
            }
        }
        return true
    }

    fun cancelDrag() {
        if (isDragging) {
            val payload = activePayload
            if (payload is DragPayload.FolderApp && !hasExitedFolderBounds && hasShownInFolderGhost) {
                callbacks.onFolderInternalDragEnd(payload.sourceFolderId, commit = false)
            }
            endDragVisuals()
        }
    }

    private fun showDragChromeAndGhost(
        payload: DragPayload,
        rawX: Float,
        rawY: Float,
        showTopBar: Boolean
    ) {
        if (showTopBar && dragTopBar.visibility != View.VISIBLE) {
            dragTopBar.visibility = View.VISIBLE
            dragTopBar.alpha = 0f
            dragTopBar.animate().alpha(1f).setDuration(120L).start()
        }

        val theme = callbacks.getTheme()
        ghostSoftwareBitmap?.recycle()
        ghostSoftwareBitmap = null

        val baseSizePx = iconCache.iconSizePx
        val lp = ghostIcon.layoutParams

        when (payload) {
            is DragPayload.DesktopTile -> {
                when (val tile = payload.tile) {
                    is DesktopTileModel.AppTile -> {
                        lp.width = baseSizePx
                        lp.height = baseSizePx
                        ghostIcon.layoutParams = lp
                        iconCache.applyIconCornerOutline(ghostIcon, theme.iconCornerRadiusDp)
                        iconCache.bindIcon(ghostIcon, tile.app.packageName)
                    }
                    is DesktopTileModel.FolderTile -> {
                        val sx = tile.spanX.coerceIn(1, 2)
                        val sy = tile.spanY.coerceIn(1, 2)
                        val wPx = if (sx >= 2) (baseSizePx * 1.95f).toInt() else baseSizePx
                        val hPx = if (sy >= 2) (baseSizePx * 1.85f).toInt() else baseSizePx
                        lp.width = wPx
                        lp.height = hPx
                        ghostIcon.layoutParams = lp

                        iconCache.applyIconCornerOutline(ghostIcon, 0f)
                        val bmp = try {
                            Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888).also { targetBmp ->
                                val canvas = Canvas(targetBmp)
                                FolderPreviewDrawable(
                                    apps = tile.apps,
                                    iconCache = iconCache,
                                    theme = theme,
                                    density = hostView.resources.displayMetrics.density,
                                    spanX = sx,
                                    spanY = sy
                                ).apply {
                                    setBounds(0, 0, wPx, hPx)
                                    draw(canvas)
                                }
                            }
                        } catch (_: Throwable) {
                            renderFallbackGlassBitmap(wPx, hPx, theme, theme.folderCornerRadiusDp)
                        }
                        ghostSoftwareBitmap = bmp
                        ghostIcon.setImageBitmap(bmp)
                    }
                    is DesktopTileModel.WidgetTile -> {
                        val density = hostView.resources.displayMetrics.density
                        val wPx = (sourceAnchorView?.width?.takeIf { it > 0 }
                            ?: (baseSizePx * tile.spanX.coerceIn(1, 4))).coerceIn(baseSizePx, (260 * density).toInt())
                        val hPx = (sourceAnchorView?.height?.takeIf { it > 0 }
                            ?: (baseSizePx * tile.spanY.coerceIn(1, 4))).coerceIn(baseSizePx, (220 * density).toInt())
                        lp.width = wPx
                        lp.height = hPx
                        ghostIcon.layoutParams = lp

                        iconCache.applyIconCornerOutline(ghostIcon, 0f)
                        val bmp = try {
                            (sourceAnchorView as? DesktopWidgetView)?.renderDragGhostBitmap(wPx, hPx)
                                ?: renderFallbackGlassBitmap(wPx, hPx, theme, theme.widgetCornerRadiusDp)
                        } catch (_: Throwable) {
                            renderFallbackGlassBitmap(wPx, hPx, theme, theme.widgetCornerRadiusDp)
                        }
                        ghostSoftwareBitmap = bmp
                        ghostIcon.setImageBitmap(bmp)
                    }
                }
            }
            is DragPayload.FolderApp -> {
                lp.width = baseSizePx
                lp.height = baseSizePx
                ghostIcon.layoutParams = lp
                iconCache.applyIconCornerOutline(ghostIcon, theme.iconCornerRadiusDp)
                iconCache.bindIcon(ghostIcon, payload.app.packageName)
            }
        }

        val density = hostView.resources.displayMetrics.density
        ghostIcon.scaleX = 1.06f
        ghostIcon.scaleY = 1.06f
        ghostIcon.alpha = 0.94f
        ghostIcon.elevation = 14f * density
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val shadowColor = ColorUtils.setAlphaComponent(Color.BLACK, 140)
            ghostIcon.outlineAmbientShadowColor = shadowColor
            ghostIcon.outlineSpotShadowColor = shadowColor
        }
        ghostIcon.visibility = View.VISIBLE
        positionGhost(rawX, rawY)
    }

    private fun renderFallbackGlassBitmap(
        widthPx: Int,
        heightPx: Int,
        theme: ResolvedFrostTheme,
        cornerRadiusDp: Float
    ): Bitmap {
        val safeW = widthPx.coerceAtLeast(48)
        val safeH = heightPx.coerceAtLeast(48)
        val bmp = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val density = hostView.resources.displayMetrics.density
        val card = GlassCardDrawable(
            surfaceColor = theme.cardSurfaceColor,
            alpha = theme.widgetsAlpha.coerceIn(90, 230),
            cornerRadiusPx = (cornerRadiusDp * density).coerceAtLeast(8f),
            borderWidthPx = (theme.glassBorderWidthDp * density).coerceAtLeast(1f),
            borderColor = theme.glassBorderColor,
            borderHighlightColor = theme.glassBorderHighlightColor,
            glowStrength = theme.glassGlow,
            isDark = theme.isDark,
            tier = GlassSurfaceTier.BASE,
            glassGrainAlpha = 0f
        )
        card.setBounds(0, 0, safeW, safeH)
        card.draw(canvas)
        return bmp
    }

    private fun positionGhost(rawX: Float, rawY: Float) {
        hostView.getLocationOnScreen(hostLoc)
        val halfW = (ghostIcon.layoutParams.width.takeIf { it > 0 } ?: iconCache.iconSizePx) * 0.5f
        val halfH = (ghostIcon.layoutParams.height.takeIf { it > 0 } ?: iconCache.iconSizePx) * 0.5f
        ghostIcon.x = rawX - hostLoc[0] - halfW
        ghostIcon.y = rawY - hostLoc[1] - halfH - 18f * hostView.resources.displayMetrics.density
    }

    private fun updateHoverAt(rawX: Float, rawY: Float) {
        val theme = callbacks.getTheme()

        removeZone.getGlobalVisibleRect(zoneRect)
        val hitRemove = zoneRect.contains(rawX.toInt(), rawY.toInt())
        optionsZone.getGlobalVisibleRect(zoneRect)
        val hitOptions = !hitRemove && zoneRect.contains(rawX.toInt(), rawY.toInt())

        if (overRemoveZone != hitRemove) {
            overRemoveZone = hitRemove
            removeZone.scaleX = if (hitRemove) 1.06f else 1.0f
            removeZone.scaleY = if (hitRemove) 1.06f else 1.0f
            removeZone.alpha = if (hitRemove) 1.0f else 0.88f
        }
        if (overOptionsZone != hitOptions) {
            overOptionsZone = hitOptions
            optionsZone.scaleX = if (hitOptions) 1.06f else 1.0f
            optionsZone.scaleY = if (hitOptions) 1.06f else 1.0f
            optionsZone.alpha = if (hitOptions) 1.0f else 0.88f
        }

        val pageView = pagerView.currentVisiblePageView()
        if (hitRemove || hitOptions || pageView == null) {
            pageView?.clearDropHighlight()
            hoveredPage = -1
            hoveredCol = -1
            hoveredRow = -1
            cancelEdgeFlip()
            return
        }

        pagerView.getLocationOnScreen(pagerLoc)
        val localX = rawX - pagerLoc[0]
        val localY = rawY - pagerLoc[1]

        // Comprobar bordes izquierdo/derecho para cambiar de página al mantener cerca del borde
        if (localY >= 0f && localY <= pagerView.height) {
            when {
                localX <= edgeZonePx && pagerView.currentPage > 0 -> scheduleEdgeFlip(-1)
                localX >= pagerView.width - edgeZonePx -> scheduleEdgeFlip(+1)
                else -> cancelEdgeFlip()
            }
        } else {
            cancelEdgeFlip()
        }

        val cell = pageView.cellAtLocalPoint(localX, localY)
        if (cell == null) {
            pageView.clearDropHighlight()
            hoveredPage = -1
            hoveredCol = -1
            hoveredRow = -1
            return
        }

        val payload = activePayload
        val dragSpanX = (payload as? DragPayload.DesktopTile)?.tile?.spanX?.coerceIn(1, pageView.columns) ?: 1
        val dragSpanY = (payload as? DragPayload.DesktopTile)?.tile?.spanY?.coerceIn(1, pageView.rows) ?: 1

        val rawCol = cell.first
        val rawRow = cell.second
        val anchorCol = rawCol.coerceIn(0, (pageView.columns - dragSpanX).coerceAtLeast(0))
        val anchorRow = rawRow.coerceIn(0, (pageView.rows - dragSpanY).coerceAtLeast(0))
        val page = pagerView.currentPage
        hoveredPage = page
        hoveredCol = anchorCol
        hoveredRow = anchorRow

        val selfId = (payload as? DragPayload.DesktopTile)?.tile?.id
        val directOccupant = callbacks.getTileAt(page, rawCol, rawRow)
        val isMergeTarget = if (dragSpanX == 1 && dragSpanY == 1) {
            directOccupant != null && directOccupant.id != selfId && canCombine(payload, directOccupant)
        } else {
            val footprintTiles = callbacks.getTilesInFootprint(page, anchorCol, anchorRow, dragSpanX, dragSpanY, selfId)
            footprintTiles.size == 1 && canCombine(payload, footprintTiles.first())
        }
        pageView.updateAccentColor(theme.accentColor)
        pageView.setDropHighlight(
            col = anchorCol,
            row = anchorRow,
            isMergeTarget = isMergeTarget,
            spanX = dragSpanX,
            spanY = dragSpanY
        )
    }

    private fun canCombine(payload: DragPayload?, target: DesktopTileModel): Boolean {
        if (target is DesktopTileModel.WidgetTile) return false
        return when (payload) {
            is DragPayload.FolderApp -> true
            is DragPayload.DesktopTile -> when (payload.tile) {
                is DesktopTileModel.AppTile -> true
                is DesktopTileModel.FolderTile -> target is DesktopTileModel.FolderTile
                is DesktopTileModel.WidgetTile -> false
            }
            null -> false
        }
    }

    private fun scheduleEdgeFlip(direction: Int) {
        if (pendingEdgeDirection == direction) return
        pendingEdgeDirection = direction
        handler.removeCallbacks(edgeFlipRunnable)
        handler.postDelayed(edgeFlipRunnable, EDGE_FLIP_DELAY_MS)
    }

    private fun cancelEdgeFlip() {
        if (pendingEdgeDirection != 0) {
            pendingEdgeDirection = 0
            handler.removeCallbacks(edgeFlipRunnable)
        }
    }

    private fun endDragVisuals() {
        cancelEdgeFlip()
        isDragging = false
        pagerView.isPageSwipeLocked = false
        pagerView.currentVisiblePageView()?.clearDropHighlight()

        sourceAnchorView?.alpha = 1f
        sourceAnchorView?.scaleX = 1f
        sourceAnchorView?.scaleY = 1f
        sourceAnchorView = null
        activePayload = null

        ghostIcon.animate().cancel()
        ghostIcon.scaleX = 1f
        ghostIcon.scaleY = 1f
        ghostIcon.elevation = 0f
        ghostIcon.visibility = View.GONE
        ghostIcon.setImageDrawable(ColorDrawable(Color.TRANSPARENT))
        ghostSoftwareBitmap?.recycle()
        ghostSoftwareBitmap = null

        dragTopBar.animate().cancel()
        dragTopBar.visibility = View.GONE
        removeZone.scaleX = 1f
        removeZone.scaleY = 1f
        optionsZone.scaleX = 1f
        optionsZone.scaleY = 1f

        val baseCount = callbacks.getBasePageCount()
        tempAddedTrailingPage = false
        callbacks.onDragEnded(baseCount)
        overRemoveZone = false
        overOptionsZone = false
        hoveredPage = -1
        hoveredCol = -1
        hoveredRow = -1
        hasMovedBeyondSlop = false
        hasExitedFolderBounds = false
        hasShownInFolderGhost = false
    }
}
