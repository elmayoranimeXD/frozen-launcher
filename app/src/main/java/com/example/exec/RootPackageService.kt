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
            if (action == "disable_component" || action == "enable_component") {
                if (!CommandExecutor.isValidComponentFlattened(packageName)) {
                    return "ERR:Componente inválido"
                }
                val slash = packageName.indexOf('/')
                val pkg = packageName.substring(0, slash)
                val cls = packageName.substring(slash + 1)
                val enable = action == "enable_component"
                val direct = binderBridge.setComponentEnabled(pkg, cls, enabled = enable)
                return if (direct.isSuccess) {
                    "OK:BINDER:${if (enable) "component_enabled" else "component_disabled"}"
                } else {
                    val pmCmd = if (enable) "enable" else "disable"
                    runShellFallback("pm", pmCmd, "$pkg/$cls")
                }
            }

            if (action == "active_processes") {
                return readAllActiveProcessesPss()
            }

            if (CommandExecutor.isValidControlAction(action, packageName)) {
                return runControlCommand(action, packageName)
            }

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
                "force_stop" -> {
                    val direct = binderBridge.forceStopPackage(packageName)
                    if (direct.isSuccess) {
                        "OK:BINDER:force_stopped"
                    } else {
                        runShellFallback("am", "force-stop", packageName)
                    }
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

    private fun readAllActiveProcessesPss(): String {
        val sb = StringBuilder()
        var needsDumpsysFallback = false
        var scannedCount = 0
        val procDirs = java.io.File("/proc").listFiles()
        if (procDirs != null) {
            for (dir in procDirs) {
                val pid = dir.name.toIntOrNull() ?: continue
                val cmdline = try {
                    java.io.File(dir, "cmdline").readText().substringBefore('\u0000').trim()
                } catch (_: Throwable) {
                    continue
                }
                val basePkg = cmdline.substringBefore(':')
                if (basePkg.isEmpty() || !basePkg.contains('.') || basePkg.startsWith("/")) continue
                scannedCount++
                val rollupFile = java.io.File(dir, "smaps_rollup")
                val rollupContent = try {
                    if (rollupFile.canRead()) rollupFile.readText() else ""
                } catch (_: Throwable) {
                    ""
                }
                val pssKb = com.example.monitor.SystemTelemetryProvider.parseSmapsRollupPssKb(rollupContent)
                if (pssKb == null) {
                    needsDumpsysFallback = true
                }
                sb.append(basePkg).append('|').append(pid).append('|').append(pssKb ?: 0L).append('\n')
            }
        }
        if (scannedCount == 0 || needsDumpsysFallback) {
            val dumpRes = runShellFallback("dumpsys", "meminfo")
            if (dumpRes.startsWith("OK:SHELL:")) {
                val parsed = com.example.monitor.SystemTelemetryProvider
                    .parseDumpsysMeminfoByProcessOutput(dumpRes.removePrefix("OK:SHELL:"))
                if (scannedCount == 0 && parsed.isNotEmpty()) {
                    parsed.forEach { (pkg, kb) ->
                        sb.append(pkg).append("|0|").append(kb).append('\n')
                    }
                } else if (parsed.isNotEmpty()) {
                    // Completar procesos cuya lectura directa de smaps_rollup devolvió 0
                    val updated = StringBuilder()
                    val covered = HashSet<String>()
                    for (line in sb.toString().lineSequence()) {
                        if (line.isBlank()) continue
                        val parts = line.split('|')
                        val pkg = parts.getOrNull(0).orEmpty()
                        val pid = parts.getOrNull(1).orEmpty()
                        val kb = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                        if (kb > 0L) {
                            covered.add(pkg)
                            updated.append(line).append('\n')
                        } else if (covered.add(pkg)) {
                            updated.append(pkg).append('|').append(pid).append('|').append(parsed[pkg] ?: 0L).append('\n')
                        }
                    }
                    return "OK:$updated"
                }
            }
        }
        return "OK:$sb"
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

    private fun runControlCommand(action: String, arg: String): String {
        return when (action) {
            CommandExecutor.ACTION_CONTROL_WIFI -> runShellFallback("svc", "wifi", arg)
            CommandExecutor.ACTION_CONTROL_DATA -> runShellFallback("svc", "data", arg)
            CommandExecutor.ACTION_CONTROL_BLUETOOTH -> {
                val primary = runShellFallback("cmd", "bluetooth_manager", arg)
                if (primary.startsWith("OK:")) primary else runShellFallback("svc", "bluetooth", arg)
            }
            CommandExecutor.ACTION_CONTROL_BRIGHTNESS -> {
                val level = arg.toIntOrNull()?.coerceIn(0, 255)?.toString() ?: return "ERR:Brillo inválido"
                runShellFallback("settings", "put", "system", "screen_brightness_mode", "0")
                runShellFallback("settings", "put", "system", "screen_brightness", level)
            }
            else -> "ERR:Acción de control no permitida"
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
