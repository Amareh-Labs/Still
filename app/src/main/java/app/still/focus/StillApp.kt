package app.still.focus

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import app.still.focus.data.AppRepository
import app.still.focus.service.GuardMonitorService
import app.still.focus.service.SystemEventReceiver

class StillApp : Application() {

    override fun onCreate() {
        super.onCreate()
        applySavedTheme()
        createNotificationChannels()
        SystemEventReceiver.scheduleDailyResetAlarm(this)
        SystemEventReceiver.scheduleHeartbeatAlarm(this)
        GuardMonitorService.maybePostOneTimeReadyNotice(this)
    }

    private fun applySavedTheme() {
        val mode = AppRepository.get(this).db.getMetaInt(
            KEY_THEME_MODE,
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        )
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return

            val guardChannel = NotificationChannel(
                CHANNEL_GUARD,
                "Shield Status",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Quiet, dismissible status updates and 5-minute pass timer."
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }

            val alertChannel = NotificationChannel(
                CHANNEL_ALERTS,
                "Limit Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifies when a 5-minute pass is ending or a rule resets."
                setShowBadge(true)
            }

            nm.createNotificationChannel(guardChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    companion object {
        const val CHANNEL_GUARD = "still_guard"
        const val CHANNEL_ALERTS = "still_alerts"
        const val KEY_THEME_MODE = "theme_mode"
    }
}
