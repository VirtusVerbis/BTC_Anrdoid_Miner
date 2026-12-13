package com.btcminer.android.mining

import android.app.AlarmManager
import android.app.PendingIntent
import android.os.Build
import android.os.SystemClock
import com.btcminer.android.AppLog

/**
 * Schedules ELAPSED_REALTIME_WAKEUP alarms with exact scheduling when permitted (API 31+),
 * otherwise inexact, without throwing [SecurityException].
 */
object AlarmScheduleHelper {

    private const val LOG_TAG = "AlarmSchedule"

    @Volatile
    private var loggedExactAlarmDenied = false

    fun canScheduleExactAlarms(alarmManager: AlarmManager): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true
        }
        return alarmManager.canScheduleExactAlarms()
    }

    /** Pure decision for unit tests. */
    fun shouldUseExactScheduling(preferExact: Boolean, canScheduleExact: Boolean): Boolean =
        preferExact && canScheduleExact

    fun scheduleElapsedRealtimeWakeup(
        alarmManager: AlarmManager,
        triggerAtElapsed: Long,
        pending: PendingIntent,
        preferExact: Boolean,
    ) {
        val canExact = canScheduleExactAlarms(alarmManager)
        if (shouldUseExactScheduling(preferExact, canExact)) {
            try {
                scheduleExact(alarmManager, triggerAtElapsed, pending)
                return
            } catch (e: SecurityException) {
                logExactDeniedOnce(e)
            }
        }
        scheduleInexact(alarmManager, triggerAtElapsed, pending)
    }

    private fun scheduleExact(
        alarmManager: AlarmManager,
        triggerAtElapsed: Long,
        pending: PendingIntent,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAtElapsed,
                pending,
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            @Suppress("DEPRECATION")
            alarmManager.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pending)
        } else {
            alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pending)
        }
    }

    private fun scheduleInexact(
        alarmManager: AlarmManager,
        triggerAtElapsed: Long,
        pending: PendingIntent,
    ) {
        val trigger = triggerAtElapsed.coerceAtLeast(SystemClock.elapsedRealtime() + 1L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                trigger,
                pending,
            )
        } else {
            alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pending)
        }
    }

    private fun logExactDeniedOnce(e: SecurityException) {
        if (loggedExactAlarmDenied) return
        loggedExactAlarmDenied = true
        AppLog.e(LOG_TAG) { "Exact alarm denied, using inexact: ${e.message}" }
    }
}