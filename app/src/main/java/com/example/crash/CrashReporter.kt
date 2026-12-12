package com.example.crash

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Process
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.CoroutineExceptionHandler
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CrashReportFile(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long
)

data class PreviousErrorNotice(
    val title: String,
    val summary: String,
    val reportFile: File
)

/**
 * Sistema local de reportes de fallos y protección anti-bucle para Frost Launcher.
 * - Captura excepciones no controladas de hilos y corrutinas en getExternalFilesDir("logs").
 * - Registra muertes anormales previas con ApplicationExitInfo (Android 11+).
 * - Mantiene un historial circular en memoria de las últimas 50 acciones.
 * - Conserva como máximo 10 reportes de hasta ~200 KB cada uno, 100% local (sin red).
 * - Activa Modo Seguro si el launcher se cierra de forma anómala más de 3 veces en < 1 minuto.
 */
object CrashReporter {

    const val MAX_ACTIONS = 50
    const val MAX_REPORTS = 10
    const val MAX_REPORT_BYTES = 200 * 1024 // ~200 KB
    const val CRASH_LOOP_WINDOW_MS = 60_000L
    const val CRASH_LOOP_THRESHOLD = 3 // > 3 veces (es decir, 4 o más)

    private const val PREFS_NAME = "frost_crash_reporter_prefs"
    private const val KEY_CRASH_TIMESTAMPS = "crash_timestamps"
    private const val KEY_UNSEEN_REPORT_PATH = "unseen_report_path"
    private const val KEY_UNSEEN_REPORT_SUMMARY = "unseen_report_summary"
    private const val KEY_LAST_EXIT_TS = "last_recorded_exit_ts"
    private const val KEY_PENDING_THEME_ID = "pending_theme_load_id"
    private const val KEY_REVERTED_THEME_NOTICE = "reverted_theme_notice"

    private val lock = Any()
    private val actionHistory = ArrayDeque<String>(MAX_ACTIONS)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var lastTrimMemoryLevel: Int = -1

    @Volatile
    private var lastTrimMemoryTimestamp: Long = 0L

    @Volatile
    var activeThemeDebugLabel: String = "frost_light_default"
        private set

    @Volatile
    var isSafeModeActive: Boolean = false
        private set

    @Volatile
    var recentCrashCountInWindow: Int = 0
        private set

    @Volatile
    private var installed = false

    private var previousUncaughtHandler: Thread.UncaughtExceptionHandler? = null

    val coroutineExceptionHandler: CoroutineExceptionHandler =
        CoroutineExceptionHandler { coroutineContext, throwable ->
            val ctx = appContext
            if (ctx != null) {
                val thread = Thread.currentThread()
                writeExceptionReport(
                    context = ctx,
                    kind = "CoroutineException (${coroutineContext})",
                    threadName = thread.name,
                    threadId = thread.id,
                    throwable = throwable,
                    markUnseenForNextLaunch = true,
                    countAsCrashForLoop = true
                )
            }
        }

    fun install(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val appCtx = context.applicationContext
        appContext = appCtx

        synchronized(lock) {
            if (!installed) {
                previousUncaughtHandler = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                    try {
                        writeExceptionReport(
                            context = appCtx,
                            kind = "UncaughtException",
                            threadName = thread.name,
                            threadId = thread.id,
                            throwable = throwable,
                            markUnseenForNextLaunch = true,
                            countAsCrashForLoop = true
                        )
                    } catch (_: Throwable) {
                    } finally {
                        val prev = previousUncaughtHandler
                        if (prev != null) {
                            prev.uncaughtException(thread, throwable)
                        } else {
                            Process.killProcess(Process.myPid())
                            System.exit(10)
                        }
                    }
                }
                installed = true
            }
        }

        // En Android 11+ inspeccionar causas históricas de muerte del proceso (crash, ANR, OOM, nativo)
        inspectHistoricalProcessExits(appCtx, nowMillis)

        // Evaluar si hubo más de 3 cierres anómalos en menos de 1 minuto
        evaluateSafeMode(appCtx, nowMillis)

        recordAction(
            if (isSafeModeActive) {
                "Inicio en MODO SEGURO ($recentCrashCountInWindow cierres en <1 min)"
            } else {
                "Inicio de Frost Launcher v${BuildConfig.VERSION_NAME}"
            }
        )
    }

    fun getLogsDir(context: Context): File {
        val ext = try {
            context.getExternalFilesDir("logs")
        } catch (_: Throwable) {
            null
        }
        val dir = ext ?: File(context.filesDir, "logs")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun recordAction(description: String, nowMillis: Long = System.currentTimeMillis()) {
        val formattedTime = formatTimeOnly(nowMillis)
        synchronized(lock) {
            if (actionHistory.size >= MAX_ACTIONS) {
                actionHistory.removeFirst()
            }
            actionHistory.addLast("[$formattedTime] $description")
        }
    }

    fun getActionHistorySnapshot(): List<String> = synchronized(lock) {
        actionHistory.toList()
    }

    fun recordTrimMemory(level: Int, nowMillis: Long = System.currentTimeMillis()) {
        lastTrimMemoryLevel = level
        lastTrimMemoryTimestamp = nowMillis
    }

    fun setActiveThemeInfo(themeId: String, themeName: String) {
        activeThemeDebugLabel = "$themeName ($themeId)"
    }

    fun markThemeLoadAttempt(context: Context, themeId: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING_THEME_ID, themeId)
            .commit()
    }

    fun clearThemeLoadAttempt(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PENDING_THEME_ID)
            .apply()
    }

    fun consumePendingFailedThemeId(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val pending = prefs.getString(KEY_PENDING_THEME_ID, null)?.takeIf { it.isNotBlank() } ?: return null
        prefs.edit().remove(KEY_PENDING_THEME_ID).commit()
        return pending
    }

    fun recordThemeFailureReport(
        context: Context,
        themeId: String,
        reason: String,
        throwable: Throwable? = null
    ): File? {
        recordAction("Fallo de tema '$themeId' -> vuelto a defecto: $reason")
        val content = buildString {
            appendHeader(context, "ThemeFailureFallback", System.currentTimeMillis())
            appendLine("=== FALLO DE TEMA ===")
            appendLine("Tema afectado: $themeId")
            appendLine("Motivo: $reason")
            appendLine("Acción automática: revertido al tema por defecto.")
            if (throwable != null) {
                appendLine()
                appendLine("=== TRAZA DE EXCEPCIÓN ===")
                val sw = StringWriter()
                val pw = PrintWriter(sw)
                throwable.printStackTrace(pw)
                pw.flush()
                appendLine(sw.toString())
            }
            appendActionHistorySection()
        }
        return persistReportFile(
            context = context,
            prefix = "theme_err",
            content = content,
            nowMillis = System.currentTimeMillis()
        )
    }

    fun getCurrentPssKb(): Long {
        return try {
            Debug.getPss()
        } catch (_: Throwable) {
            -1L
        }
    }

    fun getTrimMemoryLabel(): String {
        val level = lastTrimMemoryLevel
        if (level < 0) return "Ninguno registrado"
        val name = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "TRIM_MEMORY_UI_HIDDEN"
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "TRIM_MEMORY_BACKGROUND"
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "TRIM_MEMORY_MODERATE"
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "TRIM_MEMORY_COMPLETE"
            @Suppress("DEPRECATION")
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "TRIM_MEMORY_RUNNING_MODERATE"
            @Suppress("DEPRECATION")
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "TRIM_MEMORY_RUNNING_LOW"
            @Suppress("DEPRECATION")
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "TRIM_MEMORY_RUNNING_CRITICAL"
            else -> "LEVEL_$level"
        }
        return "$name ($level)"
    }

    fun writeExceptionReport(
        context: Context,
        kind: String,
        threadName: String,
        threadId: Long,
        throwable: Throwable,
        markUnseenForNextLaunch: Boolean = true,
        countAsCrashForLoop: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ): File? {
        val content = buildString {
            appendHeader(context, kind, nowMillis)
            appendLine("=== HILO Y EXCEPCIÓN ===")
            appendLine("Hilo: $threadName (id=$threadId)")
            appendLine("Tipo: $kind")
            appendLine("Mensaje: ${throwable.message ?: "(sin mensaje)"}")
            appendLine()
            appendLine("=== STACK TRACE COMPLETO ===")
            val sw = StringWriter()
            val pw = PrintWriter(sw)
            throwable.printStackTrace(pw)
            pw.flush()
            appendLine(sw.toString())
            appendActionHistorySection()
        }

        val file = persistReportFile(
            context = context,
            prefix = "crash",
            content = content,
            nowMillis = nowMillis
        )

        if (countAsCrashForLoop) {
            recordCrashTimestamp(context, nowMillis)
        }
        if (markUnseenForNextLaunch && file != null) {
            markUnseenError(
                context = context,
                file = file,
                summary = "${throwable.javaClass.simpleName}: ${throwable.message ?: "Error inesperado"}"
            )
        }
        return file
    }

    fun inspectHistoricalProcessExits(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): File? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null

        val reasons = try {
            am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
        } catch (_: Throwable) {
            return null
        }

        val latest = reasons.firstOrNull() ?: return null
        val exitTs = latest.timestamp
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastRecordedTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
        if (exitTs <= lastRecordedTs) {
            return null
        }

        val reason = latest.reason
        val reasonLabel = when (reason) {
            ApplicationExitInfo.REASON_CRASH -> "Crash (excepción Java/Kotlin)"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Fallo nativo (REASON_CRASH_NATIVE)"
            ApplicationExitInfo.REASON_ANR -> "ANR (Application Not Responding)"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "Falta de memoria (REASON_LOW_MEMORY / LMK)"
            else -> null
        }

        prefs.edit().putLong(KEY_LAST_EXIT_TS, exitTs).apply()
        if (reasonLabel == null) {
            return null
        }

        val traceExcerpt = try {
            latest.traceInputStream?.bufferedReader(StandardCharsets.UTF_8)?.use { reader ->
                reader.readText().take(48 * 1024)
            }
        } catch (_: Throwable) {
            null
        }

        val content = buildString {
            appendHeader(context, "HistoricalProcessExit", nowMillis)
            appendLine("=== ÚLTIMA MUERTE DEL PROCESO (ApplicationExitInfo) ===")
            appendLine("Fecha del cierre: ${formatDateTime(exitTs)}")
            appendLine("Causa: $reasonLabel (reason=$reason)")
            appendLine("Status: ${latest.status}")
            appendLine("Importancia: ${latest.importance}")
            appendLine("Proceso: ${latest.processName} (pid=${latest.pid})")
            appendLine("PSS: ${latest.pss} KB | RSS: ${latest.rss} KB")
            appendLine("Descripción sistema: ${latest.description ?: "(ninguna)"}")
            if (!traceExcerpt.isNullOrBlank()) {
                appendLine()
                appendLine("=== TRAZA DE SALIDA ===")
                appendLine(traceExcerpt)
            }
            appendActionHistorySection()
        }

        val file = persistReportFile(
            context = context,
            prefix = "exit_${reasonCodeShort(reason)}",
            content = content,
            nowMillis = exitTs
        )

        recordCrashTimestamp(context, exitTs)
        if (file != null) {
            // Si ya había un unseen report más reciente de UncaughtException del mismo instante, conservar el de stack trace si existe;
            // si no había ninguno, mostrar este exit reason al usuario.
            val existingPath = prefs.getString(KEY_UNSEEN_REPORT_PATH, null)
            if (existingPath.isNullOrBlank() || !File(existingPath).exists()) {
                markUnseenError(
                    context = context,
                    file = file,
                    summary = "$reasonLabel${latest.description?.let { " — $it" } ?: ""}"
                )
            }
        }
        return file
    }

    fun evaluateSafeMode(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CRASH_TIMESTAMPS, "").orEmpty()
        val recent = raw.split(',')
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { ts -> nowMillis - ts in 0..CRASH_LOOP_WINDOW_MS }

        if (recent.size != raw.split(',').count { it.isNotBlank() }) {
            prefs.edit().putString(KEY_CRASH_TIMESTAMPS, recent.joinToString(",")).apply()
        }

        recentCrashCountInWindow = recent.size
        isSafeModeActive = recent.size > CRASH_LOOP_THRESHOLD
        return isSafeModeActive
    }

    fun recordCrashTimestamp(
        context: Context,
        crashTimeMillis: Long = System.currentTimeMillis()
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CRASH_TIMESTAMPS, "").orEmpty()
        val recent = raw.split(',')
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { ts -> crashTimeMillis - ts in 0..CRASH_LOOP_WINDOW_MS }
            .toMutableList()
        recent.add(crashTimeMillis)
        prefs.edit()
            .putString(KEY_CRASH_TIMESTAMPS, recent.joinToString(","))
            .commit()
        recentCrashCountInWindow = recent.size
        isSafeModeActive = recent.size > CRASH_LOOP_THRESHOLD
    }

    fun clearSafeModeState(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_CRASH_TIMESTAMPS).commit()
        recentCrashCountInWindow = 0
        isSafeModeActive = false
        recordAction("Modo seguro desactivado manualmente")
    }

    fun consumeUnseenPreviousError(context: Context): PreviousErrorNotice? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val path = prefs.getString(KEY_UNSEEN_REPORT_PATH, null) ?: return null
        val summary = prefs.getString(KEY_UNSEEN_REPORT_SUMMARY, null).orEmpty()
        prefs.edit()
            .remove(KEY_UNSEEN_REPORT_PATH)
            .remove(KEY_UNSEEN_REPORT_SUMMARY)
            .apply()

        val file = File(path)
        if (!file.exists() || !file.isFile) return null
        return PreviousErrorNotice(
            title = "El arranque anterior terminó en error",
            summary = summary.ifBlank { file.name },
            reportFile = file
        )
    }

    fun listReports(context: Context): List<CrashReportFile> {
        val dir = getLogsDir(context)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") } ?: return emptyList()
        return files
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            .map { file ->
                CrashReportFile(
                    file = file,
                    name = file.name,
                    sizeBytes = file.length(),
                    lastModifiedMillis = file.lastModified()
                )
            }
    }

    fun readReportText(file: File): String {
        return try {
            if (!file.exists()) return "El archivo ya no existe."
            file.readText(StandardCharsets.UTF_8)
        } catch (t: Throwable) {
            "No se pudo leer el reporte: ${t.message}"
        }
    }

    fun deleteAllReports(context: Context): Int {
        val dir = getLogsDir(context)
        val files = dir.listFiles { f -> f.isFile } ?: return 0
        var deleted = 0
        for (f in files) {
            if (f.delete()) deleted++
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_UNSEEN_REPORT_PATH)
            .remove(KEY_UNSEEN_REPORT_SUMMARY)
            .apply()
        recordAction("Reportes de errores borrados ($deleted)")
        return deleted
    }

    fun buildShareIntent(context: Context, file: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri: Uri = FileProvider.getUriForFile(context, authority, file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Frost Launcher - Reporte de error (${file.name})")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun markUnseenError(context: Context, file: File, summary: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_UNSEEN_REPORT_PATH, file.absolutePath)
            .putString(KEY_UNSEEN_REPORT_SUMMARY, summary.take(240))
            .commit()
    }

    private fun persistReportFile(
        context: Context,
        prefix: String,
        content: String,
        nowMillis: Long
    ): File? {
        return synchronized(lock) {
            try {
                val dir = getLogsDir(context)
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(nowMillis))
                var file = File(dir, "${prefix}_${stamp}.txt")
                var suffix = 1
                while (file.exists()) {
                    file = File(dir, "${prefix}_${stamp}_${suffix++}.txt")
                }

                val cappedText = enforceByteLimit(content, MAX_REPORT_BYTES)
                file.writeText(cappedText, StandardCharsets.UTF_8)
                file.setLastModified(nowMillis)
                pruneOldReports(dir)
                file
            } catch (_: Throwable) {
                null
            }
        }
    }

    internal fun enforceByteLimit(content: String, maxBytes: Int = MAX_REPORT_BYTES): String {
        val rawBytes = content.toByteArray(StandardCharsets.UTF_8)
        if (rawBytes.size <= maxBytes) return content
        val suffix = "\n\n[... reporte truncado a ~${maxBytes / 1024} KB ...]\n"
        val suffixBytes = suffix.toByteArray(StandardCharsets.UTF_8)
        val allowed = (maxBytes - suffixBytes.size).coerceAtLeast(0)
        // Decodificar respetando límites de caracteres UTF-8
        var len = allowed
        while (len > 0 && (rawBytes[len].toInt() and 0xC0) == 0x80) {
            len--
        }
        return String(rawBytes, 0, len, StandardCharsets.UTF_8) + suffix
    }

    private fun pruneOldReports(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") } ?: return
        if (files.size <= MAX_REPORTS) return
        val sorted = files.sortedWith(
            compareByDescending<File> { it.lastModified() }.thenByDescending { it.name }
        )
        for (i in MAX_REPORTS until sorted.size) {
            sorted[i].delete()
        }
    }

    private fun StringBuilder.appendHeader(context: Context, kind: String, nowMillis: Long) {
        val rt = Runtime.getRuntime()
        val totalMemMb = rt.totalMemory() / (1024.0 * 1024.0)
        val freeMemMb = rt.freeMemory() / (1024.0 * 1024.0)
        val maxMemMb = rt.maxMemory() / (1024.0 * 1024.0)
        val usedMemMb = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)

        appendLine("========================================")
        appendLine("FROST LAUNCHER - REPORTE DE ERROR LOCAL")
        appendLine("========================================")
        appendLine("Fecha y hora: ${formatDateTime(nowMillis)}")
        appendLine("Tipo de evento: $kind")
        appendLine("Modo seguro activo: $isSafeModeActive ($recentCrashCountInWindow cierres en <1 min)")
        appendLine()
        appendLine("=== APLICACIÓN Y DISPOSITIVO ===")
        appendLine("App: ${context.packageName} v${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE})")
        appendLine("Modelo: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine()
        appendLine("=== MEMORIA ===")
        appendLine(
            String.format(
                Locale.US,
                "Runtime heap -> Usada: %.2f MB | Libre: %.2f MB | Total asignada: %.2f MB | Máxima: %.2f MB",
                usedMemMb,
                freeMemMb,
                totalMemMb,
                maxMemMb
            )
        )
        appendLine("Último onTrimMemory: ${getTrimMemoryLabel()}")
        val pssKb = getCurrentPssKb()
        if (pssKb > 0) {
            appendLine(String.format(Locale.US, "PSS actual del proceso: %.2f MB (%d KB)", pssKb / 1024.0, pssKb))
        }
        appendLine("Tema activo: $activeThemeDebugLabel")
        appendLine()
    }

    private fun StringBuilder.appendActionHistorySection() {
        val snapshot = getActionHistorySnapshot()
        appendLine()
        appendLine("=== HISTORIAL DE ACCIONES (últimas ${snapshot.size}/$MAX_ACTIONS) ===")
        if (snapshot.isEmpty()) {
            appendLine("(sin acciones registradas)")
        } else {
            snapshot.forEachIndexed { idx, line ->
                appendLine("${idx + 1}. $line")
            }
        }
    }

    private fun reasonCodeShort(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native"
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "oom"
        else -> "exit"
    }

    private fun formatDateTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.getDefault()).format(Date(millis))

    private fun formatTimeOnly(millis: Long): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(millis))

    /** Solo para pruebas unitarias: limpia estado en memoria y preferencias del reporter. */
    internal fun resetForTest(context: Context) {
        synchronized(lock) {
            actionHistory.clear()
        }
        lastTrimMemoryLevel = -1
        lastTrimMemoryTimestamp = 0L
        isSafeModeActive = false
        recentCrashCountInWindow = 0
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        getLogsDir(context).listFiles()?.forEach { it.delete() }
    }
}
