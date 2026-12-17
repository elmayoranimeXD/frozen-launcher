package com.example.privacy

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.R
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.showFrostThemed
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Autenticador nativo del sistema (v4c):
 * - Comprueba primero `KeyguardManager.isDeviceSecure`; si el dispositivo NO tiene bloqueo de
 *   pantalla (PIN, patrón, contraseña o biometría), avisa y bloquea la creación de candados.
 * - En Android 10+ (API 29+) usa `android.hardware.biometrics.BiometricPrompt` con huella,
 *   rostro y credencial del dispositivo (`BIOMETRIC_WEAK | DEVICE_CREDENTIAL`).
 * - En Android 8–9 (API 26–28) usa `KeyguardManager.createConfirmDeviceCredentialIntent`.
 */
class PrivacyAuthenticator(
    private val activity: AppCompatActivity
) {

    private var pendingLegacyCallback: ((Boolean, String?) -> Unit)? = null
    private var activeCancellation: CancellationSignal? = null

    private val legacyCredentialLauncher: ActivityResultLauncher<Intent> =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = pendingLegacyCallback
            pendingLegacyCallback = null
            if (result.resultCode == Activity.RESULT_OK) {
                cb?.invoke(true, null)
            } else {
                cb?.invoke(false, activity.getString(R.string.privacy_auth_cancelled))
            }
        }

    fun isDeviceLockConfigured(): Boolean = isDeviceLockConfigured(activity)

    fun showNoScreenLockDialog(theme: ResolvedFrostTheme) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.privacy_no_screen_lock_title)
            .setMessage(R.string.privacy_no_screen_lock_message)
            .setPositiveButton(R.string.privacy_no_screen_lock_open_settings) { _, _ ->
                try {
                    activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                } catch (_: Throwable) {
                    try {
                        activity.startActivity(Intent(Settings.ACTION_SETTINGS))
                    } catch (_: Throwable) {
                    }
                }
            }
            .setNegativeButton(R.string.close, null)
            .showFrostThemed(theme)
    }

    /**
     * Exige que el dispositivo tenga bloqueo de pantalla configurado antes de permitir bloquear algo.
     * Devuelve true si el dispositivo es seguro; false tras mostrar el aviso claro al usuario.
     */
    fun requireDeviceLockOrWarn(theme: ResolvedFrostTheme): Boolean {
        if (isDeviceLockConfigured()) return true
        showNoScreenLockDialog(theme)
        return false
    }

    fun authenticate(
        title: String,
        subtitle: String,
        theme: ResolvedFrostTheme,
        onSuccess: () -> Unit,
        onCancelledOrFailed: (String?) -> Unit = {}
    ) {
        if (!isDeviceLockConfigured()) {
            showNoScreenLockDialog(theme)
            onCancelledOrFailed(activity.getString(R.string.privacy_no_screen_lock_title))
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            authenticateWithBiometricPrompt(title, subtitle, onSuccess, onCancelledOrFailed)
        } else {
            authenticateWithKeyguardIntent(title, subtitle, onSuccess, onCancelledOrFailed)
        }
    }

    fun cancelActive() {
        activeCancellation?.cancel()
        activeCancellation = null
    }

    private fun authenticateWithBiometricPrompt(
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onCancelledOrFailed: (String?) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            authenticateWithKeyguardIntent(title, subtitle, onSuccess, onCancelledOrFailed)
            return
        }
        try {
            activeCancellation?.cancel()
            val cancellation = CancellationSignal()
            activeCancellation = cancellation

            val builder = BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setSubtitle(subtitle)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            }

            val prompt = builder.build()
            val executor = ContextCompat.getMainExecutor(activity)
            prompt.authenticate(
                cancellation,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        activeCancellation = null
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        activeCancellation = null
                        if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS ||
                            errorCode == BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT ||
                            errorCode == BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE
                        ) {
                            // Respaldo explícito a PIN/patrón/contraseña si el sensor biométrico falla
                            authenticateWithKeyguardIntent(title, subtitle, onSuccess, onCancelledOrFailed)
                        } else {
                            onCancelledOrFailed(errString?.toString())
                        }
                    }

                    override fun onAuthenticationFailed() {
                        // El diálogo del sistema sigue abierto para reintentar
                    }
                }
            )
        } catch (_: Throwable) {
            authenticateWithKeyguardIntent(title, subtitle, onSuccess, onCancelledOrFailed)
        }
    }

    @Suppress("DEPRECATION")
    private fun authenticateWithKeyguardIntent(
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onCancelledOrFailed: (String?) -> Unit
    ) {
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val intent = km?.createConfirmDeviceCredentialIntent(title, subtitle)
        if (intent == null) {
            onCancelledOrFailed(activity.getString(R.string.privacy_no_screen_lock_title))
            return
        }
        pendingLegacyCallback = { ok, msg ->
            if (ok) onSuccess() else onCancelledOrFailed(msg)
        }
        try {
            legacyCredentialLauncher.launch(intent)
        } catch (_: Throwable) {
            pendingLegacyCallback = null
            onCancelledOrFailed(activity.getString(R.string.privacy_auth_cancelled))
        }
    }

    companion object {
        fun isDeviceLockConfigured(context: Context): Boolean {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                ?: return false
            return km.isDeviceSecure
        }
    }
}
