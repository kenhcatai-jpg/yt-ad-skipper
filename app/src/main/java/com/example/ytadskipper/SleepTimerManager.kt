package com.example.ytadskipper

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object SleepTimerManager {
    const val ACTION_SLEEP_TIMER_FIRED = "com.example.ytadskipper.ACTION_SLEEP_TIMER_FIRED"
    private const val REQUEST_CODE = 1001

    private fun buildPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, SleepTimerReceiver::class.java).apply {
            action = ACTION_SLEEP_TIMER_FIRED
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun startTimer(context: Context, minutes: Int): Long {
        val endTime = System.currentTimeMillis() + minutes * 60_000L
        Prefs.setSleepEndTime(context, endTime)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val pendingIntent = buildPendingIntent(context)
        if (alarmManager != null) {
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alarmManager.canScheduleExactAlarms()
            } else {
                true
            }
            if (canExact) {
                try {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        endTime,
                        pendingIntent
                    )
                } catch (_: SecurityException) {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        endTime,
                        pendingIntent
                    )
                }
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    endTime,
                    pendingIntent
                )
            }
        }
        YouTubeAdSkipperService.syncSleepTimerFromPrefs()
        return endTime
    }

    fun cancelTimer(context: Context) {
        Prefs.clearSleepEndTime(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        alarmManager?.cancel(buildPendingIntent(context))
        YouTubeAdSkipperService.syncSleepTimerFromPrefs()
    }
}
