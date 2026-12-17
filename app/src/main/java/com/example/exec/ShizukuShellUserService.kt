package com.example.exec

import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

@Keep
class ShizukuShellUserService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun runPackageCommand(action: String, packageName: String): String {
        if (action == "disable_component" || action == "enable_component") {
            if (!CommandExecutor.isValidComponentFlattened(packageName)) {
                return "ERR:Componente inválido"
            }
            val pmCmd = if (action == "enable_component") "enable" else "disable"
            return runSingle(listOf("pm", pmCmd, packageName))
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
            "suspend" -> runSingle(listOf("pm", "suspend", packageName))
            "unsuspend" -> runSingle(listOf("pm", "unsuspend", packageName))
            "disable" -> {
                val disableRes = runSingle(listOf("pm", "disable-user", "--user", "0", packageName))
                if (disableRes.startsWith("OK:")) {
                    runSingle(listOf("am", "force-stop", packageName))
                }
                disableRes
            }
            "force_stop" -> runSingle(listOf("am", "force-stop", packageName))
            "enable" -> runSingle(listOf("pm", "enable", packageName))
            "pss" -> readPackagePssKb(packageName)
            else -> "ERR:Acción no permitida"
        }
    }

    private fun readAllActiveProcessesPss(): String {
        val pssByPkg = LinkedHashMap<String, Long>()
        val pidsByPkg = LinkedHashMap<String, MutableList<Int>>()
        var anyZeroOrMissing = false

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
                val rollupContent = try {
                    java.io.File(dir, "smaps_rollup").readText()
                } catch (_: Throwable) {
                    ""
                }
                val pssKb = com.example.monitor.SystemTelemetryProvider.parseSmapsRollupPssKb(rollupContent)
                if (pssKb == null) {
                    anyZeroOrMissing = true
                }
                pssByPkg[basePkg] = (pssByPkg[basePkg] ?: 0L) + (pssKb ?: 0L)
                pidsByPkg.getOrPut(basePkg) { ArrayList(2) }.add(pid)
            }
        }

        // En Android 13 con UID 2000 (shell), hidepid o SELinux pueden ocultar /proc/<pid>/smaps_rollup;
        // dumpsys meminfo proporciona la tabla completa por proceso como alternativa fiable.
        if (pssByPkg.size < 3 || anyZeroOrMissing) {
            val dumpRes = runSingle(listOf("dumpsys", "meminfo"))
            if (dumpRes.startsWith("OK:")) {
                val parsed = com.example.monitor.SystemTelemetryProvider
                    .parseDumpsysMeminfoByProcessOutput(dumpRes.removePrefix("OK:"))
                for ((pkg, kb) in parsed) {
                    val existing = pssByPkg[pkg] ?: 0L
                    if (existing <= 0L) {
                        pssByPkg[pkg] = kb
                        pidsByPkg.putIfAbsent(pkg, mutableListOf())
                    }
                }
            }
        }

        val sb = StringBuilder()
        for ((pkg, kb) in pssByPkg) {
            val firstPid = pidsByPkg[pkg]?.firstOrNull() ?: 0
            sb.append(pkg).append('|').append(firstPid).append('|').append(kb).append('\n')
        }
        return "OK:$sb"
    }

    private fun readPackagePssKb(packageName: String): String {
        val pidof = runSingle(listOf("pidof", packageName))
        if (pidof.startsWith("OK:")) {
            val pids = pidof.removePrefix("OK:").trim().split(Regex("\\s+"))
                .mapNotNull { it.toIntOrNull() }
                .filter { it > 0 }
            var sumKb = 0L
            for (pid in pids) {
                val content = try {
                    java.io.File("/proc/$pid/smaps_rollup").readText()
                } catch (_: Throwable) {
                    ""
                }
                val pss = com.example.monitor.SystemTelemetryProvider.parseSmapsRollupPssKb(content)
                if (pss != null) sumKb += pss
            }
            if (sumKb > 0L) {
                return "OK:$sumKb"
            }
        }
        val dumpRes = runSingle(listOf("dumpsys", "meminfo", packageName))
        if (dumpRes.startsWith("OK:")) {
            val kb = com.example.monitor.SystemTelemetryProvider.parseDumpsysMeminfoTotalPssKb(
                dumpRes.removePrefix("OK:")
            )
            if (kb != null && kb > 0L) {
                return "OK:$kb"
            }
        }
        return "OK:0"
    }

    private fun runControlCommand(action: String, arg: String): String {
        return when (action) {
            CommandExecutor.ACTION_CONTROL_WIFI -> runSingle(listOf("svc", "wifi", arg))
            CommandExecutor.ACTION_CONTROL_DATA -> runSingle(listOf("svc", "data", arg))
            CommandExecutor.ACTION_CONTROL_BLUETOOTH -> {
                val primary = runSingle(listOf("cmd", "bluetooth_manager", arg))
                if (primary.startsWith("OK:")) primary else runSingle(listOf("svc", "bluetooth", arg))
            }
            CommandExecutor.ACTION_CONTROL_BRIGHTNESS -> {
                val level = arg.toIntOrNull()?.coerceIn(0, 255)?.toString() ?: return "ERR:Brillo inválido"
                runSingle(listOf("settings", "put", "system", "screen_brightness_mode", "0"))
                runSingle(listOf("settings", "put", "system", "screen_brightness", level))
            }
            else -> "ERR:Acción de control no permitida"
        }
    }

    private fun runSingle(cmdArgs: List<String>): String {
        return try {
            val process = ProcessBuilder(cmdArgs)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use {
                it.readText().trim()
            }
            val code = process.waitFor()
            if (code == 0) {
                "OK:$output"
            } else {
                "ERR:Código $code - $output"
            }
        } catch (t: Throwable) {
            "ERR:${t.message ?: "Error desconocido"}"
        }
    }
}
