package com.example.control

import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import com.example.exec.CommandExecutor

enum class ControlToggleType {
    WIFI,
    BLUETOOTH,
    MOBILE_DATA,
    FLASHLIGHT
}

data class MediaSessionSnapshot(
    val hasListenerAccess: Boolean = false,
    val hasActiveSession: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val packageName: String = "",
    val isPlaying: Boolean = false,
    val albumArt: Bitmap? = null,
    val canSkipPrevious: Boolean = true,
    val canSkipNext: Boolean = true
)

data class ControlPanelState(
    val wifiEnabled: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val mobileDataEnabled: Boolean = false,
    val flashlightEnabled: Boolean = false,
    val flashlightAvailable: Boolean = false,
    val brightnessValue: Int = 128,
    val volumeValue: Int = 7,
    val volumeMax: Int = 15,
    val hasPrivilegedExecutor: Boolean = false,
    val activeExecutorName: String = "",
    val canWriteSettings: Boolean = false,
    val media: MediaSessionSnapshot = MediaSessionSnapshot()
)

sealed class ControlActionDecision {
    data class PrivilegedCommand(
        val action: String,
        val argument: String
    ) : ControlActionDecision()

    data class OpenSystemPanel(
        val primaryIntentAction: String,
        val fallbackIntentAction: String? = null
    ) : ControlActionDecision()

    data class DirectWriteSettings(
        val brightness: Int
    ) : ControlActionDecision()

    data object RequestWriteSettingsPermission : ControlActionDecision()

    data class ToggleTorch(
        val targetEnabled: Boolean
    ) : ControlActionDecision()
}

/**
 * Lógica pura para decidir si cada control se ejecuta mediante Root/Shizuku
 * o abre el panel/ajuste correspondiente del sistema (sin dependencias de UI).
 */
object ControlActionResolver {

    fun decideToggle(
        toggle: ControlToggleType,
        currentEnabled: Boolean,
        hasPrivilegedExecutor: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): ControlActionDecision {
        if (toggle == ControlToggleType.FLASHLIGHT) {
            return ControlActionDecision.ToggleTorch(targetEnabled = !currentEnabled)
        }

        val targetArg = if (currentEnabled) "disable" else "enable"
        if (hasPrivilegedExecutor) {
            val cmdAction = when (toggle) {
                ControlToggleType.WIFI -> CommandExecutor.ACTION_CONTROL_WIFI
                ControlToggleType.MOBILE_DATA -> CommandExecutor.ACTION_CONTROL_DATA
                ControlToggleType.BLUETOOTH -> CommandExecutor.ACTION_CONTROL_BLUETOOTH
                ControlToggleType.FLASHLIGHT -> ""
            }
            return ControlActionDecision.PrivilegedCommand(
                action = cmdAction,
                argument = targetArg
            )
        }

        return when (toggle) {
            ControlToggleType.WIFI -> {
                if (sdkInt >= Build.VERSION_CODES.Q) {
                    ControlActionDecision.OpenSystemPanel(
                        primaryIntentAction = Settings.Panel.ACTION_INTERNET_CONNECTIVITY,
                        fallbackIntentAction = Settings.ACTION_WIFI_SETTINGS
                    )
                } else {
                    ControlActionDecision.OpenSystemPanel(
                        primaryIntentAction = Settings.ACTION_WIFI_SETTINGS,
                        fallbackIntentAction = Settings.ACTION_WIRELESS_SETTINGS
                    )
                }
            }
            ControlToggleType.MOBILE_DATA -> {
                if (sdkInt >= Build.VERSION_CODES.Q) {
                    ControlActionDecision.OpenSystemPanel(
                        primaryIntentAction = Settings.Panel.ACTION_INTERNET_CONNECTIVITY,
                        fallbackIntentAction = Settings.ACTION_DATA_ROAMING_SETTINGS
                    )
                } else {
                    ControlActionDecision.OpenSystemPanel(
                        primaryIntentAction = Settings.ACTION_DATA_ROAMING_SETTINGS,
                        fallbackIntentAction = Settings.ACTION_WIRELESS_SETTINGS
                    )
                }
            }
            ControlToggleType.BLUETOOTH -> ControlActionDecision.OpenSystemPanel(
                primaryIntentAction = Settings.ACTION_BLUETOOTH_SETTINGS,
                fallbackIntentAction = Settings.ACTION_SETTINGS
            )
            ControlToggleType.FLASHLIGHT -> ControlActionDecision.ToggleTorch(!currentEnabled)
        }
    }

    fun decideBrightnessChange(
        targetValue: Int,
        hasPrivilegedExecutor: Boolean,
        canWriteSettings: Boolean
    ): ControlActionDecision {
        val clamped = targetValue.coerceIn(0, 255)
        return when {
            hasPrivilegedExecutor -> ControlActionDecision.PrivilegedCommand(
                action = CommandExecutor.ACTION_CONTROL_BRIGHTNESS,
                argument = clamped.toString()
            )
            canWriteSettings -> ControlActionDecision.DirectWriteSettings(brightness = clamped)
            else -> ControlActionDecision.RequestWriteSettingsPermission
        }
    }
}
