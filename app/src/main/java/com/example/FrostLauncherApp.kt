package com.example

import android.app.Application
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import com.example.cache.AppIconCache
import com.example.classifier.LayeredAppClassifier
import com.example.crash.CrashReporter
import com.example.data.db.FrostDatabase
import com.example.data.db.LauncherRepository
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ThemeMode
import com.example.exec.CommandExecutorManager
import com.example.exec.DirectPackageBinderBridge
import com.example.monitor.AppPackageMonitor
import com.example.monitor.BootReceiverManager
import com.example.privacy.PrivacyManager
import com.example.smart.SmartDesktopManager
import com.example.suspend.ExactAlarmScheduler
import com.example.suspend.SafetyBlocklist
import com.example.suspend.ScreenStateMonitor
import com.example.suspend.SuspensionManager
import com.example.theme.ThemeManager
import com.google.android.material.color.DynamicColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class FrostLauncherApp : Application() {

    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CrashReporter.coroutineExceptionHandler
    )

    val database by lazy { FrostDatabase.getInstance(this) }
    val launcherRepository by lazy { LauncherRepository(database.frostDao()) }
    val preferencesRepository by lazy { PreferencesRepository(this) }
    val themeManager by lazy { ThemeManager(this, preferencesRepository) }
    val iconCache by lazy {
        AppIconCache(
            context = this,
            frozenIconBytesLookup = { pkg -> launcherRepository.getFrozenApp(pkg)?.iconPng }
        )
    }
    val classifier by lazy { LayeredAppClassifier(this) }
    val executorManager by lazy { CommandExecutorManager(this, preferencesRepository) }
    val safetyBlocklist by lazy { SafetyBlocklist(this) }
    val alarmScheduler by lazy { ExactAlarmScheduler(this) }
    val smartDesktopManager: SmartDesktopManager by lazy {
        SmartDesktopManager(
            repository = launcherRepository,
            prefsRepo = preferencesRepository
        )
    }
    val suspensionManager: SuspensionManager by lazy {
        SuspensionManager(
            context = this,
            repository = launcherRepository,
            prefsRepo = preferencesRepository,
            executorManager = executorManager,
            safetyBlocklist = safetyBlocklist,
            alarmScheduler = alarmScheduler,
            iconCache = iconCache,
            packageMonitorProvider = { appPackageMonitor },
            onAppLaunched = { pkg -> smartDesktopManager.recordAppLaunch(pkg) }
        )
    }
    val privacyManager: PrivacyManager by lazy {
        PrivacyManager()
    }
    val controlPanelManager: com.example.control.ControlPanelManager by lazy {
        com.example.control.ControlPanelManager(
            context = this,
            executorManager = executorManager
        )
    }
    val screenStateMonitor: ScreenStateMonitor by lazy {
        ScreenStateMonitor(
            context = this,
            suspensionManager = suspensionManager,
            onScreenOffPrivacy = { privacyManager.onScreenOff() }
        )
    }
    val bootReceiverManager: BootReceiverManager by lazy {
        BootReceiverManager(
            context = this,
            repository = launcherRepository,
            executorManager = executorManager,
            safetyBlocklist = safetyBlocklist
        )
    }
    val appPackageMonitor: AppPackageMonitor by lazy {
        AppPackageMonitor(
            context = this,
            repository = launcherRepository,
            classifier = classifier,
            iconCache = iconCache,
            safetyBlocklist = safetyBlocklist,
            prefsRepo = preferencesRepository
        )
    }

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        DirectPackageBinderBridge.ensureHiddenApiExemptions()
        DynamicColors.applyToActivitiesIfAvailable(this)

        // Inicializar ThemeManager temprano para recuperar si el tema previo causó cierre
        themeManager

        appScope.launch {
            preferencesRepository.preferencesFlow
                .map { it.themeMode }
                .distinctUntilChanged()
                .collect { mode ->
                    val nightMode = when (mode) {
                        ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                        ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                        ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
                    }
                    AppCompatDelegate.setDefaultNightMode(nightMode)
                }
        }

        val safeMode = CrashReporter.isSafeModeActive
        if (!safeMode) {
            // Mantener abierta la conexión de RootService o Shizuku desde el arranque del launcher
            appScope.launch {
                preferencesRepository.preferencesFlow
                    .map { it.executorPreference }
                    .distinctUntilChanged()
                    .collect {
                        executorManager.warmupAsync()
                    }
            }
            executorManager.warmupAsync()
            screenStateMonitor.ensureRegistered()
        }

        appPackageMonitor.start(safeMode = safeMode)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        themeManager.onConfigurationChanged(newConfig)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        CrashReporter.recordTrimMemory(level)
    }
}
