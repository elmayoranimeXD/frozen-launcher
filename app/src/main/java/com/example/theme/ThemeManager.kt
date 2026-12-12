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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Orquestador central de temas de Frost Launcher v2.
 * - Incluye 2 temas integrados en assets (Claro y Oscuro por defecto).
 * - Gestiona temas ZIP instalados localmente, vista previa, exportación y borrado.
 * - Combina el tema activo + WallpaperColorResolver + Preferencias DataStore (escala de texto,
 *   desenfoque, modo y perfil de rendimiento) en un único ResolvedFrostTheme sin fugas.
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

    private var cachedTypefaceThemeId: String? = null
    private var cachedTypeface: Typeface? = null
    private var cachedBackgroundThemeId: String? = null
    private var latestSystemNightMode: Boolean = isSystemNightActive()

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
            }.collect { (prefs, themes) ->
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
            withContext(Dispatchers.Main) {
                reloadInstalledThemesSync()
            }
            if (applyNow) {
                applyThemeById(finalId)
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

    suspend fun applyThemeById(themeId: String) {
        val entry = _installedThemes.value.firstOrNull { it.id == themeId }
            ?: run {
                fallbackToDefault(themeId, "No se encontró el tema '$themeId'.")
                return
            }

        CrashReporter.markThemeLoadAttempt(appContext, entry.id)
        try {
            CrashReporter.recordAction("Aplicar tema: ${entry.spec.name} (${entry.id})")
            preferencesRepository.setActiveThemeId(entry.id)
            preferencesRepository.setThemeMode(entry.spec.mode)
            preferencesRepository.setDesktopTextScale(entry.spec.typography.textScale)
            preferencesRepository.setPerformanceProfile(entry.spec.animations.profile)
            preferencesRepository.setBlurEnabled(entry.spec.blur.enabled)
            applyResolvedState(preferencesRepository.getSnapshot(), _installedThemes.value)
        } catch (t: Throwable) {
            fallbackToDefault(entry.id, "Error al aplicar el tema: ${t.message}", t)
        } finally {
            CrashReporter.clearThemeLoadAttempt(appContext)
        }
    }

    suspend fun deleteCustomTheme(themeId: String): Boolean = withContext(Dispatchers.IO) {
        val entry = _installedThemes.value.firstOrNull { it.id == themeId } ?: return@withContext false
        if (entry.isBuiltIn) return@withContext false

        val wasActive = preferencesRepository.getSnapshot().activeThemeId == themeId
        val deleted = entry.installDir?.deleteRecursively() ?: false
        withContext(Dispatchers.Main) {
            reloadInstalledThemesSync()
        }
        if (wasActive) {
            applyThemeById(DEFAULT_LIGHT_THEME_ID)
        }
        CrashReporter.recordAction("Tema eliminado: ${entry.spec.name} ($themeId)")
        deleted
    }

    fun buildExportSpecForCurrent(): Pair<FrostThemeSpec, File?> {
        val currentResolved = _resolvedTheme.value
        val activeEntry = _installedThemes.value.firstOrNull { it.id == currentResolved.themeId }
        val baseSpec = activeEntry?.spec ?: FrostThemeSpec()
        val exportSpec = baseSpec.copy(
            id = "${ThemeJsonCodec.sanitizeId(baseSpec.id)}_custom",
            name = "${baseSpec.name} (Exportado)",
            mode = if (currentResolved.isDark) ThemeMode.DARK else ThemeMode.LIGHT,
            typography = baseSpec.typography.copy(textScale = currentResolved.textScale),
            animations = baseSpec.animations.copy(profile = currentResolved.performanceProfile),
            blur = baseSpec.blur.copy(enabled = currentResolved.blurEnabled)
        )
        return exportSpec to activeEntry?.installDir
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
        CrashReporter.clearThemeLoadAttempt(appContext)
        CrashReporter.recordThemeFailureReport(appContext, failedThemeId, reason, throwable)
        preferencesRepository.setActiveThemeId(DEFAULT_LIGHT_THEME_ID)
        preferencesRepository.setThemeMode(ThemeMode.SYSTEM)
        _themeMessages.tryEmit("Tema '$failedThemeId' falló; se restauró el tema por defecto.")
    }

    private suspend fun applyResolvedState(
        prefs: FrostPreferences,
        themes: List<InstalledThemeEntry>
    ) {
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

        // Cargar/liberar fondo de pantalla opcional respetando presupuesto de RAM
        val bgPath = if (!spec.background.imageFile.isNullOrBlank() && activeEntry.installDir != null) {
            File(activeEntry.installDir, spec.background.imageFile).absolutePath
        } else {
            null
        }
        if (bgPath == null) {
            if (_activeBackgroundBitmap.value != null) {
                _activeBackgroundBitmap.value = null
            }
            cachedBackgroundThemeId = spec.id
        } else if (cachedBackgroundThemeId != spec.id || _activeBackgroundBitmap.value == null) {
            val bgFile = File(bgPath)
            val decoded = withContext(Dispatchers.IO) {
                ThemePackageManager.decodeSampledBackground(bgFile)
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

        val isDark = when (prefs.themeMode) {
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
            if (isDark) Color.WHITE else Color.WHITE,
            if (isDark) 0.06f else 0.35f
        )

        val textSecondaryColor = ColorUtils.blendARGB(textColor, surfaceColor, 0.32f)
        val outlineColor = ColorUtils.setAlphaComponent(textColor, if (isDark) 42 else 36)
        val folderBorderColor = when (val fb = spec.colors.folderBorder) {
            null -> outlineColor
            ThemeColorSource.Wallpaper -> ColorUtils.setAlphaComponent(accentColor, if (isDark) 110 else 86)
            is ThemeColorSource.Fixed -> fb.argb
        }
        val glassBorderColor = when (val gb = spec.colors.glassBorder) {
            null -> ColorUtils.setAlphaComponent(
                if (isDark) Color.WHITE else ColorUtils.blendARGB(Color.WHITE, accentColor, 0.22f),
                if (isDark) 62 else 115
            )
            ThemeColorSource.Wallpaper -> ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(Color.WHITE, accentColor, 0.45f),
                if (isDark) 86 else 128
            )
            is ThemeColorSource.Fixed -> gb.argb
        }
        val glowStrength = spec.shapes.glassGlow.coerceIn(0f, 1f)
        val glassBorderHighlightColor = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(glassBorderColor, Color.WHITE, (0.55f + glowStrength * 0.45f).coerceIn(0f, 1f)),
            (110 + glowStrength * 125f).toInt().coerceIn(40, 245)
        )
        val homeScrimColor = when (val scrimSrc = spec.colors.scrim) {
            is ThemeColorSource.Fixed -> ColorUtils.setAlphaComponent(
                scrimSrc.argb,
                Color.alpha(scrimSrc.argb).coerceIn(24, 140)
            )
            ThemeColorSource.Wallpaper -> if (isDark) 0x3608121B else 0x240A1520
        }

        // Perfil de rendimiento
        val profile = prefs.performanceProfile
        val effectiveBlurEnabled = when (profile) {
            PerformanceProfile.LIGHT -> false
            PerformanceProfile.BALANCED, PerformanceProfile.FULL ->
                prefs.blurEnabled && spec.blur.enabled
        }
        val effectiveBlurRadiusPx = when {
            !effectiveBlurEnabled -> 0
            profile == PerformanceProfile.BALANCED -> spec.blur.maxRadiusPx.coerceAtMost(48)
            else -> spec.blur.maxRadiusPx
        }
        val durationMultiplier = when (profile) {
            PerformanceProfile.LIGHT -> 0.45f
            PerformanceProfile.BALANCED -> 1.0f
            PerformanceProfile.FULL -> 1.25f
        }
        val baseFolderDuration = spec.animations.folderOpenDurationMs ?: spec.animations.folderDurationMs

        val resolved = ResolvedFrostTheme(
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
            folderBorderWidthDp = spec.shapes.folderBorderWidthDp,
            dockCornerRadiusDp = spec.shapes.dockCornerRadiusDp,
            widgetStyle = spec.widgets.style,
            glassBorderColor = glassBorderColor,
            glassBorderHighlightColor = glassBorderHighlightColor,
            glassBorderWidthDp = spec.shapes.glassBorderWidthDp,
            glassGlow = glowStrength,
            glassShadowAlpha = spec.shapes.glassShadowAlpha.coerceIn(0f, 1f),
            textScale = prefs.desktopTextScale.coerceIn(
                ThemeJsonCodec.MIN_TEXT_SCALE,
                ThemeJsonCodec.MAX_TEXT_SCALE
            ),
            typeface = typeface,
            performanceProfile = profile,
            drawerDurationMs = (spec.animations.drawerDurationMs * durationMultiplier).toLong().coerceAtLeast(0L),
            folderDurationMs = (baseFolderDuration * durationMultiplier).toLong().coerceAtLeast(0L),
            folderOpenStyle = spec.animations.folderOpenStyle,
            launchDurationMs = (spec.animations.launchDurationMs * durationMultiplier).toLong().coerceAtLeast(0L),
            backgroundImagePath = bgPath,
            backgroundScaleType = spec.background.scaleType,
            allowParallaxHook = profile == PerformanceProfile.FULL,
            allowParticlesHook = profile == PerformanceProfile.FULL
        )
        _resolvedTheme.value = resolved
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
