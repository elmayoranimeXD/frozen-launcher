package com.example.control

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * NotificationListenerService mínimo usado exclusivamente como credencial de componente
 * para consultar sesiones multimedia activas mediante MediaSessionManager.
 *
 * PRIVACIDAD: jamás lee, almacena ni procesa el contenido de ninguna notificación.
 */
class FrostMediaSessionListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Intencionadamente vacío: nunca procesamos notificaciones.
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Intencionadamente vacío: nunca procesamos notificaciones.
    }

    companion object {
        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, FrostMediaSessionListenerService::class.java)

        fun isAccessGranted(context: Context): Boolean {
            return try {
                val flat = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                if (flat.isBlank()) return false
                val target = componentName(context)
                val targetFull = target.flattenToString()
                val targetShort = target.flattenToShortString()
                flat.split(':').any { token ->
                    val clean = token.trim()
                    clean == targetFull || clean == targetShort ||
                        ComponentName.unflattenFromString(clean) == target
                }
            } catch (_: Throwable) {
                false
            }
        }
    }
}
