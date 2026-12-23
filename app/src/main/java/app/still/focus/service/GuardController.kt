package app.still.focus.service

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import app.still.focus.data.AppRepository
import app.still.focus.data.BlockReason
import app.still.focus.ui.LockActivity

/**
 * Bulletproof coordinator for live foreground session timing, instant blocking,
 * active watchdog reconciliation (catches Recents / split-screen / PiP / unlock-into-app),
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
    private var lastBlockPackage: String? = null

    @Volatile
    private var lastBlockElapsed: Long = 0L

    @Volatile
    private var lastUsageStatsReconcileElapsed: Long = 0L

    @Volatile
    var onPassTickListener: ((packageName: String?, remainingMs: Long) -> Unit)? = null

    private var appContext: Context? = null
    private var accessibilityRef: StillAccessibilityService? = null

    private val sessionTickRunnable = object : Runnable {
        override fun run() {
            val ctx = appContext ?: return
            val pkg = activePackage ?: run {
                onPassTickListener?.invoke(null, 0L)
                return
            }
            if (!isDeviceInteractive(ctx)) {
                commitAndClearSession(ctx)
                return
            }

            // Verify the guarded app is still visible before ticking
            val repo = AppRepository.get(ctx)
            val item = repo.getGuardedAppItem(pkg)
            if (item == null) {
                activePackage = null
                sessionAnchorElapsed = 0L
                onPassTickListener?.invoke(null, 0L)
                return
            }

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

    /**
     * Lightweight 1.5s watchdog while screen is interactive:
     * Catches locked apps reopened via Recents, screen-unlock straight into app,
     * split-screen, pop-up view, Picture-in-Picture, or dropped Accessibility events.
     */
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            val ctx = appContext ?: return
            if (isDeviceInteractive(ctx)) {
                checkCurrentForegroundNow(ctx)
                handler.postDelayed(this, 2_500L)
            }
        }
    }

    fun isAccessibilityConnected(): Boolean = accessibilityRef != null

    fun attachAccessibility(service: StillAccessibilityService?) {
        accessibilityRef = service
        if (service != null) {
            appContext = service.applicationContext
            startWatchdog()
            checkCurrentForegroundNow(service.applicationContext)
        } else {
            handler.removeCallbacks(watchdogRunnable)
        }
    }

    fun attachContext(context: Context) {
        appContext = context.applicationContext
        if (isDeviceInteractive(context.applicationContext)) {
            startWatchdog()
        }
    }

    fun startWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
        handler.postDelayed(watchdogRunnable, 1_000L)
    }

    private fun isDeviceInteractive(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    /**
     * Actively checks what guarded/locked apps are currently visible on screen
     * (fullscreen, split-screen, pop-up, or PiP) using Accessibility windows + UsageStats fallback.
     */
    fun checkCurrentForegroundNow(context: Context) {
        val ctx = context.applicationContext
        if (!isDeviceInteractive(ctx)) return
        if (OverlayBlocker.isShowing()) return

        val repo = AppRepository.get(ctx)
        val focus = repo.getActiveFocusState()
        val rules = repo.db.getAllRules()
        if (rules.isEmpty() && !(focus.active && focus.packages.isNotEmpty())) return

        // Periodically reconcile with UsageStatsManager (every 30s) so real system totals never lag
        val nowElapsed = SystemClock.elapsedRealtime()
        if (rules.isNotEmpty() && !repo.clock.isTamperWarningActive() && (nowElapsed - lastUsageStatsReconcileElapsed) > 30_000L) {
            lastUsageStatsReconcileElapsed = nowElapsed
            val dayKey = repo.clock.getCurrentDayKey()
            repo.reconcileWithUsageStats(dayKey, rules.map { it.packageName }.toSet())
        }

        val guardedSet = rules.map { it.packageName }.toSet()
        val focusSet = if (focus.active) focus.packages else emptySet()

        // 1. Check all visible application windows (catches split-screen, floating windows, PiP!)
        val visiblePkgs = accessibilityRef?.getVisibleAppPackages() ?: emptySet()
        for (pkg in visiblePkgs) {
            if (pkg in focusSet && pkg != ctx.packageName) {
                commitAndClearSession(ctx)
                enforceBlock(ctx, pkg, resolveAppName(ctx, pkg), BlockReason.FOCUS_SESSION, incrementAttempt = false)
                return
            }
            if (pkg in guardedSet) {
                val item = repo.getGuardedAppItem(pkg) ?: continue
                if (item.isLocked) {
                    commitAndClearSession(ctx)
                    enforceBlock(ctx, pkg, item.rule.appName, BlockReason.LIMIT_REACHED, incrementAttempt = true)
                    return
                }
                if (activePackage != pkg) {
                    startSession(ctx, pkg)
                }
                return
            }
        }

        // 2. If Accessibility returned a non-guarded app, make sure session stops cleanly
        if (visiblePkgs.isNotEmpty() && activePackage != null && activePackage !in visiblePkgs) {
            commitAndClearSession(ctx)
            return
        }

        // 3. Fallback when Accessibility windows list is empty (or crashed/unbound by MIUI):
        // inspect recent UsageStats events AND update ongoing usage!
        if (visiblePkgs.isEmpty()) {
            val topPkg = queryMostRecentForegroundPackage(ctx)
            if (topPkg != null && topPkg in focusSet && topPkg != ctx.packageName) {
                commitAndClearSession(ctx)
                enforceBlock(ctx, topPkg, resolveAppName(ctx, topPkg), BlockReason.FOCUS_SESSION, incrementAttempt = false)
                return
            }
            if (topPkg != null && topPkg in guardedSet) {
                val item = repo.getGuardedAppItem(topPkg) ?: return
                if (item.isLocked) {
                    commitAndClearSession(ctx)
                    enforceBlock(ctx, topPkg, item.rule.appName, BlockReason.LIMIT_REACHED, incrementAttempt = true)
                } else if (activePackage != topPkg) {
                    startSession(ctx, topPkg)
                }
            } else if (topPkg != null && activePackage != null && activePackage != topPkg) {
                commitAndClearSession(ctx)
            }
        }
    }

    private fun resolveAppName(ctx: Context, packageName: String): String {
        val repo = AppRepository.get(ctx)
        repo.db.getRule(packageName)?.appName?.let { return it }
        return runCatching {
            val pm = ctx.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)
    }

    private fun queryMostRecentForegroundPackage(ctx: Context): String? {
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val end = System.currentTimeMillis()
        val start = end - 15_000L
        return try {
            val events = usm.queryEvents(start, end) ?: return null
            val ev = UsageEvents.Event()
            var lastPkg: String? = null
            var lastType = -1
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                if (ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    ev.eventType == UsageEvents.Event.ACTIVITY_PAUSED ||
                    ev.eventType == UsageEvents.Event.ACTIVITY_STOPPED
                ) {
                    lastPkg = ev.packageName
                    lastType = ev.eventType
                }
            }
            if (lastType == UsageEvents.Event.ACTIVITY_RESUMED) lastPkg else null
        } catch (_: Exception) {
            null
        }
    }

    fun onForegroundPackageChanged(context: Context, packageName: String) {
        val ctx = context.applicationContext
        appContext = ctx

        if (packageName == ctx.packageName) {
            commitAndClearSession(ctx)
            return
        }

        val repo = AppRepository.get(ctx)
        if (repo.isBlockedByFocus(packageName)) {
            commitAndClearSession(ctx)
            enforceBlock(ctx, packageName, resolveAppName(ctx, packageName), BlockReason.FOCUS_SESSION, incrementAttempt = false)
            return
        }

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

        if (activePackage != packageName) {
            startSession(ctx, packageName)
        }
    }

    /**
     * Ultra-fast guard check for TYPE_WINDOW_CONTENT_CHANGED events on a guarded app.
     * Immediately kills locked apps even if no window state transition fired.
     */
    fun onGuardedContentEvent(context: Context, packageName: String) {
        val ctx = context.applicationContext
        if (OverlayBlocker.isShowing()) return
        val repo = AppRepository.get(ctx)
        if (repo.isBlockedByFocus(packageName)) {
            commitAndClearSession(ctx)
            enforceBlock(ctx, packageName, resolveAppName(ctx, packageName), BlockReason.FOCUS_SESSION, incrementAttempt = false)
            return
        }

        val item = repo.getGuardedAppItem(packageName) ?: return
        if (item.isLocked) {
            commitAndClearSession(ctx)
            enforceBlock(ctx, packageName, item.rule.appName, BlockReason.LIMIT_REACHED, incrementAttempt = true)
        } else if (activePackage != packageName) {
            startSession(ctx, packageName)
        }
    }

    private fun startSession(ctx: Context, packageName: String) {
        commitAndClearSession(ctx)
        activePackage = packageName
        sessionAnchorElapsed = SystemClock.elapsedRealtime()
        handler.removeCallbacks(sessionTickRunnable)
        handler.postDelayed(sessionTickRunnable, 1_000L)
    }

    fun onScreenOff(context: Context) {
        handler.removeCallbacks(watchdogRunnable)
        commitAndClearSession(context.applicationContext)
        accessibilityRef?.resetLastPackage()
    }

    fun onScreenOn(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        accessibilityRef?.resetLastPackage()
        startWatchdog()
        // Immediately catch unlocking straight into a locked app
        handler.postDelayed({ checkCurrentForegroundNow(ctx) }, 350L)
    }

    fun onEmergencyPassStarted(context: Context, packageName: String) {
        val ctx = context.applicationContext
        appContext = ctx
        lastBlockElapsed = 0L
        lastBlockPackage = null
        startSession(ctx, packageName)
        startWatchdog()
    }

    fun onBlockerDismissed() {
        // Clear debounce so immediately re-opening a locked app re-triggers instantly!
        lastBlockElapsed = 0L
        lastBlockPackage = null
        accessibilityRef?.resetLastPackage()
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
        handler.removeCallbacks(sessionTickRunnable)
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

        // Only debounce rapid duplicate events while overlay is already up (or within 450ms)
        if (OverlayBlocker.isShowingFor(targetPackage)) {
            return
        }
        if (lastBlockPackage == targetPackage && (now - lastBlockElapsed) < 450L) {
            return
        }
        lastBlockPackage = targetPackage
        lastBlockElapsed = now

        // Reset Accessibility cache so re-opening the same app ALWAYS re-triggers blocking
        accessibilityRef?.resetLastPackage()

        val repo = AppRepository.get(ctx)
        if (incrementAttempt && reason == BlockReason.LIMIT_REACHED) {
            repo.incrementBlockedAttempt(targetPackage)
        } else if (reason != BlockReason.LIMIT_REACHED) {
            repo.incrementProtectionAttempt()
        }

        // 1. For Settings/Force Stop tamper dialogs, press BACK first to dismiss any modal dialog, then HOME
        if (reason != BlockReason.LIMIT_REACHED && reason != BlockReason.FOCUS_SESSION) {
            accessibilityRef?.performBackThenHome()
        } else {
            accessibilityRef?.performHomeAction()
        }

        // 2. Show full interactive overlay; if WindowManager fails on any OEM, fall back to LockActivity!
        val launchFallback = {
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

        if (android.provider.Settings.canDrawOverlays(ctx)) {
            OverlayBlocker.showFullBlocker(
                context = ctx,
                targetPackage = targetPackage,
                targetAppName = targetAppName,
                reason = reason,
                onFailed = { launchFallback() }
            )
        } else {
            launchFallback()
        }

        // Secondary verification: 650ms later, ensure the blocked app actually left the screen!
        if (reason == BlockReason.LIMIT_REACHED) {
            handler.postDelayed({
                val visible = accessibilityRef?.getVisibleAppPackages() ?: emptySet()
                if (targetPackage in visible && !OverlayBlocker.isShowing()) {
                    accessibilityRef?.performHomeAction()
                    if (android.provider.Settings.canDrawOverlays(ctx)) {
                        OverlayBlocker.showFullBlocker(ctx, targetPackage, targetAppName, reason) { launchFallback() }
                    } else {
                        launchFallback()
                    }
                }
            }, 650L)
        }
    }

    fun goHome(context: Context) {
        accessibilityRef?.resetLastPackage()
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
