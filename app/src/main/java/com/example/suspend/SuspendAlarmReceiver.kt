package com.example.suspend

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.FrostLauncherApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SuspendAlarmReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_SUSPEND_APP = "com.example.action.SUSPEND_APP_ALARM"
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
        const val ACTION_SUSPEND_SCREEN_OFF = "com.example.action.SUSPEND_SCREEN_OFF_ALARM"
        const val EXTRA_SCREEN_OFF_TOKEN = "extra_screen_off_token"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? FrostLauncherApp ?: return
        when (intent.action) {
            ACTION_SUSPEND_APP -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: return
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        app.suspensionManager.executeScheduledSuspend(pkg)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
            ACTION_SUSPEND_SCREEN_OFF -> {
                val token = intent.getLongExtra(EXTRA_SCREEN_OFF_TOKEN, -1L)
                if (token < 0L) return
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        app.suspensionManager.executeScreenOffSuspend(expectedGen = token)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
