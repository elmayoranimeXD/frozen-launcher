package com.example

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.crash.CrashReporter
import com.example.data.db.FolderEntity
import com.example.data.prefs.FrostPreferences
import com.example.data.prefs.PerformanceProfile
import com.example.databinding.ActivityMainBinding
import com.example.monitor.FramePerformanceMonitor
import com.example.monitor.SharedWidgetTicker
import com.example.monitor.SystemTelemetryProvider
import com.example.monitor.SystemTelemetrySnapshot
import com.example.theme.FocalCropHelper
import com.example.theme.ResolvedFrostTheme
import com.example.ui.LauncherActionEvent
import com.example.ui.LauncherViewModel
import com.example.ui.OverlayScreen
import com.example.ui.OverlayState
import com.example.ui.common.AppActionsController
import com.example.ui.common.CrashReportUiHelper
import com.example.ui.common.FolderAddIconsDialogHelper
import com.example.ui.common.FolderWithApps
import com.example.ui.drawer.AppDrawerFragment
import com.example.ui.effects.NoOpVisualEffectsHook
import com.example.ui.home.AppBarDialogsHelper
import com.example.ui.home.DesktopDragController
import com.example.ui.home.DesktopGridPageView
import com.example.ui.home.DesktopGridSnapshot
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopTileView
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DesktopWidgetView
import com.example.ui.home.DockThemeStyler
import com.example.ui.home.DragPayload
import com.example.ui.home.FolderOverlayController
import com.example.ui.home.NoteEditorOverlayController
import com.example.ui.home.SwipeUpHomeLayout
import com.example.ui.settings.SettingsFragment
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostDialogStyler
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.HapticHelper
import com.example.ui.util.MotionHelper
import com.example.ui.util.showFrostThemed
import com.example.util.LaunchTimingLogger
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import java.util.function.Consumer
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        const val ACTION_UNSUSPEND_ALL = "com.example.action.UNSUSPEND_ALL"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var dragController: DesktopDragController
    private lateinit var folderOverlayController: FolderOverlayController
    private lateinit var noteEditorOverlayController: NoteEditorOverlayController
    private lateinit var widgetTicker: SharedWidgetTicker

    lateinit var actionsController: AppActionsController
        private set

    private val viewModel: LauncherViewModel by viewModels()
    private val app: FrostLauncherApp get() = application as FrostLauncherApp

    override val defaultViewModelProviderFactory: androidx.lifecycle.ViewModelProvider.Factory
        get() = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory(application)

    private var currentPrefs = FrostPreferences()
    private var currentTheme = ResolvedFrostTheme()
    private var currentGrid = DesktopGridSnapshot()
    private var latestTelemetry = SystemTelemetrySnapshot()
    private var activeResizeWidgetId: String? = null
    private var renderedOverlay: OverlayScreen = OverlayScreen.NONE
    private var blurListener: Consumer<Boolean>? = null
    private var isInteractiveDraggingDrawer = false
    private val folderOriginRect = Rect()

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        actionsController = AppActionsController(
            activity = this,
            snackbarAnchor = binding.mainRoot,
            launchGhostIcon = binding.ivLaunchGhostIcon,
            onOpenSettings = { viewModel.openSettings() },
            onAppLaunched = {
                viewModel.closeOpenFolder()
                viewModel.closeOverlay()
            },
            isAppOnDesktop = { pkg -> viewModel.isAppOnDesktop(pkg) },
            onToggleDesktop = { entry, currentlyOnDesktop ->
                if (currentlyOnDesktop) {
                    viewModel.removeAppFromDesktop(entry.packageName)
                    Snackbar.make(
                        binding.mainRoot,
                        "${entry.label} quitada del escritorio",
                        Snackbar.LENGTH_SHORT
                    ).show()
                } else {
                    viewModel.placeAppOnDesktop(entry.packageName, binding.desktopPager.currentPage)
                    Snackbar.make(
                        binding.mainRoot,
                        "${entry.label} añadida al escritorio",
                        Snackbar.LENGTH_SHORT
                    ).show()
                }
            }
        )

        dragController = DesktopDragController(
            hostView = binding.mainRoot,
            pagerView = binding.desktopPager,
            pageIndicator = binding.pageIndicator,
            ghostIcon = binding.ivDragGhostIcon,
            dragTopBar = binding.dragTopBar,
            removeZone = binding.dropZoneRemove,
            optionsZone = binding.dropZoneOptions,
            iconCache = app.iconCache,
            callbacks = object : DesktopDragController.Callbacks {
                override fun getTheme(): ResolvedFrostTheme = currentTheme

                override fun isHapticsEnabled(): Boolean = currentPrefs.hapticsEnabled

                override fun getBasePageCount(): Int = currentGrid.pageCount

                override fun getTileAt(page: Int, col: Int, row: Int): DesktopTileModel? =
                    currentGrid.pages[page]?.lastOrNull { tile ->
                        col in tile.column until (tile.column + tile.spanX) &&
                            row in tile.row until (tile.row + tile.spanY)
                    }

                override fun getTilesInFootprint(
                    page: Int,
                    col: Int,
                    row: Int,
                    spanX: Int,
                    spanY: Int,
                    excludeId: String?
                ): List<DesktopTileModel> {
                    return currentGrid.pages[page].orEmpty().filter { other ->
                        other.id != excludeId &&
                            col < other.column + other.spanX &&
                            col + spanX > other.column &&
                            row < other.row + other.spanY &&
                            row + spanY > other.row
                    }
                }

                override fun getOpenFolderCardBounds(outRect: Rect): Boolean =
                    folderOverlayController.getCardScreenBounds(outRect)

                override fun onHideOpenFolderForDragOut() {
                    folderOverlayController.hideTemporarilyForDragOut()
                }

                override fun onFolderInternalDragMove(sourceFolderId: String, rawX: Float, rawY: Float) {
                    folderOverlayController.onInternalReorderMove(sourceFolderId, rawX, rawY)
                }

                override fun onFolderInternalDragEnd(sourceFolderId: String, commit: Boolean) {
                    folderOverlayController.onInternalReorderEnd(sourceFolderId, commit)
                }

                override fun onOpenContextMenu(payload: DragPayload, anchorView: View) {
                    when (payload) {
                        is DragPayload.DesktopTile -> when (val tile = payload.tile) {
                            is DesktopTileModel.AppTile -> {
                                actionsController.showContextMenu(
                                    entry = tile.app,
                                    view = anchorView,
                                    hapticsEnabled = currentPrefs.hapticsEnabled,
                                    onBringToFront = if (currentPrefs.allowWidgetOverlap) {
                                        { viewModel.bringDesktopItemToFront(tile.id) }
                                    } else {
                                        null
                                    },
                                    onSendToBack = if (currentPrefs.allowWidgetOverlap) {
                                        { viewModel.sendDesktopItemToBack(tile.id) }
                                    } else {
                                        null
                                    }
                                )
                            }
                            is DesktopTileModel.FolderTile -> {
                                showFolderContextMenu(tile)
                            }
                            is DesktopTileModel.WidgetTile -> {
                                showWidgetContextMenu(tile)
                            }
                        }
                        is DragPayload.FolderApp -> {
                            actionsController.showContextMenu(
                                payload.app,
                                anchorView,
                                currentPrefs.hapticsEnabled
                            )
                        }
                    }
                }

                override fun onRemoveFromDesktop(payload: DragPayload) {
                    viewModel.handleRemoveFromDesktopDrop(payload)
                }

                override fun onDropOnCell(
                    payload: DragPayload,
                    targetPage: Int,
                    targetCol: Int,
                    targetRow: Int
                ) {
                    viewModel.handleDesktopDrop(payload, targetPage, targetCol, targetRow)
                }

                override fun onDragEnded(pageCountToRestore: Int) {
                    if (binding.desktopPager.pageCount != pageCountToRestore) {
                        binding.desktopPager.setPages(pageCountToRestore)
                        binding.pageIndicator.setPages(pageCountToRestore, binding.desktopPager.currentPage)
                    }
                    if (viewModel.openFolder.value != null) {
                        folderOverlayController.restoreAfterCancelledDrag()
                    }
                }
            }
        )

        folderOverlayController = FolderOverlayController(
            binding = binding.folderOverlay,
            iconCache = app.iconCache,
            sharedPool = viewModel.sharedAppGridViewPool,
            callbacks = object : FolderOverlayController.Callbacks {
                override fun onAppClick(app: com.example.data.db.AppEntryEntity, view: View) {
                    actionsController.launchApp(app, view, currentPrefs.hapticsEnabled)
                }

                override fun onAppLongPress(
                    folderId: String,
                    app: com.example.data.db.AppEntryEntity,
                    view: View
                ) {
                    dragController.startFolderAppDrag(folderId, app, view)
                }

                override fun onRenameFolder(folderId: String, newName: String) {
                    viewModel.renameFolder(folderId, newName)
                }

                override fun onAddIconsClick(folderWithApps: FolderWithApps) {
                    showAddIconsForFolder(folderWithApps)
                }

                override fun onCustomizeFolderClick(folderWithApps: FolderWithApps) {
                    showFolderCustomizationDialog(folderWithApps)
                }

                override fun onResizeFolderWindow(
                    folderId: String,
                    widthDp: Int,
                    heightDp: Int,
                    preset: Int
                ) {
                    viewModel.updateFolderWindowSize(folderId, widthDp, heightDp, preset)
                }

                override fun onChangeSortMode(folderId: String, sortMode: Int) {
                    viewModel.updateFolderSortMode(folderId, sortMode)
                }

                override fun onReorderApps(folderId: String, orderedPackages: List<String>) {
                    viewModel.reorderAppsInFolder(folderId, orderedPackages)
                }

                override fun onRequestClose() {
                    viewModel.closeOpenFolder()
                }
            }
        ).also {
            it.bindBackdropBlur(window, binding.homeContent)
        }

        binding.mainRoot.isDragActiveProvider = { dragController.isDragging }
        binding.mainRoot.dragTouchInterceptor = { ev -> dragController.handleTouchEvent(ev) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                if (folderOverlayController.isVisible) {
                    folderOverlayController.applyPredictiveBackProgress(backEvent.progress)
                }
            }

            override fun handleOnBackCancelled() {
                if (folderOverlayController.isVisible) {
                    folderOverlayController.cancelPredictiveBack()
                }
            }

            override fun handleOnBackPressed() {
                when {
                    dragController.isDragging -> dragController.cancelDrag()
                    noteEditorOverlayController.isVisible -> noteEditorOverlayController.close()
                    activeResizeWidgetId != null -> exitWidgetResizeMode()
                    folderOverlayController.isVisible || viewModel.openFolder.value != null ->
                        viewModel.closeOpenFolder()
                    viewModel.overlayState.value.screen != OverlayScreen.NONE ->
                        viewModel.closeOverlay()
                    else -> Unit // Launcher HOME permanece en inicio
                }
            }
        })

        ViewCompat.setOnApplyWindowInsetsListener(binding.mainRoot) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())

            binding.homeHeader.updatePadding(top = sysBars.top + dp(8))
            val dockLp = binding.homeDockBar.root.layoutParams as ConstraintLayout.LayoutParams
            dockLp.bottomMargin = sysBars.bottom + dp(14)
            binding.homeDockBar.root.layoutParams = dockLp

            val overlayBottom = maxOf(sysBars.bottom, imeInsets.bottom)
            binding.overlayContainer.updatePadding(
                top = sysBars.top,
                bottom = overlayBottom
            )
            binding.noteEditorOverlay.noteEditorCard.updatePadding(
                top = sysBars.top + dp(10),
                bottom = overlayBottom + dp(10)
            )
            insets
        }

        binding.desktopPager.onPageChanged = { page ->
            binding.pageIndicator.setPages(binding.desktopPager.pageCount, page)
        }
        binding.desktopPager.pageBinder = { pageView, pageIndex ->
            bindDesktopPage(pageView, pageIndex)
        }

        noteEditorOverlayController = NoteEditorOverlayController(
            binding = binding.noteEditorOverlay,
            onSaveMarkdown = { widgetId, markdown ->
                viewModel.updateWidgetNotesMarkdown(widgetId, markdown)
            },
            onVisibilityChanged = {
                updateTickerVisibility()
            }
        )
        widgetTicker = SharedWidgetTicker(this) {
            refreshSharedTelemetry()
        }

        currentTheme = viewModel.resolvedTheme.value
        applyResolvedThemeToHome(currentTheme)

        binding.safeModeBanner.setOnClickListener {
            HapticHelper.tap(it, currentPrefs.hapticsEnabled)
            viewModel.openSettings()
        }
        updateSafeModeBanner()

        // Gesto v2 preservado: deslizar hacia arriba en espacio vacío o dock siguiendo al dedo
        binding.homeContent.isDragInProgressProvider = { dragController.isDragging }
        binding.homeContent.drawerDragCallback = object : SwipeUpHomeLayout.DrawerDragCallback {
            override fun canBeginDrawerDrag(): Boolean =
                viewModel.overlayState.value.screen == OverlayScreen.NONE &&
                    !folderOverlayController.isVisible &&
                    !noteEditorOverlayController.isVisible &&
                    !dragController.isDragging

            override fun onDrawerDragStarted() {
                beginInteractiveDrawerDrag()
            }

            override fun onDrawerDragProgress(progress: Float) {
                updateInteractiveDrawerDrag(progress)
            }

            override fun onDrawerDragReleased(shouldOpen: Boolean, velocityY: Float) {
                finishInteractiveDrawerDrag(shouldOpen)
            }
        }

        binding.homeDockBar.homeDrawerHandle.setOnClickListener {
            HapticHelper.tap(it, currentPrefs.hapticsEnabled)
            viewModel.openDrawer(focusSearch = false)
        }
        MotionHelper.attachPressScaleFeedback(binding.homeDockBar.homeDrawerHandle) { currentTheme }

        binding.btnHomeSettings.setOnClickListener {
            HapticHelper.tap(it, currentPrefs.hapticsEnabled)
            viewModel.openSettings()
        }
        MotionHelper.attachPressScaleFeedback(binding.btnHomeSettings) { currentTheme }

        binding.btnHomeReorganize.setOnClickListener {
            HapticHelper.tap(it, currentPrefs.hapticsEnabled)
            actionsController.triggerReorganizeWithPreview()
        }
        MotionHelper.attachPressScaleFeedback(binding.btnHomeReorganize) { currentTheme }

        binding.btnHomeEmergencyUnsuspend.setOnClickListener {
            HapticHelper.tap(it, currentPrefs.hapticsEnabled)
            actionsController.triggerEmergencyUnsuspendAll()
        }
        MotionHelper.attachPressScaleFeedback(binding.btnHomeEmergencyUnsuspend) { currentTheme }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wm = getSystemService(WINDOW_SERVICE) as? WindowManager
            val listener = Consumer<Boolean> {
                val activeScreen = viewModel.overlayState.value.screen
                applyOverlayVisualBlur(activeScreen != OverlayScreen.NONE, activeScreen)
            }
            blurListener = listener
            wm?.addCrossWindowBlurEnabledListener(listener)
        }

        NoOpVisualEffectsHook.onAttach(binding.homeContent, currentTheme.performanceProfile)
        observeState()
        handleIncomingIntent(intent, isNewIntent = false)
        checkPreviousLaunchErrorNotice()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, isNewIntent = true)
    }

    override fun onStart() {
        super.onStart()
        latestTelemetry = captureCurrentTelemetry()
        widgetTicker.onStart()
        FramePerformanceMonitor.start(window)
        updateTickerVisibility()
    }

    override fun onResume() {
        super.onResume()
        refreshExecutorBadge()
        updateSafeModeBanner()
        viewModel.themeManager.wallpaperColorResolver.refreshNow()
        updateTickerVisibility()
        widgetTicker.refreshNowIfActive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            LaunchTimingLogger.onMainWindowFocusLost()
        } else {
            actionsController.cancelLaunchAnimation()
        }
    }

    override fun onStop() {
        FramePerformanceMonitor.stop(window)
        widgetTicker.onStop()
        actionsController.cancelLaunchAnimation()
        super.onStop()
    }

    override fun onDestroy() {
        widgetTicker.onStop()
        NoOpVisualEffectsHook.onDetach()
        dragController.cancelDrag()
        binding.mainRoot.dragTouchInterceptor = null
        binding.mainRoot.isDragActiveProvider = null
        binding.homeContent.drawerDragCallback = null
        binding.homeContent.isDragInProgressProvider = null
        binding.homeContent.foldersRecyclerView = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wm = getSystemService(WINDOW_SERVICE) as? WindowManager
            blurListener?.let { wm?.removeCrossWindowBlurEnabledListener(it) }
        }
        binding.desktopPager.clearPool()
        folderOverlayController.release()
        actionsController.dismissPopups()
        super.onDestroy()
    }

    private fun handleIncomingIntent(incoming: Intent?, isNewIntent: Boolean) {
        if (incoming?.action == ACTION_UNSUSPEND_ALL) {
            actionsController.triggerEmergencyUnsuspendAll()
            return
        }
        if (isNewIntent) {
            isInteractiveDraggingDrawer = false
            resetInteractiveHomeTransforms()
            dragController.cancelDrag()
            exitWidgetResizeMode()
            noteEditorOverlayController.close()
            viewModel.closeOpenFolder()
            actionsController.dismissPopups()
            viewModel.closeOverlay()
            binding.desktopPager.snapToPage(0, smooth = false)
        }
    }

    private fun refreshExecutorBadge() {
        lifecycleScope.launch {
            val status = app.executorManager.getStatus()
            binding.tvExecutorBadge.text = status.activeExecutor.displayName
            refreshSharedTelemetry()
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.preferences.collect { prefs ->
                        val scaleChanged = currentPrefs.folderTitleTextScale != prefs.folderTitleTextScale
                        val freedChanged = currentPrefs.dailyFreedRamDate != prefs.dailyFreedRamDate ||
                            currentPrefs.dailyFreedRamKb != prefs.dailyFreedRamKb
                        currentPrefs = prefs
                        folderOverlayController.updateGlobalFolderTitleScale(prefs.folderTitleTextScale)
                        if (scaleChanged) {
                            binding.desktopPager.refreshVisiblePages()
                        }
                        if (freedChanged) {
                            latestTelemetry = captureCurrentTelemetry()
                            binding.desktopPager.updateWidgetTelemetry(latestTelemetry)
                        }
                    }
                }

                launch {
                    viewModel.resolvedTheme.collect { theme ->
                        currentTheme = theme
                        applyResolvedThemeToHome(theme)
                        folderOverlayController.updateTheme(theme)
                        actionsController.updateTheme(theme)
                        app.iconCache.updatePlaceholderCornerRadiusDp(theme.iconCornerRadiusDp)
                        binding.desktopPager.refreshVisiblePages()
                        val activeScreen = viewModel.overlayState.value.screen
                        applyOverlayVisualBlur(activeScreen != OverlayScreen.NONE, activeScreen)
                    }
                }

                launch {
                    viewModel.activeBackgroundBitmap.collect { bitmap ->
                        renderThemeBackground(
                            bitmap = bitmap,
                            scaleTypeKey = currentTheme.backgroundScaleType,
                            focusX = currentTheme.backgroundFocusX,
                            focusY = currentTheme.backgroundFocusY
                        )
                    }
                }

                launch {
                    viewModel.themeMessages.collect { msg ->
                        Snackbar.make(binding.mainRoot, msg, Snackbar.LENGTH_LONG).show()
                    }
                }

                launch {
                    viewModel.overlayState.collect { overlay ->
                        renderOverlay(overlay)
                        updateTickerVisibility()
                    }
                }

                launch {
                    viewModel.desktopGrid.collect { snapshot ->
                        currentGrid = snapshot
                        if (activeResizeWidgetId != null &&
                            snapshot.allTiles.none { it.id == activeResizeWidgetId }
                        ) {
                            activeResizeWidgetId = null
                        }
                        val pageCount = if (dragController.isDragging) {
                            maxOf(snapshot.pageCount, binding.desktopPager.pageCount)
                        } else {
                            snapshot.pageCount
                        }
                        binding.desktopPager.setPages(pageCount)
                        binding.pageIndicator.setPages(pageCount, binding.desktopPager.currentPage)
                        binding.tvHomeEmpty.visibility =
                            if (snapshot.allTiles.isEmpty()) View.VISIBLE else View.GONE
                    }
                }

                launch {
                    viewModel.openFolder.collect { openFolder ->
                        folderOverlayController.render(openFolder)
                        updateTickerVisibility()
                    }
                }

                launch {
                    viewModel.launchingLabel.collect { label ->
                        if (label.isNullOrBlank()) {
                            binding.launchingProgressPill.visibility = View.GONE
                        } else {
                            binding.tvLaunchingProgressLabel.text = "Descongelando $label…"
                            binding.launchingProgressPill.visibility = View.VISIBLE
                        }
                    }
                }

                launch {
                    viewModel.recoveryDisabledApps.collect { detected ->
                        if (detected.isNotEmpty()) {
                            actionsController.showImportDisabledAppsDialog(
                                candidates = detected,
                                title = "Recuperar apps deshabilitadas (${detected.size})",
                                onDismissed = { app.appPackageMonitor.dismissRecoveryPrompt() }
                            )
                        }
                    }
                }

                launch {
                    app.suspensionManager.messages.collect { msg ->
                        Snackbar.make(binding.mainRoot, msg, Snackbar.LENGTH_LONG).show()
                    }
                }

                launch {
                    app.iconCache.batchReadyPackages.collect { readyPackages ->
                        val appsByPkg = viewModel.apps.value.associateBy { it.packageName }
                        binding.desktopPager.notifyIconsReady(
                            readyPackages = readyPackages,
                            iconCache = app.iconCache,
                            theme = currentTheme,
                            appsByPkg = appsByPkg
                        )
                        folderOverlayController.notifyBatchReady(readyPackages)
                    }
                }

                launch {
                    viewModel.actionEvents.collect { event ->
                        handleActionEvent(event)
                    }
                }

                launch {
                    viewModel.folderCreatedEvents.collect {
                        HapticHelper.folderCreated(binding.mainRoot, currentPrefs.hapticsEnabled)
                    }
                }
            }
        }
    }

    private fun bindDesktopPage(pageView: DesktopGridPageView, pageIndex: Int) {
        val snapshot = currentGrid
        binding.desktopPager.releasePageChildren(pageView)
        pageView.setGridDimensions(snapshot.columns, snapshot.rows)
        pageView.updateAccentColor(currentTheme.accentColor)
        pageView.onEmptySpaceLongPress = { pIdx, col, row ->
            if (!dragController.isDragging &&
                !folderOverlayController.isVisible &&
                !noteEditorOverlayController.isVisible
            ) {
                HapticHelper.longPress(pageView, currentPrefs.hapticsEnabled)
                exitWidgetResizeMode()
                showWidgetsPickerDialog(pIdx, col, row)
            }
        }

        val appsByPkg = viewModel.apps.value.associateBy { it.packageName }
        val tiles = snapshot.pages[pageIndex].orEmpty().sortedBy { it.item.zOrder }
        val density = resources.displayMetrics.density
        tiles.forEachIndexed { zIdx, tile ->
            val zTranslation = (zIdx + 1) * 0.25f * density
            when (tile) {
                is DesktopTileModel.AppTile,
                is DesktopTileModel.FolderTile -> {
                    val tileView = binding.desktopPager.acquireTileView()
                    tileView.translationZ = zTranslation
                    tileView.bind(
                        tile = tile,
                        iconCache = app.iconCache,
                        theme = currentTheme,
                        rowsCount = snapshot.rows,
                        globalFolderTitleScale = currentPrefs.folderTitleTextScale,
                        rowIndex = tile.row
                    )
                    tileView.setOnClickListener { v ->
                        exitWidgetResizeMode()
                        when (tile) {
                            is DesktopTileModel.AppTile -> {
                                actionsController.launchApp(tile.app, v, currentPrefs.hapticsEnabled)
                            }
                            is DesktopTileModel.FolderTile -> {
                                HapticHelper.tap(v, currentPrefs.hapticsEnabled)
                                if ((v as? DesktopTileView)?.getIconScreenBounds(folderOriginRect) == true) {
                                    folderOverlayController.setOpenOriginBounds(folderOriginRect)
                                } else {
                                    folderOverlayController.setOpenOriginBounds(null)
                                }
                                viewModel.openFolder(tile.folder.id)
                            }
                            is DesktopTileModel.WidgetTile -> Unit
                        }
                    }
                    tileView.setOnLongClickListener { v ->
                        exitWidgetResizeMode()
                        dragController.startDesktopTileDrag(tile, v)
                    }
                    pageView.addView(
                        tileView,
                        DesktopGridPageView.LayoutParams(
                            column = tile.column,
                            row = tile.row,
                            spanX = tile.spanX,
                            spanY = tile.spanY
                        )
                    )
                }

                is DesktopTileModel.WidgetTile -> {
                    val widgetView = binding.desktopPager.acquireWidgetView()
                    widgetView.translationZ = zTranslation
                    widgetView.bind(
                        tile = tile,
                        theme = currentTheme,
                        columns = snapshot.columns,
                        rows = snapshot.rows,
                        telemetry = latestTelemetry,
                        resizeModeActive = activeResizeWidgetId == tile.id,
                        iconCache = app.iconCache,
                        appsByPkg = appsByPkg
                    )
                    widgetView.onWidgetResizeCommitted = { widgetId, newSpanX, newSpanY ->
                        viewModel.resizeDesktopWidget(widgetId, newSpanX, newSpanY)
                    }
                    widgetView.onResizeModeExited = {
                        exitWidgetResizeMode()
                    }
                    widgetView.onAppBarAppClick = { entry, iconView ->
                        exitWidgetResizeMode()
                        actionsController.launchApp(entry, iconView, currentPrefs.hapticsEnabled)
                    }
                    widgetView.onAppBarAddClick = { barTile ->
                        exitWidgetResizeMode()
                        showAppBarAddAppsDialog(barTile)
                    }
                    widgetView.setOnClickListener { v ->
                        if (activeResizeWidgetId != null && activeResizeWidgetId != tile.id) {
                            exitWidgetResizeMode()
                            return@setOnClickListener
                        }
                        HapticHelper.tap(v, currentPrefs.hapticsEnabled)
                        when (tile.widgetType) {
                            DesktopWidgetType.CLOCK -> promptEditClockPhrase(tile)
                            DesktopWidgetType.NOTES -> {
                                noteEditorOverlayController.open(
                                    widgetId = tile.id,
                                    initialMarkdown = tile.config.notesMarkdown
                                )
                            }
                            DesktopWidgetType.PERFORMANCE -> refreshSharedTelemetry()
                            DesktopWidgetType.APP_BAR -> {
                                if (tile.config.appBarPackages.isEmpty()) {
                                    showAppBarAddAppsDialog(tile)
                                } else {
                                    showAppBarManageDialog(tile)
                                }
                            }
                        }
                    }
                    widgetView.setOnLongClickListener { v ->
                        exitWidgetResizeMode()
                        dragController.startDesktopTileDrag(tile, v)
                    }
                    pageView.addView(
                        widgetView,
                        DesktopGridPageView.LayoutParams(
                            column = tile.column,
                            row = tile.row,
                            spanX = tile.spanX,
                            spanY = tile.spanY
                        )
                    )
                }
            }
        }
    }

    private fun showWidgetsPickerDialog(pageIndex: Int, col: Int, row: Int) {
        val options = arrayOf(
            "Reloj (4×2) — Hora, fecha y frase editable",
            "Notas (Markdown 2×2) — Texto local con formato",
            "Notas ancho (Markdown 4×2) — Panel amplio",
            "Rendimiento (2×2) — Batería mA, RAM libre y liberada hoy",
            "Barra de apps (4×1) — Accesos rápidos en cristal líquido azul"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.desktop_menu_widgets)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> viewModel.addDesktopWidget(DesktopWidgetType.CLOCK, pageIndex, col, row, 4, 2)
                    1 -> viewModel.addDesktopWidget(DesktopWidgetType.NOTES, pageIndex, col, row, 2, 2)
                    2 -> viewModel.addDesktopWidget(DesktopWidgetType.NOTES, pageIndex, col, row, 4, 2)
                    3 -> viewModel.addDesktopWidget(DesktopWidgetType.PERFORMANCE, pageIndex, col, row, 2, 2)
                    4 -> viewModel.addDesktopWidget(DesktopWidgetType.APP_BAR, pageIndex, col, row, 4, 1)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun showWidgetContextMenu(tile: DesktopTileModel.WidgetTile) {
        val options = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        when (tile.widgetType) {
            DesktopWidgetType.CLOCK -> {
                options.add("Editar frase del reloj")
                actions.add { promptEditClockPhrase(tile) }
                options.add("Redimensionar en escritorio (${tile.spanX}×${tile.spanY})")
                actions.add { enterWidgetResizeMode(tile.id) }
            }
            DesktopWidgetType.NOTES -> {
                options.add("Editar nota (Markdown)")
                actions.add { noteEditorOverlayController.open(tile.id, tile.config.notesMarkdown) }
                options.add("Redimensionar en escritorio (${tile.spanX}×${tile.spanY})")
                actions.add { enterWidgetResizeMode(tile.id) }
                options.add("Tamaño 2×2")
                actions.add { viewModel.resizeDesktopWidget(tile.id, 2, 2) }
                options.add("Tamaño 4×2")
                actions.add { viewModel.resizeDesktopWidget(tile.id, 4, 2) }
            }
            DesktopWidgetType.PERFORMANCE -> {
                options.add("Actualizar lecturas ahora")
                actions.add { refreshSharedTelemetry() }
                options.add("Redimensionar en escritorio (${tile.spanX}×${tile.spanY})")
                actions.add { enterWidgetResizeMode(tile.id) }
            }
            DesktopWidgetType.APP_BAR -> {
                options.add(getString(R.string.widget_app_bar_add_app))
                actions.add { showAppBarAddAppsDialog(tile) }
                options.add(getString(R.string.widget_app_bar_reorder))
                actions.add { showAppBarManageDialog(tile) }
                options.add("Redimensionar en escritorio (${tile.spanX}×${tile.spanY})")
                actions.add { enterWidgetResizeMode(tile.id) }
            }
        }
        if (currentPrefs.allowWidgetOverlap) {
            options.add(getString(R.string.widget_bring_to_front))
            actions.add { viewModel.bringDesktopItemToFront(tile.id) }
            options.add(getString(R.string.widget_send_to_back))
            actions.add { viewModel.sendDesktopItemToBack(tile.id) }
        }
        options.add("Quitar del escritorio")
        actions.add { viewModel.removeDesktopWidget(tile) }

        val title = when (tile.widgetType) {
            DesktopWidgetType.CLOCK -> "Widget Reloj"
            DesktopWidgetType.NOTES -> "Widget Notas (Markdown)"
            DesktopWidgetType.PERFORMANCE -> "Widget Rendimiento"
            DesktopWidgetType.APP_BAR -> "Widget Barra de apps"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setItems(options.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.invoke()
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun showAppBarAddAppsDialog(tile: DesktopTileModel.WidgetTile) {
        AppBarDialogsHelper.showAddAppsDialog(
            context = this,
            currentPackages = tile.config.appBarPackages,
            allApps = viewModel.apps.value,
            iconCache = app.iconCache,
            theme = currentTheme,
            onPackagesSelected = { updated ->
                viewModel.updateWidgetAppBarPackages(tile.id, updated)
            }
        )
    }

    private fun showAppBarManageDialog(tile: DesktopTileModel.WidgetTile) {
        val appsByPkg = viewModel.apps.value.associateBy { it.packageName }
        AppBarDialogsHelper.showManageAppsDialog(
            context = this,
            currentPackages = tile.config.appBarPackages,
            appsByPkg = appsByPkg,
            iconCache = app.iconCache,
            theme = currentTheme,
            onSavePackages = { updated ->
                viewModel.updateWidgetAppBarPackages(tile.id, updated)
            },
            onRequestAddApp = { currentSelection ->
                viewModel.updateWidgetAppBarPackages(tile.id, currentSelection)
                AppBarDialogsHelper.showAddAppsDialog(
                    context = this,
                    currentPackages = currentSelection,
                    allApps = viewModel.apps.value,
                    iconCache = app.iconCache,
                    theme = currentTheme,
                    onPackagesSelected = { updated ->
                        viewModel.updateWidgetAppBarPackages(tile.id, updated)
                    }
                )
            }
        )
    }

    private fun promptEditClockPhrase(tile: DesktopTileModel.WidgetTile) {
        val input = EditText(this).apply {
            setText(tile.config.clockPhrase)
            setSelection(text?.length ?: 0)
            hint = "Tu frase para el reloj"
            setSingleLine()
            FrostDialogStyler.styleEditText(this, currentTheme)
        }
        val container = LinearLayout(this).apply {
            setPadding(48, 20, 48, 8)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Frase del widget Reloj")
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                viewModel.updateWidgetClockPhrase(tile.id, input.text.toString())
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun enterWidgetResizeMode(widgetId: String) {
        activeResizeWidgetId = widgetId
        binding.desktopPager.setActiveResizeWidgetId(widgetId)
    }

    private fun exitWidgetResizeMode() {
        if (activeResizeWidgetId != null) {
            activeResizeWidgetId = null
            binding.desktopPager.setActiveResizeWidgetId(null)
        }
    }

    private fun captureCurrentTelemetry(): SystemTelemetrySnapshot {
        val today = SystemTelemetryProvider.todayDateKey()
        val freedTodayKb = if (currentPrefs.dailyFreedRamDate == today) {
            currentPrefs.dailyFreedRamKb
        } else {
            0L
        }
        return SystemTelemetryProvider.captureSnapshot(
            context = this,
            freedRamTodayKb = freedTodayKb,
            hasPrivilegedExecutor = app.executorManager.hasPrivilegedExecutor
        )
    }

    private fun refreshSharedTelemetry() {
        latestTelemetry = captureCurrentTelemetry()
        binding.desktopPager.updateWidgetTelemetry(latestTelemetry)
    }

    private fun updateTickerVisibility() {
        val desktopVisible = viewModel.overlayState.value.screen == OverlayScreen.NONE &&
            !folderOverlayController.isVisible &&
            !noteEditorOverlayController.isVisible
        widgetTicker.setDesktopVisible(desktopVisible)
    }

    private fun showFolderContextMenu(tile: DesktopTileModel.FolderTile) {
        val currentSizeLabel = when {
            tile.folder.minimizedSpanX == 0 -> "Global (${currentPrefs.defaultFolderSpanX}×${currentPrefs.defaultFolderSpanY})"
            else -> "${tile.folder.minimizedSpanX}×${tile.folder.minimizedSpanY}"
        }
        val options = ArrayList<String>(8).apply {
            add("Abrir carpeta")
            add("Cambiar nombre")
            add("Añadir iconos")
            add("Tamaño en escritorio ($currentSizeLabel)")
            add("Personalizar carpeta (ventana, orden, texto)")
            if (currentPrefs.allowWidgetOverlap) {
                add(getString(R.string.widget_bring_to_front))
                add(getString(R.string.widget_send_to_back))
            }
            add("Quitar del escritorio")
        }
        val actions = ArrayList<() -> Unit>(8).apply {
            add {
                val tv = binding.desktopPager.currentVisiblePageView()?.findTileViewById(tile.id)
                if (tv?.getIconScreenBounds(folderOriginRect) == true) {
                    folderOverlayController.setOpenOriginBounds(folderOriginRect)
                } else {
                    folderOverlayController.setOpenOriginBounds(null)
                }
                viewModel.openFolder(tile.folder.id)
            }
            add { promptRenameFolder(tile) }
            add { showAddIconsForFolder(FolderWithApps(tile.folder, tile.apps)) }
            add { showMinimizedSpanPicker(tile.folder) }
            add { showFolderCustomizationDialog(FolderWithApps(tile.folder, tile.apps)) }
            if (currentPrefs.allowWidgetOverlap) {
                add { viewModel.bringDesktopItemToFront(tile.id) }
                add { viewModel.sendDesktopItemToBack(tile.id) }
            }
            add {
                viewModel.removeFolderFromDesktop(tile.folder.id)
                Snackbar.make(
                    binding.mainRoot,
                    "Carpeta '${tile.folder.name}' quitada del escritorio (apps en el cajón)",
                    Snackbar.LENGTH_SHORT
                ).show()
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(tile.folder.name)
            .setItems(options.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.invoke()
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun showFolderCustomizationDialog(folderWithApps: FolderWithApps) {
        val folder = folderWithApps.folder
        val minimizedLabel = if (folder.minimizedSpanX == 0) {
            "Global (${currentPrefs.defaultFolderSpanX}×${currentPrefs.defaultFolderSpanY})"
        } else {
            "${folder.minimizedSpanX}×${folder.minimizedSpanY}"
        }
        val windowLabel = when (folder.sizePreset) {
            FolderEntity.PRESET_SMALL -> "Pequeño"
            FolderEntity.PRESET_LARGE -> "Grande"
            FolderEntity.PRESET_CUSTOM -> "${folder.windowWidthDp}×${folder.windowHeightDp}dp"
            else -> "Mediano"
        }
        val sortLabel = when (folder.sortMode) {
            FolderEntity.SORT_ALPHABETICAL -> "Alfabético (A–Z)"
            FolderEntity.SORT_MOST_USED -> "Más usados"
            else -> "Manual (arrastrar)"
        }
        val titleScaleLabel = if (folder.titleScaleOverride <= 0f) {
            "Global (${(currentPrefs.folderTitleTextScale * 100f).roundToInt()}%)"
        } else {
            "${(folder.titleScaleOverride * 100f).roundToInt()}%"
        }

        val items = arrayOf(
            "Tamaño en escritorio: $minimizedLabel",
            "Tamaño de ventana abierta: $windowLabel",
            "Orden de iconos: $sortLabel",
            "Escala del nombre: $titleScaleLabel"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Personalizar '${folder.name}'")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showMinimizedSpanPicker(folder)
                    1 -> showFloatingWindowPresetPicker(folder)
                    2 -> showFolderSortModePicker(folder)
                    3 -> showFolderTitleScalePicker(folder)
                }
            }
            .setNegativeButton(R.string.close, null)
            .showFrostThemed(currentTheme)
    }

    private fun showMinimizedSpanPicker(folder: FolderEntity) {
        val labels = arrayOf(
            "Global (${currentPrefs.defaultFolderSpanX}×${currentPrefs.defaultFolderSpanY})",
            "1×1 (vista previa 2×2)",
            "2×1 (hasta 6 iconos)",
            "2×2 (hasta 9 iconos grandes)"
        )
        val checked = when {
            folder.minimizedSpanX == 0 -> 0
            folder.minimizedSpanX == 2 && folder.minimizedSpanY == 2 -> 3
            folder.minimizedSpanX == 2 -> 2
            else -> 1
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.folder_minimized_size_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val (sx, sy) = when (which) {
                    1 -> 1 to 1
                    2 -> 2 to 1
                    3 -> 2 to 2
                    else -> 0 to 0
                }
                viewModel.setFolderMinimizedSpan(folder.id, sx, sy)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun showFloatingWindowPresetPicker(folder: FolderEntity) {
        val labels = arrayOf("Pequeño", "Mediano", "Grande")
        val checked = when (folder.sizePreset) {
            FolderEntity.PRESET_SMALL -> 0
            FolderEntity.PRESET_LARGE -> 2
            else -> 1
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Tamaño de ventana flotante")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val preset = when (which) {
                    0 -> FolderEntity.PRESET_SMALL
                    2 -> FolderEntity.PRESET_LARGE
                    else -> FolderEntity.PRESET_MEDIUM
                }
                viewModel.updateFolderWindowSize(folder.id, 0, 0, preset)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun showFolderSortModePicker(folder: FolderEntity) {
        val labels = arrayOf(
            "Manual (arrastrar iconos)",
            "Alfabético (A–Z)",
            "Más usados"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Orden de iconos en carpeta")
            .setSingleChoiceItems(labels, folder.sortMode.coerceIn(0, 2)) { dialog, which ->
                viewModel.updateFolderSortMode(folder.id, which)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun showFolderTitleScalePicker(folder: FolderEntity) {
        val scales = floatArrayOf(0f, 0.80f, 1.0f, 1.20f, 1.40f)
        val labels = arrayOf(
            "Global (${(currentPrefs.folderTitleTextScale * 100f).roundToInt()}%)",
            "Pequeño (80%)",
            "Normal (100%)",
            "Grande (120%)",
            "Muy grande (140%)"
        )
        val checked = when {
            folder.titleScaleOverride <= 0f -> 0
            folder.titleScaleOverride < 0.90f -> 1
            folder.titleScaleOverride < 1.10f -> 2
            folder.titleScaleOverride < 1.30f -> 3
            else -> 4
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Escala del nombre de '${folder.name}'")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                viewModel.setFolderTitleScale(folder.id, scales[which])
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun promptRenameFolder(tile: DesktopTileModel.FolderTile) {
        val input = EditText(this).apply {
            setText(tile.folder.name)
            setSelection(tile.folder.name.length)
            setSingleLine()
            FrostDialogStyler.styleEditText(this, currentTheme)
        }
        val container = LinearLayout(this).apply {
            setPadding(48, 20, 48, 8)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Renombrar carpeta")
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                viewModel.renameFolder(tile.folder.id, input.text.toString())
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    private fun showAddIconsForFolder(folderWithApps: FolderWithApps) {
        val folderNames = viewModel.foldersWithApps.value.associate {
            it.folder.id to it.folder.name
        }
        FolderAddIconsDialogHelper.show(
            context = this,
            folderName = folderWithApps.folder.name,
            folderId = folderWithApps.folder.id,
            allApps = viewModel.apps.value,
            folderNamesById = folderNames,
            iconCache = app.iconCache,
            theme = currentTheme,
            onApplySelection = { selectedPackages ->
                viewModel.setFolderMembership(folderWithApps.folder.id, selectedPackages)
            }
        )
    }

    private fun applyResolvedThemeToHome(theme: ResolvedFrostTheme) {
        val baseScrimRgb = theme.homeScrimColor and 0x00FFFFFF
        val baseScrimAlpha = Color.alpha(theme.homeScrimColor).coerceIn(24, 140)
        val bands = theme.backgroundBandLuminance
        val stopAlphas = intArrayOf(
            (baseScrimAlpha + ((bands.top - 0.35f) * 72f).toInt().coerceIn(-12, 42)).coerceIn(24, 152),
            (baseScrimAlpha + ((bands.middle - 0.35f) * 72f).toInt().coerceIn(-12, 42)).coerceIn(24, 152),
            (baseScrimAlpha + ((bands.bottom - 0.35f) * 72f).toInt().coerceIn(-12, 42)).coerceIn(24, 152)
        )
        binding.homeWallpaperScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                (stopAlphas[0] shl 24) or baseScrimRgb,
                (stopAlphas[1] shl 24) or baseScrimRgb,
                (stopAlphas[2] shl 24) or baseScrimRgb
            )
        )
        renderThemeBackground(
            bitmap = viewModel.activeBackgroundBitmap.value,
            scaleTypeKey = theme.backgroundScaleType,
            focusX = theme.backgroundFocusX,
            focusY = theme.backgroundFocusY
        )

        binding.homeClock.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        binding.homeDate.typeface = theme.typeface ?: Typeface.DEFAULT

        DockThemeStyler.applyTheme(binding.homeDockBar, theme)
        BlurHelper.applyGlassSurface(
            view = binding.dropZoneRemove,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = maxOf(theme.dockAlpha, 230).coerceIn(0, 255),
            shadowElevationDp = 12f,
            tier = GlassSurfaceTier.FLOATING
        )
        BlurHelper.applyGlassSurface(
            view = binding.dropZoneOptions,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = maxOf(theme.dockAlpha, 230).coerceIn(0, 255),
            shadowElevationDp = 12f,
            tier = GlassSurfaceTier.FLOATING
        )
        BlurHelper.applyGlassSurface(
            view = binding.btnHomeReorganize,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = theme.dockAlpha,
            shadowElevationDp = 5f,
            tier = GlassSurfaceTier.BASE
        )
        BlurHelper.applyGlassSurface(
            view = binding.btnHomeEmergencyUnsuspend,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = theme.dockAlpha,
            shadowElevationDp = 5f,
            tier = GlassSurfaceTier.BASE
        )
        BlurHelper.applyGlassSurface(
            view = binding.btnHomeSettings,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = theme.dockAlpha,
            shadowElevationDp = 5f,
            tier = GlassSurfaceTier.BASE
        )
        BlurHelper.applyGlassSurface(
            view = binding.safeModeBanner,
            theme = theme,
            cornerRadiusDp = theme.folderCornerRadiusDp.coerceAtMost(24f),
            alpha = maxOf(theme.dockAlpha, 230).coerceIn(0, 255),
            shadowElevationDp = 10f,
            tier = GlassSurfaceTier.FLOATING
        )
        BlurHelper.applyGlassSurface(
            view = binding.tvHomeEmpty,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = maxOf(theme.dockAlpha, 215).coerceIn(0, 255),
            shadowElevationDp = 6f,
            tier = GlassSurfaceTier.BASE
        )
        BlurHelper.applyGlassSurface(
            view = binding.launchingProgressPill,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = 238,
            shadowElevationDp = 12f,
            tier = GlassSurfaceTier.FLOATING
        )

        val primaryTint = ColorStateList.valueOf(theme.textColor)
        binding.btnHomeReorganize.imageTintList = primaryTint
        binding.btnHomeEmergencyUnsuspend.imageTintList = primaryTint
        binding.btnHomeSettings.imageTintList = primaryTint
        binding.ivDropRemove.imageTintList = primaryTint
        binding.ivDropOptions.imageTintList = primaryTint

        binding.tvDropRemove.setTextColor(theme.textColor)
        binding.tvDropRemove.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        binding.tvDropOptions.setTextColor(theme.textColor)
        binding.tvDropOptions.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD

        binding.tvExecutorBadge.setTextColor(theme.accentColor)
        binding.tvExecutorBadge.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD

        binding.tvHomeEmpty.setTextColor(theme.textColor)
        binding.tvHomeEmpty.typeface = theme.typeface ?: Typeface.DEFAULT
        binding.tvLaunchingProgressLabel.setTextColor(theme.textColor)
        binding.tvLaunchingProgressLabel.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD

        binding.pageIndicator.setColors(theme.accentColor, theme.textColor)
        noteEditorOverlayController.updateTheme(theme)
    }

    private fun renderThemeBackground(
        bitmap: Bitmap?,
        scaleTypeKey: String,
        focusX: Float = 0.5f,
        focusY: Float = 0.5f
    ) {
        FocalCropHelper.applyBackground(
            imageView = binding.ivThemeBackground,
            bitmap = bitmap,
            scaleTypeKey = scaleTypeKey,
            focusX = focusX,
            focusY = focusY
        )
    }

    private fun beginInteractiveDrawerDrag() {
        isInteractiveDraggingDrawer = true
        binding.overlayContainer.animate().cancel()
        binding.overlayScrim.animate().cancel()

        val fm = supportFragmentManager
        val existingDrawer = fm.findFragmentByTag("drawer") as? AppDrawerFragment
        val existingSettings = fm.findFragmentByTag("settings")

        val containerHeight = binding.mainRoot.height.takeIf { it > 0 }?.toFloat()
            ?: resources.displayMetrics.heightPixels.toFloat()

        binding.overlayContainer.visibility = View.VISIBLE
        binding.overlayContainer.translationY = containerHeight
        binding.overlayScrim.alpha = 0f
        applyOverlayVisualBlur(overlayVisible = true, screen = OverlayScreen.DRAWER)

        val tx = fm.beginTransaction()
        if (existingSettings != null) {
            tx.remove(existingSettings)
        }
        if (existingDrawer == null) {
            tx.add(
                R.id.overlayContainer,
                AppDrawerFragment.newInstance(focusSearch = false),
                "drawer"
            )
        } else {
            if (existingDrawer.isHidden) {
                tx.show(existingDrawer)
            }
            existingDrawer.onDrawerShown(focusSearch = false)
        }
        tx.commitNowAllowingStateLoss()
    }

    private fun updateInteractiveDrawerDrag(progress: Float) {
        if (!isInteractiveDraggingDrawer) return
        val clamped = progress.coerceIn(0f, 1f)
        val containerHeight = binding.mainRoot.height.takeIf { it > 0 }?.toFloat()
            ?: resources.displayMetrics.heightPixels.toFloat()

        binding.overlayContainer.translationY = containerHeight * (1f - clamped)
        binding.overlayScrim.alpha = clamped

        if (currentTheme.performanceProfile != PerformanceProfile.LIGHT) {
            val scale = 1f - clamped * 0.03f
            binding.homeContent.scaleX = scale
            binding.homeContent.scaleY = scale
            binding.homeContent.alpha = 1f - clamped * 0.08f
        }
        NoOpVisualEffectsHook.onDrawerPullProgress(clamped, currentTheme.performanceProfile)
    }

    private fun finishInteractiveDrawerDrag(shouldOpen: Boolean) {
        if (!isInteractiveDraggingDrawer) return
        val containerHeight = binding.mainRoot.height.takeIf { it > 0 }?.toFloat()
            ?: resources.displayMetrics.heightPixels.toFloat()
        val durationMs = currentTheme.drawerDurationMs.coerceAtLeast(60L)

        if (shouldOpen) {
            renderedOverlay = OverlayScreen.DRAWER
            viewModel.openDrawer(focusSearch = false)
            MotionHelper.setDesktopReceded(binding.homeContent, receded = true, theme = currentTheme)
            binding.overlayContainer.animate()
                .translationY(0f)
                .setDuration(durationMs)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    isInteractiveDraggingDrawer = false
                    binding.overlayContainer.translationY = 0f
                    binding.overlayScrim.alpha = 1f
                }
                .start()
            binding.overlayScrim.animate()
                .alpha(1f)
                .setDuration(durationMs)
                .start()
        } else {
            MotionHelper.setDesktopReceded(binding.homeContent, receded = false, theme = currentTheme)
            binding.overlayContainer.animate()
                .translationY(containerHeight)
                .setDuration(durationMs)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    isInteractiveDraggingDrawer = false
                    resetInteractiveHomeTransforms()
                    binding.overlayContainer.translationY = 0f
                    val existingDrawer = supportFragmentManager.findFragmentByTag("drawer") as? AppDrawerFragment
                    if (existingDrawer != null && !existingDrawer.isHidden) {
                        existingDrawer.onDrawerHidden()
                        supportFragmentManager.beginTransaction()
                            .hide(existingDrawer)
                            .commitAllowingStateLoss()
                    }
                    binding.overlayContainer.visibility = View.GONE
                    applyOverlayVisualBlur(overlayVisible = false, screen = OverlayScreen.NONE)
                }
                .start()
            binding.overlayScrim.animate()
                .alpha(0f)
                .setDuration(durationMs)
                .start()
        }
    }

    private fun resetInteractiveHomeTransforms() {
        binding.homeContent.animate().cancel()
        binding.homeContent.scaleX = 1f
        binding.homeContent.scaleY = 1f
        binding.homeContent.alpha = 1f
        binding.overlayScrim.alpha = 1f
        binding.overlayContainer.translationY = 0f
    }

    private fun handleActionEvent(event: LauncherActionEvent) {
        when (event) {
            is LauncherActionEvent.LaunchApp -> {
                val sourceView = event.viewRef.get() ?: binding.mainRoot
                actionsController.launchApp(event.entry, sourceView, event.hapticsEnabled)
            }
            is LauncherActionEvent.ShowAppContextMenu -> {
                val sourceView = event.viewRef.get() ?: binding.mainRoot
                actionsController.showContextMenu(event.entry, sourceView, event.hapticsEnabled)
            }
            is LauncherActionEvent.TriggerReorganize -> {
                actionsController.triggerReorganizeWithPreview()
            }
            is LauncherActionEvent.TriggerEmergencyUnsuspendAll -> {
                actionsController.triggerEmergencyUnsuspendAll()
            }
            is LauncherActionEvent.ShowChangeModeDialog -> {
                actionsController.showChangeModeDialog(event.entry)
            }
            is LauncherActionEvent.ShowImportDisabledAppsDialog -> {
                actionsController.showImportDisabledAppsDialog(
                    candidates = event.candidates,
                    title = event.title
                )
            }
        }
    }

    private fun renderOverlay(state: OverlayState) {
        val visible = state.screen != OverlayScreen.NONE
        applyOverlayVisualBlur(visible, state.screen)
        MotionHelper.setDesktopReceded(binding.homeContent, receded = visible, theme = currentTheme)

        if (state.screen == renderedOverlay) {
            return
        }
        renderedOverlay = state.screen
        binding.overlayScrim.alpha = 1f
        binding.overlayContainer.translationY = 0f

        val fm = supportFragmentManager
        val existingDrawer = fm.findFragmentByTag("drawer") as? AppDrawerFragment
        val existingSettings = fm.findFragmentByTag("settings")

        val useFastAnimations = currentTheme.performanceProfile == PerformanceProfile.LIGHT

        when (state.screen) {
            OverlayScreen.NONE -> {
                if (existingDrawer != null || existingSettings != null) {
                    val tx = fm.beginTransaction()
                    if (!useFastAnimations) {
                        tx.setCustomAnimations(0, R.anim.frost_slide_down_out)
                    }
                    if (existingDrawer != null && !existingDrawer.isHidden) {
                        existingDrawer.onDrawerHidden()
                        tx.hide(existingDrawer)
                    }
                    if (existingSettings != null) {
                        tx.remove(existingSettings)
                    }
                    tx.commitAllowingStateLoss()
                }
                binding.overlayContainer.visibility = View.GONE
                refreshExecutorBadge()
                updateSafeModeBanner()
            }
            OverlayScreen.DRAWER -> {
                binding.overlayContainer.visibility = View.VISIBLE
                val tx = fm.beginTransaction()
                if (!useFastAnimations) {
                    tx.setCustomAnimations(R.anim.frost_slide_up_in, R.anim.frost_fade_out)
                }
                if (existingSettings != null) {
                    tx.remove(existingSettings)
                }
                if (existingDrawer == null) {
                    tx.add(
                        R.id.overlayContainer,
                        AppDrawerFragment.newInstance(state.focusSearch),
                        "drawer"
                    )
                } else {
                    if (existingDrawer.isHidden) {
                        tx.show(existingDrawer)
                    }
                    existingDrawer.onDrawerShown(state.focusSearch)
                }
                tx.commitAllowingStateLoss()
            }
            OverlayScreen.SETTINGS -> {
                binding.overlayContainer.visibility = View.VISIBLE
                val tx = fm.beginTransaction()
                if (!useFastAnimations) {
                    tx.setCustomAnimations(R.anim.frost_slide_up_in, R.anim.frost_fade_out)
                }
                if (existingDrawer != null && !existingDrawer.isHidden) {
                    existingDrawer.onDrawerHidden()
                    tx.hide(existingDrawer)
                }
                if (existingSettings == null) {
                    tx.add(
                        R.id.overlayContainer,
                        SettingsFragment(),
                        "settings"
                    )
                } else if (existingSettings.isHidden) {
                    tx.show(existingSettings)
                }
                tx.commitAllowingStateLoss()
            }
        }
    }

    private fun applyOverlayVisualBlur(overlayVisible: Boolean, screen: OverlayScreen = renderedOverlay) {
        val alpha = when (screen) {
            OverlayScreen.SETTINGS -> currentTheme.settingsAlpha
            OverlayScreen.DRAWER, OverlayScreen.NONE -> currentTheme.drawerAlpha
        }
        BlurHelper.applySingleWindowOverlayBlur(
            window = window,
            homeContentView = binding.homeContent,
            overlayScrimView = binding.overlayScrim,
            overlayVisible = overlayVisible,
            theme = currentTheme,
            overlayAlpha = alpha
        )
    }

    private fun updateSafeModeBanner() {
        val active = CrashReporter.isSafeModeActive
        binding.safeModeBanner.visibility = if (active) View.VISIBLE else View.GONE
        if (active) {
            binding.tvSafeModeBanner.text =
                "Modo seguro activo (${CrashReporter.recentCrashCountInWindow} fallos en <1 min): sin precarga de iconos ni servicios opcionales. Toca para ver reportes."
        }
    }

    private fun checkPreviousLaunchErrorNotice() {
        val notice = CrashReporter.consumeUnseenPreviousError(this) ?: return
        binding.mainRoot.post {
            if (!isFinishing && !isDestroyed) {
                CrashReportUiHelper.showPreviousErrorNoticeDialog(this, notice)
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
