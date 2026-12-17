package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.prefs.FrostPreferences
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ThemeMode
import com.example.monitor.FramePerformanceMonitor
import com.example.monitor.SystemTelemetrySnapshot
import com.example.theme.BackgroundBandLuminance
import com.example.theme.FocalCropHelper
import com.example.theme.FrostThemeSpec
import com.example.theme.LuminanceAnalyzer
import com.example.theme.ResolvedFrostTheme
import com.example.theme.ThemeJsonCodec
import com.example.theme.ThemeManager
import com.example.theme.ThemePackageManager
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopTileView
import com.example.ui.home.DesktopWidgetConfig
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DesktopWidgetView
import com.example.ui.home.FolderPreviewDrawable
import com.example.ui.settings.StyleGalleryDialogHelper
import com.example.ui.util.AppStateStyler
import com.example.ui.util.AppVisualState
import com.example.ui.util.GlassCardDrawable
import com.example.ui.util.GlassGrainShader
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.MotionHelper
import com.example.ui.util.concentricInnerRadiusDp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeSystemV3gTest {

    private fun resolveRepoFile(relativeFromRepoRoot: String): File {
        val candidates = listOf(
            File(relativeFromRepoRoot),
            File("..", relativeFromRepoRoot),
            File("app", relativeFromRepoRoot)
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }

    @Test
    fun `icons glassGrain parses, clamps, serializes and docs match assets`() {
        val defaultSpec = FrostThemeSpec()
        assertEquals(ThemeJsonCodec.DEFAULT_GLASS_GRAIN, defaultSpec.icons.glassGrain, 0.0001f)

        val parsed = ThemeJsonCodec.validateAndParse(
            """{"schemaVersion":1,"name":"Grano Sutil","icons":{"glassGrain":0.045}}"""
        )
        assertTrue(parsed.isValid)
        assertEquals(0, parsed.warnings.size)
        assertEquals(0.045f, parsed.spec!!.icons.glassGrain, 0.0001f)

        val encoded = ThemeJsonCodec.toJson(parsed.spec)
        val reparsed = ThemeJsonCodec.validateAndParse(encoded)
        assertTrue(reparsed.isValid)
        assertEquals(0.045f, reparsed.spec!!.icons.glassGrain, 0.0001f)

        val clamped = ThemeJsonCodec.validateAndParse(
            """{"schemaVersion":1,"name":"Grano Excesivo","icons":{"glassGrain":0.25}}"""
        )
        assertTrue(clamped.isValid)
        assertEquals(ThemeJsonCodec.MAX_GLASS_GRAIN, clamped.spec!!.icons.glassGrain, 0.0001f)
        assertTrue(clamped.warnings.any { it.field == "icons.glassGrain" })

        val docsMd = resolveRepoFile("docs/TEMA_PARA_IA.md")
        val assetsMd = resolveRepoFile("app/src/main/assets/TEMA_PARA_IA.md")
        assertTrue("Debe existir docs/TEMA_PARA_IA.md", docsMd.exists())
        assertTrue("Debe existir app/src/main/assets/TEMA_PARA_IA.md", assetsMd.exists())
        val docsText = docsMd.readText(StandardCharsets.UTF_8)
        val assetsText = assetsMd.readText(StandardCharsets.UTF_8)
        assertEquals(docsText, assetsText)
        assertTrue(docsText.contains("icons.glassGrain"))
    }

    @Test
    fun `luminance analyzer computes 3 bands and persists bg_luminance json`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val w = 48
        val h = 90
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val c = when {
                y < 30 -> Color.WHITE
                y < 60 -> Color.rgb(120, 120, 120)
                else -> Color.BLACK
            }
            for (x in 0 until w) {
                pixels[y * w + x] = c
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)

        val bands = LuminanceAnalyzer.analyzeBitmap(bmp)
        bmp.recycle()
        assertTrue(bands.isCustomBackground)
        assertTrue(bands.top > 0.90f)
        assertTrue(bands.middle in 0.35f..0.60f)
        assertTrue(bands.bottom < 0.05f)

        val tmpDir = File(context.cacheDir, "v3g_lum_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            LuminanceAnalyzer.save(tmpDir, bands)
            val loaded = LuminanceAnalyzer.loadOrNull(tmpDir)
            assertNotNull(loaded)
            assertEquals(bands.top, loaded!!.top, 0.01f)
            assertEquals(bands.middle, loaded.middle, 0.01f)
            assertEquals(bands.bottom, loaded.bottom, 0.01f)
            assertTrue(loaded.isCustomBackground)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `adaptive label shadow strengthens over bright band without mutating theme textColor`() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_FrostLauncher)
        val iconCache = AppIconCache(context)
        val theme = ResolvedFrostTheme(
            isDark = true,
            textColor = Color.WHITE,
            backgroundBandLuminance = BackgroundBandLuminance(
                top = 0.92f,
                middle = 0.45f,
                bottom = 0.08f,
                isCustomBackground = true
            )
        )
        val entry = AppEntryEntity(
            packageName = "com.example.brighttest",
            label = "Prueba",
            componentName = "com.example.brighttest/.MainActivity",
            isSystemApp = false,
            folderId = "utilities",
            isSuspended = false
        )
        val tileTop = DesktopTileView(context)
        tileTop.bind(
            tile = DesktopTileModel.AppTile(
                item = DesktopItemEntity(
                    id = "app:top",
                    itemType = DesktopItemEntity.TYPE_APP,
                    packageName = entry.packageName,
                    page = 0,
                    column = 0,
                    row = 0
                ),
                app = entry
            ),
            iconCache = iconCache,
            theme = theme,
            rowsCount = 6,
            rowIndex = 0
        )

        val tileBottom = DesktopTileView(context)
        tileBottom.bind(
            tile = DesktopTileModel.AppTile(
                item = DesktopItemEntity(
                    id = "app:bot",
                    itemType = DesktopItemEntity.TYPE_APP,
                    packageName = entry.packageName,
                    page = 0,
                    column = 0,
                    row = 5
                ),
                app = entry
            ),
            iconCache = iconCache,
            theme = theme,
            rowsCount = 6,
            rowIndex = 5
        )

        assertEquals(Color.WHITE, tileTop.labelView.currentTextColor)
        assertEquals(Color.WHITE, tileBottom.labelView.currentTextColor)
        assertTrue(
            "La fila sobre fondo muy claro debe tener mayor sombra protectora (${tileTop.labelView.shadowRadius} vs ${tileBottom.labelView.shadowRadius})",
            tileTop.labelView.shadowRadius > tileBottom.labelView.shadowRadius
        )
    }

    @Test
    fun `light mode theme tokens, three surface tiers, concentric radii, and singleton grain shader`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsRepo = PreferencesRepository(context)
        prefsRepo.setThemeMode(ThemeMode.LIGHT)
        prefsRepo.setPerformanceProfile(PerformanceProfile.FULL)
        val themeManager = ThemeManager(context, prefsRepo)

        // Espera breve para aplicar flujo de preferencias
        shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)

        val lightFullTheme = themeManager.resolvedTheme.value
        assertEquals(false, lightFullTheme.isDark)
        assertTrue(lightFullTheme.glassGrainAlpha > 0f)
        assertTrue(Color.alpha(lightFullTheme.glassBorderColor) >= 60)
        assertTrue(Color.alpha(lightFullTheme.glassBorderHighlightColor) >= 160)

        assertSame(GlassGrainShader.shader, GlassGrainShader.shader)
        assertEquals(12f, concentricInnerRadiusDp(24f, 12f), 0.001f)
        assertEquals(0f, concentricInnerRadiusDp(8f, 16f), 0.001f)

        val baseCard = GlassCardDrawable(
            surfaceColor = lightFullTheme.cardSurfaceColor,
            alpha = lightFullTheme.dockAlpha,
            cornerRadiusPx = 32f,
            borderWidthPx = 2f,
            borderColor = lightFullTheme.glassBorderColor,
            borderHighlightColor = lightFullTheme.glassBorderHighlightColor,
            glowStrength = lightFullTheme.glassGlow,
            isDark = lightFullTheme.isDark,
            tier = GlassSurfaceTier.BASE,
            glassGrainAlpha = lightFullTheme.glassGrainAlpha
        )
        val floatingCard = GlassCardDrawable(
            surfaceColor = lightFullTheme.cardSurfaceColor,
            alpha = lightFullTheme.dockAlpha,
            cornerRadiusPx = 32f,
            borderWidthPx = 2f,
            borderColor = lightFullTheme.glassBorderColor,
            borderHighlightColor = lightFullTheme.glassBorderHighlightColor,
            glowStrength = lightFullTheme.glassGlow,
            isDark = lightFullTheme.isDark,
            tier = GlassSurfaceTier.FLOATING,
            glassGrainAlpha = lightFullTheme.glassGrainAlpha
        )
        assertEquals(GlassSurfaceTier.BASE, baseCard.tier)
        assertEquals(GlassSurfaceTier.FLOATING, floatingCard.tier)
        assertNotSame(baseCard, floatingCard)

        prefsRepo.setPerformanceProfile(PerformanceProfile.LIGHT)
        shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
        assertEquals(0f, themeManager.resolvedTheme.value.glassGrainAlpha, 0.0001f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `legacy icon normalization creates uniform tile backing for square and floating icons`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val iconCache = AppIconCache(context)

        // 1. Caja cuadrada opaca heredada -> se suaviza y deja un margen del 8%
        val size = 96
        val squareLegacy = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val squarePixels = IntArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            val dx = x - 48
            val dy = y - 48
            if (dx * dx + dy * dy <= 22 * 22) Color.BLUE else Color.RED
        }
        squareLegacy.setPixels(squarePixels, 0, size, 0, 0, size, size)

        val normalizedSquare = iconCache.normalizeLegacyBitmap(squareLegacy, size)
        squareLegacy.recycle()
        assertEquals(size, normalizedSquare.width)
        assertEquals(size, normalizedSquare.height)
        // El borde (0..6 px) contiene el color de fondo suavizado (no rojo puro 255,0,0) y el centro conserva azul
        val cornerPx = normalizedSquare.getPixel(1, 1)
        assertTrue(Color.alpha(cornerPx) > 200)
        assertTrue(Color.blue(cornerPx) > 0 || Color.green(cornerPx) > 0)
        assertTrue(Color.blue(normalizedSquare.getPixel(48, 48)) > 200)
        normalizedSquare.recycle()

        // 2. Silueta flotante con esquinas transparentes -> adquiere loseta uniforme uniforme
        val floatingLegacy = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val floatPixels = IntArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            val dx = x - 48
            val dy = y - 48
            if (dx * dx + dy * dy <= 24 * 24) Color.GREEN else Color.TRANSPARENT
        }
        floatingLegacy.setPixels(floatPixels, 0, size, 0, 0, size, size)

        val normalizedFloating = iconCache.normalizeLegacyBitmap(floatingLegacy, size)
        floatingLegacy.recycle()
        assertTrue(Color.alpha(normalizedFloating.getPixel(1, 1)) > 200)
        assertTrue(Color.green(normalizedFloating.getPixel(48, 48)) > 200)
        normalizedFloating.recycle()
    }

    @Test
    fun `all six AppVisualState modes apply distinct visual styling`() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_FrostLauncher)
        val theme = ResolvedFrostTheme(isDark = false)
        val icon = ImageView(context)
        val label = TextView(context)
        val badge = View(context)
        val container = View(context)

        AppStateStyler.applyIconState(icon, label, badge, container, AppVisualState.NORMAL, theme)
        assertNull(icon.colorFilter)
        assertEquals(1.0f, container.scaleX, 0.001f)
        assertEquals(View.GONE, badge.visibility)

        AppStateStyler.applyIconState(icon, label, badge, container, AppVisualState.PRESSED, theme)
        assertEquals(0.96f, container.scaleX, 0.001f)

        AppStateStyler.applyIconState(icon, label, badge, container, AppVisualState.FOCUSED, theme)
        assertTrue(container.background is GradientDrawable)

        AppStateStyler.applyIconState(icon, label, badge, container, AppVisualState.DRAGGING, theme)
        assertEquals(1.06f, container.scaleX, 0.001f)
        assertTrue(container.alpha < 0.5f)

        AppStateStyler.applyIconState(icon, label, badge, container, AppVisualState.DISABLED, theme)
        assertNotNull(icon.colorFilter)
        assertTrue(icon.alpha < 0.5f)
        assertEquals(View.GONE, badge.visibility)

        AppStateStyler.applyIconState(icon, label, badge, container, AppVisualState.FROZEN, theme)
        assertNotNull(icon.colorFilter)
        assertEquals(View.VISIBLE, badge.visibility)
    }

    @Test
    fun `desktop recede respects LIGHT vs BALANCED profile`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val homeView = View(context)

        MotionHelper.setDesktopReceded(
            homeContent = homeView,
            receded = true,
            theme = ResolvedFrostTheme(performanceProfile = PerformanceProfile.LIGHT)
        )
        assertEquals(1.0f, homeView.scaleX, 0.001f)
        assertEquals(1.0f, homeView.alpha, 0.001f)

        MotionHelper.setDesktopReceded(
            homeContent = homeView,
            receded = true,
            theme = ResolvedFrostTheme(performanceProfile = PerformanceProfile.BALANCED)
        )
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        assertEquals(0.97f, homeView.scaleX, 0.02f)
        assertEquals(0.92f, homeView.alpha, 0.03f)
    }

    @Test
    fun `frame performance monitor and debug StyleGalleryDialog render cleanly`() {
        FramePerformanceMonitor.reset()
        FramePerformanceMonitor.recordFrameDurationNsForTest(10_000_000L)
        FramePerformanceMonitor.recordFrameDurationNsForTest(25_000_000L)
        val snap = FramePerformanceMonitor.snapshot()
        assertEquals(2L, snap.totalFrames)
        assertEquals(1L, snap.slowFrames)
        assertEquals(50.0f, snap.slowFramePercent, 0.1f)

        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_FrostLauncher)
        val theme = ResolvedFrostTheme(isDark = false)
        val iconCache = AppIconCache(context)
        val dialog = StyleGalleryDialogHelper.show(context, theme, iconCache)
        assertTrue(dialog.isShowing)
        val bg = dialog.window?.decorView?.background
        // FrostDialogStyler aplica GlassCardDrawable ELEVATED al window background
        assertNotNull(bg)
        dialog.dismiss()
    }

    @Test
    fun `focal crop reuses cached matrix with bilinear filter and target sizing stays crisp within 16MB ARGB_8888 budget`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val target2706 = ThemePackageManager.computeTargetBackgroundSize(
            srcW = 3000,
            srcH = 3000,
            maxSidePx = 2706,
            maxMemoryBytes = ThemePackageManager.MAX_DECODED_BG_MEMORY_BYTES
        )
        val allocBytes = target2706.first.toLong() * target2706.second.toLong() * 4L
        assertTrue("La decodificación objetivo ($target2706) debe caber en 16 MB", allocBytes <= ThemePackageManager.MAX_DECODED_BG_MEMORY_BYTES)
        assertTrue("Debe conservar alta resolución (> 1280 px)", maxOf(target2706.first, target2706.second) > 1280)

        val smallUnscaled = ThemePackageManager.computeTargetBackgroundSize(600, 900, 2706)
        assertEquals(600 to 900, smallUnscaled)

        // Decodificación software usa ARGB_8888 (nunca RGB_565)
        val tmpPng = File(context.cacheDir, "v3g_bg_argb_test.png")
        val srcBmp = Bitmap.createBitmap(320, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        try {
            tmpPng.outputStream().use { srcBmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
            val decoded = ThemePackageManager.decodeSampledBackground(
                file = tmpPng,
                maxWidth = 1080,
                maxHeight = 2460,
                context = context,
                preferHardware = false
            )!!
            assertEquals(Bitmap.Config.ARGB_8888, decoded.config)
            decoded.recycle()
        } finally {
            srcBmp.recycle()
            tmpPng.delete()
        }

        // FocalCropHelper reutiliza la misma Matrix y activa filtrado bilineal
        val iv = ImageView(context)
        val drawBmp = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        FocalCropHelper.applyBackground(iv, drawBmp, "centerCrop", 0.3f, 0.7f)
        iv.layout(0, 0, 540, 1230)
        val matrixRef1 = iv.imageMatrix
        FocalCropHelper.applyBackground(iv, drawBmp, "centerCrop", 0.3f, 0.7f)
        val matrixRef2 = iv.imageMatrix
        assertSame(matrixRef1, matrixRef2)
        val bd = iv.drawable as BitmapDrawable
        assertTrue(bd.paint.isFilterBitmap)
        drawBmp.recycle()
    }

    @Test
    fun `scrim intensity defaults to 25 percent, supports zero alpha, and adaptive boost caps at plus 10 on top and bottom`() = runBlocking {
        assertEquals(0.25f, FrostPreferences.DEFAULT_WALLPAPER_SCRIM_INTENSITY, 0.0001f)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsRepo = PreferencesRepository(context)
        prefsRepo.setWallpaperScrimIntensity(0.25f)
        val themeManager = ThemeManager(context, prefsRepo)

        // Tema con scrim #00000000 debe resultar en alfa 0 (sin clamp mínimo a 24)
        val zeroScrimZip = java.io.ByteArrayOutputStream().use { baos ->
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("theme.json"))
                zos.write("""{"schemaVersion":1,"name":"Cero Velo","mode":"dark","colors":{"scrim":"#00000000"}}""".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val stagedZero = ThemePackageManager.inspectAndStageStream(context, zeroScrimZip.inputStream(), "zero.zip").getOrThrow()
        val entryZero = themeManager.installAndMaybeApplyStagedTheme(stagedZero, applyNow = true).getOrThrow()
        shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
        assertEquals(0, Color.alpha(themeManager.resolvedTheme.value.homeScrimColor))

        // Tema con scrim #64000000 (alfa 100): al 25% -> ~25, al 0% -> 0, al 100% -> 100
        val hundredScrimZip = java.io.ByteArrayOutputStream().use { baos ->
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("theme.json"))
                zos.write("""{"schemaVersion":1,"name":"Velo 100","mode":"dark","colors":{"scrim":"#64000000"}}""".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val staged100 = ThemePackageManager.inspectAndStageStream(context, hundredScrimZip.inputStream(), "velo100.zip").getOrThrow()
        val entry100 = themeManager.installAndMaybeApplyStagedTheme(staged100, applyNow = true).getOrThrow()
        shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
        assertEquals(25, Color.alpha(themeManager.resolvedTheme.value.homeScrimColor))

        prefsRepo.setWallpaperScrimIntensity(0f)
        shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
        assertEquals(0, Color.alpha(themeManager.resolvedTheme.value.homeScrimColor))

        prefsRepo.setWallpaperScrimIntensity(1f)
        shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
        assertEquals(100, Color.alpha(themeManager.resolvedTheme.value.homeScrimColor))

        // Refuerzo adaptativo máx. +10 arriba/abajo y centro limpio
        val veryBrightBands = BackgroundBandLuminance(top = 1f, middle = 1f, bottom = 1f, isCustomBackground = true)
        val stopsFromZero = LuminanceAnalyzer.computeHomeScrimStopAlphas(Color.TRANSPARENT, veryBrightBands)
        assertEquals(10, stopsFromZero[0])
        assertEquals(0, stopsFromZero[1])
        assertEquals(10, stopsFromZero[2])

        val stopsFrom25 = LuminanceAnalyzer.computeHomeScrimStopAlphas(Color.argb(25, 0, 0, 0), veryBrightBands)
        assertEquals(35, stopsFrom25[0])
        assertTrue(stopsFrom25[1] <= 8)
        assertEquals(35, stopsFrom25[2])

        // Limpiar temas creados
        themeManager.deleteCustomTheme(entryZero.spec.id)
        themeManager.deleteCustomTheme(entry100.spec.id)
        prefsRepo.setWallpaperScrimIntensity(FrostPreferences.DEFAULT_WALLPAPER_SCRIM_INTENSITY)
        shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
    }

    @Test
    fun `populated App Bar drag ghost and FolderPreviewDrawable render safely on software Canvas without HARDWARE crash`() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_FrostLauncher)
        val iconCache = AppIconCache(context)
        val theme = ResolvedFrostTheme(isDark = true)

        val entries = (1..5).map { i ->
            AppEntryEntity(
                packageName = "com.drag.app$i",
                label = "Drag $i",
                componentName = "com.drag.app$i/.Main",
                isSystemApp = false,
                folderId = "otros",
                isSuspended = (i == 3)
            )
        }
        val widgetView = DesktopWidgetView(context)
        val tile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = "widget:app_bar_drag",
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 1,
                spanX = 4,
                spanY = 2,
                widgetType = DesktopWidgetType.APP_BAR.key,
                widgetConfigJson = DesktopWidgetConfig.encodeAppBarPackages(entries.map { it.packageName })
            ),
            widgetType = DesktopWidgetType.APP_BAR,
            config = DesktopWidgetConfig(appBarPackages = entries.map { it.packageName })
        )
        widgetView.bind(
            tile = tile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            iconCache = iconCache,
            appsByPkg = entries.associateBy { it.packageName }
        )
        val specW = View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
        val specH = View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY)
        widgetView.measure(specW, specH)
        widgetView.layout(0, 0, 900, 360)

        val ghost = widgetView.renderDragGhostBitmap(900, 360)
        assertFalse(ghost.isRecycled)
        assertEquals(Bitmap.Config.ARGB_8888, ghost.config)
        assertTrue(ghost.width > 0 && ghost.height > 0)
        ghost.recycle()

        // Helper de conversión hardware->software seguro ante nulos, reciclados y software ya válido
        val swBmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val swRes = AppIconCache.copyHardwareToSoftwareIfNeeded(swBmp)
        assertNotNull(swRes)
        assertSame(swBmp, swRes!!.first)
        assertFalse(swRes.second)
        swBmp.recycle()
        assertNull(AppIconCache.copyHardwareToSoftwareIfNeeded(swBmp))
        assertNull(AppIconCache.copyHardwareToSoftwareIfNeeded(null))

        // FolderPreviewDrawable sobre Canvas software
        val preview = FolderPreviewDrawable(entries, iconCache, theme, density = 3f, spanX = 2, spanY = 1)
        preview.setBounds(0, 0, 320, 160)
        val swCanvasTarget = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
        preview.draw(Canvas(swCanvasTarget))
        swCanvasTarget.recycle()
    }
}
