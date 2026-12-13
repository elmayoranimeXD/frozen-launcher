package com.example.suspend

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.example.FrostLauncherApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Servicio de accesibilidad ligero basado exclusivamente en eventos (TYPE_WINDOW_STATE_CHANGED).
 * No lee contenido de pantalla ni realiza sondeo periódico.
 */
class FrostAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastForegroundPackage: String? = null

    override fun onCreate() {
        super.onCreate()
        (applicationContext as? FrostLauncherApp)?.screenStateMonitor?.ensureRegistered()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        (applicationContext as? FrostLauncherApp)?.screenStateMonitor?.ensureRegistered()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return
        }
        val newPkg = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return

        // Ignorar ventanas de teclados o UI de volumen/sistema transitorias si es necesario,
        // pero detectar el cambio real de aplicación principal.
        val previous = lastForegroundPackage
        if (newPkg == previous) return

        val app = applicationContext as? FrostLauncherApp ?: return
        lastForegroundPackage = newPkg

        serviceScope.launch {
            app.suspensionManager.onAppEnteredForeground(newPkg)
            if (previous != null && previous != packageName) {
                app.suspensionManager.onAppLeftForeground(previous, newPkg)
            }
        }
    }

    override fun onInterrupt() {
        // Nada bloqueante que limpiar
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, FrostAccessibilityService::class.java).flattenToString()
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
