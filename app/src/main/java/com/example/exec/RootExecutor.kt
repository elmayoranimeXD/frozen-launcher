package com.example.exec

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.example.data.prefs.SuspendCommandMethod
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class RootExecutor(private val context: Context) : CommandExecutor {

    override val id: String = "root"
    override val displayName: String = "Root (libsu)"

    private val bindMutex = Mutex()

    @Volatile
    private var rootService: IShellService? = null

    @Volatile
    private var pendingDeferred: CompletableDeferred<IShellService?>? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = if (service != null && service.pingBinder()) {
                IShellService.Stub.asInterface(service)
            } else {
                null
            }
            rootService = bound
            pendingDeferred?.complete(bound)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            rootService = null
            pendingDeferred?.complete(null)
        }
    }

    override suspend fun isAvailable(): Boolean = withContext(Dispatchers.IO) {
        try {
            Shell.getShell().isRoot
        } catch (_: Throwable) {
            false
        }
    }

    override suspend fun warmup() {
        if (!isAvailable()) return
        getOrBindRootService()
    }

    override suspend fun suspendApp(
        packageName: String,
        method: SuspendCommandMethod
    ): CommandResult {
        val action = if (method == SuspendCommandMethod.PM_DISABLE) "disable" else "suspend"
        val fallbackCmds = if (method == SuspendCommandMethod.PM_DISABLE) {
            arrayOf("pm disable-user --user 0 $packageName", "am force-stop $packageName")
        } else {
            arrayOf("pm suspend $packageName")
        }
        return executeAction(action, packageName, *fallbackCmds)
    }

    override suspend fun unsuspendApp(
        packageName: String,
        method: SuspendCommandMethod
    ): CommandResult {
        val action = if (method == SuspendCommandMethod.PM_DISABLE) "enable" else "unsuspend"
        val fallbackCmd = if (method == SuspendCommandMethod.PM_DISABLE) {
            "pm enable $packageName"
        } else {
            "pm unsuspend $packageName"
        }
        return executeAction(action, packageName, fallbackCmd)
    }

    override suspend fun readPackagePssKb(packageName: String): Long? = withContext(Dispatchers.IO) {
        if (!CommandExecutor.isValidPackageName(packageName)) return@withContext null
        withTimeoutOrNull(450L) {
            val service = getOrBindRootService() ?: return@withTimeoutOrNull null
            try {
                val raw = service.runPackageCommand("pss", packageName)
                if (raw.startsWith("OK:")) {
                    raw.removePrefix("OK:").trim().toLongOrNull()?.takeIf { it > 0L }
                } else {
                    null
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    private suspend fun executeAction(
        action: String,
        packageName: String,
        vararg fallbackCmds: String
    ): CommandResult = withContext(Dispatchers.IO) {
        if (!CommandExecutor.isValidPackageName(packageName)) {
            return@withContext CommandResult.Failure("Nombre de paquete inválido: $packageName")
        }

        val service = getOrBindRootService()
        if (service != null) {
            try {
                val raw = service.runPackageCommand(action, packageName)
                if (raw.startsWith("OK:")) {
                    val payload = raw.removePrefix("OK:")
                    val transport = if (payload.startsWith("BINDER:")) {
                        "root_service_binder"
                    } else {
                        "root_service_shell"
                    }
                    return@withContext CommandResult.Success(
                        output = payload,
                        transport = transport
                    )
                }
            } catch (_: Throwable) {
                rootService = null
            }
        }

        runRootShellFallback(packageName, *fallbackCmds)
    }

    private suspend fun getOrBindRootService(): IShellService? = bindMutex.withLock {
        val existing = rootService
        if (existing != null && existing.asBinder().isBinderAlive) {
            return@withLock existing
        }
        val isRoot = try {
            Shell.getShell().isRoot
        } catch (_: Throwable) {
            false
        }
        if (!isRoot) return@withLock null

        val deferred = CompletableDeferred<IShellService?>()
        pendingDeferred = deferred
        withContext(Dispatchers.Main) {
            try {
                RootService.bind(
                    Intent(context, RootPackageService::class.java),
                    serviceConnection
                )
            } catch (_: Throwable) {
                deferred.complete(null)
            }
        }
        val result = withTimeoutOrNull(2500L) { deferred.await() }
        pendingDeferred = null
        result
    }

    private fun runRootShellFallback(packageName: String, vararg cmds: String): CommandResult {
        return try {
            val shell = Shell.getShell()
            if (!shell.isRoot) {
                CommandResult.Failure(
                    "Acceso Root no concedido.",
                    missingPrivilege = true
                )
            } else {
                val result = Shell.cmd(*cmds).exec()
                if (result.isSuccess) {
                    CommandResult.Success(
                        output = result.out.joinToString("\n"),
                        transport = "root_shell_fallback"
                    )
                } else {
                    val errMsg = (result.err + result.out).joinToString(" ").trim()
                    CommandResult.Failure(
                        errMsg.ifBlank { "El comando Root falló (código ${result.code})" }
                    )
                }
            }
        } catch (t: Throwable) {
            CommandResult.Failure(
                "Error al ejecutar comando Root: ${t.message}",
                missingPrivilege = true
            )
        }
    }
}
