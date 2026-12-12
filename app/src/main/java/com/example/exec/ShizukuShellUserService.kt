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
