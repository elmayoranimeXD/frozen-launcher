package com.example.suspend

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.example.crash.CrashReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Monitor dinámico de encendido/apagado de pantalla sin permisos adicionales ni cambios en Manifest.
 */
class ScreenStateMonitor(
    context: Context,
    private val suspensionManager: SuspensionManager,
    private val onScreenOffPrivacy: (() -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CrashReporter.coroutineExceptionHandler
    )
    private val registered = AtomicBoolean(false)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    onScreenOffPrivacy?.invoke()
                    scope.launch {
                        suspensionManager.onScreenOff()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    scope.launch {
                        suspensionManager.onScreenOn()
                    }
                }
            }
        }
    }

    fun ensureRegistered() {
        if (!registered.compareAndSet(false, true)) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        try {
            ContextCompat.registerReceiver(
                appContext,
                screenReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Throwable) {
            registered.set(false)
        }
    }

    fun unregister() {
        if (!registered.compareAndSet(true, false)) return
        try {
            appContext.unregisterReceiver(screenReceiver)
        } catch (_: Throwable) {
        }
    }
}
