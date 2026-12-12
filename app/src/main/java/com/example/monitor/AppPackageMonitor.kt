package com.example.monitor

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import com.example.cache.AppIconCache
import com.example.classifier.AppClassifier
import com.example.classifier.LayeredAppClassifier
import com.example.crash.CrashReporter
import com.example.data.db.AppEntryEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FrozenAppEntity
import com.example.data.db.LauncherRepository
import com.example.data.prefs.PreferencesRepository
import com.example.suspend.SafetyBlocklist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class DetectedDisabledApp(
    val packageName: String,
    val label: String,
    val componentName: String,
    val category: Int,
    val isSystemApp: Boolean,
    val folderId: String,
    val folderName: String
)

/**
 * Monitoriza instalaciones, actualizaciones, desinstalaciones y suspensiones en tiempo real
 * mediante LauncherApps.Callback.
 *
 * IMPORTANTE: Cuando una app se congela con `pm disable-user`, Android dispara eventos de cambio
 * o desaparición en LauncherApps. Por ello comprobamos siempre con `PackageManager.getApplicationInfo`
 * si el paquete sigue realmente instalado antes de eliminarlo de la tabla local `frozen_apps`.
 */
class AppPackageMonitor(
    private val context: Context,
    private val repository: LauncherRepository,
    private val classifier: LayeredAppClassifier,
    private val iconCache: AppIconCache,
    private val safetyBlocklist: SafetyBlocklist,
    private val prefsRepo: PreferencesRepository? = null
) {
    private val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
    private val pm = context.packageManager
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CrashReporter.coroutineExceptionHandler
    )
    private val syncMutex = Mutex()
    private var registered = false

    private val _recoveryDisabledApps = MutableStateFlow<List<DetectedDisabledApp>>(emptyList())
    val recoveryDisabledApps: StateFlow<List<DetectedDisabledApp>> = _recoveryDisabledApps.asStateFlow()

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) {
            scope.launch {
                syncMutex.withLock {
                    if (isPackageReallyInstalled(packageName)) {
                        // Sigue instalada (p.ej. congelada con pm disable-user): NO borrar de frozen_apps ni su icono
                        repository.deleteApp(packageName)
                        if (repository.getFrozenApp(packageName) != null) {
                            repository.updateFrozenState(packageName, true)
                        }
                    } else {
                        // Desinstalada realmente: eliminar solo este paquete, icono y limpiar escritorio/carpeta
                        CrashReporter.recordAction("App desinstalada: $packageName")
                        iconCache.removePackage(packageName)
                        repository.handlePackageUninstalled(packageName)
                    }
                }
            }
        }

        override fun onPackageAdded(packageName: String, user: UserHandle) {
            scope.launch {
                syncMutex.withLock {
                    CrashReporter.recordAction("App instalada: $packageName")
                    syncSinglePackage(packageName, user, refreshIcon = true)
                }
            }
        }

        override fun onPackageChanged(packageName: String, user: UserHandle) {
            scope.launch {
                syncMutex.withLock {
                    val appInfo = getAppInfoOrNull(packageName)
                    if (appInfo == null) {
                        // Realmente desinstalada
                        CrashReporter.recordAction("App eliminada: $packageName")
                        iconCache.removePackage(packageName)
                        repository.handlePackageUninstalled(packageName)
                    } else if (!appInfo.enabled) {
                        // Congelada con pm disable-user: conservar en frozen_apps, escritorio y carpetas
                        repository.deleteApp(packageName)
                        if (repository.getFrozenApp(packageName) != null) {
                            repository.updateFrozenState(packageName, true)
                        }
                    } else {
                        CrashReporter.recordAction("App actualizada: $packageName")
                        syncSinglePackage(packageName, user, refreshIcon = true)
                    }
                }
            }
        }

        override fun onPackagesAvailable(
            packageNames: Array<out String>,
            user: UserHandle,
            replacing: Boolean
        ) {
            scope.launch { syncAllApps() }
        }

        override fun onPackagesUnavailable(
            packageNames: Array<out String>,
            user: UserHandle,
            replacing: Boolean
        ) {
            scope.launch { syncAllApps() }
        }

        override fun onPackagesSuspended(packageNames: Array<out String>, user: UserHandle) {
            scope.launch {
                syncMutex.withLock {
                    packageNames.forEach { pkg ->
                        repository.updateSuspendedState(pkg, true)
                    }
                }
            }
        }

        override fun onPackagesUnsuspended(packageNames: Array<out String>, user: UserHandle) {
            scope.launch {
                syncMutex.withLock {
                    packageNames.forEach { pkg ->
                        repository.updateSuspendedState(pkg, false)
                    }
                }
            }
        }
    }

    fun start(safeMode: Boolean = CrashReporter.isSafeModeActive) {
        if (!registered) {
            launcherApps.registerCallback(callback)
            registered = true
        }
        scope.launch {
            if (safeMode) {
                // En modo seguro omitimos la precarga masiva de iconos; solo sincronizamos si la BD está vacía
                if (repository.getAllAppsOnce().isEmpty()) {
                    syncAllApps(triggerIconPreload = false)
                }
            } else {
                // Precarga inmediata desde BD si ya existe catálogo, luego sincronización completa
                val cachedList = repository.getUnifiedAppsOnce()
                if (cachedList.isNotEmpty()) {
                    iconCache.preloadAllAtStartup(cachedList.map { it.packageName to it.componentName })
                }
                syncAllApps(triggerIconPreload = true)
            }
        }
    }

    fun stop() {
        if (registered) {
            try {
                launcherApps.unregisterCallback(callback)
            } catch (_: Throwable) {
            }
            registered = false
        }
    }

    fun isPackageReallyInstalled(packageName: String): Boolean {
        return getAppInfoOrNull(packageName) != null
    }

    fun getAppInfoOrNull(packageName: String): ApplicationInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(
                    packageName,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_DISABLED_COMPONENTS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    suspend fun syncAllApps(
        triggerIconPreload: Boolean = !CrashReporter.isSafeModeActive
    ) = syncMutex.withLock {
        val user = Process.myUserHandle()
        val activities = launcherApps.getActivityList(null, user)
            .filter { it.applicationInfo.packageName != context.packageName }

        val existingMap = repository.getAllAppsOnce().associateBy { it.packageName }
        val existingFrozenList = repository.getFrozenAppsOnce()
        val existingFrozenMap = existingFrozenList.associateBy { it.packageName }
        val existingFolders = repository.getFoldersOnce()
        val existingDesktop = repository.getDesktopItemsOnce()
        val isInitialLaunch = existingMap.isEmpty() && existingFolders.isEmpty() && existingDesktop.isEmpty()

        // Limpiar de frozen_apps y escritorio solo si fueron desinstaladas realmente
        for (frozen in existingFrozenList) {
            val info = getAppInfoOrNull(frozen.packageName)
            if (info == null) {
                repository.handlePackageUninstalled(frozen.packageName)
            } else {
                val nowFrozen = !info.enabled || isAppSuspended(info)
                if (frozen.isCurrentlyFrozen != nowFrozen) {
                    repository.updateFrozenState(frozen.packageName, nowFrozen)
                }
            }
        }

        val mergedApps = ArrayList<AppEntryEntity>(activities.size)
        val seenPackages = HashSet<String>(activities.size)
        for ((index, info) in activities.withIndex()) {
            val pkg = info.applicationInfo.packageName
            if (!seenPackages.add(pkg)) continue

            val label = info.label?.toString()?.takeIf { it.isNotBlank() } ?: pkg
            val isSystem = (info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isSuspended = isAppSuspended(info.applicationInfo)
            val compFlat = info.componentName.flattenToString()

            val existing = existingMap[pkg]
            val frozenRecord = existingFrozenMap[pkg]
            if (existing != null) {
                mergedApps.add(
                    existing.copy(
                        label = label,
                        componentName = compFlat,
                        isSystemApp = isSystem,
                        category = info.applicationInfo.category,
                        isSuspended = isSuspended,
                        inSuspendList = existing.inSuspendList || frozenRecord != null,
                        freezeModeOverride = frozenRecord?.freezeMode ?: existing.freezeModeOverride,
                        suspendModeOverride = frozenRecord?.reFreezeRule ?: existing.suspendModeOverride,
                        customDelaySeconds = frozenRecord?.customDelaySeconds ?: existing.customDelaySeconds,
                        keepAliveException = frozenRecord?.keepAliveException ?: existing.keepAliveException
                    )
                )
            } else {
                val initialFolder = frozenRecord?.folderId ?: DesktopItemEntity.NO_FOLDER_ID
                mergedApps.add(
                    AppEntryEntity(
                        packageName = pkg,
                        label = label,
                        componentName = compFlat,
                        isSystemApp = isSystem,
                        folderId = initialFolder,
                        isManualFolder = frozenRecord?.isManualFolder == true,
                        position = frozenRecord?.position ?: index,
                        category = info.applicationInfo.category,
                        isSuspended = isSuspended,
                        inSuspendList = frozenRecord != null,
                        freezeModeOverride = frozenRecord?.freezeMode ?: -1,
                        suspendModeOverride = frozenRecord?.reFreezeRule ?: -1,
                        customDelaySeconds = frozenRecord?.customDelaySeconds ?: 120,
                        keepAliveException = frozenRecord?.keepAliveException ?: false
                    )
                )
            }
        }

        if (mergedApps.isNotEmpty()) {
            repository.upsertApps(mergedApps)
        }

        val activePkgs = mergedApps.map { it.packageName }.toSet()
        for (removedPkg in existingMap.keys) {
            if (!activePkgs.contains(removedPkg)) {
                if (isPackageReallyInstalled(removedPkg)) {
                    repository.deleteApp(removedPkg)
                } else {
                    iconCache.removePackage(removedPkg)
                    repository.handlePackageUninstalled(removedPkg)
                }
            }
        }

        val prefs = prefsRepo?.getSnapshot()
        val cols = prefs?.desktopColumns ?: 4
        val rows = prefs?.desktopRows ?: 6
        val alreadyMigrated = prefs?.desktopGridMigrated ?: false
        if (!alreadyMigrated) {
            repository.migrateV2ToDesktopGridIfNeeded(cols, rows)
            prefsRepo?.setDesktopGridMigrated(true)
        }

        if (triggerIconPreload) {
            val orderedDrawerApps = repository.getUnifiedAppsOnce()
            iconCache.preloadAllAtStartup(
                orderedDrawerApps.map { it.packageName to it.componentName }
            )
        }

        // Recuperación automática si se borraron los datos del launcher o es instalación limpia
        if (isInitialLaunch && existingFrozenList.isEmpty()) {
            val adoptable = findAdoptableDisabledAppsInternal()
            if (adoptable.isNotEmpty()) {
                _recoveryDisabledApps.value = adoptable
            }
        }
    }

    fun dismissRecoveryPrompt() {
        _recoveryDisabledApps.value = emptyList()
    }

    suspend fun findAdoptableDisabledApps(): List<DetectedDisabledApp> = syncMutex.withLock {
        findAdoptableDisabledAppsInternal()
    }

    private suspend fun findAdoptableDisabledAppsInternal(): List<DetectedDisabledApp> {
        val frozenPkgs = repository.getFrozenAppsOnce().map { it.packageName }.toSet()
        val overrides = repository.getAllOverridesOnce().associateBy { it.packageName }
        val blocklist = safetyBlocklist.getDynamicBlocklist()

        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                launcherIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DISABLED_COMPONENTS.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_DISABLED_COMPONENTS)
        }

        val result = ArrayList<DetectedDisabledApp>()
        val seen = HashSet<String>()

        for (ri in resolves) {
            val ai = ri.activityInfo?.applicationInfo ?: continue
            val pkg = ai.packageName
            if (!seen.add(pkg)) continue
            if (pkg == context.packageName) continue
            if (ai.enabled) continue // Solo apps deshabilitadas (enabled == false)
            if (frozenPkgs.contains(pkg)) continue
            if (blocklist.containsKey(pkg)) continue

            val label = try {
                ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                    ?: ai.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                    ?: pkg
            } catch (_: Throwable) {
                pkg
            }

            val comp = "${ri.activityInfo.packageName}/${ri.activityInfo.name}"
            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val classification = classifier.classify(
                AppClassifier.AppMetadata(pkg, label, ai.category),
                overrides
            )

            result.add(
                DetectedDisabledApp(
                    packageName = pkg,
                    label = label,
                    componentName = comp,
                    category = ai.category,
                    isSystemApp = isSystem,
                    folderId = classification.folderId,
                    folderName = classification.folderName
                )
            )
        }

        return result.sortedBy { it.label.lowercase() }
    }

    suspend fun adoptDisabledApps(selected: List<DetectedDisabledApp>): Int = syncMutex.withLock {
        if (selected.isEmpty()) return@withLock 0
        val existingFrozenCount = repository.getFrozenAppsOnce().size
        val prefs = prefsRepo?.getSnapshot()
        val cols = prefs?.desktopColumns ?: 4
        val rows = prefs?.desktopRows ?: 6
        var adopted = 0

        for ((idx, item) in selected.withIndex()) {
            val iconPng = iconCache.exportIconPngBytes(item.packageName, item.componentName)
            repository.upsertFrozenApp(
                FrozenAppEntity(
                    packageName = item.packageName,
                    label = item.label,
                    componentName = item.componentName,
                    iconPng = iconPng,
                    folderId = DesktopItemEntity.NO_FOLDER_ID,
                    isManualFolder = false,
                    position = existingFrozenCount + idx,
                    category = item.category,
                    freezeMode = 0, // Congelar (pm disable-user)
                    reFreezeRule = -1,
                    customDelaySeconds = 120,
                    keepAliveException = false,
                    isSystemApp = item.isSystemApp,
                    isCurrentlyFrozen = true
                )
            )
            repository.placeAppOnDesktop(
                packageName = item.packageName,
                preferredPage = 0,
                cols = cols,
                rows = rows
            )
            adopted++
        }
        CrashReporter.recordAction("Importar apps deshabilitadas: $adopted")
        _recoveryDisabledApps.value = emptyList()
        adopted
    }

    private suspend fun syncSinglePackage(
        packageName: String,
        user: UserHandle,
        refreshIcon: Boolean = true
    ) {
        if (packageName == context.packageName) return
        val activities = launcherApps.getActivityList(packageName, user)
        if (activities.isEmpty()) {
            if (isPackageReallyInstalled(packageName)) {
                // Congelada/deshabilitada: quitar solo de visibles, conservar frozen_apps y escritorio
                repository.deleteApp(packageName)
            } else {
                iconCache.removePackage(packageName)
                repository.handlePackageUninstalled(packageName)
            }
            return
        }

        val info: LauncherActivityInfo = activities.first()
        val label = info.label?.toString()?.takeIf { it.isNotBlank() } ?: packageName
        val isSystem = (info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val isSuspended = isAppSuspended(info.applicationInfo)
        val compFlat = info.componentName.flattenToString()

        val existing = repository.getApp(packageName)
        val frozenRecord = repository.getFrozenApp(packageName)
        if (existing != null && repository.getAllAppsOnce().any { it.packageName == packageName }) {
            repository.upsertApp(
                existing.copy(
                    label = label,
                    componentName = compFlat,
                    isSystemApp = isSystem,
                    category = info.applicationInfo.category,
                    isSuspended = isSuspended
                )
            )
            if (frozenRecord != null && !isSuspended) {
                repository.updateFrozenState(packageName, false)
            }
            if (refreshIcon && !CrashReporter.isSafeModeActive) {
                iconCache.updateSinglePackage(packageName, compFlat)
            }
            return
        }

        val targetFolderId = frozenRecord?.folderId ?: DesktopItemEntity.NO_FOLDER_ID
        repository.upsertApp(
            AppEntryEntity(
                packageName = packageName,
                label = label,
                componentName = compFlat,
                isSystemApp = isSystem,
                folderId = targetFolderId,
                isManualFolder = frozenRecord?.isManualFolder == true,
                position = frozenRecord?.position ?: 0,
                category = info.applicationInfo.category,
                isSuspended = isSuspended,
                inSuspendList = frozenRecord != null,
                freezeModeOverride = frozenRecord?.freezeMode ?: -1,
                suspendModeOverride = frozenRecord?.reFreezeRule ?: -1,
                customDelaySeconds = frozenRecord?.customDelaySeconds ?: 120,
                keepAliveException = frozenRecord?.keepAliveException ?: false
            )
        )
        if (refreshIcon && !CrashReporter.isSafeModeActive) {
            iconCache.updateSinglePackage(packageName, compFlat)
        }
    }

    fun collectMetadataMap(): Map<String, AppClassifier.AppMetadata> {
        val user = Process.myUserHandle()
        val activities = launcherApps.getActivityList(null, user)
        val map = HashMap<String, AppClassifier.AppMetadata>(activities.size)
        for (info in activities) {
            val pkg = info.applicationInfo.packageName
            if (pkg == context.packageName || map.containsKey(pkg)) continue
            map[pkg] = AppClassifier.AppMetadata(
                packageName = pkg,
                label = info.label?.toString()?.takeIf { it.isNotBlank() } ?: pkg,
                androidCategory = info.applicationInfo.category
            )
        }
        return map
    }

    private fun isAppSuspended(appInfo: ApplicationInfo): Boolean {
        val suspendedFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            (appInfo.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
        } else {
            false
        }
        return suspendedFlag || !appInfo.enabled || try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                pm.isPackageSuspended(appInfo.packageName)
            } else {
                false
            }
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
}
