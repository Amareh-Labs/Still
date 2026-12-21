package app.still.focus.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.still.focus.data.AppRepository
import java.util.Calendar

class SystemEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val repo = AppRepository.get(context)

        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                repo.clock.getCurrentDayKey()
                scheduleDailyResetAlarm(context)
                GuardMonitorService.ensureRunning(context)
            }
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED -> {
                repo.clock.onSystemClockChanged()
                repo.clock.getCurrentDayKey()
                scheduleDailyResetAlarm(context)
            }
            ACTION_DAILY_RESET -> {
                repo.clock.getCurrentDayKey()
                scheduleDailyResetAlarm(context)
            }
            ACTION_GUARD_HEARTBEAT -> {
                // Keep Engine 2 alive only if Accessibility was killed/crashed by MIUI/OEM
                if (!GuardController.isAccessibilityConnected()) {
                    GuardMonitorService.ensureRunning(context)
                }
                scheduleHeartbeatAlarm(context)
            }
        }
    }

    companion object {
        const val ACTION_DAILY_RESET = "app.still.focus.ACTION_DAILY_RESET"
        const val ACTION_GUARD_HEARTBEAT = "app.still.focus.ACTION_GUARD_HEARTBEAT"

        fun scheduleHeartbeatAlarm(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, SystemEventReceiver::class.java).apply {
                action = ACTION_GUARD_HEARTBEAT
            }
            val pi = PendingIntent.getBroadcast(
                context,
                9022,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val triggerAt = System.currentTimeMillis() + (2L * 60L * 1000L)
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } catch (_: Exception) {
                am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        }

        fun scheduleDailyResetAlarm(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val repo = AppRepository.get(context)
            val resetH = repo.clock.getResetHour()
            val resetM = repo.clock.getResetMinute()

            val next = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, resetH)
                set(Calendar.MINUTE, resetM)
                set(Calendar.SECOND, 5)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }

            val intent = Intent(context, SystemEventReceiver::class.java).apply {
                action = ACTION_DAILY_RESET
            }
            val pi = PendingIntent.getBroadcast(
                context,
                9011,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.timeInMillis, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.timeInMillis, pi)
                }
            } catch (_: Exception) {
                am.set(AlarmManager.RTC_WAKEUP, next.timeInMillis, pi)
            }
        }
    }
}
