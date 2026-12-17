package com.example.ui

import android.app.Application
import android.view.View
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.RecyclerView
import com.example.FrostLauncherApp
import com.example.classifier.AppClassifier
import com.example.classifier.LayeredAppClassifier
import com.example.crash.CrashReporter
import com.example.data.db.AppEntryEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FolderEntity
import com.example.data.db.toAppEntry
import com.example.data.prefs.FrostPreferences
import com.example.data.prefs.PrivateSpaceGesture
import com.example.data.prefs.UnlockTimeoutOption
import com.example.monitor.DetectedDisabledApp
import com.example.ui.common.FolderWithApps
import com.example.ui.home.DesktopGridSnapshot
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopWidgetConfig
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DragPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

enum class OverlayScreen {
    NONE,
    DRAWER,
    SETTINGS,
    OPTIMIZATION_CENTER,
    PRIVATE_SPACE
}

data class OverlayState(
    val screen: OverlayScreen = OverlayScreen.NONE,
    val focusSearch: Boolean = false,
    val returnToSettings: Boolean = false
)

sealed interface LauncherActionEvent {
    data class LaunchApp(
        val entry: AppEntryEntity,
        val viewRef: WeakReference<View>,
        val hapticsEnabled: Boolean
    ) : LauncherActionEvent

    data class ShowAppContextMenu(
        val entry: AppEntryEntity,
        val viewRef: WeakReference<View>,
        val hapticsEnabled: Boolean
    ) : LauncherActionEvent

    data object TriggerReorganize : LauncherActionEvent
    data object TriggerEmergencyUnsuspendAll : LauncherActionEvent
    data class ShowChangeModeDialog(val entry: AppEntryEntity) : LauncherActionEvent
    data class ShowImportDisabledAppsDialog(
        val candidates: List<DetectedDisabledApp>,
        val title: String
    ) : LauncherActionEvent
    data class RequestOpenPrivateSpace(val fromSettings: Boolean) : LauncherActionEvent
    data object RequestManageLockedFolders : LauncherActionEvent
    data object RequestOpenControlPanelSheet : LauncherActionEvent
}

/**
 * ViewModel único compartido entre la pantalla principal, carpetas, el cajón de apps y ajustes
 * dentro de la única ventana de MainActivity. Expone la unión de apps visibles y congeladas,
 * el estado reactivo de la cuadrícula del escritorio y las acciones UI desacopladas.
 */
class LauncherViewModel(application: Application) : AndroidViewModel(application) {

    private val app: FrostLauncherApp = getApplication()

    val iconCache: com.example.cache.AppIconCache get() = app.iconCache
    val themeManager: com.example.theme.ThemeManager get() = app.themeManager
    val resolvedTheme = app.themeManager.resolvedTheme
    val installedThemes = app.themeManager.installedThemes
    val activeBackgroundBitmap = app.themeManager.activeBackgroundBitmap
    val themeMessages = app.themeManager.themeMessages

    val sharedAppGridViewPool: RecyclerView.RecycledViewPool =
        RecyclerView.RecycledViewPool().apply {
            setMaxRecycledViews(0, 48)
        }

    val apps: StateFlow<List<AppEntryEntity>> = app.launcherRepository.allApps
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val preferences: StateFlow<FrostPreferences> = app.preferencesRepository.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = FrostPreferences()
        )

    val hiddenPackages: StateFlow<Set<String>> = app.launcherRepository.hiddenPackages
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptySet()
        )

    /** Apps visibles en cajón, buscador, barra de apps y diálogos (excluye apps ocultas). */
    val visibleApps: StateFlow<List<AppEntryEntity>> = combine(apps, hiddenPackages) { all, hidden ->
        if (hidden.isEmpty()) all else all.filterNot { it.packageName in hidden }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    /** Apps ocultas en el Espacio privado (conservan estado congelado/descongelado). */
    val hiddenApps: StateFlow<List<AppEntryEntity>> = combine(apps, hiddenPackages) { all, hidden ->
        if (hidden.isEmpty()) emptyList() else all.filter { it.packageName in hidden }.sortedBy { it.label.lowercase() }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val foldersWithApps: StateFlow<List<FolderWithApps>> = combine(
        app.launcherRepository.folders,
        visibleApps
    ) { folders, appList ->
        val grouped = appList.filter { it.folderId.isNotBlank() }.groupBy { it.folderId }
        folders.mapNotNull { folder ->
            if (folder.id.isBlank()) return@mapNotNull null
            val items = grouped[folder.id].orEmpty()
            if (items.isEmpty()) null else FolderWithApps(folder, items)
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val desktopGrid: StateFlow<DesktopGridSnapshot> = combine(
        app.launcherRepository.desktopItems,
        visibleApps,
        app.launcherRepository.folders,
        preferences
    ) { desktopItemsList, appList, folderList, prefs ->
        buildDesktopGridSnapshot(desktopItemsList, appList, folderList, prefs)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DesktopGridSnapshot()
    )

    private val _openFolderId = MutableStateFlow<String?>(null)
    val openFolder: StateFlow<FolderWithApps?> = combine(
        _openFolderId,
        foldersWithApps
    ) { folderId, list ->
        if (folderId.isNullOrBlank()) null else list.firstOrNull { it.folder.id == folderId }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = null
    )

    val suspendListApps: StateFlow<List<AppEntryEntity>> = combine(
        app.launcherRepository.suspendListApps,
        app.launcherRepository.frozenApps
    ) { visibleList, frozenList ->
        val map = LinkedHashMap<String, AppEntryEntity>(visibleList.size + frozenList.size)
        visibleList.forEach { map[it.packageName] = it }
        frozenList.forEach { f ->
            val existing = map[f.packageName]
            map[f.packageName] = if (existing != null) {
                existing.copy(
                    inSuspendList = true,
                    isSuspended = existing.isSuspended || f.isCurrentlyFrozen,
                    freezeModeOverride = f.freezeMode,
                    suspendModeOverride = f.reFreezeRule,
                    customDelaySeconds = f.customDelaySeconds,
                    keepAliveException = f.keepAliveException
                )
            } else {
                f.toAppEntry()
            }
        }
        map.values.sortedBy { it.label.lowercase() }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val launchingLabel: StateFlow<String?> = app.suspensionManager.launchingLabel

    val recoveryDisabledApps: StateFlow<List<DetectedDisabledApp>> =
        app.appPackageMonitor.recoveryDisabledApps

    val smartDesktopSnapshot: StateFlow<com.example.smart.SmartDesktopSnapshot> =
        app.smartDesktopManager.snapshot

    val smartDesktopRevision: StateFlow<Long> =
        app.smartDesktopManager.revisionFlow

    val smartExcludedPackages: StateFlow<Set<String>> =
        app.launcherRepository.smartExcludedPackages
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = emptySet()
            )

    private val _overlayState = MutableStateFlow(OverlayState())
    val overlayState: StateFlow<OverlayState> = _overlayState.asStateFlow()

    private val _actionEvents = MutableSharedFlow<LauncherActionEvent>(extraBufferCapacity = 16)
    val actionEvents: SharedFlow<LauncherActionEvent> = _actionEvents.asSharedFlow()

    private val _folderCreatedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val folderCreatedEvents: SharedFlow<Unit> = _folderCreatedEvents.asSharedFlow()

    fun openDrawer(focusSearch: Boolean = false) {
        _openFolderId.value = null
        CrashReporter.recordAction(if (focusSearch) "Abrir cajón (búsqueda)" else "Abrir cajón")
        _overlayState.value = OverlayState(
            screen = OverlayScreen.DRAWER,
            focusSearch = focusSearch
        )
    }

    fun openSettings() {
        _openFolderId.value = null
        CrashReporter.recordAction("Abrir ajustes")
        _overlayState.value = OverlayState(
            screen = OverlayScreen.SETTINGS,
            focusSearch = false
        )
    }

    fun openOptimizationCenter(fromSettings: Boolean = false) {
        _openFolderId.value = null
        CrashReporter.recordAction("Abrir Centro de optimización (fromSettings=$fromSettings)")
        _overlayState.value = OverlayState(
            screen = OverlayScreen.OPTIMIZATION_CENTER,
            focusSearch = false,
            returnToSettings = fromSettings
        )
    }

    fun openPrivateSpace(fromSettings: Boolean = false) {
        _openFolderId.value = null
        CrashReporter.recordAction("Abrir Espacio privado (fromSettings=$fromSettings)")
        _overlayState.value = OverlayState(
            screen = OverlayScreen.PRIVATE_SPACE,
            focusSearch = false,
            returnToSettings = fromSettings
        )
    }

    fun closeOverlay() {
        val state = _overlayState.value
        val current = state.screen
        if (current != OverlayScreen.NONE) {
            CrashReporter.recordAction("Cerrar capa ($current)")
            _overlayState.value = if ((current == OverlayScreen.OPTIMIZATION_CENTER || current == OverlayScreen.PRIVATE_SPACE) && state.returnToSettings) {
                OverlayState(screen = OverlayScreen.SETTINGS, focusSearch = false, returnToSettings = false)
            } else {
                OverlayState(screen = OverlayScreen.NONE, focusSearch = false, returnToSettings = false)
            }
        }
    }

    fun closeAllOverlays() {
        if (_overlayState.value.screen != OverlayScreen.NONE) {
            CrashReporter.recordAction("Cerrar todas las capas")
            _overlayState.value = OverlayState(screen = OverlayScreen.NONE, focusSearch = false, returnToSettings = false)
        }
    }

    fun openFolder(folderId: String) {
        if (folderId.isBlank()) return
        CrashReporter.recordAction("Abrir carpeta: $folderId")
        _openFolderId.value = folderId
    }

    fun closeOpenFolder() {
        if (_openFolderId.value != null) {
            _openFolderId.value = null
        }
    }

    fun isAppOnDesktop(packageName: String): Boolean =
        desktopGrid.value.allTiles.any {
            it is DesktopTileModel.AppTile && it.app.packageName == packageName
        }

    fun placeAppOnDesktop(packageName: String, preferredPage: Int = 0) {
        CrashReporter.recordAction("Añadir al escritorio: $packageName")
        val prefs = preferences.value
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.placeAppOnDesktop(
                packageName = packageName,
                preferredPage = preferredPage,
                cols = prefs.desktopColumns,
                rows = prefs.desktopRows
            )
        }
    }

    fun removeAppFromDesktop(packageName: String) {
        CrashReporter.recordAction("Quitar del escritorio: $packageName")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.removeDesktopItem(
                DesktopItemEntity(
                    id = DesktopItemEntity.appId(packageName),
                    itemType = DesktopItemEntity.TYPE_APP,
                    packageName = packageName,
                    page = 0,
                    column = 0,
                    row = 0
                )
            )
        }
    }

    fun handleDesktopDrop(
        payload: DragPayload,
        targetPage: Int,
        targetCol: Int,
        targetRow: Int
    ) {
        val grid = desktopGrid.value
        val prefs = preferences.value
        if (targetPage < 0 || targetCol !in 0 until grid.columns || targetRow !in 0 until grid.rows) {
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            when (payload) {
                is DragPayload.DesktopTile -> {
                    val draggedTile = payload.tile
                    if (draggedTile is DesktopTileModel.AppTile) {
                        val occupant = grid.pages[targetPage].orEmpty().lastOrNull { tile ->
                            targetCol in tile.column until (tile.column + tile.spanX) &&
                                targetRow in tile.row until (tile.row + tile.spanY)
                        }
                        if (occupant == null) {
                            CrashReporter.recordAction("Mover en escritorio (${draggedTile.id}) -> P$targetPage($targetCol,$targetRow)")
                            app.launcherRepository.moveDesktopItem(
                                draggedTile.id,
                                targetPage,
                                targetCol,
                                targetRow,
                                grid.columns,
                                grid.rows,
                                allowOverlap = prefs.allowWidgetOverlap
                            )
                        } else if (occupant.id == draggedTile.id) {
                            return@launch
                        } else {
                            when (occupant) {
                                is DesktopTileModel.AppTile -> {
                                    val name = suggestCategoryFolderName(draggedTile.app, occupant.app)
                                    CrashReporter.recordAction("Crear carpeta '$name' con ${draggedTile.app.packageName} + ${occupant.app.packageName}")
                                    app.launcherRepository.mergeAppsIntoNewFolder(
                                        draggedPackage = draggedTile.app.packageName,
                                        targetItem = occupant.item,
                                        suggestedName = name,
                                        defaultSpanX = prefs.defaultFolderSpanX,
                                        defaultSpanY = prefs.defaultFolderSpanY,
                                        cols = grid.columns,
                                        rows = grid.rows
                                    )
                                    _folderCreatedEvents.tryEmit(Unit)
                                }
                                is DesktopTileModel.FolderTile -> {
                                    CrashReporter.recordAction("Meter ${draggedTile.app.packageName} en carpeta ${occupant.folder.name}")
                                    app.launcherRepository.dropAppOntoFolder(
                                        packageName = draggedTile.app.packageName,
                                        targetFolderId = occupant.folder.id
                                    )
                                }
                                is DesktopTileModel.WidgetTile -> {
                                    CrashReporter.recordAction("Desplazar app sobre widget (${draggedTile.id}) -> P$targetPage($targetCol,$targetRow)")
                                    app.launcherRepository.moveDesktopItem(
                                        draggedTile.id,
                                        targetPage,
                                        targetCol,
                                        targetRow,
                                        grid.columns,
                                        grid.rows,
                                        allowOverlap = prefs.allowWidgetOverlap
                                    )
                                }
                            }
                        }
                    } else if (draggedTile is DesktopTileModel.FolderTile) {
                        val sx = draggedTile.spanX.coerceIn(1, grid.columns)
                        val sy = draggedTile.spanY.coerceIn(1, grid.rows)
                        val anchorCol = targetCol.coerceIn(0, (grid.columns - sx).coerceAtLeast(0))
                        val anchorRow = targetRow.coerceIn(0, (grid.rows - sy).coerceAtLeast(0))
                        val colliding = grid.pages[targetPage].orEmpty().filter { other ->
                            other.id != draggedTile.id &&
                                anchorCol < other.column + other.spanX &&
                                anchorCol + sx > other.column &&
                                anchorRow < other.row + other.spanY &&
                                anchorRow + sy > other.row
                        }
                        if (colliding.size == 1 && colliding.first() is DesktopTileModel.FolderTile) {
                            val occupant = colliding.first() as DesktopTileModel.FolderTile
                            CrashReporter.recordAction("Fusionar carpeta ${draggedTile.folder.name} -> ${occupant.folder.name}")
                            app.launcherRepository.mergeFolders(
                                sourceFolderId = draggedTile.folder.id,
                                targetFolderId = occupant.folder.id
                            )
                        } else {
                            CrashReporter.recordAction("Mover carpeta (${draggedTile.id}) -> P$targetPage($anchorCol,$anchorRow)")
                            app.launcherRepository.moveDesktopItem(
                                draggedTile.id,
                                targetPage,
                                anchorCol,
                                anchorRow,
                                grid.columns,
                                grid.rows,
                                allowOverlap = prefs.allowWidgetOverlap
                            )
                        }
                    } else if (draggedTile is DesktopTileModel.WidgetTile) {
                        val (sx, sy) = draggedTile.widgetType.clampSpan(
                            draggedTile.spanX,
                            draggedTile.spanY,
                            grid.columns,
                            grid.rows
                        )
                        val anchorCol = targetCol.coerceIn(0, (grid.columns - sx).coerceAtLeast(0))
                        val anchorRow = targetRow.coerceIn(0, (grid.rows - sy).coerceAtLeast(0))
                        CrashReporter.recordAction("Mover widget (${draggedTile.id}) -> P$targetPage($anchorCol,$anchorRow)")
                        app.launcherRepository.moveDesktopItem(
                            draggedTile.id,
                            targetPage,
                            anchorCol,
                            anchorRow,
                            grid.columns,
                            grid.rows,
                            allowOverlap = prefs.allowWidgetOverlap
                        )
                    }
                }

                is DragPayload.FolderApp -> {
                    _openFolderId.value = null
                    val occupant = grid.pages[targetPage].orEmpty().lastOrNull { tile ->
                        targetCol in tile.column until (tile.column + tile.spanX) &&
                            targetRow in tile.row until (tile.row + tile.spanY)
                    }
                    when (occupant) {
                        null -> {
                            CrashReporter.recordAction("Sacar app ${payload.app.packageName} al escritorio P$targetPage($targetCol,$targetRow)")
                            app.launcherRepository.extractAppFromFolderToDesktop(
                                packageName = payload.app.packageName,
                                sourceFolderId = payload.sourceFolderId,
                                targetPage = targetPage,
                                targetCol = targetCol,
                                targetRow = targetRow
                            )
                        }
                        is DesktopTileModel.AppTile -> {
                            val name = suggestCategoryFolderName(payload.app, occupant.app)
                            CrashReporter.recordAction("Crear carpeta '$name' desde carpeta abierta")
                            app.launcherRepository.mergeAppsIntoNewFolder(
                                draggedPackage = payload.app.packageName,
                                targetItem = occupant.item,
                                suggestedName = name,
                                sourceFolderId = payload.sourceFolderId,
                                defaultSpanX = prefs.defaultFolderSpanX,
                                defaultSpanY = prefs.defaultFolderSpanY,
                                cols = grid.columns,
                                rows = grid.rows
                            )
                            _folderCreatedEvents.tryEmit(Unit)
                        }
                        is DesktopTileModel.FolderTile -> {
                            if (occupant.folder.id != payload.sourceFolderId) {
                                CrashReporter.recordAction("Mover ${payload.app.packageName} a carpeta ${occupant.folder.name}")
                                app.launcherRepository.dropAppOntoFolder(
                                    packageName = payload.app.packageName,
                                    targetFolderId = occupant.folder.id,
                                    sourceFolderId = payload.sourceFolderId
                                )
                            }
                        }
                        is DesktopTileModel.WidgetTile -> {
                            if (prefs.allowWidgetOverlap) {
                                CrashReporter.recordAction("Sacar app ${payload.app.packageName} sobre widget P$targetPage($targetCol,$targetRow)")
                                app.launcherRepository.extractAppFromFolderToDesktop(
                                    packageName = payload.app.packageName,
                                    sourceFolderId = payload.sourceFolderId,
                                    targetPage = targetPage,
                                    targetCol = targetCol,
                                    targetRow = targetRow
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun handleRemoveFromDesktopDrop(payload: DragPayload) {
        viewModelScope.launch(Dispatchers.IO) {
            when (payload) {
                is DragPayload.DesktopTile -> {
                    CrashReporter.recordAction("Quitar del escritorio: ${payload.tile.id}")
                    if (payload.tile is DesktopTileModel.FolderTile && _openFolderId.value == payload.tile.folder.id) {
                        _openFolderId.value = null
                    }
                    app.launcherRepository.removeDesktopItem(payload.tile.item)
                }
                is DragPayload.FolderApp -> {
                    _openFolderId.value = null
                    CrashReporter.recordAction("Quitar de carpeta/escritorio: ${payload.app.packageName}")
                    app.launcherRepository.removeAppFromFolder(payload.app.packageName, payload.sourceFolderId)
                }
            }
        }
    }

    fun renameFolder(folderId: String, newName: String) {
        val trimmed = newName.trim()
        if (folderId.isBlank() || trimmed.isEmpty()) return
        CrashReporter.recordAction("Renombrar carpeta $folderId -> $trimmed")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.renameFolder(folderId, trimmed)
        }
    }

    fun updateFolderWindowSize(folderId: String, widthDp: Int, heightDp: Int, preset: Int) {
        if (folderId.isBlank()) return
        CrashReporter.recordAction("Redimensionar carpeta $folderId -> ${widthDp}x${heightDp}dp (preset=$preset)")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateFolderWindowSize(folderId, widthDp, heightDp, preset)
        }
    }

    fun updateFolderSortMode(folderId: String, sortMode: Int) {
        if (folderId.isBlank()) return
        CrashReporter.recordAction("Orden de carpeta $folderId -> $sortMode")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateFolderSortMode(folderId, sortMode)
        }
    }

    fun reorderAppsInFolder(folderId: String, orderedPackages: List<String>) {
        if (folderId.isBlank() || orderedPackages.isEmpty()) return
        CrashReporter.recordAction("Reordenar apps en carpeta $folderId (${orderedPackages.size})")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.reorderAppsInFolder(folderId, orderedPackages)
        }
    }

    fun setFolderMinimizedSpan(folderId: String, overrideSpanX: Int, overrideSpanY: Int) {
        if (folderId.isBlank()) return
        val prefs = preferences.value
        CrashReporter.recordAction("Tamaño minimizado carpeta $folderId -> ${overrideSpanX}x${overrideSpanY}")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.setFolderMinimizedSpan(
                folderId = folderId,
                overrideSpanX = overrideSpanX,
                overrideSpanY = overrideSpanY,
                globalSpanX = prefs.defaultFolderSpanX,
                globalSpanY = prefs.defaultFolderSpanY,
                cols = prefs.desktopColumns,
                rows = prefs.desktopRows,
                allowOverlap = prefs.allowWidgetOverlap
            )
        }
    }

    fun setFolderTitleScale(folderId: String, scale: Float) {
        if (folderId.isBlank()) return
        CrashReporter.recordAction("Escala de título carpeta $folderId -> $scale")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateFolderTitleScale(folderId, scale)
        }
    }

    fun updateDefaultFolderSpan(spanX: Int, spanY: Int) {
        val prefs = preferences.value
        val cols = prefs.desktopColumns.coerceIn(3, 6)
        val rows = prefs.desktopRows.coerceIn(4, 8)
        CrashReporter.recordAction("Tamaño global carpetas minimizadas -> ${spanX}x${spanY}")
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setDefaultFolderSpan(spanX, spanY)
            app.launcherRepository.applyGlobalDefaultFolderSpan(
                globalSpanX = spanX,
                globalSpanY = spanY,
                cols = cols,
                rows = rows,
                allowOverlap = prefs.allowWidgetOverlap
            )
        }
    }

    fun updateFolderTitleTextScale(scale: Float) {
        CrashReporter.recordAction("Escala global títulos de carpeta -> $scale")
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setFolderTitleTextScale(scale)
        }
    }

    fun setFolderMembership(folderId: String, selectedPackages: Set<String>) {
        CrashReporter.recordAction("Actualizar iconos de carpeta $folderId (${selectedPackages.size})")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.setFolderMembership(folderId, selectedPackages)
        }
    }

    fun removeFolderFromDesktop(folderId: String) {
        val tile = desktopGrid.value.allTiles.firstOrNull {
            it is DesktopTileModel.FolderTile && it.folder.id == folderId
        } ?: return
        if (_openFolderId.value == folderId) {
            _openFolderId.value = null
        }
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.removeDesktopItem(tile.item)
        }
    }

    fun addDesktopWidget(
        widgetType: DesktopWidgetType,
        preferredPage: Int = 0,
        preferredCol: Int? = null,
        preferredRow: Int? = null,
        overrideSpanX: Int? = null,
        overrideSpanY: Int? = null
    ) {
        val prefs = preferences.value
        val safeCols = prefs.desktopColumns.coerceIn(3, 6)
        val safeRows = prefs.desktopRows.coerceIn(4, 8)
        CrashReporter.recordAction("Añadir widget ${widgetType.key} en P$preferredPage")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.addDesktopWidget(
                widgetType = widgetType,
                preferredPage = preferredPage,
                preferredCol = preferredCol,
                preferredRow = preferredRow,
                cols = safeCols,
                rows = safeRows,
                overrideSpanX = overrideSpanX,
                overrideSpanY = overrideSpanY,
                allowOverlap = prefs.allowWidgetOverlap
            )
        }
    }

    fun resizeDesktopWidget(widgetId: String, newSpanX: Int, newSpanY: Int) {
        if (widgetId.isBlank()) return
        val prefs = preferences.value
        val safeCols = prefs.desktopColumns.coerceIn(3, 6)
        val safeRows = prefs.desktopRows.coerceIn(4, 8)
        CrashReporter.recordAction("Redimensionar widget $widgetId -> ${newSpanX}x${newSpanY}")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.resizeDesktopWidget(
                itemId = widgetId,
                newSpanX = newSpanX,
                newSpanY = newSpanY,
                cols = safeCols,
                rows = safeRows,
                allowOverlap = prefs.allowWidgetOverlap
            )
        }
    }

    fun updateWidgetClockPhrase(widgetId: String, phrase: String) {
        if (widgetId.isBlank()) return
        CrashReporter.recordAction("Editar frase de reloj $widgetId")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateDesktopWidgetConfig(
                widgetId,
                DesktopWidgetConfig.encodeClockPhrase(phrase)
            )
        }
    }

    fun updateWidgetNotesMarkdown(widgetId: String, markdown: String) {
        if (widgetId.isBlank()) return
        CrashReporter.recordAction("Guardar nota Markdown $widgetId (${markdown.length} chars)")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateDesktopWidgetConfig(
                widgetId,
                DesktopWidgetConfig.encodeNotesMarkdown(markdown)
            )
        }
    }

    fun updateWidgetAppBarPackages(widgetId: String, packages: List<String>) {
        if (widgetId.isBlank()) return
        val clean = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(DesktopWidgetConfig.MAX_APP_BAR_APPS)
        CrashReporter.recordAction("Actualizar Barra de apps $widgetId (${clean.size} apps)")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateDesktopWidgetConfig(
                widgetId,
                DesktopWidgetConfig.encodeAppBarPackages(clean)
            )
        }
    }

    fun updateSmartWidgetConfig(widgetId: String, appCount: Int, periodDays: Int) {
        if (widgetId.isBlank()) return
        val safeCount = appCount.coerceIn(
            DesktopWidgetConfig.MIN_SMART_APP_COUNT,
            DesktopWidgetConfig.MAX_SMART_APP_COUNT
        )
        val safePeriod = if (periodDays >= DesktopWidgetConfig.MOST_USED_PERIOD_30_DAYS) {
            DesktopWidgetConfig.MOST_USED_PERIOD_30_DAYS
        } else {
            DesktopWidgetConfig.DEFAULT_MOST_USED_PERIOD_DAYS
        }
        CrashReporter.recordAction("Configurar widget inteligente $widgetId (count=$safeCount, period=$safePeriod)")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateDesktopWidgetConfig(
                widgetId,
                DesktopWidgetConfig.encodeSmartWidgetConfig(safeCount, safePeriod)
            )
        }
    }

    fun updatePrivateSpaceWidgetConfig(widgetId: String, label: String, showCount: Boolean) {
        if (widgetId.isBlank()) return
        CrashReporter.recordAction("Configurar widget Espacio privado $widgetId (showCount=$showCount)")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateDesktopWidgetConfig(
                widgetId,
                DesktopWidgetConfig.encodePrivateSpaceConfig(label, showCount)
            )
        }
    }

    fun updateControlPanelWidgetConfig(widgetId: String, showMediaCard: Boolean) {
        if (widgetId.isBlank()) return
        CrashReporter.recordAction("Configurar widget Panel de control $widgetId (media=$showMediaCard)")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.updateDesktopWidgetConfig(
                widgetId,
                DesktopWidgetConfig.encodeControlPanelConfig(showMediaCard)
            )
        }
    }

    fun setControlPanelGesture(gesture: com.example.data.prefs.ControlPanelGesture) {
        CrashReporter.recordAction("Gesto Panel de control -> ${gesture.key}")
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setControlPanelGesture(gesture)
        }
    }

    fun requestOpenControlPanelSheet() {
        _overlayState.value = OverlayState(OverlayScreen.NONE)
        _actionEvents.tryEmit(LauncherActionEvent.RequestOpenControlPanelSheet)
    }

    fun setSmartDesktopEnabled(enabled: Boolean) {
        CrashReporter.recordAction("Escritorio inteligente -> $enabled")
        viewModelScope.launch(Dispatchers.IO) {
            app.smartDesktopManager.setEnabled(enabled)
        }
    }

    fun clearSmartDesktopHistory(onComplete: (() -> Unit)? = null) {
        CrashReporter.recordAction("Borrar historial de Escritorio inteligente")
        viewModelScope.launch(Dispatchers.IO) {
            app.smartDesktopManager.clearHistory()
            if (onComplete != null) {
                launch(Dispatchers.Main) { onComplete() }
            }
        }
    }

    fun setSmartExcludedPackages(packages: Set<String>) {
        CrashReporter.recordAction("Actualizar apps excluidas de Escritorio inteligente (${packages.size})")
        viewModelScope.launch(Dispatchers.IO) {
            app.smartDesktopManager.setExcludedPackages(packages)
        }
    }

    // ==================== PRIVACIDAD v4c ====================

    fun isAppHidden(packageName: String): Boolean = packageName in hiddenPackages.value

    fun hideApp(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty() || clean == app.packageName) return
        CrashReporter.recordAction("Ocultar app en Espacio privado: $clean")
        viewModelScope.launch(Dispatchers.IO) {
            app.smartDesktopManager.purgeHiddenPackage(clean)
        }
    }

    fun hideApps(packages: Set<String>) {
        val clean = packages.map { it.trim() }.filter { it.isNotEmpty() && it != app.packageName }
        if (clean.isEmpty()) return
        CrashReporter.recordAction("Ocultar ${clean.size} apps en Espacio privado")
        viewModelScope.launch(Dispatchers.IO) {
            for (pkg in clean) {
                app.smartDesktopManager.purgeHiddenPackage(pkg)
            }
        }
    }

    fun unhideApp(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        CrashReporter.recordAction("Mostrar app (sacar de Espacio privado): $clean")
        viewModelScope.launch(Dispatchers.IO) {
            app.smartDesktopManager.onPackageUnhidden(clean)
        }
    }

    fun setFolderLocked(folderId: String, locked: Boolean) {
        if (folderId.isBlank()) return
        CrashReporter.recordAction("Carpeta $folderId candado -> $locked")
        if (locked) {
            app.privacyManager.lockFolder(folderId)
            if (_openFolderId.value == folderId) {
                _openFolderId.value = null
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.setFolderLocked(folderId, locked)
        }
    }

    fun setUnlockTimeoutOption(option: UnlockTimeoutOption) {
        CrashReporter.recordAction("Tiempo de desbloqueo -> ${option.key}")
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setUnlockTimeoutOption(option)
        }
    }

    fun setPrivateSpaceGesture(gesture: PrivateSpaceGesture) {
        CrashReporter.recordAction("Gesto Espacio privado -> ${gesture.key}")
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setPrivateSpaceGesture(gesture)
        }
    }

    fun setHideAppLabelsEnabled(enabled: Boolean) {
        CrashReporter.recordAction("Ocultar nombres -> $enabled")
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setHideAppLabelsEnabled(enabled)
        }
    }

    fun setHideLabelsScope(desktop: Boolean, drawer: Boolean, folders: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setHideLabelsScope(desktop, drawer, folders)
        }
    }

    fun setQuickPrivacyMode(active: Boolean) {
        CrashReporter.recordAction("Modo privacidad rápido -> $active")
        if (active) {
            app.privacyManager.lockAllNow()
        }
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setQuickPrivacyMode(active)
        }
    }

    fun toggleQuickPrivacyMode(): Boolean {
        val next = !preferences.value.quickPrivacyMode
        setQuickPrivacyMode(next)
        return next
    }

    fun requestOpenPrivateSpace(fromSettings: Boolean = false) {
        _actionEvents.tryEmit(LauncherActionEvent.RequestOpenPrivateSpace(fromSettings))
    }

    fun requestManageLockedFolders() {
        _actionEvents.tryEmit(LauncherActionEvent.RequestManageLockedFolders)
    }

    fun bringDesktopItemToFront(itemId: String) {
        if (itemId.isBlank()) return
        CrashReporter.recordAction("Traer al frente: $itemId")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.bringDesktopItemToFront(itemId)
        }
    }

    fun sendDesktopItemToBack(itemId: String) {
        if (itemId.isBlank()) return
        CrashReporter.recordAction("Enviar atrás: $itemId")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.sendDesktopItemToBack(itemId)
        }
    }

    suspend fun hasOverlappingDesktopItems(): Boolean =
        app.launcherRepository.hasOverlappingDesktopItems()

    fun disableWidgetOverlapAndResolve() {
        val prefs = preferences.value
        val safeCols = prefs.desktopColumns.coerceIn(3, 6)
        val safeRows = prefs.desktopRows.coerceIn(4, 8)
        CrashReporter.recordAction("Desactivar superposición de widgets y resolver colisiones")
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setAllowWidgetOverlap(false)
            app.launcherRepository.resolveOverlappingDesktopItems(safeCols, safeRows)
        }
    }

    fun removeDesktopWidget(tile: DesktopTileModel.WidgetTile) {
        CrashReporter.recordAction("Quitar widget ${tile.id}")
        viewModelScope.launch(Dispatchers.IO) {
            app.launcherRepository.removeDesktopItem(tile.item)
        }
    }

    fun updateDesktopGridSize(columns: Int, rows: Int) {
        val prefs = preferences.value
        val safeCols = columns.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        CrashReporter.recordAction("Ajustar cuadrícula a ${safeCols}x${safeRows}")
        viewModelScope.launch(Dispatchers.IO) {
            app.preferencesRepository.setDesktopGridSize(safeCols, safeRows)
            app.launcherRepository.relocateOutOfBoundsDesktopItems(
                cols = safeCols,
                rows = safeRows,
                allowOverlap = prefs.allowWidgetOverlap
            )
        }
    }

    private fun suggestCategoryFolderName(first: AppEntryEntity, second: AppEntryEntity): String {
        val resFirst = app.classifier.classify(
            AppClassifier.AppMetadata(first.packageName, first.label, first.category),
            emptyMap()
        )
        val resSecond = app.classifier.classify(
            AppClassifier.AppMetadata(second.packageName, second.label, second.category),
            emptyMap()
        )
        return when {
            resFirst.folderId != LayeredAppClassifier.FOLDER_OTHER_ID &&
                resFirst.folderId == resSecond.folderId -> resFirst.folderName
            resSecond.folderId != LayeredAppClassifier.FOLDER_OTHER_ID -> resSecond.folderName
            resFirst.folderId != LayeredAppClassifier.FOLDER_OTHER_ID -> resFirst.folderName
            else -> "Carpeta"
        }
    }

    private fun sortFolderApps(apps: List<AppEntryEntity>, sortMode: Int): List<AppEntryEntity> {
        return when (sortMode) {
            FolderEntity.SORT_ALPHABETICAL -> apps.sortedBy { it.label.lowercase() }
            FolderEntity.SORT_MOST_USED -> apps.sortedWith(
                compareByDescending<AppEntryEntity> { it.launchCount }
                    .thenByDescending { it.lastUsedTimestamp }
                    .thenBy { it.label.lowercase() }
            )
            else -> apps.sortedWith(
                compareBy<AppEntryEntity> { it.position }
                    .thenBy { it.label.lowercase() }
            )
        }
    }

    private fun buildDesktopGridSnapshot(
        desktopItemsList: List<DesktopItemEntity>,
        appList: List<AppEntryEntity>,
        folderList: List<FolderEntity>,
        prefs: FrostPreferences
    ): DesktopGridSnapshot {
        val cols = prefs.desktopColumns.coerceIn(3, 6)
        val rows = prefs.desktopRows.coerceIn(4, 8)
        val appsByPkg = appList.associateBy { it.packageName }
        val foldersById = folderList.associateBy { it.id }
        val appsByFolder = appList.filter { it.folderId.isNotBlank() }.groupBy { it.folderId }

        val validTiles = ArrayList<DesktopTileModel>(desktopItemsList.size)
        for (item in desktopItemsList) {
            when (item.itemType) {
                DesktopItemEntity.TYPE_APP -> {
                    val pkg = item.packageName ?: continue
                    val entry = appsByPkg[pkg] ?: continue
                    validTiles.add(DesktopTileModel.AppTile(item, entry))
                }
                DesktopItemEntity.TYPE_FOLDER -> {
                    val fid = item.folderId ?: continue
                    val folder = foldersById[fid] ?: continue
                    val rawMembers = appsByFolder[fid].orEmpty()
                    if (rawMembers.isEmpty()) continue
                    val members = sortFolderApps(rawMembers, folder.sortMode)
                    val sx = (if (folder.minimizedSpanX > 0) folder.minimizedSpanX else prefs.defaultFolderSpanX)
                        .coerceIn(1, minOf(2, cols))
                    val sy = (if (folder.minimizedSpanX == 1) 1 else if (folder.minimizedSpanY > 0) folder.minimizedSpanY else if (prefs.defaultFolderSpanX == 1) 1 else prefs.defaultFolderSpanY)
                        .coerceIn(1, minOf(2, rows))
                    val effectiveItem = if (item.spanX != sx || item.spanY != sy) {
                        item.copy(
                            column = item.column.coerceIn(0, (cols - sx).coerceAtLeast(0)),
                            row = item.row.coerceIn(0, (rows - sy).coerceAtLeast(0)),
                            spanX = sx,
                            spanY = sy
                        )
                    } else {
                        item
                    }
                    validTiles.add(DesktopTileModel.FolderTile(effectiveItem, folder, members))
                }
                DesktopItemEntity.TYPE_WIDGET -> {
                    val wType = DesktopWidgetType.fromKey(item.widgetType)
                    val (sx, sy) = wType.clampSpan(item.spanX, item.spanY, cols, rows)
                    val col = item.column.coerceIn(0, (cols - sx).coerceAtLeast(0))
                    val row = item.row.coerceIn(0, (rows - sy).coerceAtLeast(0))
                    val effectiveItem = if (item.spanX != sx || item.spanY != sy || item.column != col || item.row != row) {
                        item.copy(column = col, row = row, spanX = sx, spanY = sy)
                    } else {
                        item
                    }
                    val cfg = DesktopWidgetConfig.parse(wType, item.widgetConfigJson)
                    validTiles.add(DesktopTileModel.WidgetTile(effectiveItem, wType, cfg))
                }
            }
        }

        val maxPage = validTiles.maxOfOrNull { it.page } ?: 0
        val pageCount = (maxPage + 1).coerceAtLeast(1)
        val byPage = validTiles
            .groupBy { it.page }
            .mapValues { (_, list) -> list.sortedBy { it.item.zOrder } }
        return DesktopGridSnapshot(
            columns = cols,
            rows = rows,
            pageCount = pageCount,
            pages = byPage,
            allTiles = validTiles
        )
    }

    fun requestLaunchApp(entry: AppEntryEntity, sourceView: View) {
        _actionEvents.tryEmit(
            LauncherActionEvent.LaunchApp(
                entry = entry,
                viewRef = WeakReference(sourceView),
                hapticsEnabled = preferences.value.hapticsEnabled
            )
        )
    }

    fun requestAppContextMenu(entry: AppEntryEntity, sourceView: View) {
        _actionEvents.tryEmit(
            LauncherActionEvent.ShowAppContextMenu(
                entry = entry,
                viewRef = WeakReference(sourceView),
                hapticsEnabled = preferences.value.hapticsEnabled
            )
        )
    }

    fun requestReorganize() {
        _actionEvents.tryEmit(LauncherActionEvent.TriggerReorganize)
    }

    fun requestEmergencyUnsuspendAll() {
        _actionEvents.tryEmit(LauncherActionEvent.TriggerEmergencyUnsuspendAll)
    }

    fun requestChangeModeDialog(entry: AppEntryEntity) {
        _actionEvents.tryEmit(LauncherActionEvent.ShowChangeModeDialog(entry))
    }

    fun requestImportDisabledAppsDialog(candidates: List<DetectedDisabledApp>, title: String) {
        _actionEvents.tryEmit(LauncherActionEvent.ShowImportDisabledAppsDialog(candidates, title))
    }
}
