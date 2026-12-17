package com.example

import android.app.KeyguardManager
import android.content.Context
import android.os.Debug
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FolderEntity
import com.example.data.db.FrostDatabase
import com.example.data.db.LauncherRepository
import com.example.data.prefs.FrostPreferences
import com.example.data.prefs.LabelHideScope
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.UnlockTimeoutOption
import com.example.monitor.FramePerformanceMonitor
import com.example.monitor.SystemTelemetrySnapshot
import com.example.privacy.PrivacyAuthenticator
import com.example.privacy.PrivacyManager
import com.example.smart.SmartDesktopManager
import com.example.smart.SmartDesktopSnapshot
import com.example.theme.ResolvedFrostTheme
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopTileView
import com.example.ui.home.DesktopWidgetConfig
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DesktopWidgetView
import com.example.ui.home.FolderPreviewDrawable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PrivacyAndPolishV4cTest {

    @Test
    fun `home header date fits single line, executor badge is glass chip, and privacy mode button exists`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        val homeDate = activity.findViewById<TextClock>(R.id.homeDate)
        val badge = activity.findViewById<TextView>(R.id.tvExecutorBadge)
        val privacyBtn = activity.findViewById<View>(R.id.btnHomePrivacyMode)

        assertNotNull(homeDate)
        assertEquals(1, homeDate.maxLines)

        assertNotNull(badge)
        assertNotNull(badge.background)
        assertTrue(badge.isClickable)

        assertNotNull(privacyBtn)
        assertTrue(privacyBtn.isClickable)

        controller.pause().stop().destroy()
    }

    @Test
    fun `smart widget uses compact height when sparse, fixed left-aligned slots, labels below icons, and privacy mask`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val theme = ResolvedFrostTheme()

        val appsByPkg = (1..2).associate { idx ->
            val pkg = "com.polish.app$idx"
            pkg to AppEntryEntity(
                packageName = pkg,
                label = "App $idx",
                componentName = "$pkg/.Main",
                isSystemApp = false,
                folderId = "",
                isSuspended = false
            )
        }

        val widgetView = DesktopWidgetView(themedContext)
        val tile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = "widget:recent_v4c",
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 0,
                spanX = 4,
                spanY = 2,
                widgetType = DesktopWidgetType.RECENT_APPS.key,
                widgetConfigJson = DesktopWidgetConfig.encodeSmartWidgetConfig(4, 7)
            ),
            widgetType = DesktopWidgetType.RECENT_APPS,
            config = DesktopWidgetConfig(smartAppCount = 4)
        )
        val snap = SmartDesktopSnapshot(
            enabled = true,
            hasComputed = true,
            recentPackages = listOf("com.polish.app1", "com.polish.app2")
        )

        // 1. Normal mode with 2 apps -> compact height, 4 fixed left-aligned slots (2 visible + 2 invisible), labels shown
        widgetView.bind(
            tile = tile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            iconCache = null,
            appsByPkg = appsByPkg,
            smartSnapshot = snap,
            hideAppLabels = false,
            quickPrivacyMode = false
        )
        assertTrue(widgetView.isCompactHeightActive())
        val row1 = widgetView.findViewById<LinearLayout>(R.id.widgetSmartRow1)
        val row2 = widgetView.findViewById<LinearLayout>(R.id.widgetSmartRow2)
        assertEquals(View.GONE, row2.visibility)
        assertEquals(4, row1.childCount)
        assertEquals(View.VISIBLE, row1.getChildAt(0).visibility)
        assertEquals(View.VISIBLE, row1.getChildAt(1).visibility)
        assertEquals(View.INVISIBLE, row1.getChildAt(2).visibility)
        assertEquals(View.INVISIBLE, row1.getChildAt(3).visibility)

        val firstLabel = row1.getChildAt(0).findViewById<TextView>(R.id.tvAppLabel)
        assertNotNull(firstLabel)
        assertEquals(View.VISIBLE, firstLabel.visibility)
        assertEquals("App 1", firstLabel.text.toString())

        // 2. Hide app labels -> labels hidden cleanly
        widgetView.bind(
            tile = tile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            iconCache = null,
            appsByPkg = appsByPkg,
            smartSnapshot = snap,
            hideAppLabels = true,
            quickPrivacyMode = false
        )
        val hiddenLabel = row1.getChildAt(0).findViewById<TextView>(R.id.tvAppLabel)
        assertEquals(View.GONE, hiddenLabel.visibility)

        // 3. Quick Privacy Mode -> masks smart widget completely
        widgetView.bind(
            tile = tile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            iconCache = null,
            appsByPkg = appsByPkg,
            smartSnapshot = snap,
            hideAppLabels = false,
            quickPrivacyMode = true
        )
        val emptyMsg = widgetView.findViewById<TextView>(R.id.widgetSmartEmptyMessage)
        assertEquals(View.VISIBLE, emptyMsg.visibility)
        assertEquals(context.getString(R.string.widget_smart_privacy_masked), emptyMsg.text.toString())
        assertTrue(widgetView.displayedSmartOrBarPackages().isEmpty())
    }

    @Test
    fun `notes widget masks markdown content in quick privacy mode`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val theme = ResolvedFrostTheme()

        val notesView = DesktopWidgetView(themedContext)
        val tile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = "widget:notes_v4c",
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 0,
                spanX = 4,
                spanY = 2,
                widgetType = DesktopWidgetType.NOTES.key,
                widgetConfigJson = DesktopWidgetConfig.encodeNotesMarkdown("# Claves\nPIN secreto 9988")
            ),
            widgetType = DesktopWidgetType.NOTES,
            config = DesktopWidgetConfig(notesMarkdown = "# Claves\nPIN secreto 9988")
        )

        notesView.bind(
            tile = tile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            quickPrivacyMode = false
        )
        val body = notesView.findViewById<TextView>(R.id.widgetNotesBody)
        assertTrue(body.text.toString().contains("9988"))

        notesView.bind(
            tile = tile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            quickPrivacyMode = true
        )
        assertEquals(context.getString(R.string.widget_notes_privacy_masked), body.text.toString())
        assertFalse(body.text.toString().contains("9988"))
    }

    @Test
    fun `hide labels scope and quick privacy override behave accurately across desktop, drawer, and folders`() {
        val defaultPrefs = FrostPreferences()
        assertFalse(defaultPrefs.shouldHideLabels(LabelHideScope.DESKTOP))
        assertFalse(defaultPrefs.shouldHideLabels(LabelHideScope.DRAWER))
        assertFalse(defaultPrefs.shouldHideLabels(LabelHideScope.FOLDERS))

        val desktopOnly = FrostPreferences(
            hideAppLabelsEnabled = true,
            hideLabelsDesktop = true,
            hideLabelsDrawer = false,
            hideLabelsFolders = false
        )
        assertTrue(desktopOnly.shouldHideLabels(LabelHideScope.DESKTOP))
        assertFalse(desktopOnly.shouldHideLabels(LabelHideScope.DRAWER))
        assertFalse(desktopOnly.shouldHideLabels(LabelHideScope.FOLDERS))

        val quickPrivacyOverrides = FrostPreferences(
            hideAppLabelsEnabled = false,
            hideLabelsDesktop = false,
            hideLabelsDrawer = false,
            hideLabelsFolders = false,
            quickPrivacyMode = true
        )
        assertTrue(quickPrivacyOverrides.shouldHideLabels(LabelHideScope.DESKTOP))
        assertTrue(quickPrivacyOverrides.shouldHideLabels(LabelHideScope.DRAWER))
        assertTrue(quickPrivacyOverrides.shouldHideLabels(LabelHideScope.FOLDERS))
    }

    @Test
    fun `locked folder tile renders padlock drawable, hides frozen badge, and respects hideLabel`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val iconCache = AppIconCache(context)
        val theme = ResolvedFrostTheme()

        val frozenApp = AppEntryEntity(
            packageName = "com.bank.app",
            label = "Banco",
            componentName = "com.bank.app/.Main",
            isSystemApp = false,
            folderId = "folder_bank",
            isSuspended = true
        )
        val lockedFolder = FolderEntity(
            id = "folder_bank",
            name = "Finanzas",
            isLocked = true
        )
        val tile = DesktopTileModel.FolderTile(
            item = DesktopItemEntity(
                id = "folder:folder_bank",
                itemType = DesktopItemEntity.TYPE_FOLDER,
                folderId = "folder_bank",
                page = 0,
                column = 0,
                row = 0
            ),
            folder = lockedFolder,
            apps = listOf(frozenApp)
        )

        val tileView = DesktopTileView(themedContext)
        tileView.bind(
            tile = tile,
            iconCache = iconCache,
            theme = theme,
            rowsCount = 6,
            hideLabel = true
        )

        val iconView = tileView.findViewById<ImageView>(R.id.ivAppIcon)
        val preview = iconView.drawable as? FolderPreviewDrawable
        assertNotNull(preview)
        assertTrue(preview!!.isLocked)
        assertTrue(tileView.contentDescription.toString().contains("bloqueada"))

        // Verify label TextView is hidden when hideLabel = true
        var foundHiddenLabel = false
        for (i in 0 until tileView.childCount) {
            val child = tileView.getChildAt(i)
            if (child is TextView && child.visibility == View.GONE) {
                foundHiddenLabel = true
            }
        }
        assertTrue(foundHiddenLabel)
    }

    @Test
    fun `privacy manager enforces 30s and 2m timeouts and relocks immediately on screen off`() = runBlocking {
        val clock = AtomicLong(10_000L)
        val manager = PrivacyManager(clockElapsedMs = { clock.get() })

        assertFalse(manager.isPrivateSpaceUnlocked())
        assertFalse(manager.isFolderUnlocked("f1"))

        // 30 s timeout
        manager.markPrivateSpaceUnlocked(UnlockTimeoutOption.THIRTY_SECONDS)
        assertTrue(manager.isPrivateSpaceUnlocked())
        clock.addAndGet(29_999L)
        assertTrue(manager.isPrivateSpaceUnlocked())
        clock.addAndGet(1L)
        assertFalse(manager.isPrivateSpaceUnlocked())

        // 2 min timeout on folder
        manager.markFolderUnlocked("f1", UnlockTimeoutOption.TWO_MINUTES)
        assertTrue(manager.isFolderUnlocked("f1"))
        clock.addAndGet(119_999L)
        assertTrue(manager.isFolderUnlocked("f1"))
        clock.addAndGet(1L)
        assertFalse(manager.isFolderUnlocked("f1"))

        // Until screen off stays unlocked indefinitely until screen-off event
        manager.markPrivateSpaceUnlocked(UnlockTimeoutOption.UNTIL_SCREEN_OFF)
        manager.markFolderUnlocked("f2", UnlockTimeoutOption.UNTIL_SCREEN_OFF)
        clock.addAndGet(10L * 60L * 60L * 1000L) // +10 hours
        assertTrue(manager.isPrivateSpaceUnlocked())
        assertTrue(manager.isFolderUnlocked("f2"))

        var receivedEvent: PrivacyManager.LockEvent? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            receivedEvent = manager.lockEvents.first()
        }
        manager.onScreenOff()
        job.join()

        assertEquals(PrivacyManager.LockEvent.ScreenOffRelock, receivedEvent)
        assertFalse(manager.isPrivateSpaceUnlocked())
        assertFalse(manager.isFolderUnlocked("f2"))
    }

    @Test
    fun `privacy authenticator detects missing vs configured screen lock`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val shadowKm = Shadows.shadowOf(km)

        shadowKm.setIsDeviceSecure(false)
        assertFalse(PrivacyAuthenticator.isDeviceLockConfigured(context))

        shadowKm.setIsDeviceSecure(true)
        assertTrue(PrivacyAuthenticator.isDeviceLockConfigured(context))
    }

    @Test
    fun `hiding an app purges smart launch history, excludes it from widgets, and blocks new recording`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = LauncherRepository(db.frostDao())
        val prefsRepo = PreferencesRepository(context)
        prefsRepo.setSmartDesktopEnabled(true)

        val now = AtomicLong(1_781_700_000_000L)
        val manager = SmartDesktopManager(
            repository = repo,
            prefsRepo = prefsRepo,
            ioDispatcher = Dispatchers.Unconfined,
            clock = { now.get() }
        )

        try {
            repo.upsertApps(
                listOf(
                    AppEntryEntity("com.bank.secret", "Banco Secreto", "com.bank.secret/.Main", false, "", isSuspended = true),
                    AppEntryEntity("com.public.chat", "Chat Público", "com.public.chat/.Main", false, "")
                )
            )

            manager.recordAppLaunch("com.bank.secret")
            manager.recordAppLaunch("com.public.chat")
            manager.flushPendingWrites()
            manager.refreshIfNeeded(hasVisibleSmartWidget = true, force = true)

            assertTrue(manager.snapshot.value.recentPackages.contains("com.bank.secret"))
            assertEquals(2, repo.countLaunchEventsOnce())

            // Hide secret app -> adds to hidden_apps & purges its history immediately
            manager.purgeHiddenPackage("com.bank.secret")
            assertTrue("com.bank.secret" in repo.getHiddenPackagesOnce())
            assertEquals(1, repo.countLaunchEventsOnce())
            assertFalse(manager.snapshot.value.recentPackages.contains("com.bank.secret"))
            assertTrue(manager.snapshot.value.recentPackages.contains("com.public.chat"))

            // Launching hidden app must NOT be recorded in history
            now.addAndGet(5_000L)
            manager.recordAppLaunch("com.bank.secret")
            manager.flushPendingWrites()
            assertEquals(1, repo.countLaunchEventsOnce())
            assertFalse(manager.snapshot.value.recentPackages.contains("com.bank.secret"))

            // Frozen state of hidden app is preserved in Room
            val hiddenEntry = repo.getApp("com.bank.secret")
            assertNotNull(hiddenEntry)
            assertTrue(hiddenEntry!!.isSuspended)

            // Unhide app -> removed from hidden_apps and new launches record again
            manager.onPackageUnhidden("com.bank.secret")
            assertFalse("com.bank.secret" in repo.getHiddenPackagesOnce())
            now.addAndGet(5_000L)
            manager.recordAppLaunch("com.bank.secret")
            manager.flushPendingWrites()
            assertEquals(2, repo.countLaunchEventsOnce())
        } finally {
            db.close()
        }
    }

    @Test
    fun `room migration 8 to 9 preserves folders with isLocked default false and creates hidden_apps`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "frost_v4c_migration_test.db"
        context.deleteDatabase(dbName)

        val baselinePssKb = Debug.getPss()
        val baselineFrames = FramePerformanceMonitor.snapshot()

        // Create raw Room v8 schema
        val callback = object : SupportSQLiteOpenHelper.Callback(8) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS app_entries (packageName TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, componentName TEXT NOT NULL, isSystemApp INTEGER NOT NULL, folderId TEXT NOT NULL, isManualFolder INTEGER NOT NULL, position INTEGER NOT NULL, category INTEGER NOT NULL, inSuspendList INTEGER NOT NULL, freezeModeOverride INTEGER NOT NULL, suspendModeOverride INTEGER NOT NULL, customDelaySeconds INTEGER NOT NULL, keepAliveException INTEGER NOT NULL, isSuspended INTEGER NOT NULL, lastUsedTimestamp INTEGER NOT NULL, launchCount INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS frozen_apps (packageName TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, componentName TEXT NOT NULL, iconPng BLOB, folderId TEXT NOT NULL, isManualFolder INTEGER NOT NULL, position INTEGER NOT NULL, category INTEGER NOT NULL, freezeMode INTEGER NOT NULL, reFreezeRule INTEGER NOT NULL, customDelaySeconds INTEGER NOT NULL, keepAliveException INTEGER NOT NULL, isSystemApp INTEGER NOT NULL, isCurrentlyFrozen INTEGER NOT NULL, frozenAt INTEGER NOT NULL, launchCount INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS folders (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, sortOrder INTEGER NOT NULL, isCustom INTEGER NOT NULL, windowWidthDp INTEGER NOT NULL DEFAULT 0, windowHeightDp INTEGER NOT NULL DEFAULT 0, sizePreset INTEGER NOT NULL DEFAULT 1, sortMode INTEGER NOT NULL DEFAULT 0, minimizedSpanX INTEGER NOT NULL DEFAULT 0, minimizedSpanY INTEGER NOT NULL DEFAULT 0, titleScaleOverride REAL NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS classifier_overrides (packageName TEXT NOT NULL PRIMARY KEY, folderId TEXT NOT NULL, folderName TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS pending_suspends (packageName TEXT NOT NULL PRIMARY KEY, triggerAtMillis INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS desktop_items (id TEXT NOT NULL PRIMARY KEY, itemType TEXT NOT NULL, packageName TEXT, folderId TEXT, page INTEGER NOT NULL, column INTEGER NOT NULL, row INTEGER NOT NULL, spanX INTEGER NOT NULL DEFAULT 1, spanY INTEGER NOT NULL DEFAULT 1, widgetType TEXT, widgetConfigJson TEXT, zOrder INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS freed_ram_daily (dateKey TEXT NOT NULL PRIMARY KEY, freedKb INTEGER NOT NULL DEFAULT 0, updatedAtMs INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS disabled_boot_receivers (componentFlattened TEXT NOT NULL PRIMARY KEY, packageName TEXT NOT NULL, receiverClass TEXT NOT NULL, appLabel TEXT NOT NULL, disabledAtMs INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS app_launch_events (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, packageName TEXT NOT NULL, timestampMs INTEGER NOT NULL, hourOfDay INTEGER NOT NULL, isWeekend INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_app_launch_events_timestampMs ON app_launch_events (timestampMs)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_app_launch_events_packageName ON app_launch_events (packageName)")
                db.execSQL("CREATE TABLE IF NOT EXISTS smart_desktop_excluded (packageName TEXT NOT NULL PRIMARY KEY, addedAtMs INTEGER NOT NULL)")

                db.execSQL("INSERT INTO folders (id, name, sortOrder, isCustom) VALUES ('f_v8', 'Social', 0, 1)")
                db.execSQL("INSERT INTO app_launch_events (packageName, timestampMs, hourOfDay, isWeekend) VALUES ('com.secret.v8', 1781700000000, 10, 0)")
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
            val folders = roomDb.frostDao().getFoldersOnce()
            assertEquals(1, folders.size)
            assertEquals("Social", folders.first().name)
            assertFalse(folders.first().isLocked)

            repo.setFolderLocked("f_v8", true)
            assertTrue(roomDb.frostDao().getFoldersOnce().first().isLocked)

            assertEquals(1, repo.countLaunchEventsOnce())
            repo.hideApp("com.secret.v8")
            assertEquals(setOf("com.secret.v8"), repo.getHiddenPackagesOnce())
            assertEquals(0, repo.countLaunchEventsOnce())

            val afterPssKb = Debug.getPss()
            val afterFrames = FramePerformanceMonitor.snapshot()
            assertTrue(afterPssKb >= 0L && baselinePssKb >= 0L)
            assertEquals(baselineFrames.slowFrames, afterFrames.slowFrames)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `private space widget config encodes, parses, clamps spans, and persists in repository`() = runBlocking {
        val encoded = DesktopWidgetConfig.encodePrivateSpaceConfig("  Bóveda personal  ", showCount = false)
        val parsed = DesktopWidgetConfig.parse(DesktopWidgetType.PRIVATE_SPACE, encoded)
        assertEquals("Bóveda personal", parsed.privateSpaceLabel)
        assertFalse(parsed.privateSpaceShowCount)
        assertEquals(DesktopWidgetType.PRIVATE_SPACE, DesktopWidgetType.fromKey("private_space"))
        assertEquals(1 to 1, DesktopWidgetType.PRIVATE_SPACE.clampSpan(0, 0, 4, 6))
        assertEquals(4 to 2, DesktopWidgetType.PRIVATE_SPACE.clampSpan(6, 5, 4, 6))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LauncherRepository(db.frostDao())
            val added = repo.addDesktopWidget(
                widgetType = DesktopWidgetType.PRIVATE_SPACE,
                preferredPage = 0,
                cols = 4,
                rows = 6,
                overrideSpanX = 2,
                overrideSpanY = 1
            )
            assertEquals(DesktopWidgetType.PRIVATE_SPACE.key, added.widgetType)
            assertEquals(2, added.spanX)
            assertEquals(1, added.spanY)

            repo.resizeDesktopWidget(added.id, newSpanX = 1, newSpanY = 1, cols = 4, rows = 6)
            val resized = db.frostDao().getDesktopItemById(added.id)
            assertNotNull(resized)
            assertEquals(1, resized!!.spanX)
            assertEquals(1, resized.spanY)
        } finally {
            db.close()
        }
    }

    @Test
    fun `private space widget adapts across 1x1, 2x1, 2x2 and respects quick privacy mode and label hiding`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val theme = ResolvedFrostTheme()
        val widgetView = DesktopWidgetView(themedContext)

        // 1) 2x1 horizontal drawer with custom label and hidden count
        val drawerTile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = "widget:private_drawer",
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 0,
                spanX = 2,
                spanY = 1,
                widgetType = DesktopWidgetType.PRIVATE_SPACE.key,
                widgetConfigJson = DesktopWidgetConfig.encodePrivateSpaceConfig("Cajón privado", true)
            ),
            widgetType = DesktopWidgetType.PRIVATE_SPACE,
            config = DesktopWidgetConfig(privateSpaceLabel = "Cajón privado", privateSpaceShowCount = true)
        )
        widgetView.bind(
            tile = drawerTile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            privateHiddenCount = 3
        )
        assertEquals(View.GONE, widgetView.findViewById<View>(R.id.widgetPrivateCompactContainer).visibility)
        assertEquals(View.VISIBLE, widgetView.findViewById<View>(R.id.widgetPrivateDrawerContainer).visibility)
        assertEquals(View.GONE, widgetView.findViewById<View>(R.id.widgetPrivateVaultContainer).visibility)
        assertEquals("Cajón privado", widgetView.findViewById<TextView>(R.id.widgetPrivateTitle).text.toString())
        assertEquals("3 apps ocultas", widgetView.findViewById<TextView>(R.id.widgetPrivateSubtitle).text.toString())

        // Live update of hidden count
        widgetView.updatePrivateSpaceCount(1)
        assertEquals("1 app oculta", widgetView.findViewById<TextView>(R.id.widgetPrivateSubtitle).text.toString())

        // Quick privacy mode masks count
        widgetView.bind(
            tile = drawerTile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            quickPrivacyMode = true,
            privateHiddenCount = 5
        )
        assertEquals(
            context.getString(R.string.widget_private_subtitle_privacy_masked),
            widgetView.findViewById<TextView>(R.id.widgetPrivateSubtitle).text.toString()
        )

        // 2) 1x1 compact shortcut respects hideAppLabels
        val shortcutTile = drawerTile.copy(
            item = drawerTile.item.copy(spanX = 1, spanY = 1),
            config = DesktopWidgetConfig(privateSpaceLabel = "", privateSpaceShowCount = true)
        )
        widgetView.bind(
            tile = shortcutTile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            hideAppLabels = false
        )
        assertEquals(View.VISIBLE, widgetView.findViewById<View>(R.id.widgetPrivateCompactContainer).visibility)
        assertEquals(View.VISIBLE, widgetView.findViewById<TextView>(R.id.widgetPrivateCompactLabel).visibility)
        assertEquals(
            context.getString(R.string.privacy_private_space_title),
            widgetView.findViewById<TextView>(R.id.widgetPrivateCompactLabel).text.toString()
        )

        widgetView.bind(
            tile = shortcutTile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            hideAppLabels = true
        )
        assertEquals(View.GONE, widgetView.findViewById<TextView>(R.id.widgetPrivateCompactLabel).visibility)

        // 3) 2x2 tall vault panel
        val vaultTile = drawerTile.copy(item = drawerTile.item.copy(spanX = 2, spanY = 2))
        widgetView.bind(
            tile = vaultTile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            privateHiddenCount = 4
        )
        assertEquals(View.VISIBLE, widgetView.findViewById<View>(R.id.widgetPrivateVaultContainer).visibility)
        assertEquals("4 ocultas", widgetView.findViewById<TextView>(R.id.widgetPrivateVaultChip).text.toString())
        assertEquals("Cajón privado", widgetView.findViewById<TextView>(R.id.widgetPrivateVaultTitle).text.toString())
    }
}
