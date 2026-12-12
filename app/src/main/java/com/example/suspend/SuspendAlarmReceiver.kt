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
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SUSPEND_APP) return
        val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: return
        val app = context.applicationContext as? FrostLauncherApp ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.suspensionManager.executeScheduledSuspend(pkg)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
