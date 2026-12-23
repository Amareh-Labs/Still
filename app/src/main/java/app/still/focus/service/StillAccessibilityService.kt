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
    private var lastTamperCandidateElapsed: Long = 0L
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
        "com.samsung.android.lool",
        "com.miui.securitycenter",
        "com.miui.appmanager",
        "com.miui.cleanmaster",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.coloros.safecenter",
        "com.coloros.settings",
        "com.oplus.safecenter",
        "com.oneplus.settings",
        "com.oppo.settings",
        "com.vivo.permissionmanager",
        "com.vivo.settings",
        "com.huawei.systemmanager",
        "com.huawei.settings",
        "com.hihonor.systemmanager"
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

    fun performBackThenHome(): Boolean {
        runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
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

        // 1. Date & Time settings (English & Persian)
        if (state.blockDateTime && (
                text.contains("set time automatically") ||
                    text.contains("automatic date & time") ||
                    text.contains("use network-provided time") ||
                    (text.contains("date and time") && text.contains("time zone")) ||
                    (text.contains("تاریخ و زمان") && (text.contains("خودکار") || text.contains("منطقه زمانی")))
                )
        ) {
            return BlockReason.TAMPER_DATE_TIME
        }

        // 2. Immediate catch for Force Stop confirmation dialog (even if app name scrolled off!)
        val isForceStopConfirm =
            text.contains("if you force stop") ||
                text.contains("force stop?") ||
                text.contains("may misbehave") ||
                text.contains("اگر برنامه را") && text.contains("توقف") ||
                text.contains("ممکن است دچار اختلال") ||
                (text.contains("توقف اجباری") && (text.contains("لغو") || text.contains("تأیید") || text.contains("تایید") || text.contains("باشه")))

        val hasActionKeyword =
            text.contains("force stop") ||
                text.contains("uninstall") ||
                text.contains("clear data") ||
                text.contains("clear storage") ||
                text.contains("deactivate") ||
                text.contains("disable") ||
                text.contains("device admin") ||
                text.contains("accessibility") ||
                text.contains("توقف اجباری") ||
                text.contains("بستن اجباری") ||
                text.contains("حذف نصب") ||
                text.contains("لغو نصب") ||
                text.contains("پاک کردن داده") ||
                text.contains("پاک کردن حافظه") ||
                text.contains("غیرفعال") ||
                text.contains("مدیر دستگاه") ||
                text.contains("سرپرست دستگاه") ||
                text.contains("دسترس‌پذیری") ||
                text.contains("قابلیت دسترسی")

        val mentionsStill = text.contains("still focus") ||
            text.contains("still guard") ||
            text.contains("app.still.focus") ||
            (text.contains("still") && hasActionKeyword)

        if (!mentionsStill && !isForceStopConfirm) return null

        // If a generic Force Stop dialog popped up, only block when we recently saw Still in App Info
        if (!mentionsStill && isForceStopConfirm) {
            return if (lastTamperCandidateElapsed > 0L && (SystemClock.elapsedRealtime() - lastTamperCandidateElapsed) < 15_000L) {
                BlockReason.TAMPER_APP_INFO
            } else {
                null
            }
        }

        // Remember we saw Still in a sensitive Settings screen so a following Force Stop dialog is caught too
        lastTamperCandidateElapsed = SystemClock.elapsedRealtime()

        // 3. Package installer uninstall dialog (EN & FA)
        if (pkg.contains("packageinstaller") && (
                text.contains("uninstall") ||
                    text.contains("delete") ||
                    text.contains("remove") ||
                    text.contains("حذف") ||
                    text.contains("لغو نصب")
                )
        ) {
            return BlockReason.TAMPER_APP_INFO
        }

        // 4. Device Admin deactivation screen (EN & FA)
        if (lowerClass.contains("deviceadmin") ||
            (text.contains("device admin") && text.contains("deactivate")) ||
            (text.contains("still") && text.contains("deactivate this device admin")) ||
            ((text.contains("مدیر دستگاه") || text.contains("سرپرست دستگاه")) && text.contains("غیرفعال"))
        ) {
            return BlockReason.TAMPER_DEVICE_ADMIN
        }

        // 5. Accessibility disable toggle for Still (EN & FA)
        if (lowerClass.contains("accessibility") ||
            (text.contains("use still") && (text.contains("stop") || text.contains("turn off") || text.contains("shortcut"))) ||
            (text.contains("still guard") && (text.contains("accessibility") || text.contains("دسترس‌پذیری") || text.contains("قابلیت دسترسی") || text.contains("خاموش")))
        ) {
            return BlockReason.TAMPER_ACCESSIBILITY
        }

        // 6. Still's App Info / Force Stop / Clear Data / Uninstall (MIUI ApplicationsDetailsActivity, Samsung, Pixel, EN & FA!)
        val isAppInfoScreen =
            text.contains("app info") ||
                text.contains("application info") ||
                text.contains("اطلاعات برنامه") ||
                text.contains("مشخصات برنامه") ||
                lowerClass.contains("installedappdetails") ||
                lowerClass.contains("applicationsdetailsactivity") ||
                lowerClass.contains("appdetails") ||
                lowerClass.contains("appinfo") ||
                lowerClass.contains("spaactivity") ||
                lowerClass.contains("forcestop")

        val hasDangerControl =
            text.contains("force stop") ||
                text.contains("uninstall") ||
                text.contains("clear storage") ||
                text.contains("clear data") ||
                text.contains("توقف اجباری") ||
                text.contains("بستن اجباری") ||
                text.contains("حذف نصب") ||
                text.contains("لغو نصب") ||
                text.contains("پاک کردن داده") ||
                text.contains("پاک کردن حافظه") ||
                text.contains("حذف داده")

        if ((isAppInfoScreen && hasDangerControl) ||
            (text.contains("force stop") && text.contains("uninstall")) ||
            (text.contains("توقف اجباری") && (text.contains("حذف") || text.contains("لغو نصب")))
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
