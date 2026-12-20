package app.still.focus.service

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.still.focus.data.AppRepository
import app.still.focus.data.BlockReason
import app.still.focus.ui.LockActivity

/**
 * Single coordinator for live foreground session timing, instant blocking,
 * emergency pass expiration, and anti-tamper lock redirection.
 */
object GuardController {

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    var activePackage: String? = null
        private set

    @Volatile
    private var sessionAnchorElapsed: Long = 0L

    @Volatile
    private var isScreenInteractive: Boolean = true

    @Volatile
    private var lastBlockPackage: String? = null

    @Volatile
    private var lastBlockElapsed: Long = 0L

    @Volatile
    var onPassTickListener: ((packageName: String?, remainingMs: Long) -> Unit)? = null

    private var appContext: Context? = null
    private var accessibilityRef: StillAccessibilityService? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            val ctx = appContext ?: return
            val pkg = activePackage ?: run {
                onPassTickListener?.invoke(null, 0L)
                return
            }
            if (!isScreenInteractive) {
                commitAndClearSession(ctx)
                return
            }

            val repo = AppRepository.get(ctx)
            val item = repo.getGuardedAppItem(pkg)
            if (item == null) {
                // Rule removed during unlock window
                activePackage = null
                sessionAnchorElapsed = 0L
                onPassTickListener?.invoke(null, 0L)
                return
            }

            // Flush elapsed delta cleanly every second
            val now = SystemClock.elapsedRealtime()
            val delta = (now - sessionAnchorElapsed).coerceIn(0L, 60_000L)
            if (delta > 0L) {
                repo.addUsageMs(pkg, delta)
                sessionAnchorElapsed = now
            }

            val updated = repo.getGuardedAppItem(pkg) ?: return
            if (updated.isPassActive) {
                onPassTickListener?.invoke(pkg, updated.passRemainingMs)
            } else {
                onPassTickListener?.invoke(null, 0L)
            }

            if (updated.isLocked) {
                activePackage = null
                sessionAnchorElapsed = 0L
                onPassTickListener?.invoke(null, 0L)
                enforceBlock(ctx, pkg, updated.rule.appName, BlockReason.LIMIT_REACHED, incrementAttempt = false)
                return
            }

            handler.postDelayed(this, 1_000L)
        }
    }

    fun attachAccessibility(service: StillAccessibilityService?) {
        accessibilityRef = service
        if (service != null) appContext = service.applicationContext
    }

    fun onForegroundPackageChanged(context: Context, packageName: String) {
        val ctx = context.applicationContext
        appContext = ctx

        // Ignore our own lock screen & transient system overlays
        if (packageName == ctx.packageName) {
            commitAndClearSession(ctx)
            return
        }

        val repo = AppRepository.get(ctx)
        val item = repo.getGuardedAppItem(packageName)

        if (item == null) {
            commitAndClearSession(ctx)
            return
        }

        if (item.isLocked) {
            commitAndClearSession(ctx)
            enforceBlock(ctx, packageName, item.rule.appName, BlockReason.LIMIT_REACHED, incrementAttempt = true)
            return
        }

        // Start or continue session for this guarded app
        if (activePackage != packageName) {
            commitAndClearSession(ctx)
            activePackage = packageName
            sessionAnchorElapsed = SystemClock.elapsedRealtime()
            handler.removeCallbacks(tickRunnable)
            handler.postDelayed(tickRunnable, 1_000L)
        }
    }

    fun onScreenOff(context: Context) {
        isScreenInteractive = false
        commitAndClearSession(context.applicationContext)
    }

    fun onScreenOn(context: Context) {
        isScreenInteractive = true
        appContext = context.applicationContext
    }

    fun onEmergencyPassStarted(context: Context, packageName: String) {
        appContext = context.applicationContext
        OverlayBlocker.dismiss()
        activePackage = packageName
        sessionAnchorElapsed = SystemClock.elapsedRealtime()
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    fun commitAndClearSession(context: Context) {
        val pkg = activePackage ?: return
        val now = SystemClock.elapsedRealtime()
        val delta = (now - sessionAnchorElapsed).coerceIn(0L, 60_000L)
        if (delta > 0L && sessionAnchorElapsed > 0L) {
            AppRepository.get(context.applicationContext).addUsageMs(pkg, delta)
        }
        activePackage = null
        sessionAnchorElapsed = 0L
        handler.removeCallbacks(tickRunnable)
        onPassTickListener?.invoke(null, 0L)
    }

    fun enforceBlock(
        context: Context,
        targetPackage: String,
        targetAppName: String,
        reason: BlockReason,
        incrementAttempt: Boolean
    ) {
        val ctx = context.applicationContext
        appContext = ctx
        val now = SystemClock.elapsedRealtime()

        // Debounce rapid duplicate accessibility events within 1.2s
        if (lastBlockPackage == targetPackage && (now - lastBlockElapsed) < 1_200L) {
            return
        }
        lastBlockPackage = targetPackage
        lastBlockElapsed = now

        val repo = AppRepository.get(ctx)
        if (incrementAttempt && reason == BlockReason.LIMIT_REACHED) {
            repo.incrementBlockedAttempt(targetPackage)
        } else if (reason != BlockReason.LIMIT_REACHED) {
            repo.incrementProtectionAttempt()
        }

        // 1. Push the locked app or tamper settings screen out to Home quietly behind our message
        accessibilityRef?.performHomeAction()

        // 2. Show full, interactive, impossible-to-miss blocker overlay (never blank, zero BAL delay!)
        val shownOverlay = if (android.provider.Settings.canDrawOverlays(ctx)) {
            OverlayBlocker.showFullBlocker(ctx, targetPackage, targetAppName, reason)
        } else {
            false
        }

        // 3. Fallback to LockActivity only when overlay permission isn't granted
        if (!shownOverlay) {
            val intent = Intent(ctx, LockActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
                putExtra(LockActivity.EXTRA_PACKAGE_NAME, targetPackage)
                putExtra(LockActivity.EXTRA_APP_NAME, targetAppName)
                putExtra(LockActivity.EXTRA_REASON, reason.name)
            }
            runCatching { ctx.startActivity(intent) }
        }
    }

    fun goHome(context: Context) {
        val performed = accessibilityRef?.performHomeAction() ?: false
        if (!performed) {
            val home = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(home) }
        }
    }
}
