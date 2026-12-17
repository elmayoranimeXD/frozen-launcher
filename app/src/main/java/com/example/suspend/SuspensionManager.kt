package com.example.suspend

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import com.example.cache.AppIconCache
import com.example.crash.CrashReporter
import com.example.data.db.AppEntryEntity
import com.example.data.db.FrozenAppEntity
import com.example.data.db.LauncherRepository
import com.example.data.prefs.DefaultSuspendTiming
import com.example.data.prefs.FrostPreferences
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ScreenOffSuspendTiming
import com.example.data.prefs.SuspendCommandMethod
import com.example.exec.CommandExecutorManager
import com.example.exec.CommandResult
import com.example.monitor.AppPackageMonitor
import com.example.util.LaunchTimingLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

data class UnsuspendAllResult(
    val attempted: Int,
    val succeeded: Int,
    val errorMessage: String? = null
)

class SuspensionManager(
    private val context: Context,
    private val repository: LauncherRepository,
    private val prefsRepo: PreferencesRepository,
    private val executorManager: CommandExecutorManager,
    val safetyBlocklist: SafetyBlocklist,
    private val alarmScheduler: ExactAlarmScheduler,
    private val iconCache: AppIconCache,
    private val packageMonitorProvider: () -> AppPackageMonitor,
    private val onAppLaunched: ((String) -> Unit)? = null
) {

    companion object {
        private const val RETRY_LAUNCH_INTERVAL_MS = 60L
        private const val RETRY_LAUNCH_MAX_MS = 1800L
    }

    private val pm: PackageManager = context.packageManager
    private val backgroundScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CrashReporter.coroutineExceptionHandler
    )

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _launchingLabel = MutableStateFlow<String?>(null)
    val launchingLabel: StateFlow<String?> = _launchingLabel.asStateFlow()

    private val screenOffGeneration = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingScreenOffRunnable: Runnable? = null

    fun resolveEffectiveMethod(app: AppEntryEntity?, prefs: FrostPreferences): SuspendCommandMethod {
        return when (app?.freezeModeOverride) {
            0 -> SuspendCommandMethod.PM_DISABLE
            1 -> SuspendCommandMethod.PM_SUSPEND
            else -> prefs.suspendCommandMethod
        }
    }

    private fun resolveEffectiveMethodFromOverride(
        freezeModeOverride: Int,
        prefs: FrostPreferences
    ): SuspendCommandMethod {
        return when (freezeModeOverride) {
            0 -> SuspendCommandMethod.PM_DISABLE
            1 -> SuspendCommandMethod.PM_SUSPEND
            else -> prefs.suspendCommandMethod
        }
    }

    suspend fun suspendAppNow(packageName: String): CommandResult {
        if (safetyBlocklist.isProtected(packageName)) {
            val reason = safetyBlocklist.getReason(packageName) ?: "Protegida"
            val msg = "Bloqueada por seguridad ($reason): $packageName"
            _messages.tryEmit(msg)
            return CommandResult.Failure(msg)
        }

        val app = repository.getApp(packageName)
        val existingFrozen = repository.getFrozenApp(packageName)
        val prefs = prefsRepo.getSnapshot()
        val resolvedAppInfo = try {
            pm.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
        } catch (_: Throwable) {
            null
        }
        val isSys = app?.isSystemApp ?: existingFrozen?.isSystemApp ?: (
            resolvedAppInfo != null &&
                (resolvedAppInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (resolvedAppInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            )
        if (isSys && !prefs.allowSystemAppsInSuspendList) {
            val msg = "Activa 'Permitir añadir apps de sistema' en Ajustes para congelar/suspender apps del sistema."
            _messages.tryEmit(msg)
            return CommandResult.Failure(msg)
        }

        val effectiveMethod = resolveEffectiveMethod(app, prefs)
        val modeCode = if (effectiveMethod == SuspendCommandMethod.PM_DISABLE) 0 else 1

        // 1. Guardar nombre e icono reducido en caché local ANTES de ejecutar el comando
        val pmLabel = try {
            resolvedAppInfo?.let { pm.getApplicationLabel(it).toString() }
        } catch (_: Throwable) {
            null
        }
        val label = app?.label ?: existingFrozen?.label ?: pmLabel ?: packageName
        val componentName = app?.componentName ?: existingFrozen?.componentName ?: ""
        val savedIconBytes = existingFrozen?.iconPng
            ?: iconCache.exportIconPngBytes(packageName, componentName)

        val frozenEntity = FrozenAppEntity(
            packageName = packageName,
            label = label,
            componentName = componentName,
            iconPng = savedIconBytes,
            folderId = app?.folderId ?: existingFrozen?.folderId ?: "otros",
            isManualFolder = app?.isManualFolder ?: existingFrozen?.isManualFolder ?: false,
            position = app?.position ?: existingFrozen?.position ?: 0,
            category = app?.category ?: existingFrozen?.category ?: ApplicationInfo.CATEGORY_UNDEFINED,
            freezeMode = modeCode,
            reFreezeRule = app?.suspendModeOverride ?: existingFrozen?.reFreezeRule ?: -1,
            customDelaySeconds = app?.customDelaySeconds ?: existingFrozen?.customDelaySeconds ?: 120,
            keepAliveException = app?.keepAliveException ?: existingFrozen?.keepAliveException ?: false,
            isSystemApp = isSys,
            isCurrentlyFrozen = true,
            frozenAt = System.currentTimeMillis()
        )
        repository.upsertFrozenApp(frozenEntity)

        // 2. Leer PSS del paquete ANTES de detenerlo (solo con Root o Shizuku) y ejecutar comando
        val executor = executorManager.resolveExecutor()
        val hasPrivilegedExecutor = executor.id == "root" || executor.id == "shizuku"
        val preStopPssKb = if (hasPrivilegedExecutor) {
            executor.readPackagePssKb(packageName)
        } else {
            null
        }
        val result = executor.suspendApp(packageName, effectiveMethod)
        when (result) {
            is CommandResult.Success -> {
                CrashReporter.recordAction("Congelar/suspender app ($modeCode): $packageName")
                if (hasPrivilegedExecutor && preStopPssKb != null && preStopPssKb > 0L) {
                    val todayKey = com.example.monitor.SystemTelemetryProvider.todayDateKey()
                    prefsRepo.addDailyFreedRamKb(
                        deltaKb = preStopPssKb,
                        todayDateKey = todayKey
                    )
                    repository.addDailyFreedRamKb(todayKey, preStopPssKb)
                }
                repository.updateSuspendedState(packageName, true)
                repository.updateFrozenState(packageName, true)
                repository.setInSuspendList(packageName, true)
                alarmScheduler.cancel(packageName)
                repository.deletePendingSuspend(packageName)
            }
            is CommandResult.Failure -> {
                if (existingFrozen == null) {
                    repository.deleteFrozenApp(packageName)
                } else {
                    repository.updateFrozenState(packageName, existingFrozen.isCurrentlyFrozen)
                }
                _messages.tryEmit(result.reason)
            }
        }
        return result
    }

    /**
     * Congela y detiene (force-stop) una app activa desde el Centro de optimización,
     * asegurando el cierre completo del proceso incluso si el método configurado es pm suspend.
     */
    suspend fun freezeActiveAppNow(packageName: String, knownPssKb: Long = 0L): CommandResult {
        if (safetyBlocklist.isProtected(packageName)) {
            val reason = safetyBlocklist.getReason(packageName) ?: "Protegida"
            return CommandResult.Failure("Bloqueada por seguridad ($reason): $packageName")
        }
        val prefs = prefsRepo.getSnapshot()
        val app = repository.getApp(packageName)
        val effectiveMethod = resolveEffectiveMethod(app, prefs)
        val todayKey = com.example.monitor.SystemTelemetryProvider.todayDateKey()
        val snapBefore = prefsRepo.getSnapshot()
        val todayBefore = if (snapBefore.dailyFreedRamDate == todayKey) snapBefore.dailyFreedRamKb else 0L
        val result = suspendAppNow(packageName)
        if (result is CommandResult.Success) {
            val executor = executorManager.resolveExecutor()
            if (effectiveMethod == SuspendCommandMethod.PM_SUSPEND) {
                executor.forceStopPackage(packageName)
            }
            val snapAfter = prefsRepo.getSnapshot()
            val todayAfter = if (snapAfter.dailyFreedRamDate == todayKey) snapAfter.dailyFreedRamKb else 0L
            // Si readPackagePssKb puntual expiró o devolvió null, usar el PSS ya medido de la lista activa
            if (todayAfter == todayBefore && knownPssKb > 0L) {
                prefsRepo.addDailyFreedRamKb(knownPssKb, todayKey)
                repository.addDailyFreedRamKb(todayKey, knownPssKb)
            }
        }
        return result
    }

    /**
     * Congela de inmediato todas las apps de la lista de congelado que actualmente estén descongeladas.
     */
    suspend fun freezeUnfrozenSuspendListAppsNow(): UnsuspendAllResult {
        val prefs = prefsRepo.getSnapshot()
        val suspendListApps = repository.getSuspendListAppsOnce()
        val frozenTable = repository.getFrozenAppsOnce().associateBy { it.packageName }
        val monitor = packageMonitorProvider()

        val targets = ArrayList<String>()
        val seen = HashSet<String>()
        for (app in suspendListApps) {
            if (!seen.add(app.packageName)) continue
            if (safetyBlocklist.isProtected(app.packageName)) continue
            if (app.isSystemApp && !prefs.allowSystemAppsInSuspendList) continue
            val isFrozenLive = isPackageFrozenLive(monitor, app.packageName, app.isSuspended, frozenTable[app.packageName]?.isCurrentlyFrozen)
            if (!isFrozenLive) {
                targets.add(app.packageName)
            }
        }
        for ((pkg, frozen) in frozenTable) {
            if (!seen.add(pkg)) continue
            if (safetyBlocklist.isProtected(pkg)) continue
            if (frozen.isSystemApp && !prefs.allowSystemAppsInSuspendList) continue
            val isFrozenLive = isPackageFrozenLive(monitor, pkg, frozen.isCurrentlyFrozen, frozen.isCurrentlyFrozen)
            if (!isFrozenLive) {
                targets.add(pkg)
            }
        }

        if (targets.isEmpty()) {
            return UnsuspendAllResult(attempted = 0, succeeded = 0)
        }
        var okCount = 0
        var lastError: String? = null
        for (pkg in targets) {
            when (val res = suspendAppNow(pkg)) {
                is CommandResult.Success -> okCount++
                is CommandResult.Failure -> lastError = res.reason
            }
        }
        monitor.syncAllApps()
        return UnsuspendAllResult(
            attempted = targets.size,
            succeeded = okCount,
            errorMessage = lastError
        )
    }

    private fun isPackageFrozenLive(
        monitor: AppPackageMonitor,
        packageName: String,
        appSuspendedFlag: Boolean,
        frozenFlag: Boolean?
    ): Boolean {
        val info = monitor.getAppInfoOrNull(packageName)
        if (info != null) {
            if (!info.enabled) return true
            if ((info.flags and ApplicationInfo.FLAG_SUSPENDED) != 0) return true
            return false
        }
        return appSuspendedFlag || (frozenFlag == true)
    }

    suspend fun unsuspendAppNow(packageName: String): CommandResult {
        val prefs = prefsRepo.getSnapshot()
        val app = repository.getApp(packageName)
        val frozen = repository.getFrozenApp(packageName)
        val effectiveMethod = resolveEffectiveMethod(app, prefs)
        val executor = executorManager.resolveExecutor()

        val appInfo = packageMonitorProvider().getAppInfoOrNull(packageName)
        val methodToUse = if (appInfo != null && !appInfo.enabled) {
            SuspendCommandMethod.PM_DISABLE
        } else {
            effectiveMethod
        }

        val result = executor.unsuspendApp(packageName, methodToUse)
        when (result) {
            is CommandResult.Success -> {
                repository.updateSuspendedState(packageName, false)
                if (frozen != null) {
                    repository.updateFrozenState(packageName, false)
                }
                alarmScheduler.cancel(packageName)
                repository.deletePendingSuspend(packageName)
            }
            is CommandResult.Failure -> {
                _messages.tryEmit(result.reason)
            }
        }
        return result
    }

    suspend fun unfreezePermanently(packageName: String): CommandResult {
        val result = unsuspendAppNow(packageName)
        if (result is CommandResult.Success) {
            CrashReporter.recordAction("Descongelar permanente: $packageName")
            repository.deleteFrozenApp(packageName)
            repository.setInSuspendList(packageName, false)
            alarmScheduler.cancel(packageName)
            repository.deletePendingSuspend(packageName)
            packageMonitorProvider().syncAllApps()
        }
        return result
    }

    suspend fun changeAppMode(packageName: String, newMethod: SuspendCommandMethod) {
        val modeCode = if (newMethod == SuspendCommandMethod.PM_DISABLE) 0 else 1
        repository.setAppFreezeMode(packageName, modeCode)
    }

    /**
     * Apertura optimizada sin sondeo previo:
     * 1) Si está congelada/suspendida, ejecuta directamente setApplicationEnabledSetting / unsuspend
     *    vía Binder (ShizukuBinderWrapper o RootService).
     * 2) Lanza inmediatamente con `getLaunchIntentForPackage` + `startActivity`.
     * 3) Solo si `getLaunchIntentForPackage` devuelve null (PackageManager aún actualizando),
     *    reintenta cada 60 ms hasta un máximo de 1800 ms.
     * 4) Registra tiempos detallados en Debug (`FrostTiming`).
     */
    suspend fun unsuspendAndLaunch(
        packageName: String,
        componentNameFlat: String?,
        knownSuspended: Boolean? = null,
        knownLabel: String? = null,
        knownFreezeModeOverride: Int? = null,
        launchOptionsBundle: Bundle? = null
    ): Boolean {
        val monitor = packageMonitorProvider()
        val appInfo = monitor.getAppInfoOrNull(packageName)
        val isDisabledInPm = appInfo != null && !appInfo.enabled

        val app: AppEntryEntity?
        val frozen: FrozenAppEntity?
        val needsEnable: Boolean

        if (knownSuspended == true || isDisabledInPm) {
            needsEnable = true
            app = null
            frozen = null
        } else if (knownSuspended == false) {
            needsEnable = false
            app = null
            frozen = null
        } else {
            app = repository.getApp(packageName)
            frozen = repository.getFrozenApp(packageName)
            needsEnable = (app?.isSuspended == true) || (frozen?.isCurrentlyFrozen == true)
        }

        val timing = LaunchTimingLogger.start(packageName, wasFrozen = needsEnable)
        val displayLabel = knownLabel ?: app?.label ?: frozen?.label ?: packageName
        CrashReporter.recordAction(
            if (needsEnable) "Descongelar y abrir app: $packageName" else "Abrir app: $packageName"
        )

        if (needsEnable) {
            _launchingLabel.value = displayLabel
            try {
                val prefs = prefsRepo.getSnapshot()
                val overrideMode = knownFreezeModeOverride
                    ?: app?.freezeModeOverride
                    ?: frozen?.freezeMode
                    ?: -1
                val methodToUse = if (isDisabledInPm) {
                    SuspendCommandMethod.PM_DISABLE
                } else {
                    resolveEffectiveMethodFromOverride(overrideMode, prefs)
                }

                val executor = executorManager.resolveExecutor()
                val res = executor.unsuspendApp(packageName, methodToUse)
                when (res) {
                    is CommandResult.Success -> {
                        timing.markEnableDone(res.transport)
                    }
                    is CommandResult.Failure -> {
                        timing.cancel()
                        _messages.tryEmit("No se pudo descongelar $displayLabel: ${res.reason}")
                        return false
                    }
                }
            } finally {
                _launchingLabel.value = null
            }
        } else {
            timing.markEnableDone("already_enabled")
        }

        val launched = launchWithQuickRetry(
            packageName = packageName,
            componentNameFlat = componentNameFlat,
            launchOptionsBundle = launchOptionsBundle,
            timing = timing
        )

        if (launched) {
            // Actualizar Room y alarmas en segundo plano sin retrasar startActivity
            backgroundScope.launch {
                alarmScheduler.cancel(packageName)
                repository.deletePendingSuspend(packageName)
                if (needsEnable) {
                    repository.updateSuspendedState(packageName, false)
                    if (repository.getFrozenApp(packageName) != null) {
                        repository.updateFrozenState(packageName, false)
                    }
                }
                repository.markAppUsed(packageName)
                onAppLaunched?.invoke(packageName)
            }
        } else {
            timing.cancel()
        }

        return launched
    }

    private suspend fun launchWithQuickRetry(
        packageName: String,
        componentNameFlat: String?,
        launchOptionsBundle: Bundle?,
        timing: LaunchTimingLogger.Session
    ): Boolean {
        val deadline = System.currentTimeMillis() + RETRY_LAUNCH_MAX_MS
        var retries = 0

        while (true) {
            val launchIntent = pm.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                timing.markEnabledConfirmed(retries)
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val started = try {
                    context.startActivity(launchIntent, launchOptionsBundle)
                    true
                } catch (_: Throwable) {
                    false
                }
                if (started) {
                    timing.markStartActivityDone()
                    return true
                }
            }

            // Fallback directo por ComponentName si el paquete ya figura como habilitado
            val info = packageMonitorProvider().getAppInfoOrNull(packageName)
            if (info != null && info.enabled && !componentNameFlat.isNullOrBlank()) {
                val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
                val comp = ComponentName.unflattenFromString(componentNameFlat)
                if (launcherApps != null && comp != null) {
                    val startedDirect = try {
                        launcherApps.startMainActivity(
                            comp,
                            Process.myUserHandle(),
                            null,
                            launchOptionsBundle
                        )
                        true
                    } catch (_: Throwable) {
                        false
                    }
                    if (startedDirect) {
                        timing.markEnabledConfirmed(retries)
                        timing.markStartActivityDone()
                        return true
                    }
                }
            }

            if (System.currentTimeMillis() >= deadline) {
                _messages.tryEmit("No se pudo abrir $packageName tras reintentar.")
                return false
            }
            retries++
            delay(RETRY_LAUNCH_INTERVAL_MS)
        }
    }

    suspend fun unsuspendAll(): UnsuspendAllResult {
        val prefs = prefsRepo.getSnapshot()
        val executor = executorManager.resolveExecutor()
        val suspendedApps = repository.getSuspendedAppsOnce()
        val suspendListApps = repository.getSuspendListAppsOnce()
        val frozenApps = repository.getFrozenAppsOnce()

        val targets = (suspendedApps.map { it.packageName } +
            suspendListApps.map { it.packageName } +
            frozenApps.map { it.packageName }).distinct()

        if (targets.isEmpty()) {
            repository.clearAllSuspendedFlags()
            repository.clearAllPendingSuspends()
            return UnsuspendAllResult(attempted = 0, succeeded = 0)
        }

        if (!executor.isAvailable()) {
            val firstTarget = targets.firstOrNull() ?: return UnsuspendAllResult(0, 0)
            val res = executor.unsuspendApp(firstTarget, prefs.suspendCommandMethod)
            val err = (res as? CommandResult.Failure)?.reason
                ?: "Sin Root ni Shizuku disponible para reactivar apps."
            _messages.tryEmit(err)
            return UnsuspendAllResult(attempted = targets.size, succeeded = 0, errorMessage = err)
        }

        var okCount = 0
        var lastError: String? = null
        val monitor = packageMonitorProvider()

        for (pkg in targets) {
            alarmScheduler.cancel(pkg)
            val appInfo = monitor.getAppInfoOrNull(pkg)
            val frozen = frozenApps.firstOrNull { it.packageName == pkg }
            val entry = repository.getApp(pkg)
            val method = when {
                appInfo != null && !appInfo.enabled -> SuspendCommandMethod.PM_DISABLE
                frozen != null -> if (frozen.freezeMode == 1) SuspendCommandMethod.PM_SUSPEND else SuspendCommandMethod.PM_DISABLE
                else -> resolveEffectiveMethod(entry, prefs)
            }
            when (val r = executor.unsuspendApp(pkg, method)) {
                is CommandResult.Success -> {
                    okCount++
                    repository.updateSuspendedState(pkg, false)
                    if (frozen != null) {
                        repository.updateFrozenState(pkg, false)
                    }
                }
                is CommandResult.Failure -> {
                    lastError = r.reason
                }
            }
        }
        repository.clearAllPendingSuspends()
        if (okCount == targets.size) {
            repository.clearAllSuspendedFlags()
        }
        monitor.syncAllApps()
        return UnsuspendAllResult(
            attempted = targets.size,
            succeeded = okCount,
            errorMessage = lastError
        )
    }

    suspend fun onAppEnteredForeground(packageName: String) {
        alarmScheduler.cancel(packageName)
        repository.deletePendingSuspend(packageName)
    }

    suspend fun onAppLeftForeground(leftPackage: String, newForegroundPackage: String) {
        if (safetyBlocklist.isProtected(leftPackage)) return
        val app = repository.getApp(leftPackage) ?: return
        val frozen = repository.getFrozenApp(leftPackage)
        if ((!app.inSuspendList && frozen == null) || app.keepAliveException || app.isSuspended) return

        val prefs = prefsRepo.getSnapshot()
        if (app.isSystemApp && !prefs.allowSystemAppsInSuspendList) return
        if (leftPackage == newForegroundPackage) return

        val effectiveTiming = if (app.suspendModeOverride >= 0) {
            DefaultSuspendTiming.fromCode(app.suspendModeOverride)
        } else {
            prefs.defaultSuspendTiming
        }

        when (effectiveTiming) {
            DefaultSuspendTiming.ON_CLOSE -> {
                suspendAppNow(leftPackage)
            }
            DefaultSuspendTiming.ONE_MINUTE -> {
                val trigger = System.currentTimeMillis() + 60_000L
                repository.savePendingSuspend(leftPackage, trigger)
                alarmScheduler.scheduleSuspend(leftPackage, trigger)
            }
            DefaultSuspendTiming.FIVE_MINUTES -> {
                val trigger = System.currentTimeMillis() + 300_000L
                repository.savePendingSuspend(leftPackage, trigger)
                alarmScheduler.scheduleSuspend(leftPackage, trigger)
            }
            DefaultSuspendTiming.CUSTOM -> {
                val seconds = if (app.suspendModeOverride == DefaultSuspendTiming.CUSTOM.code) {
                    app.customDelaySeconds
                } else {
                    prefs.defaultCustomDelaySeconds
                }.coerceAtLeast(5)
                val trigger = System.currentTimeMillis() + seconds * 1000L
                repository.savePendingSuspend(leftPackage, trigger)
                alarmScheduler.scheduleSuspend(leftPackage, trigger)
            }
            DefaultSuspendTiming.NEVER -> Unit
        }
    }

    suspend fun executeScheduledSuspend(packageName: String) {
        repository.deletePendingSuspend(packageName)
        if (safetyBlocklist.isProtected(packageName)) return
        val app = repository.getApp(packageName) ?: return
        val frozen = repository.getFrozenApp(packageName)
        if ((!app.inSuspendList && frozen == null) || app.keepAliveException || app.isSuspended) return
        suspendAppNow(packageName)
    }

    suspend fun onScreenOff() {
        val prefs = prefsRepo.getSnapshot()
        if (prefs.screenOffSuspendTiming == ScreenOffSuspendTiming.OFF) {
            return
        }
        cancelPendingScreenOffTimers()
        val gen = screenOffGeneration.incrementAndGet()
        if (prefs.screenOffSuspendTiming == ScreenOffSuspendTiming.IMMEDIATE) {
            executeScreenOffSuspend(expectedGen = gen)
            return
        }
        val delayMs = when (prefs.screenOffSuspendTiming) {
            ScreenOffSuspendTiming.ONE_MINUTE -> 60_000L
            ScreenOffSuspendTiming.FIVE_MINUTES -> 300_000L
            ScreenOffSuspendTiming.CUSTOM ->
                prefs.screenOffCustomDelaySeconds.coerceIn(10, 3600) * 1000L
            ScreenOffSuspendTiming.IMMEDIATE -> 0L
            ScreenOffSuspendTiming.OFF -> return
        }
        val triggerAt = System.currentTimeMillis() + delayMs
        alarmScheduler.scheduleScreenOffSuspend(triggerAt, gen)
        val backupRunnable = Runnable {
            backgroundScope.launch {
                executeScreenOffSuspend(expectedGen = gen)
            }
        }
        pendingScreenOffRunnable = backupRunnable
        mainHandler.postDelayed(backupRunnable, delayMs)
    }

    fun onScreenOn() {
        screenOffGeneration.incrementAndGet()
        cancelPendingScreenOffTimers()
    }

    private fun cancelPendingScreenOffTimers() {
        pendingScreenOffRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingScreenOffRunnable = null
        alarmScheduler.cancelScreenOffSuspend()
    }

    suspend fun executeScreenOffSuspend(expectedGen: Long? = null): Int {
        if (expectedGen != null) {
            if (!screenOffGeneration.compareAndSet(expectedGen, expectedGen + 1L)) {
                return 0
            }
        }
        pendingScreenOffRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingScreenOffRunnable = null
        alarmScheduler.cancelScreenOffSuspend()

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerManager?.isInteractive == true) {
            return 0
        }

        val prefs = prefsRepo.getSnapshot()
        if (prefs.screenOffSuspendTiming == ScreenOffSuspendTiming.OFF) {
            return 0
        }

        val candidates = repository.getSuspendListAppsOnce()
        var frozenCount = 0
        for (app in candidates) {
            if (safetyBlocklist.isProtected(app.packageName)) continue
            if (app.keepAliveException || app.isSuspended) continue
            if (app.isSystemApp && !prefs.allowSystemAppsInSuspendList) continue
            val res = suspendAppNow(app.packageName)
            if (res is CommandResult.Success) {
                frozenCount++
            }
        }
        return frozenCount
    }

    suspend fun restoreAfterBoot() {
        val now = System.currentTimeMillis()
        val pending = repository.getPendingSuspendsOnce()
        for (item in pending) {
            if (item.triggerAtMillis <= now) {
                executeScheduledSuspend(item.packageName)
            } else {
                alarmScheduler.scheduleSuspend(item.packageName, item.triggerAtMillis)
            }
        }
    }
}
