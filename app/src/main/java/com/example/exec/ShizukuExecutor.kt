package com.example.exec

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import com.example.BuildConfig
import com.example.data.prefs.SuspendCommandMethod
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

class ShizukuExecutor(private val context: Context) : CommandExecutor {

    override val id: String = "shizuku"
    override val displayName: String = "Shizuku"

    private val bindMutex = Mutex()

    @Volatile
    private var shellService: IShellService? = null

    @Volatile
    private var pendingDeferred: CompletableDeferred<IShellService?>? = null

    private val binderBridge by lazy {
        DirectPackageBinderBridge(
            serviceBinderProvider = { serviceName ->
                val raw = SystemServiceHelper.getSystemService(serviceName)
                raw?.let { ShizukuBinderWrapper(it) }
            },
            callingPackageProvider = {
                val uid = try {
                    Shizuku.getUid()
                } catch (_: Throwable) {
                    2000
                }
                if (uid == 0) "android" else "com.android.shell"
            }
        )
    }

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context, ShizukuShellUserService::class.java))
            .daemon(false)
            .processNameSuffix("shizuku")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = if (service != null && service.pingBinder()) {
                IShellService.Stub.asInterface(service)
            } else {
                null
            }
            shellService = bound
            pendingDeferred?.complete(bound)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            pendingDeferred?.complete(null)
        }
    }

    fun isShizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        isShizukuRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    override suspend fun isAvailable(): Boolean = withContext(Dispatchers.IO) {
        hasPermission()
    }

    override suspend fun warmup() = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext
        binderBridge.warmup()
        getOrBindService()
        Unit
    }

    fun resetConnections() {
        binderBridge.resetCache()
        shellService = null
    }

    override suspend fun suspendApp(
        packageName: String,
        method: SuspendCommandMethod
    ): CommandResult = withContext(Dispatchers.IO) {
        val guardError = validateAvailability(packageName)
        if (guardError != null) return@withContext guardError

        if (method == SuspendCommandMethod.PM_DISABLE) {
            val disableDirect = binderBridge.setApplicationEnabled(packageName, enabled = false)
            if (disableDirect.isSuccess) {
                val stopDirect = binderBridge.forceStopPackage(packageName)
                if (stopDirect.isFailure) {
                    logDebug("forceStop Binder falló, ejecutando am force-stop vía UserService: ${stopDirect.exceptionOrNull()?.message}")
                    executeShellUserService("force_stop", packageName)
                }
                return@withContext CommandResult.Success(transport = "shizuku_binder")
            }
            logDebug("setApplicationEnabled(false) Binder falló, fallback a UserService shell: ${disableDirect.exceptionOrNull()?.message}")
            return@withContext executeShellUserService("disable", packageName)
        } else {
            val suspendDirect = binderBridge.setPackageSuspended(packageName, suspended = true)
            if (suspendDirect.isSuccess) {
                return@withContext CommandResult.Success(transport = "shizuku_binder")
            }
            logDebug("setPackageSuspended(true) Binder falló, fallback a UserService shell: ${suspendDirect.exceptionOrNull()?.message}")
            return@withContext executeShellUserService("suspend", packageName)
        }
    }

    override suspend fun unsuspendApp(
        packageName: String,
        method: SuspendCommandMethod
    ): CommandResult = withContext(Dispatchers.IO) {
        val guardError = validateAvailability(packageName)
        if (guardError != null) return@withContext guardError

        if (method == SuspendCommandMethod.PM_DISABLE) {
            val enableDirect = binderBridge.setApplicationEnabled(packageName, enabled = true)
            if (enableDirect.isSuccess) {
                return@withContext CommandResult.Success(transport = "shizuku_binder")
            }
            logDebug("setApplicationEnabled(true) Binder falló, fallback a UserService shell: ${enableDirect.exceptionOrNull()?.message}")
            return@withContext executeShellUserService("enable", packageName)
        } else {
            val unsuspendDirect = binderBridge.setPackageSuspended(packageName, suspended = false)
            if (unsuspendDirect.isSuccess) {
                return@withContext CommandResult.Success(transport = "shizuku_binder")
            }
            logDebug("setPackageSuspended(false) Binder falló, fallback a UserService shell: ${unsuspendDirect.exceptionOrNull()?.message}")
            return@withContext executeShellUserService("unsuspend", packageName)
        }
    }

    override suspend fun forceStopPackage(packageName: String): CommandResult = withContext(Dispatchers.IO) {
        val guardError = validateAvailability(packageName)
        if (guardError != null) return@withContext guardError

        val direct = binderBridge.forceStopPackage(packageName)
        if (direct.isSuccess) {
            return@withContext CommandResult.Success(transport = "shizuku_binder")
        }
        executeShellUserService("force_stop", packageName)
    }

    override suspend fun readActiveUserProcessesPss(): CommandResult = withContext(Dispatchers.IO) {
        if (!isShizukuRunning()) {
            return@withContext CommandResult.Failure("Shizuku no está en ejecución.", missingPrivilege = true)
        }
        if (!hasPermission()) {
            return@withContext CommandResult.Failure(
                "Falta permiso de Shizuku. Concédelo desde Ajustes.",
                missingPrivilege = true
            )
        }
        withTimeoutOrNull(3500L) {
            executeShellUserService("active_processes", CommandExecutor.INTERNAL_QUERY_TOKEN)
        } ?: CommandResult.Failure("Tiempo agotado al leer procesos activos en Shizuku.")
    }

    override suspend fun setComponentEnabled(
        packageName: String,
        receiverClass: String,
        enabled: Boolean
    ): CommandResult = withContext(Dispatchers.IO) {
        val guardError = validateAvailability(packageName)
        if (guardError != null) return@withContext guardError

        val fullClass = if (receiverClass.startsWith(".")) "$packageName$receiverClass" else receiverClass
        val flattened = "$packageName/$fullClass"
        if (!CommandExecutor.isValidComponentFlattened(flattened)) {
            return@withContext CommandResult.Failure("Componente inválido: $flattened")
        }
        val direct = binderBridge.setComponentEnabled(packageName, fullClass, enabled = enabled)
        if (direct.isSuccess) {
            return@withContext CommandResult.Success(transport = "shizuku_binder")
        }
        val action = if (enabled) "enable_component" else "disable_component"
        executeShellUserService(action, flattened)
    }

    override suspend fun executeControlAction(
        action: String,
        argument: String
    ): CommandResult = withContext(Dispatchers.IO) {
        if (!CommandExecutor.isValidControlAction(action, argument)) {
            return@withContext CommandResult.Failure("Acción de control inválida: $action")
        }
        if (!isShizukuRunning()) {
            return@withContext CommandResult.Failure("Shizuku no está en ejecución.", missingPrivilege = true)
        }
        if (!hasPermission()) {
            return@withContext CommandResult.Failure(
                "Falta permiso de Shizuku. Concédelo desde Ajustes.",
                missingPrivilege = true
            )
        }
        executeShellUserService(action, argument)
    }

    override suspend fun readPackagePssKb(packageName: String): Long? = withContext(Dispatchers.IO) {
        if (!CommandExecutor.isValidPackageName(packageName) || !hasPermission()) {
            return@withContext null
        }
        withTimeoutOrNull(450L) {
            when (val res = executeShellUserService("pss", packageName)) {
                is CommandResult.Success -> res.output.trim().toLongOrNull()?.takeIf { it > 0L }
                is CommandResult.Failure -> null
            }
        }
    }

    private fun validateAvailability(packageName: String): CommandResult.Failure? {
        if (!CommandExecutor.isValidPackageName(packageName)) {
            return CommandResult.Failure("Nombre de paquete inválido: $packageName")
        }
        if (!isShizukuRunning()) {
            return CommandResult.Failure(
                "Shizuku no está en ejecución.",
                missingPrivilege = true
            )
        }
        if (!hasPermission()) {
            return CommandResult.Failure(
                "Falta permiso de Shizuku. Concédelo desde Ajustes.",
                missingPrivilege = true
            )
        }
        return null
    }

    private suspend fun executeShellUserService(action: String, packageName: String): CommandResult {
        val service = getOrBindService()
            ?: return CommandResult.Failure(
                "No se pudo conectar con Shizuku UserService.",
                missingPrivilege = true
            )

        return try {
            val raw = service.runPackageCommand(action, packageName)
            if (raw.startsWith("OK:")) {
                CommandResult.Success(
                    output = raw.removePrefix("OK:"),
                    transport = "shizuku_shell_fallback"
                )
            } else {
                CommandResult.Failure(raw.removePrefix("ERR:"))
            }
        } catch (t: Throwable) {
            shellService = null
            CommandResult.Failure("Error de comunicación con Shizuku: ${t.message}")
        }
    }

    private suspend fun getOrBindService(): IShellService? = bindMutex.withLock {
        val existing = shellService
        if (existing != null && existing.asBinder().isBinderAlive) {
            return@withLock existing
        }
        val deferred = CompletableDeferred<IShellService?>()
        pendingDeferred = deferred
        withContext(Dispatchers.Main) {
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            } catch (_: Throwable) {
                deferred.complete(null)
            }
        }
        val result = withTimeoutOrNull(4500L) { deferred.await() }
        pendingDeferred = null
        result
    }

    fun unbind() {
        try {
            if (shellService != null) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
                shellService = null
            }
        } catch (_: Throwable) {
        }
        binderBridge.resetCache()
    }

    private fun logDebug(msg: String) {
        if (BuildConfig.DEBUG) {
            Log.d("FrostTiming", msg)
        }
    }
}
