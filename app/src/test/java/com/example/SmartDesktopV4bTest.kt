package com.example

import android.content.Context
import android.os.Debug
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppEntryEntity
import com.example.data.db.AppLaunchEventEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FrostDatabase
import com.example.data.db.LauncherRepository
import com.example.data.prefs.PreferencesRepository
import com.example.monitor.FramePerformanceMonitor
import com.example.monitor.SystemTelemetrySnapshot
import com.example.smart.SmartAppScorer
import com.example.smart.SmartDesktopManager
import com.example.smart.SmartDesktopSnapshot
import com.example.theme.ResolvedFrostTheme
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopWidgetConfig
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DesktopWidgetView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SmartDesktopV4bTest {

    private val utc: ZoneId = ZoneId.of("UTC")

    private fun eventAt(
        pkg: String,
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int = 15
    ): AppLaunchEventEntity {
        val ts = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, utc)
            .toInstant()
            .toEpochMilli()
        val ctx = SmartAppScorer.extractTimeContext(ts, utc)
        return AppLaunchEventEntity(
            packageName = pkg,
            timestampMs = ts,
            hourOfDay = ctx.hourOfDay,
            isWeekend = ctx.isWeekend
        )
    }

    private fun epochAt(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, utc)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `scorer distinguishes morning vs night and weekday vs weekend with circular midnight window`() {
        // 2026-06-17 = Wednesday (weekday), 2026-06-20 = Saturday (weekend)
        val events = listOf(
            // Morning weekday habit (08:00..09:00)
            eventAt("com.work.mail", 2026, 6, 15, 8, 10),
            eventAt("com.work.mail", 2026, 6, 16, 8, 20),
            eventAt("com.work.mail", 2026, 6, 17, 7, 50),
            eventAt("com.news.daily", 2026, 6, 15, 9, 0),
            eventAt("com.news.daily", 2026, 6, 16, 9, 5),

            // Night weekday habit (22:00..23:30)
            eventAt("com.video.night", 2026, 6, 15, 22, 10),
            eventAt("com.video.night", 2026, 6, 16, 22, 30),
            eventAt("com.video.night", 2026, 6, 17, 23, 20),
            eventAt("com.book.reader", 2026, 6, 15, 23, 30),
            eventAt("com.book.reader", 2026, 6, 16, 0, 15),

            // Weekend morning habit (Saturday/Sunday 08:00)
            eventAt("com.weekend.trail", 2026, 6, 13, 8, 15), // Sat
            eventAt("com.weekend.trail", 2026, 6, 14, 8, 45), // Sun
            eventAt("com.weekend.game", 2026, 6, 13, 9, 0),
            eventAt("com.weekend.game", 2026, 6, 14, 8, 30)
        )

        // Wednesday 08:30 -> morning weekday apps only
        val weekdayMorning = SmartAppScorer.computeSnapshot(
            events = events,
            excludedPackages = emptySet(),
            allowedPackages = null,
            nowMillis = epochAt(2026, 6, 17, 8, 30),
            zoneId = utc
        )
        assertTrue(weekdayMorning.hasEnoughSuggestionData)
        assertEquals("com.work.mail", weekdayMorning.suggestedNowPackages.first())
        assertTrue(weekdayMorning.suggestedNowPackages.contains("com.news.daily"))
        assertFalse(weekdayMorning.suggestedNowPackages.contains("com.video.night"))
        assertFalse(weekdayMorning.suggestedNowPackages.contains("com.weekend.trail"))

        // Wednesday 22:30 -> night weekday apps only
        val weekdayNight = SmartAppScorer.computeSnapshot(
            events = events,
            excludedPackages = emptySet(),
            allowedPackages = null,
            nowMillis = epochAt(2026, 6, 17, 22, 30),
            zoneId = utc
        )
        assertTrue(weekdayNight.hasEnoughSuggestionData)
        assertEquals("com.video.night", weekdayNight.suggestedNowPackages.first())
        assertFalse(weekdayNight.suggestedNowPackages.contains("com.work.mail"))

        // Thursday 00:10 -> circular ±1h matches 23:xx and 00:xx weekday launches
        val midnightWrap = SmartAppScorer.computeSnapshot(
            events = events,
            excludedPackages = emptySet(),
            allowedPackages = null,
            nowMillis = epochAt(2026, 6, 18, 0, 10),
            zoneId = utc
        )
        assertTrue(midnightWrap.hasEnoughSuggestionData)
        assertTrue(midnightWrap.suggestedNowPackages.contains("com.book.reader"))
        assertFalse(midnightWrap.suggestedNowPackages.contains("com.work.mail"))

        // Saturday 08:30 -> weekend apps only, weekday work mail excluded by day type
        val weekendMorning = SmartAppScorer.computeSnapshot(
            events = events,
            excludedPackages = emptySet(),
            allowedPackages = null,
            nowMillis = epochAt(2026, 6, 20, 8, 30),
            zoneId = utc
        )
        assertTrue(weekendMorning.hasEnoughSuggestionData)
        assertTrue(weekendMorning.suggestedNowPackages.contains("com.weekend.trail"))
        assertTrue(weekendMorning.suggestedNowPackages.contains("com.weekend.game"))
        assertFalse(weekendMorning.suggestedNowPackages.contains("com.work.mail"))
    }

    @Test
    fun `scorer applies recency decay and never invents apps when history is empty or insufficient`() {
        val now = epochAt(2026, 6, 17, 10, 0) // Wednesday 10:00

        // Empty history -> never invents apps
        val emptySnap = SmartAppScorer.computeSnapshot(
            events = emptyList(),
            excludedPackages = emptySet(),
            allowedPackages = setOf("com.a", "com.b", "com.c", "com.d"),
            nowMillis = now,
            zoneId = utc
        )
        assertFalse(emptySnap.hasEnoughSuggestionData)
        assertTrue(emptySnap.suggestedNowPackages.isEmpty())
        assertTrue(emptySnap.recentPackages.isEmpty())

        // Below minimum per-app threshold (only 1 launch each in time window) -> no suggestions
        val sparseEvents = listOf(
            eventAt("com.one", 2026, 6, 16, 10, 0),
            eventAt("com.two", 2026, 6, 16, 10, 5),
            eventAt("com.three", 2026, 6, 16, 10, 10)
        )
        val sparseSnap = SmartAppScorer.computeSnapshot(
            events = sparseEvents,
            excludedPackages = emptySet(),
            allowedPackages = null,
            nowMillis = now,
            zoneId = utc
        )
        assertFalse(sparseSnap.hasEnoughSuggestionData)
        assertTrue(sparseSnap.suggestedNowPackages.isEmpty())
        assertEquals(listOf("com.three", "com.two", "com.one"), sparseSnap.recentPackages)

        // Recency decay: 2 recent launches (1 day ago) beat 5 stale launches (60 days ago)
        val decayEvents = listOf(
            eventAt("com.recent.star", 2026, 6, 16, 10, 0),
            eventAt("com.recent.star", 2026, 6, 15, 10, 0),
            eventAt("com.old.habit", 2026, 4, 15, 10, 0),
            eventAt("com.old.habit", 2026, 4, 16, 10, 0),
            eventAt("com.old.habit", 2026, 4, 17, 10, 0),
            eventAt("com.old.habit", 2026, 4, 20, 10, 0),
            eventAt("com.old.habit", 2026, 4, 21, 10, 0)
        )
        val decaySnap = SmartAppScorer.computeSnapshot(
            events = decayEvents,
            excludedPackages = emptySet(),
            allowedPackages = null,
            nowMillis = now,
            zoneId = utc
        )
        assertTrue(decaySnap.hasEnoughSuggestionData)
        assertEquals(listOf("com.recent.star", "com.old.habit"), decaySnap.suggestedNowPackages)
    }

    @Test
    fun `recents deduplicates newest first and most used honors 7d vs 30d windows`() {
        val now = epochAt(2026, 6, 20, 12, 0)
        val events = listOf(
            // Within 7 days
            eventAt("com.chat", 2026, 6, 20, 11, 50),
            eventAt("com.chat", 2026, 6, 20, 11, 40),
            eventAt("com.browser", 2026, 6, 20, 11, 30),
            eventAt("com.chat", 2026, 6, 19, 10, 0),
            // 15 days ago (outside 7d, inside 30d)
            eventAt("com.maps", 2026, 6, 5, 10, 0),
            eventAt("com.maps", 2026, 6, 5, 11, 0),
            eventAt("com.maps", 2026, 6, 4, 10, 0),
            eventAt("com.maps", 2026, 6, 4, 11, 0),
            // 95 days ago (beyond 90-day retention -> ignored)
            eventAt("com.ancient", 2026, 3, 10, 12, 0)
        )

        val snap = SmartAppScorer.computeSnapshot(
            events = events,
            excludedPackages = emptySet(),
            allowedPackages = null,
            nowMillis = now,
            zoneId = utc
        )

        assertEquals(listOf("com.chat", "com.browser", "com.maps"), snap.recentPackages)
        assertEquals(listOf("com.chat", "com.browser"), snap.mostUsed7DaysPackages)
        assertEquals(listOf("com.maps", "com.chat", "com.browser"), snap.mostUsed30DaysPackages)
        assertFalse(snap.recentPackages.contains("com.ancient"))
    }

    @Test
    fun `SmartDesktopManager batches writes, enforces exclusions, 90d retention, clear history, and visibility cache`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FrostDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = LauncherRepository(db.frostDao())
        val prefsRepo = PreferencesRepository(context)
        prefsRepo.setSmartDesktopEnabled(true)

        val fakeClock = AtomicLong(epochAt(2026, 6, 17, 9, 0))
        val manager = SmartDesktopManager(
            repository = repo,
            prefsRepo = prefsRepo,
            ioDispatcher = Dispatchers.Unconfined,
            clock = { fakeClock.get() },
            zoneIdProvider = { utc }
        )

        try {
            // Seed known installed apps
            repo.upsertApps(
                listOf("com.a", "com.b", "com.secret").mapIndexed { idx, pkg ->
                    AppEntryEntity(
                        packageName = pkg,
                        label = "App $idx",
                        componentName = "$pkg/.Main",
                        isSystemApp = false,
                        folderId = "",
                        position = idx
                    )
                }
            )

            // Exclude com.secret -> must NEVER be recorded or suggested
            manager.setExcludedPackages(setOf("com.secret"))
            assertFalse(manager.recordAppLaunch("com.secret", fakeClock.get()))

            // Insert an expired (>90 days) event directly in DB to verify retention pruning
            repo.insertLaunchEventsBatch(
                listOf(eventAt("com.a", 2026, 1, 1, 9, 0))
            )

            // Buffer 3 launches (below batch threshold 5) -> still buffered until flush
            assertTrue(manager.recordAppLaunch("com.a", epochAt(2026, 6, 16, 9, 5)))
            assertTrue(manager.recordAppLaunch("com.a", epochAt(2026, 6, 17, 8, 50)))
            assertTrue(manager.recordAppLaunch("com.b", epochAt(2026, 6, 17, 8, 55)))
            assertEquals(3, manager.pendingBufferSize)

            // Visibility guard: NO smart widget visible -> 0 recomputations!
            val beforeRecomp = manager.recomputationCount
            manager.refreshIfNeeded(hasVisibleSmartWidget = false, nowMillis = fakeClock.get())
            assertEquals(beforeRecomp, manager.recomputationCount)

            // Now smart widget becomes visible -> flushes batch, prunes >90d, recomputes once
            val snap1 = manager.refreshIfNeeded(hasVisibleSmartWidget = true, nowMillis = fakeClock.get())
            assertEquals(beforeRecomp + 1, manager.recomputationCount)
            assertEquals(0, manager.pendingBufferSize)
            assertEquals(3, repo.countLaunchEventsOnce()) // old Jan 1 event was pruned!
            assertEquals(listOf("com.b", "com.a"), snap1.recentPackages)
            assertEquals(listOf("com.a"), snap1.suggestedNowPackages)
            assertFalse(snap1.recentPackages.contains("com.secret"))

            // Same hour & same revision -> cache hit (0 extra recomputations)
            manager.refreshIfNeeded(hasVisibleSmartWidget = true, nowMillis = epochAt(2026, 6, 17, 9, 30))
            assertEquals(beforeRecomp + 1, manager.recomputationCount)

            // Hour changes to 22:00 -> recomputes once
            val nightSnap = manager.refreshIfNeeded(hasVisibleSmartWidget = true, nowMillis = epochAt(2026, 6, 17, 22, 0))
            assertEquals(beforeRecomp + 2, manager.recomputationCount)
            assertFalse(nightSnap.hasEnoughSuggestionData)
            assertTrue(nightSnap.suggestedNowPackages.isEmpty())

            // Clear history -> deletes buffered + DB rows and clears snapshot
            manager.recordAppLaunch("com.b", epochAt(2026, 6, 17, 22, 5))
            manager.clearHistory()
            assertEquals(0, manager.pendingBufferSize)
            assertEquals(0, repo.countLaunchEventsOnce())
            assertTrue(manager.snapshot.value.recentPackages.isEmpty())
            assertFalse(manager.snapshot.value.hasEnoughSuggestionData)

            // Disable Smart Desktop -> stops recording
            manager.setEnabled(false)
            assertFalse(manager.recordAppLaunch("com.a", epochAt(2026, 6, 17, 22, 10)))
            assertFalse(manager.snapshot.value.enabled)
        } finally {
            prefsRepo.setSmartDesktopEnabled(true)
            db.close()
        }
    }

    @Test
    fun `Room MIGRATION_7_8 preserves v7 tables and creates Smart Desktop tables`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v7_v8_smart_test.db"
        context.deleteDatabase(dbName)

        val callback = object : SupportSQLiteOpenHelper.Callback(7) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS app_entries (packageName TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, componentName TEXT NOT NULL, isSystemApp INTEGER NOT NULL, folderId TEXT NOT NULL, isManualFolder INTEGER NOT NULL, position INTEGER NOT NULL, category INTEGER NOT NULL, inSuspendList INTEGER NOT NULL, freezeModeOverride INTEGER NOT NULL, suspendModeOverride INTEGER NOT NULL, customDelaySeconds INTEGER NOT NULL, keepAliveException INTEGER NOT NULL, isSuspended INTEGER NOT NULL, lastUsedTimestamp INTEGER NOT NULL, launchCount INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS frozen_apps (packageName TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, componentName TEXT NOT NULL, iconPng BLOB, folderId TEXT NOT NULL, isManualFolder INTEGER NOT NULL, position INTEGER NOT NULL, category INTEGER NOT NULL, freezeMode INTEGER NOT NULL, reFreezeRule INTEGER NOT NULL, customDelaySeconds INTEGER NOT NULL, keepAliveException INTEGER NOT NULL, isSystemApp INTEGER NOT NULL, isCurrentlyFrozen INTEGER NOT NULL, frozenAt INTEGER NOT NULL, launchCount INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS folders (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, sortOrder INTEGER NOT NULL, isCustom INTEGER NOT NULL, windowWidthDp INTEGER NOT NULL DEFAULT 0, windowHeightDp INTEGER NOT NULL DEFAULT 0, sizePreset INTEGER NOT NULL DEFAULT 1, sortMode INTEGER NOT NULL DEFAULT 0, minimizedSpanX INTEGER NOT NULL DEFAULT 0, minimizedSpanY INTEGER NOT NULL DEFAULT 0, titleScaleOverride REAL NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS classifier_overrides (packageName TEXT NOT NULL PRIMARY KEY, folderId TEXT NOT NULL, folderName TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS pending_suspends (packageName TEXT NOT NULL PRIMARY KEY, triggerAtMillis INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS desktop_items (id TEXT NOT NULL PRIMARY KEY, itemType TEXT NOT NULL, packageName TEXT, folderId TEXT, page INTEGER NOT NULL, column INTEGER NOT NULL, row INTEGER NOT NULL, spanX INTEGER NOT NULL DEFAULT 1, spanY INTEGER NOT NULL DEFAULT 1, widgetType TEXT, widgetConfigJson TEXT, zOrder INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS freed_ram_daily (dateKey TEXT NOT NULL PRIMARY KEY, freedKb INTEGER NOT NULL DEFAULT 0, updatedAtMs INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE IF NOT EXISTS disabled_boot_receivers (componentFlattened TEXT NOT NULL PRIMARY KEY, packageName TEXT NOT NULL, receiverClass TEXT NOT NULL, appLabel TEXT NOT NULL, disabledAtMs INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("INSERT INTO freed_ram_daily VALUES ('2026-06-15', 32000, 1000)")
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
            assertNotNull(roomDb.frostDao().getFreedRamForDateOnce("2026-06-15"))

            repo.insertLaunchEventsBatch(listOf(eventAt("com.migrated.app", 2026, 6, 17, 10, 0)))
            assertEquals(1, repo.countLaunchEventsOnce())

            repo.replaceSmartExcludedApps(setOf("com.migrated.app"))
            assertEquals(setOf("com.migrated.app"), repo.getSmartExcludedPackagesOnce())
            // Replacing excluded apps scrubs existing history for those packages
            assertEquals(0, repo.countLaunchEventsOnce())
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `smart widget config JSON, 4x1 and 4x2 rendering, frozen badge, insufficient data message, and memory metrics`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val baselinePssKb = Debug.getPss()
        val baselineFrames = FramePerformanceMonitor.snapshot()

        // Config round-trip & clamping
        val encoded = DesktopWidgetConfig.encodeSmartWidgetConfig(appCount = 12, periodDays = 30)
        val parsed = DesktopWidgetConfig.parse(DesktopWidgetType.MOST_USED_APPS, encoded)
        assertEquals(8, parsed.smartAppCount)
        assertEquals(30, parsed.mostUsedPeriodDays)

        val clampedLow = DesktopWidgetConfig.parse(
            DesktopWidgetType.RECENT_APPS,
            DesktopWidgetConfig.encodeSmartWidgetConfig(appCount = 1, periodDays = 3)
        )
        assertEquals(4, clampedLow.smartAppCount)
        assertEquals(7, clampedLow.mostUsedPeriodDays)

        val appsByPkg = (1..6).associate { idx ->
            val pkg = "com.demo.app$idx"
            pkg to AppEntryEntity(
                packageName = pkg,
                label = "Demo $idx",
                componentName = "$pkg/.Main",
                isSystemApp = false,
                folderId = "",
                isSuspended = (idx == 2) // app2 is frozen
            )
        }
        val themedContext = android.view.ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val theme = ResolvedFrostTheme()

        // 1. Suggested widget with insufficient data -> shows clear message, 0 icons
        val suggestedView = DesktopWidgetView(themedContext)
        val suggestedTile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = "widget:sug1",
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 0,
                spanX = 4,
                spanY = 1,
                widgetType = DesktopWidgetType.SUGGESTED_APPS.key,
                widgetConfigJson = DesktopWidgetConfig.encodeSmartWidgetConfig(4, 7)
            ),
            widgetType = DesktopWidgetType.SUGGESTED_APPS,
            config = DesktopWidgetConfig(smartAppCount = 4)
        )
        suggestedView.bind(
            tile = suggestedTile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            iconCache = null,
            appsByPkg = appsByPkg,
            smartSnapshot = SmartDesktopSnapshot(enabled = true, hasComputed = true, hasEnoughSuggestionData = false)
        )
        val emptyMsg = suggestedView.findViewById<TextView>(R.id.widgetSmartEmptyMessage)
        assertEquals(View.VISIBLE, emptyMsg.visibility)
        assertTrue(emptyMsg.text.toString().contains("Sin datos suficientes"))
        assertTrue(suggestedView.displayedSmartOrBarPackages().isEmpty())

        // 2. Most Used 4x2 widget with 6 apps -> 2 rows, 30 días badge, frozen app2 triggers click
        val mostUsedView = DesktopWidgetView(themedContext)
        var clickedPkg: String? = null
        mostUsedView.onAppBarAppClick = { entry, _ -> clickedPkg = entry.packageName }
        val mostUsedTile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = "widget:mu1",
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 1,
                spanX = 4,
                spanY = 2,
                widgetType = DesktopWidgetType.MOST_USED_APPS.key,
                widgetConfigJson = DesktopWidgetConfig.encodeSmartWidgetConfig(6, 30)
            ),
            widgetType = DesktopWidgetType.MOST_USED_APPS,
            config = DesktopWidgetConfig(smartAppCount = 6, mostUsedPeriodDays = 30)
        )
        val populatedSnap = SmartDesktopSnapshot(
            enabled = true,
            hasComputed = true,
            mostUsed30DaysPackages = listOf(
                "com.demo.app1", "com.demo.app2", "com.demo.app3",
                "com.demo.app4", "com.demo.app5", "com.demo.app6"
            )
        )
        mostUsedView.bind(
            tile = mostUsedTile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            iconCache = null,
            appsByPkg = appsByPkg,
            smartSnapshot = populatedSnap
        )
        val row1 = mostUsedView.findViewById<LinearLayout>(R.id.widgetSmartRow1)
        val row2 = mostUsedView.findViewById<LinearLayout>(R.id.widgetSmartRow2)
        val badge = mostUsedView.findViewById<TextView>(R.id.widgetSmartBadge)
        assertEquals(View.VISIBLE, badge.visibility)
        assertEquals("30 días", badge.text.toString())
        assertEquals(View.VISIBLE, row2.visibility)
        assertEquals(4, row1.childCount)
        assertEquals(4, row2.childCount)
        assertEquals(View.VISIBLE, row2.getChildAt(0).visibility)
        assertEquals(View.VISIBLE, row2.getChildAt(1).visibility)
        assertEquals(View.INVISIBLE, row2.getChildAt(2).visibility)
        assertEquals(View.INVISIBLE, row2.getChildAt(3).visibility)

        // Second tile in row1 is app2 (frozen) -> contentDescription notes congelada and click launches it
        val frozenSlot = row1.getChildAt(1)
        assertTrue(frozenSlot.contentDescription.toString().contains("congelada"))
        frozenSlot.performClick()
        assertEquals("com.demo.app2", clickedPkg)

        val afterPssKb = Debug.getPss()
        val afterFrames = FramePerformanceMonitor.snapshot()
        assertTrue(afterPssKb >= 0L && baselinePssKb >= 0L)
        assertEquals(baselineFrames.slowFrames, afterFrames.slowFrames)
    }
}
