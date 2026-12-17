package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface FrostDao {

    @Query("SELECT * FROM app_entries ORDER BY position ASC, label COLLATE NOCASE ASC")
    fun observeAllApps(): Flow<List<AppEntryEntity>>

    @Query("SELECT * FROM app_entries ORDER BY position ASC, label COLLATE NOCASE ASC")
    suspend fun getAllAppsOnce(): List<AppEntryEntity>

    @Query("SELECT * FROM app_entries WHERE packageName = :packageName LIMIT 1")
    suspend fun getApp(packageName: String): AppEntryEntity?

    @Query("SELECT * FROM app_entries WHERE inSuspendList = 1 ORDER BY label COLLATE NOCASE ASC")
    fun observeSuspendListApps(): Flow<List<AppEntryEntity>>

    @Query("SELECT * FROM app_entries WHERE inSuspendList = 1")
    suspend fun getSuspendListAppsOnce(): List<AppEntryEntity>

    @Query("SELECT * FROM app_entries WHERE isSuspended = 1")
    suspend fun getSuspendedAppsOnce(): List<AppEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertApp(app: AppEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertApps(apps: List<AppEntryEntity>)

    @Query("DELETE FROM app_entries WHERE packageName = :packageName")
    suspend fun deleteApp(packageName: String)

    @Query("DELETE FROM app_entries WHERE packageName NOT IN (:activePackages)")
    suspend fun deleteAppsNotIn(activePackages: List<String>)

    @Query("UPDATE app_entries SET isSuspended = :suspended WHERE packageName = :packageName")
    suspend fun updateSuspendedState(packageName: String, suspended: Boolean)

    @Query("UPDATE app_entries SET isSuspended = 0")
    suspend fun clearAllSuspendedFlags()

    @Query("UPDATE app_entries SET folderId = :folderId, isManualFolder = :isManual WHERE packageName = :packageName")
    suspend fun updateAppFolder(packageName: String, folderId: String, isManual: Boolean)

    @Query("UPDATE app_entries SET inSuspendList = :inList WHERE packageName = :packageName")
    suspend fun updateInSuspendList(packageName: String, inList: Boolean)

    @Query("UPDATE app_entries SET freezeModeOverride = :modeOverride WHERE packageName = :packageName")
    suspend fun updateAppFreezeMode(packageName: String, modeOverride: Int)

    @Query("UPDATE app_entries SET suspendModeOverride = :mode, customDelaySeconds = :customSeconds WHERE packageName = :packageName")
    suspend fun updateAppSuspendTiming(packageName: String, mode: Int, customSeconds: Int)

    @Query("UPDATE app_entries SET keepAliveException = :keepAlive WHERE packageName = :packageName")
    suspend fun updateKeepAliveException(packageName: String, keepAlive: Boolean)

    @Query("UPDATE app_entries SET freezeModeOverride = :modeOverride WHERE packageName IN (:packages)")
    suspend fun updateAppsFreezeModeBatch(packages: List<String>, modeOverride: Int)

    @Query("UPDATE app_entries SET suspendModeOverride = :mode, customDelaySeconds = :customSeconds WHERE packageName IN (:packages)")
    suspend fun updateAppsSuspendTimingBatch(packages: List<String>, mode: Int, customSeconds: Int)

    @Query("UPDATE app_entries SET keepAliveException = :keepAlive WHERE packageName IN (:packages)")
    suspend fun updateKeepAliveExceptionBatch(packages: List<String>, keepAlive: Boolean)

    @Query("UPDATE app_entries SET lastUsedTimestamp = :ts, launchCount = launchCount + 1 WHERE packageName = :packageName")
    suspend fun updateLastUsed(packageName: String, ts: Long)

    @Query("UPDATE frozen_apps SET launchCount = launchCount + 1 WHERE packageName = :packageName")
    suspend fun incrementFrozenLaunchCount(packageName: String)

    @Query("UPDATE app_entries SET position = :position WHERE packageName = :packageName")
    suspend fun updateAppPosition(packageName: String, position: Int)

    @Query("UPDATE frozen_apps SET position = :position WHERE packageName = :packageName")
    suspend fun updateFrozenAppPosition(packageName: String, position: Int)

    // Frozen Apps Table
    @Query("SELECT * FROM frozen_apps ORDER BY position ASC, label COLLATE NOCASE ASC")
    fun observeFrozenApps(): Flow<List<FrozenAppEntity>>

    @Query("SELECT * FROM frozen_apps ORDER BY position ASC, label COLLATE NOCASE ASC")
    suspend fun getFrozenAppsOnce(): List<FrozenAppEntity>

    @Query("SELECT * FROM frozen_apps WHERE packageName = :packageName LIMIT 1")
    suspend fun getFrozenApp(packageName: String): FrozenAppEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFrozenApp(app: FrozenAppEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFrozenApps(apps: List<FrozenAppEntity>)

    @Query("DELETE FROM frozen_apps WHERE packageName = :packageName")
    suspend fun deleteFrozenApp(packageName: String)

    @Query("UPDATE frozen_apps SET isCurrentlyFrozen = :frozen WHERE packageName = :packageName")
    suspend fun updateFrozenState(packageName: String, frozen: Boolean)

    @Query("UPDATE frozen_apps SET isCurrentlyFrozen = 0")
    suspend fun clearAllFrozenFlags()

    @Query("UPDATE frozen_apps SET folderId = :folderId, isManualFolder = :isManual WHERE packageName = :packageName")
    suspend fun updateFrozenAppFolder(packageName: String, folderId: String, isManual: Boolean)

    @Query("UPDATE frozen_apps SET freezeMode = :freezeMode WHERE packageName = :packageName")
    suspend fun updateFrozenAppMode(packageName: String, freezeMode: Int)

    @Query("UPDATE frozen_apps SET reFreezeRule = :rule, customDelaySeconds = :customSeconds WHERE packageName = :packageName")
    suspend fun updateFrozenAppRule(packageName: String, rule: Int, customSeconds: Int)

    @Query("UPDATE frozen_apps SET keepAliveException = :keepAlive WHERE packageName = :packageName")
    suspend fun updateFrozenAppKeepAlive(packageName: String, keepAlive: Boolean)

    @Query("UPDATE frozen_apps SET freezeMode = :freezeMode WHERE packageName IN (:packages)")
    suspend fun updateFrozenAppsModeBatch(packages: List<String>, freezeMode: Int)

    @Query("UPDATE frozen_apps SET reFreezeRule = :rule, customDelaySeconds = :customSeconds WHERE packageName IN (:packages)")
    suspend fun updateFrozenAppsRuleBatch(packages: List<String>, rule: Int, customSeconds: Int)

    @Query("UPDATE frozen_apps SET keepAliveException = :keepAlive WHERE packageName IN (:packages)")
    suspend fun updateFrozenAppsKeepAliveBatch(packages: List<String>, keepAlive: Boolean)

    // Folders
    @Query("SELECT * FROM folders ORDER BY sortOrder ASC, name COLLATE NOCASE ASC")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders ORDER BY sortOrder ASC, name COLLATE NOCASE ASC")
    suspend fun getFoldersOnce(): List<FolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolder(folder: FolderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolders(folders: List<FolderEntity>)

    @Query("DELETE FROM folders WHERE isCustom = 0")
    suspend fun clearAutoFolders()

    @Query("DELETE FROM folders")
    suspend fun clearAllFolders()

    @Query("DELETE FROM folders WHERE id = :folderId")
    suspend fun deleteFolderById(folderId: String)

    @Query("UPDATE folders SET name = :name WHERE id = :folderId")
    suspend fun updateFolderName(folderId: String, name: String)

    @Query("UPDATE folders SET windowWidthDp = :widthDp, windowHeightDp = :heightDp, sizePreset = :preset WHERE id = :folderId")
    suspend fun updateFolderWindowSize(folderId: String, widthDp: Int, heightDp: Int, preset: Int)

    @Query("UPDATE folders SET sortMode = :sortMode WHERE id = :folderId")
    suspend fun updateFolderSortMode(folderId: String, sortMode: Int)

    @Query("UPDATE folders SET minimizedSpanX = :spanX, minimizedSpanY = :spanY WHERE id = :folderId")
    suspend fun updateFolderMinimizedSpan(folderId: String, spanX: Int, spanY: Int)

    @Query("UPDATE folders SET titleScaleOverride = :scale WHERE id = :folderId")
    suspend fun updateFolderTitleScale(folderId: String, scale: Float)

    @Query("UPDATE folders SET isLocked = :locked WHERE id = :folderId")
    suspend fun updateFolderLocked(folderId: String, locked: Boolean)

    @Query("UPDATE app_entries SET folderId = :targetFolderId, isManualFolder = 1 WHERE folderId = :sourceFolderId")
    suspend fun moveAppsBetweenFolders(sourceFolderId: String, targetFolderId: String)

    @Query("UPDATE frozen_apps SET folderId = :targetFolderId, isManualFolder = 1 WHERE folderId = :sourceFolderId")
    suspend fun moveFrozenAppsBetweenFolders(sourceFolderId: String, targetFolderId: String)

    // Manual Classifier Overrides
    @Query("SELECT * FROM classifier_overrides")
    suspend fun getAllOverridesOnce(): List<ClassifierOverrideEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOverride(overrideEntity: ClassifierOverrideEntity)

    @Query("DELETE FROM classifier_overrides WHERE packageName = :packageName")
    suspend fun deleteOverride(packageName: String)

    @Query("DELETE FROM classifier_overrides WHERE folderId = :folderId")
    suspend fun deleteOverridesByFolder(folderId: String)

    @Query("UPDATE classifier_overrides SET folderId = :targetFolderId, folderName = :targetFolderName WHERE folderId = :sourceFolderId")
    suspend fun moveOverridesBetweenFolders(sourceFolderId: String, targetFolderId: String, targetFolderName: String)

    // Pending Suspend Alarms
    @Query("SELECT * FROM pending_suspends")
    suspend fun getPendingSuspendsOnce(): List<PendingSuspendEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPendingSuspend(item: PendingSuspendEntity)

    @Query("DELETE FROM pending_suspends WHERE packageName = :packageName")
    suspend fun deletePendingSuspend(packageName: String)

    @Query("DELETE FROM pending_suspends")
    suspend fun clearAllPendingSuspends()

    // Desktop Grid Items
    @Query("SELECT * FROM desktop_items ORDER BY page ASC, zOrder ASC, row ASC, column ASC")
    fun observeDesktopItems(): Flow<List<DesktopItemEntity>>

    @Query("SELECT * FROM desktop_items ORDER BY page ASC, zOrder ASC, row ASC, column ASC")
    suspend fun getDesktopItemsOnce(): List<DesktopItemEntity>

    @Query("SELECT * FROM desktop_items WHERE id = :id LIMIT 1")
    suspend fun getDesktopItemById(id: String): DesktopItemEntity?

    @Query("SELECT * FROM desktop_items WHERE folderId = :folderId AND itemType = 'folder' LIMIT 1")
    suspend fun getDesktopItemByFolderId(folderId: String): DesktopItemEntity?

    @Query("SELECT * FROM desktop_items WHERE packageName = :packageName AND itemType = 'app' LIMIT 1")
    suspend fun getDesktopItemByPackage(packageName: String): DesktopItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDesktopItem(item: DesktopItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDesktopItems(items: List<DesktopItemEntity>)

    @Query("UPDATE desktop_items SET widgetConfigJson = :configJson WHERE id = :id")
    suspend fun updateDesktopWidgetConfig(id: String, configJson: String)

    @Query("UPDATE desktop_items SET zOrder = :zOrder WHERE id = :id")
    suspend fun updateDesktopItemZOrder(id: String, zOrder: Int)

    @Query("DELETE FROM desktop_items WHERE id = :id")
    suspend fun deleteDesktopItemById(id: String)

    @Query("DELETE FROM desktop_items WHERE packageName = :packageName")
    suspend fun deleteDesktopItemsByPackage(packageName: String)

    @Query("DELETE FROM desktop_items WHERE folderId = :folderId")
    suspend fun deleteDesktopItemsByFolder(folderId: String)

    @Query("DELETE FROM desktop_items")
    suspend fun clearDesktopItems()

    @Transaction
    suspend fun replaceAutoFoldersAndApps(
        folders: List<FolderEntity>,
        apps: List<AppEntryEntity>,
        frozenApps: List<FrozenAppEntity>
    ) {
        clearAutoFolders()
        upsertFolders(folders)
        upsertApps(apps)
        upsertFrozenApps(frozenApps)
    }

    @Transaction
    suspend fun replaceFullDesktopSnapshot(
        folders: List<FolderEntity>,
        apps: List<AppEntryEntity>,
        frozenApps: List<FrozenAppEntity>,
        desktopItems: List<DesktopItemEntity>
    ) {
        clearAllFolders()
        upsertFolders(folders)
        upsertApps(apps)
        upsertFrozenApps(frozenApps)
        clearDesktopItems()
        upsertDesktopItems(desktopItems)
    }

    // Optimization Center v4a: Freed RAM Daily (7 days)
    @Query("SELECT * FROM freed_ram_daily WHERE dateKey >= :startDateKey ORDER BY dateKey ASC")
    fun observeFreedRamSince(startDateKey: String): Flow<List<FreedRamDailyEntity>>

    @Query("SELECT * FROM freed_ram_daily WHERE dateKey >= :startDateKey ORDER BY dateKey ASC")
    suspend fun getFreedRamSinceOnce(startDateKey: String): List<FreedRamDailyEntity>

    @Query("SELECT * FROM freed_ram_daily WHERE dateKey = :dateKey LIMIT 1")
    suspend fun getFreedRamForDateOnce(dateKey: String): FreedRamDailyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFreedRamDaily(entry: FreedRamDailyEntity)

    @Transaction
    suspend fun addFreedRamForDate(dateKey: String, deltaKb: Long, updatedAtMs: Long) {
        if (dateKey.isBlank() || deltaKb <= 0L) return
        val existing = getFreedRamForDateOnce(dateKey)
        val total = ((existing?.freedKb ?: 0L) + deltaKb).coerceAtLeast(0L)
        upsertFreedRamDaily(
            FreedRamDailyEntity(
                dateKey = dateKey,
                freedKb = total,
                updatedAtMs = updatedAtMs
            )
        )
    }

    @Transaction
    suspend fun ensureMinimumFreedRamForDate(dateKey: String, floorKb: Long, updatedAtMs: Long) {
        if (dateKey.isBlank() || floorKb <= 0L) return
        val existing = getFreedRamForDateOnce(dateKey)
        if (existing == null || existing.freedKb < floorKb) {
            upsertFreedRamDaily(
                FreedRamDailyEntity(
                    dateKey = dateKey,
                    freedKb = floorKb,
                    updatedAtMs = updatedAtMs
                )
            )
        }
    }

    // Optimization Center v4a: Disabled BOOT_COMPLETED Receivers
    @Query("SELECT * FROM disabled_boot_receivers ORDER BY disabledAtMs DESC")
    fun observeDisabledBootReceivers(): Flow<List<DisabledBootReceiverEntity>>

    @Query("SELECT * FROM disabled_boot_receivers ORDER BY disabledAtMs DESC")
    suspend fun getDisabledBootReceiversOnce(): List<DisabledBootReceiverEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDisabledBootReceiver(entry: DisabledBootReceiverEntity)

    @Query("DELETE FROM disabled_boot_receivers WHERE componentFlattened = :componentFlattened")
    suspend fun deleteDisabledBootReceiver(componentFlattened: String)

    @Query("DELETE FROM disabled_boot_receivers WHERE packageName = :packageName")
    suspend fun deleteDisabledBootReceiversByPackage(packageName: String)

    @Query("DELETE FROM disabled_boot_receivers")
    suspend fun clearDisabledBootReceivers()

    // Smart Desktop v4b: Local App Launch History & Excluded Apps
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLaunchEvents(events: List<AppLaunchEventEntity>)

    @Query("SELECT * FROM app_launch_events WHERE timestampMs >= :minTimestampMs ORDER BY timestampMs DESC")
    suspend fun getLaunchEventsSinceOnce(minTimestampMs: Long): List<AppLaunchEventEntity>

    @Query("SELECT COUNT(*) FROM app_launch_events")
    suspend fun countLaunchEventsOnce(): Int

    @Query("DELETE FROM app_launch_events WHERE timestampMs < :cutoffMs")
    suspend fun deleteLaunchEventsOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM app_launch_events WHERE packageName = :packageName")
    suspend fun deleteLaunchEventsByPackage(packageName: String)

    @Query("DELETE FROM app_launch_events")
    suspend fun clearAllLaunchEvents()

    @Query("SELECT packageName FROM smart_desktop_excluded ORDER BY packageName ASC")
    fun observeSmartExcludedPackages(): Flow<List<String>>

    @Query("SELECT packageName FROM smart_desktop_excluded")
    suspend fun getSmartExcludedPackagesOnce(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSmartExcludedApps(items: List<SmartDesktopExcludedEntity>)

    @Query("DELETE FROM smart_desktop_excluded WHERE packageName = :packageName")
    suspend fun deleteSmartExcludedApp(packageName: String)

    @Query("DELETE FROM smart_desktop_excluded")
    suspend fun clearSmartExcludedApps()

    @Transaction
    suspend fun replaceSmartExcludedApps(packages: Set<String>, nowMs: Long) {
        clearSmartExcludedApps()
        if (packages.isNotEmpty()) {
            upsertSmartExcludedApps(packages.map { SmartDesktopExcludedEntity(it, nowMs) })
        }
        for (pkg in packages) {
            deleteLaunchEventsByPackage(pkg)
        }
    }

    // Privacy v4c: Hidden Apps (Private Space)
    @Query("SELECT packageName FROM hidden_apps ORDER BY hiddenAtMs DESC")
    fun observeHiddenPackages(): Flow<List<String>>

    @Query("SELECT packageName FROM hidden_apps")
    suspend fun getHiddenPackagesOnce(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHiddenApp(item: HiddenAppEntity)

    @Query("DELETE FROM hidden_apps WHERE packageName = :packageName")
    suspend fun deleteHiddenApp(packageName: String)

    @Transaction
    suspend fun hideAppAndPurgeHistory(packageName: String, nowMs: Long) {
        upsertHiddenApp(HiddenAppEntity(packageName = packageName, hiddenAtMs = nowMs))
        deleteLaunchEventsByPackage(packageName)
        deleteDesktopItemsByPackage(packageName)
    }
}
