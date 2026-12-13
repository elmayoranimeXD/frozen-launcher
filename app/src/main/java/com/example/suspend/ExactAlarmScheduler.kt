package com.example.suspend

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

class ExactAlarmScheduler(private val context: Context) {

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun canScheduleExact(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
    }

    fun scheduleSuspend(packageName: String, triggerAtMillis: Long) {
        val pi = buildPendingIntent(packageName)
        if (canScheduleExact()) {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pi
            )
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pi
            )
        }
    }

    fun cancel(packageName: String) {
        val pi = buildPendingIntent(packageName)
        alarmManager.cancel(pi)
        pi.cancel()
    }

    companion object {
        private const val REQ_CODE_SCREEN_OFF = -77101
    }

    fun scheduleScreenOffSuspend(triggerAtMillis: Long, token: Long) {
        val pi = buildScreenOffPendingIntent(token)
        if (canScheduleExact()) {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pi
            )
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pi
            )
        }
    }

    fun cancelScreenOffSuspend() {
        val pi = buildScreenOffPendingIntent(0L)
        alarmManager.cancel(pi)
        pi.cancel()
    }

    private fun buildPendingIntent(packageName: String): PendingIntent {
        val intent = Intent(context, SuspendAlarmReceiver::class.java).apply {
            action = SuspendAlarmReceiver.ACTION_SUSPEND_APP
            putExtra(SuspendAlarmReceiver.EXTRA_PACKAGE_NAME, packageName)
        }
        val requestCode = packageName.hashCode()
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildScreenOffPendingIntent(token: Long): PendingIntent {
        val intent = Intent(context, SuspendAlarmReceiver::class.java).apply {
            action = SuspendAlarmReceiver.ACTION_SUSPEND_SCREEN_OFF
            putExtra(SuspendAlarmReceiver.EXTRA_SCREEN_OFF_TOKEN, token)
        }
        return PendingIntent.getBroadcast(
            context,
            REQ_CODE_SCREEN_OFF,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
