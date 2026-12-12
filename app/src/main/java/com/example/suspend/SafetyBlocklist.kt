package com.example.suspend

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager

/**
 * Lista de bloqueo estricta de paquetes críticos que NUNCA pueden suspenderse.
 */
class SafetyBlocklist(private val context: Context) {

    private val staticCriticalPackages: Map<String, String> = mapOf(
        context.packageName to "Frost Launcher (este launcher)",
        "com.android.systemui" to "SystemUI (barra de estado y navegación)",
        "com.android.settings" to "Ajustes del sistema",
        "android" to "Framework de Android",
        "com.android.phone" to "Servicios telefónicos",
        "com.android.providers.telephony" to "Proveedor de telefonía",
        "com.android.server.telecom" to "Gestor de llamadas",
        "moe.shizuku.privileged.api" to "Shizuku",
        "com.topjohnwu.magisk" to "Magisk",
        "io.github.vvb2060.magisk" to "Magisk Alpha",
        "io.github.huskydg.magisk" to "Kitsune Mask",
        "me.weishu.kernelsu" to "KernelSU",
        "me.bmax.apatch" to "APatch",
        "eu.chainfire.supersu" to "SuperSU",
        "com.noshufou.android.su" to "Superuser",
        "com.koushikdutta.superuser" to "Superuser"
    )

    fun getDynamicBlocklist(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map.putAll(staticCriticalPackages)

        // Teclado activo y teclados habilitados
        try {
            val defaultIme = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            )
            ComponentName.unflattenFromString(defaultIme ?: "")?.packageName?.let { pkg ->
                map[pkg] = "Teclado activo"
            }
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.forEach { info ->
                map.putIfAbsent(info.packageName, "Teclado habilitado")
            }
        } catch (_: Throwable) {
        }

        // Marcador predeterminado
        try {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            telecom?.defaultDialerPackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                map[pkg] = "App de teléfono / marcador"
            }
        } catch (_: Throwable) {
        }

        // App de SMS predeterminada
        try {
            Telephony.Sms.getDefaultSmsPackage(context)?.takeIf { it.isNotBlank() }?.let { pkg ->
                map[pkg] = "App de SMS predeterminada"
            }
        } catch (_: Throwable) {
        }

        return map
    }

    fun isProtected(packageName: String): Boolean {
        return getDynamicBlocklist().containsKey(packageName)
    }

    fun getReason(packageName: String): String? {
        return getDynamicBlocklist()[packageName]
    }
}
