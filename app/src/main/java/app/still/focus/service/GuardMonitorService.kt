package app.still.focus.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.still.focus.R
import app.still.focus.StillApp
import app.still.focus.data.AppRepository
import app.still.focus.ui.MainActivity
import app.still.focus.util.PermissionHelper
import app.still.focus.util.TimeFormat

/**
 * Dual-engine guard coordinator & automatic rescue service.
 *
 * - When AccessibilityService IS live-connected: runs invisibly with ZERO sticky notification.
 *   Only posts a quiet, swipeable one-time status alert once per day (or during a 5-min pass).
 * - When AccessibilityService is killed/crashed by MIUI/OEM: automatically takes over as a
 *   lightweight UsageStatsManager fallback watcher so locked apps STAY locked even if
 *   Accessibility dies! Once Accessibility reconnects, steps back silently.
 */
class GuardMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var runningFallback = false

    private val fallbackRunnable = object : Runnable {
        override fun run() {
            // If Accessibility reconnected, step back silently so there's zero stuck icon!
            if (GuardController.isAccessibilityConnected()) {
                stopFallbackAndExit()
                return
            }

            try {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm == null || pm.isInteractive) {
                    GuardController.attachContext(this@GuardMonitorService)
                    GuardController.checkCurrentForegroundNow(this@GuardMonitorService)
                }
            } catch (_: Throwable) {
            }

            handler.postDelayed(this, 1_800L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (GuardController.isAccessibilityConnected()) {
            maybePostOneTimeReadyNotice(this)
            stopFallbackAndExit()
            return START_NOT_STICKY
        }

        val repo = AppRepository.get(this)
        val focusActive = repo.getActiveFocusState().active && repo.getActiveFocusState().packages.isNotEmpty()
        if (repo.db.getAllRules().isEmpty() && !focusActive) {
            stopFallbackAndExit()
            return START_NOT_STICKY
        }

        // Start lightweight rescue foreground watcher so Android/MIUI won't leave locked apps unguarded
        startFallbackForeground()
        if (!runningFallback) {
            runningFallback = true
            handler.removeCallbacks(fallbackRunnable)
            handler.post(fallbackRunnable)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Schedule quick recovery heartbeat if an OEM task killer swipes the app away
        SystemEventReceiver.scheduleHeartbeatAlarm(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(fallbackRunnable)
        runningFallback = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startFallbackForeground() {
        val notification = buildNotification(
            context = this,
            title = "Still · Backup guard active",
            body = "Holding limits while App Guard restarts. Tap to open.",
            ongoing = false
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIF_FALLBACK_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_FALLBACK_ID, notification)
            }
        } catch (_: Throwable) {
            // Best effort if restricted by OS
        }
    }

    private fun stopFallbackAndExit() {
        handler.removeCallbacks(fallbackRunnable)
        runningFallback = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        stopSelf()
    }

    companion object {
        const val NOTIF_STATUS_ID = 1041
        const val NOTIF_PASS_ID = 1042
        const val NOTIF_FALLBACK_ID = 1043
        private const val KEY_LAST_NOTICE_DAY = "last_status_notice_day"

        /**
         * Smart starter:
         * - If Accessibility is live: zero sticky notification, just quiet one-time daily notice.
         * - If Accessibility is dead/crashed and rules exist: starts Engine 2 UsageStats rescue!
         */
        fun ensureRunning(context: Context) {
            val ctx = context.applicationContext
            if (GuardController.isAccessibilityConnected()) {
                maybePostOneTimeReadyNotice(ctx)
                return
            }
            val repo = AppRepository.get(ctx)
            val focusActive = repo.getActiveFocusState().active && repo.getActiveFocusState().packages.isNotEmpty()
            val rulesCount = repo.db.getAllRules().size
            if ((rulesCount > 0 || focusActive) && PermissionHelper.hasUsageAccess(ctx)) {
                runCatching {
                    ContextCompat.startForegroundService(ctx, Intent(ctx, GuardMonitorService::class.java))
                }
            }
        }

        fun maybePostOneTimeReadyNotice(context: Context) {
            val ctx = context.applicationContext
            if (!PermissionHelper.hasNotificationPermission(ctx)) return
            val repo = AppRepository.get(ctx)
            val rulesCount = repo.db.getAllRules().size
            if (rulesCount == 0 || !GuardController.isAccessibilityConnected()) return

            val today = repo.clock.getCurrentDayKey()
            val lastShownDay = repo.db.getMeta(KEY_LAST_NOTICE_DAY, "")
            if (lastShownDay == today) return

            repo.db.putMeta(KEY_LAST_NOTICE_DAY, today)
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val notification = buildNotification(
                ctx,
                title = "Still is guarding $rulesCount ${if (rulesCount == 1) "app" else "apps"}",
                body = "Running quietly in the background. You can swipe this away.",
                ongoing = false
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
            val notification = buildNotification(
                ctx,
                title = "$appName · 5-min pass active",
                body = "${TimeFormat.msCompactCountdown(passRemainingMs)} left before lock",
                ongoing = false
            )
            runCatching { nm.notify(NOTIF_PASS_ID, notification) }
        }

        private fun buildNotification(
            context: Context,
            title: String,
            body: String,
            ongoing: Boolean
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
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(pi)
                .build()
        }
    }
}
