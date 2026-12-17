package com.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cache.AppIconCache
import com.example.crash.CrashReporter
import com.example.data.db.AppEntryEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FrostDatabase
import com.example.data.db.LauncherRepository
import com.example.data.prefs.DefaultSuspendTiming
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ScreenOffSuspendTiming
import com.example.data.prefs.SuspendCommandMethod
import com.example.exec.CommandExecutor
import com.example.exec.CommandResult
import com.example.monitor.SystemTelemetrySnapshot
import com.example.theme.FocalCropHelper
import com.example.theme.ResolvedFrostTheme
import com.example.theme.ThemeColorSource
import com.example.theme.ThemeJsonCodec
import com.example.theme.ThemeManager
import com.example.theme.ThemePackageManager
import com.example.theme.ThemeValidationException
import com.example.ui.home.DesktopGridPageView
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopTileView
import com.example.ui.home.DesktopWidgetConfig
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DesktopWidgetView
import com.example.ui.util.GlassCardDrawable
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LauncherV3eTest {

    private fun buildMinimalPngHeader(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        // PNG signature
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        // IHDR length = 13
        out.write(ByteBuffer.allocate(4).putInt(13).array())
        val ihdrBody = ByteBuffer.allocate(17).apply {
            put("IHDR".toByteArray(Charsets.US_ASCII))
            putInt(width)
            putInt(height)
            put(8.toByte()) // bit depth
            put(6.toByte()) // RGBA
            put(0.toByte())
            put(0.toByte())
            put(0.toByte())
        }.array()
        out.write(ihdrBody)
        val crc = CRC32().apply { update(ihdrBody) }.value.toInt()
        out.write(ByteBuffer.allocate(4).putInt(crc).array())
        return out.toByteArray()
    }

    private fun buildSamplePngBytes(width: Int, height: Int, color: Int = Color.BLUE): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
            bmp.recycle()
            out.toByteArray()
        }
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

    // -------------------------------------------------------------------------
    // 1. Imagen de fondo grande, límites por bounds, WebP a resolución real de pantalla y foco
    // -------------------------------------------------------------------------

    @Test
    @Config(sdk = [36], qualifiers = "w360dp-h820dp-xxhdpi")
    fun `theme background accepts large dimensions, saves screen-resolution ARGB_8888 WebP without upscaling, parses focusX focusY, and rejects over-limit bounds`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1a. Rechazar > 16384 px por lado leyendo solo bounds
        val tooWideHeader = buildMinimalPngHeader(width = 20_000, height = 100)
        val tooWideZip = buildZipBytes(
            listOf(
                "theme.json" to """{"schemaVersion":1,"name":"TooWide","background":{"imageFile":"wide.png"}}""".toByteArray(),
                "wide.png" to tooWideHeader
            )
        )
        val wideRes = ThemePackageManager.inspectAndStageStream(context, tooWideZip.inputStream(), "wide.zip")
        assertTrue(wideRes.isFailure)
        val wideErr = wideRes.exceptionOrNull() as ThemeValidationException
        assertEquals("background.imageFile", wideErr.report.blockingErrors.first().field)

        // 1b. Rechazar > 120 MP aunque cada lado <= 16384 px (12000 x 12000 = 144 MP)
        val tooManyMpHeader = buildMinimalPngHeader(width = 12_000, height = 12_000)
        val tooManyMpZip = buildZipBytes(
            listOf(
                "theme.json" to """{"schemaVersion":1,"name":"TooMega","background":{"imageFile":"mega.png"}}""".toByteArray(),
                "mega.png" to tooManyMpHeader
            )
        )
        val mpRes = ThemePackageManager.inspectAndStageStream(context, tooManyMpZip.inputStream(), "mega.zip")
        assertTrue(mpRes.isFailure)
        val mpErr = mpRes.exceptionOrNull() as ThemeValidationException
        assertEquals("background.imageFile", mpErr.report.blockingErrors.first().field)

        // 1c. En pantalla TECNO KJ6 (1080x2460), una imagen 1080x2460 se conserva íntegra (> 1280 px) en WebP + preserva focusX/focusY
        val targetMaxSide = ThemePackageManager.resolveTargetBackgroundMaxSidePx(context)
        assertTrue("Con pantalla 1080x2460 el objetivo debe superar 2460 px (fue $targetMaxSide)", targetMaxSide >= 2460)

        val kj6Png = buildSamplePngBytes(1080, 2460, Color.DKGRAY)
        val validZip = buildZipBytes(
            listOf(
                "theme.json" to """
                    {
                      "schemaVersion": 1,
                      "name": "KJ6 FullHD",
                      "background": {
                        "imageFile": "kj6.png",
                        "scaleType": "centerCrop",
                        "focusX": 0.2,
                        "focusY": 0.85
                      }
                    }
                """.trimIndent().toByteArray(),
                "kj6.png" to kj6Png
            )
        )
        val okStaged = ThemePackageManager.inspectAndStageStream(context, validZip.inputStream(), "kj6.zip").getOrThrow()
        try {
            assertEquals(ThemePackageManager.OPTIMIZED_BG_FILENAME, okStaged.spec.background.imageFile)
            assertEquals(0.2f, okStaged.spec.background.focusX, 0.001f)
            assertEquals(0.85f, okStaged.spec.background.focusY, 0.001f)

            val savedWebp = File(okStaged.stagingDir, ThemePackageManager.OPTIMIZED_BG_FILENAME)
            assertTrue(savedWebp.exists())
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(savedWebp.absolutePath, opts)
            assertEquals(1080, opts.outWidth)
            assertEquals(2460, opts.outHeight)
            assertNotNull(okStaged.backgroundBitmap)
            assertTrue(okStaged.backgroundBitmap!!.config != Bitmap.Config.RGB_565)
        } finally {
            okStaged.stagingDir.deleteRecursively()
        }

        // 1d. Imagen más pequeña que la pantalla (400x600) nunca se amplía
        val smallPng = buildSamplePngBytes(400, 600, Color.CYAN)
        val smallZip = buildZipBytes(
            listOf(
                "theme.json" to """{"schemaVersion":1,"name":"SmallSrc","background":{"imageFile":"small.png"}}""".toByteArray(),
                "small.png" to smallPng
            )
        )
        val smallStaged = ThemePackageManager.inspectAndStageStream(context, smallZip.inputStream(), "small.zip").getOrThrow()
        try {
            val savedSmall = File(smallStaged.stagingDir, ThemePackageManager.OPTIMIZED_BG_FILENAME)
            val smallOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(savedSmall.absolutePath, smallOpts)
            assertEquals(400, smallOpts.outWidth)
            assertEquals(600, smallOpts.outHeight)
        } finally {
            smallStaged.stagingDir.deleteRecursively()
        }

        // 1d. Verificar matriz de FocalCropHelper según focusX/focusY
        val mLeft = Matrix()
        val mRight = Matrix()
        FocalCropHelper.computeFocalCropMatrix(1000f, 1000f, 2000f, 1000f, 0f, 0.5f, mLeft)
        FocalCropHelper.computeFocalCropMatrix(1000f, 1000f, 2000f, 1000f, 1f, 0.5f, mRight)
        val valsLeft = FloatArray(9).also { mLeft.getValues(it) }
        val valsRight = FloatArray(9).also { mRight.getValues(it) }
        assertEquals(0f, valsLeft[Matrix.MTRANS_X], 0.5f)
        assertEquals(-1000f, valsRight[Matrix.MTRANS_X], 0.5f)
    }

    // -------------------------------------------------------------------------
    // 2. Congelado al apagar pantalla: inmediato, retrasado, cancelado y primero en vencer
    // -------------------------------------------------------------------------

    @Test
    fun `screen off suspend handles immediate, custom delay cancelled on screen on, and earliest timer wins`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.resetForTest(context)
        val app = context.applicationContext as FrostLauncherApp
        val frozenCalls = mutableListOf<String>()

        app.executorManager.overrideExecutorForTest = object : CommandExecutor {
            override val id = "root"
            override val displayName = "Root Test"
            override suspend fun isAvailable(): Boolean = true
            override suspend fun suspendApp(packageName: String, method: SuspendCommandMethod): CommandResult {
                frozenCalls.add(packageName)
                return CommandResult.Success(transport = "test")
            }
            override suspend fun unsuspendApp(packageName: String, method: SuspendCommandMethod): CommandResult =
                CommandResult.Success(transport = "test")
            override suspend fun readPackagePssKb(packageName: String): Long? = 1024L
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        try {
            app.launcherRepository.upsertApps(
                listOf(
                    AppEntryEntity("com.test.alpha", "Alpha", "com.test.alpha/.Main", false, "otros", inSuspendList = true, isSuspended = false),
                    AppEntryEntity("com.test.keep", "KeepAlive", "com.test.keep/.Main", false, "otros", inSuspendList = true, keepAliveException = true),
                    AppEntryEntity("com.test.systemui", "Launcher", "com.example/.MainActivity", true, "otros", inSuspendList = true)
                )
            )
            // Asegurar que nuestro propio launcher esté en blocklist y com.test.alpha no
            app.preferencesRepository.setDefaultSuspendTiming(DefaultSuspendTiming.FIVE_MINUTES)

            // 2a. Modo IMMEDIATE con pantalla apagada
            app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.IMMEDIATE)
            shadowOf(pm).setIsInteractive(false)
            app.suspensionManager.onScreenOff()
            assertEquals(listOf("com.test.alpha"), frozenCalls)

            // 2b. Modo CUSTOM (20s): al encender antes de vencer, se cancela
            frozenCalls.clear()
            app.launcherRepository.updateSuspendedState("com.test.alpha", false)
            app.preferencesRepository.setScreenOffCustomDelaySeconds(20)
            app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.CUSTOM)
            shadowOf(pm).setIsInteractive(false)
            app.suspensionManager.onScreenOff()
            // Encender antes de 20s cancela el pendiente
            shadowOf(pm).setIsInteractive(true)
            app.suspensionManager.onScreenOn()
            shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.SECONDS)
            assertTrue("Al encender la pantalla antes de expirar debe cancelarse", frozenCalls.isEmpty())

            // 2c. Solapamiento: regla por app de 5 min vs apagar pantalla 1 min -> gana el que vence antes (pantalla)
            app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.ONE_MINUTE)
            app.suspensionManager.onAppLeftForeground("com.test.alpha", "com.other.fg")
            shadowOf(pm).setIsInteractive(false)
            app.suspensionManager.onScreenOff()
            shadowOf(Looper.getMainLooper()).idleFor(62, TimeUnit.SECONDS)
            repeat(50) {
                shadowOf(Looper.getMainLooper()).idle()
                if (frozenCalls.isNotEmpty()) return@repeat
                kotlinx.coroutines.delay(20)
            }
            assertEquals(1, frozenCalls.size)
            assertEquals("com.test.alpha", frozenCalls.first())

            // 2d. Al expirar el temporizador largo posterior, ya está congelada y no duplica llamada
            app.suspensionManager.executeScheduledSuspend("com.test.alpha")
            assertEquals(1, frozenCalls.size)
        } finally {
            app.suspensionManager.onScreenOn()
            app.alarmScheduler.cancel("com.test.alpha")
            app.launcherRepository.deletePendingSuspend("com.test.alpha")
            app.executorManager.overrideExecutorForTest = null
            shadowOf(pm).setIsInteractive(true)
            app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.OFF)
            app.launcherRepository.deleteApp("com.test.alpha")
            app.launcherRepository.deleteApp("com.test.keep")
            app.launcherRepository.deleteApp("com.test.systemui")
            CrashReporter.resetForTest(context)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Sin barra de búsqueda en escritorio y buscador intacto en el cajón
    // -------------------------------------------------------------------------

    @Test
    fun `home removes search bar while preserving executor badge and AppDrawerFragment search`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.resetForTest(context)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(activity.findViewById<View>(R.id.tvExecutorBadge))
            assertEquals(
                "No debe existir homeSearchBar en el escritorio",
                0,
                context.resources.getIdentifier("homeSearchBar", "id", context.packageName)
            )

            // Abrir el cajón y verificar que el buscador del cajón sigue activo
            activity.findViewById<View>(R.id.homeDockBar).findViewById<View>(R.id.homeDrawerHandle).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val drawerSearch = activity.findViewById<EditText>(R.id.etDrawerSearch)
            assertNotNull("El buscador del cajón debe existir y funcionar", drawerSearch)
            drawerSearch.setText("frost")
            assertEquals("frost", drawerSearch.text.toString())
        } finally {
            controller.pause().stop().destroy()
            CrashReporter.resetForTest(context)
        }
    }

    // -------------------------------------------------------------------------
    // 4. Widget Barra de apps (cristal líquido azul, hasta 8 apps, descongelado al tocar)
    // -------------------------------------------------------------------------

    @Test
    fun `App Bar widget caps 8 apps, renders Blue Liquid Glass, dims frozen apps, and unfreezes on tap`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.resetForTest(context)
        val app = context.applicationContext as FrostLauncherApp
        val iconCache = AppIconCache(context)

        // Límite de 8 apps y deduplicación
        val tenApps = (1..10).map { "com.bar.app$it" } + listOf("com.bar.app1")
        val encoded = DesktopWidgetConfig.encodeAppBarPackages(tenApps)
        val parsed = DesktopWidgetConfig.parse(DesktopWidgetType.APP_BAR, encoded)
        assertEquals(8, parsed.appBarPackages.size)
        assertEquals("com.bar.app8", parsed.appBarPackages.last())

        // Tema con appBarTint y appBarCornerRadiusDp
        val themeJson = """
            {
              "schemaVersion": 1,
              "name": "Liquid Blue",
              "mode": "dark",
              "colors": { "appBarTint": "#AA1166CC" },
              "shapes": { "appBarCornerRadiusDp": 30 }
            }
        """.trimIndent()
        val parsedTheme = ThemeJsonCodec.validateAndParse(themeJson, "liquid.json").spec!!
        assertEquals(ThemeColorSource.Fixed(0xAA1166CC.toInt()), parsedTheme.colors.appBarTint)
        assertEquals(30f, parsedTheme.shapes.appBarCornerRadiusDp!!, 0.01f)

        val resolvedTheme = ResolvedFrostTheme(
            isDark = true,
            appBarTintColor = 0xAA1166CC.toInt(),
            appBarCornerRadiusDp = 30f
        )

        val themedCtx = ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val widgetView = DesktopWidgetView(themedCtx)
        val entries = (1..6).map { i ->
            AppEntryEntity(
                packageName = "com.bar.app$i",
                label = "App $i",
                componentName = "com.bar.app$i/.Main",
                isSystemApp = false,
                folderId = "otros",
                isSuspended = (i == 2)
            )
        }
        val appsByPkg = entries.associateBy { it.packageName }
        val tile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = "widget:bar_test",
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 0,
                spanX = 4,
                spanY = 2,
                widgetType = DesktopWidgetType.APP_BAR.key,
                widgetConfigJson = DesktopWidgetConfig.encodeAppBarPackages(entries.map { it.packageName })
            ),
            widgetType = DesktopWidgetType.APP_BAR,
            config = DesktopWidgetConfig(appBarPackages = entries.map { it.packageName })
        )

        var tappedEntry: AppEntryEntity? = null
        widgetView.onAppBarAppClick = { entry, _ -> tappedEntry = entry }
        widgetView.bind(
            tile = tile,
            theme = resolvedTheme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            iconCache = iconCache,
            appsByPkg = appsByPkg
        )

        val glassCard = widgetView.findViewById<View>(R.id.widgetGlassCard)
        assertTrue(glassCard.background is GlassCardDrawable)

        val row1 = widgetView.findViewById<LinearLayout>(R.id.widgetAppBarRow1)
        val row2 = widgetView.findViewById<LinearLayout>(R.id.widgetAppBarRow2)
        assertEquals(View.VISIBLE, row2.visibility)
        // 6 apps + slot '+' = 7 slots -> 4 en fila 1, 3 en fila 2
        assertEquals(4, row1.childCount)
        assertEquals(3, row2.childCount)

        // El 2.º slot es la app congelada -> debe tener insignia de copo visible
        val secondSlot = row1.getChildAt(1) as android.view.ViewGroup
        val secondIcon = secondSlot.getChildAt(0) as ImageView
        val secondBadge = secondSlot.getChildAt(1) as ImageView
        assertEquals(0.62f, secondIcon.alpha, 0.02f)
        assertEquals(View.VISIBLE, secondBadge.visibility)

        // Tocar dispara el callback de apertura/descongelado
        secondSlot.performClick()
        assertEquals("com.bar.app2", tappedEntry?.packageName)

        // Comprobar flujo real de desbloqueo al tocar
        val unsuspended = mutableListOf<String>()
        app.executorManager.overrideExecutorForTest = object : CommandExecutor {
            override val id = "root"
            override val displayName = "Root Test"
            override suspend fun isAvailable(): Boolean = true
            override suspend fun suspendApp(packageName: String, method: SuspendCommandMethod) = CommandResult.Success(transport = "test")
            override suspend fun unsuspendApp(packageName: String, method: SuspendCommandMethod): CommandResult {
                unsuspended.add(packageName)
                return CommandResult.Success(transport = "test")
            }
        }
        try {
            app.launcherRepository.upsertApp(entries[1])
            app.suspensionManager.unsuspendAndLaunch(
                packageName = entries[1].packageName,
                componentNameFlat = entries[1].componentName,
                knownSuspended = true,
                knownLabel = entries[1].label
            )
            assertEquals(listOf("com.bar.app2"), unsuspended)
        } finally {
            app.executorManager.overrideExecutorForTest = null
            app.launcherRepository.deleteApp("com.bar.app2")
            CrashReporter.resetForTest(context)
        }
    }

    // -------------------------------------------------------------------------
    // 5. Superposición de widgets, orden Z y migración Room v5 -> v6
    // -------------------------------------------------------------------------

    @Test
    fun `overlap disabled relocates, overlap enabled preserves overlap with zOrder hit-testing, and toggle OFF resolves cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.frostDao()
            val repo = LauncherRepository(dao)

            val appItem = DesktopItemEntity("app:com.ov.a", DesktopItemEntity.TYPE_APP, "com.ov.a", null, 0, 0, 0, 1, 1, zOrder = 1)
            dao.upsertDesktopItem(appItem)

            // Con superposición activa: añadir un reloj 4x2 en (0,0) NO debe desplazar la app en (0,0)
            val clock = repo.addDesktopWidget(
                widgetType = DesktopWidgetType.CLOCK,
                preferredPage = 0,
                preferredCol = 0,
                preferredRow = 0,
                cols = 4,
                rows = 6,
                overrideSpanX = 4,
                overrideSpanY = 2,
                allowOverlap = true
            )
            assertEquals(0, clock.column)
            assertEquals(0, clock.row)
            val appStillAtOrigin = dao.getDesktopItemById("app:com.ov.a")!!
            assertEquals(0, appStillAtOrigin.column)
            assertEquals(0, appStillAtOrigin.row)
            assertTrue(repo.hasOverlappingDesktopItems())

            // Traer la app al frente -> su zOrder supera al reloj
            repo.bringDesktopItemToFront("app:com.ov.a")
            val updatedApp = dao.getDesktopItemById("app:com.ov.a")!!
            val updatedClock = dao.getDesktopItemById(clock.id)!!
            assertTrue(updatedApp.zOrder > updatedClock.zOrder)

            // Orden de hit-test inverso en DesktopGridPageView (el último añadido según zOrder gana)
            val themedCtx = ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
            val pageView = DesktopGridPageView(themedCtx).apply { setGridDimensions(4, 6) }
            val wView = DesktopWidgetView(themedCtx)
            val tView = DesktopTileView(themedCtx)
            pageView.addView(wView, DesktopGridPageView.LayoutParams(0, 0, 4, 2))
            pageView.addView(tView, DesktopGridPageView.LayoutParams(0, 0, 1, 1))
            assertEquals(tView, pageView.tileViewAtCell(0, 0))
            assertEquals(wView, pageView.widgetViewAtCell(2, 0))

            // Enviar app atrás -> zOrder queda por debajo del reloj
            repo.sendDesktopItemToBack("app:com.ov.a")
            assertTrue(dao.getDesktopItemById("app:com.ov.a")!!.zOrder < dao.getDesktopItemById(clock.id)!!.zOrder)

            // Al desactivar superposición: reubica el elemento desplazado a una celda libre sin perder ninguno
            repo.resolveOverlappingDesktopItems(cols = 4, rows = 6)
            assertFalse(repo.hasOverlappingDesktopItems())
            assertEquals(2, dao.getDesktopItemsOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `Room MIGRATION_5_6 adds zOrder default 0 while preserving existing desktop items`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v5_v6_test.db"
        context.deleteDatabase(dbName)

        val callback = object : SupportSQLiteOpenHelper.Callback(5) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS app_entries (packageName TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, componentName TEXT NOT NULL, isSystemApp INTEGER NOT NULL, folderId TEXT NOT NULL, isManualFolder INTEGER NOT NULL, position INTEGER NOT NULL, category INTEGER NOT NULL, inSuspendList INTEGER NOT NULL, freezeModeOverride INTEGER NOT NULL, suspendModeOverride INTEGER NOT NULL, customDelaySeconds INTEGER NOT NULL, keepAliveException INTEGER NOT NULL, isSuspended INTEGER NOT NULL, lastUsedTimestamp INTEGER NOT NULL, launchCount INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS frozen_apps (packageName TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, componentName TEXT NOT NULL, iconPng BLOB, folderId TEXT NOT NULL, isManualFolder INTEGER NOT NULL, position INTEGER NOT NULL, category INTEGER NOT NULL, freezeMode INTEGER NOT NULL, reFreezeRule INTEGER NOT NULL, customDelaySeconds INTEGER NOT NULL, keepAliveException INTEGER NOT NULL, isSystemApp INTEGER NOT NULL, isCurrentlyFrozen INTEGER NOT NULL, frozenAt INTEGER NOT NULL, launchCount INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS folders (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, sortOrder INTEGER NOT NULL, isCustom INTEGER NOT NULL, windowWidthDp INTEGER NOT NULL DEFAULT 0, windowHeightDp INTEGER NOT NULL DEFAULT 0, sizePreset INTEGER NOT NULL DEFAULT 1, sortMode INTEGER NOT NULL DEFAULT 0, minimizedSpanX INTEGER NOT NULL DEFAULT 0, minimizedSpanY INTEGER NOT NULL DEFAULT 0, titleScaleOverride REAL NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS classifier_overrides (packageName TEXT NOT NULL PRIMARY KEY, folderId TEXT NOT NULL, folderName TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS pending_suspends (packageName TEXT NOT NULL PRIMARY KEY, triggerAtMillis INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS desktop_items (id TEXT NOT NULL PRIMARY KEY, itemType TEXT NOT NULL, packageName TEXT, folderId TEXT, page INTEGER NOT NULL, column INTEGER NOT NULL, row INTEGER NOT NULL, spanX INTEGER NOT NULL DEFAULT 1, spanY INTEGER NOT NULL DEFAULT 1, widgetType TEXT, widgetConfigJson TEXT)")
                db.execSQL("INSERT INTO desktop_items VALUES ('widget:clk1', 'widget', NULL, NULL, 0, 0, 0, 4, 2, 'clock', '{}')")
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(dbName).callback(callback).build()
        ).writableDatabase.close()

        val roomDb = Room.databaseBuilder(context, FrostDatabase::class.java, dbName)
            .addMigrations(*FrostDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val item = roomDb.frostDao().getDesktopItemById("widget:clk1")!!
            assertEquals("clock", item.widgetType)
            assertEquals(0, item.zOrder)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
