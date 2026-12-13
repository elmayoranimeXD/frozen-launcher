package com.example

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.ContextThemeWrapper
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.example.cache.AppIconCache
import com.example.crash.CrashReporter
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ThemeMode
import com.example.theme.FrostThemeSpec
import com.example.theme.RevertThemeResult
import com.example.theme.ThemeAnimationsSpec
import com.example.theme.ThemeColorSource
import com.example.theme.ThemeJsonCodec
import com.example.theme.ThemeManager
import com.example.theme.ThemePackageManager
import com.example.theme.ThemeShapesSpec
import com.example.theme.ThemeTransparencySpec
import com.example.theme.ThemeValidationException
import com.example.theme.ThemeWidgetsSpec
import com.example.theme.ValidationSeverity
import com.example.ui.home.DesktopWidgetView
import com.example.ui.settings.SettingsFragment
import com.example.ui.settings.ThemePreviewDialogHelper
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeSystemV3dTest {

    private fun resolveRepoFile(relativeFromRepoRoot: String): File {
        val candidates = listOf(
            File(relativeFromRepoRoot),
            File("..", relativeFromRepoRoot),
            File("app", relativeFromRepoRoot)
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }

    private fun extractJsonBlocks(markdown: String): List<String> {
        val regex = Regex("```json\\s*(.*?)\\s*```", RegexOption.DOT_MATCHES_ALL)
        return regex.findAll(markdown).map { it.groupValues[1].trim() }.toList()
    }

    private fun buildZipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
        return ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                entries.forEach { (name, data) ->
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(data)
                    zos.closeEntry()
                }
            }
            baos.toByteArray()
        }
    }

    private fun createSamplePngBytes(width: Int = 128, height: Int = 128, color: Int = Color.CYAN): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    // -------------------------------------------------------------------------
    // Documentación TEMA_PARA_IA.md sincronizada y completa + Casos A y B
    // -------------------------------------------------------------------------

    @Test
    fun `documentation TEMA_PARA_IA matches between docs and assets and covers all engine fields`() {
        val docsFile = resolveRepoFile("docs/TEMA_PARA_IA.md")
        val assetsFile = resolveRepoFile("app/src/main/assets/TEMA_PARA_IA.md")
        assertTrue("docs/TEMA_PARA_IA.md debe existir", docsFile.exists())
        assertTrue("app/src/main/assets/TEMA_PARA_IA.md debe existir", assetsFile.exists())

        val docsText = docsFile.readText(StandardCharsets.UTF_8)
        val assetsText = assetsFile.readText(StandardCharsets.UTF_8)
        assertEquals("docs y assets de TEMA_PARA_IA.md deben ser idénticos", docsText, assetsText)

        // Comprobar que cada campo real del motor está documentado explícitamente
        val requiredEngineFields = listOf(
            "schemaVersion", "id", "name", "version", "mode",
            "colors", "accent", "surface", "text", "scrim", "folderBorder", "glassBorder", "appBarTint",
            "transparency", "dock", "drawer", "settings", "folders", "widgets",
            "blur", "enabled", "maxRadiusPx",
            "shapes", "iconCornerRadiusDp", "folderCornerRadiusDp", "dockCornerRadiusDp",
            "floatingFolderCornerRadiusDp", "widgetCornerRadiusDp", "appBarCornerRadiusDp", "folderBorderWidthDp",
            "glassBorderWidthDp", "glassGlow", "glassShadowAlpha",
            "style", "glass", "solid", "minimal",
            "typography", "fontFile", "textScale",
            "animations", "profile", "drawerDurationMs", "folderDurationMs",
            "launchDurationMs", "folderOpenStyle", "folderOpenDurationMs",
            "background", "imageFile", "scaleType", "centerCrop", "fitCenter", "focusX", "focusY",
            "TECNO KJ6", "Cómo pedir un tema a una IA"
        )
        requiredEngineFields.forEach { key ->
            assertTrue("TEMA_PARA_IA.md debe documentar '$key'", assetsText.contains(key))
        }
    }

    @Test
    fun `Case A and Case B - embedded Light and Dark examples in TEMA_PARA_IA validate cleanly without warnings`() {
        val assetsFile = resolveRepoFile("app/src/main/assets/TEMA_PARA_IA.md")
        val markdown = assetsFile.readText(StandardCharsets.UTF_8)
        val jsonExamples = extractJsonBlocks(markdown)
        assertTrue("TEMA_PARA_IA.md debe contener al menos 2 ejemplos JSON (claro y oscuro)", jsonExamples.size >= 2)

        // Caso A: Tema claro válido
        val lightReport = ThemeJsonCodec.validateAndParse(jsonExamples[0], sourceName = "ejemplo_claro")
        assertTrue("El ejemplo claro debe ser válido: ${lightReport.formatForUserAndAi()}", lightReport.isValid)
        assertEquals(0, lightReport.blockingErrors.size)
        assertEquals(0, lightReport.warnings.size)
        val lightSpec = lightReport.spec!!
        assertEquals(ThemeMode.LIGHT, lightSpec.mode)
        assertEquals(PerformanceProfile.BALANCED, lightSpec.animations.profile)
        assertEquals(ThemeWidgetsSpec.STYLE_GLASS, lightSpec.widgets.style)

        // Caso B: Tema oscuro válido
        val darkReport = ThemeJsonCodec.validateAndParse(jsonExamples[1], sourceName = "ejemplo_oscuro")
        assertTrue("El ejemplo oscuro debe ser válido: ${darkReport.formatForUserAndAi()}", darkReport.isValid)
        assertEquals(0, darkReport.blockingErrors.size)
        assertEquals(0, darkReport.warnings.size)
        val darkSpec = darkReport.spec!!
        assertEquals(ThemeMode.DARK, darkSpec.mode)
        assertEquals(PerformanceProfile.FULL, darkSpec.animations.profile)
        assertEquals(ThemeAnimationsSpec.STYLE_SPRING, darkSpec.animations.folderOpenStyle)
    }

    // -------------------------------------------------------------------------
    // Caso C: Campos desconocidos -> válido + advertencias no bloqueantes
    // -------------------------------------------------------------------------

    @Test
    fun `Case C - unknown keys are ignored with non-blocking structured warnings`() {
        val json = """
            {
              "schemaVersion": 1,
              "name": "Tema Campos Extra",
              "aiAuthor": "Gemini",
              "colors": {
                "accent": "#FF3B82F6",
                "neonHighlight": "#FF00FF00"
              },
              "shapes": {
                "iconCornerRadiusDp": 16,
                "futurePolygonSides": 6
              }
            }
        """.trimIndent()

        val report = ThemeJsonCodec.validateAndParse(json, sourceName = "unknown_keys.json")
        assertTrue(report.isValid)
        assertTrue(report.blockingErrors.isEmpty())
        val warnedFields = report.warnings.map { it.field }.toSet()
        assertTrue(warnedFields.contains("aiAuthor"))
        assertTrue(warnedFields.contains("colors.neonHighlight"))
        assertTrue(warnedFields.contains("shapes.futurePolygonSides"))
    }

    // -------------------------------------------------------------------------
    // Caso D: Valores numéricos fuera de rango -> clamping + advertencias
    // -------------------------------------------------------------------------

    @Test
    fun `Case D - out of range numeric values clamp to safe limits and produce structured warnings`() {
        val json = """
            {
              "schemaVersion": 1,
              "name": "Tema Fuera Rango",
              "transparency": {
                "dock": 1.9,
                "drawer": -0.5,
                "widgets": 2.4
              },
              "blur": { "enabled": true, "maxRadiusPx": 250 },
              "shapes": {
                "iconCornerRadiusDp": 99.0,
                "dockCornerRadiusDp": -8.0,
                "glassBorderWidthDp": 12.0,
                "glassGlow": 3.0,
                "glassShadowAlpha": -0.2
              },
              "typography": { "textScale": 5.0 },
              "animations": { "drawerDurationMs": 9999 }
            }
        """.trimIndent()

        val report = ThemeJsonCodec.validateAndParse(json, sourceName = "clamped.json")
        assertTrue(report.isValid)
        val spec = report.spec!!
        assertEquals(1.0f, spec.transparency.dock, 0.001f)
        assertEquals(0.0f, spec.transparency.drawer, 0.001f)
        assertEquals(1.0f, spec.transparency.widgets!!, 0.001f)
        assertEquals(ThemeJsonCodec.MAX_BLUR_RADIUS_PX, spec.blur.maxRadiusPx)
        assertEquals(ThemeJsonCodec.MAX_ICON_RADIUS_DP, spec.shapes.iconCornerRadiusDp, 0.001f)
        assertEquals(0.0f, spec.shapes.dockCornerRadiusDp, 0.001f)
        assertEquals(ThemeJsonCodec.MAX_BORDER_WIDTH_DP, spec.shapes.glassBorderWidthDp, 0.001f)
        assertEquals(1.0f, spec.shapes.glassGlow, 0.001f)
        assertEquals(0.0f, spec.shapes.glassShadowAlpha, 0.001f)
        assertEquals(ThemeJsonCodec.MAX_TEXT_SCALE, spec.typography.textScale, 0.001f)
        assertEquals(ThemeJsonCodec.MAX_ANIM_DURATION_MS, spec.animations.drawerDurationMs)

        assertTrue(report.warnings.size >= 10)
        val dockWarning = report.warnings.first { it.field == "transparency.dock" }
        assertTrue(dockWarning.allowedRange.contains("0.0"))
        assertTrue(dockWarning.allowedRange.contains("1.0"))
    }

    // -------------------------------------------------------------------------
    // Caso E: ZIP sin theme.json
    // -------------------------------------------------------------------------

    @Test
    fun `Case E - ZIP without theme json fails with structured error on theme json`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val zipBytes = buildZipBytes(listOf("wallpaper.png" to createSamplePngBytes()))

        val result = ThemePackageManager.inspectAndStageStream(context, zipBytes.inputStream(), "sin_json.zip")
        assertTrue(result.isFailure)
        val ex = result.exceptionOrNull() as ThemeValidationException
        assertFalse(ex.report.isValid)
        assertEquals("theme.json", ex.report.blockingErrors.first().field)
        val formatted = ex.report.formatForUserAndAi()
        assertTrue(formatted.contains("Campo: theme.json"))
        assertTrue(formatted.contains("Valor permitido:"))
    }

    // -------------------------------------------------------------------------
    // Caso F: Imagen demasiado grande y ZIP por encima del límite
    // -------------------------------------------------------------------------

    @Test
    fun `Case F - oversized image and oversized ZIP fail with structured errors before decoding`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Entrada de imagen > 20 MB
        val hugeImgBytes = ByteArray(ThemePackageManager.MAX_IMAGE_FILE_BYTES.toInt() + 1024) { 0x55 }
        val oversizedImgZip = buildZipBytes(
            listOf(
                "theme.json" to """{"schemaVersion":1,"name":"Big Img","background":{"imageFile":"huge.webp"}}""".toByteArray(),
                "huge.webp" to hugeImgBytes
            )
        )
        val imgRes = ThemePackageManager.inspectAndStageStream(context, oversizedImgZip.inputStream(), "big_img.zip")
        assertTrue(imgRes.isFailure)
        val imgEx = imgRes.exceptionOrNull() as ThemeValidationException
        assertEquals(ValidationSeverity.ERROR, imgEx.report.blockingErrors.first().severity)
        assertTrue(imgEx.report.blockingErrors.first().field.startsWith("zip."))

        // 2. ZIP con más de MAX_ZIP_ENTRIES (24) archivos
        val manyEntries = mutableListOf<Pair<String, ByteArray>>(
            "theme.json" to """{"schemaVersion":1,"name":"Too Many"}""".toByteArray()
        )
        repeat(ThemePackageManager.MAX_ZIP_ENTRIES + 1) { idx ->
            manyEntries.add("img_$idx.png" to byteArrayOf(1, 2, 3))
        }
        val manyZip = buildZipBytes(manyEntries)
        val manyRes = ThemePackageManager.inspectAndStageStream(context, manyZip.inputStream(), "too_many.zip")
        assertTrue(manyRes.isFailure)
        val manyEx = manyRes.exceptionOrNull() as ThemeValidationException
        assertEquals("zip.entries", manyEx.report.blockingErrors.first().field)

        // 3. ZIP total > 24 MB usando 2 imágenes de 13 MB c/u (< 20 MB individual, > 24 MB total)
        val partBytes = ByteArray(13_000_000) { 0x2A }
        val oversizedTotalZip = buildZipBytes(
            listOf(
                "theme.json" to """{"schemaVersion":1,"name":"Huge Total"}""".toByteArray(),
                "a.png" to partBytes,
                "b.png" to partBytes
            )
        )
        val totalRes = ThemePackageManager.inspectAndStageStream(context, oversizedTotalZip.inputStream(), "big_total.zip")
        assertTrue(totalRes.isFailure)
        val totalEx = totalRes.exceptionOrNull() as ThemeValidationException
        assertEquals("zip.totalSize", totalEx.report.blockingErrors.first().field)
    }

    // -------------------------------------------------------------------------
    // Caso G: Fuente inválida o corrupta dentro del ZIP
    // -------------------------------------------------------------------------

    @Test
    fun `Case G - corrupt font file inside ZIP is rejected with structured error on typography fontFile`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeFontZip = buildZipBytes(
            listOf(
                "theme.json" to """{"schemaVersion":1,"name":"Bad Font","typography":{"fontFile":"fonts/bad.ttf"}}""".toByteArray(),
                "fonts/bad.ttf" to "not a real truetype font payload at all".toByteArray()
            )
        )

        val result = ThemePackageManager.inspectAndStageStream(context, fakeFontZip.inputStream(), "bad_font.zip")
        assertTrue(result.isFailure)
        val ex = result.exceptionOrNull() as ThemeValidationException
        val err = ex.report.blockingErrors.first()
        assertEquals("typography.fontFile", err.field)
        assertEquals("fonts/bad.ttf", err.relatedFile)
    }

    // -------------------------------------------------------------------------
    // Caso H: schemaVersion incompatible
    // -------------------------------------------------------------------------

    @Test
    fun `Case H - incompatible or missing schemaVersion produces structured error`() {
        val incompatible = ThemeJsonCodec.validateAndParse(
            """{"schemaVersion": 2, "name": "Futuro Incompatible"}""",
            sourceName = "v2.json"
        )
        assertFalse(incompatible.isValid)
        assertEquals("schemaVersion", incompatible.blockingErrors.first().field)
        assertEquals("2", incompatible.blockingErrors.first().receivedValue)

        val missing = ThemeJsonCodec.validateAndParse(
            """{"name": "Sin Versión"}""",
            sourceName = "missing_schema.json"
        )
        assertFalse(missing.isValid)
        assertEquals("schemaVersion", missing.blockingErrors.first().field)
    }

    // -------------------------------------------------------------------------
    // Caso I: ZIP con rutas inseguras (Zip Slip) y ejecutables
    // -------------------------------------------------------------------------

    @Test
    fun `Case I - ZIP with traversal paths, backslash, absolute path, or executables fails cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val badPaths = listOf("../escape.png", "/abs.png", "sub\\win.png", "evil.dex", "script.sh")
        for (entryName in badPaths) {
            val zipBytes = buildZipBytes(
                listOf(
                    "theme.json" to """{"schemaVersion":1,"name":"Unsafe"}""".toByteArray(),
                    entryName to byteArrayOf(1, 2, 3, 4)
                )
            )
            val res = ThemePackageManager.inspectAndStageStream(context, zipBytes.inputStream(), "unsafe.zip")
            assertTrue("Debe rechazar entrada '$entryName'", res.isFailure)
            val ex = res.exceptionOrNull() as ThemeValidationException
            assertEquals("zip.entry", ex.report.blockingErrors.first().field)
        }
    }

    // -------------------------------------------------------------------------
    // Caso J: Aplicar un tema y volver al tema anterior (y casos borde)
    // -------------------------------------------------------------------------

    @Test
    fun `Case J - apply theme and revert restores exact previous theme and visual prefs, guards stale token and deleted theme`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.resetForTest(context)
        val prefsRepo = PreferencesRepository(context)
        prefsRepo.setActiveThemeId(ThemeManager.DEFAULT_LIGHT_THEME_ID)
        prefsRepo.setThemeMode(ThemeMode.LIGHT)
        prefsRepo.setDesktopTextScale(1.15f)
        prefsRepo.setPerformanceProfile(PerformanceProfile.BALANCED)
        prefsRepo.setBlurEnabled(true)

        val manager = ThemeManager(context, prefsRepo)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // 1. Instalar tema B personalizado con escala 1.35, modo oscuro, perfil Ligero y blur OFF
        val specB = FrostThemeSpec(
            id = "tema_b_custom",
            name = "Tema B Oscuro",
            mode = ThemeMode.DARK,
            typography = com.example.theme.ThemeTypographySpec(textScale = 1.35f),
            animations = ThemeAnimationsSpec(profile = PerformanceProfile.LIGHT),
            blur = com.example.theme.ThemeBlurSpec(enabled = false, maxRadiusPx = 0)
        )
        val stagedB = ThemePackageManager.inspectAndStageJson(
            context = context,
            jsonText = ThemeJsonCodec.toJson(specB)
        ).getOrThrow()
        val entryB = manager.installAndMaybeApplyStagedTheme(stagedB, applyNow = false).getOrThrow()

        // Aplicar tema B registrando snapshot de reversión
        val eventAB = manager.applyThemeById(entryB.id, recordUndo = true)
        assertNotNull(eventAB)
        assertNotNull(manager.pendingUndo.value)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(entryB.id, prefsRepo.getSnapshot().activeThemeId)
        assertEquals(ThemeMode.DARK, prefsRepo.getSnapshot().themeMode)
        assertEquals(1.35f, prefsRepo.getSnapshot().desktopTextScale, 0.01f)
        assertEquals(PerformanceProfile.LIGHT, prefsRepo.getSnapshot().performanceProfile)
        assertFalse(prefsRepo.getSnapshot().blurEnabled)

        // 2. Pulsar "Volver al tema anterior" -> restaura exactamente el anterior + prefs visuales
        val revertResult = manager.revertToPreviousTheme(eventAB!!.previousSnapshot)
        assertTrue(revertResult is RevertThemeResult.Restored)
        assertEquals(null, manager.pendingUndo.value)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(ThemeManager.DEFAULT_LIGHT_THEME_ID, prefsRepo.getSnapshot().activeThemeId)
        assertEquals(ThemeMode.LIGHT, prefsRepo.getSnapshot().themeMode)
        assertEquals(1.15f, prefsRepo.getSnapshot().desktopTextScale, 0.01f)
        assertEquals(PerformanceProfile.BALANCED, prefsRepo.getSnapshot().performanceProfile)
        assertTrue(prefsRepo.getSnapshot().blurEnabled)

        // 3. Token obsoleto: aplicar B y luego C -> el token B no debe revertir C
        val eventOld = manager.applyThemeById(entryB.id, recordUndo = true)!!
        val eventNew = manager.applyThemeById(ThemeManager.DEFAULT_DARK_THEME_ID, recordUndo = true)!!
        assertEquals(RevertThemeResult.StaleIgnored, manager.revertToPreviousTheme(eventOld.previousSnapshot))
        assertEquals(ThemeManager.DEFAULT_DARK_THEME_ID, prefsRepo.getSnapshot().activeThemeId)

        // 4. Si el tema anterior (B) se borra después de cambiar a C -> hace fallback al por defecto
        val snapshotFromB = eventNew.previousSnapshot
        assertEquals(entryB.id, snapshotFromB.themeId)
        manager.deleteCustomTheme(entryB.id)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val deletedRevert = manager.revertToPreviousTheme(snapshotFromB)
        assertTrue(deletedRevert is RevertThemeResult.FallbackToDefault)
        assertEquals(ThemeManager.DEFAULT_LIGHT_THEME_ID, prefsRepo.getSnapshot().activeThemeId)

        prefsRepo.setThemeMode(ThemeMode.SYSTEM)
        manager.wallpaperColorResolver.stopListening()
        CrashReporter.resetForTest(context)
    }

    // -------------------------------------------------------------------------
    // Caso K: Exportar tema actual y volver a importarlo (round-trip)
    // -------------------------------------------------------------------------

    @Test
    fun `Case K - export current theme as shareable ZIP and reimport round-trip preserves spec and background`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.resetForTest(context)
        val prefsRepo = PreferencesRepository(context)
        val manager = ThemeManager(context, prefsRepo)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        val customJson = """
            {
              "schemaVersion": 1,
              "id": "nord_roundtrip",
              "name": "Nord Roundtrip",
              "version": "1.2.3",
              "mode": "dark",
              "colors": {
                "accent": "#FF88C0D0",
                "surface": "#FF2E3440",
                "text": "#FFECEFF4",
                "scrim": "#551B2028",
                "folderBorder": "#6688C0D0",
                "glassBorder": "#77D8DEE9"
              },
              "transparency": {
                "dock": 0.22,
                "drawer": 0.28,
                "settings": 0.19,
                "folders": 0.24,
                "widgets": 0.25
              },
              "blur": { "enabled": true, "maxRadiusPx": 52 },
              "shapes": {
                "iconCornerRadiusDp": 12.0,
                "folderCornerRadiusDp": 22.0,
                "dockCornerRadiusDp": 24.0,
                "floatingFolderCornerRadiusDp": 26.0,
                "widgetCornerRadiusDp": 20.0,
                "folderBorderWidthDp": 1.5,
                "glassBorderWidthDp": 1.4,
                "glassGlow": 0.70,
                "glassShadowAlpha": 0.30
              },
              "widgets": { "style": "glass" },
              "typography": { "fontFile": null, "textScale": 1.1 },
              "animations": {
                "profile": "full",
                "drawerDurationMs": 200,
                "folderDurationMs": 180,
                "launchDurationMs": 190,
                "folderOpenStyle": "spring",
                "folderOpenDurationMs": 210
              }
            }
        """.trimIndent()
        val pngBytes = createSamplePngBytes(width = 64, height = 64, color = 0xFF2E3440.toInt())
        // Declarar background en JSON
        val jsonWithBg = customJson.dropLast(1) + ""","background": {"imageFile": "bg.png", "scaleType": "fitCenter"}}"""
        val stagedIn = ThemePackageManager.inspectAndStageStream(
            context,
            buildZipBytes(listOf("theme.json" to jsonWithBg.toByteArray(), "bg.png" to pngBytes)).inputStream(),
            "nord_roundtrip.zip"
        ).getOrThrow()

        val installed = manager.installAndMaybeApplyStagedTheme(stagedIn, applyNow = true).getOrThrow()
        shadowOf(android.os.Looper.getMainLooper()).idle()

        val (exportSpec, exportDir) = manager.buildExportSpecForCurrent()
        assertEquals("nord_roundtrip_custom", exportSpec.id)
        assertTrue(exportSpec.name.contains("Nord Roundtrip"))
        val shareZipFile = ThemePackageManager.buildShareableTemplateZip(context, exportSpec, exportDir).getOrThrow()
        assertTrue(shareZipFile.exists() && shareZipFile.length() > 0L)

        // Reimportar el ZIP exportado
        val reimported = ThemePackageManager.inspectAndStageStream(
            context,
            shareZipFile.inputStream(),
            shareZipFile.name
        ).getOrThrow()

        try {
            assertEquals(exportSpec.name, reimported.spec.name)
            assertEquals(ThemeMode.DARK, reimported.spec.mode)
            assertEquals(ThemeColorSource.Fixed(0xFF88C0D0.toInt()), reimported.spec.colors.accent)
            assertEquals(ThemeWidgetsSpec.STYLE_GLASS, reimported.spec.widgets.style)
            assertEquals(ThemePackageManager.OPTIMIZED_BG_FILENAME, reimported.spec.background.imageFile)
            assertNotNull(reimported.backgroundBitmap)
        } finally {
            reimported.stagingDir.deleteRecursively()
            shareZipFile.delete()
            manager.deleteCustomTheme(installed.id)
            prefsRepo.setActiveThemeId(ThemeManager.DEFAULT_LIGHT_THEME_ID)
            prefsRepo.setThemeMode(ThemeMode.SYSTEM)
            manager.wallpaperColorResolver.stopListening()
            CrashReporter.resetForTest(context)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    // -------------------------------------------------------------------------
    // Pegar JSON + Imagen aparte + Vista previa ampliada + Clipboard
    // -------------------------------------------------------------------------

    @Test
    fun `inspectAndStageJson and inspectAndStageBackgroundForSpec validate and stage optional background URI`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tmpBgFile = File(context.cacheDir, "picked_bg_test.png").apply {
            writeBytes(createSamplePngBytes(96, 192, Color.BLUE))
        }
        try {
            val json = """
                {
                  "schemaVersion": 1,
                  "id": "pegado_test",
                  "name": "Tema Pegado",
                  "mode": "dark",
                  "colors": { "accent": "#FF22D3EE", "surface": "#FF0F172A", "text": "#FFF8FAFC", "scrim": "#44000000" },
                  "transparency": { "dock": 0.2, "drawer": 0.25, "settings": 0.15, "folders": 0.2 },
                  "blur": { "enabled": true, "maxRadiusPx": 40 },
                  "shapes": { "iconCornerRadiusDp": 14, "folderCornerRadiusDp": 24, "dockCornerRadiusDp": 26 },
                  "widgets": { "style": "glass" }
                }
            """.trimIndent()
            val staged = ThemePackageManager.inspectAndStageJson(
                context = context,
                jsonText = json,
                optionalBackgroundUri = Uri.fromFile(tmpBgFile)
            ).getOrThrow()
            assertEquals("Tema Pegado", staged.spec.name)
            assertEquals(ThemePackageManager.OPTIMIZED_BG_FILENAME, staged.spec.background.imageFile)
            assertNotNull(staged.backgroundBitmap)
            staged.stagingDir.deleteRecursively()

            // Imagen aparte sobre especificación base
            val bgOnlyStaged = ThemePackageManager.inspectAndStageBackgroundForSpec(
                context = context,
                baseSpec = FrostThemeSpec(),
                sourceDir = null,
                backgroundUri = Uri.fromFile(tmpBgFile)
            ).getOrThrow()
            assertEquals(ThemePackageManager.OPTIMIZED_BG_FILENAME, bgOnlyStaged.spec.background.imageFile)
            assertNotNull(bgOnlyStaged.backgroundBitmap)
            bgOnlyStaged.stagingDir.deleteRecursively()
        } finally {
            tmpBgFile.delete()
        }
    }

    @Test
    fun `ThemePreviewDialogHelper renders desktop tiles, dock, widget, and open folder before applying and releases on cancel`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val themedCtx = ContextThemeWrapper(appContext, R.style.Theme_FrostLauncher)
        val prefsRepo = PreferencesRepository(appContext)
        val themeManager = ThemeManager(appContext, prefsRepo)
        val iconCache = AppIconCache(appContext)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        val staged = ThemePackageManager.inspectAndStageJson(
            context = appContext,
            jsonText = """
                {
                  "schemaVersion": 1,
                  "id": "preview_live_test",
                  "name": "Vista En Vivo",
                  "mode": "dark",
                  "colors": { "accent": "#FF38BDF8", "surface": "#FF0E1726", "text": "#FFFFFFFF", "scrim": "#55060B14" },
                  "widgets": { "style": "glass" }
                }
            """.trimIndent()
        ).getOrThrow()

        var cancelCalled = false
        val dialog = ThemePreviewDialogHelper.showPreviewDialog(
            context = themedCtx,
            themeManager = themeManager,
            staged = staged,
            iconCache = iconCache,
            onApply = {},
            onInstallOnly = {},
            onCancel = { cancelCalled = true }
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(dialog.isShowing)
        // 1+2) Dock real (`homeDrawerHandle`)
        assertNotNull(dialog.findViewById<View>(R.id.homeDrawerHandle))
        // 3) Widget real (`widgetGlassCard` dentro de `DesktopWidgetView`)
        assertNotNull(dialog.findViewById<View>(R.id.widgetGlassCard))
        // 4) Carpeta abierta real (`folderOverlayCard` y `rvOpenFolderApps`)
        val folderCard = dialog.findViewById<View>(R.id.folderOverlayCard)
        val rvFolder = dialog.findViewById<RecyclerView>(R.id.rvOpenFolderApps)
        assertNotNull(folderCard)
        assertNotNull(rvFolder)
        assertNotNull(rvFolder!!.adapter)

        // Cancelar libera adapter del preview y dispara onCancel
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(cancelCalled)
        assertEquals(null, rvFolder.adapter)

        staged.stagingDir.deleteRecursively()
        themeManager.wallpaperColorResolver.stopListening()
    }

    @Test
    fun `SettingsFragment copies TEMA_PARA_IA, copies validation errors, and shows 10s revert snackbar`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.resetForTest(context)
        ShadowAlertDialog.reset()
        val app = context.applicationContext as FrostLauncherApp
        runBlocking {
            app.preferencesRepository.applyThemePreferencesBatch(
                themeId = ThemeManager.DEFAULT_LIGHT_THEME_ID,
                themeMode = ThemeMode.LIGHT,
                textScale = 1.0f,
                performanceProfile = PerformanceProfile.BALANCED,
                blurEnabled = true
            )
        }
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        var installedId: String? = null
        try {
            shadowOf(android.os.Looper.getMainLooper()).idle()

            // Abrir Ajustes en el contenedor único
            activity.findViewById<View>(R.id.btnHomeSettings).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val fragment = activity.supportFragmentManager.findFragmentById(R.id.overlayContainer) as? SettingsFragment
            assertNotNull(fragment)

            // 1. Pulsar "Copiar instrucciones para IA"
            val copyBtn = activity.findViewById<View>(R.id.btnCopyAiInstructions)
            assertNotNull(copyBtn)
            copyBtn.performClick()

            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            var copied = ""
            repeat(60) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                if (copied.contains("schemaVersion")) return@repeat
                Thread.sleep(25)
            }
            assertTrue("El portapapeles debe recibir TEMA_PARA_IA.md", copied.contains("schemaVersion"))
            assertTrue(copied.contains("Cómo pedir un tema a una IA"))

            // 2. Probar "Pegar JSON" con schemaVersion inválido -> diálogo de error -> "Copiar errores"
            val pasteBtn = activity.findViewById<View>(R.id.btnImportThemeJson)
            assertNotNull(pasteBtn)
            pasteBtn.performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val pasteDialog = ShadowAlertDialog.getLatestDialog() as? AlertDialog
            assertNotNull(pasteDialog)
            val editText = findEditTextInView(pasteDialog!!.window!!.decorView)
            assertNotNull(editText)
            editText!!.setText("""{"schemaVersion": 99, "name": "Mal"}""")
            pasteDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()

            var errDialog: AlertDialog? = null
            repeat(60) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                val latest = ShadowAlertDialog.getLatestDialog() as? AlertDialog
                if (latest != null && latest !== pasteDialog) {
                    errDialog = latest
                    return@repeat
                }
                Thread.sleep(25)
            }
            assertNotNull("Debe abrirse el diálogo estructurado de error de validación", errDialog)
            errDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val copiedErr = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            assertTrue("Debe copiar reporte estructurado con 'Campo: schemaVersion'", copiedErr.contains("Campo: schemaVersion"))

            // Dejar caducar los Snackbars breves anteriores (entrada -> timeout -> salida) antes del tema con Undo 10s
            repeat(12) {
                shadowOf(android.os.Looper.getMainLooper()).idleFor(400, java.util.concurrent.TimeUnit.MILLISECONDS)
            }

            // 3. Instalar y aplicar tema personalizado en modo claro (mantiene night mode estable y muestra Snackbar 10s)
            val installed = runBlocking {
                val customLight = ThemePackageManager.inspectAndStageJson(
                    context = context,
                    jsonText = """
                        {
                          "schemaVersion": 1,
                          "id": "tema_snack_undo_test",
                          "name": "Tema Prueba Undo",
                          "mode": "light",
                          "typography": { "textScale": 1.25 }
                        }
                    """.trimIndent()
                ).getOrThrow()
                app.themeManager.installAndMaybeApplyStagedTheme(customLight, applyNow = true).getOrThrow()
            }
            installedId = installed.id
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals(installed.id, runBlocking { app.preferencesRepository.getSnapshot().activeThemeId })
            assertNotNull("pendingUndo debe quedar activo durante 10s", app.themeManager.pendingUndo.value)

            var snackAction: View? = null
            val expectedActionText = context.getString(R.string.theme_revert_previous)
            repeat(60) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                val candidate = findVisibleButtonWithText(activity.window.decorView, expectedActionText)
                if (candidate != null) {
                    snackAction = candidate
                    return@repeat
                }
                shadowOf(android.os.Looper.getMainLooper()).idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
                Thread.sleep(15)
            }
            val foundAction = snackAction
            if (foundAction == null) {
                val f = activity.supportFragmentManager.findFragmentById(R.id.overlayContainer)
                val smInfo = runCatching {
                    val smCls = Class.forName("com.google.android.material.snackbar.SnackbarManager")
                    val inst = smCls.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
                    val cur = smCls.getDeclaredField("currentSnackbar").apply { isAccessible = true }.get(inst)
                    val nxt = smCls.getDeclaredField("nextSnackbar").apply { isAccessible = true }.get(inst)
                    "cur=$cur, nxt=$nxt"
                }.getOrElse { it.toString() }
                val fragUndo = runCatching {
                    val sfCls = SettingsFragment::class.java
                    val undoSb = sfCls.getDeclaredField("activeUndoSnackbar").apply { isAccessible = true }.get(f) as? com.google.android.material.snackbar.Snackbar
                    val infoSb = sfCls.getDeclaredField("activeInfoSnackbar").apply { isAccessible = true }.get(f) as? com.google.android.material.snackbar.Snackbar
                    val hdr = sfCls.getDeclaredField("headerAdapter").apply { isAccessible = true }.get(f)
                    val hdrBinding = hdr?.javaClass?.getDeclaredMethod("getCurrentBinding")?.invoke(hdr)
                    val summary = hdrBinding?.javaClass?.getDeclaredField("tvActiveThemeSummary")?.get(hdrBinding) as? android.widget.TextView
                    val sbView = undoSb?.view
                    "summary=${summary?.text}, undoSb=$undoSb(shown=${undoSb?.isShownOrQueued}, vis=${sbView?.visibility}, parent=${sbView?.parent}, laidOut=${sbView?.isLaidOut}), infoSb=$infoSb"
                }.getOrElse { it.toString() }
                val vm = androidx.lifecycle.ViewModelProvider(activity)[com.example.ui.LauncherViewModel::class.java]
                val activeJobs = f?.viewLifecycleOwner?.lifecycleScope?.coroutineContext
                    ?.job?.children?.count()
                throw AssertionError(
                    "Debe mostrarse la acción 'Volver al tema anterior' en el Snackbar. " +
                        "pendingUndo=${app.themeManager.pendingUndo.value != null}, " +
                        "sameTm=${vm.themeManager === app.themeManager}, " +
                        "appTheme=${app.themeManager.resolvedTheme.value.name}, " +
                        "vmTheme=${vm.resolvedTheme.value.name}, " +
                        "fragCount=${activity.supportFragmentManager.fragments.size}, " +
                        "activeJobs=$activeJobs, " +
                        "viewLc=${f?.viewLifecycleOwner?.lifecycle?.currentState}, " +
                        "sm=($smInfo), frag=($fragUndo)"
                )
            }
            foundAction.performClick()

            repeat(80) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                val activeId = runBlocking { app.preferencesRepository.getSnapshot().activeThemeId }
                if (activeId == ThemeManager.DEFAULT_LIGHT_THEME_ID &&
                    app.themeManager.pendingUndo.value == null
                ) {
                    return@repeat
                }
                Thread.sleep(25)
            }

            val finalPrefs = runBlocking { app.preferencesRepository.getSnapshot() }
            assertEquals(ThemeManager.DEFAULT_LIGHT_THEME_ID, finalPrefs.activeThemeId)
            assertEquals(1.0f, finalPrefs.desktopTextScale, 0.01f)
            assertEquals(null, app.themeManager.pendingUndo.value)
        } finally {
            installedId?.let { id -> runBlocking { app.themeManager.deleteCustomTheme(id) } }
            ShadowAlertDialog.reset()
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            runBlocking {
                app.preferencesRepository.applyThemePreferencesBatch(
                    themeId = ThemeManager.DEFAULT_LIGHT_THEME_ID,
                    themeMode = ThemeMode.SYSTEM,
                    textScale = 1.0f,
                    performanceProfile = PerformanceProfile.BALANCED,
                    blurEnabled = true
                )
            }
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            )
            CrashReporter.resetForTest(context)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private fun findEditTextInView(view: View): android.widget.EditText? {
        if (view is android.widget.EditText) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findEditTextInView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun findVisibleButtonWithText(view: View, text: String): android.widget.Button? {
        if (view is android.widget.Button &&
            view.visibility == View.VISIBLE &&
            view.text?.toString() == text
        ) {
            return view
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findVisibleButtonWithText(view.getChildAt(i), text)?.let { return it }
            }
        }
        return null
    }
}
