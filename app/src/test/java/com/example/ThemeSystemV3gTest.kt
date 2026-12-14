package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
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
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ThemeMode
import com.example.monitor.FramePerformanceMonitor
import com.example.theme.BackgroundBandLuminance
import com.example.theme.FrostThemeSpec
import com.example.theme.LuminanceAnalyzer
import com.example.theme.ResolvedFrostTheme
import com.example.theme.ThemeJsonCodec
import com.example.theme.ThemeManager
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopTileView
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
}
