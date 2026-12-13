package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cache.AppIconCache
import com.example.classifier.AppClassifier
import com.example.classifier.LayeredAppClassifier
import com.example.data.db.AppEntryEntity
import com.example.data.db.ClassifierOverrideEntity
import com.example.data.db.FolderEntity
import com.example.data.db.FrostDatabase
import com.example.data.db.FrozenAppEntity
import com.example.data.db.LauncherRepository
import com.example.data.prefs.FrostPreferences
import com.example.data.prefs.SuspendCommandMethod
import com.example.exec.CommandExecutor
import com.example.monitor.AppPackageMonitor
import com.example.suspend.SafetyBlocklist
import com.example.ui.OverlayScreen
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches Frost Launcher`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Frost Launcher", context.getString(R.string.app_name))
    }

    @Test
    fun `default freeze mode is pm disable-user`() {
        val prefs = FrostPreferences()
        assertEquals(SuspendCommandMethod.PM_DISABLE, prefs.suspendCommandMethod)
        assertEquals(
            SuspendCommandMethod.PM_DISABLE,
            SuspendCommandMethod.fromKey("unknown_or_null")
        )
        assertEquals(
            SuspendCommandMethod.PM_SUSPEND,
            SuspendCommandMethod.fromKey("pm_suspend")
        )
    }

    @Test
    fun `classifier prioritizes manual override over everything else`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val classifier = LayeredAppClassifier(context)
        val overrides = mapOf(
            "com.whatsapp" to ClassifierOverrideEntity(
                packageName = "com.whatsapp",
                folderId = "custom_work",
                folderName = "Trabajo"
            )
        )
        val res = classifier.classify(
            AppClassifier.AppMetadata(
                packageName = "com.whatsapp",
                label = "WhatsApp",
                androidCategory = ApplicationInfo.CATEGORY_SOCIAL
            ),
            overrides
        )
        assertEquals("custom_work", res.folderId)
        assertEquals("Trabajo", res.folderName)
        assertEquals(AppClassifier.ClassificationSource.USER_OVERRIDE, res.source)
    }

    @Test
    fun `classifier uses layered rules and enforces 3-app folder minimum including frozen apps`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val classifier = LayeredAppClassifier(context)

        val apps = listOf(
            AppEntryEntity("com.whatsapp", "WhatsApp", "c1", false, "otros"),
            AppEntryEntity("org.telegram.messenger", "Telegram", "c2", false, "otros"),
            AppEntryEntity("com.spotify.music", "Spotify", "c4", false, "otros"),
            AppEntryEntity("com.example.miapp", "Mi App Única", "c5", false, "otros")
        )
        val frozenApps = listOf(
            FrozenAppEntity(
                packageName = "com.discord",
                label = "Discord",
                componentName = "c3",
                folderId = "otros"
            )
        )
        val meta = mapOf(
            "com.whatsapp" to AppClassifier.AppMetadata("com.whatsapp", "WhatsApp", ApplicationInfo.CATEGORY_SOCIAL),
            "org.telegram.messenger" to AppClassifier.AppMetadata("org.telegram.messenger", "Telegram", ApplicationInfo.CATEGORY_UNDEFINED),
            "com.spotify.music" to AppClassifier.AppMetadata("com.spotify.music", "Spotify", ApplicationInfo.CATEGORY_AUDIO),
            "com.example.miapp" to AppClassifier.AppMetadata("com.example.miapp", "Mi App Única", ApplicationInfo.CATEGORY_UNDEFINED)
        )

        val preview = classifier.buildReorganizePreview(
            currentApps = apps,
            metadataMap = meta,
            manualOverrides = emptyMap(),
            existingFolders = emptyList(),
            existingFrozen = frozenApps
        )

        val byPkg = preview.updatedApps.associateBy { it.packageName }
        val frozenByPkg = preview.updatedFrozenApps.associateBy { it.packageName }
        assertEquals("social", byPkg["com.whatsapp"]?.folderId)
        assertEquals("social", byPkg["org.telegram.messenger"]?.folderId)
        assertEquals("social", frozenByPkg["com.discord"]?.folderId)
        assertEquals("otros", byPkg["com.spotify.music"]?.folderId)
        assertEquals("otros", byPkg["com.example.miapp"]?.folderId)
    }

    @Test
    fun `repository union keeps frozen apps visible even when hidden from visible table`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LauncherRepository(db.frostDao())
            repo.upsertFolder(FolderEntity("social", "Social", sortOrder = 10))
            repo.upsertApp(
                AppEntryEntity(
                    packageName = "com.visible.app",
                    label = "Visible App",
                    componentName = "com.visible.app/.Main",
                    isSystemApp = false,
                    folderId = "social"
                )
            )
            repo.upsertFrozenApp(
                FrozenAppEntity(
                    packageName = "com.frozen.app",
                    label = "Frozen App",
                    componentName = "com.frozen.app/.Main",
                    folderId = "social",
                    freezeMode = 0,
                    reFreezeRule = 1,
                    isCurrentlyFrozen = true
                )
            )

            val unified = repo.getUnifiedAppsOnce()
            assertEquals(2, unified.size)
            val frozenEntry = unified.firstOrNull { it.packageName == "com.frozen.app" }
            assertNotNull(frozenEntry)
            assertTrue(frozenEntry!!.isSuspended)
            assertTrue(frozenEntry.inSuspendList)
            assertEquals(0, frozenEntry.freezeModeOverride)
            assertEquals(1, frozenEntry.suspendModeOverride)

            val suspendUnion = repo.getSuspendListAppsOnce()
            assertEquals(1, suspendUnion.size)
            assertEquals("com.frozen.app", suspendUnion.first().packageName)
        } finally {
            db.close()
        }
    }

    @Test
    fun `icon cache exports and decodes reduced PNG icon bytes for frozen apps`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = AppIconCache(context)
        val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.CYAN)
        }
        cache.putPreloadedForTest("com.frozen.icon", bmp)
        val exported = cache.exportIconPngBytes("com.frozen.icon", null)
        assertNotNull(exported)
        assertTrue(exported!!.isNotEmpty())

        val decoded = cache.decodePngBytes(exported)
        assertNotNull(decoded)
        assertEquals(48, decoded!!.width)
    }

    @Test
    fun `package monitor detects disabled adoptable apps and distinguishes disabled vs uninstalled`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)

        val disabledPkg = "com.example.disableduserapp"
        val disabledAppInfo = ApplicationInfo().apply {
            packageName = disabledPkg
            name = "App Congelada Previa"
            nonLocalizedLabel = "App Congelada Previa"
            enabled = false
            category = ApplicationInfo.CATEGORY_SOCIAL
        }
        val disabledPkgInfo = PackageInfo().apply {
            packageName = disabledPkg
            applicationInfo = disabledAppInfo
            activities = arrayOf(
                ActivityInfo().apply {
                    packageName = disabledPkg
                    name = "$disabledPkg.MainActivity"
                    applicationInfo = disabledAppInfo
                }
            )
        }
        shadowPm.installPackage(disabledPkgInfo)

        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        shadowPm.addResolveInfoForIntent(
            launcherIntent,
            ResolveInfo().apply {
                activityInfo = disabledPkgInfo.activities!![0]
                nonLocalizedLabel = "App Congelada Previa"
            }
        )

        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LauncherRepository(db.frostDao())
            val monitor = AppPackageMonitor(
                context = context,
                repository = repo,
                classifier = LayeredAppClassifier(context),
                iconCache = AppIconCache(context),
                safetyBlocklist = SafetyBlocklist(context)
            )

            // Aunque esté deshabilitada (enabled == false), sigue instalada realmente
            val info = monitor.getAppInfoOrNull(disabledPkg)
            assertNotNull(info)
            assertFalse(info!!.enabled)
            assertTrue(monitor.isPackageReallyInstalled(disabledPkg))
            assertNull(monitor.getAppInfoOrNull("com.example.nonexistent.pkg"))

            val detected = monitor.findAdoptableDisabledApps()
            val match = detected.firstOrNull { it.packageName == disabledPkg }
            assertNotNull(match)
            assertEquals("App Congelada Previa", match!!.label)

            val adoptedCount = monitor.adoptDisabledApps(listOf(match))
            assertEquals(1, adoptedCount)
            assertNotNull(repo.getFrozenApp(disabledPkg))
            // Ya importada: no vuelve a aparecer en pendientes de importar
            assertTrue(monitor.findAdoptableDisabledApps().none { it.packageName == disabledPkg })
        } finally {
            db.close()
        }
    }

    @Test
    fun `safety blocklist protects critical system and root packages`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val blocklist = SafetyBlocklist(context)
        assertTrue(blocklist.isProtected(context.packageName))
        assertTrue(blocklist.isProtected("com.android.systemui"))
        assertTrue(blocklist.isProtected("com.android.settings"))
        assertTrue(blocklist.isProtected("moe.shizuku.privileged.api"))
        assertTrue(blocklist.isProtected("com.topjohnwu.magisk"))
        assertFalse(blocklist.isProtected("com.example.randomgame"))
    }

    @Test
    fun `package validator rejects shell injection attempts`() {
        assertTrue(CommandExecutor.isValidPackageName("com.whatsapp"))
        assertTrue(CommandExecutor.isValidPackageName("org.telegram.messenger"))
        assertFalse(CommandExecutor.isValidPackageName("com.whatsapp; rm -rf /"))
        assertFalse(CommandExecutor.isValidPackageName("com.whatsapp && id"))
        assertFalse(CommandExecutor.isValidPackageName(""))
    }

    @Test
    fun `trampoline forwards to MainActivity HOME and finishes immediately`() {
        val controller = Robolectric.buildActivity(LauncherTrampolineActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertTrue(activity.isFinishing)

            val nextIntent = shadowOf(activity).nextStartedActivity
            assertNotNull(nextIntent)
            assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
            assertTrue(nextIntent.hasCategory(Intent.CATEGORY_HOME))
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `MainActivity singleTask closes drawer fragment on HOME newIntent`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()

            // Abrir el cajón de apps
            activity.findViewById<android.view.View>(R.id.homeDrawerHandle).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNotNull(activity.supportFragmentManager.findFragmentByTag("drawer"))

            // Simular pulsación de HOME (onNewIntent)
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            controller.newIntent(homeIntent)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            // El cajón debe cerrarse y no quedar en el back stack
            assertEquals(0, activity.supportFragmentManager.backStackEntryCount)
            assertEquals(
                OverlayScreen.NONE,
                androidx.lifecycle.ViewModelProvider(activity)[com.example.ui.LauncherViewModel::class.java]
                    .overlayState.value.screen
            )
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `fast launch opens immediately without pre-launch polling when package becomes launchable`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        val pkg = "com.example.quickunfreeze"

        val appInfo = ApplicationInfo().apply {
            packageName = pkg
            name = "Quick Unfreeze App"
            nonLocalizedLabel = "Quick Unfreeze App"
            enabled = true
        }
        val actInfo = ActivityInfo().apply {
            packageName = pkg
            name = "$pkg.MainActivity"
            applicationInfo = appInfo
        }
        val pkgInfo = PackageInfo().apply {
            packageName = pkg
            applicationInfo = appInfo
            activities = arrayOf(actInfo)
        }
        shadowPm.installPackage(pkgInfo)
        val resolveIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(pkg)
        }
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            resolveIntent,
            ResolveInfo().apply {
                activityInfo = actInfo
                nonLocalizedLabel = "Quick Unfreeze App"
            }
        )

        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LauncherRepository(db.frostDao())
            val prefsRepo = com.example.data.prefs.PreferencesRepository(context)
            val execManager = com.example.exec.CommandExecutorManager(context, prefsRepo)
            var enabledViaDirect = false
            execManager.overrideExecutorForTest = object : CommandExecutor {
                override val id = "fake_binder"
                override val displayName = "Fake Binder"
                override suspend fun isAvailable() = true
                override suspend fun suspendApp(
                    packageName: String,
                    method: com.example.data.prefs.SuspendCommandMethod
                ) = com.example.exec.CommandResult.Success(transport = "shizuku_binder")

                override suspend fun unsuspendApp(
                    packageName: String,
                    method: com.example.data.prefs.SuspendCommandMethod
                ): com.example.exec.CommandResult {
                    enabledViaDirect = true
                    return com.example.exec.CommandResult.Success(transport = "shizuku_binder")
                }
            }

            val blocklist = SafetyBlocklist(context)
            val iconCache = AppIconCache(context)
            val monitor = AppPackageMonitor(
                context = context,
                repository = repo,
                classifier = LayeredAppClassifier(context),
                iconCache = iconCache,
                safetyBlocklist = blocklist
            )
            val manager = com.example.suspend.SuspensionManager(
                context = context,
                repository = repo,
                prefsRepo = prefsRepo,
                executorManager = execManager,
                safetyBlocklist = blocklist,
                alarmScheduler = com.example.suspend.ExactAlarmScheduler(context),
                iconCache = iconCache,
                packageMonitorProvider = { monitor }
            )

            val launched = manager.unsuspendAndLaunch(
                packageName = pkg,
                componentNameFlat = "$pkg/$pkg.MainActivity",
                knownSuspended = true,
                knownLabel = "Quick Unfreeze App",
                knownFreezeModeOverride = 0
            )

            assertTrue(launched)
            assertTrue(enabledViaDirect)
        } finally {
            db.close()
        }
    }

    @Test
    fun `DirectPackageBinderBridge handles missing binder gracefully and triggers fallback`() {
        val bridge = com.example.exec.DirectPackageBinderBridge(
            serviceBinderProvider = { null },
            callingPackageProvider = { "com.android.shell" }
        )
        assertFalse(bridge.warmup())
        assertTrue(bridge.setApplicationEnabled("com.example.app", true).isFailure)
        assertTrue(bridge.forceStopPackage("com.example.app").isFailure)
        assertTrue(bridge.setPackageSuspended("com.example.app", true).isFailure)
    }

    @Test
    fun `LaunchTimingLogger records steps safely in debug and handles focus loss`() {
        val session = com.example.util.LaunchTimingLogger.start("com.example.app", wasFrozen = true)
        session.markEnableDone("shizuku_binder")
        session.markEnabledConfirmed(retries = 0)
        session.markStartActivityDone()
        com.example.util.LaunchTimingLogger.onMainWindowFocusLost()
        session.cancel()
    }

    @Test
    fun `icon cache persists exact WebP icon to disk and removes single package cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkg = "com.example.diskcache"
        val cache = AppIconCache(context)
        val bmp = Bitmap.createBitmap(cache.iconSizePx, cache.iconSizePx, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }
        cache.putPreloadedForTest(pkg, bmp)
        val bytes = cache.exportIconPngBytes(pkg, null)
        assertNotNull(bytes)

        val diskFile = cache.getDiskCacheFile(pkg)
        assertTrue(diskFile.exists())
        assertTrue(diskFile.length() > 0L)

        cache.removePackage(pkg)
        assertNull(cache.getPreloaded(pkg))
        assertFalse(diskFile.exists())
    }

    @Test
    fun `icon cache preloads 30 plus 20 batches, persists dominant colors, and binds placeholder`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        val cache = AppIconCache(context)
        cache.clearAllInMemoryForTest()

        val items = (1..55).map { idx ->
            val pkg = "com.example.batchapp$idx"
            val appInfo = ApplicationInfo().apply {
                packageName = pkg
                name = "Batch App $idx"
            }
            val pkgInfo = PackageInfo().apply {
                packageName = pkg
                applicationInfo = appInfo
            }
            shadowPm.installPackage(pkgInfo)
            shadowPm.setApplicationIcon(
                pkg,
                android.graphics.drawable.ColorDrawable(if (idx % 2 == 0) Color.MAGENTA else Color.GREEN)
            )
            pkg to null
        }

        // Antes de precargar, bindIcon debe dibujar placeholder redondeado con color (nunca null/vacío)
        val iv = android.widget.ImageView(context)
        cache.bindIcon(iv, "com.example.batchapp2")
        assertTrue(iv.drawable is android.graphics.drawable.GradientDrawable)

        val batchSizes = mutableListOf<Int>()
        val job = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            cache.batchReadyPackages.collect { batch ->
                batchSizes.add(batch.size)
            }
        }

        cache.preloadAllInternal(items)
        job.cancel()

        assertEquals(listOf(30, 20, 5), batchSizes)
        assertEquals(55, cache.getPreloadedCount())
        assertNotNull(cache.getStoredDominantColorOrNull("com.example.batchapp2"))

        // Una nueva instancia recupera los colores dominantes guardados en disco
        val cacheReloaded = AppIconCache(context)
        assertNotNull(cacheReloaded.getStoredDominantColorOrNull("com.example.batchapp2"))

        // Actualizar una sola app no borra ni afecta al resto
        cache.updateSinglePackageSuspend("com.example.batchapp2", null)
        assertNotNull(cache.getPreloaded("com.example.batchapp2"))
        assertEquals(55, cache.getPreloadedCount())
    }

    @Test
    fun `rapid drawer search filtering between 20, 15, 1 and 0 apps never crashes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as FrostLauncherApp
        val repo = app.launcherRepository
        app.appPackageMonitor.syncAllApps(triggerIconPreload = false)

        repo.upsertFolder(FolderEntity("otros", "Otros", sortOrder = 999))
        val entries = (1..20).map { i ->
            val label = when {
                i <= 15 -> "FiltroQuince App $i"
                else -> "OtroNombre $i"
            }
            val pkg = if (i == 1) "com.filter.unico1" else "com.filter.app$i"
            AppEntryEntity(
                packageName = pkg,
                label = label,
                componentName = "$pkg/.Main",
                isSystemApp = false,
                folderId = "otros",
                position = i
            )
        }
        repo.upsertApps(entries)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.findViewById<android.view.View>(R.id.homeDrawerHandle).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val searchInput = activity.findViewById<android.widget.EditText>(R.id.etDrawerSearch)
            val rvAllApps = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvAllApps)
            assertNotNull(searchInput)
            assertNotNull(rvAllApps)

            // Cambiar texto muy rápido pasando por 15, 1, 0 y borrar por completo varias veces
            val rapidQueries = listOf(
                "FiltroQuince",   // 15 resultados
                "unico1",         // 1 resultado
                "zzzz_nada_0",    // 0 resultados
                "",               // todos
                "FiltroQuince",   // 15 resultados
                "zzzz_nada_0",    // 0 resultados
                "unico1",         // 1 resultado
                ""                // todos
            )
            for (q in rapidQueries) {
                searchInput.setText(q)
            }
            shadowOf(android.os.Looper.getMainLooper()).idle()

            // Verificamos cada paso esperando brevemente al AsyncListDiffer sin cierres
            val waitCount: (Int) -> Unit = { expected ->
                repeat(80) {
                    shadowOf(android.os.Looper.getMainLooper()).idle()
                    if (rvAllApps.adapter?.itemCount == expected) return@repeat
                    Thread.sleep(15)
                }
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertEquals(expected, rvAllApps.adapter?.itemCount)
            }

            searchInput.setText("FiltroQuince")
            waitCount(15)

            searchInput.setText("unico1")
            waitCount(1)

            searchInput.setText("zzzz_nada_0")
            waitCount(0)

            searchInput.setText("")
            repeat(80) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                if ((rvAllApps.adapter?.itemCount ?: 0) >= 20) return@repeat
                Thread.sleep(15)
            }
            assertTrue((rvAllApps.adapter?.itemCount ?: 0) >= 20)
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `crash reporter writes full report with trim level, 50-action ring, 10-file cap, and 200KB cap`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.example.crash.CrashReporter.resetForTest(context)

        // Historial circular de 50 acciones (agregamos 60 -> quedan últimas 50)
        for (i in 1..60) {
            com.example.crash.CrashReporter.recordAction("Accion #$i")
        }
        val history = com.example.crash.CrashReporter.getActionHistorySnapshot()
        assertEquals(50, history.size)
        assertFalse(history.first().contains("Accion #1]"))
        assertTrue(history.first().contains("Accion #11"))
        assertTrue(history.last().contains("Accion #60"))

        com.example.crash.CrashReporter.recordTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

        // Escribir 12 reportes con carga grande para comprobar tope de 10 archivos y límite ~200 KB
        val hugeMessage = "X".repeat(260 * 1024)
        for (i in 1..12) {
            val rootCause = IllegalArgumentException("Causa raiz $i: $hugeMessage")
            val top = IllegalStateException("Fallo superior $i", rootCause)
            com.example.crash.CrashReporter.writeExceptionReport(
                context = context,
                kind = "UncaughtException",
                threadName = "main",
                threadId = 1L,
                throwable = top,
                markUnseenForNextLaunch = true,
                countAsCrashForLoop = false,
                nowMillis = 1_700_000_000_000L + i * 100L
            )
        }

        val reports = com.example.crash.CrashReporter.listReports(context)
        assertEquals(10, reports.size)

        val newest = reports.first()
        assertTrue(newest.file.length() <= com.example.crash.CrashReporter.MAX_REPORT_BYTES + 64)
        val text = com.example.crash.CrashReporter.readReportText(newest.file)
        assertTrue(text.contains("TRIM_MEMORY_UI_HIDDEN"))
        assertTrue(text.contains("Fallo superior 12"))
        assertTrue(text.contains("Runtime heap"))
        assertTrue(text.contains("reporte truncado"))

        // Aviso pendiente al abrir y FileProvider share intent
        val notice = com.example.crash.CrashReporter.consumeUnseenPreviousError(context)
        assertNotNull(notice)
        assertNull(com.example.crash.CrashReporter.consumeUnseenPreviousError(context))

        val shareIntent = com.example.crash.CrashReporter.buildShareIntent(context, newest.file)
        assertEquals(Intent.ACTION_SEND, shareIntent.action)
        assertTrue((shareIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        val deleted = com.example.crash.CrashReporter.deleteAllReports(context)
        assertEquals(10, deleted)
        assertTrue(com.example.crash.CrashReporter.listReports(context).isEmpty())
    }

    @Test
    fun `anti-loop safe mode activates when launcher crashes more than 3 times under 1 minute`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.example.crash.CrashReporter.resetForTest(context)
        val t0 = 1_700_000_100_000L

        com.example.crash.CrashReporter.recordCrashTimestamp(context, t0)
        com.example.crash.CrashReporter.recordCrashTimestamp(context, t0 + 5_000L)
        com.example.crash.CrashReporter.recordCrashTimestamp(context, t0 + 10_000L)
        assertFalse(com.example.crash.CrashReporter.evaluateSafeMode(context, t0 + 12_000L))

        // 4º cierre en menos de 1 minuto (> 3 veces) -> activa Modo Seguro
        com.example.crash.CrashReporter.recordCrashTimestamp(context, t0 + 15_000L)
        assertTrue(com.example.crash.CrashReporter.evaluateSafeMode(context, t0 + 16_000L))

        // Pasado más de 1 minuto sin fallos, deja de estar en ventana de bucle
        assertFalse(com.example.crash.CrashReporter.evaluateSafeMode(context, t0 + 80_000L))

        com.example.crash.CrashReporter.resetForTest(context)
    }

    @Test
    fun `repository batch updates update mode, timing, and keepAlive for multiple packages`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LauncherRepository(db.frostDao())
            val p1 = "com.batch.one"
            val p2 = "com.batch.two"
            repo.upsertApp(AppEntryEntity(p1, "One", "$p1/.Main", false, "otros", inSuspendList = true))
            repo.upsertFrozenApp(FrozenAppEntity(p2, "Two", "$p2/.Main", folderId = "otros"))

            repo.setAppsFreezeModeBatch(listOf(p1, p2), modeOverride = 1)
            repo.setAppsSuspendTimingBatch(listOf(p1, p2), modeOverride = 3, customSeconds = 90)
            repo.setKeepAliveExceptionBatch(listOf(p1, p2), keepAlive = true)

            val app1 = repo.getApp(p1)!!
            val frozen2 = repo.getFrozenApp(p2)!!
            assertEquals(1, app1.freezeModeOverride)
            assertEquals(3, app1.suspendModeOverride)
            assertEquals(90, app1.customDelaySeconds)
            assertTrue(app1.keepAliveException)

            assertEquals(1, frozen2.freezeMode)
            assertEquals(3, frozen2.reFreezeRule)
            assertEquals(90, frozen2.customDelaySeconds)
            assertTrue(frozen2.keepAliveException)
        } finally {
            db.close()
        }
    }

    @Test
    fun `opening and closing drawer 20 times reuses single fragment then search, app tap and folder open work without crash`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as FrostLauncherApp
        val repo = app.launcherRepository
        val shadowPm = shadowOf(context.packageManager)

        val testPkg = "com.example.reuseapp"
        val appInfo = ApplicationInfo().apply {
            packageName = testPkg
            name = "Reuse Target App"
            nonLocalizedLabel = "Reuse Target App"
            enabled = true
        }
        val actInfo = ActivityInfo().apply {
            packageName = testPkg
            name = "$testPkg.MainActivity"
            applicationInfo = appInfo
        }
        val pkgInfo = PackageInfo().apply {
            packageName = testPkg
            applicationInfo = appInfo
            activities = arrayOf(actInfo)
        }
        shadowPm.installPackage(pkgInfo)
        shadowPm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(testPkg)
            },
            ResolveInfo().apply {
                activityInfo = actInfo
                nonLocalizedLabel = "Reuse Target App"
            }
        )

        app.appPackageMonitor.syncAllApps(triggerIconPreload = false)
        app.database.frostDao().clearDesktopItems()
        repo.upsertFolder(FolderEntity("herramientas", "Herramientas", sortOrder = 1))
        repo.upsertApps(
            listOf(
                AppEntryEntity(
                    packageName = testPkg,
                    label = "Reuse Target App",
                    componentName = "$testPkg/$testPkg.MainActivity",
                    isSystemApp = false,
                    folderId = "herramientas",
                    position = 0
                ),
                AppEntryEntity(
                    packageName = "com.example.reuseapp2",
                    label = "Otra App",
                    componentName = "com.example.reuseapp2/.Main",
                    isSystemApp = false,
                    folderId = "herramientas",
                    position = 1
                )
            )
        )
        app.database.frostDao().upsertDesktopItem(
            com.example.data.db.DesktopItemEntity(
                id = com.example.data.db.DesktopItemEntity.folderId("herramientas"),
                itemType = com.example.data.db.DesktopItemEntity.TYPE_FOLDER,
                packageName = null,
                folderId = "herramientas",
                page = 0,
                column = 0,
                row = 0
            )
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            var initialDrawerFragment: androidx.fragment.app.Fragment? = null

            // Abrir y cerrar el cajón 20 veces seguidas
            repeat(20) { cycle ->
                activity.findViewById<android.view.View>(R.id.homeDrawerHandle).performClick()
                shadowOf(android.os.Looper.getMainLooper()).idle()

                val drawerFragment = activity.supportFragmentManager.findFragmentByTag("drawer")
                assertNotNull("Cycle $cycle should have drawer fragment", drawerFragment)
                assertFalse("Cycle $cycle drawer should be visible", drawerFragment!!.isHidden)
                if (initialDrawerFragment == null) {
                    initialDrawerFragment = drawerFragment
                } else {
                    assertTrue(
                        "Cycle $cycle must reuse the same AppDrawerFragment instance",
                        initialDrawerFragment === drawerFragment
                    )
                }

                activity.findViewById<android.view.View>(R.id.btnDrawerBack).performClick()
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertTrue("Cycle $cycle drawer should hide on close", drawerFragment.isHidden)
            }

            // Volver a abrir, buscar y pulsar una app en el cajón
            activity.findViewById<android.view.View>(R.id.homeDrawerHandle).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val searchInput = activity.findViewById<android.widget.EditText>(R.id.etDrawerSearch)
            searchInput.setText("Reuse Target")
            val rvAllApps = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvAllApps)
            repeat(80) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                if (rvAllApps.adapter?.itemCount == 1) return@repeat
                Thread.sleep(15)
            }

            rvAllApps.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY)
            )
            rvAllApps.layout(0, 0, 1080, 1920)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals(1, rvAllApps.adapter?.itemCount)
            val appHolder = rvAllApps.findViewHolderForAdapterPosition(0)
            assertNotNull(appHolder)
            appHolder!!.itemView.performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            // Al pulsar una app, se lanza y el cajón se cierra sin crashes
            val started = shadowOf(activity).nextStartedActivity
            assertNotNull(started)
            assertEquals(testPkg, started.`package` ?: started.component?.packageName)
            assertTrue(initialDrawerFragment!!.isHidden)

            // Abrir carpeta en el escritorio de cuadrícula (capa translúcida) y pulsar una app dentro
            val desktopPager = activity.findViewById<com.example.ui.home.DesktopPagerView>(R.id.desktopPager)
            repeat(10) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                val pageView = desktopPager.currentVisiblePageView()
                if (pageView != null && pageView.childCount > 0) return@repeat
                Thread.sleep(25)
            }
            desktopPager.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1500, android.view.View.MeasureSpec.EXACTLY)
            )
            desktopPager.layout(0, 0, 1080, 1500)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals(1, desktopPager.attachedPageCount())
            val pageView = desktopPager.currentVisiblePageView()
            assertNotNull(pageView)
            val folderTileView = pageView!!.tileViewAtCell(0, 0)
            assertNotNull("Expected folder tile at (0,0), childCount=${pageView.childCount}", folderTileView)
            folderTileView!!.performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val folderOverlay = activity.findViewById<android.view.View>(R.id.folderOverlay)
            assertEquals(android.view.View.VISIBLE, folderOverlay.visibility)
            val titleInput = activity.findViewById<android.widget.EditText>(R.id.etOpenFolderName)
            assertEquals("Herramientas", titleInput.text.toString())

            val rvOpenFolderApps = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvOpenFolderApps)
            assertNotNull(rvOpenFolderApps)
            rvOpenFolderApps.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(900, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1000, android.view.View.MeasureSpec.EXACTLY)
            )
            rvOpenFolderApps.layout(0, 0, 900, 1000)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val folderAppHolder = rvOpenFolderApps.findViewHolderForAdapterPosition(0)
            assertNotNull(folderAppHolder)
            folderAppHolder!!.itemView.performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(android.view.View.GONE, folderOverlay.visibility)
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `shared RecycledViewPool ViewHolder never invokes stale adapter listener after clearListeners`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val iconCache = AppIconCache(context)
        val sharedPool = androidx.recyclerview.widget.RecyclerView.RecycledViewPool()

        val entry = AppEntryEntity("com.pool.test", "Pool App", "com.pool.test/.Main", false, "otros")

        var staleCalls = 0
        var activeCalls = 0

        val adapterA = com.example.ui.common.AppGridAdapter(iconCache).apply {
            onAppClickListener = { _, _ -> staleCalls++ }
        }
        val themedContext = androidx.appcompat.view.ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val parent = android.widget.FrameLayout(themedContext)
        val recycledHolder = adapterA.createViewHolder(parent, 0)
        adapterA.submitList(listOf(entry))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        adapterA.onBindViewHolder(recycledHolder, 0)

        // Simular reciclado hacia el pool compartido y limpieza al destruir el primer adaptador/fragmento
        adapterA.onViewRecycled(recycledHolder)
        adapterA.clearListeners()
        sharedPool.putRecycledView(recycledHolder)

        // Un clic sobre un ViewHolder reciclado no debe disparar el listener antiguo
        recycledHolder.itemView.performClick()
        assertEquals(0, staleCalls)

        // Un segundo adaptador reutiliza exactamente el mismo ViewHolder del pool
        val adapterB = com.example.ui.common.AppGridAdapter(iconCache).apply {
            onAppClickListener = { _, _ -> activeCalls++ }
        }
        val reusedHolder = sharedPool.getRecycledView(0) as com.example.ui.common.AppGridAdapter.AppViewHolder
        assertTrue(reusedHolder === recycledHolder)
        adapterB.submitList(listOf(entry))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        adapterB.onBindViewHolder(reusedHolder, 0)

        reusedHolder.itemView.performClick()
        assertEquals(0, staleCalls)
        assertEquals(1, activeCalls)

        adapterB.clearListeners()
        reusedHolder.itemView.performClick()
        assertEquals(1, activeCalls)
    }

    @Test
    fun `ThemeJsonCodec validates schemaVersion, ignores unknown keys, clamps ranges, and parses example themes`() {
        val futureUnknownJson = """
            {
              "schemaVersion": 1,
              "name": "Tema Futuro",
              "version": "2.1",
              "mode": "dark",
              "unknownFutureField": { "particles": 999 },
              "colors": {
                "accent": "#FF00AAFF",
                "surface": "wallpaper",
                "text": "#FFFFFFFF",
                "scrim": "wallpaper"
              },
              "transparency": {
                "dock": 1.8,
                "drawer": -0.3,
                "settings": 0.25,
                "folders": 0.5
              },
              "blur": { "enabled": true, "maxRadiusPx": 400 },
              "shapes": { "iconCornerRadiusDp": 99.0, "folderCornerRadiusDp": 18.0, "dockCornerRadiusDp": -5.0 },
              "typography": { "fontFile": null, "textScale": 4.0 },
              "animations": { "profile": "full", "drawerDurationMs": 5000 }
            }
        """.trimIndent()

        val parsed = com.example.theme.ThemeJsonCodec.parse(futureUnknownJson).getOrThrow()
        assertEquals("Tema Futuro", parsed.spec.name)
        assertEquals(com.example.data.prefs.ThemeMode.DARK, parsed.spec.mode)
        assertEquals(1.0f, parsed.spec.transparency.dock, 0.001f)
        assertEquals(0.0f, parsed.spec.transparency.drawer, 0.001f)
        assertEquals(com.example.theme.ThemeJsonCodec.MAX_BLUR_RADIUS_PX, parsed.spec.blur.maxRadiusPx)
        assertEquals(com.example.theme.ThemeJsonCodec.MAX_ICON_RADIUS_DP, parsed.spec.shapes.iconCornerRadiusDp, 0.001f)
        assertEquals(0.0f, parsed.spec.shapes.dockCornerRadiusDp, 0.001f)
        assertEquals(com.example.theme.ThemeJsonCodec.MAX_TEXT_SCALE, parsed.spec.typography.textScale, 0.001f)
        assertEquals(com.example.data.prefs.PerformanceProfile.FULL, parsed.spec.animations.profile)
        assertEquals(com.example.theme.ThemeJsonCodec.MAX_ANIM_DURATION_MS, parsed.spec.animations.drawerDurationMs)
        assertTrue(parsed.warnings.isNotEmpty())

        // schemaVersion incompatible debe fallar
        val badSchema = """{"schemaVersion": 99, "name": "Incompatible"}"""
        assertTrue(com.example.theme.ThemeJsonCodec.parse(badSchema).isFailure)

        // Ruta insegura en fontFile / imageFile debe fallar
        val pathTraversal = """
            {"schemaVersion": 1, "name": "Malicioso", "typography": {"fontFile": "../evil.ttf"}}
        """.trimIndent()
        assertTrue(com.example.theme.ThemeJsonCodec.parse(pathTraversal).isFailure)

        // Validar los 2 temas de ejemplo incluidos en el repo
        val nordJson = java.io.File("../examples/themes/nord_breeze/theme.json")
            .takeIf { it.exists() }
            ?: java.io.File("examples/themes/nord_breeze/theme.json")
        if (nordJson.exists()) {
            val nord = com.example.theme.ThemeJsonCodec.parse(nordJson.readText()).getOrThrow()
            assertEquals("Nord Breeze", nord.spec.name)
            assertEquals(8.0f, nord.spec.shapes.iconCornerRadiusDp, 0.01f)
        }
        val sunsetJson = java.io.File("../examples/themes/sunset_glass/theme.json")
            .takeIf { it.exists() }
            ?: java.io.File("examples/themes/sunset_glass/theme.json")
        if (sunsetJson.exists()) {
            val sunset = com.example.theme.ThemeJsonCodec.parse(sunsetJson.readText()).getOrThrow()
            assertEquals("Sunset Glass", sunset.spec.name)
            assertEquals(com.example.theme.ThemeColorSource.Wallpaper, sunset.spec.colors.accent)
        }
    }

    @Test
    fun `ThemePackageManager rejects executables and zip-slip and enforces RAM budget when decoding background`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. ZIP con ejecutable (.dex) debe rechazarse
        val evilZipBytes = ByteArrayOutputStream().use { baos ->
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("theme.json"))
                zos.write("""{"schemaVersion":1,"name":"Evil"}""".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("payload.dex"))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val evilRes = com.example.theme.ThemePackageManager.inspectAndStageStream(
            context,
            evilZipBytes.inputStream(),
            "evil"
        )
        assertTrue(evilRes.isFailure)

        // 2. ZIP con traversal ../ debe rechazarse
        val slipZipBytes = ByteArrayOutputStream().use { baos ->
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("../outside.png"))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val slipRes = com.example.theme.ThemePackageManager.inspectAndStageStream(
            context,
            slipZipBytes.inputStream(),
            "slip"
        )
        assertTrue(slipRes.isFailure)

        // 3. ZIP válido con imagen grande PNG se reduce vía inSampleSize + RGB_565 bajo 4 MB en RAM
        val hugeBitmap = Bitmap.createBitmap(2400, 2400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.DKGRAY)
        }
        val pngBytes = ByteArrayOutputStream().use { out ->
            hugeBitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
            out.toByteArray()
        }
        hugeBitmap.recycle()

        val validZipBytes = ByteArrayOutputStream().use { baos ->
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("theme.json"))
                zos.write(
                    """
                    {
                      "schemaVersion": 1,
                      "id": "valid_bg_test",
                      "name": "Valid BG Test",
                      "version": "1.0.0",
                      "background": { "imageFile": "bg.png", "scaleType": "centerCrop" }
                    }
                    """.trimIndent().toByteArray()
                )
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("bg.png"))
                zos.write(pngBytes)
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val staged = com.example.theme.ThemePackageManager.inspectAndStageStream(
            context,
            validZipBytes.inputStream(),
            "valid_bg_test"
        ).getOrThrow()

        try {
            assertEquals("Valid BG Test", staged.spec.name)
            assertNotNull(staged.backgroundBitmap)
            val decoded = staged.backgroundBitmap!!
            assertTrue(decoded.width <= com.example.theme.ThemePackageManager.MAX_BG_DIMENSION_PX)
            assertTrue(decoded.height <= com.example.theme.ThemePackageManager.MAX_BG_DIMENSION_PX)
            assertTrue(decoded.allocationByteCount <= com.example.theme.ThemePackageManager.MAX_DECODED_BG_MEMORY_BYTES)

            // Export round-trip del paquete montado
            val exportedBytes = ByteArrayOutputStream().use { out ->
                com.example.theme.ThemePackageManager.exportThemeToZip(
                    staged.spec,
                    staged.stagingDir,
                    out
                ).getOrThrow()
                out.toByteArray()
            }
            assertTrue(exportedBytes.isNotEmpty())
        } finally {
            staged.stagingDir.deleteRecursively()
        }
    }

    @Test
    fun `theme startup crash fallback reverts to default light theme and logs report`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.example.crash.CrashReporter.resetForTest(context)
        val prefsRepo = com.example.data.prefs.PreferencesRepository(context)
        prefsRepo.setActiveThemeId("broken_custom_theme")
        com.example.crash.CrashReporter.markThemeLoadAttempt(context, "broken_custom_theme")

        val manager = com.example.theme.ThemeManager(context, prefsRepo)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // Debe revertir automáticamente al tema por defecto y registrar reporte local
        val activeAfter = prefsRepo.getSnapshot().activeThemeId
        assertEquals(com.example.theme.ThemeManager.DEFAULT_LIGHT_THEME_ID, activeAfter)
        assertEquals(com.example.theme.ThemeManager.DEFAULT_LIGHT_THEME_ID, manager.resolvedTheme.value.themeId)
        val reports = com.example.crash.CrashReporter.listReports(context)
        assertTrue(reports.isNotEmpty())

        manager.wallpaperColorResolver.stopListening()
        com.example.crash.CrashReporter.resetForTest(context)
    }

    @Test
    fun `wallpaper colors, text scale, and performance profiles update resolved theme and AppGridAdapter`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsRepo = com.example.data.prefs.PreferencesRepository(context)
        prefsRepo.setActiveThemeId(com.example.theme.ThemeManager.DEFAULT_LIGHT_THEME_ID)
        prefsRepo.setBlurEnabled(true)
        prefsRepo.setPerformanceProfile(com.example.data.prefs.PerformanceProfile.BALANCED)
        prefsRepo.setDesktopTextScale(1.0f)

        val resolver = com.example.theme.WallpaperColorResolver(context)
        val manager = com.example.theme.ThemeManager(context, prefsRepo, resolver)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // Cambio en vivo de colores del fondo de pantalla
        resolver.setSnapshotForTest(
            com.example.theme.WallpaperColorSnapshot(
                primaryColor = Color.MAGENTA,
                secondaryColor = Color.YELLOW,
                tertiaryColor = null
            )
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val accentMagenta = manager.resolvedTheme.value.accentColor

        resolver.setSnapshotForTest(
            com.example.theme.WallpaperColorSnapshot(
                primaryColor = Color.GREEN,
                secondaryColor = Color.CYAN,
                tertiaryColor = null
            )
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val accentGreen = manager.resolvedTheme.value.accentColor
        assertFalse("Accent should react live when wallpaper colors change", accentMagenta == accentGreen)

        // Perfil Ligero fuerza blur OFF aunque esté habilitado en Ajustes; Completo activa hooks futuros
        prefsRepo.setPerformanceProfile(com.example.data.prefs.PerformanceProfile.LIGHT)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(manager.resolvedTheme.value.blurEnabled)
        assertFalse(manager.resolvedTheme.value.allowParallaxHook)

        prefsRepo.setPerformanceProfile(com.example.data.prefs.PerformanceProfile.FULL)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(manager.resolvedTheme.value.blurEnabled)
        assertTrue(manager.resolvedTheme.value.allowParallaxHook)
        assertTrue(manager.resolvedTheme.value.allowParticlesHook)

        // Escala de texto en escritorio persistida y reflejada en AppGridAdapter
        prefsRepo.setDesktopTextScale(1.40f)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1.40f, prefsRepo.getSnapshot().desktopTextScale, 0.01f)
        assertEquals(1.40f, manager.resolvedTheme.value.textScale, 0.01f)

        val iconCache = AppIconCache(context)
        val adapter = com.example.ui.common.AppGridAdapter(iconCache)
        adapter.updateTheme(manager.resolvedTheme.value)
        val themedContext = androidx.appcompat.view.ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val parent = android.widget.FrameLayout(themedContext)
        val holder = adapter.createViewHolder(parent, 0)
        adapter.submitList(listOf(AppEntryEntity("com.scale.app", "Scale App", "com.scale.app/.Main", false, "otros")))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        adapter.onBindViewHolder(holder, 0)

        val labelView = holder.itemView.findViewById<android.widget.TextView>(R.id.tvAppLabel)
        val expectedPx = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            12f * 1.40f,
            context.resources.displayMetrics
        )
        assertEquals(expectedPx, labelView.textSize, 0.5f)

        resolver.stopListening()
    }

    @Test
    fun `SwipeUpHomeLayout tracks upward drag and respects scrollable folders and long press`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = androidx.appcompat.view.ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val layout = com.example.ui.home.SwipeUpHomeLayout(themedContext)
        layout.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY)
        )
        layout.layout(0, 0, 1080, 1920)

        // Simular RecyclerView capaz de hacer scroll hacia abajo todavía
        var fakeCanScrollDown = true
        val rvFolders = object : androidx.recyclerview.widget.RecyclerView(themedContext) {
            override fun canScrollVertically(direction: Int): Boolean =
                direction > 0 && fakeCanScrollDown
        }
        rvFolders.layout(0, 200, 1080, 1400)
        layout.addView(rvFolders)
        layout.foldersRecyclerView = rvFolders

        var dragStarted = 0
        var lastProgress = 0f
        var releasedOpen: Boolean? = null

        layout.drawerDragCallback = object : com.example.ui.home.SwipeUpHomeLayout.DrawerDragCallback {
            override fun canBeginDrawerDrag(): Boolean = true
            override fun onDrawerDragStarted() { dragStarted++ }
            override fun onDrawerDragProgress(progress: Float) { lastProgress = progress }
            override fun onDrawerDragReleased(shouldOpen: Boolean, velocityY: Float) { releasedOpen = shouldOpen }
        }

        // 1. Dentro de carpetas cuando aún puede hacer scroll -> NO interceptar
        val downInsideRv = android.view.MotionEvent.obtain(0L, 1L, android.view.MotionEvent.ACTION_DOWN, 500f, 800f, 0)
        val moveInsideRv = android.view.MotionEvent.obtain(0L, 20L, android.view.MotionEvent.ACTION_MOVE, 500f, 500f, 0)
        assertFalse(layout.onInterceptTouchEvent(downInsideRv))
        assertFalse(layout.onInterceptTouchEvent(moveInsideRv))
        assertEquals(0, dragStarted)
        downInsideRv.recycle()
        moveInsideRv.recycle()

        // 2. En espacio vacío / dock -> intercepta al superar distancia, sigue al dedo y abre sobre el umbral
        fakeCanScrollDown = false
        val downEmpty = android.view.MotionEvent.obtain(100L, 101L, android.view.MotionEvent.ACTION_DOWN, 500f, 1700f, 0)
        val moveSmall = android.view.MotionEvent.obtain(100L, 110L, android.view.MotionEvent.ACTION_MOVE, 500f, 1698f, 0)
        val moveUp = android.view.MotionEvent.obtain(100L, 150L, android.view.MotionEvent.ACTION_MOVE, 500f, 1200f, 0)
        val upEmpty = android.view.MotionEvent.obtain(100L, 180L, android.view.MotionEvent.ACTION_UP, 500f, 1100f, 0)

        assertFalse(layout.onInterceptTouchEvent(downEmpty)) // No roba toques ni long press
        assertFalse(layout.onInterceptTouchEvent(moveSmall)) // Dentro de touchSlop
        assertTrue(layout.onInterceptTouchEvent(moveUp))
        assertEquals(1, dragStarted)
        assertTrue(lastProgress > com.example.ui.home.SwipeUpHomeLayout.OPEN_PROGRESS_THRESHOLD)

        assertTrue(layout.onTouchEvent(upEmpty))
        assertEquals(true, releasedOpen)

        downEmpty.recycle()
        moveSmall.recycle()
        moveUp.recycle()
        upEmpty.recycle()
    }

    @Test
    fun `v2 to v3a migration preserves folders, frozen apps, and overrides without losing items`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LauncherRepository(db.frostDao())
            repo.upsertFolder(FolderEntity("social", "Social", sortOrder = 10))
            repo.upsertFolder(FolderEntity("solo_uno", "Solo Uno", sortOrder = 20))
            repo.upsertApp(AppEntryEntity("com.whatsapp", "WhatsApp", "c1", false, "social", isManualFolder = true))
            repo.upsertApp(AppEntryEntity("com.single.app", "Single", "c2", false, "solo_uno"))
            repo.upsertFrozenApp(
                FrozenAppEntity(
                    packageName = "com.frozen.social",
                    label = "Frozen Social",
                    componentName = "c3",
                    folderId = "social",
                    isManualFolder = true,
                    isCurrentlyFrozen = true
                )
            )

            val migrated = repo.migrateV2ToDesktopGridIfNeeded(cols = 4, rows = 6)
            assertTrue(migrated)

            val desktopItems = repo.getDesktopItemsOnce()
            // Carpeta "social" (2 apps: 1 visible + 1 congelada) queda como carpeta; "solo_uno" (1 app) se disuelve a app suelta
            val socialFolderTile = desktopItems.firstOrNull {
                it.itemType == com.example.data.db.DesktopItemEntity.TYPE_FOLDER && it.folderId == "social"
            }
            val singleAppTile = desktopItems.firstOrNull {
                it.itemType == com.example.data.db.DesktopItemEntity.TYPE_APP && it.packageName == "com.single.app"
            }
            assertNotNull(socialFolderTile)
            assertNotNull(singleAppTile)

            // No debe quedar la carpeta de 1 solo icono
            assertFalse(repo.getFoldersOnce().any { it.id == "solo_uno" })

            // Segunda llamada no sobrescribe posiciones manuales existentes
            repo.moveDesktopItem(singleAppTile!!.id, targetPage = 1, targetCol = 2, targetRow = 3)
            assertFalse(repo.migrateV2ToDesktopGridIfNeeded(cols = 4, rows = 6))
            val moved = db.frostDao().getDesktopItemById(singleAppTile.id)
            assertEquals(1, moved?.page)
            assertEquals(2, moved?.column)
            assertEquals(3, moved?.row)
        } finally {
            db.close()
        }
    }

    @Test
    fun `desktop grid supports gaps, merge app+app, app+folder, folder+folder, and 1-app dissolve invariant`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LauncherRepository(db.frostDao())
            repo.upsertApps(
                listOf(
                    AppEntryEntity("com.a", "App A", "c/a", false, ""),
                    AppEntryEntity("com.b", "App B", "c/b", false, ""),
                    AppEntryEntity("com.d", "App D", "c/d", false, "")
                )
            )
            repo.upsertFrozenApp(
                FrozenAppEntity("com.frozen.c", "Frozen C", "c/c", folderId = "", isCurrentlyFrozen = true)
            )

            // Colocar en celdas dispersas con huecos libres
            val itemA = repo.placeAppOnDesktop("com.a", cols = 4, rows = 6, targetCell = Triple(0, 0, 0))
            val itemB = repo.placeAppOnDesktop("com.b", cols = 4, rows = 6, targetCell = Triple(0, 3, 5))
            val itemC = repo.placeAppOnDesktop("com.frozen.c", cols = 4, rows = 6, targetCell = Triple(1, 2, 2))
            val itemD = repo.placeAppOnDesktop("com.d", cols = 4, rows = 6, targetCell = Triple(1, 3, 4))

            // Redimensionar a 3x4 -> reubica elementos fuera de rango sin perder ninguno
            repo.relocateOutOfBoundsDesktopItems(cols = 3, rows = 4)
            val afterShrink = repo.getDesktopItemsOnce()
            assertEquals(4, afterShrink.size)
            assertTrue(afterShrink.all { it.column in 0 until 3 && it.row in 0 until 4 })

            val refreshedB = db.frostDao().getDesktopItemById(itemB.id)!!
            // 1. App A sobre App B -> crea carpeta nueva en celda de B
            val folder1 = repo.mergeAppsIntoNewFolder("com.a", refreshedB, "Social")
            assertEquals(folder1.id, repo.getApp("com.a")?.folderId)
            assertEquals(folder1.id, repo.getApp("com.b")?.folderId)
            val folder1Desktop = db.frostDao().getDesktopItemByFolderId(folder1.id)
            assertNotNull(folder1Desktop)
            assertEquals(refreshedB.page, folder1Desktop!!.page)
            assertEquals(refreshedB.column, folder1Desktop.column)
            assertEquals(refreshedB.row, folder1Desktop.row)

            // 2. Meter app congelada C dentro de folder1
            repo.dropAppOntoFolder("com.frozen.c", folder1.id)
            assertEquals(folder1.id, repo.getApp("com.frozen.c")?.folderId)
            assertNull(db.frostDao().getDesktopItemById(itemC.id))

            // 3. Crear otra carpeta y fusionar folder2 -> folder1
            val folder2 = repo.mergeAppsIntoNewFolder("com.d", itemD.copy(packageName = "com.d"), "Temporal")
            assertNotNull(folder2)
            repo.dropAppOntoFolder("com.d", folder1.id)
            assertTrue(repo.getUnifiedAppsOnce().count { it.folderId == folder1.id } >= 3)

            // 4. Extraer apps hasta dejar solo 1 -> invariante disuelve folder1 en su celda de escritorio
            repo.extractAppFromFolderToDesktop("com.d", folder1.id, targetPage = 0, targetCol = 1, targetRow = 1)
            repo.extractAppFromFolderToDesktop("com.a", folder1.id, targetPage = 0, targetCol = 2, targetRow = 1)
            repo.extractAppFromFolderToDesktop("com.b", folder1.id, targetPage = 0, targetCol = 1, targetRow = 2)

            // Solo queda "com.frozen.c": la carpeta folder1 debe disolverse a app tile en la celda de folder1
            assertFalse(repo.getFoldersOnce().any { it.id == folder1.id })
            assertEquals("", repo.getApp("com.frozen.c")?.folderId)
            val dissolvedTile = db.frostDao().getDesktopItemByPackage("com.frozen.c")
            assertNotNull(dissolvedTile)
            assertEquals(folder1Desktop.page, dissolvedTile!!.page)
            assertEquals(folder1Desktop.column, dissolvedTile.column)
            assertEquals(folder1Desktop.row, dissolvedTile.row)

            // 5. Desinstalación real borra del escritorio
            repo.handlePackageUninstalled("com.frozen.c")
            assertNull(repo.getApp("com.frozen.c"))
            assertNull(db.frostDao().getDesktopItemByPackage("com.frozen.c"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `desktop renders 100+ items across pages, attaches only visible page, and survives 20 folder open-close cycles`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as FrostLauncherApp
        val repo = app.launcherRepository
        val dao = app.database.frostDao()

        app.appPackageMonitor.syncAllApps(triggerIconPreload = false)
        dao.clearDesktopItems()
        dao.clearAllFolders()

        // Carpeta con app visible + app congelada en página 0 celda (0,0)
        val folderId = "folder_stress"
        repo.upsertFolder(FolderEntity(folderId, "Carpeta Mixta", sortOrder = 1, isCustom = true))
        val appsToSeed = ArrayList<AppEntryEntity>(106)
        val desktopToSeed = ArrayList<com.example.data.db.DesktopItemEntity>(105)

        appsToSeed.add(AppEntryEntity("com.stress.f1", "Carpeta App 1", "c/f1", false, folderId, isManualFolder = true))
        appsToSeed.add(AppEntryEntity("com.stress.f2", "Carpeta App 2", "c/f2", false, folderId, isManualFolder = true))
        repo.upsertFrozenApp(
            FrozenAppEntity(
                packageName = "com.stress.frozen",
                label = "Congelada En Carpeta",
                componentName = "c/frz",
                folderId = folderId,
                isManualFolder = true,
                isCurrentlyFrozen = true
            )
        )
        desktopToSeed.add(
            com.example.data.db.DesktopItemEntity(
                id = com.example.data.db.DesktopItemEntity.folderId(folderId),
                itemType = com.example.data.db.DesktopItemEntity.TYPE_FOLDER,
                folderId = folderId,
                page = 0,
                column = 0,
                row = 0
            )
        )

        // 104 apps individuales repartidas en páginas 0..4 (4x6 = 24 celdas/página)
        for (i in 1..104) {
            val pkg = "com.stress.app$i"
            appsToSeed.add(AppEntryEntity(pkg, "Stress $i", "$pkg/.Main", false, ""))
            val page = i / 24
            val inPage = i % 24
            val row = inPage / 4
            val col = inPage % 4
            desktopToSeed.add(
                com.example.data.db.DesktopItemEntity(
                    id = com.example.data.db.DesktopItemEntity.appId(pkg),
                    itemType = com.example.data.db.DesktopItemEntity.TYPE_APP,
                    packageName = pkg,
                    page = page,
                    column = col,
                    row = row
                )
            )
        }
        repo.upsertApps(appsToSeed)
        dao.upsertDesktopItems(desktopToSeed)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val pager = activity.findViewById<com.example.ui.home.DesktopPagerView>(R.id.desktopPager)

            repeat(15) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                if (pager.pageCount >= 5 && (pager.currentVisiblePageView()?.childCount ?: 0) > 0) return@repeat
                Thread.sleep(25)
            }

            pager.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1500, android.view.View.MeasureSpec.EXACTLY)
            )
            pager.layout(0, 0, 1080, 1500)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals(5, pager.pageCount)
            assertEquals(1, pager.attachedPageCount())

            // Cambiar a página 3 -> solo la página visible queda adjunta tras asentarse
            pager.snapToPage(3, smooth = false)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(3, pager.currentPage)
            assertEquals(1, pager.attachedPageCount())

            // Volver a página 0 y abrir/cerrar carpeta 20 veces seguidas (incluye app congelada)
            pager.snapToPage(0, smooth = false)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val folderOverlay = activity.findViewById<android.view.View>(R.id.folderOverlay)
            val closeFolderBtn = activity.findViewById<android.view.View>(R.id.btnCloseOpenFolder)
            val folderTitle = activity.findViewById<android.widget.EditText>(R.id.etOpenFolderName)
            val rvOpenFolderApps = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvOpenFolderApps)

            repeat(20) { cycle ->
                val tile = pager.currentVisiblePageView()?.tileViewAtCell(0, 0)
                assertNotNull("Cycle $cycle folder tile missing", tile)
                tile!!.performClick()
                shadowOf(android.os.Looper.getMainLooper()).idle()

                assertEquals("Cycle $cycle overlay should open", android.view.View.VISIBLE, folderOverlay.visibility)
                assertEquals("Carpeta Mixta", folderTitle.text.toString())
                if (cycle == 0) {
                    assertEquals(3, rvOpenFolderApps.adapter?.itemCount)
                }

                closeFolderBtn.performClick()
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertEquals("Cycle $cycle overlay should hide", android.view.View.GONE, folderOverlay.visibility)
            }

            // Probar setFolderMembership para ocultar/añadir con invariantes
            repo.setFolderMembership(folderId, setOf("com.stress.f1", "com.stress.frozen", "com.stress.app1"))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull(dao.getDesktopItemByPackage("com.stress.app1"))
            assertEquals(folderId, repo.getApp("com.stress.app1")?.folderId)
            assertEquals(folderId, repo.getApp("com.stress.frozen")?.folderId)
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `MIGRATION_3_4 preserves v3a data and initializes v3b folder and desktop span columns`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_3_4_test.db"
        context.deleteDatabase(dbName)

        val callback = object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS app_entries (
                        packageName TEXT NOT NULL PRIMARY KEY,
                        label TEXT NOT NULL,
                        componentName TEXT NOT NULL,
                        isSystemApp INTEGER NOT NULL,
                        folderId TEXT NOT NULL,
                        isManualFolder INTEGER NOT NULL,
                        position INTEGER NOT NULL,
                        category INTEGER NOT NULL,
                        isSuspended INTEGER NOT NULL,
                        inSuspendList INTEGER NOT NULL,
                        freezeModeOverride INTEGER NOT NULL,
                        suspendModeOverride INTEGER NOT NULL,
                        customDelaySeconds INTEGER NOT NULL,
                        keepAliveException INTEGER NOT NULL,
                        lastUsedTimestamp INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS frozen_apps (
                        packageName TEXT NOT NULL PRIMARY KEY,
                        label TEXT NOT NULL,
                        componentName TEXT NOT NULL,
                        iconPng BLOB,
                        folderId TEXT NOT NULL,
                        isManualFolder INTEGER NOT NULL,
                        position INTEGER NOT NULL,
                        category INTEGER NOT NULL,
                        freezeMode INTEGER NOT NULL,
                        reFreezeRule INTEGER NOT NULL,
                        customDelaySeconds INTEGER NOT NULL,
                        keepAliveException INTEGER NOT NULL,
                        isSystemApp INTEGER NOT NULL,
                        isCurrentlyFrozen INTEGER NOT NULL,
                        frozenAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS folders (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        sortOrder INTEGER NOT NULL,
                        isCustom INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS classifier_overrides (
                        packageName TEXT NOT NULL PRIMARY KEY,
                        folderId TEXT NOT NULL,
                        folderName TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pending_suspends (
                        packageName TEXT NOT NULL PRIMARY KEY,
                        triggerAtMillis INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS desktop_items (
                        id TEXT NOT NULL PRIMARY KEY,
                        itemType TEXT NOT NULL,
                        packageName TEXT,
                        folderId TEXT,
                        page INTEGER NOT NULL,
                        column INTEGER NOT NULL,
                        row INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO folders VALUES ('f1', 'Utilidades', 1, 1)")
                db.execSQL("INSERT INTO app_entries VALUES ('com.v3a.app', 'Calc', 'com.v3a.app/.Main', 0, 'f1', 1, 0, -1, 0, 0, -1, -1, 120, 0, 500)")
                db.execSQL("INSERT INTO frozen_apps VALUES ('com.v3a.frozen', 'Banco', 'com.v3a.frozen/.Main', NULL, 'f1', 1, 1, -1, 0, -1, 120, 0, 0, 1, 900)")
                db.execSQL("INSERT INTO desktop_items VALUES ('folder:f1', 'folder', NULL, 'f1', 0, 1, 2)")
            }

            override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }

        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(callback)
                .build()
        )
        helper.writableDatabase.close()

        val roomDb = Room.databaseBuilder(context, FrostDatabase::class.java, dbName)
            .addMigrations(FrostDatabase.MIGRATION_3_4, FrostDatabase.MIGRATION_4_5, FrostDatabase.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = roomDb.frostDao()
            val folder = dao.getFoldersOnce().first { it.id == "f1" }
            assertEquals("Utilidades", folder.name)
            assertEquals(0, folder.windowWidthDp)
            assertEquals(0, folder.windowHeightDp)
            assertEquals(FolderEntity.PRESET_MEDIUM, folder.sizePreset)
            assertEquals(FolderEntity.SORT_MANUAL, folder.sortMode)
            assertEquals(0, folder.minimizedSpanX)
            assertEquals(0, folder.minimizedSpanY)
            assertEquals(0f, folder.titleScaleOverride, 0.001f)

            val app = dao.getApp("com.v3a.app")!!
            assertEquals(0, app.launchCount)
            val frozen = dao.getFrozenApp("com.v3a.frozen")!!
            assertEquals(0, frozen.launchCount)

            val desktopItem = dao.getDesktopItemByFolderId("f1")!!
            assertEquals(1, desktopItem.spanX)
            assertEquals(1, desktopItem.spanY)
            assertEquals(1, desktopItem.column)
            assertEquals(2, desktopItem.row)
            assertEquals(0, desktopItem.zOrder)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `multi-cell folder collision detection, relocation, and FolderPreviewDrawable rendering work for 1x1 2x1 and 2x2`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val iconCache = AppIconCache(context)
        try {
            val dao = db.frostDao()
            val repo = LauncherRepository(dao)

            val apps = (1..9).map { idx ->
                AppEntryEntity("com.multi.a$idx", "App $idx", "c/.A$idx", false, "f_multi", isManualFolder = true, position = idx)
            } + listOf(
                AppEntryEntity("com.neighbor.right", "Right", "c/.R", false, ""),
                AppEntryEntity("com.neighbor.below", "Below", "c/.B", false, ""),
                AppEntryEntity("com.neighbor.diag", "Diag", "c/.D", false, "")
            )
            repo.upsertApps(apps)
            repo.upsertFolder(FolderEntity("f_multi", "Multicelda", isCustom = true))
            dao.upsertDesktopItems(
                listOf(
                    com.example.data.db.DesktopItemEntity("folder:f_multi", com.example.data.db.DesktopItemEntity.TYPE_FOLDER, null, "f_multi", 0, 0, 0, 1, 1),
                    com.example.data.db.DesktopItemEntity("app:com.neighbor.right", com.example.data.db.DesktopItemEntity.TYPE_APP, "com.neighbor.right", null, 0, 1, 0, 1, 1),
                    com.example.data.db.DesktopItemEntity("app:com.neighbor.below", com.example.data.db.DesktopItemEntity.TYPE_APP, "com.neighbor.below", null, 0, 0, 1, 1, 1),
                    com.example.data.db.DesktopItemEntity("app:com.neighbor.diag", com.example.data.db.DesktopItemEntity.TYPE_APP, "com.neighbor.diag", null, 0, 1, 1, 1, 1)
                )
            )

            // Expandir carpeta (0,0) a 2x2 -> las 3 apps vecinas deben reubicarse sin colisiones ni pérdidas
            repo.setFolderMinimizedSpan("f_multi", 2, 2, 1, 1, cols = 4, rows = 6)

            val allItems = dao.getDesktopItemsOnce()
            assertEquals(4, allItems.size)
            val folderItem = allItems.first { it.folderId == "f_multi" }
            assertEquals(2, folderItem.spanX)
            assertEquals(2, folderItem.spanY)

            // Verificar cero solapamientos en las celdas
            val occupied = HashSet<String>()
            for (item in allItems) {
                for (dx in 0 until item.spanX) {
                    for (dy in 0 until item.spanY) {
                        val key = "${item.page}:${item.column + dx}:${item.row + dy}"
                        assertTrue("Duplicate cell occupancy at $key", occupied.add(key))
                    }
                }
            }

            // Verificar renderizado de FolderPreviewDrawable y DesktopGridPageView para 1x1, 2x1 y 2x2
            val theme = com.example.theme.ResolvedFrostTheme()
            listOf(1 to 1, 2 to 1, 2 to 2).forEach { (sx, sy) ->
                val bmp = Bitmap.createBitmap(sx * 160, sy * 160, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                val drawable = com.example.ui.home.FolderPreviewDrawable(
                    apps = apps.take(9),
                    iconCache = iconCache,
                    theme = theme,
                    density = 2.0f,
                    spanX = sx,
                    spanY = sy
                )
                drawable.setBounds(0, 0, bmp.width, bmp.height)
                drawable.draw(canvas)
                bmp.recycle()
            }

            val pageView = com.example.ui.home.DesktopGridPageView(context)
            pageView.setGridDimensions(4, 6)
            val tileView = com.example.ui.home.DesktopTileView(context)
            val folderTile = com.example.ui.home.DesktopTileModel.FolderTile(
                item = folderItem,
                folder = dao.getFoldersOnce().first { it.id == "f_multi" },
                apps = apps.take(9)
            )
            tileView.bind(folderTile, iconCache, theme, rowsCount = 6, globalFolderTitleScale = 1.2f)
            pageView.addView(tileView, com.example.ui.home.DesktopGridPageView.LayoutParams(0, 0, 2, 2))
            pageView.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1200, android.view.View.MeasureSpec.EXACTLY)
            )
            pageView.layout(0, 0, 800, 1200)
            assertEquals(400, tileView.width)
            assertEquals(400, tileView.height)
            assertTrue(pageView.tileViewAtCell(1, 1) === tileView)
            assertTrue(pageView.tileViewAtCell(0, 1) === tileView)
        } finally {
            db.close()
        }
    }

    @Test
    fun `folder sort modes Manual, Alphabetical, and Most Used persist and include frozen apps`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.frostDao()
            val repo = LauncherRepository(dao)
            val folderId = "f_sort"
            repo.upsertFolder(FolderEntity(folderId, "Orden", isCustom = true))
            repo.upsertApps(
                listOf(
                    AppEntryEntity("com.sort.z", "Zeta", "c/.Z", false, folderId, isManualFolder = true, position = 0),
                    AppEntryEntity("com.sort.a", "Alfa", "c/.A", false, folderId, isManualFolder = true, position = 1)
                )
            )
            repo.upsertFrozenApp(
                FrozenAppEntity("com.sort.m", "Medio Congelada", "c/.M", null, folderId, isManualFolder = true, position = 2, isCurrentlyFrozen = true)
            )

            // 1. Reordenamiento Manual persistido
            repo.reorderAppsInFolder(folderId, listOf("com.sort.m", "com.sort.a", "com.sort.z"))
            val manualOrder = repo.getUnifiedAppsOnce()
                .filter { it.folderId == folderId }
                .sortedBy { it.position }
                .map { it.packageName }
            assertEquals(listOf("com.sort.m", "com.sort.a", "com.sort.z"), manualOrder)

            // 2. Más usados incrementa launchCount tanto en visible como congelada
            repo.markAppUsed("com.sort.z")
            repo.markAppUsed("com.sort.z")
            repo.markAppUsed("com.sort.m")
            val byMostUsed = repo.getUnifiedAppsOnce()
                .filter { it.folderId == folderId }
                .sortedWith(compareByDescending<AppEntryEntity> { it.launchCount }.thenBy { it.label.lowercase() })
                .map { it.packageName }
            assertEquals(listOf("com.sort.z", "com.sort.m", "com.sort.a"), byMostUsed)

            // 3. Guardar sortMode por carpeta
            repo.updateFolderSortMode(folderId, FolderEntity.SORT_ALPHABETICAL)
            assertEquals(FolderEntity.SORT_ALPHABETICAL, dao.getFoldersOnce().first { it.id == folderId }.sortMode)
        } finally {
            db.close()
        }
    }

    @Test
    fun `ThemeJsonCodec parses v3b optional folder fields and keeps backwards compatibility with v2 themes`() {
        val v3bJson = """
            {
              "schemaVersion": 1,
              "name": "Frost Cristal v3b",
              "version": "1.1.0",
              "mode": "dark",
              "colors": {
                "accent": "#38BDF8",
                "surface": "#0F172A",
                "text": "#F8FAFC",
                "scrim": "wallpaper",
                "folderBorder": "#6638BDF8"
              },
              "transparency": { "folders": 0.30 },
              "shapes": {
                "folderCornerRadiusDp": 22,
                "floatingFolderCornerRadiusDp": 30,
                "folderBorderWidthDp": 2.0
              },
              "animations": {
                "profile": "full",
                "folderOpenStyle": "spring",
                "folderOpenDurationMs": 240
              }
            }
        """.trimIndent()
        val parsed = com.example.theme.ThemeJsonCodec.parse(v3bJson)
        assertTrue(parsed.isSuccess)
        val spec = parsed.getOrThrow().spec
        assertEquals(1, spec.schemaVersion)
        assertTrue(spec.colors.folderBorder is com.example.theme.ThemeColorSource.Fixed)
        assertEquals(30f, spec.shapes.floatingFolderCornerRadiusDp!!, 0.01f)
        assertEquals(2.0f, spec.shapes.folderBorderWidthDp, 0.01f)
        assertEquals("spring", spec.animations.folderOpenStyle)
        assertEquals(240, spec.animations.folderOpenDurationMs)

        // Tema v2 antiguo sin campos v3b debe seguir validando sin errores
        val legacyV2Json = """
            {
              "schemaVersion": 1,
              "name": "Tema v2 Clásico",
              "version": "1.0.0",
              "mode": "light",
              "colors": { "accent": "#0B6E8C", "surface": "wallpaper", "text": "wallpaper", "scrim": "wallpaper" },
              "transparency": { "dock": 0.15, "drawer": 0.25, "settings": 0.12, "folders": 0.2 },
              "shapes": { "folderCornerRadiusDp": 26 }
            }
        """.trimIndent()
        val parsedLegacy = com.example.theme.ThemeJsonCodec.parse(legacyV2Json)
        assertTrue(parsedLegacy.isSuccess)
        val legacySpec = parsedLegacy.getOrThrow().spec
        assertNull(legacySpec.colors.folderBorder)
        assertNull(legacySpec.shapes.floatingFolderCornerRadiusDp)
        assertEquals(1.2f, legacySpec.shapes.folderBorderWidthDp, 0.01f)
        assertEquals("expand", legacySpec.animations.folderOpenStyle)
    }

    @Test
    fun `floating folder supports presets, corner drag resize, 50-app list, global settings, and 30 cycles across all profiles`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as FrostLauncherApp
        val repo = app.launcherRepository
        val dao = app.database.frostDao()

        app.appPackageMonitor.syncAllApps(triggerIconPreload = false)
        dao.clearDesktopItems()
        dao.clearAllFolders()
        app.preferencesRepository.setDefaultFolderSpan(1, 1)
        app.preferencesRepository.setFolderTitleTextScale(1.0f)
        app.preferencesRepository.setPerformanceProfile(com.example.data.prefs.PerformanceProfile.BALANCED)

        val folderId = "folder_50_apps"
        repo.upsertFolder(FolderEntity(folderId, "Mega Carpeta", sortOrder = 1, isCustom = true))
        val fiftyApps = (1..50).map { i ->
            AppEntryEntity("com.mega.app$i", "App $i", "com.mega.app$i/.Main", false, folderId, isManualFolder = true, position = i - 1)
        }
        repo.upsertApps(fiftyApps)
        dao.upsertDesktopItem(
            com.example.data.db.DesktopItemEntity(
                id = com.example.data.db.DesktopItemEntity.folderId(folderId),
                itemType = com.example.data.db.DesktopItemEntity.TYPE_FOLDER,
                folderId = folderId,
                page = 0,
                column = 0,
                row = 0,
                spanX = 1,
                spanY = 1
            )
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val pager = activity.findViewById<com.example.ui.home.DesktopPagerView>(R.id.desktopPager)

            repeat(15) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                if ((pager.currentVisiblePageView()?.childCount ?: 0) > 0) return@repeat
                Thread.sleep(25)
            }
            pager.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY)
            )
            pager.layout(0, 0, 1080, 1920)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val folderOverlay = activity.findViewById<android.view.View>(R.id.folderOverlay)
            val folderCard = activity.findViewById<android.view.View>(R.id.folderOverlayCard)
            val btnSmall = activity.findViewById<android.view.View>(R.id.btnFolderPresetSmall)
            val btnLarge = activity.findViewById<android.view.View>(R.id.btnFolderPresetLarge)
            val resizeHandle = activity.findViewById<android.view.View>(R.id.btnFolderResizeHandle)
            val rvOpenFolderApps = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvOpenFolderApps)

            // 30 ciclos consecutivos de abrir/cerrar alternando Ligero, Equilibrado y Completo + Back/toque exterior
            val profiles = listOf(
                com.example.data.prefs.PerformanceProfile.LIGHT,
                com.example.data.prefs.PerformanceProfile.BALANCED,
                com.example.data.prefs.PerformanceProfile.FULL
            )
            repeat(30) { cycle ->
                app.preferencesRepository.setPerformanceProfile(profiles[cycle % profiles.size])
                shadowOf(android.os.Looper.getMainLooper()).idle()

                val tile = pager.currentVisiblePageView()?.tileViewAtCell(0, 0)
                assertNotNull("Tile missing on cycle $cycle", tile)
                tile!!.performClick()
                repeat(40) {
                    shadowOf(android.os.Looper.getMainLooper()).idle()
                    if (rvOpenFolderApps.adapter?.itemCount == 50) return@repeat
                    Thread.sleep(10)
                }
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertEquals(android.view.View.VISIBLE, folderOverlay.visibility)
                assertEquals(50, rvOpenFolderApps.adapter?.itemCount)

                if (cycle % 2 == 0) {
                    folderOverlay.performClick() // tocar fuera
                } else {
                    activity.onBackPressedDispatcher.onBackPressed() // atrás / gesto volver
                }
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertEquals("Cycle $cycle should close folder cleanly", android.view.View.GONE, folderOverlay.visibility)
            }

            // Volver a abrir, probar presets Pequeño -> Grande y arrastre de asa en esquina con scroll de 50 apps
            pager.currentVisiblePageView()!!.tileViewAtCell(0, 0)!!.performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            btnSmall.performClick()
            repeat(40) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                if (dao.getFoldersOnce().first { it.id == folderId }.sizePreset == FolderEntity.PRESET_SMALL) return@repeat
                Thread.sleep(15)
            }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val smallWidth = folderCard.layoutParams.width
            btnLarge.performClick()
            repeat(40) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                if (dao.getFoldersOnce().first { it.id == folderId }.sizePreset == FolderEntity.PRESET_LARGE &&
                    folderCard.layoutParams.width > smallWidth
                ) {
                    return@repeat
                }
                Thread.sleep(15)
            }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val largeWidth = folderCard.layoutParams.width
            assertTrue("Large preset ($largeWidth) should be wider than Small ($smallWidth)", largeWidth > smallWidth)

            // Simular arrastre rápido del asa de esquina (redimensionamiento personalizado persistido)
            val down = android.view.MotionEvent.obtain(100L, 100L, android.view.MotionEvent.ACTION_DOWN, 500f, 500f, 0)
            val move = android.view.MotionEvent.obtain(100L, 120L, android.view.MotionEvent.ACTION_MOVE, 430f, 440f, 0)
            val up = android.view.MotionEvent.obtain(100L, 140L, android.view.MotionEvent.ACTION_UP, 430f, 440f, 0)
            resizeHandle.dispatchTouchEvent(down)
            resizeHandle.dispatchTouchEvent(move)
            resizeHandle.dispatchTouchEvent(up)
            down.recycle()
            move.recycle()
            up.recycle()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(60)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val savedFolder = dao.getFoldersOnce().first { it.id == folderId }
            assertEquals(FolderEntity.PRESET_CUSTOM, savedFolder.sizePreset)
            assertTrue(savedFolder.windowWidthDp >= com.example.ui.home.FolderOverlayController.MIN_WIDTH_DP)
            assertTrue(savedFolder.windowHeightDp >= com.example.ui.home.FolderOverlayController.MIN_HEIGHT_DP)

            // Medir y comprobar scroll interno con 50 apps
            rvOpenFolderApps.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(largeWidth, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY)
            )
            rvOpenFolderApps.layout(0, 0, largeWidth, 600)
            assertTrue(rvOpenFolderApps.canScrollVertically(1))
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            // Restaurar preferencias limpias
            app.preferencesRepository.setPerformanceProfile(com.example.data.prefs.PerformanceProfile.BALANCED)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `MIGRATION_4_5 preserves existing desktop items and adds widgetType and widgetConfigJson columns`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_4_5_test.db"
        context.deleteDatabase(dbName)
        val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `desktop_items` (
                                `id` TEXT NOT NULL PRIMARY KEY,
                                `itemType` TEXT NOT NULL,
                                `packageName` TEXT,
                                `folderId` TEXT,
                                `page` INTEGER NOT NULL,
                                `column` INTEGER NOT NULL,
                                `row` INTEGER NOT NULL,
                                `spanX` INTEGER NOT NULL,
                                `spanY` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "INSERT INTO desktop_items (id, itemType, packageName, folderId, page, column, row, spanX, spanY) VALUES ('app:com.example.app', 'app', 'com.example.app', NULL, 0, 1, 2, 1, 1)"
                        )
                    }

                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )
        val db = openHelper.writableDatabase
        try {
            com.example.data.db.FrostDatabase.MIGRATION_4_5.migrate(db)
            db.execSQL(
                "INSERT INTO desktop_items (id, itemType, packageName, folderId, page, column, row, spanX, spanY, widgetType, widgetConfigJson) VALUES ('widget:test1', 'widget', NULL, NULL, 0, 0, 0, 4, 2, 'clock', '{\"phrase\":\"Hola\"}')"
            )
            db.query("SELECT id, widgetType, widgetConfigJson FROM desktop_items ORDER BY id").use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("app:com.example.app", cursor.getString(0))
                assertNull(cursor.getString(1))
                assertTrue(cursor.moveToNext())
                assertEquals("widget:test1", cursor.getString(0))
                assertEquals("clock", cursor.getString(1))
                assertEquals("{\"phrase\":\"Hola\"}", cursor.getString(2))
            }
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `MarkdownSpannableParser renders all requested syntax cleanly and handles large notes quickly`() {
        val sample = """
            # Título Principal
            Texto con **negrita** y *cursiva* y `código_en_línea`.
            - Primer punto
            - Segundo punto
            > Cita destacada
        """.trimIndent()

        val spanned = com.example.ui.util.MarkdownSpannableParser.parse(
            markdown = sample,
            textColor = android.graphics.Color.WHITE,
            secondaryTextColor = android.graphics.Color.LTGRAY,
            accentColor = android.graphics.Color.CYAN,
            density = 2f
        )
        val rendered = spanned.toString()
        assertTrue(rendered.contains("Título Principal"))
        assertTrue(rendered.contains("negrita"))
        assertTrue(rendered.contains("cursiva"))
        assertTrue(rendered.contains("• Primer punto"))
        assertTrue(rendered.contains("Cita destacada"))
        assertTrue(rendered.contains("código_en_línea"))
        assertFalse(rendered.contains("# Título"))
        assertFalse(rendered.contains("**negrita**"))

        val styleSpans = spanned.getSpans(0, spanned.length, android.text.style.StyleSpan::class.java)
        assertTrue(styleSpans.any { it.style == android.graphics.Typeface.BOLD })
        assertTrue(styleSpans.any { it.style == android.graphics.Typeface.ITALIC })
        val monoSpans = spanned.getSpans(0, spanned.length, android.text.style.TypefaceSpan::class.java)
        assertTrue(monoSpans.any { it.family == "monospace" })
        val sizeSpans = spanned.getSpans(0, spanned.length, android.text.style.RelativeSizeSpan::class.java)
        assertTrue(sizeSpans.isNotEmpty())

        // Estrés con nota larga (~24.000 caracteres) sin backtracking
        val longMarkdown = buildString {
            repeat(600) { idx ->
                append("- Elemento **$idx** con *estilo* y `codigo_$idx` > nota\n")
            }
        }
        val t0 = System.nanoTime()
        val longSpanned = com.example.ui.util.MarkdownSpannableParser.parse(
            markdown = longMarkdown,
            textColor = android.graphics.Color.BLACK,
            secondaryTextColor = android.graphics.Color.DKGRAY,
            accentColor = android.graphics.Color.BLUE,
            density = 2f
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue(longSpanned.isNotEmpty())
        assertTrue("Markdown parser took too long (${elapsedMs}ms)", elapsedMs < 1500L)
    }

    @Test
    fun `SystemTelemetryProvider normalizes battery mA, parses PSS, and accumulates daily freed RAM only with Root or Shizuku`() = runBlocking {
        assertEquals(420, com.example.monitor.SystemTelemetryProvider.normalizeCurrentNowToMa(420_000L))
        assertEquals(-850, com.example.monitor.SystemTelemetryProvider.normalizeCurrentNowToMa(-850_000L))
        assertEquals(380, com.example.monitor.SystemTelemetryProvider.normalizeCurrentNowToMa(380L))
        assertNull(com.example.monitor.SystemTelemetryProvider.normalizeCurrentNowToMa(0L))
        assertNull(com.example.monitor.SystemTelemetryProvider.normalizeCurrentNowToMa(Int.MIN_VALUE.toLong()))
        assertNull(com.example.monitor.SystemTelemetryProvider.normalizeCurrentNowToMa(Long.MIN_VALUE))

        val batteryNoMa = com.example.monitor.BatteryTelemetry(percent = 77, isCharging = false, currentMa = null)
        assertEquals("—", batteryNoMa.formatCurrentMa())

        val smapsSample = """
            55c0a00000-55c0a02000 r--p 00000000 00:00 0 [anon]
            Rss:               64120 kB
            Pss:               48256 kB
            Shared_Clean:      18200 kB
        """.trimIndent()
        assertEquals(48_256L, com.example.monitor.SystemTelemetryProvider.parseSmapsRollupPssKb(smapsSample))
        assertEquals(
            124_500L,
            com.example.monitor.SystemTelemetryProvider.parseDumpsysMeminfoTotalPssKb(
                "  TOTAL PSS:   124500            TOTAL RSS:   210000"
            )
        )

        // Sin Root ni Shizuku -> muestra "—" y no fabrica métricas
        val unprivileged = com.example.monitor.SystemTelemetrySnapshot(
            freedRamTodayKb = 50_000L,
            hasPrivilegedExecutor = false
        )
        assertEquals("—", unprivileged.formatFreedRamToday())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as FrostLauncherApp
        val prefsRepo = app.preferencesRepository
        prefsRepo.resetDailyFreedRamIfNewDay("2020-01-01")
        prefsRepo.addDailyFreedRamKb(10_240L, "2020-01-01")
        assertEquals(10_240L, prefsRepo.getSnapshot().dailyFreedRamKb)
        // Cambio de día reinicia el acumulado a 0 antes de sumar nuevo delta
        prefsRepo.addDailyFreedRamKb(2_048L, com.example.monitor.SystemTelemetryProvider.todayDateKey())
        assertEquals(2_048L, prefsRepo.getSnapshot().dailyFreedRamKb)

        // Simular congelado con RootExecutor de prueba leyendo PSS ANTES de force-stop
        val prevOverride = app.executorManager.overrideExecutorForTest
        try {
            val db = app.database
            val pkg = "com.test.pss.target"
            db.frostDao().upsertApp(
                AppEntryEntity(pkg, "Target PSS", "$pkg/.Main", false, "otros")
            )
            app.executorManager.overrideExecutorForTest = object : com.example.exec.CommandExecutor {
                override val id: String = "root"
                override val displayName: String = "Root Mock"
                override suspend fun isAvailable(): Boolean = true
                override suspend fun readPackagePssKb(packageName: String): Long? = 12_288L
                override suspend fun suspendApp(
                    packageName: String,
                    method: com.example.data.prefs.SuspendCommandMethod
                ): com.example.exec.CommandResult = com.example.exec.CommandResult.Success(transport = "mock")

                override suspend fun unsuspendApp(
                    packageName: String,
                    method: com.example.data.prefs.SuspendCommandMethod
                ): com.example.exec.CommandResult = com.example.exec.CommandResult.Success(transport = "mock")
            }

            val beforeKb = prefsRepo.getSnapshot().dailyFreedRamKb
            val res = app.suspensionManager.suspendAppNow(pkg)
            assertTrue(res is com.example.exec.CommandResult.Success)
            val afterKb = prefsRepo.getSnapshot().dailyFreedRamKb
            assertEquals(beforeKb + 12_288L, afterKb)

            val snap = com.example.monitor.SystemTelemetrySnapshot(
                freedRamTodayKb = afterKb,
                hasPrivilegedExecutor = true
            )
            assertTrue(snap.formatFreedRamToday().contains("MB"))
        } finally {
            app.executorManager.overrideExecutorForTest = prevOverride
        }
    }

    @Test
    fun `SharedWidgetTicker runs only when started, desktop visible, and screen ON`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var ticks = 0
        val ticker = com.example.monitor.SharedWidgetTicker(context) { ticks++ }

        ticker.onStart()
        assertFalse(ticker.isRunning)

        ticker.setDesktopVisible(true)
        assertTrue(ticker.isRunning)
        val initialTicks = ticks
        assertTrue(initialTicks >= 1)

        // Apagar pantalla detiene el bucle inmediatamente
        ticker.setScreenInteractiveForTest(false)
        assertFalse(ticker.isRunning)

        // Encender pantalla con capa abierta NO reactiva el temporizador
        ticker.setDesktopVisible(false)
        ticker.setScreenInteractiveForTest(true)
        assertFalse(ticker.isRunning)

        // Volver al escritorio reactiva, y onStop cancela todo
        ticker.setDesktopVisible(true)
        assertTrue(ticker.isRunning)
        ticker.onStop()
        assertFalse(ticker.isRunning)
    }

    @Test
    fun `ThemeJsonCodec parses v3c Glass fields cleanly and preserves legacy compatibility`() {
        val v3cJson = """
            {
              "schemaVersion": 1,
              "name": "Frost Glass Pro",
              "version": "1.2.0",
              "mode": "dark",
              "widgets": { "style": "glass" },
              "colors": {
                "accent": "#38BDF8",
                "surface": "#0F172A",
                "text": "#F8FAFC",
                "scrim": "wallpaper",
                "glassBorder": "#88FFFFFF"
              },
              "transparency": {
                "dock": 0.25,
                "drawer": 0.30,
                "settings": 0.20,
                "folders": 0.22,
                "widgets": 0.28
              },
              "shapes": {
                "widgetCornerRadiusDp": 28,
                "glassBorderWidthDp": 1.6,
                "glassGlow": 0.75,
                "glassShadowAlpha": 0.35
              }
            }
        """.trimIndent()
        val parsed = com.example.theme.ThemeJsonCodec.parse(v3cJson)
        assertTrue(parsed.isSuccess)
        val spec = parsed.getOrThrow().spec
        assertEquals("glass", spec.widgets.style)
        assertTrue(spec.colors.glassBorder is com.example.theme.ThemeColorSource.Fixed)
        assertEquals(0.28f, spec.transparency.widgets!!, 0.01f)
        assertEquals(28f, spec.shapes.widgetCornerRadiusDp!!, 0.01f)
        assertEquals(1.6f, spec.shapes.glassBorderWidthDp, 0.01f)
        assertEquals(0.75f, spec.shapes.glassGlow, 0.01f)
        assertEquals(0.35f, spec.shapes.glassShadowAlpha, 0.01f)

        val encoded = com.example.theme.ThemeJsonCodec.toJson(spec)
        val reparsed = com.example.theme.ThemeJsonCodec.parse(encoded).getOrThrow().spec
        assertEquals("glass", reparsed.widgets.style)
        assertEquals(28f, reparsed.shapes.widgetCornerRadiusDp!!, 0.01f)
    }

    @Test
    fun `stress test adding and removing 20 widgets, resizing corner bounds, and editing long Markdown notes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as FrostLauncherApp
        val repo = app.launcherRepository
        val dao = app.database.frostDao()

        app.appPackageMonitor.syncAllApps(triggerIconPreload = false)
        dao.clearDesktopItems()

        // 1. Añadir 20 widgets de los 3 tipos y verificar colocación multi-página sin solapamientos
        val widgetTypes = listOf(
            com.example.ui.home.DesktopWidgetType.CLOCK,
            com.example.ui.home.DesktopWidgetType.NOTES,
            com.example.ui.home.DesktopWidgetType.PERFORMANCE
        )
        val addedIds = ArrayList<String>(20)
        repeat(20) { idx ->
            val type = widgetTypes[idx % widgetTypes.size]
            val item = repo.addDesktopWidget(
                widgetType = type,
                preferredPage = 0,
                cols = 4,
                rows = 6
            )
            addedIds.add(item.id)
        }
        val storedWidgets = dao.getDesktopItemsOnce().filter {
            it.itemType == com.example.data.db.DesktopItemEntity.TYPE_WIDGET
        }
        assertEquals(20, storedWidgets.size)

        // Comprobar cero solapamientos entre los 20 widgets en la cuadrícula
        val occupiedCells = HashSet<Triple<Int, Int, Int>>()
        for (w in storedWidgets) {
            for (r in w.row until (w.row + w.spanY)) {
                for (c in w.column until (w.column + w.spanX)) {
                    assertTrue(
                        "Cell ($c,$r) on page ${w.page} overlapped",
                        occupiedCells.add(Triple(w.page, c, r))
                    )
                }
            }
        }

        // 2. Arrancar MainActivity y verificar widgets + Glass + redimensionado rápido + editor Markdown largo
        val firstNoteId = storedWidgets.first {
            it.widgetType == com.example.ui.home.DesktopWidgetType.NOTES.key
        }.id
        val firstPerfId = storedWidgets.first {
            it.widgetType == com.example.ui.home.DesktopWidgetType.PERFORMANCE.key
        }.id

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val pager = activity.findViewById<com.example.ui.home.DesktopPagerView>(R.id.desktopPager)
            repeat(15) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                if ((pager.currentVisiblePageView()?.childCount ?: 0) > 0) return@repeat
                Thread.sleep(25)
            }
            pager.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY)
            )
            pager.layout(0, 0, 1080, 1920)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            // Verificar estilo cristal aplicado en widgets y sin RenderEffect por elemento
            val pageView = pager.currentVisiblePageView()!!
            val noteWidgetItem = dao.getDesktopItemById(firstNoteId)!!
            pager.snapToPage(noteWidgetItem.page, smooth = false)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val noteWidgetView = pager.currentVisiblePageView()?.findWidgetViewById(firstNoteId)
            assertNotNull(noteWidgetView)
            val glassCard = noteWidgetView!!.findViewById<android.view.View>(R.id.widgetGlassCard)
            assertTrue(glassCard.background is com.example.ui.util.GlassCardDrawable)

            // Abrir editor a pantalla completa tocando el widget Notas, editar nota larga y guardar
            noteWidgetView.performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val editorRoot = activity.findViewById<android.view.View>(R.id.noteEditorOverlay)
            assertEquals(android.view.View.VISIBLE, editorRoot.visibility)

            val etNote = activity.findViewById<android.widget.EditText>(R.id.etNoteMarkdown)
            val longBody = buildString {
                append("# Nota de prueba extensa\n")
                repeat(250) { i ->
                    append("- Línea **$i** *cursiva* > cita `tag_$i`\n")
                }
            }
            etNote.setText(longBody)
            activity.findViewById<android.view.View>(R.id.btnNoteEditorPreviewToggle).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.svNotePreview).visibility)

            activity.findViewById<android.view.View>(R.id.btnNoteEditorSave).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(60)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(android.view.View.GONE, editorRoot.visibility)

            val savedNoteJson = dao.getDesktopItemById(firstNoteId)!!.widgetConfigJson
            val parsedCfg = com.example.ui.home.DesktopWidgetConfig.parse(
                com.example.ui.home.DesktopWidgetType.NOTES,
                savedNoteJson
            )
            assertTrue(parsedCfg.notesMarkdown.contains("Nota de prueba extensa"))
            assertTrue(parsedCfg.notesMarkdown.contains("tag_249"))

            // Redimensionado rápido repetido en repositorio (límites clamped + reubicación sin perder widgets)
            val perfTarget = dao.getDesktopItemById(firstPerfId)!!
            pager.snapToPage(perfTarget.page, smooth = false)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            repo.resizeDesktopWidget(firstPerfId, 4, 3, cols = 4, rows = 6)
            repo.resizeDesktopWidget(firstPerfId, 1, 1, cols = 4, rows = 6) // clamped a min 2x2
            val resizedPerf = dao.getDesktopItemById(firstPerfId)!!
            assertEquals(2, resizedPerf.spanX)
            assertEquals(2, resizedPerf.spanY)

            // Borrar los 20 widgets y comprobar escritorio vacío sin errores
            for (id in addedIds) {
                dao.deleteDesktopItemById(id)
            }
            assertEquals(0, dao.getDesktopItemsOnce().count {
                it.itemType == com.example.data.db.DesktopItemEntity.TYPE_WIDGET
            })
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }
}

