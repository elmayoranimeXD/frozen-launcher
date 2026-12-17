package com.example

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.PowerManager
import android.view.View
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.crash.CrashReporter
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FrostDatabase
import com.example.data.db.LauncherRepository
import com.example.data.prefs.SuspendCommandMethod
import com.example.exec.CommandExecutor
import com.example.exec.CommandResult
import com.example.monitor.BootReceiverManager
import com.example.monitor.DailyFreedRamPoint
import com.example.monitor.FramePerformanceMonitor
import com.example.monitor.SharedWidgetTicker
import com.example.monitor.SystemTelemetryProvider
import com.example.suspend.SafetyBlocklist
import com.example.ui.LauncherViewModel
import com.example.ui.OverlayScreen
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopWidgetConfig
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DesktopWidgetView
import com.example.ui.optimization.FreedRamBarChartView
import com.example.ui.optimization.OptimizationCenterFragment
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
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OptimizationCenterV4aTest {

    @Test
    fun `Room MIGRATION_6_7 creates Optimization Center tables and aggregates 7 day freed RAM plus StatFs`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v6_v7_test.db"
        context.deleteDatabase(dbName)

        val callback = object : SupportSQLiteOpenHelper.Callback(6) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS app_entries (packageName TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, componentName TEXT NOT NULL, isSystemApp INTEGER NOT NULL, folderId TEXT NOT NULL, isManualFolder INTEGER NOT NULL, position INTEGER NOT NULL, category INTEGER NOT NULL, inSuspendList INTEGER NOT NULL, freezeModeOverride INTEGER NOT NULL, suspendModeOverride INTEGER NOT NULL, customDelaySeconds INTEGER NOT NULL, keepAliveException INTEGER NOT NULL, isSuspended INTEGER NOT NULL, lastUsedTimestamp INTEGER NOT NULL, launchCount INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS frozen_apps (packageName TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, componentName TEXT NOT NULL, iconPng BLOB, folderId TEXT NOT NULL, isManualFolder INTEGER NOT NULL, position INTEGER NOT NULL, category INTEGER NOT NULL, freezeMode INTEGER NOT NULL, reFreezeRule INTEGER NOT NULL, customDelaySeconds INTEGER NOT NULL, keepAliveException INTEGER NOT NULL, isSystemApp INTEGER NOT NULL, isCurrentlyFrozen INTEGER NOT NULL, frozenAt INTEGER NOT NULL, launchCount INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS folders (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, sortOrder INTEGER NOT NULL, isCustom INTEGER NOT NULL, windowWidthDp INTEGER NOT NULL DEFAULT 0, windowHeightDp INTEGER NOT NULL DEFAULT 0, sizePreset INTEGER NOT NULL DEFAULT 1, sortMode INTEGER NOT NULL DEFAULT 0, minimizedSpanX INTEGER NOT NULL DEFAULT 0, minimizedSpanY INTEGER NOT NULL DEFAULT 0, titleScaleOverride REAL NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS classifier_overrides (packageName TEXT NOT NULL PRIMARY KEY, folderId TEXT NOT NULL, folderName TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS pending_suspends (packageName TEXT NOT NULL PRIMARY KEY, triggerAtMillis INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS desktop_items (id TEXT NOT NULL PRIMARY KEY, itemType TEXT NOT NULL, packageName TEXT, folderId TEXT, page INTEGER NOT NULL, column INTEGER NOT NULL, row INTEGER NOT NULL, spanX INTEGER NOT NULL DEFAULT 1, spanY INTEGER NOT NULL DEFAULT 1, widgetType TEXT, widgetConfigJson TEXT, zOrder INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("INSERT INTO desktop_items VALUES ('widget:perf1', 'widget', NULL, NULL, 0, 0, 0, 2, 2, 'performance', '{}', 0)")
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
            val repo = LauncherRepository(roomDb.frostDao())
            assertNotNull(roomDb.frostDao().getDesktopItemById("widget:perf1"))

            val endDate = LocalDate.of(2026, 6, 15)
            repo.addDailyFreedRamKb("2026-06-09", 40_000L)
            repo.addDailyFreedRamKb("2026-06-12", 12_000L)
            repo.addDailyFreedRamKb("2026-06-12", 8_000L)
            repo.addDailyFreedRamKb("2026-06-15", 50_000L)
            repo.ensureTodayFreedRamFloorKb("2026-06-15", 64_000L)

            val series = repo.getLast7DaysFreedRam(endDate)
            assertEquals(7, series.size)
            assertEquals("2026-06-09", series.first().dateKey)
            assertEquals(40_000L, series.first().freedKb)
            assertEquals(0L, series[1].freedKb)
            assertEquals(20_000L, series[3].freedKb)
            assertEquals("2026-06-15", series.last().dateKey)
            assertEquals(64_000L, series.last().freedKb)
            assertTrue(series.last().isToday)
            assertEquals(124_000L, series.sumOf { it.freedKb })

            val storage = SystemTelemetryProvider.readDeviceStorageStats(context)
            assertTrue(storage.totalBytes > 0L)
            assertTrue(storage.freeBytes >= 0L)
            assertTrue(storage.freePercent in 0..100)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `smaps_rollup and dumpsys meminfo PSS parsers sum multi-process packages and sort descending`() {
        val smapsSample = """
            55c9a12000-55c9c10000 r-xp 00000000 00:00 0   [anon:dalvik]
            Rss:               68200 kB
            Pss:               42318 kB
            Shared_Clean:      12000 kB
        """.trimIndent()
        assertEquals(42_318L, SystemTelemetryProvider.parseSmapsRollupPssKb(smapsSample))

        val rawProcOutput = """
            com.notes.app|1101|32000
            com.social.app|2201|80000
            com.social.app:push|2202|45000
            com.video.app|3301|210500
            com.example|1000|999999
        """.trimIndent()
        val parsed = SystemTelemetryProvider.parseActiveProcessesOutput(
            output = rawProcOutput,
            ignoredPackages = setOf("com.example")
        )
        assertEquals(3, parsed.size)
        assertEquals("com.video.app", parsed[0].packageName)
        assertEquals(210_500L, parsed[0].pssKb)
        assertEquals("com.social.app", parsed[1].packageName)
        assertEquals(125_000L, parsed[1].pssKb)
        assertEquals(listOf(2201, 2202), parsed[1].pids)
        assertEquals("com.notes.app", parsed[2].packageName)

        val dumpsysSample = """
            Total PSS by process:
                210,500K: com.video.app (pid 3301 / activities)
                 95,120K: com.social.app (pid 2201 / activities)
                 29,880K: com.social.app:push (pid 2202)
            Total PSS by OOM adjustment:
        """.trimIndent()
        val byProc = SystemTelemetryProvider.parseDumpsysMeminfoByProcessOutput(dumpsysSample)
        assertEquals(210_500L, byProc["com.video.app"])
        assertEquals(125_000L, byProc["com.social.app"])
    }

    @Test
    fun `BootReceiverManager excludes blocklisted apps and toggles or restores receivers`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val protectedPkg = "com.android.systemui"
        val userPkg1 = "com.user.music"
        val userPkg2 = "com.user.chat"

        registerMockPackageWithBootReceiver(context.packageManager, protectedPkg, "Protected", "com.android.systemui.BootRec", isSystem = true)
        registerMockPackageWithBootReceiver(context.packageManager, userPkg1, "Musica", "com.user.music.BootReceiver", isSystem = false)
        registerMockPackageWithBootReceiver(context.packageManager, userPkg2, "Chat", "com.user.chat.StartReceiver", isSystem = false)

        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val app = context.applicationContext as FrostLauncherApp
        val recordedCommands = mutableListOf<String>()

        try {
            app.executorManager.overrideExecutorForTest = object : CommandExecutor {
                override val id = "root"
                override val displayName = "Root Test"
                override suspend fun isAvailable(): Boolean = true
                override suspend fun suspendApp(packageName: String, method: SuspendCommandMethod): CommandResult =
                    CommandResult.Success(transport = "test")
                override suspend fun unsuspendApp(packageName: String, method: SuspendCommandMethod): CommandResult =
                    CommandResult.Success(transport = "test")
                override suspend fun setComponentEnabled(
                    packageName: String,
                    receiverClass: String,
                    enabled: Boolean
                ): CommandResult {
                    recordedCommands.add(BootReceiverManager.buildSetReceiverEnabledCommand(packageName, receiverClass, enabled))
                    return CommandResult.Success(transport = "test")
                }
            }

            val repo = LauncherRepository(db.frostDao())
            val blocklist = SafetyBlocklist(context)
            val bootManager = BootReceiverManager(context, repo, app.executorManager, blocklist)

            val found = bootManager.queryBootReceivers()
            assertFalse(found.any { it.packageName == protectedPkg })
            assertFalse(found.any { it.packageName == context.packageName })
            assertTrue(found.any { it.packageName == userPkg1 && it.isEnabled })
            assertTrue(found.any { it.packageName == userPkg2 && it.isEnabled })

            val musicEntry = found.first { it.packageName == userPkg1 }
            val disableRes = bootManager.setReceiverEnabled(musicEntry, enabled = false)
            assertTrue(disableRes is CommandResult.Success)
            assertEquals("pm disable $userPkg1/com.user.music.BootReceiver", recordedCommands.last())
            assertEquals(1, repo.getDisabledBootReceiversOnce().size)

            // Intentar desactivar app protegida queda bloqueado siempre
            val blockedAttempt = bootManager.setReceiverEnabled(
                musicEntry.copy(packageName = protectedPkg, componentFlattened = "$protectedPkg/X"),
                enabled = false
            )
            assertTrue(blockedAttempt is CommandResult.Failure)

            val restoreRes = bootManager.restoreAllBootReceivers()
            assertEquals(1, restoreRes.attempted)
            assertEquals(1, restoreRes.succeeded)
            assertEquals("pm enable $userPkg1/com.user.music.BootReceiver", recordedCommands.last())
            assertTrue(repo.getDisabledBootReceiversOnce().isEmpty())
        } finally {
            app.executorManager.overrideExecutorForTest = null
            db.close()
        }
    }

    @Test
    fun `Optimization Center opens from Settings and Performance widget, shares 10s ticker only when visible, renders chart and records PSS`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.resetForTest(context)
        FramePerformanceMonitor.reset()
        val app = context.applicationContext as FrostLauncherApp

        val activeReads = AtomicInteger(0)
        app.executorManager.overrideExecutorForTest = object : CommandExecutor {
            override val id = "root"
            override val displayName = "Root Test"
            override suspend fun isAvailable(): Boolean = true
            override suspend fun suspendApp(packageName: String, method: SuspendCommandMethod): CommandResult =
                CommandResult.Success(transport = "test")
            override suspend fun unsuspendApp(packageName: String, method: SuspendCommandMethod): CommandResult =
                CommandResult.Success(transport = "test")
            override suspend fun forceStopPackage(packageName: String): CommandResult =
                CommandResult.Success(transport = "test")
            override suspend fun readActiveUserProcessesPss(): CommandResult {
                activeReads.incrementAndGet()
                return CommandResult.Success(output = "")
            }
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val vm = ViewModelProvider(activity)[LauncherViewModel::class.java]
            val baselinePerf = FramePerformanceMonitor.snapshot()

            // 1. Entrada desde Ajustes y vuelta a Ajustes al cerrar
            vm.openSettings()
            shadowOf(Looper.getMainLooper()).idle()
            vm.openOptimizationCenter(fromSettings = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(OverlayScreen.OPTIMIZATION_CENTER, vm.overlayState.value.screen)
            assertNotNull(activity.supportFragmentManager.findFragmentByTag("optimization_center") as? OptimizationCenterFragment)

            vm.closeOverlay()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(OverlayScreen.SETTINGS, vm.overlayState.value.screen)
            vm.closeOverlay()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(OverlayScreen.NONE, vm.overlayState.value.screen)

            // 2. Entrada al tocar el widget Rendimiento y vuelta directa al escritorio
            val perfWidget = DesktopWidgetView(activity).apply {
                setOnClickListener {
                    vm.openOptimizationCenter(fromSettings = false)
                }
            }
            perfWidget.bind(
                tile = DesktopTileModel.WidgetTile(
                    item = DesktopItemEntity(
                        id = "widget:perf_test",
                        itemType = DesktopItemEntity.TYPE_WIDGET,
                        page = 0,
                        column = 0,
                        row = 0,
                        spanX = 2,
                        spanY = 2,
                        widgetType = DesktopWidgetType.PERFORMANCE.key
                    ),
                    widgetType = DesktopWidgetType.PERFORMANCE,
                    config = DesktopWidgetConfig()
                ),
                theme = vm.resolvedTheme.value,
                columns = 4,
                rows = 6,
                telemetry = SystemTelemetryProvider.captureSnapshot(activity, 2048L, true),
                resizeModeActive = false,
                iconCache = app.iconCache,
                appsByPkg = emptyMap()
            )
            perfWidget.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(OverlayScreen.OPTIMIZATION_CENTER, vm.overlayState.value.screen)
            vm.closeOverlay()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(OverlayScreen.NONE, vm.overlayState.value.screen)

            // 3. Temporizador compartido de 10 s: activo solo en Centro de optimización o escritorio con pantalla encendida
            val ticks = AtomicInteger(0)
            val ticker = SharedWidgetTicker(activity) { ticks.incrementAndGet() }
            val pm = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
            shadowOf(pm).setIsInteractive(true)

            ticker.onStart()
            ticker.setDesktopVisible(false)
            ticker.setOptimizationCenterVisible(true)
            assertTrue(ticker.isRunning)
            val beforeAdvance = ticks.get()
            shadowOf(Looper.getMainLooper()).idleFor(10_100, TimeUnit.MILLISECONDS)
            assertTrue(ticks.get() > beforeAdvance)

            // Al salir o apagar pantalla se detiene inmediatamente
            ticker.setOptimizationCenterVisible(false)
            assertFalse(ticker.isRunning)
            val afterClose = ticks.get()
            shadowOf(Looper.getMainLooper()).idleFor(15_000, TimeUnit.MILLISECONDS)
            assertEquals(afterClose, ticks.get())
            ticker.onStop()

            // 4. Dibujo directo de gráfico 7 días
            val chart = FreedRamBarChartView(activity)
            chart.setData(
                listOf(
                    DailyFreedRamPoint("2026-06-09", "Mar", 12_000L, false),
                    DailyFreedRamPoint("2026-06-10", "Mié", 0L, false),
                    DailyFreedRamPoint("2026-06-11", "Jue", 48_000L, false),
                    DailyFreedRamPoint("2026-06-12", "Vie", 24_000L, false),
                    DailyFreedRamPoint("2026-06-13", "Sáb", 0L, false),
                    DailyFreedRamPoint("2026-06-14", "Dom", 10_000L, false),
                    DailyFreedRamPoint("2026-06-15", "Lun", 64_000L, true)
                )
            )
            chart.measure(
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY)
            )
            chart.layout(0, 0, 640, 240)
            val canvasBmp = Bitmap.createBitmap(640, 240, Bitmap.Config.ARGB_8888)
            chart.draw(Canvas(canvasBmp))
            assertTrue(chart.contentDescription.toString().contains("62.5 MB"))
            canvasBmp.recycle()

            FramePerformanceMonitor.recordFrameDurationNsForTest(8_000_000L)
            val afterPerf = FramePerformanceMonitor.snapshot()
            assertTrue(afterPerf.pssKb >= 0L)
            assertEquals(baselinePerf.slowFrames, afterPerf.slowFrames)
        } finally {
            app.executorManager.overrideExecutorForTest = null
            controller.pause().stop().destroy()
        }
    }

    @Suppress("DEPRECATION")
    private fun registerMockPackageWithBootReceiver(
        pm: android.content.pm.PackageManager,
        pkg: String,
        label: String,
        receiverCls: String,
        isSystem: Boolean
    ) {
        val shadowPm = shadowOf(pm)
        val appInfo = ApplicationInfo().apply {
            packageName = pkg
            nonLocalizedLabel = label
            enabled = true
            flags = if (isSystem) ApplicationInfo.FLAG_SYSTEM else 0
        }
        val actInfo = ActivityInfo().apply {
            packageName = pkg
            name = receiverCls
            enabled = true
            applicationInfo = appInfo
        }
        val pkgInfo = PackageInfo().apply {
            packageName = pkg
            applicationInfo = appInfo
            receivers = arrayOf(actInfo)
        }
        shadowPm.installPackage(pkgInfo)
        pm.setComponentEnabledSetting(
            ComponentName(pkg, receiverCls),
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            0
        )
        val ri = ResolveInfo().apply {
            activityInfo = actInfo
            nonLocalizedLabel = label
        }
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(Intent(Intent.ACTION_BOOT_COMPLETED), ri)
    }
}
