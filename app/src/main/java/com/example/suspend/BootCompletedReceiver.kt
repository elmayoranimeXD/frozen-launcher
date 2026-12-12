package com.example.suspend

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.FrostLauncherApp
import com.example.crash.CrashReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        val app = context.applicationContext as? FrostLauncherApp ?: return
        if (CrashReporter.isSafeModeActive) {
            CrashReporter.recordAction("BootCompleted omitido en modo seguro")
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO + CrashReporter.coroutineExceptionHandler).launch {
            try {
                app.appPackageMonitor.syncAllApps()
                app.suspensionManager.restoreAfterBoot()
            } finally {
                pendingResult.finish()
            }
        }
    }
}
