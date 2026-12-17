package com.example.control

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.example.exec.CommandExecutorManager
import com.example.exec.CommandResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Gestor reactivo del Panel de control (v5a).
 *
 * - Sin sondeos continuos: todos los estados se leen al abrir/mostrar y se actualizan
 *   únicamente mediante ContentObserver, BroadcastReceiver, TorchCallback y MediaSessionManager
 *   mientras al menos una vista del panel (hoja flotante o widget visible) está activa.
 * - Al ocultarse todas las vistas, libera todos los callbacks inmediatamente.
 */
class ControlPanelManager(
    context: Context,
    private val executorManager: CommandExecutorManager
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(ControlPanelState())
    val state: StateFlow<ControlPanelState> = _state.asStateFlow()

    private val activeTokens = LinkedHashSet<String>()

    @Volatile
    var isObserving: Boolean = false
        private set

    @VisibleForTesting
    internal var canWriteSettingsOverrideForTest: Boolean? = null

    private var torchCameraId: String? = null
    private var torchCameraResolved: Boolean = false

    private var activeMediaController: MediaController? = null
    private var mediaSessionsListenerRegistered: Boolean = false
    private var receiverRegistered: Boolean = false
    private var settingsObserverRegistered: Boolean = false
    private var torchCallbackRegistered: Boolean = false

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            refreshSettingsSnapshot()
            if (uri?.toString()?.contains("enabled_notification_listeners") == true) {
                syncMediaSessionListenerRegistration()
            }
        }
    }

    private val systemBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiManager.WIFI_STATE_CHANGED_ACTION -> {
                    val wifiState = intent.getIntExtra(
                        WifiManager.EXTRA_WIFI_STATE,
                        WifiManager.WIFI_STATE_UNKNOWN
                    )
                    if (wifiState == WifiManager.WIFI_STATE_ENABLED ||
                        wifiState == WifiManager.WIFI_STATE_ENABLING ||
                        wifiState == WifiManager.WIFI_STATE_DISABLED ||
                        wifiState == WifiManager.WIFI_STATE_DISABLING
                    ) {
                        val on = wifiState == WifiManager.WIFI_STATE_ENABLED ||
                            wifiState == WifiManager.WIFI_STATE_ENABLING
                        _state.update { it.copy(wifiEnabled = on) }
                    } else {
                        refreshSettingsSnapshot()
                    }
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val btState = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR
                    )
                    if (btState == BluetoothAdapter.STATE_ON ||
                        btState == BluetoothAdapter.STATE_TURNING_ON ||
                        btState == BluetoothAdapter.STATE_OFF ||
                        btState == BluetoothAdapter.STATE_TURNING_OFF
                    ) {
                        val on = btState == BluetoothAdapter.STATE_ON ||
                            btState == BluetoothAdapter.STATE_TURNING_ON
                        _state.update { it.copy(bluetoothEnabled = on) }
                    } else {
                        refreshSettingsSnapshot()
                    }
                }
                ACTION_VOLUME_CHANGED -> {
                    refreshAudioSnapshot()
                }
            }
        }
    }

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (torchCameraId == null || cameraId == torchCameraId) {
                _state.update {
                    it.copy(
                        flashlightAvailable = true,
                        flashlightEnabled = enabled
                    )
                }
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (torchCameraId == null || cameraId == torchCameraId) {
                _state.update { it.copy(flashlightEnabled = false) }
            }
        }
    }

    private val mediaControllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            publishMediaControllerState(activeMediaController)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            publishMediaControllerState(activeMediaController)
        }

        override fun onSessionDestroyed() {
            detachActiveMediaController()
            refreshActiveMediaSessions()
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        bindBestMediaController(controllers.orEmpty())
    }

    @Synchronized
    fun acquireObserver(token: String) {
        if (token.isBlank()) return
        val wasEmpty = activeTokens.isEmpty()
        activeTokens.add(token)
        if (wasEmpty) {
            startObserving()
        } else {
            refreshAllStatesNow()
        }
    }

    @Synchronized
    fun releaseObserver(token: String) {
        if (token.isBlank()) return
        activeTokens.remove(token)
        if (activeTokens.isEmpty() && isObserving) {
            stopObserving()
        }
    }

    @Synchronized
    fun releaseAllObservers() {
        activeTokens.clear()
        if (isObserving) {
            stopObserving()
        }
    }

    @VisibleForTesting
    internal fun activeObserverCount(): Int = synchronized(this) { activeTokens.size }

    fun refreshAllStatesNow() {
        resolveTorchCameraIfNeeded()
        refreshSettingsSnapshot()
        refreshAudioSnapshot()
        refreshExecutorStatusAsync()
        if (isObserving) {
            syncMediaSessionListenerRegistration()
        } else {
            val granted = FrostMediaSessionListenerService.isAccessGranted(appContext)
            _state.update { st ->
                st.copy(
                    media = if (granted) st.media.copy(hasListenerAccess = true) else MediaSessionSnapshot(hasListenerAccess = false)
                )
            }
        }
    }

    private fun startObserving() {
        isObserving = true
        resolveTorchCameraIfNeeded()
        refreshSettingsSnapshot()
        refreshAudioSnapshot()
        refreshExecutorStatusAsync()
        registerSettingsObserver()
        registerSystemReceiver()
        registerTorchCallback()
        syncMediaSessionListenerRegistration()
    }

    private fun stopObserving() {
        isObserving = false
        unregisterSettingsObserver()
        unregisterSystemReceiver()
        unregisterTorchCallback()
        unregisterMediaSessionsListener()
    }

    private fun registerSettingsObserver() {
        if (settingsObserverRegistered) return
        try {
            val cr = appContext.contentResolver
            cr.registerContentObserver(Settings.Global.getUriFor(Settings.Global.WIFI_ON), false, settingsObserver)
            cr.registerContentObserver(Settings.Global.getUriFor(Settings.Global.BLUETOOTH_ON), false, settingsObserver)
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_MOBILE_DATA), false, settingsObserver)
            cr.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, settingsObserver)
            cr.registerContentObserver(Settings.Secure.getUriFor(KEY_ENABLED_NOTIFICATION_LISTENERS), false, settingsObserver)
            settingsObserverRegistered = true
        } catch (_: Throwable) {
            settingsObserverRegistered = false
        }
    }

    private fun unregisterSettingsObserver() {
        if (!settingsObserverRegistered) return
        try {
            appContext.contentResolver.unregisterContentObserver(settingsObserver)
        } catch (_: Throwable) {
        }
        settingsObserverRegistered = false
    }

    private fun registerSystemReceiver() {
        if (receiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(ACTION_VOLUME_CHANGED)
            }
            ContextCompat.registerReceiver(
                appContext,
                systemBroadcastReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        } catch (_: Throwable) {
            receiverRegistered = false
        }
    }

    private fun unregisterSystemReceiver() {
        if (!receiverRegistered) return
        try {
            appContext.unregisterReceiver(systemBroadcastReceiver)
        } catch (_: Throwable) {
        }
        receiverRegistered = false
    }

    private fun resolveTorchCameraIfNeeded() {
        if (torchCameraResolved) return
        torchCameraResolved = true
        try {
            val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            var fallbackId: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    torchCameraId = id
                    break
                }
                if (fallbackId == null) fallbackId = id
            }
            if (torchCameraId == null) torchCameraId = fallbackId
            _state.update { it.copy(flashlightAvailable = torchCameraId != null) }
        } catch (_: Throwable) {
            torchCameraId = null
            _state.update { it.copy(flashlightAvailable = false, flashlightEnabled = false) }
        }
    }

    private fun registerTorchCallback() {
        if (torchCallbackRegistered) return
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        try {
            cm.registerTorchCallback(torchCallback, mainHandler)
            torchCallbackRegistered = true
        } catch (_: Throwable) {
            torchCallbackRegistered = false
        }
    }

    private fun unregisterTorchCallback() {
        if (!torchCallbackRegistered) return
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        try {
            cm?.unregisterTorchCallback(torchCallback)
        } catch (_: Throwable) {
        }
        torchCallbackRegistered = false
    }

    private fun syncMediaSessionListenerRegistration() {
        val granted = FrostMediaSessionListenerService.isAccessGranted(appContext)
        if (!granted) {
            unregisterMediaSessionsListener()
            _state.update { it.copy(media = MediaSessionSnapshot(hasListenerAccess = false)) }
            return
        }
        if (!mediaSessionsListenerRegistered) {
            try {
                val msm = appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                if (msm != null) {
                    val component = FrostMediaSessionListenerService.componentName(appContext)
                    msm.addOnActiveSessionsChangedListener(activeSessionsListener, component, mainHandler)
                    mediaSessionsListenerRegistered = true
                }
            } catch (_: Throwable) {
                mediaSessionsListenerRegistered = false
            }
        }
        refreshActiveMediaSessions()
    }

    private fun unregisterMediaSessionsListener() {
        detachActiveMediaController()
        if (!mediaSessionsListenerRegistered) return
        try {
            val msm = appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            msm?.removeOnActiveSessionsChangedListener(activeSessionsListener)
        } catch (_: Throwable) {
        }
        mediaSessionsListenerRegistered = false
    }

    private fun refreshActiveMediaSessions() {
        val granted = FrostMediaSessionListenerService.isAccessGranted(appContext)
        if (!granted) {
            _state.update { it.copy(media = MediaSessionSnapshot(hasListenerAccess = false)) }
            return
        }
        try {
            val msm = appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            val controllers = msm?.getActiveSessions(FrostMediaSessionListenerService.componentName(appContext))
                .orEmpty()
            bindBestMediaController(controllers)
        } catch (_: Throwable) {
            _state.update {
                it.copy(media = MediaSessionSnapshot(hasListenerAccess = true, hasActiveSession = false))
            }
        }
    }

    private fun bindBestMediaController(controllers: List<MediaController>) {
        val preferred = controllers.firstOrNull { isPlayingState(it.playbackState) }
            ?: controllers.firstOrNull { it.metadata != null }
            ?: controllers.firstOrNull()

        if (preferred?.sessionToken != activeMediaController?.sessionToken) {
            detachActiveMediaController()
            if (preferred != null) {
                activeMediaController = preferred
                try {
                    preferred.registerCallback(mediaControllerCallback, mainHandler)
                } catch (_: Throwable) {
                }
            }
        }
        publishMediaControllerState(activeMediaController)
    }

    private fun detachActiveMediaController() {
        val prev = activeMediaController ?: return
        try {
            prev.unregisterCallback(mediaControllerCallback)
        } catch (_: Throwable) {
        }
        activeMediaController = null
    }

    private fun publishMediaControllerState(controller: MediaController?) {
        if (controller == null) {
            _state.update {
                it.copy(media = MediaSessionSnapshot(hasListenerAccess = true, hasActiveSession = false))
            }
            return
        }
        val meta = controller.metadata
        val pb = controller.playbackState
        val title = meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?.takeIf { it.isNotBlank() }
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?.takeIf { it.isNotBlank() }
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE).orEmpty()
        val rawArt = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val thumbArt = scaleAlbumArtThumbnail(rawArt)
        val actions = pb?.actions ?: 0L
        val canPrev = actions == 0L || (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L
        val canNext = actions == 0L || (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L

        _state.update {
            it.copy(
                media = MediaSessionSnapshot(
                    hasListenerAccess = true,
                    hasActiveSession = true,
                    title = title,
                    artist = artist,
                    packageName = controller.packageName.orEmpty(),
                    isPlaying = isPlayingState(pb),
                    albumArt = thumbArt,
                    canSkipPrevious = canPrev,
                    canSkipNext = canNext
                )
            )
        }
    }

    private fun scaleAlbumArtThumbnail(source: Bitmap?): Bitmap? {
        if (source == null || source.isRecycled) return null
        val maxSide = 96
        if (source.width <= maxSide && source.height <= maxSide) return source
        return try {
            val scale = maxSide.toFloat() / maxOf(source.width, source.height).toFloat()
            val w = (source.width * scale).toInt().coerceAtLeast(1)
            val h = (source.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, w, h, true)
        } catch (_: Throwable) {
            null
        }
    }

    private fun isPlayingState(state: PlaybackState?): Boolean {
        val code = state?.state ?: return false
        return code == PlaybackState.STATE_PLAYING || code == PlaybackState.STATE_BUFFERING
    }

    fun refreshSettingsSnapshot() {
        val cr = appContext.contentResolver
        val wifiOn = readGlobalInt(cr, Settings.Global.WIFI_ON, 0) != 0
        val btOn = readGlobalInt(cr, Settings.Global.BLUETOOTH_ON, 0) != 0
        val dataOn = readMobileDataEnabled(cr)
        val brightness = readSystemInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128).coerceIn(0, 255)
        val canWrite = try {
            Settings.System.canWrite(appContext)
        } catch (_: Throwable) {
            false
        }
        val mediaGranted = FrostMediaSessionListenerService.isAccessGranted(appContext)
        _state.update { st ->
            st.copy(
                wifiEnabled = wifiOn,
                bluetoothEnabled = btOn,
                mobileDataEnabled = dataOn,
                brightnessValue = brightness,
                canWriteSettings = canWrite,
                hasPrivilegedExecutor = executorManager.hasPrivilegedExecutor,
                media = if (mediaGranted) st.media.copy(hasListenerAccess = true) else MediaSessionSnapshot(hasListenerAccess = false)
            )
        }
    }

    fun refreshAudioSnapshot() {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
            _state.update { it.copy(volumeValue = curVol, volumeMax = maxVol) }
        } catch (_: Throwable) {
        }
    }

    private fun refreshExecutorStatusAsync() {
        scope.launch {
            try {
                val status = executorManager.getStatus()
                val privileged = status.activeExecutor.id == "root" || status.activeExecutor.id == "shizuku"
                _state.update {
                    it.copy(
                        hasPrivilegedExecutor = privileged,
                        activeExecutorName = status.activeExecutor.displayName
                    )
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun toggleControl(
        toggle: ControlToggleType,
        onOpenSystemIntent: (Intent) -> Unit,
        onFeedbackMessage: ((String) -> Unit)? = null
    ) {
        val current = _state.value
        if (toggle == ControlToggleType.FLASHLIGHT) {
            toggleFlashlight(onFeedbackMessage)
            return
        }

        val currentEnabled = when (toggle) {
            ControlToggleType.WIFI -> current.wifiEnabled
            ControlToggleType.BLUETOOTH -> current.bluetoothEnabled
            ControlToggleType.MOBILE_DATA -> current.mobileDataEnabled
            ControlToggleType.FLASHLIGHT -> current.flashlightEnabled
        }

        scope.launch {
            val executor = executorManager.resolveExecutor()
            val privileged = executor.id == "root" || executor.id == "shizuku"
            val decision = ControlActionResolver.decideToggle(
                toggle = toggle,
                currentEnabled = currentEnabled,
                hasPrivilegedExecutor = privileged,
                sdkInt = Build.VERSION.SDK_INT
            )

            when (decision) {
                is ControlActionDecision.PrivilegedCommand -> {
                    // Actualización optimista inmediata para respuesta táctil nítida
                    applyOptimisticToggle(toggle, !currentEnabled)
                    val res = executor.executeControlAction(decision.action, decision.argument)
                    if (res is CommandResult.Failure) {
                        // Revertir y abrir panel del sistema como fallback si falló el privilegio
                        applyOptimisticToggle(toggle, currentEnabled)
                        if (res.missingPrivilege) {
                            val fallback = ControlActionResolver.decideToggle(
                                toggle = toggle,
                                currentEnabled = currentEnabled,
                                hasPrivilegedExecutor = false,
                                sdkInt = Build.VERSION.SDK_INT
                            )
                            if (fallback is ControlActionDecision.OpenSystemPanel) {
                                dispatchSystemPanel(fallback, onOpenSystemIntent)
                            }
                        } else {
                            mainHandler.post { onFeedbackMessage?.invoke(res.reason) }
                        }
                    } else {
                        mainHandler.post { refreshSettingsSnapshot() }
                    }
                }
                is ControlActionDecision.OpenSystemPanel -> {
                    dispatchSystemPanel(decision, onOpenSystemIntent)
                }
                else -> Unit
            }
        }
    }

    private fun dispatchSystemPanel(
        decision: ControlActionDecision.OpenSystemPanel,
        onOpenSystemIntent: (Intent) -> Unit
    ) {
        val pm = appContext.packageManager
        val primary = Intent(decision.primaryIntentAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = if (primary.resolveActivity(pm) != null || decision.fallbackIntentAction == null) {
            primary
        } else {
            Intent(decision.fallbackIntentAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        mainHandler.post { onOpenSystemIntent(resolved) }
    }

    private fun applyOptimisticToggle(toggle: ControlToggleType, enabled: Boolean) {
        _state.update { st ->
            when (toggle) {
                ControlToggleType.WIFI -> st.copy(wifiEnabled = enabled)
                ControlToggleType.BLUETOOTH -> st.copy(bluetoothEnabled = enabled)
                ControlToggleType.MOBILE_DATA -> st.copy(mobileDataEnabled = enabled)
                ControlToggleType.FLASHLIGHT -> st.copy(flashlightEnabled = enabled)
            }
        }
    }

    fun toggleFlashlight(onFeedbackMessage: ((String) -> Unit)? = null) {
        resolveTorchCameraIfNeeded()
        val camId = torchCameraId
        if (camId == null) {
            onFeedbackMessage?.invoke("Este dispositivo no tiene flash disponible.")
            return
        }
        val target = !_state.value.flashlightEnabled
        try {
            val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            cm?.setTorchMode(camId, target)
            _state.update { it.copy(flashlightAvailable = true, flashlightEnabled = target) }
        } catch (t: Throwable) {
            onFeedbackMessage?.invoke("No se pudo cambiar la linterna: ${t.message ?: "en uso por otra app"}")
        }
    }

    fun setBrightness(
        value: Int,
        commitPrivileged: Boolean,
        onNeedWriteSettingsPermission: () -> Unit
    ) {
        val clamped = value.coerceIn(0, 255)
        val canWrite = canWriteSettingsOverrideForTest ?: try {
            Settings.System.canWrite(appContext)
        } catch (_: Throwable) {
            false
        }
        val privileged = executorManager.hasPrivilegedExecutor
        val decision = ControlActionResolver.decideBrightnessChange(
            targetValue = clamped,
            hasPrivilegedExecutor = privileged,
            canWriteSettings = canWrite
        )
        when (decision) {
            is ControlActionDecision.PrivilegedCommand -> {
                _state.update { it.copy(brightnessValue = clamped) }
                if (commitPrivileged) {
                    scope.launch {
                        val exec = executorManager.resolveExecutor()
                        exec.executeControlAction(decision.action, decision.argument)
                    }
                }
            }
            is ControlActionDecision.DirectWriteSettings -> {
                _state.update { it.copy(brightnessValue = clamped, canWriteSettings = true) }
                try {
                    val cr = appContext.contentResolver
                    Settings.System.putInt(
                        cr,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    )
                    Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, clamped)
                } catch (_: Throwable) {
                }
            }
            ControlActionDecision.RequestWriteSettingsPermission -> {
                if (commitPrivileged) {
                    onNeedWriteSettingsPermission()
                }
            }
            else -> Unit
        }
    }

    fun setMediaVolume(value: Int) {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val clamped = value.coerceIn(0, maxVol)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
            _state.update { it.copy(volumeValue = clamped, volumeMax = maxVol) }
        } catch (_: Throwable) {
        }
    }

    fun mediaPrevious() {
        try {
            activeMediaController?.transportControls?.skipToPrevious()
        } catch (_: Throwable) {
        }
    }

    fun mediaPlayPause() {
        val ctrl = activeMediaController ?: return
        try {
            if (isPlayingState(ctrl.playbackState)) {
                ctrl.transportControls.pause()
            } else {
                ctrl.transportControls.play()
            }
        } catch (_: Throwable) {
        }
    }

    fun mediaNext() {
        try {
            activeMediaController?.transportControls?.skipToNext()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val KEY_MOBILE_DATA = "mobile_data"
        private const val KEY_ENABLED_NOTIFICATION_LISTENERS = "enabled_notification_listeners"

        private fun readGlobalInt(
            cr: android.content.ContentResolver,
            key: String,
            defaultValue: Int
        ): Int = try {
            Settings.Global.getInt(cr, key, defaultValue)
        } catch (_: Throwable) {
            defaultValue
        }

        private fun readSystemInt(
            cr: android.content.ContentResolver,
            key: String,
            defaultValue: Int
        ): Int = try {
            Settings.System.getInt(cr, key, defaultValue)
        } catch (_: Throwable) {
            defaultValue
        }

        fun readMobileDataEnabled(cr: android.content.ContentResolver): Boolean {
            return try {
                val primary = Settings.Global.getInt(cr, KEY_MOBILE_DATA, -1)
                if (primary != -1) return primary != 0
                val sim0 = Settings.Global.getInt(cr, "mobile_data0", -1)
                if (sim0 != -1) return sim0 != 0
                val sim1 = Settings.Global.getInt(cr, "mobile_data1", -1)
                if (sim1 != -1) return sim1 != 0
                false
            } catch (_: Throwable) {
                false
            }
        }
    }
}
