package com.example.exec

import android.annotation.SuppressLint
import android.content.Intent
import android.os.IBinder
import androidx.annotation.Keep
import com.topjohnwu.superuser.ipc.RootService
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Method

/**
 * Servicio persistente de libsu ejecutado como UID 0 (root).
 * Llama directamente a IPackageManager e IActivityManager vía Binder sin crear procesos `pm`/`am`,
 * con alternativa automática a comandos shell si alguna ROM bloquea la interfaz Binder.
 */
@Keep
class RootPackageService : RootService() {

    private var serviceManagerGetService: Method? = null

    private val binderBridge by lazy {
        DirectPackageBinderBridge(
            serviceBinderProvider = { name -> getSystemServiceBinder(name) },
            callingPackageProvider = { "android" }
        )
    }

    override fun onCreate() {
        super.onCreate()
        DirectPackageBinderBridge.ensureHiddenApiExemptions()
        binderBridge.warmup()
    }

    override fun onBind(intent: Intent): IBinder = object : IShellService.Stub() {
        override fun destroy() {
            stopSelf()
        }

        override fun runPackageCommand(action: String, packageName: String): String {
            if (!CommandExecutor.isValidPackageName(packageName)) {
                return "ERR:Paquete inválido"
            }

            return when (action) {
                "enable" -> {
                    val direct = binderBridge.setApplicationEnabled(packageName, enabled = true)
                    if (direct.isSuccess) {
                        "OK:BINDER:enabled"
                    } else {
                        runShellFallback("pm", "enable", packageName)
                    }
                }
                "disable" -> {
                    val direct = binderBridge.setApplicationEnabled(packageName, enabled = false)
                    val disableResult = if (direct.isSuccess) {
                        "OK:BINDER:disabled"
                    } else {
                        runShellFallback("pm", "disable-user", "--user", "0", packageName)
                    }
                    if (disableResult.startsWith("OK:")) {
                        val stopDirect = binderBridge.forceStopPackage(packageName)
                        if (stopDirect.isFailure) {
                            runShellFallback("am", "force-stop", packageName)
                        }
                    }
                    disableResult
                }
                "suspend" -> {
                    val direct = binderBridge.setPackageSuspended(packageName, suspended = true)
                    if (direct.isSuccess) {
                        "OK:BINDER:suspended"
                    } else {
                        runShellFallback("pm", "suspend", packageName)
                    }
                }
                "unsuspend" -> {
                    val direct = binderBridge.setPackageSuspended(packageName, suspended = false)
                    if (direct.isSuccess) {
                        "OK:BINDER:unsuspended"
                    } else {
                        runShellFallback("pm", "unsuspend", packageName)
                    }
                }
                "pss" -> readPackagePssKb(packageName)
                else -> "ERR:Acción no permitida"
            }
        }
    }

    private fun readPackagePssKb(packageName: String): String {
        val pids = findPidsForPackage(packageName)
        if (pids.isNotEmpty()) {
            var sumKb = 0L
            for (pid in pids) {
                val rollupFile = java.io.File("/proc/$pid/smaps_rollup")
                val content = try {
                    if (rollupFile.canRead()) rollupFile.readText() else ""
                } catch (_: Throwable) {
                    ""
                }
                val pss = com.example.monitor.SystemTelemetryProvider.parseSmapsRollupPssKb(content)
                if (pss != null) {
                    sumKb += pss
                }
            }
            if (sumKb > 0L) {
                return "OK:$sumKb"
            }
        }
        val dumpRes = runShellFallback("dumpsys", "meminfo", packageName)
        if (dumpRes.startsWith("OK:SHELL:")) {
            val kb = com.example.monitor.SystemTelemetryProvider.parseDumpsysMeminfoTotalPssKb(
                dumpRes.removePrefix("OK:SHELL:")
            )
            if (kb != null && kb > 0L) {
                return "OK:$kb"
            }
        }
        return "OK:0"
    }

    private fun findPidsForPackage(packageName: String): List<Int> {
        val out = ArrayList<Int>(4)
        val pidof = runShellFallback("pidof", packageName)
        if (pidof.startsWith("OK:SHELL:")) {
            val tokens = pidof.removePrefix("OK:SHELL:").trim().split(Regex("\\s+"))
            for (tok in tokens) {
                tok.toIntOrNull()?.takeIf { it > 0 }?.let { out.add(it) }
            }
            if (out.isNotEmpty()) return out
        }
        val procDirs = java.io.File("/proc").listFiles() ?: return out
        for (dir in procDirs) {
            val pid = dir.name.toIntOrNull() ?: continue
            val cmdline = try {
                java.io.File(dir, "cmdline").readText().substringBefore('\u0000').trim()
            } catch (_: Throwable) {
                continue
            }
            if (cmdline == packageName || cmdline.startsWith("$packageName:")) {
                out.add(pid)
            }
        }
        return out
    }

    @SuppressLint("PrivateApi")
    private fun getSystemServiceBinder(name: String): IBinder? {
        return try {
            val method = serviceManagerGetService ?: Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .also { serviceManagerGetService = it }
            method.invoke(null, name) as? IBinder
        } catch (_: Throwable) {
            null
        }
    }

    private fun runShellFallback(vararg args: String): String {
        return try {
            val process = ProcessBuilder(*args)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use {
                it.readText().trim()
            }
            val code = process.waitFor()
            if (code == 0) {
                "OK:SHELL:$output"
            } else {
                "ERR:Código $code - $output"
            }
        } catch (t: Throwable) {
            "ERR:${t.message ?: "Error desconocido"}"
        }
    }
}
