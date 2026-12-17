package com.example.monitor

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.text.format.DateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.abs

data class BatteryTelemetry(
    val percent: Int = -1,
    val isCharging: Boolean = false,
    val currentMa: Int? = null
) {
    fun formatCurrentMa(): String {
        val ma = currentMa ?: return "—"
        return if (ma > 0) "+$ma mA" else "$ma mA"
    }

    fun formatPercentAndState(): String {
        if (percent < 0) return "—"
        return if (isCharging) "$percent% · Cargando" else "$percent%"
    }
}

data class MemoryTelemetry(
    val freeMb: Long = 0L,
    val totalMb: Long = 0L,
    val freePercent: Int = 0
) {
    fun formatFreeSummary(): String {
        if (totalMb <= 0L) return "—"
        return if (freeMb >= 1024L) {
            String.format(Locale.US, "%.1f GB libres", freeMb / 1024.0)
        } else {
            "$freeMb MB libres"
        }
    }

    fun formatTotalMb(): String {
        if (totalMb <= 0L) return ""
        return if (totalMb >= 1024L) {
            String.format(Locale.US, "/ %.1f GB", totalMb / 1024.0)
        } else {
            "/ $totalMb MB"
        }
    }
}

data class StorageTelemetry(
    val freeBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val freePercent: Int = 0
) {
    fun formatFreeSummary(): String {
        if (totalBytes <= 0L) return "—"
        return "${formatBytes(freeBytes)} libres"
    }

    fun formatTotalSummary(): String {
        if (totalBytes <= 0L) return ""
        return "/ ${formatBytes(totalBytes)}"
    }

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) {
                String.format(Locale.US, "%.1f GB", gb)
            } else {
                val mb = (bytes / (1024L * 1024L)).coerceAtLeast(1L)
                "$mb MB"
            }
        }
    }
}

data class DailyFreedRamPoint(
    val dateKey: String,
    val dayLabel: String,
    val freedKb: Long,
    val isToday: Boolean = false
)

data class ActiveProcessPss(
    val packageName: String,
    val pids: List<Int>,
    val pssKb: Long
)

data class SystemTelemetrySnapshot(
    val timeText: String = "",
    val dateText: String = "",
    val battery: BatteryTelemetry = BatteryTelemetry(),
    val memory: MemoryTelemetry = MemoryTelemetry(),
    val freedRamTodayKb: Long? = null,
    val hasPrivilegedExecutor: Boolean = false,
    val capturedAtMs: Long = 0L
) {
    fun formatFreedRamToday(): String {
        if (!hasPrivilegedExecutor) return "—"
        val kb = freedRamTodayKb ?: return "—"
        return SystemTelemetryProvider.formatKb(kb)
    }
}

object SystemTelemetryProvider {

    private val DATE_KEY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun todayDateKey(): String = LocalDate.now().format(DATE_KEY_FORMATTER)

    fun formatKb(kb: Long): String {
        if (kb <= 0L) return "0 MB"
        val mb = kb / 1024.0
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            "$kb KB"
        }
    }

    /**
     * Normaliza la lectura de `BATTERY_PROPERTY_CURRENT_NOW` (microamperios según API,
     * pero algunos dispositivos reportan directamente en mA).
     * Devuelve `null` si la lectura es 0, inválida (`MIN_VALUE`) o no disponible.
     */
    fun normalizeCurrentNowToMa(rawValue: Long): Int? {
        if (rawValue == 0L ||
            rawValue == Int.MIN_VALUE.toLong() ||
            rawValue == Long.MIN_VALUE
        ) {
            return null
        }
        val ma = if (abs(rawValue) > 10_000L) {
            rawValue / 1000L
        } else {
            rawValue
        }
        if (ma == 0L) return null
        return ma.coerceIn(-25_000L, 25_000L).toInt()
    }

    /**
     * Parsea el campo `Pss:` de `/proc/<pid>/smaps_rollup` en kB.
     */
    fun parseSmapsRollupPssKb(content: String): Long? {
        if (content.isBlank()) return null
        for (line in content.lineSequence()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("Pss:", ignoreCase = true)) {
                val number = trimmed.substring(4).trim()
                    .takeWhile { it.isDigit() }
                    .toLongOrNull()
                if (number != null && number > 0L) return number
            }
        }
        return null
    }

    /**
     * Parsea `TOTAL PSS:` de la salida de `dumpsys meminfo <pkg>` en kB.
     */
    fun parseDumpsysMeminfoTotalPssKb(output: String): Long? {
        if (output.isBlank()) return null
        for (line in output.lineSequence()) {
            val idx = line.indexOf("TOTAL PSS:", ignoreCase = true)
            if (idx >= 0) {
                val after = line.substring(idx + "TOTAL PSS:".length).trimStart()
                val num = after.takeWhile { it.isDigit() }.toLongOrNull()
                if (num != null && num > 0L) return num
            }
            val totalTrim = line.trimStart()
            if (totalTrim.startsWith("TOTAL ")) {
                val num = totalTrim.substringAfter("TOTAL").trimStart()
                    .takeWhile { it.isDigit() }
                    .toLongOrNull()
                if (num != null && num > 0L) return num
            }
        }
        return null
    }

    /**
     * Parsea la salida estructurada `pkg|pid|pssKb` (o `pkg|pssKb`) generada por el servicio
     * privilegiado (Root/Shizuku), agrupa procesos múltiples del mismo paquete sumando su PSS
     * y ordena de mayor a menor memoria.
     */
    fun parseActiveProcessesOutput(
        output: String,
        ignoredPackages: Set<String> = emptySet()
    ): List<ActiveProcessPss> {
        if (output.isBlank()) return emptyList()
        val pssByPkg = LinkedHashMap<String, Long>()
        val pidsByPkg = LinkedHashMap<String, MutableList<Int>>()

        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val parts = line.split('|')
            if (parts.size < 2) continue
            val rawProcName = parts[0].trim()
            val pkg = rawProcName.substringBefore(':').trim()
            if (pkg.isEmpty() || !pkg.contains('.') || pkg.startsWith("/")) continue
            if (ignoredPackages.contains(pkg)) continue

            val pid: Int?
            val pssKb: Long
            if (parts.size >= 3) {
                pid = parts[1].trim().toIntOrNull()
                pssKb = parts[2].trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            } else {
                pid = null
                pssKb = parts[1].trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            }

            pssByPkg[pkg] = (pssByPkg[pkg] ?: 0L) + pssKb
            if (pid != null && pid > 0) {
                val list = pidsByPkg.getOrPut(pkg) { ArrayList(2) }
                if (!list.contains(pid)) list.add(pid)
            } else {
                pidsByPkg.getOrPut(pkg) { ArrayList(1) }
            }
        }

        return pssByPkg.entries
            .map { (pkg, totalPss) ->
                ActiveProcessPss(
                    packageName = pkg,
                    pids = pidsByPkg[pkg].orEmpty(),
                    pssKb = totalPss
                )
            }
            .sortedWith(
                compareByDescending<ActiveProcessPss> { it.pssKb }
                    .thenBy { it.packageName }
            )
    }

    /**
     * Alternativa para parsear la sección `Total PSS by process:` de `dumpsys meminfo`
     * (por ejemplo: `142,350K: com.whatsapp (pid 4120 / activities)`), devolviendo kB por paquete.
     */
    fun parseDumpsysMeminfoByProcessOutput(output: String): Map<String, Long> {
        if (output.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, Long>()
        var inProcessSection = false
        val lineRegex = Regex("""^\s*([\d,]+)\s*[Kk]\s*:\s*([a-zA-Z0-9_.:]+)(?:\s*\(.*)?$""")

        for (rawLine in output.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("Total PSS by process:", ignoreCase = true)) {
                inProcessSection = true
                continue
            }
            if (inProcessSection && (trimmed.isEmpty() || trimmed.startsWith("Total PSS by OOM", ignoreCase = true))) {
                if (result.isNotEmpty()) break
                continue
            }
            val match = lineRegex.find(rawLine) ?: continue
            val kb = match.groupValues[1].replace(",", "").toLongOrNull() ?: continue
            val procName = match.groupValues[2].substringBefore(':').trim()
            if (procName.contains('.') && !procName.startsWith("/")) {
                result[procName] = (result[procName] ?: 0L) + kb
            }
        }
        return result
    }

    fun readBatteryTelemetry(context: Context): BatteryTelemetry {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val intent = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) {
            null
        }

        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val intentPercent = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else -1
        val bmPercent = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..100 } ?: -1
        val percent = if (intentPercent >= 0) intentPercent else bmPercent

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            (bm?.isCharging == true)

        val rawCurrent = try {
            bm?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Long.MIN_VALUE
        } catch (_: Throwable) {
            Long.MIN_VALUE
        }
        val currentMa = normalizeCurrentNowToMa(rawCurrent)
        return BatteryTelemetry(
            percent = percent,
            isCharging = isCharging,
            currentMa = currentMa
        )
    }

    fun readMemoryTelemetry(context: Context): MemoryTelemetry {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return MemoryTelemetry()
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val totalMb = (info.totalMem / (1024L * 1024L)).coerceAtLeast(1L)
        val freeMb = (info.availMem / (1024L * 1024L)).coerceIn(0L, totalMb)
        val freePct = ((freeMb * 100L) / totalMb).toInt().coerceIn(0, 100)
        return MemoryTelemetry(
            freeMb = freeMb,
            totalMb = totalMb,
            freePercent = freePct
        )
    }

    /**
     * Lee el almacenamiento libre y total del dispositivo usando StatFs sin requerir permisos adicionales.
     */
    fun readDeviceStorageStats(context: Context): StorageTelemetry {
        val path = try {
            val dataDir = Environment.getDataDirectory()
            if (dataDir != null && dataDir.exists()) dataDir.absolutePath else context.filesDir.absolutePath
        } catch (_: Throwable) {
            context.filesDir.absolutePath
        }
        return try {
            val stat = StatFs(path)
            val total = stat.totalBytes.coerceAtLeast(1L)
            val free = stat.availableBytes.coerceIn(0L, total)
            val freePct = ((free * 100L) / total).toInt().coerceIn(0, 100)
            StorageTelemetry(
                freeBytes = free,
                totalBytes = total,
                freePercent = freePct
            )
        } catch (_: Throwable) {
            StorageTelemetry()
        }
    }

    fun captureSnapshot(
        context: Context,
        freedRamTodayKb: Long?,
        hasPrivilegedExecutor: Boolean
    ): SystemTelemetrySnapshot {
        val now = Date()
        val timeFmt = DateFormat.getTimeFormat(context)
        val dateText = DateFormat.format("EEE, d MMM", now).toString()
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        return SystemTelemetrySnapshot(
            timeText = timeFmt.format(now),
            dateText = dateText,
            battery = readBatteryTelemetry(context),
            memory = readMemoryTelemetry(context),
            freedRamTodayKb = freedRamTodayKb,
            hasPrivilegedExecutor = hasPrivilegedExecutor,
            capturedAtMs = now.time
        )
    }
}

/**
 * Temporizador único compartido cada 10 s para actualizar los widgets del escritorio
 * o la lista de apps activas del Centro de optimización cuando esa pantalla está abierta.
 * Regla estricta de batería: solo se programa y ejecuta mientras la pantalla está encendida
 * (`PowerManager.isInteractive`) y el escritorio principal o el Centro de optimización está visible.
 */
class SharedWidgetTicker(
    private val context: Context,
    private val onTick: () -> Unit
) {
    companion object {
        const val INTERVAL_MS = 10_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager

    var isActivityStarted: Boolean = false
        private set
    var isDesktopVisible: Boolean = false
        private set
    var isOptimizationCenterVisible: Boolean = false
        private set
    var isScreenInteractive: Boolean = true
        private set
    var isRunning: Boolean = false
        private set

    private var receiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    evaluateSchedule(triggerImmediate = false)
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    evaluateSchedule(triggerImmediate = true)
                }
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!shouldRun()) {
                isRunning = false
                return
            }
            onTick()
            handler.postDelayed(this, INTERVAL_MS)
        }
    }

    fun onStart() {
        isActivityStarted = true
        isScreenInteractive = powerManager?.isInteractive ?: true
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            try {
                context.registerReceiver(screenReceiver, filter)
                receiverRegistered = true
            } catch (_: Throwable) {
            }
        }
        evaluateSchedule(triggerImmediate = true)
    }

    fun onStop() {
        isActivityStarted = false
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(screenReceiver)
            } catch (_: Throwable) {
            }
            receiverRegistered = false
        }
        stopLoop()
    }

    fun setDesktopVisible(visible: Boolean) {
        if (isDesktopVisible == visible) return
        isDesktopVisible = visible
        if (visible) {
            isScreenInteractive = powerManager?.isInteractive ?: true
        }
        evaluateSchedule(triggerImmediate = visible)
    }

    fun setOptimizationCenterVisible(visible: Boolean) {
        if (isOptimizationCenterVisible == visible) return
        isOptimizationCenterVisible = visible
        if (visible) {
            isScreenInteractive = powerManager?.isInteractive ?: true
        }
        evaluateSchedule(triggerImmediate = visible)
    }

    fun setScreenInteractiveForTest(interactive: Boolean) {
        isScreenInteractive = interactive
        evaluateSchedule(triggerImmediate = false)
    }

    fun refreshNowIfActive() {
        if (shouldRun()) {
            handler.removeCallbacks(tickRunnable)
            onTick()
            handler.postDelayed(tickRunnable, INTERVAL_MS)
            isRunning = true
        }
    }

    private fun shouldRun(): Boolean =
        isActivityStarted && (isDesktopVisible || isOptimizationCenterVisible) && isScreenInteractive

    private fun evaluateSchedule(triggerImmediate: Boolean) {
        if (shouldRun()) {
            handler.removeCallbacks(tickRunnable)
            isRunning = true
            if (triggerImmediate) {
                onTick()
            }
            handler.postDelayed(tickRunnable, INTERVAL_MS)
        } else {
            stopLoop()
        }
    }

    private fun stopLoop() {
        isRunning = false
        handler.removeCallbacks(tickRunnable)
    }
}
