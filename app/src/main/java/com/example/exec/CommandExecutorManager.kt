package com.example.exec

import android.content.Context
import com.example.data.prefs.ExecutorPreference
import com.example.data.prefs.PreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

data class ExecutorStatus(
    val activeExecutor: CommandExecutor,
    val rootGranted: Boolean,
    val shizukuRunning: Boolean,
    val shizukuPermissionGranted: Boolean,
    val preference: ExecutorPreference
)

class CommandExecutorManager(
    context: Context,
    private val prefsRepo: PreferencesRepository
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val rootExecutor = RootExecutor(appContext)
    val shizukuExecutor = ShizukuExecutor(appContext)
    private val noneExecutor = NoneExecutor()

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        scope.launch { warmupIfSelected() }
    }

    private val shizukuDeadListener = Shizuku.OnBinderDeadListener {
        shizukuExecutor.resetConnections()
    }

    init {
        try {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
            Shizuku.addBinderDeadListener(shizukuDeadListener)
        } catch (_: Throwable) {
        }
    }

    /**
     * Pre-calienta y mantiene abierta la conexión RootService o Shizuku Binder/UserService
     * desde el inicio del launcher para evitar latencia de arranque al abrir una app congelada.
     */
    fun warmupAsync() {
        scope.launch { warmupIfSelected() }
    }

    suspend fun warmupIfSelected() {
        val status = getStatus()
        status.activeExecutor.warmup()
    }

    @Volatile
    private var lastDetectedPrivileged: Boolean = false

    val hasPrivilegedExecutor: Boolean
        get() {
            val override = overrideExecutorForTest
            if (override != null) {
                return override.id == "root" || override.id == "shizuku"
            }
            return lastDetectedPrivileged
        }

    suspend fun getStatus(): ExecutorStatus {
        val prefs = prefsRepo.getSnapshot()
        val rootOk = rootExecutor.isAvailable()
        val shizukuRunning = shizukuExecutor.isShizukuRunning()
        val shizukuPerm = shizukuExecutor.hasPermission()

        val selected: CommandExecutor = when (prefs.executorPreference) {
            ExecutorPreference.AUTO -> when {
                rootOk -> rootExecutor
                shizukuPerm -> shizukuExecutor
                else -> noneExecutor
            }
            ExecutorPreference.ROOT -> if (rootOk) rootExecutor else NoneExecutor(
                "Modo Root seleccionado manualmente, pero el dispositivo no concedió acceso Root."
            )
            ExecutorPreference.SHIZUKU -> if (shizukuPerm) shizukuExecutor else NoneExecutor(
                if (shizukuRunning) {
                    "Shizuku está activo, pero falta conceder permiso a Frost Launcher."
                } else {
                    "Modo Shizuku seleccionado, pero el servicio Shizuku no está ejecutándose."
                }
            )
            ExecutorPreference.NONE -> NoneExecutor(
                "El motor de suspensión está desactivado (modo Ninguno)."
            )
        }
        lastDetectedPrivileged = selected.id == "root" || selected.id == "shizuku"

        return ExecutorStatus(
            activeExecutor = selected,
            rootGranted = rootOk,
            shizukuRunning = shizukuRunning,
            shizukuPermissionGranted = shizukuPerm,
            preference = prefs.executorPreference
        )
    }

    @androidx.annotation.VisibleForTesting
    internal var overrideExecutorForTest: CommandExecutor? = null

    suspend fun resolveExecutor(): CommandExecutor =
        overrideExecutorForTest ?: getStatus().activeExecutor
}
