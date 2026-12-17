package com.example.data.db

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

class LauncherRepository(private val dao: FrostDao) {
    val visibleApps: Flow<List<AppEntryEntity>> = dao.observeAllApps()
    val frozenApps: Flow<List<FrozenAppEntity>> = dao.observeFrozenApps()
    val folders: Flow<List<FolderEntity>> = dao.observeFolders()
    val suspendListApps: Flow<List<AppEntryEntity>> = dao.observeSuspendListApps()
    val desktopItems: Flow<List<DesktopItemEntity>> = dao.observeDesktopItems()
    val smartExcludedPackages: Flow<Set<String>> = dao.observeSmartExcludedPackages().map { it.toSet() }
    val hiddenPackages: Flow<Set<String>> = dao.observeHiddenPackages().map { it.toSet() }

    /**
     * Unión reactiva de las apps instaladas visibles y las de la tabla frozen_apps,
     * de modo que las apps congeladas (pm disable-user) sigan siempre presentes en el launcher.
     */
    val allApps: Flow<List<AppEntryEntity>> = combine(visibleApps, frozenApps) { visible, frozen ->
        mergeVisibleAndFrozen(visible, frozen)
    }

    suspend fun getUnifiedAppsOnce(): List<AppEntryEntity> =
        mergeVisibleAndFrozen(dao.getAllAppsOnce(), dao.getFrozenAppsOnce())

    suspend fun getAllAppsOnce(): List<AppEntryEntity> = dao.getAllAppsOnce()
    suspend fun getApp(packageName: String): AppEntryEntity? =
        dao.getApp(packageName) ?: dao.getFrozenApp(packageName)?.toAppEntry()

    suspend fun getFrozenAppsOnce(): List<FrozenAppEntity> = dao.getFrozenAppsOnce()
    suspend fun getFrozenApp(packageName: String): FrozenAppEntity? = dao.getFrozenApp(packageName)

    suspend fun getFoldersOnce(): List<FolderEntity> = dao.getFoldersOnce()
    suspend fun getDesktopItemsOnce(): List<DesktopItemEntity> = dao.getDesktopItemsOnce()
    suspend fun getAllOverridesOnce(): List<ClassifierOverrideEntity> = dao.getAllOverridesOnce()
    suspend fun getSuspendListAppsOnce(): List<AppEntryEntity> {
        val visible = dao.getSuspendListAppsOnce()
        val frozen = dao.getFrozenAppsOnce().map { it.toAppEntry() }
        val map = LinkedHashMap<String, AppEntryEntity>()
        visible.forEach { map[it.packageName] = it }
        frozen.forEach { f ->
            val existing = map[f.packageName]
            map[f.packageName] = if (existing != null) {
                existing.copy(
                    inSuspendList = true,
                    isSuspended = existing.isSuspended || f.isSuspended,
                    freezeModeOverride = f.freezeModeOverride,
                    suspendModeOverride = f.suspendModeOverride,
                    customDelaySeconds = f.customDelaySeconds,
                    keepAliveException = f.keepAliveException
                )
            } else {
                f
            }
        }
        return map.values.sortedBy { it.label.lowercase() }
    }

    suspend fun getSuspendedAppsOnce(): List<AppEntryEntity> = dao.getSuspendedAppsOnce()

    suspend fun upsertApp(app: AppEntryEntity) = dao.upsertApp(app)
    suspend fun upsertApps(apps: List<AppEntryEntity>) = dao.upsertApps(apps)
    suspend fun upsertFolder(folder: FolderEntity) = dao.upsertFolder(folder)
    suspend fun deleteApp(packageName: String) = dao.deleteApp(packageName)
    suspend fun deleteAppsNotIn(activePackages: List<String>) = dao.deleteAppsNotIn(activePackages)
    suspend fun updateSuspendedState(packageName: String, suspended: Boolean) {
        dao.updateSuspendedState(packageName, suspended)
        if (dao.getFrozenApp(packageName) != null) {
            dao.updateFrozenState(packageName, suspended)
        }
    }

    suspend fun clearAllSuspendedFlags() {
        dao.clearAllSuspendedFlags()
        dao.clearAllFrozenFlags()
    }

    suspend fun upsertFrozenApp(frozenApp: FrozenAppEntity) = dao.upsertFrozenApp(frozenApp)
    suspend fun upsertFrozenApps(frozenApps: List<FrozenAppEntity>) = dao.upsertFrozenApps(frozenApps)
    suspend fun deleteFrozenApp(packageName: String) = dao.deleteFrozenApp(packageName)
    suspend fun updateFrozenState(packageName: String, frozen: Boolean) =
        dao.updateFrozenState(packageName, frozen)

    suspend fun moveAppToFolder(
        packageName: String,
        folderId: String,
        folderName: String,
        isCustomFolder: Boolean
    ) {
        val oldFolderId = getApp(packageName)?.folderId
        val existingFolder = dao.getFoldersOnce().firstOrNull { it.id == folderId }
        dao.upsertFolder(
            existingFolder?.copy(name = folderName) ?: FolderEntity(
                id = folderId,
                name = folderName,
                sortOrder = if (folderId == "otros") 999 else 50,
                isCustom = isCustomFolder
            )
        )
        dao.updateAppFolder(packageName, folderId, isManual = true)
        dao.updateFrozenAppFolder(packageName, folderId, isManual = true)
        dao.upsertOverride(
            ClassifierOverrideEntity(
                packageName = packageName,
                folderId = folderId,
                folderName = folderName
            )
        )
        // Si estaba suelta en el escritorio, quitar el acceso directo duplicado y asegurar carpeta visible
        dao.deleteDesktopItemsByPackage(packageName)
        if (dao.getDesktopItemByFolderId(folderId) == null) {
            val sx = (existingFolder?.minimizedSpanX ?: 0).takeIf { it in 1..2 } ?: 1
            val sy = (existingFolder?.minimizedSpanY ?: 0).takeIf { it in 1..2 } ?: 1
            val (page, col, row) = findFirstFreeCell(4, 6, spanX = sx, spanY = sy)
            dao.upsertDesktopItem(
                DesktopItemEntity(
                    id = DesktopItemEntity.folderId(folderId),
                    itemType = DesktopItemEntity.TYPE_FOLDER,
                    folderId = folderId,
                    page = page,
                    column = col,
                    row = row,
                    spanX = sx,
                    spanY = if (sx == 1) 1 else sy
                )
            )
        }
        if (!oldFolderId.isNullOrBlank() && oldFolderId != folderId) {
            enforceFolderInvariant(oldFolderId)
        }
    }

    suspend fun setInSuspendList(packageName: String, inList: Boolean) {
        dao.updateInSuspendList(packageName, inList)
        if (!inList) {
            val frozen = dao.getFrozenApp(packageName)
            if (frozen != null && !frozen.isCurrentlyFrozen) {
                dao.deleteFrozenApp(packageName)
            }
        }
    }

    suspend fun setAppFreezeMode(packageName: String, modeOverride: Int) {
        dao.updateAppFreezeMode(packageName, modeOverride)
        if (dao.getFrozenApp(packageName) != null) {
            dao.updateFrozenAppMode(packageName, modeOverride)
        }
    }

    suspend fun setAppSuspendTiming(packageName: String, modeOverride: Int, customSeconds: Int) {
        dao.updateAppSuspendTiming(packageName, modeOverride, customSeconds)
        if (dao.getFrozenApp(packageName) != null) {
            dao.updateFrozenAppRule(packageName, modeOverride, customSeconds)
        }
    }

    suspend fun setKeepAliveException(packageName: String, keepAlive: Boolean) {
        dao.updateKeepAliveException(packageName, keepAlive)
        if (dao.getFrozenApp(packageName) != null) {
            dao.updateFrozenAppKeepAlive(packageName, keepAlive)
        }
    }

    suspend fun setAppsFreezeModeBatch(packages: List<String>, modeOverride: Int) {
        if (packages.isEmpty()) return
        dao.updateAppsFreezeModeBatch(packages, modeOverride)
        dao.updateFrozenAppsModeBatch(packages, modeOverride)
    }

    suspend fun setAppsSuspendTimingBatch(
        packages: List<String>,
        modeOverride: Int,
        customSeconds: Int
    ) {
        if (packages.isEmpty()) return
        dao.updateAppsSuspendTimingBatch(packages, modeOverride, customSeconds)
        dao.updateFrozenAppsRuleBatch(packages, modeOverride, customSeconds)
    }

    suspend fun setKeepAliveExceptionBatch(packages: List<String>, keepAlive: Boolean) {
        if (packages.isEmpty()) return
        dao.updateKeepAliveExceptionBatch(packages, keepAlive)
        dao.updateFrozenAppsKeepAliveBatch(packages, keepAlive)
    }

    suspend fun markAppUsed(packageName: String) {
        dao.updateLastUsed(packageName, System.currentTimeMillis())
        if (dao.getFrozenApp(packageName) != null) {
            dao.incrementFrozenLaunchCount(packageName)
        }
    }

    suspend fun replaceAutoFoldersAndApps(
        folders: List<FolderEntity>,
        apps: List<AppEntryEntity>,
        frozenApps: List<FrozenAppEntity>
    ) = dao.replaceAutoFoldersAndApps(folders, apps, frozenApps)

    suspend fun replaceFullDesktopSnapshot(
        folders: List<FolderEntity>,
        apps: List<AppEntryEntity>,
        frozenApps: List<FrozenAppEntity>,
        desktopItems: List<DesktopItemEntity>
    ) = dao.replaceFullDesktopSnapshot(folders, apps, frozenApps, desktopItems)

    suspend fun getPendingSuspendsOnce(): List<PendingSuspendEntity> = dao.getPendingSuspendsOnce()
    suspend fun savePendingSuspend(packageName: String, triggerAtMillis: Long) =
        dao.upsertPendingSuspend(PendingSuspendEntity(packageName, triggerAtMillis))
    suspend fun deletePendingSuspend(packageName: String) = dao.deletePendingSuspend(packageName)
    suspend fun clearAllPendingSuspends() = dao.clearAllPendingSuspends()

    // ==================== CUADRÍCULA DEL ESCRITORIO v3a / v3b / v3c ====================

    private fun resolveItemSpan(item: DesktopItemEntity, cols: Int, rows: Int): Pair<Int, Int> {
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        return when (item.itemType) {
            DesktopItemEntity.TYPE_WIDGET -> {
                val type = com.example.ui.home.DesktopWidgetType.fromKey(item.widgetType)
                type.clampSpan(item.spanX, item.spanY, safeCols, safeRows)
            }
            DesktopItemEntity.TYPE_FOLDER -> {
                val sx = item.spanX.coerceIn(1, minOf(2, safeCols))
                val sy = if (sx == 1) 1 else item.spanY.coerceIn(1, minOf(2, safeRows))
                sx to sy
            }
            else -> 1 to 1
        }
    }

    suspend fun addDesktopWidget(
        widgetType: com.example.ui.home.DesktopWidgetType,
        preferredPage: Int = 0,
        preferredCol: Int? = null,
        preferredRow: Int? = null,
        cols: Int = 4,
        rows: Int = 6,
        overrideSpanX: Int? = null,
        overrideSpanY: Int? = null,
        allowOverlap: Boolean = false
    ): DesktopItemEntity {
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val (sx, sy) = widgetType.clampSpan(
            overrideSpanX ?: widgetType.defaultSpanX,
            overrideSpanY ?: widgetType.defaultSpanY,
            safeCols,
            safeRows
        )
        val existing = dao.getDesktopItemsOnce()
        val occupied = occupiedCellsSet(existing)

        var chosen: Triple<Int, Int, Int>? = null
        if (preferredCol != null && preferredRow != null && preferredPage >= 0) {
            val anchorCol = preferredCol.coerceIn(0, (safeCols - sx).coerceAtLeast(0))
            val anchorRow = preferredRow.coerceIn(0, (safeRows - sy).coerceAtLeast(0))
            if (allowOverlap || isRectangleFree(occupied, preferredPage, anchorCol, anchorRow, sx, sy)) {
                chosen = Triple(preferredPage, anchorCol, anchorRow)
            }
        }
        val (page, col, row) = chosen ?: findFirstFreeCellInSet(
            occupied = occupied,
            safeCols = safeCols,
            safeRows = safeRows,
            startPage = preferredPage.coerceAtLeast(0),
            spanX = sx,
            spanY = sy
        )

        val nextZ = (existing.filter { it.page == page }.maxOfOrNull { it.zOrder } ?: 0) + 1
        val item = DesktopItemEntity(
            id = DesktopItemEntity.widgetId(UUID.randomUUID().toString().take(8)),
            itemType = DesktopItemEntity.TYPE_WIDGET,
            packageName = null,
            folderId = null,
            page = page,
            column = col,
            row = row,
            spanX = sx,
            spanY = sy,
            widgetType = widgetType.key,
            widgetConfigJson = com.example.ui.home.DesktopWidgetConfig.defaultJsonFor(widgetType),
            zOrder = nextZ
        )
        dao.upsertDesktopItem(item)
        return item
    }

    suspend fun resizeDesktopWidget(
        itemId: String,
        newSpanX: Int,
        newSpanY: Int,
        cols: Int = 4,
        rows: Int = 6,
        allowOverlap: Boolean = false
    ) {
        val existing = dao.getDesktopItemById(itemId) ?: return
        if (existing.itemType != DesktopItemEntity.TYPE_WIDGET) return
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val type = com.example.ui.home.DesktopWidgetType.fromKey(existing.widgetType)
        val (sx, sy) = type.clampSpan(newSpanX, newSpanY, safeCols, safeRows)
        val clampedCol = existing.column.coerceIn(0, (safeCols - sx).coerceAtLeast(0))
        val clampedRow = existing.row.coerceIn(0, (safeRows - sy).coerceAtLeast(0))
        dao.upsertDesktopItem(
            existing.copy(
                column = clampedCol,
                row = clampedRow,
                spanX = sx,
                spanY = sy
            )
        )
        if (!allowOverlap) {
            relocateOutOfBoundsDesktopItems(safeCols, safeRows, priorityItemId = itemId, allowOverlap = false)
        }
    }

    suspend fun updateDesktopWidgetConfig(itemId: String, configJson: String) {
        if (itemId.isBlank()) return
        dao.updateDesktopWidgetConfig(itemId, configJson)
    }

    suspend fun bringDesktopItemToFront(itemId: String) {
        val item = dao.getDesktopItemById(itemId) ?: return
        val siblings = dao.getDesktopItemsOnce().filter { it.page == item.page && it.id != itemId }
        val maxZ = siblings.maxOfOrNull { it.zOrder } ?: 0
        if (item.zOrder <= maxZ) {
            dao.updateDesktopItemZOrder(itemId, maxZ + 1)
        }
    }

    suspend fun sendDesktopItemToBack(itemId: String) {
        val item = dao.getDesktopItemById(itemId) ?: return
        val siblings = dao.getDesktopItemsOnce().filter { it.page == item.page && it.id != itemId }
        val minZ = siblings.minOfOrNull { it.zOrder } ?: 0
        if (item.zOrder >= minZ) {
            dao.updateDesktopItemZOrder(itemId, minZ - 1)
        }
    }

    suspend fun hasOverlappingDesktopItems(): Boolean {
        val items = dao.getDesktopItemsOnce()
        for (i in 0 until items.size) {
            val a = items[i]
            val asx = a.spanX.coerceAtLeast(1)
            val asy = a.spanY.coerceAtLeast(1)
            for (j in (i + 1) until items.size) {
                val b = items[j]
                if (a.page != b.page) continue
                val bsx = b.spanX.coerceAtLeast(1)
                val bsy = b.spanY.coerceAtLeast(1)
                if (rectanglesOverlap(a.page, a.column, a.row, asx, asy, b.page, b.column, b.row, bsx, bsy)) {
                    return true
                }
            }
        }
        return false
    }

    suspend fun resolveOverlappingDesktopItems(cols: Int, rows: Int) {
        relocateOutOfBoundsDesktopItems(
            cols = cols,
            rows = rows,
            priorityItemId = null,
            allowOverlap = false,
            preferZOrder = true
        )
    }

    suspend fun placeAppOnDesktop(
        packageName: String,
        preferredPage: Int = 0,
        cols: Int = 4,
        rows: Int = 6,
        targetCell: Triple<Int, Int, Int>? = null
    ): DesktopItemEntity {
        val currentFolder = getApp(packageName)?.folderId
        if (!currentFolder.isNullOrBlank()) {
            dao.updateAppFolder(packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
            dao.updateFrozenAppFolder(packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
            dao.deleteOverride(packageName)
            enforceFolderInvariant(currentFolder)
        }
        val (page, col, row) = targetCell ?: findFirstFreeCell(cols, rows, startPage = preferredPage)
        val item = DesktopItemEntity(
            id = DesktopItemEntity.appId(packageName),
            itemType = DesktopItemEntity.TYPE_APP,
            packageName = packageName,
            folderId = null,
            page = page,
            column = col,
            row = row,
            spanX = 1,
            spanY = 1
        )
        dao.upsertDesktopItem(item)
        return item
    }

    suspend fun moveDesktopItem(
        itemId: String,
        targetPage: Int,
        targetCol: Int,
        targetRow: Int,
        cols: Int = 4,
        rows: Int = 6,
        allowOverlap: Boolean = false
    ) {
        val existing = dao.getDesktopItemById(itemId) ?: return
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val (sx, sy) = resolveItemSpan(existing, safeCols, safeRows)
        if (targetPage < 0 || targetCol < 0 || targetRow < 0 ||
            targetCol + sx > safeCols || targetRow + sy > safeRows
        ) {
            return
        }
        if (allowOverlap) {
            dao.upsertDesktopItem(
                existing.copy(page = targetPage, column = targetCol, row = targetRow, spanX = sx, spanY = sy)
            )
            return
        }
        val all = dao.getDesktopItemsOnce()
        val colliding = all.filter { other ->
            other.id != itemId && rectanglesOverlap(
                targetPage, targetCol, targetRow, sx, sy,
                other.page, other.column, other.row, other.spanX.coerceAtLeast(1), other.spanY.coerceAtLeast(1)
            )
        }
        if (colliding.isNotEmpty()) {
            // Reubicar elementos desplazados automáticamente cuando un bloque multicelda ocupa su espacio
            val occupied = occupiedCellsSet(all.filter { it.id != itemId && !colliding.contains(it) })
            markRectangleOccupied(occupied, targetPage, targetCol, targetRow, sx, sy)
            val updates = ArrayList<DesktopItemEntity>(colliding.size + 1)
            updates.add(existing.copy(page = targetPage, column = targetCol, row = targetRow, spanX = sx, spanY = sy))
            for (displaced in colliding) {
                val (dsx, dsy) = resolveItemSpan(displaced, safeCols, safeRows)
                val (np, nc, nr) = findFirstFreeCellInSet(occupied, safeCols, safeRows, displaced.page.coerceAtLeast(0), dsx, dsy)
                markRectangleOccupied(occupied, np, nc, nr, dsx, dsy)
                updates.add(displaced.copy(page = np, column = nc, row = nr, spanX = dsx, spanY = dsy))
            }
            dao.upsertDesktopItems(updates)
        } else {
            dao.upsertDesktopItem(existing.copy(page = targetPage, column = targetCol, row = targetRow, spanX = sx, spanY = sy))
        }
    }

    suspend fun swapDesktopItems(firstId: String, secondId: String, cols: Int = 4, rows: Int = 6) {
        val all = dao.getDesktopItemsOnce()
        val map = all.associateBy { it.id }
        val a = map[firstId] ?: return
        val b = map[secondId] ?: return
        if (a.spanX == 1 && a.spanY == 1 && b.spanX == 1 && b.spanY == 1) {
            dao.upsertDesktopItems(
                listOf(
                    a.copy(page = b.page, column = b.column, row = b.row),
                    b.copy(page = a.page, column = a.column, row = a.row)
                )
            )
            return
        }
        // Si alguno es multicelda, mover `a` al destino y reubicar si colisiona
        moveDesktopItem(firstId, b.page, b.column.coerceIn(0, (cols - a.spanX).coerceAtLeast(0)), b.row.coerceIn(0, (rows - a.spanY).coerceAtLeast(0)), cols, rows)
    }

    suspend fun removeDesktopItem(item: DesktopItemEntity) {
        if (item.itemType == DesktopItemEntity.TYPE_FOLDER) {
            val fid = item.folderId
            if (!fid.isNullOrBlank()) {
                dissolveOrDeleteFolder(fid, promoteSingleToCell = false)
            } else {
                dao.deleteDesktopItemById(item.id)
            }
        } else {
            dao.deleteDesktopItemById(item.id)
        }
    }

    /**
     * Al soltar un icono sobre otro en la cuadrícula: crea una carpeta nueva en la celda destino
     * con nombre sugerido por categoría (editable después).
     */
    suspend fun mergeAppsIntoNewFolder(
        draggedPackage: String,
        targetItem: DesktopItemEntity,
        suggestedName: String,
        sourceFolderId: String? = null,
        defaultSpanX: Int = 1,
        defaultSpanY: Int = 1,
        cols: Int = 4,
        rows: Int = 6
    ): FolderEntity {
        val targetPackage = targetItem.packageName
            ?: throw IllegalArgumentException("targetItem must be an app")
        if (draggedPackage == targetPackage) {
            return FolderEntity(id = "", name = suggestedName)
        }

        val newFolderId = "folder_${UUID.randomUUID().toString().take(8)}"
        val cleanName = suggestedName.ifBlank { "Carpeta" }
        val folder = FolderEntity(
            id = newFolderId,
            name = cleanName,
            sortOrder = 50,
            isCustom = true
        )
        dao.upsertFolder(folder)

        listOf(targetPackage, draggedPackage).forEachIndexed { idx, pkg ->
            dao.updateAppFolder(pkg, newFolderId, isManual = true)
            dao.updateFrozenAppFolder(pkg, newFolderId, isManual = true)
            dao.updateAppPosition(pkg, idx)
            dao.updateFrozenAppPosition(pkg, idx)
            dao.upsertOverride(ClassifierOverrideEntity(pkg, newFolderId, cleanName))
        }

        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val sx = defaultSpanX.coerceIn(1, minOf(2, safeCols))
        val sy = if (sx == 1) 1 else defaultSpanY.coerceIn(1, minOf(2, safeRows))
        val targetCol = targetItem.column.coerceIn(0, (safeCols - sx).coerceAtLeast(0))
        val targetRow = targetItem.row.coerceIn(0, (safeRows - sy).coerceAtLeast(0))

        // Quitar ambos iconos sueltos del escritorio y reemplazar el destino por la carpeta
        dao.deleteDesktopItemsByPackage(draggedPackage)
        dao.deleteDesktopItemsByPackage(targetPackage)
        dao.upsertDesktopItem(
            DesktopItemEntity(
                id = DesktopItemEntity.folderId(newFolderId),
                itemType = DesktopItemEntity.TYPE_FOLDER,
                packageName = null,
                folderId = newFolderId,
                page = targetItem.page,
                column = targetCol,
                row = targetRow,
                spanX = sx,
                spanY = sy
            )
        )
        if (sx > 1 || sy > 1) {
            relocateOutOfBoundsDesktopItems(safeCols, safeRows, priorityItemId = DesktopItemEntity.folderId(newFolderId))
        }

        if (!sourceFolderId.isNullOrBlank() && sourceFolderId != newFolderId) {
            enforceFolderInvariant(sourceFolderId)
        }
        return folder
    }

    /**
     * Al soltar un icono sobre una carpeta: lo añade dentro y lo retira como icono suelto.
     */
    suspend fun dropAppOntoFolder(
        packageName: String,
        targetFolderId: String,
        sourceFolderId: String? = null
    ) {
        val folder = dao.getFoldersOnce().firstOrNull { it.id == targetFolderId } ?: return
        val prevFolder = sourceFolderId ?: getApp(packageName)?.folderId

        dao.updateAppFolder(packageName, targetFolderId, isManual = true)
        dao.updateFrozenAppFolder(packageName, targetFolderId, isManual = true)
        dao.upsertOverride(ClassifierOverrideEntity(packageName, targetFolderId, folder.name))
        dao.deleteDesktopItemsByPackage(packageName)

        if (!prevFolder.isNullOrBlank() && prevFolder != targetFolderId) {
            enforceFolderInvariant(prevFolder)
        }
    }

    /**
     * Al soltar una carpeta sobre otra: fusiona todos los iconos en la carpeta destino
     * y borra la carpeta de origen.
     */
    suspend fun mergeFolders(sourceFolderId: String, targetFolderId: String) {
        if (sourceFolderId == targetFolderId || sourceFolderId.isBlank() || targetFolderId.isBlank()) return
        val targetFolder = dao.getFoldersOnce().firstOrNull { it.id == targetFolderId } ?: return

        dao.moveAppsBetweenFolders(sourceFolderId, targetFolderId)
        dao.moveFrozenAppsBetweenFolders(sourceFolderId, targetFolderId)
        dao.moveOverridesBetweenFolders(sourceFolderId, targetFolderId, targetFolder.name)
        dao.deleteDesktopItemsByFolder(sourceFolderId)
        dao.deleteFolderById(sourceFolderId)
    }

    /**
     * Saca un icono de su carpeta abierta y lo coloca en una celda libre del escritorio,
     * aplicando el invariante (1 icono -> disuelve carpeta al escritorio; 0 -> borra).
     */
    suspend fun extractAppFromFolderToDesktop(
        packageName: String,
        sourceFolderId: String,
        targetPage: Int,
        targetCol: Int,
        targetRow: Int
    ) {
        dao.updateAppFolder(packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
        dao.updateFrozenAppFolder(packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
        dao.deleteOverride(packageName)
        dao.deleteDesktopItemsByPackage(packageName)
        dao.upsertDesktopItem(
            DesktopItemEntity(
                id = DesktopItemEntity.appId(packageName),
                itemType = DesktopItemEntity.TYPE_APP,
                packageName = packageName,
                folderId = null,
                page = targetPage,
                column = targetCol,
                row = targetRow
            )
        )
        enforceFolderInvariant(sourceFolderId)
    }

    suspend fun removeAppFromFolder(packageName: String, sourceFolderId: String) {
        dao.updateAppFolder(packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
        dao.updateFrozenAppFolder(packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
        dao.deleteOverride(packageName)
        dao.deleteDesktopItemsByPackage(packageName)
        enforceFolderInvariant(sourceFolderId)
    }

    suspend fun renameFolder(folderId: String, rawName: String) {
        val clean = rawName.trim()
        if (folderId.isBlank() || clean.isEmpty()) return
        dao.updateFolderName(folderId, clean)
        val overrides = dao.getAllOverridesOnce().filter { it.folderId == folderId }
        for (ov in overrides) {
            dao.upsertOverride(ov.copy(folderName = clean, updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun updateFolderWindowSize(folderId: String, widthDp: Int, heightDp: Int, preset: Int) {
        if (folderId.isBlank()) return
        dao.updateFolderWindowSize(folderId, widthDp.coerceAtLeast(0), heightDp.coerceAtLeast(0), preset)
    }

    suspend fun updateFolderSortMode(folderId: String, sortMode: Int) {
        if (folderId.isBlank()) return
        dao.updateFolderSortMode(folderId, sortMode.coerceIn(0, 2))
    }

    suspend fun updateFolderTitleScale(folderId: String, scale: Float) {
        if (folderId.isBlank()) return
        val safeScale = if (scale <= 0f) 0f else scale.coerceIn(0.75f, 1.50f)
        dao.updateFolderTitleScale(folderId, safeScale)
    }

    suspend fun reorderAppsInFolder(folderId: String, orderedPackages: List<String>) {
        if (folderId.isBlank() || orderedPackages.isEmpty()) return
        orderedPackages.forEachIndexed { index, pkg ->
            dao.updateAppPosition(pkg, index)
            dao.updateFrozenAppPosition(pkg, index)
        }
    }

    /**
     * Cambia el tamaño minimizado en el escritorio de una carpeta concreta (0x0 = global, 1x1, 2x1, 2x2),
     * comprobando colisiones en la página y reubicando los iconos desplazados sin perder ninguno.
     */
    suspend fun setFolderMinimizedSpan(
        folderId: String,
        overrideSpanX: Int,
        overrideSpanY: Int,
        globalSpanX: Int,
        globalSpanY: Int,
        cols: Int,
        rows: Int,
        allowOverlap: Boolean = false
    ) {
        if (folderId.isBlank()) return
        val sxOverride = overrideSpanX.coerceIn(0, 2)
        val syOverride = if (sxOverride == 0) 0 else if (sxOverride == 1) 1 else overrideSpanY.coerceIn(1, 2)
        dao.updateFolderMinimizedSpan(folderId, sxOverride, syOverride)

        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val effectiveX = (if (sxOverride > 0) sxOverride else globalSpanX).coerceIn(1, minOf(2, safeCols))
        val effectiveY = (if (sxOverride == 1) 1 else if (syOverride > 0) syOverride else if (globalSpanX == 1) 1 else globalSpanY)
            .coerceIn(1, minOf(2, safeRows))

        val desktopItem = dao.getDesktopItemByFolderId(folderId) ?: return
        val clampedCol = desktopItem.column.coerceIn(0, (safeCols - effectiveX).coerceAtLeast(0))
        val clampedRow = desktopItem.row.coerceIn(0, (safeRows - effectiveY).coerceAtLeast(0))
        dao.upsertDesktopItem(
            desktopItem.copy(
                column = clampedCol,
                row = clampedRow,
                spanX = effectiveX,
                spanY = effectiveY
            )
        )
        relocateOutOfBoundsDesktopItems(safeCols, safeRows, priorityItemId = desktopItem.id, allowOverlap = allowOverlap)
    }

    /**
     * Cuando cambia el tamaño por defecto global en Ajustes, actualiza las carpetas sin override
     * y resuelve cualquier colisión en el escritorio.
     */
    suspend fun applyGlobalDefaultFolderSpan(
        globalSpanX: Int,
        globalSpanY: Int,
        cols: Int,
        rows: Int,
        allowOverlap: Boolean = false
    ) {
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val sxGlobal = globalSpanX.coerceIn(1, minOf(2, safeCols))
        val syGlobal = if (sxGlobal == 1) 1 else globalSpanY.coerceIn(1, minOf(2, safeRows))

        val foldersById = dao.getFoldersOnce().associateBy { it.id }
        val desktopItems = dao.getDesktopItemsOnce()
        val updated = ArrayList<DesktopItemEntity>()
        for (item in desktopItems) {
            if (item.itemType != DesktopItemEntity.TYPE_FOLDER) continue
            val folder = item.folderId?.let { foldersById[it] } ?: continue
            if (folder.minimizedSpanX == 0 && folder.minimizedSpanY == 0) {
                val c = item.column.coerceIn(0, (safeCols - sxGlobal).coerceAtLeast(0))
                val r = item.row.coerceIn(0, (safeRows - syGlobal).coerceAtLeast(0))
                if (item.spanX != sxGlobal || item.spanY != syGlobal || c != item.column || r != item.row) {
                    updated.add(item.copy(column = c, row = r, spanX = sxGlobal, spanY = syGlobal))
                }
            }
        }
        if (updated.isNotEmpty()) {
            dao.upsertDesktopItems(updated)
            relocateOutOfBoundsDesktopItems(safeCols, safeRows, allowOverlap = allowOverlap)
        }
    }

    /**
     * Actualiza las apps contenidas en una carpeta abierta desde el selector "Añadir iconos" (con casillas).
     * Respeta tanto apps visibles como congeladas y aplica el invariante en origen y destino.
     */
    suspend fun setFolderMembership(
        folderId: String,
        selectedPackages: Set<String>
    ) {
        val folder = dao.getFoldersOnce().firstOrNull { it.id == folderId } ?: return
        val unified = getUnifiedAppsOnce()
        val previousMembers = unified.filter { it.folderId == folderId }.map { it.packageName }.toSet()
        val affectedSourceFolders = LinkedHashSet<String>()

        // Quitar desmarcadas
        for (pkg in previousMembers) {
            if (!selectedPackages.contains(pkg)) {
                dao.updateAppFolder(pkg, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
                dao.updateFrozenAppFolder(pkg, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
                dao.deleteOverride(pkg)
            }
        }

        // Añadir nuevas marcadas
        for (pkg in selectedPackages) {
            if (!previousMembers.contains(pkg)) {
                val app = unified.firstOrNull { it.packageName == pkg }
                if (app != null && app.folderId.isNotBlank() && app.folderId != folderId) {
                    affectedSourceFolders.add(app.folderId)
                }
                dao.updateAppFolder(pkg, folderId, isManual = true)
                dao.updateFrozenAppFolder(pkg, folderId, isManual = true)
                dao.upsertOverride(ClassifierOverrideEntity(pkg, folderId, folder.name))
                dao.deleteDesktopItemsByPackage(pkg)
            }
        }

        for (srcId in affectedSourceFolders) {
            enforceFolderInvariant(srcId)
        }
        enforceFolderInvariant(folderId)
    }

    /**
     * Limpia un paquete realmente desinstalado de apps, congeladas, escritorio y carpetas afectadas.
     */
    suspend fun handlePackageUninstalled(packageName: String) {
        val affectedFolder = getApp(packageName)?.folderId
        dao.deleteDesktopItemsByPackage(packageName)
        dao.deleteApp(packageName)
        dao.deleteFrozenApp(packageName)
        dao.deleteOverride(packageName)
        dao.deletePendingSuspend(packageName)
        dao.deleteDisabledBootReceiversByPackage(packageName)
        dao.deleteLaunchEventsByPackage(packageName)
        dao.deleteSmartExcludedApp(packageName)
        dao.deleteHiddenApp(packageName)
        if (!affectedFolder.isNullOrBlank()) {
            enforceFolderInvariant(affectedFolder)
        }
    }

    /**
     * Invariante de carpetas v3a:
     * - 0 iconos -> la carpeta se borra (tabla folders + desktop_items + overrides).
     * - 1 icono -> la carpeta se disuelve y el único icono pasa a ocupar su celda en el escritorio.
     */
    suspend fun enforceFolderInvariant(folderId: String) {
        if (folderId.isBlank()) return
        val unifiedInFolder = getUnifiedAppsOnce().filter { it.folderId == folderId }
        when (unifiedInFolder.size) {
            0 -> {
                dao.deleteDesktopItemsByFolder(folderId)
                dao.deleteFolderById(folderId)
                dao.deleteOverridesByFolder(folderId)
            }
            1 -> {
                val soleApp = unifiedInFolder.first()
                val folderDesktopItem = dao.getDesktopItemByFolderId(folderId)
                dao.updateAppFolder(soleApp.packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
                dao.updateFrozenAppFolder(soleApp.packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
                dao.deleteOverride(soleApp.packageName)
                dao.deleteDesktopItemsByFolder(folderId)
                dao.deleteFolderById(folderId)
                if (folderDesktopItem != null) {
                    dao.deleteDesktopItemsByPackage(soleApp.packageName)
                    dao.upsertDesktopItem(
                        DesktopItemEntity(
                            id = DesktopItemEntity.appId(soleApp.packageName),
                            itemType = DesktopItemEntity.TYPE_APP,
                            packageName = soleApp.packageName,
                            folderId = null,
                            page = folderDesktopItem.page,
                            column = folderDesktopItem.column,
                            row = folderDesktopItem.row
                        )
                    )
                }
            }
        }
    }

    private suspend fun dissolveOrDeleteFolder(folderId: String, promoteSingleToCell: Boolean) {
        val unifiedInFolder = getUnifiedAppsOnce().filter { it.folderId == folderId }
        for (app in unifiedInFolder) {
            dao.updateAppFolder(app.packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
            dao.updateFrozenAppFolder(app.packageName, DesktopItemEntity.NO_FOLDER_ID, isManual = false)
            dao.deleteOverride(app.packageName)
        }
        val existingCell = dao.getDesktopItemByFolderId(folderId)
        dao.deleteDesktopItemsByFolder(folderId)
        dao.deleteFolderById(folderId)
        if (promoteSingleToCell && unifiedInFolder.size == 1 && existingCell != null) {
            val sole = unifiedInFolder.first()
            dao.upsertDesktopItem(
                DesktopItemEntity(
                    id = DesktopItemEntity.appId(sole.packageName),
                    itemType = DesktopItemEntity.TYPE_APP,
                    packageName = sole.packageName,
                    folderId = null,
                    page = existingCell.page,
                    column = existingCell.column,
                    row = existingCell.row
                )
            )
        }
    }

    suspend fun findFirstFreeCell(
        cols: Int,
        rows: Int,
        startPage: Int = 0,
        spanX: Int = 1,
        spanY: Int = 1
    ): Triple<Int, Int, Int> {
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val sx = spanX.coerceIn(1, safeCols)
        val sy = spanY.coerceIn(1, safeRows)
        val occupied = occupiedCellsSet(dao.getDesktopItemsOnce())
        return findFirstFreeCellInSet(occupied, safeCols, safeRows, startPage.coerceAtLeast(0), sx, sy)
    }

    /**
     * Reubica automáticamente cualquier elemento que exceda los bordes de la cuadrícula
     * o colisione con un elemento multicelda existente sin perder ningún icono, carpeta ni widget.
     */
    suspend fun relocateOutOfBoundsDesktopItems(
        cols: Int,
        rows: Int,
        priorityItemId: String? = null,
        allowOverlap: Boolean = false,
        preferZOrder: Boolean = false
    ) {
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val items = dao.getDesktopItemsOnce()
        if (items.isEmpty()) return

        if (allowOverlap) {
            val clamped = ArrayList<DesktopItemEntity>()
            for (item in items) {
                val (sx, sy) = resolveItemSpan(item, safeCols, safeRows)
                val cc = item.column.coerceIn(0, (safeCols - sx).coerceAtLeast(0))
                val cr = item.row.coerceIn(0, (safeRows - sy).coerceAtLeast(0))
                val cp = item.page.coerceAtLeast(0)
                if (sx != item.spanX || sy != item.spanY || cc != item.column || cr != item.row || cp != item.page) {
                    clamped.add(item.copy(page = cp, column = cc, row = cr, spanX = sx, spanY = sy))
                }
            }
            if (clamped.isNotEmpty()) {
                dao.upsertDesktopItems(clamped)
            }
            return
        }

        val orderedItems = when {
            priorityItemId != null -> {
                val priority = items.filter { it.id == priorityItemId }
                val rest = items.filter { it.id != priorityItemId }
                priority + rest
            }
            preferZOrder -> {
                items.sortedWith(
                    compareByDescending<DesktopItemEntity> { it.zOrder }
                        .thenByDescending { it.spanX * it.spanY }
                        .thenBy { it.page }
                        .thenBy { it.row }
                        .thenBy { it.column }
                )
            }
            else -> {
                // Priorizar bloques multicelda estables antes que iconos 1x1 sueltos para evitar fragmentación innecesaria
                items.sortedWith(
                    compareByDescending<DesktopItemEntity> { it.spanX * it.spanY }
                        .thenBy { it.page }
                        .thenBy { it.row }
                        .thenBy { it.column }
                )
            }
        }

        val occupied = HashSet<Triple<Int, Int, Int>>(orderedItems.size * 2)
        val needsRelocation = ArrayList<DesktopItemEntity>()

        for (item in orderedItems) {
            val (sx, sy) = resolveItemSpan(item, safeCols, safeRows)
            val inBounds = item.page >= 0 &&
                item.column >= 0 &&
                item.row >= 0 &&
                item.column + sx <= safeCols &&
                item.row + sy <= safeRows

            if (inBounds && isRectangleFree(occupied, item.page, item.column, item.row, sx, sy)) {
                markRectangleOccupied(occupied, item.page, item.column, item.row, sx, sy)
                if (sx != item.spanX || sy != item.spanY) {
                    needsRelocation.add(item.copy(spanX = sx, spanY = sy))
                }
            } else {
                needsRelocation.add(item.copy(spanX = sx, spanY = sy))
            }
        }
        if (needsRelocation.isEmpty()) return

        val updates = ArrayList<DesktopItemEntity>(needsRelocation.size)
        for (item in needsRelocation) {
            val (sx, sy) = resolveItemSpan(item, safeCols, safeRows)
            val canKeepHere = item.page >= 0 &&
                item.column >= 0 &&
                item.row >= 0 &&
                item.column + sx <= safeCols &&
                item.row + sy <= safeRows &&
                isRectangleFree(occupied, item.page, item.column, item.row, sx, sy)

            if (canKeepHere) {
                markRectangleOccupied(occupied, item.page, item.column, item.row, sx, sy)
                updates.add(item)
            } else {
                val (np, nc, nr) = findFirstFreeCellInSet(
                    occupied,
                    safeCols,
                    safeRows,
                    item.page.coerceAtLeast(0),
                    sx,
                    sy
                )
                markRectangleOccupied(occupied, np, nc, nr, sx, sy)
                updates.add(item.copy(page = np, column = nc, row = nr, spanX = sx, spanY = sy))
            }
        }
        dao.upsertDesktopItems(updates)
    }

    private fun occupiedCellsSet(items: List<DesktopItemEntity>): HashSet<Triple<Int, Int, Int>> {
        val occupied = HashSet<Triple<Int, Int, Int>>(items.size * 2)
        for (it in items) {
            val sx = it.spanX.coerceAtLeast(1)
            val sy = it.spanY.coerceAtLeast(1)
            markRectangleOccupied(occupied, it.page, it.column, it.row, sx, sy)
        }
        return occupied
    }

    private fun markRectangleOccupied(
        occupied: MutableSet<Triple<Int, Int, Int>>,
        page: Int,
        col: Int,
        row: Int,
        spanX: Int,
        spanY: Int
    ) {
        for (r in row until (row + spanY)) {
            for (c in col until (col + spanX)) {
                occupied.add(Triple(page, c, r))
            }
        }
    }

    private fun isRectangleFree(
        occupied: Set<Triple<Int, Int, Int>>,
        page: Int,
        col: Int,
        row: Int,
        spanX: Int,
        spanY: Int
    ): Boolean {
        for (r in row until (row + spanY)) {
            for (c in col until (col + spanX)) {
                if (occupied.contains(Triple(page, c, r))) return false
            }
        }
        return true
    }

    private fun rectanglesOverlap(
        p1: Int, c1: Int, r1: Int, sx1: Int, sy1: Int,
        p2: Int, c2: Int, r2: Int, sx2: Int, sy2: Int
    ): Boolean {
        if (p1 != p2) return false
        return c1 < c2 + sx2 && c1 + sx1 > c2 && r1 < r2 + sy2 && r1 + sy1 > r2
    }

    private fun findFirstFreeCellInSet(
        occupied: Set<Triple<Int, Int, Int>>,
        safeCols: Int,
        safeRows: Int,
        startPage: Int,
        spanX: Int,
        spanY: Int
    ): Triple<Int, Int, Int> {
        var page = startPage.coerceAtLeast(0)
        val maxCol = (safeCols - spanX).coerceAtLeast(0)
        val maxRow = (safeRows - spanY).coerceAtLeast(0)
        while (true) {
            for (r in 0..maxRow) {
                for (c in 0..maxCol) {
                    if (isRectangleFree(occupied, page, c, r, spanX, spanY)) {
                        return Triple(page, c, r)
                    }
                }
            }
            page++
        }
    }

    /**
     * Migración en el primer arranque tras actualizar de v1/v2 a v3a:
     * conserva todas las carpetas, apps congeladas y overrides existentes ubicándolos
     * en la nueva cuadrícula sin perder nada.
     */
    suspend fun migrateV2ToDesktopGridIfNeeded(cols: Int, rows: Int): Boolean {
        val existingDesktop = dao.getDesktopItemsOnce()
        if (existingDesktop.isNotEmpty()) return false

        val folders = dao.getFoldersOnce()
        val unifiedApps = getUnifiedAppsOnce()
        if (folders.isEmpty() && unifiedApps.isEmpty()) return false

        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val groupedByFolder = unifiedApps.groupBy { it.folderId }
        val newItems = ArrayList<DesktopItemEntity>()
        var cellIndex = 0

        fun nextCoord(): Triple<Int, Int, Int> {
            val perPage = safeCols * safeRows
            val page = cellIndex / perPage
            val inPage = cellIndex % perPage
            val row = inPage / safeCols
            val col = inPage % safeCols
            cellIndex++
            return Triple(page, col, row)
        }

        if (folders.isNotEmpty()) {
            // Usuario actualizado desde v1/v2: preservar sus carpetas y apps congeladas
            val placedPackages = HashSet<String>()
            for (folder in folders) {
                val members = groupedByFolder[folder.id].orEmpty()
                when {
                    members.size >= 2 -> {
                        val (p, c, r) = nextCoord()
                        newItems.add(
                            DesktopItemEntity(
                                id = DesktopItemEntity.folderId(folder.id),
                                itemType = DesktopItemEntity.TYPE_FOLDER,
                                packageName = null,
                                folderId = folder.id,
                                page = p,
                                column = c,
                                row = r
                            )
                        )
                        members.forEach { placedPackages.add(it.packageName) }
                    }
                    members.size == 1 -> {
                        val sole = members.first()
                        val (p, c, r) = nextCoord()
                        dao.updateAppFolder(sole.packageName, DesktopItemEntity.NO_FOLDER_ID, false)
                        dao.updateFrozenAppFolder(sole.packageName, DesktopItemEntity.NO_FOLDER_ID, false)
                        dao.deleteFolderById(folder.id)
                        newItems.add(
                            DesktopItemEntity(
                                id = DesktopItemEntity.appId(sole.packageName),
                                itemType = DesktopItemEntity.TYPE_APP,
                                packageName = sole.packageName,
                                folderId = null,
                                page = p,
                                column = c,
                                row = r
                            )
                        )
                        placedPackages.add(sole.packageName)
                    }
                    else -> {
                        dao.deleteFolderById(folder.id)
                    }
                }
            }
            // Cualquier app huérfana sin carpeta válida también pasa al escritorio
            for (app in unifiedApps) {
                if (!placedPackages.contains(app.packageName)) {
                    val (p, c, r) = nextCoord()
                    dao.updateAppFolder(app.packageName, DesktopItemEntity.NO_FOLDER_ID, false)
                    dao.updateFrozenAppFolder(app.packageName, DesktopItemEntity.NO_FOLDER_ID, false)
                    newItems.add(
                        DesktopItemEntity(
                            id = DesktopItemEntity.appId(app.packageName),
                            itemType = DesktopItemEntity.TYPE_APP,
                            packageName = app.packageName,
                            folderId = null,
                            page = p,
                            column = c,
                            row = r
                        )
                    )
                }
            }
        } else {
            // Instalación nueva v3a: colocar una primera página inicial (priorizando apps de usuario y congeladas)
            val initialLimit = (safeCols * safeRows).coerceAtMost(unifiedApps.size)
            val orderedInitial = unifiedApps.sortedWith(
                compareBy<AppEntryEntity> { it.isSystemApp && !it.isSuspended }
                    .thenBy { it.label.lowercase() }
            ).take(initialLimit)
            for (app in orderedInitial) {
                val (p, c, r) = nextCoord()
                newItems.add(
                    DesktopItemEntity(
                        id = DesktopItemEntity.appId(app.packageName),
                        itemType = DesktopItemEntity.TYPE_APP,
                        packageName = app.packageName,
                        folderId = null,
                        page = p,
                        column = c,
                        row = r
                    )
                )
            }
        }

        if (newItems.isNotEmpty()) {
            dao.upsertDesktopItems(newItems)
        }
        return true
    }

    fun buildDesktopItemsForFolders(
        folders: List<FolderEntity>,
        unifiedApps: List<AppEntryEntity>,
        cols: Int,
        rows: Int
    ): Pair<List<FolderEntity>, List<DesktopItemEntity>> {
        val safeCols = cols.coerceIn(3, 6)
        val safeRows = rows.coerceIn(4, 8)
        val perPage = safeCols * safeRows
        val grouped = unifiedApps.groupBy { it.folderId }
        val keptFolders = ArrayList<FolderEntity>()
        val items = ArrayList<DesktopItemEntity>()
        var idx = 0

        for (folder in folders) {
            val members = grouped[folder.id].orEmpty()
            if (members.isEmpty()) continue
            val page = idx / perPage
            val inPage = idx % perPage
            val row = inPage / safeCols
            val col = inPage % safeCols
            idx++
            if (members.size >= 2) {
                keptFolders.add(folder)
                items.add(
                    DesktopItemEntity(
                        id = DesktopItemEntity.folderId(folder.id),
                        itemType = DesktopItemEntity.TYPE_FOLDER,
                        packageName = null,
                        folderId = folder.id,
                        page = page,
                        column = col,
                        row = row
                    )
                )
            } else {
                val sole = members.first()
                items.add(
                    DesktopItemEntity(
                        id = DesktopItemEntity.appId(sole.packageName),
                        itemType = DesktopItemEntity.TYPE_APP,
                        packageName = sole.packageName,
                        folderId = null,
                        page = page,
                        column = col,
                        row = row
                    )
                )
            }
        }
        return keptFolders to items
    }

    private fun mergeVisibleAndFrozen(
        visible: List<AppEntryEntity>,
        frozen: List<FrozenAppEntity>
    ): List<AppEntryEntity> {
        val byPkg = LinkedHashMap<String, AppEntryEntity>(visible.size + frozen.size)
        visible.forEach { byPkg[it.packageName] = it }
        for (f in frozen) {
            val existing = byPkg[f.packageName]
            byPkg[f.packageName] = if (existing != null) {
                existing.copy(
                    isSuspended = existing.isSuspended || f.isCurrentlyFrozen,
                    inSuspendList = true,
                    freezeModeOverride = if (f.freezeMode >= 0) f.freezeMode else existing.freezeModeOverride,
                    suspendModeOverride = f.reFreezeRule,
                    customDelaySeconds = f.customDelaySeconds,
                    keepAliveException = f.keepAliveException,
                    folderId = if (f.isManualFolder) f.folderId else existing.folderId,
                    isManualFolder = existing.isManualFolder || f.isManualFolder,
                    position = f.position,
                    launchCount = maxOf(existing.launchCount, f.launchCount)
                )
            } else {
                f.toAppEntry()
            }
        }
        return byPkg.values.sortedWith(
            compareBy<AppEntryEntity> { it.position }.thenBy { it.label.lowercase() }
        )
    }

    // ==================== CENTRO DE OPTIMIZACIÓN v4a ====================

    suspend fun addDailyFreedRamKb(dateKey: String, deltaKb: Long) {
        if (dateKey.isBlank() || deltaKb <= 0L) return
        dao.addFreedRamForDate(dateKey, deltaKb, System.currentTimeMillis())
    }

    suspend fun ensureTodayFreedRamFloorKb(dateKey: String, floorKb: Long) {
        if (dateKey.isBlank() || floorKb <= 0L) return
        dao.ensureMinimumFreedRamForDate(dateKey, floorKb, System.currentTimeMillis())
    }

    suspend fun getLast7DaysFreedRam(
        endDate: LocalDate = LocalDate.now()
    ): List<com.example.monitor.DailyFreedRamPoint> {
        val fmt = DateTimeFormatter.ISO_LOCAL_DATE
        val startDate = endDate.minusDays(6L)
        val rows = dao.getFreedRamSinceOnce(startDate.format(fmt))
        val byDate = rows.associateBy { it.dateKey }
        val spanishLocale = Locale("es", "ES")
        return (0L..6L).map { offset ->
            val date = startDate.plusDays(offset)
            val key = date.format(fmt)
            val dayLabel = date.dayOfWeek
                .getDisplayName(TextStyle.SHORT, spanishLocale)
                .replace(".", "")
                .take(3)
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(spanishLocale) else it.toString() }
            com.example.monitor.DailyFreedRamPoint(
                dateKey = key,
                dayLabel = dayLabel,
                freedKb = (byDate[key]?.freedKb ?: 0L).coerceAtLeast(0L),
                isToday = date == endDate
            )
        }
    }

    suspend fun getDisabledBootReceiversOnce(): List<DisabledBootReceiverEntity> =
        dao.getDisabledBootReceiversOnce()

    suspend fun saveDisabledBootReceiver(
        componentFlattened: String,
        packageName: String,
        receiverClass: String,
        appLabel: String
    ) {
        dao.upsertDisabledBootReceiver(
            DisabledBootReceiverEntity(
                componentFlattened = componentFlattened,
                packageName = packageName,
                receiverClass = receiverClass,
                appLabel = appLabel,
                disabledAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun removeDisabledBootReceiver(componentFlattened: String) {
        dao.deleteDisabledBootReceiver(componentFlattened)
    }

    suspend fun clearDisabledBootReceivers() {
        dao.clearDisabledBootReceivers()
    }

    // ==================== ESCRITORIO INTELIGENTE v4b ====================

    suspend fun insertLaunchEventsBatch(events: List<AppLaunchEventEntity>) {
        if (events.isEmpty()) return
        dao.insertLaunchEvents(events)
    }

    suspend fun getLaunchEventsSinceOnce(minTimestampMs: Long): List<AppLaunchEventEntity> =
        dao.getLaunchEventsSinceOnce(minTimestampMs)

    suspend fun countLaunchEventsOnce(): Int =
        dao.countLaunchEventsOnce()

    suspend fun pruneLaunchEventsOlderThan(cutoffMs: Long): Int =
        dao.deleteLaunchEventsOlderThan(cutoffMs)

    suspend fun clearAllLaunchEvents() {
        dao.clearAllLaunchEvents()
    }

    suspend fun getSmartExcludedPackagesOnce(): Set<String> =
        dao.getSmartExcludedPackagesOnce().toSet()

    suspend fun replaceSmartExcludedApps(packages: Set<String>) {
        dao.replaceSmartExcludedApps(packages, System.currentTimeMillis())
    }

    // ==================== PRIVACIDAD v4c ====================

    suspend fun getHiddenPackagesOnce(): Set<String> =
        dao.getHiddenPackagesOnce().toSet()

    suspend fun hideApp(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        dao.hideAppAndPurgeHistory(clean, nowMs)
    }

    suspend fun unhideApp(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        dao.deleteHiddenApp(clean)
    }

    suspend fun setFolderLocked(folderId: String, locked: Boolean) {
        if (folderId.isBlank()) return
        dao.updateFolderLocked(folderId, locked)
    }
}

fun FrozenAppEntity.toAppEntry(): AppEntryEntity = AppEntryEntity(
    packageName = packageName,
    label = label,
    componentName = componentName,
    isSystemApp = isSystemApp,
    folderId = folderId,
    isManualFolder = isManualFolder,
    position = position,
    category = category,
    isSuspended = isCurrentlyFrozen,
    inSuspendList = true,
    freezeModeOverride = freezeMode,
    suspendModeOverride = reFreezeRule,
    customDelaySeconds = customDelaySeconds,
    keepAliveException = keepAliveException,
    lastUsedTimestamp = frozenAt,
    launchCount = launchCount
)
