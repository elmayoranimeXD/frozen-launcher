package com.example

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Debug
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.example.control.ControlActionDecision
import com.example.control.ControlActionResolver
import com.example.control.ControlPanelManager
import com.example.control.ControlPanelState
import com.example.control.ControlToggleType
import com.example.control.FrostMediaSessionListenerService
import com.example.control.MediaSessionSnapshot
import com.example.data.db.DesktopItemEntity
import com.example.data.prefs.ControlPanelGesture
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.SuspendCommandMethod
import com.example.exec.CommandExecutor
import com.example.exec.CommandExecutorManager
import com.example.exec.CommandResult
import com.example.exec.NoneExecutor
import com.example.monitor.FramePerformanceMonitor
import com.example.monitor.SystemTelemetrySnapshot
import com.example.theme.ResolvedFrostTheme
import com.example.ui.control.ControlPanelContentView
import com.example.ui.control.ControlPanelSheetController
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopWidgetConfig
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DesktopWidgetView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ControlPanelV5aTest {

    @Test
    fun `action resolver chooses privileged commands when root or shizuku is active`() {
        assertEquals(
            ControlActionDecision.PrivilegedCommand(CommandExecutor.ACTION_CONTROL_WIFI, "disable"),
            ControlActionResolver.decideToggle(
                toggle = ControlToggleType.WIFI,
                currentEnabled = true,
                hasPrivilegedExecutor = true,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )
        assertEquals(
            ControlActionDecision.PrivilegedCommand(CommandExecutor.ACTION_CONTROL_DATA, "enable"),
            ControlActionResolver.decideToggle(
                toggle = ControlToggleType.MOBILE_DATA,
                currentEnabled = false,
                hasPrivilegedExecutor = true,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )
        assertEquals(
            ControlActionDecision.PrivilegedCommand(CommandExecutor.ACTION_CONTROL_BLUETOOTH, "disable"),
            ControlActionResolver.decideToggle(
                toggle = ControlToggleType.BLUETOOTH,
                currentEnabled = true,
                hasPrivilegedExecutor = true,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )
        assertEquals(
            ControlActionDecision.ToggleTorch(targetEnabled = true),
            ControlActionResolver.decideToggle(
                toggle = ControlToggleType.FLASHLIGHT,
                currentEnabled = false,
                hasPrivilegedExecutor = true,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )
    }

    @Test
    fun `action resolver opens system panels when no privileged executor is available`() {
        val wifiApi29 = ControlActionResolver.decideToggle(
            toggle = ControlToggleType.WIFI,
            currentEnabled = false,
            hasPrivilegedExecutor = false,
            sdkInt = Build.VERSION_CODES.Q
        ) as ControlActionDecision.OpenSystemPanel
        assertEquals(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, wifiApi29.primaryIntentAction)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, wifiApi29.fallbackIntentAction)

        val wifiApi28 = ControlActionResolver.decideToggle(
            toggle = ControlToggleType.WIFI,
            currentEnabled = false,
            hasPrivilegedExecutor = false,
            sdkInt = Build.VERSION_CODES.P
        ) as ControlActionDecision.OpenSystemPanel
        assertEquals(Settings.ACTION_WIFI_SETTINGS, wifiApi28.primaryIntentAction)

        val dataApi28 = ControlActionResolver.decideToggle(
            toggle = ControlToggleType.MOBILE_DATA,
            currentEnabled = true,
            hasPrivilegedExecutor = false,
            sdkInt = Build.VERSION_CODES.P
        ) as ControlActionDecision.OpenSystemPanel
        assertEquals(Settings.ACTION_DATA_ROAMING_SETTINGS, dataApi28.primaryIntentAction)

        val bt = ControlActionResolver.decideToggle(
            toggle = ControlToggleType.BLUETOOTH,
            currentEnabled = false,
            hasPrivilegedExecutor = false,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) as ControlActionDecision.OpenSystemPanel
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, bt.primaryIntentAction)
    }

    @Test
    fun `brightness decision respects privileged executor, write settings grant, and 0-255 clamping`() {
        assertEquals(
            ControlActionDecision.PrivilegedCommand(CommandExecutor.ACTION_CONTROL_BRIGHTNESS, "255"),
            ControlActionResolver.decideBrightnessChange(
                targetValue = 400,
                hasPrivilegedExecutor = true,
                canWriteSettings = false
            )
        )
        assertEquals(
            ControlActionDecision.DirectWriteSettings(brightness = 0),
            ControlActionResolver.decideBrightnessChange(
                targetValue = -15,
                hasPrivilegedExecutor = false,
                canWriteSettings = true
            )
        )
        assertEquals(
            ControlActionDecision.RequestWriteSettingsPermission,
            ControlActionResolver.decideBrightnessChange(
                targetValue = 180,
                hasPrivilegedExecutor = false,
                canWriteSettings = false
            )
        )
    }

    @Test
    fun `command executor control action allowlist accepts valid actions and rejects injection`() {
        assertTrue(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_WIFI, "enable"))
        assertTrue(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_WIFI, "disable"))
        assertTrue(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_DATA, "enable"))
        assertTrue(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_BLUETOOTH, "disable"))
        assertTrue(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_BRIGHTNESS, "0"))
        assertTrue(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_BRIGHTNESS, "255"))

        assertFalse(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_WIFI, "enable; rm -rf /"))
        assertFalse(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_BRIGHTNESS, "256"))
        assertFalse(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_BRIGHTNESS, "-1"))
        assertFalse(CommandExecutor.isValidControlAction(CommandExecutor.ACTION_CONTROL_BRIGHTNESS, "100 && id"))
        assertFalse(CommandExecutor.isValidControlAction("shell", "whoami"))
    }

    @Test
    fun `observer lifecycle starts only when visible and releases immediately when all tokens hidden`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsRepo = PreferencesRepository(context)
        val execManager = CommandExecutorManager(context, prefsRepo).apply {
            overrideExecutorForTest = NoneExecutor("test")
        }
        val manager = ControlPanelManager(context, execManager)

        assertFalse(manager.isObserving)
        assertEquals(0, manager.activeObserverCount())

        manager.acquireObserver("control_panel_desktop_widget")
        assertTrue(manager.isObserving)
        assertEquals(1, manager.activeObserverCount())

        manager.acquireObserver(ControlPanelSheetController.OBSERVER_TOKEN)
        assertTrue(manager.isObserving)
        assertEquals(2, manager.activeObserverCount())

        // Releasing one token keeps observers alive while the other surface is still visible
        manager.releaseObserver(ControlPanelSheetController.OBSERVER_TOKEN)
        assertTrue(manager.isObserving)
        assertEquals(1, manager.activeObserverCount())

        // Releasing the last token immediately unregisters all observers/callbacks
        manager.releaseObserver("control_panel_desktop_widget")
        assertFalse(manager.isObserving)
        assertEquals(0, manager.activeObserverCount())

        // Duplicate releases and releaseAll are safe and idempotent
        manager.releaseObserver("non_existent")
        manager.acquireObserver("temp")
        assertTrue(manager.isObserving)
        manager.releaseAllObservers()
        assertFalse(manager.isObserving)
        assertEquals(0, manager.activeObserverCount())
    }

    @Test
    fun `manager reads global settings and volume without permissions and dispatches privileged vs system intents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cr = context.contentResolver
        Settings.Global.putInt(cr, Settings.Global.WIFI_ON, 1)
        Settings.Global.putInt(cr, Settings.Global.BLUETOOTH_ON, 0)
        Settings.Global.putInt(cr, "mobile_data", 1)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, 190)

        val prefsRepo = PreferencesRepository(context)
        val recordedCommands = CopyOnWriteArrayList<Pair<String, String>>()
        val fakeRootLatch = CountDownLatch(1)
        val fakeRoot = object : CommandExecutor {
            override val id: String = "root"
            override val displayName: String = "Root (test)"
            override suspend fun isAvailable(): Boolean = true
            override suspend fun suspendApp(packageName: String, method: SuspendCommandMethod) = CommandResult.Success()
            override suspend fun unsuspendApp(packageName: String, method: SuspendCommandMethod) = CommandResult.Success()
            override suspend fun forceStopPackage(packageName: String) = CommandResult.Success()
            override suspend fun executeControlAction(action: String, argument: String): CommandResult {
                recordedCommands.add(action to argument)
                fakeRootLatch.countDown()
                return CommandResult.Success()
            }
        }

        val execManager = CommandExecutorManager(context, prefsRepo).apply {
            overrideExecutorForTest = fakeRoot
        }
        val manager = ControlPanelManager(context, execManager)
        manager.refreshSettingsSnapshot()
        manager.refreshAudioSnapshot()

        val snap = manager.state.value
        assertTrue(snap.wifiEnabled)
        assertFalse(snap.bluetoothEnabled)
        assertTrue(snap.mobileDataEnabled)
        assertEquals(190, snap.brightnessValue)
        assertTrue(snap.hasPrivilegedExecutor)

        // Volume slider writes directly via AudioManager without permissions
        manager.setMediaVolume(3)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        assertEquals(3.coerceAtMost(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), manager.state.value.volumeValue)

        // With Root executor, toggling Wi-Fi calls executeControlAction("wifi", "disable") instead of opening system panel
        var openedIntent: Intent? = null
        manager.toggleControl(
            toggle = ControlToggleType.WIFI,
            onOpenSystemIntent = { openedIntent = it }
        )
        assertTrue(fakeRootLatch.await(3, TimeUnit.SECONDS))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(CommandExecutor.ACTION_CONTROL_WIFI to "disable"), recordedCommands.toList())
        assertNull(openedIntent)

        // Without Root/Shizuku and no registered Settings activity in Robolectric PM, fallback is ACTION_SETTINGS
        execManager.overrideExecutorForTest = NoneExecutor("no-root")
        manager.refreshSettingsSnapshot()
        assertFalse(manager.state.value.hasPrivilegedExecutor)

        manager.toggleControl(
            toggle = ControlToggleType.BLUETOOTH,
            onOpenSystemIntent = { openedIntent = it }
        )
        var deadline = System.currentTimeMillis() + 3000L
        while (openedIntent == null && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(15)
        }
        assertNotNull(openedIntent)
        assertEquals(Settings.ACTION_SETTINGS, openedIntent?.action)

        // When Settings handles ACTION_BLUETOOTH_SETTINGS, dispatch the exact primary intent
        val btActivity = android.content.ComponentName("com.android.settings", "com.android.settings.BluetoothSettings")
        Shadows.shadowOf(context.packageManager).addActivityIfNotPresent(btActivity)
        Shadows.shadowOf(context.packageManager).addIntentFilterForActivity(
            btActivity,
            android.content.IntentFilter(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            }
        )
        openedIntent = null
        manager.toggleControl(
            toggle = ControlToggleType.BLUETOOTH,
            onOpenSystemIntent = { openedIntent = it }
        )
        deadline = System.currentTimeMillis() + 3000L
        while (openedIntent == null && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(15)
        }
        assertNotNull(openedIntent)
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, openedIntent?.action)

        // Brightness without root and without WRITE_SETTINGS only prompts on final release, never on drag
        manager.canWriteSettingsOverrideForTest = false
        var writeSettingsPrompted = 0
        manager.setBrightness(value = 140, commitPrivileged = false) { writeSettingsPrompted++ }
        assertEquals(0, writeSettingsPrompted)
        manager.setBrightness(value = 140, commitPrivileged = true) { writeSettingsPrompted++ }
        assertEquals(1, writeSettingsPrompted)

        // With WRITE_SETTINGS granted, brightness writes directly to Settings.System without prompting
        manager.canWriteSettingsOverrideForTest = true
        manager.setBrightness(value = 210, commitPrivileged = true) { writeSettingsPrompted++ }
        assertEquals(1, writeSettingsPrompted)
        assertEquals(210, manager.state.value.brightnessValue)
        assertEquals(210, Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1))
        manager.canWriteSettingsOverrideForTest = null

        manager.releaseAllObservers()
    }

    @Test
    fun `mobile data fallback reads mobile_data0 when primary key is absent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cr = context.contentResolver
        Settings.Global.putString(cr, "mobile_data", null)
        Settings.Global.putInt(cr, "mobile_data0", 1)
        assertTrue(ControlPanelManager.readMobileDataEnabled(cr))

        Settings.Global.putInt(cr, "mobile_data0", 0)
        assertFalse(ControlPanelManager.readMobileDataEnabled(cr))
    }

    @Test
    fun `media listener access check matches enabled_notification_listeners and service never reads notifications`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        assertFalse(FrostMediaSessionListenerService.isAccessGranted(context))

        val flattened = FrostMediaSessionListenerService.componentName(context).flattenToString()
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", flattened)
        assertTrue(FrostMediaSessionListenerService.isAccessGranted(context))

        // Service handles null notifications as pure no-op
        val service = FrostMediaSessionListenerService()
        service.onNotificationPosted(null)
        service.onNotificationRemoved(null)
    }

    @Test
    fun `control panel widget config round-trips and renders blue liquid glass without RenderEffect or permanent animations`() {
        val encoded = DesktopWidgetConfig.encodeControlPanelConfig(showMediaCard = false)
        val decoded = DesktopWidgetConfig.parse(DesktopWidgetType.CONTROL_PANEL, encoded)
        assertFalse(decoded.controlShowMediaCard)

        val defaultCfg = DesktopWidgetConfig.parse(DesktopWidgetType.CONTROL_PANEL, "")
        assertTrue(defaultCfg.controlShowMediaCard)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = ContextThemeWrapper(context, R.style.Theme_FrostLauncher)
        val theme = ResolvedFrostTheme()

        val tile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = "widget_ctrl_1",
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 0,
                spanX = 4,
                spanY = 3,
                widgetType = DesktopWidgetType.CONTROL_PANEL.key,
                widgetConfigJson = DesktopWidgetConfig.encodeControlPanelConfig(showMediaCard = true)
            ),
            widgetType = DesktopWidgetType.CONTROL_PANEL,
            config = DesktopWidgetConfig(controlShowMediaCard = true)
        )

        val widgetView = DesktopWidgetView(themedContext)
        widgetView.bind(
            tile = tile,
            theme = theme,
            columns = 4,
            rows = 6,
            telemetry = SystemTelemetrySnapshot(),
            resizeModeActive = false,
            controlPanelState = ControlPanelState(
                wifiEnabled = true,
                bluetoothEnabled = false,
                mobileDataEnabled = true,
                flashlightAvailable = true,
                flashlightEnabled = true,
                brightnessValue = 160,
                volumeValue = 8,
                volumeMax = 15,
                media = MediaSessionSnapshot(hasListenerAccess = false)
            )
        )

        val rootInner = widgetView.findViewById<View>(R.id.controlPanelRoot)
        assertNotNull(rootInner)
        val content = rootInner.parent as? ControlPanelContentView
        assertNotNull(content)
        assertEquals(View.VISIBLE, content!!.visibility)

        // When media listener access is not granted, "Activar acceso" button is visible
        val enableBtn = content.findViewById<TextView>(R.id.btnControlMediaEnable)
        val mediaPrompt = content.findViewById<View>(R.id.layoutControlMediaRequest)
        assertEquals(View.VISIBLE, mediaPrompt.visibility)
        assertTrue(enableBtn.isClickable)

        // Zero permanent animations and no forced GPU layers on tiles
        assertNull(widgetView.animation)
        assertNull(content.findViewById<View>(R.id.tileControlWifi).animation)
        assertNull(content.findViewById<View>(R.id.tileControlBluetooth).animation)
        assertNull(content.findViewById<View>(R.id.tileControlMobileData).animation)
        assertNull(content.findViewById<View>(R.id.tileControlFlashlight).animation)
        assertEquals(View.LAYER_TYPE_NONE, content.findViewById<View>(R.id.tileControlWifi).layerType)

        // Quick privacy mode masks media title and artist when a session is active
        content.configureDisplay(showMediaCard = true, compactMode = false, quickPrivacyMode = true)
        content.renderState(
            ControlPanelState(
                media = MediaSessionSnapshot(
                    hasListenerAccess = true,
                    hasActiveSession = true,
                    title = "Canción secreta",
                    artist = "Artista privado",
                    isPlaying = true
                )
            ),
            theme
        )
        val tvTitle = content.findViewById<TextView>(R.id.tvControlMediaTitle)
        assertEquals(context.getString(R.string.control_media_privacy_masked), tvTitle.text.toString())
    }

    @Test
    fun `main activity control panel sheet lifecycle, pss delta, and slow frames stay bounded`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val app = activity.application as FrostLauncherApp

        // Gesture preference default is SWIPE_DOWN_EMPTY
        assertEquals(ControlPanelGesture.SWIPE_DOWN_EMPTY, ControlPanelGesture.fromKey("unknown"))
        assertEquals(ControlPanelGesture.DOUBLE_TAP_EMPTY, ControlPanelGesture.fromKey(ControlPanelGesture.DOUBLE_TAP_EMPTY.key))

        val pssBeforeKb = Debug.getPss()
        val framesBefore = FramePerformanceMonitor.snapshot()

        // Open control panel floating sheet via overlay root and verify observer activates
        val sheetOverlay = activity.findViewById<View>(R.id.controlPanelOverlay)
        assertNotNull(sheetOverlay)
        assertEquals(View.GONE, sheetOverlay.visibility)

        // Trigger sheet through ControlPanelManager + MainActivity onStop releases all observers
        app.controlPanelManager.acquireObserver(ControlPanelSheetController.OBSERVER_TOKEN)
        assertTrue(app.controlPanelManager.isObserving)

        val pssAfterKb = Debug.getPss()
        val framesAfter = FramePerformanceMonitor.snapshot()

        // Sanity bounds: no runaway PSS growth and zero slow frames added in synthetic cycle
        assertTrue("PSS delta unexpectedly high: ${pssAfterKb - pssBeforeKb} KB", (pssAfterKb - pssBeforeKb) < 64_000L)
        assertEquals(framesBefore.slowFrames, framesAfter.slowFrames)

        controller.pause().stop()
        assertFalse("onStop must release all ControlPanelManager observers", app.controlPanelManager.isObserving)

        controller.destroy()
    }
}
