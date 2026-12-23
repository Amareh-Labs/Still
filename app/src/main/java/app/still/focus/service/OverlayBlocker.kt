package app.still.focus.service

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import app.still.focus.R
import app.still.focus.data.AppRepository
import app.still.focus.data.BlockReason
import app.still.focus.databinding.ActivityLockBinding
import app.still.focus.util.AppIconCache
import app.still.focus.util.TimeFormat

/**
 * Full, interactive, calm dark-charcoal blocker rendered directly over any app
 * via TYPE_APPLICATION_OVERLAY.
 *
 * If WindowManager fails on any OEM skin, calls [onFailed] so GuardController
 * immediately falls back to LockActivity — never silently lets the user in.
 */
object OverlayBlocker {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var binding: ActivityLockBinding? = null
    private var activeReason: BlockReason = BlockReason.LIMIT_REACHED
    private var activePackage: String = ""
    private var awaitingPassConfirm = false
    private var pauseTimer: CountDownTimer? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            val view = overlayView ?: return
            val ctx = view.context
            updateCountdown(ctx)
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    fun isShowing(): Boolean = overlayView != null
    fun isShowingFor(pkg: String): Boolean = overlayView != null && activePackage == pkg

    fun showFullBlocker(
        context: Context,
        targetPackage: String,
        targetAppName: String,
        reason: BlockReason,
        onFailed: () -> Unit
    ) {
        val ctx = context.applicationContext
        if (!Settings.canDrawOverlays(ctx)) {
            onFailed()
            return
        }

        mainHandler.post {
            try {
                // If already showing for this exact target & reason, keep it rock-solid
                if (overlayView != null && activePackage == targetPackage && activeReason == reason) {
                    return@post
                }

                dismissInternal()

                val themedCtx = ContextThemeWrapper(ctx, R.style.Theme_Still_Lock)
                val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager

                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
                }
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.OPAQUE
                )

                activeReason = reason
                activePackage = targetPackage
                awaitingPassConfirm = false
                windowManager = wm

                val inflated = runCatching {
                    val b = ActivityLockBinding.inflate(LayoutInflater.from(themedCtx))
                    binding = b
                    bindContent(ctx, b, targetPackage, targetAppName, reason)
                    b.root
                }.getOrNull()

                val rootView: View = inflated ?: buildEmergencyFallbackView(ctx, targetAppName, reason)
                rootView.isFocusableInTouchMode = true
                rootView.setOnKeyListener { _, keyCode, event ->
                    if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                        dismiss()
                        GuardController.goHome(ctx)
                        true
                    } else {
                        false
                    }
                }

                overlayView = rootView
                wm.addView(rootView, params)
                rootView.requestFocus()
                if (inflated != null) {
                    mainHandler.removeCallbacks(tickRunnable)
                    mainHandler.post(tickRunnable)
                }
            } catch (_: Exception) {
                dismissInternal()
                onFailed()
            }
        }
    }

    private fun bindContent(
        ctx: Context,
        b: ActivityLockBinding,
        targetPkg: String,
        targetName: String,
        reason: BlockReason
    ) {
        val repo = AppRepository.get(ctx)
        val state = repo.getShieldState()

        b.btnCloseLock.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            dismiss()
            GuardController.goHome(ctx)
        }

        if (reason == BlockReason.LIMIT_REACHED) {
            b.imgBlockedApp.setImageDrawable(AppIconCache.getIcon(ctx, targetPkg))
            val item = repo.getGuardedAppItem(targetPkg)
            val limitLabel = item?.let { TimeFormat.minutesShort(it.rule.dailyLimitMin) } ?: "daily"
            val resetLabel = TimeFormat.clockTime(state.resetHour, state.resetMinute)

            b.txtBlockedHeadline.text = "Daily limit reached"
            b.txtBlockedSubtitle.text =
                "You've reached your $limitLabel daily limit for $targetName. You need to wait until tomorrow ($resetLabel) to open it again."
            b.txtCountdownLabel.text = "OPENS AGAIN IN"

            val canUsePass = item != null &&
                item.rule.allowEmergencyPass &&
                state.allowGlobalPass &&
                !item.emergencyPassUsed

            if (canUsePass) {
                b.btnEmergencyPass.visibility = View.VISIBLE
                b.txtEmergencyPassBtn.text = "Use 5-min emergency pass (1 left)"
                b.txtPassStatusBadge.text = "1 emergency 5-min pass available today"
                b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.night_pass_ink))
                b.btnEmergencyPass.setOnClickListener {
                    handlePassTap(ctx, b, targetPkg, targetName)
                }
            } else {
                b.btnEmergencyPass.visibility = View.GONE
                val badgeText = when {
                    item?.emergencyPassUsed == true -> "Emergency pass used today · 0 left"
                    !state.allowGlobalPass || item?.rule?.allowEmergencyPass == false -> "No emergency passes allowed"
                    else -> "Locked until tomorrow"
                }
                b.txtPassStatusBadge.text = badgeText
                b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.night_clay))
            }

            val attempts = item?.blockedAttempts ?: 1
            b.txtAttemptFooter.visibility = View.VISIBLE
            b.txtAttemptFooter.text = "Attempt #$attempts today"
        } else if (reason == BlockReason.FOCUS_SESSION) {
            val focus = repo.getActiveFocusState()
            b.imgBlockedApp.setImageDrawable(AppIconCache.getIcon(ctx, targetPkg))
            b.txtBlockedHeadline.text = "Focus session active"
            b.txtBlockedSubtitle.text =
                "$targetName is locked during your ${focus.label} session. Stay focused until the timer finishes."
            b.txtCountdownLabel.text = "SESSION ENDS IN"
            b.btnEmergencyPass.visibility = View.GONE
            b.txtPassStatusBadge.text = if (focus.strictLock) {
                "Strict lock active · No emergency pass"
            } else {
                "No emergency pass during focus"
            }
            b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.night_sage))
            b.txtAttemptFooter.visibility = View.VISIBLE
            b.txtAttemptFooter.text = "${focus.label} · ${focus.packages.size} apps locked"
        } else {
            b.imgBlockedApp.setImageDrawable(AppIconCache.getIcon(ctx, ctx.packageName))
            val resetLabel = TimeFormat.clockTime(state.resetHour, state.resetMinute)

            when (reason) {
                BlockReason.TAMPER_APP_INFO,
                BlockReason.TAMPER_DEVICE_ADMIN -> {
                    b.txtBlockedHeadline.text = "Protection locked"
                    b.txtBlockedSubtitle.text =
                        "You've protected Still until tomorrow ($resetLabel). You need to wait until tomorrow to uninstall, force stop, or disable it."
                }
                BlockReason.TAMPER_ACCESSIBILITY -> {
                    b.txtBlockedHeadline.text = "Guard service locked"
                    b.txtBlockedSubtitle.text =
                        "You've protected Still Guard until tomorrow ($resetLabel). You need to wait until tomorrow to turn it off."
                }
                BlockReason.TAMPER_DATE_TIME -> {
                    b.txtBlockedHeadline.text = "Clock edits blocked"
                    b.txtBlockedSubtitle.text =
                        "Date & Time is locked until tomorrow ($resetLabel) so your daily limits stay honest."
                }
                else -> {}
            }

            b.btnEmergencyPass.visibility = View.GONE
            if (state.coolOffActive) {
                b.txtCountdownLabel.text = "COOL-OFF UNLOCKS IN"
                b.txtPassStatusBadge.text = "Cool-off running — cancel anytime inside Still"
                b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.night_sage))
            } else {
                b.txtCountdownLabel.text = "UNLOCKS AGAIN IN"
                b.txtPassStatusBadge.text = "Protected until tomorrow · 24h cool-off in Shield"
                b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.night_clay))
            }

            val attempts = repo.getProtectionAttempts()
            b.txtAttemptFooter.visibility = View.VISIBLE
            b.txtAttemptFooter.text = "Attempt #$attempts today"
        }

        updateCountdown(ctx)
    }

    private fun handlePassTap(
        ctx: Context,
        b: ActivityLockBinding,
        targetPkg: String,
        targetName: String
    ) {
        if (!awaitingPassConfirm) {
            awaitingPassConfirm = true
            b.btnEmergencyPass.isClickable = false
            b.btnEmergencyPass.alpha = 0.65f
            b.txtBlockedSubtitle.text =
                "This is your only 5-minute pass for $targetName today. When 5:00 ends, it locks until tomorrow."
            pauseTimer?.cancel()
            pauseTimer = object : CountDownTimer(3_000L, 1_000L) {
                override fun onTick(millisUntilFinished: Long) {
                    val s = ((millisUntilFinished + 999L) / 1000L).coerceAtLeast(1L)
                    binding?.txtEmergencyPassBtn?.text = "Wait ${s}s..."
                }

                override fun onFinish() {
                    val cur = binding ?: return
                    cur.btnEmergencyPass.isClickable = true
                    cur.btnEmergencyPass.alpha = 1f
                    cur.txtEmergencyPassBtn.text = "Tap again to start 5-min pass"
                }
            }.start()
            return
        }

        val repo = AppRepository.get(ctx)
        val dayKey = repo.clock.getCurrentDayKey()
        val started = repo.clock.startEmergencyPass(dayKey, targetPkg)
        if (started) {
            b.btnEmergencyPass.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            dismiss()
            GuardController.onEmergencyPassStarted(ctx, targetPkg)
            val launch = ctx.packageManager.getLaunchIntentForPackage(targetPkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            if (launch != null) {
                runCatching { ctx.startActivity(launch) }
            }
        } else {
            b.btnEmergencyPass.visibility = View.GONE
            b.txtPassStatusBadge.text = "Emergency pass used today · 0 left"
            b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.night_clay))
        }
    }

    private fun updateCountdown(ctx: Context) {
        val b = binding ?: return
        val repo = AppRepository.get(ctx)
        val state = repo.getShieldState()
        val ms = when {
            activeReason == BlockReason.FOCUS_SESSION -> repo.getActiveFocusState().remainingMs
            activeReason != BlockReason.LIMIT_REACHED && state.coolOffActive -> state.coolOffRemainingMs
            else -> repo.clock.getMsUntilNextReset()
        }
        b.txtCountdownValue.text = TimeFormat.msLongCountdown(ms)
    }

    private fun buildEmergencyFallbackView(
        ctx: Context,
        targetName: String,
        reason: BlockReason
    ): View {
        val dp = ctx.resources.displayMetrics.density
        val title = when (reason) {
            BlockReason.LIMIT_REACHED -> "Daily limit reached"
            BlockReason.FOCUS_SESSION -> "Focus session active"
            else -> "Uninstall locked"
        }
        val body = when (reason) {
            BlockReason.LIMIT_REACHED -> "You've reached your daily limit for $targetName. You need to wait until tomorrow to open it again."
            BlockReason.FOCUS_SESSION -> "$targetName is locked during your focus session. Stay focused until the timer finishes."
            else -> "You've protected Still until tomorrow. You need to wait until tomorrow to uninstall or disable it."
        }
        return android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setBackgroundColor(android.graphics.Color.parseColor("#181715"))
            setPadding((28 * dp).toInt(), (40 * dp).toInt(), (28 * dp).toInt(), (40 * dp).toInt())

            addView(android.widget.TextView(ctx).apply {
                text = title
                setTextColor(android.graphics.Color.parseColor("#F4EFE6"))
                textSize = 26f
                gravity = android.view.Gravity.CENTER
                typeface = android.graphics.Typeface.create("serif", android.graphics.Typeface.NORMAL)
            })
            addView(android.widget.TextView(ctx).apply {
                text = body
                setTextColor(android.graphics.Color.parseColor("#A49D93"))
                textSize = 15f
                gravity = android.view.Gravity.CENTER
                setPadding(0, (12 * dp).toInt(), 0, (28 * dp).toInt())
            })
            addView(android.widget.TextView(ctx).apply {
                text = "Close"
                setTextColor(android.graphics.Color.parseColor("#181715"))
                setBackgroundColor(android.graphics.Color.parseColor("#F4EFE6"))
                textSize = 15f
                gravity = android.view.Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding((48 * dp).toInt(), (14 * dp).toInt(), (48 * dp).toInt(), (14 * dp).toInt())
                setOnClickListener {
                    dismiss()
                    GuardController.goHome(ctx)
                }
            })
        }
    }

    fun dismiss() {
        mainHandler.post {
            dismissInternal()
            GuardController.onBlockerDismissed()
        }
    }

    private fun dismissInternal() {
        pauseTimer?.cancel()
        pauseTimer = null
        mainHandler.removeCallbacks(tickRunnable)
        awaitingPassConfirm = false
        val view = overlayView ?: return
        val wm = windowManager
        overlayView = null
        binding = null
        windowManager = null
        activePackage = ""
        try {
            wm?.removeViewImmediate(view)
        } catch (_: Exception) {
            // Already detached
        }
    }
}
