package com.example.theme

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import com.example.crash.CrashReporter
import com.example.data.prefs.FrostPreferences
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

import android.os.SystemClock

data class PreviousThemeSnapshot(
    val themeId: String,
    val themeName: String,
    val themeMode: ThemeMode,
    val desktopTextScale: Float,
    val performanceProfile: PerformanceProfile,
    val blurEnabled: Boolean,
    val applicationToken: Long
)

data class ThemeAppliedEvent(
    val appliedEntry: InstalledThemeEntry,
    val previousSnapshot: PreviousThemeSnapshot
)

data class PendingThemeUndo(
    val event: ThemeAppliedEvent,
    val expiresAtElapsedMs: Long
)

sealed interface RevertThemeResult {
    data class Restored(val restoredName: String) : RevertThemeResult
    data class FallbackToDefault(val missingThemeName: String) : RevertThemeResult
    data object StaleIgnored : RevertThemeResult
}

/**
 * Orquestador central de temas de Frost Launcher.
 * - Incluye 2 temas integrados en assets (Claro y Oscuro por defecto).
 * - Gestiona temas ZIP/JSON instalados localmente, vista previa, exportación, borrado y reversión segura.
 * - Combina el tema activo + WallpaperColorResolver + Preferencias DataStore en un único ResolvedFrostTheme.
 * - Si un tema falla al cargar o provoca un cierre, revierte automáticamente al tema por defecto.
 */
class ThemeManager(
    private val context: Context,
    private val preferencesRepository: PreferencesRepository,
    val wallpaperColorResolver: WallpaperColorResolver = WallpaperColorResolver(context)
) {

    companion object {
        const val DEFAULT_LIGHT_THEME_ID = "frost_light_default"
        const val DEFAULT_DARK_THEME_ID = "frost_dark_default"
        const val UNDO_DURATION_MS = 10_000L
        private const val ASSETS_THEMES_ROOT = "themes"
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CrashReporter.coroutineExceptionHandler
    )

    private val customThemesDir: File by lazy {
        File(appContext.filesDir, "frost_themes").apply {
            if (!exists()) mkdirs()
        }
    }

    private val _installedThemes = MutableStateFlow<List<InstalledThemeEntry>>(emptyList())
    val installedThemes: StateFlow<List<InstalledThemeEntry>> = _installedThemes.asStateFlow()

    private val _resolvedTheme = MutableStateFlow(ResolvedFrostTheme())
    val resolvedTheme: StateFlow<ResolvedFrostTheme> = _resolvedTheme.asStateFlow()

    private val _activeBackgroundBitmap = MutableStateFlow<Bitmap?>(null)
    val activeBackgroundBitmap: StateFlow<Bitmap?> = _activeBackgroundBitmap.asStateFlow()

    private val _themeMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val themeMessages: SharedFlow<String> = _themeMessages.asSharedFlow()

    private val _themeAppliedEvents = MutableSharedFlow<ThemeAppliedEvent>(extraBufferCapacity = 8)
    val themeAppliedEvents: SharedFlow<ThemeAppliedEvent> = _themeAppliedEvents.asSharedFlow()

    private val _pendingUndo = MutableStateFlow<PendingThemeUndo?>(null)
    val pendingUndo: StateFlow<PendingThemeUndo?> = _pendingUndo.asStateFlow()

    private var cachedTypefaceThemeId: String? = null
    private var cachedTypeface: Typeface? = null
    private var cachedBackgroundThemeId: String? = null
    private var cachedLuminanceThemeId: String? = null
    private var cachedBandLuminance: BackgroundBandLuminance? = null
    private var latestSystemNightMode: Boolean = isSystemNightActive()
    @Volatile
    private var latestScrimIntensity: Float = FrostPreferences.DEFAULT_WALLPAPER_SCRIM_INTENSITY

    @Volatile
    private var applicationGeneration: Long = 0L

    private val stateUpdateMutex = Mutex()
    private val batchMutationDepth = AtomicInteger(0)

    @Volatile
    private var awaitingBatchEchoPrefs: FrostPreferences? = null

    init {
        reloadInstalledThemesSync()
        wallpaperColorResolver.startListening()

        scope.launch {
            handleStartupCrashFallbackIfNeeded()
            combine(
                preferencesRepository.preferencesFlow,
                _installedThemes,
                wallpaperColorResolver.wallpaperColors
            ) { prefs, themes, _ ->
                prefs to themes
            }.collectLatest { (prefs, themes) ->
                if (batchMutationDepth.get() > 0) return@collectLatest
                val expected = awaitingBatchEchoPrefs
                if (expected != null) {
                    if (prefs.activeThemeId == expected.activeThemeId &&
                        prefs.themeMode == expected.themeMode &&
                        prefs.performanceProfile == expected.performanceProfile &&
                        prefs.blurEnabled == expected.blurEnabled &&
                        kotlin.math.abs(prefs.desktopTextScale - expected.desktopTextScale) < 0.001f
                    ) {
                        awaitingBatchEchoPrefs = null
                    } else {
                        return@collectLatest
                    }
                }
                applyResolvedState(prefs, themes)
            }
        }
    }

    fun onConfigurationChanged(newConfig: Configuration) {
        val nowNight = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (nowNight != latestSystemNightMode) {
            latestSystemNightMode = nowNight
            scope.launch {
                val prefs = preferencesRepository.getSnapshot()
                applyResolvedState(prefs, _installedThemes.value)
            }
        }
    }

    @Synchronized
    fun reloadInstalledThemesSync() {
        val list = mutableListOf<InstalledThemeEntry>()
        loadBuiltInTheme(DEFAULT_LIGHT_THEME_ID)?.let { list.add(InstalledThemeEntry(it, isBuiltIn = true)) }
        loadBuiltInTheme(DEFAULT_DARK_THEME_ID)?.let { list.add(InstalledThemeEntry(it, isBuiltIn = true)) }

        val customDirs = customThemesDir.listFiles { f -> f.isDirectory } ?: emptyArray()
        customDirs.sortedBy { it.name.lowercase() }.forEach { dir ->
            val jsonFile = File(dir, "theme.json")
            if (jsonFile.exists() && jsonFile.isFile) {
                val parsed = runCatching {
                    ThemeJsonCodec.parse(jsonFile.readText(StandardCharsets.UTF_8), dir.name).getOrThrow().spec
                }
                parsed.onSuccess { spec ->
                    if (spec.id != DEFAULT_LIGHT_THEME_ID && spec.id != DEFAULT_DARK_THEME_ID) {
                        list.add(InstalledThemeEntry(spec, isBuiltIn = false, installDir = dir))
                    }
                }.onFailure { err ->
                    CrashReporter.recordThemeFailureReport(
                        appContext,
                        dir.name,
                        "theme.json corrupto al listar temas instalados",
                        err
                    )
                }
            }
        }
        if (list.isEmpty()) {
            list.add(InstalledThemeEntry(FrostThemeSpec(), isBuiltIn = true))
        }
        _installedThemes.value = list
    }

    suspend fun installAndMaybeApplyStagedTheme(
        staged: StagedThemePreview,
        applyNow: Boolean
    ): Result<InstalledThemeEntry> = withContext(Dispatchers.IO) {
        try {
            val baseId = staged.spec.id.let { id ->
                if (id == DEFAULT_LIGHT_THEME_ID || id == DEFAULT_DARK_THEME_ID) "${id}_custom" else id
            }
            val finalId = ThemeJsonCodec.sanitizeId(baseId)
            val finalSpec = staged.spec.copy(id = finalId)
            val targetDir = File(customThemesDir, finalId)
            if (targetDir.exists()) {
                targetDir.deleteRecursively()
            }
            targetDir.mkdirs()

            staged.stagingDir.copyRecursively(targetDir, overwrite = true)
            File(targetDir, "theme.json").writeText(
                ThemeJsonCodec.toJson(finalSpec),
                StandardCharsets.UTF_8
            )
            staged.stagingDir.deleteRecursively()

            val entry = InstalledThemeEntry(spec = finalSpec, isBuiltIn = false, installDir = targetDir)
            if (applyNow) {
                batchMutationDepth.incrementAndGet()
                try {
                    reloadInstalledThemesSync()
                    // Forzar recarga si se actualizó un tema con el mismo id
                    if (cachedBackgroundThemeId == finalId) cachedBackgroundThemeId = null
                    if (cachedLuminanceThemeId == finalId) {
                        cachedLuminanceThemeId = null
                        cachedBandLuminance = null
                    }
                    if (cachedTypefaceThemeId == finalId) cachedTypefaceThemeId = null
                    applyThemeById(finalId)
                } finally {
                    batchMutationDepth.decrementAndGet()
                }
            } else {
                reloadInstalledThemesSync()
            }
            CrashReporter.recordAction("Tema instalado: ${finalSpec.name} ($finalId)")
            Result.success(entry)
        } catch (t: Throwable) {
            CrashReporter.recordThemeFailureReport(
                appContext,
                staged.spec.id,
                "Error al instalar el tema desde vista previa",
                t
            )
            Result.failure(t)
        }
    }

    suspend fun applyThemeById(
        themeId: String,
        recordUndo: Boolean = true
    ): ThemeAppliedEvent? {
        val entry = _installedThemes.value.firstOrNull { it.id == themeId }
            ?: run {
                fallbackToDefault(themeId, "No se encontró el tema '$themeId'.")
                return null
            }

        val token = ++applicationGeneration
        val currentPrefs = preferencesRepository.getSnapshot()
        val currentActiveName = _installedThemes.value
            .firstOrNull { it.id == currentPrefs.activeThemeId }
            ?.spec?.name
            ?: _resolvedTheme.value.name
        val previousSnapshot = if (recordUndo) {
            PreviousThemeSnapshot(
                themeId = currentPrefs.activeThemeId,
                themeName = currentActiveName,
                themeMode = currentPrefs.themeMode,
                desktopTextScale = currentPrefs.desktopTextScale,
                performanceProfile = currentPrefs.performanceProfile,
                blurEnabled = currentPrefs.blurEnabled,
                applicationToken = token
            )
        } else {
            null
        }

        CrashReporter.markThemeLoadAttempt(appContext, entry.id)
        batchMutationDepth.incrementAndGet()
        try {
            CrashReporter.recordAction("Aplicar tema: ${entry.spec.name} (${entry.id})")
            val committedPrefs = preferencesRepository.applyThemePreferencesBatch(
                themeId = entry.id,
                themeMode = entry.spec.mode,
                textScale = entry.spec.typography.textScale,
                performanceProfile = entry.spec.animations.profile,
                blurEnabled = entry.spec.blur.enabled
            )
            awaitingBatchEchoPrefs = committedPrefs
            applyResolvedState(committedPrefs, _installedThemes.value)
            val event = previousSnapshot?.let { ThemeAppliedEvent(entry, it) }
            if (event != null) {
                _pendingUndo.value = PendingThemeUndo(
                    event = event,
                    expiresAtElapsedMs = SystemClock.elapsedRealtime() + UNDO_DURATION_MS
                )
                _themeAppliedEvents.tryEmit(event)
            } else {
                _pendingUndo.value = null
            }
            return event
        } catch (t: Throwable) {
            fallbackToDefault(entry.id, "Error al aplicar el tema: ${t.message}", t)
            return null
        } finally {
            batchMutationDepth.decrementAndGet()
            CrashReporter.clearThemeLoadAttempt(appContext)
        }
    }

    /**
     * Restaura exactamente el identificador y la configuración visual del tema anterior.
     * Si el token ya no corresponde a la aplicación más reciente, ignora la reversión.
     * Si el tema anterior fue borrado, vuelve al tema por defecto y avisa.
     */
    suspend fun revertToPreviousTheme(snapshot: PreviousThemeSnapshot): RevertThemeResult {
        if (snapshot.applicationToken != applicationGeneration) {
            return RevertThemeResult.StaleIgnored
        }
        applicationGeneration++
        _pendingUndo.value = null

        val previousEntry = _installedThemes.value.firstOrNull { it.id == snapshot.themeId }
        batchMutationDepth.incrementAndGet()
        return try {
            if (previousEntry != null) {
                CrashReporter.recordAction("Volver al tema anterior: ${previousEntry.spec.name} (${previousEntry.id})")
                val committedPrefs = preferencesRepository.applyThemePreferencesBatch(
                    themeId = previousEntry.id,
                    themeMode = snapshot.themeMode,
                    textScale = snapshot.desktopTextScale,
                    performanceProfile = snapshot.performanceProfile,
                    blurEnabled = snapshot.blurEnabled
                )
                awaitingBatchEchoPrefs = committedPrefs
                applyResolvedState(committedPrefs, _installedThemes.value)
                RevertThemeResult.Restored(previousEntry.spec.name)
            } else {
                val defaultEntry = _installedThemes.value.firstOrNull { it.id == DEFAULT_LIGHT_THEME_ID }
                    ?: InstalledThemeEntry(FrostThemeSpec(), isBuiltIn = true)
                CrashReporter.recordAction("Tema anterior '${snapshot.themeId}' borrado; restaurado por defecto")
                val committedPrefs = preferencesRepository.applyThemePreferencesBatch(
                    themeId = defaultEntry.id,
                    themeMode = ThemeMode.SYSTEM,
                    textScale = defaultEntry.spec.typography.textScale,
                    performanceProfile = defaultEntry.spec.animations.profile,
                    blurEnabled = defaultEntry.spec.blur.enabled
                )
                awaitingBatchEchoPrefs = committedPrefs
                applyResolvedState(committedPrefs, _installedThemes.value)
                _themeMessages.tryEmit(
                    "El tema anterior '${snapshot.themeName}' fue borrado; se restauró el tema por defecto."
                )
                RevertThemeResult.FallbackToDefault(snapshot.themeName)
            }
        } finally {
            batchMutationDepth.decrementAndGet()
        }
    }

    fun clearPendingUndo(applicationToken: Long? = null) {
        val current = _pendingUndo.value ?: return
        if (applicationToken == null || current.event.previousSnapshot.applicationToken == applicationToken) {
            _pendingUndo.value = null
        }
    }

    suspend fun deleteCustomTheme(themeId: String): Boolean = withContext(Dispatchers.IO) {
        val entry = _installedThemes.value.firstOrNull { it.id == themeId } ?: return@withContext false
        if (entry.isBuiltIn) return@withContext false

        val wasActive = preferencesRepository.getSnapshot().activeThemeId == themeId
        val deleted = entry.installDir?.deleteRecursively() ?: false
        reloadInstalledThemesSync()
        if (wasActive) {
            applyThemeById(DEFAULT_LIGHT_THEME_ID, recordUndo = false)
        }
        CrashReporter.recordAction("Tema eliminado: ${entry.spec.name} ($themeId)")
        deleted
    }

    fun buildCurrentBaseSpecAndDir(): Pair<FrostThemeSpec, File?> {
        val currentResolved = _resolvedTheme.value
        val activeEntry = _installedThemes.value.firstOrNull { it.id == currentResolved.themeId }
        val baseSpec = activeEntry?.spec ?: FrostThemeSpec()
        val effectiveSpec = baseSpec.copy(
            mode = if (currentResolved.isDark) ThemeMode.DARK else ThemeMode.LIGHT,
            typography = baseSpec.typography.copy(textScale = currentResolved.textScale),
            animations = baseSpec.animations.copy(profile = currentResolved.performanceProfile),
            blur = baseSpec.blur.copy(enabled = currentResolved.blurEnabled)
        )
        return effectiveSpec to activeEntry?.installDir
    }

    fun buildExportSpecForCurrent(): Pair<FrostThemeSpec, File?> {
        val (baseSpec, dir) = buildCurrentBaseSpecAndDir()
        val exportSpec = baseSpec.copy(
            id = ThemeJsonCodec.sanitizeId("${baseSpec.id}_custom"),
            name = "${baseSpec.name} (Exportado)".take(ThemeJsonCodec.MAX_NAME_LENGTH)
        )
        return exportSpec to dir
    }

    /**
     * Resuelve un FrostThemeSpec en un ResolvedFrostTheme exactamente con las mismas reglas
     * que el escritorio real, para usarlo en la vista previa sin crear motores paralelos.
     */
    fun resolveThemeForPreview(
        spec: FrostThemeSpec,
        typeface: Typeface?,
        previewBgPath: String? = null
    ): ResolvedFrostTheme {
        val previewBands = previewBgPath?.let { path ->
            val file = File(path)
            ThemePackageManager.loadOrComputeBandLuminance(file.parentFile, file)
        }
        return resolveSpecToTheme(
            spec = spec,
            typeface = typeface,
            bgPath = previewBgPath,
            themeModeOverride = spec.mode,
            performanceProfileOverride = spec.animations.profile,
            blurEnabledOverride = spec.blur.enabled,
            textScaleOverride = spec.typography.textScale,
            scrimIntensityOverride = latestScrimIntensity,
            customBandLuminance = previewBands
        )
    }

    private suspend fun handleStartupCrashFallbackIfNeeded() {
        val failedThemeId = CrashReporter.consumePendingFailedThemeId(appContext) ?: return
        if (failedThemeId != DEFAULT_LIGHT_THEME_ID && failedThemeId != DEFAULT_DARK_THEME_ID) {
            fallbackToDefault(
                failedThemeId,
                "El tema '$failedThemeId' se estaba cargando cuando la app se cerró."
            )
        }
    }

    private suspend fun fallbackToDefault(
        failedThemeId: String,
        reason: String,
        throwable: Throwable? = null
    ) {
        applicationGeneration++
        _pendingUndo.value = null
        CrashReporter.clearThemeLoadAttempt(appContext)
        CrashReporter.recordThemeFailureReport(appContext, failedThemeId, reason, throwable)
        val defaultEntry = _installedThemes.value.firstOrNull { it.id == DEFAULT_LIGHT_THEME_ID }
            ?: InstalledThemeEntry(FrostThemeSpec(), isBuiltIn = true)
        batchMutationDepth.incrementAndGet()
        try {
            val committedPrefs = preferencesRepository.applyThemePreferencesBatch(
                themeId = DEFAULT_LIGHT_THEME_ID,
                themeMode = ThemeMode.SYSTEM,
                textScale = defaultEntry.spec.typography.textScale,
                performanceProfile = defaultEntry.spec.animations.profile,
                blurEnabled = defaultEntry.spec.blur.enabled
            )
            awaitingBatchEchoPrefs = committedPrefs
            applyResolvedState(committedPrefs, _installedThemes.value)
        } finally {
            batchMutationDepth.decrementAndGet()
        }
        _themeMessages.tryEmit("Tema '$failedThemeId' falló; se restauró el tema por defecto.")
    }

    private suspend fun applyResolvedState(
        prefs: FrostPreferences,
        themes: List<InstalledThemeEntry>
    ) = stateUpdateMutex.withLock {
        val activeEntry = themes.firstOrNull { it.id == prefs.activeThemeId }
            ?: themes.firstOrNull { it.id == DEFAULT_LIGHT_THEME_ID }
            ?: InstalledThemeEntry(FrostThemeSpec(), isBuiltIn = true)

        val spec = activeEntry.spec
        CrashReporter.setActiveThemeInfo(spec.id, spec.name)

        // Cargar fuente opcional si cambió de tema
        val typeface: Typeface? = if (spec.typography.fontFile.isNullOrBlank() || activeEntry.installDir == null) {
            cachedTypefaceThemeId = spec.id
            cachedTypeface = null
            null
        } else if (cachedTypefaceThemeId == spec.id) {
            cachedTypeface
        } else {
            val fontFile = File(activeEntry.installDir, spec.typography.fontFile)
            val loaded = withContext(Dispatchers.IO) {
                ThemePackageManager.loadTypefaceSafe(fontFile)
            }
            cachedTypefaceThemeId = spec.id
            cachedTypeface = loaded
            loaded
        }

        // Cargar/liberar fondo de pantalla opcional respetando presupuesto de RAM (máx. 1 copia en RAM)
        val bgPath = if (!spec.background.imageFile.isNullOrBlank() && activeEntry.installDir != null) {
            File(activeEntry.installDir, spec.background.imageFile).absolutePath
        } else {
            null
        }
        val customBands: BackgroundBandLuminance? = if (bgPath == null) {
            if (_activeBackgroundBitmap.value != null) {
                _activeBackgroundBitmap.value = null
            }
            cachedBackgroundThemeId = spec.id
            cachedLuminanceThemeId = spec.id
            cachedBandLuminance = null
            null
        } else {
            val needBgDecode = cachedBackgroundThemeId != spec.id || _activeBackgroundBitmap.value == null
            if (needBgDecode) {
                if (cachedBackgroundThemeId != spec.id && _activeBackgroundBitmap.value != null) {
                    _activeBackgroundBitmap.value = null
                }
                val bgFile = File(bgPath)
                val decoded = withContext(Dispatchers.IO) {
                    ThemePackageManager.decodeSampledBackground(
                        file = bgFile,
                        context = appContext,
                        preferHardware = true
                    )
                }
                cachedBackgroundThemeId = spec.id
                _activeBackgroundBitmap.value = decoded
                if (decoded == null) {
                    CrashReporter.recordThemeFailureReport(
                        appContext,
                        spec.id,
                        "La imagen de fondo '${spec.background.imageFile}' no pudo decodificarse; mostrando wallpaper."
                    )
                }
            }
            if (cachedLuminanceThemeId != spec.id || cachedBandLuminance == null) {
                val bands = withContext(Dispatchers.IO) {
                    ThemePackageManager.loadOrComputeBandLuminance(activeEntry.installDir, File(bgPath))
                }
                cachedLuminanceThemeId = spec.id
                cachedBandLuminance = bands
                bands
            } else {
                cachedBandLuminance
            }
        }

        latestScrimIntensity = prefs.wallpaperScrimIntensity.coerceIn(0f, 1f)
        val resolved = resolveSpecToTheme(
            spec = spec,
            typeface = typeface,
            bgPath = bgPath,
            themeModeOverride = prefs.themeMode,
            performanceProfileOverride = prefs.performanceProfile,
            blurEnabledOverride = prefs.blurEnabled,
            textScaleOverride = prefs.desktopTextScale,
            scrimIntensityOverride = latestScrimIntensity,
            customBandLuminance = customBands
        )
        _resolvedTheme.value = resolved
    }

    private fun resolveSpecToTheme(
        spec: FrostThemeSpec,
        typeface: Typeface?,
        bgPath: String?,
        themeModeOverride: ThemeMode,
        performanceProfileOverride: PerformanceProfile,
        blurEnabledOverride: Boolean,
        textScaleOverride: Float,
        scrimIntensityOverride: Float = FrostPreferences.DEFAULT_WALLPAPER_SCRIM_INTENSITY,
        customBandLuminance: BackgroundBandLuminance? = null
    ): ResolvedFrostTheme {
        val isDark = when (themeModeOverride) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> latestSystemNightMode
        }

        val dynamicPalette = wallpaperColorResolver.resolveDynamicPalette(isDark)

        val surfaceColor = resolveColor(spec.colors.surface, dynamicPalette.surface)
        val accentColor = resolveColor(spec.colors.accent, dynamicPalette.accent)
        val textColor = resolveColor(spec.colors.text, dynamicPalette.text)
        val scrimColor = resolveColor(spec.colors.scrim, dynamicPalette.scrim)

        val onAccentColor = if (ColorUtils.calculateContrast(Color.WHITE, accentColor) >= 3.2) {
            Color.WHITE
        } else {
            0xFF0E161C.toInt()
        }

        val cardSurfaceColor = ColorUtils.blendARGB(
            surfaceColor,
            Color.WHITE,
            if (isDark) 0.06f else 0.35f
        )

        val textSecondaryColor = ColorUtils.blendARGB(
            textColor,
            surfaceColor,
            if (isDark) 0.32f else 0.22f
        )
        val outlineColor = if (isDark) {
            ColorUtils.setAlphaComponent(textColor, 44)
        } else {
            ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(textColor, 0xFF1A2530.toInt(), 0.35f),
                56
            )
        }
        val folderBorderColor = when (val fb = spec.colors.folderBorder) {
            null -> outlineColor
            ThemeColorSource.Wallpaper -> ColorUtils.setAlphaComponent(accentColor, if (isDark) 110 else 92)
            is ThemeColorSource.Fixed -> fb.argb
        }
        val glassBorderColor = when (val gb = spec.colors.glassBorder) {
            null -> if (isDark) {
                ColorUtils.setAlphaComponent(Color.WHITE, 64)
            } else {
                ColorUtils.setAlphaComponent(
                    ColorUtils.blendARGB(0xFF1A2530.toInt(), accentColor, 0.28f),
                    78
                )
            }
            ThemeColorSource.Wallpaper -> if (isDark) {
                ColorUtils.setAlphaComponent(ColorUtils.blendARGB(Color.WHITE, accentColor, 0.45f), 88)
            } else {
                ColorUtils.setAlphaComponent(ColorUtils.blendARGB(0xFF1A2530.toInt(), accentColor, 0.48f), 96)
            }
            is ThemeColorSource.Fixed -> gb.argb
        }
        val glowStrength = spec.shapes.glassGlow.coerceIn(0f, 1f)
        val glassBorderHighlightColor = if (isDark) {
            ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(glassBorderColor, Color.WHITE, (0.55f + glowStrength * 0.45f).coerceIn(0f, 1f)),
                (110 + glowStrength * 125f).toInt().coerceIn(40, 245)
            )
        } else {
            ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(Color.WHITE, glassBorderColor, 0.08f),
                (185 + glowStrength * 55f).toInt().coerceIn(140, 248)
            )
        }
        val scrimIntensity = scrimIntensityOverride.coerceIn(0f, 1f)
        val homeScrimColor = when (val scrimSrc = spec.colors.scrim) {
            is ThemeColorSource.Fixed -> {
                val baseAlpha = Color.alpha(scrimSrc.argb).coerceIn(0, 140)
                val scaledAlpha = (baseAlpha * scrimIntensity).roundToInt().coerceIn(0, 140)
                ColorUtils.setAlphaComponent(scrimSrc.argb, scaledAlpha)
            }
            ThemeColorSource.Wallpaper -> {
                val baseRgb = if (isDark) 0x08121B else 0x0A1520
                val maxAlpha = if (isDark) 54 else 40
                val scaledAlpha = (maxAlpha * scrimIntensity).roundToInt().coerceIn(0, 140)
                ColorUtils.setAlphaComponent(baseRgb, scaledAlpha)
            }
        }
        val appBarTintColor: Int? = when (val appBarSrc = spec.colors.appBarTint) {
            null -> null
            ThemeColorSource.Wallpaper -> ColorUtils.blendARGB(0xFF0EA5E9.toInt(), accentColor, 0.35f)
            is ThemeColorSource.Fixed -> appBarSrc.argb
        }

        val effectiveBlurEnabled = when (performanceProfileOverride) {
            PerformanceProfile.LIGHT -> false
            PerformanceProfile.BALANCED, PerformanceProfile.FULL ->
                blurEnabledOverride && spec.blur.enabled
        }
        val effectiveBlurRadiusPx = when {
            !effectiveBlurEnabled -> 0
            performanceProfileOverride == PerformanceProfile.BALANCED -> spec.blur.maxRadiusPx.coerceAtMost(48)
            else -> spec.blur.maxRadiusPx
        }
        val glassGrainAlpha = when (performanceProfileOverride) {
            PerformanceProfile.LIGHT -> 0f
            PerformanceProfile.BALANCED -> (spec.icons.glassGrain * 0.67f).coerceIn(0f, ThemeJsonCodec.MAX_GLASS_GRAIN)
            PerformanceProfile.FULL -> spec.icons.glassGrain.coerceIn(0f, ThemeJsonCodec.MAX_GLASS_GRAIN)
        }
        val resolvedBandLuminance = customBandLuminance
            ?: LuminanceAnalyzer.fromWallpaperColors(wallpaperColorResolver.wallpaperColors.value, isDark)
        val durationMultiplier = when (performanceProfileOverride) {
            PerformanceProfile.LIGHT -> 0.45f
            PerformanceProfile.BALANCED -> 1.0f
            PerformanceProfile.FULL -> 1.25f
        }
        val baseFolderDuration = spec.animations.folderOpenDurationMs ?: spec.animations.folderDurationMs

        return ResolvedFrostTheme(
            themeId = spec.id,
            name = spec.name,
            version = spec.version,
            isDark = isDark,
            accentColor = accentColor,
            onAccentColor = onAccentColor,
            surfaceColor = surfaceColor,
            cardSurfaceColor = cardSurfaceColor,
            textColor = textColor,
            textSecondaryColor = textSecondaryColor,
            scrimColor = scrimColor,
            homeScrimColor = homeScrimColor,
            outlineColor = outlineColor,
            folderBorderColor = folderBorderColor,
            appBarTintColor = appBarTintColor,
            dockAlpha = ResolvedFrostTheme.alphaFromTransparency(spec.transparency.dock),
            drawerAlpha = ResolvedFrostTheme.alphaFromTransparency(spec.transparency.drawer),
            settingsAlpha = ResolvedFrostTheme.alphaFromTransparency(spec.transparency.settings),
            foldersAlpha = ResolvedFrostTheme.alphaFromTransparency(spec.transparency.folders),
            widgetsAlpha = ResolvedFrostTheme.alphaFromTransparency(spec.transparency.widgets ?: spec.transparency.folders),
            blurEnabled = effectiveBlurEnabled,
            blurMaxRadiusPx = effectiveBlurRadiusPx,
            iconCornerRadiusDp = spec.shapes.iconCornerRadiusDp,
            folderCornerRadiusDp = spec.shapes.folderCornerRadiusDp,
            floatingFolderCornerRadiusDp = spec.shapes.floatingFolderCornerRadiusDp ?: spec.shapes.folderCornerRadiusDp,
            widgetCornerRadiusDp = spec.shapes.widgetCornerRadiusDp ?: spec.shapes.folderCornerRadiusDp,
            appBarCornerRadiusDp = spec.shapes.appBarCornerRadiusDp
                ?: spec.shapes.widgetCornerRadiusDp
                ?: spec.shapes.folderCornerRadiusDp,
            folderBorderWidthDp = spec.shapes.folderBorderWidthDp,
            dockCornerRadiusDp = spec.shapes.dockCornerRadiusDp,
            widgetStyle = spec.widgets.style,
            glassBorderColor = glassBorderColor,
            glassBorderHighlightColor = glassBorderHighlightColor,
            glassBorderWidthDp = spec.shapes.glassBorderWidthDp,
            glassGlow = glowStrength,
            glassShadowAlpha = spec.shapes.glassShadowAlpha.coerceIn(0f, 1f),
            textScale = textScaleOverride.coerceIn(
                ThemeJsonCodec.MIN_TEXT_SCALE,
                ThemeJsonCodec.MAX_TEXT_SCALE
            ),
            typeface = typeface,
            performanceProfile = performanceProfileOverride,
            drawerDurationMs = (spec.animations.drawerDurationMs * durationMultiplier).toLong().coerceAtLeast(0L),
            folderDurationMs = (baseFolderDuration * durationMultiplier).toLong().coerceAtLeast(0L),
            folderOpenStyle = spec.animations.folderOpenStyle,
            launchDurationMs = (spec.animations.launchDurationMs * durationMultiplier).toLong().coerceAtLeast(0L),
            backgroundImagePath = bgPath,
            backgroundScaleType = spec.background.scaleType,
            backgroundFocusX = spec.background.focusX.coerceIn(0f, 1f),
            backgroundFocusY = spec.background.focusY.coerceIn(0f, 1f),
            glassGrainAlpha = glassGrainAlpha,
            backgroundBandLuminance = resolvedBandLuminance,
            allowParallaxHook = performanceProfileOverride == PerformanceProfile.FULL,
            allowParticlesHook = performanceProfileOverride == PerformanceProfile.FULL
        )
    }

    private fun resolveColor(source: ThemeColorSource, wallpaperValue: Int): Int = when (source) {
        ThemeColorSource.Wallpaper -> wallpaperValue
        is ThemeColorSource.Fixed -> source.argb
    }

    private fun loadBuiltInTheme(themeId: String): FrostThemeSpec? {
        return try {
            appContext.assets.open("$ASSETS_THEMES_ROOT/$themeId/theme.json")
                .bufferedReader(StandardCharsets.UTF_8)
                .use { reader ->
                    ThemeJsonCodec.parse(reader.readText(), fallbackId = themeId).getOrNull()?.spec
                }
        } catch (_: Throwable) {
            null
        }
    }

    private fun isSystemNightActive(): Boolean {
        val uiMode = appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }
}
