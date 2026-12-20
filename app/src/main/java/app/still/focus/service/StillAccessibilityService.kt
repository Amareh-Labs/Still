package app.still.focus.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.still.focus.data.AppRepository
import app.still.focus.data.BlockReason
import app.still.focus.util.PermissionHelper

/**
 * Real-time foreground detector and anti-tamper guard.
 *
 * 1. Detects app switches instantaneously with minimal battery overhead and zero stuck notification.
 * 2. Protects Still's App Info/Uninstall screen, Device Admin deactivation,
 *    Accessibility toggle, and Date & Time settings while Shield is locked.
 */
class StillAccessibilityService : AccessibilityService() {

    private var lastReportedPackage: String? = null
    private var lastContentCheckElapsed: Long = 0L
    private var receiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> GuardController.onScreenOff(context)
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> GuardController.onScreenOn(context)
            }
        }
    }

    private val settingsPackages = setOf(
        "com.android.settings",
        "com.google.android.settings",
        "com.samsung.android.settings",
        "com.miui.securitycenter",
        "com.samsung.android.lool",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.coloros.safecenter",
        "com.vivo.permissionmanager",
        "com.huawei.systemmanager"
    )

    private val ignorePackages = setOf(
        "com.android.systemui",
        "android",
        "com.google.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.touchtype.swiftkey",
        "com.android.inputmethod.latin"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            registerReceiver(screenReceiver, filter)
            receiverRegistered = true
        }
        GuardController.onPassTickListener = { pkg, rem ->
            GuardMonitorService.updatePassNotification(this, pkg, rem)
        }
        GuardController.attachAccessibility(this)
        GuardMonitorService.maybePostOneTimeReadyNotice(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString() ?: return
        if (pkg in ignorePackages) return

        // Always keep Screen/IME noise out of session tracking
        val eventType = event.eventType

        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val className = event.className?.toString() ?: ""

            // Ignore our own LockActivity and main app UI from triggering self-blocks
            if (pkg == packageName) {
                lastReportedPackage = pkg
                GuardController.onForegroundPackageChanged(this, pkg)
                return
            }

            // Anti-tamper check for Settings & package installer
            if (pkg in settingsPackages) {
                val tamperReason = checkTamperAttempt(pkg, className)
                if (tamperReason != null) {
                    GuardController.enforceBlock(
                        context = this,
                        targetPackage = pkg,
                        targetAppName = "Still Shield",
                        reason = tamperReason,
                        incrementAttempt = false
                    )
                    return
                }
            }

            // ALWAYS forward to GuardController (never let stale lastReportedPackage skip blocking!)
            lastReportedPackage = pkg
            GuardController.onForegroundPackageChanged(this, pkg)
        } else if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (pkg in settingsPackages) {
                if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                    val tamperReason = checkTamperAttempt(pkg, event.className?.toString() ?: "")
                    if (tamperReason != null) {
                        GuardController.enforceBlock(
                            context = this,
                            targetPackage = pkg,
                            targetAppName = "Still Shield",
                            reason = tamperReason,
                            incrementAttempt = false
                        )
                        return
                    }
                }
            } else if (pkg != packageName && (now - lastContentCheckElapsed) > 350L) {
                // Fast check for guarded/locked apps even if no window state change fired
                lastContentCheckElapsed = now
                GuardController.onGuardedContentEvent(this, pkg)
            }
        }
    }

    override fun onInterrupt() {
        GuardController.commitAndClearSession(this)
    }

    override fun onDestroy() {
        GuardController.commitAndClearSession(this)
        GuardController.onPassTickListener = null
        GuardController.attachAccessibility(null)
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        super.onDestroy()
    }

    fun performHomeAction(): Boolean {
        return runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }.getOrDefault(false)
    }

    fun resetLastPackage() {
        lastReportedPackage = null
    }

    /**
     * Returns all visible application packages across fullscreen, split-screen,
     * pop-up view, and Picture-in-Picture windows.
     */
    fun getVisibleAppPackages(): Set<String> {
        val result = linkedSetOf<String>()
        try {
            val activePkg = rootInActiveWindow?.packageName?.toString()
            if (!activePkg.isNullOrBlank() && activePkg !in ignorePackages) {
                result.add(activePkg)
            }
        } catch (_: Exception) {}

        try {
            val winList = windows
            if (winList != null) {
                for (w in winList) {
                    if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                        val pkg = w.root?.packageName?.toString()
                        if (!pkg.isNullOrBlank() && pkg !in ignorePackages) {
                            result.add(pkg)
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return result
    }

    private fun checkTamperAttempt(pkg: String, className: String): BlockReason? {
        val repo = AppRepository.get(this)
        val state = repo.getShieldState()

        // Never block Settings during initial setup or during a legitimate post-cool-off unlock window
        if (!state.isProtectionLocked) return null
        if (!state.onboardingDone && !PermissionHelper.allCoreGuardsReady(this)) return null
        if (!repo.isShieldActivelyGuarding()) return null

        val lowerClass = className.lowercase()

        // 1. Date & Time settings protection
        if (state.blockDateTime && (
                lowerClass.contains("datetime") ||
                    lowerClass.contains("dateandtime") ||
                    lowerClass.contains("zonesettings") ||
                    lowerClass.contains("timepicker") ||
                    lowerClass.contains("datepicker")
                )
        ) {
            return BlockReason.TAMPER_DATE_TIME
        }

        if (!state.blockSettings) return null

        // Collect bounded window text snapshot (fast & safe against deep hierarchies)
        val root = rootInActiveWindow ?: return null
        val textBag = StringBuilder(512)
        try {
            collectText(root, textBag, 0, 55)
        } finally {
            // Note: on API 33+ recycle() is a no-op; safe to guard
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
        }
        val text = textBag.toString().lowercase()
        if (text.isBlank()) return null

        // 2. Date & Time fallback by screen title (for Android 13/14/Samsung Settings)
        if (state.blockDateTime &&
            (text.contains("set time automatically") ||
                text.contains("automatic date & time") ||
                text.contains("use network-provided time") ||
                text.contains("date and time") && text.contains("time zone"))
        ) {
            return BlockReason.TAMPER_DATE_TIME
        }

        val mentionsStill = text.contains("still focus") ||
            text.contains("still guard") ||
            text.contains("app.still.focus") ||
            (text.contains("still") && (
                text.contains("uninstall") ||
                    text.contains("force stop") ||
                    text.contains("deactivate") ||
                    text.contains("clear storage") ||
                    text.contains("clear data") ||
                    text.contains("device admin") ||
                    text.contains("accessibility")
                ))

        if (!mentionsStill) return null

        // 3. Package installer uninstall dialog
        if (pkg.contains("packageinstaller") &&
            (text.contains("uninstall") || text.contains("delete") || text.contains("remove"))
        ) {
            return BlockReason.TAMPER_APP_INFO
        }

        // 4. Device Admin deactivation screen
        if (lowerClass.contains("deviceadmin") ||
            (text.contains("device admin") && text.contains("deactivate")) ||
            (text.contains("still") && text.contains("deactivate this device admin"))
        ) {
            return BlockReason.TAMPER_DEVICE_ADMIN
        }

        // 5. Accessibility disable toggle for Still
        if (lowerClass.contains("accessibility") ||
            (text.contains("use still") && (text.contains("stop") || text.contains("turn off") || text.contains("shortcut"))) ||
            (text.contains("still guard") && text.contains("accessibility"))
        ) {
            return BlockReason.TAMPER_ACCESSIBILITY
        }

        // 6. Still's App Info / Force Stop / Storage clear / Uninstall screen
        if ((text.contains("app info") || lowerClass.contains("installedappdetails") || lowerClass.contains("spaactivity")) &&
            (text.contains("uninstall") || text.contains("force stop") || text.contains("clear storage") || text.contains("clear data"))
        ) {
            return BlockReason.TAMPER_APP_INFO
        }

        return null
    }

    private fun collectText(
        node: AccessibilityNodeInfo?,
        out: StringBuilder,
        depth: Int,
        maxNodes: Int
    ) {
        if (node == null || depth > 7 || out.length > 1800) return
        val t = node.text
        if (!t.isNullOrBlank()) {
            out.append(t).append(' ')
        }
        val d = node.contentDescription
        if (!d.isNullOrBlank() && d != t) {
            out.append(d).append(' ')
        }
        val count = minOf(node.childCount, 24)
        for (i in 0 until count) {
            if (out.length > 1800) break
            val child = node.getChild(i) ?: continue
            try {
                collectText(child, out, depth + 1, maxNodes)
            } finally {
                @Suppress("DEPRECATION")
                runCatching { child.recycle() }
            }
        }
    }
}
