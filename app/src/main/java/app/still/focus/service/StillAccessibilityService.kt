package app.still.focus.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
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
            try {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> GuardController.onScreenOff(context)
                    Intent.ACTION_SCREEN_ON,
                    Intent.ACTION_USER_PRESENT -> GuardController.onScreenOn(context)
                }
            } catch (_: Throwable) {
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
        // CRITICAL: Attach FIRST before any optional setup so the guard & watchdog ALWAYS start!
        GuardController.onPassTickListener = { pkg, rem ->
            runCatching { GuardMonitorService.updatePassNotification(this, pkg, rem) }
        }
        GuardController.attachAccessibility(this)

        // Android 14 (API 34) requires explicit RECEIVER_NOT_EXPORTED flag to avoid SecurityException!
        if (!receiverRegistered) {
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                ContextCompat.registerReceiver(
                    this,
                    screenReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                receiverRegistered = true
            }
        }

        runCatching { GuardMonitorService.maybePostOneTimeReadyNotice(this) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            event ?: return
            // Ensure GuardController always holds a live reference to this service
            if (!GuardController.isAccessibilityConnected()) {
                GuardController.attachAccessibility(this)
            }

            val pkg = event.packageName?.toString() ?: return
            if (pkg in ignorePackages) return

            val eventType = event.eventType

            if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                val className = event.className?.toString() ?: ""

                if (pkg == packageName) {
                    lastReportedPackage = pkg
                    GuardController.onForegroundPackageChanged(this, pkg)
                    return
                }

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

                lastReportedPackage = pkg
                GuardController.onForegroundPackageChanged(this, pkg)
            } else if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
            ) {
                val now = SystemClock.elapsedRealtime()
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
                } else if (pkg != packageName && (now - lastContentCheckElapsed) > 300L) {
                    lastContentCheckElapsed = now
                    GuardController.onGuardedContentEvent(this, pkg)
                }
            }
        } catch (_: Throwable) {
            // Never allow any transient OS Accessibility quirk to tear down the guard service
        }
    }

    override fun onInterrupt() {
        runCatching { GuardController.commitAndClearSession(this) }
    }

    override fun onDestroy() {
        runCatching { GuardController.commitAndClearSession(this) }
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

    fun getVisibleAppPackages(): Set<String> {
        val result = linkedSetOf<String>()
        try {
            val activeNode = rootInActiveWindow
            if (activeNode != null) {
                try {
                    val activePkg = activeNode.packageName?.toString()
                    if (!activePkg.isNullOrBlank() && activePkg !in ignorePackages) {
                        result.add(activePkg)
                    }
                } finally {
                    @Suppress("DEPRECATION")
                    runCatching { activeNode.recycle() }
                }
            }
        } catch (_: Throwable) {}

        try {
            val winList = windows
            if (winList != null) {
                for (w in winList) {
                    if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        val node = runCatching { w.root }.getOrNull()
                        if (node != null) {
                            try {
                                val pkg = node.packageName?.toString()
                                if (!pkg.isNullOrBlank() && pkg !in ignorePackages) {
                                    result.add(pkg)
                                }
                            } finally {
                                @Suppress("DEPRECATION")
                                runCatching { node.recycle() }
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {}
        return result
    }

    private fun checkTamperAttempt(pkg: String, className: String): BlockReason? {
        val repo = AppRepository.get(this)
        val state = repo.getShieldState()

        if (!state.isProtectionLocked) return null
        if (!state.onboardingDone && !PermissionHelper.allCoreGuardsReady(this)) return null
        if (!repo.isShieldActivelyGuarding()) return null

        val lowerClass = className.lowercase()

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

        val root = rootInActiveWindow ?: return null
        val textBag = StringBuilder(512)
        try {
            collectText(root, textBag, 0)
        } finally {
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
        }
        val text = textBag.toString().lowercase()
        if (text.isBlank()) return null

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

        if (pkg.contains("packageinstaller") &&
            (text.contains("uninstall") || text.contains("delete") || text.contains("remove"))
        ) {
            return BlockReason.TAMPER_APP_INFO
        }

        if (lowerClass.contains("deviceadmin") ||
            (text.contains("device admin") && text.contains("deactivate")) ||
            (text.contains("still") && text.contains("deactivate this device admin"))
        ) {
            return BlockReason.TAMPER_DEVICE_ADMIN
        }

        if (lowerClass.contains("accessibility") ||
            (text.contains("use still") && (text.contains("stop") || text.contains("turn off") || text.contains("shortcut"))) ||
            (text.contains("still guard") && text.contains("accessibility"))
        ) {
            return BlockReason.TAMPER_ACCESSIBILITY
        }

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
        depth: Int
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
                collectText(child, out, depth + 1)
            } finally {
                @Suppress("DEPRECATION")
                runCatching { child.recycle() }
            }
        }
    }
}
