package app.still.focus.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.still.focus.R
import app.still.focus.StillApp
import app.still.focus.data.AppRepository
import app.still.focus.ui.MainActivity
import app.still.focus.util.PermissionHelper
import app.still.focus.util.TimeFormat

/**
 * Quiet, non-sticky notification coordinator.
 *
 * Still's real background enforcement runs inside the OS-bound AccessibilityService
 * (zero permanent status-bar icon). Notifications are dismissible (swipeable) and
 * only appear once per day or while a 5-minute emergency pass is actively ticking.
 */
class GuardMonitorService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        maybePostOneTimeReadyNotice(this)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val NOTIF_STATUS_ID = 1041
        const val NOTIF_PASS_ID = 1042
        private const val KEY_LAST_NOTICE_DAY = "last_status_notice_day"

        /**
         * Keeps guard wiring tidy without leaving a sticky notification in the status bar.
         */
        fun ensureRunning(context: Context) {
            maybePostOneTimeReadyNotice(context)
        }

        /**
         * Posts a single, swipeable status alert at most once per day when guarding is active.
         */
        fun maybePostOneTimeReadyNotice(context: Context) {
            val ctx = context.applicationContext
            if (!PermissionHelper.hasNotificationPermission(ctx)) return
            val repo = AppRepository.get(ctx)
            val rulesCount = repo.db.getAllRules().size
            if (rulesCount == 0 || !PermissionHelper.hasAccessibility(ctx)) return

            val today = repo.clock.getCurrentDayKey()
            val lastShownDay = repo.db.getMeta(KEY_LAST_NOTICE_DAY, "")
            if (lastShownDay == today) return

            repo.db.putMeta(KEY_LAST_NOTICE_DAY, today)
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val notification = buildDismissibleNotification(
                ctx,
                title = "Still is guarding $rulesCount ${if (rulesCount == 1) "app" else "apps"}",
                body = "Running quietly in the background. You can swipe this away."
            )
            runCatching { nm.notify(NOTIF_STATUS_ID, notification) }
        }

        fun updatePassNotification(context: Context, passPackage: String?, passRemainingMs: Long) {
            val ctx = context.applicationContext
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (passPackage == null || passRemainingMs <= 0L) {
                runCatching { nm.cancel(NOTIF_PASS_ID) }
                return
            }
            if (!PermissionHelper.hasNotificationPermission(ctx)) return
            val appName = AppRepository.get(ctx).db.getRule(passPackage)?.appName ?: "App"
            val notification = buildDismissibleNotification(
                ctx,
                title = "$appName · 5-min pass active",
                body = "${TimeFormat.msCompactCountdown(passRemainingMs)} left before lock"
            )
            runCatching { nm.notify(NOTIF_PASS_ID, notification) }
        }

        private fun buildDismissibleNotification(
            context: Context,
            title: String,
            body: String
        ): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(context, StillApp.CHANNEL_GUARD)
                .setSmallIcon(R.drawable.ic_still_notif)
                .setContentTitle(title)
                .setContentText(body)
                .setOngoing(false)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(pi)
                .build()
        }
    }
}
