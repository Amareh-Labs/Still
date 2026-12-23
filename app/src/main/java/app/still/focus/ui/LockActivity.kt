package app.still.focus.ui

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import app.still.focus.R
import app.still.focus.data.AppRepository
import app.still.focus.data.BlockReason
import app.still.focus.databinding.ActivityLockBinding
import app.still.focus.databinding.DialogConfirmPassBinding
import app.still.focus.service.GuardController
import app.still.focus.service.OverlayBlocker
import app.still.focus.util.AppIconCache
import app.still.focus.util.TimeFormat

class LockActivity : AppCompatActivity() {

    private lateinit var b: ActivityLockBinding
    private val handler = Handler(Looper.getMainLooper())

    private var targetPkg: String = ""
    private var targetName: String = ""
    private var reason: BlockReason = BlockReason.LIMIT_REACHED
    private var confirmDialog: Dialog? = null
    private var pauseTimer: CountDownTimer? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateCountdown()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLockBinding.inflate(layoutInflater)
        setContentView(b.root)
        OverlayBlocker.dismiss()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                closeToHome()
            }
        })

        readIntentAndRender(intent)

        b.btnCloseLock.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            closeToHome()
        }

        b.btnEmergencyPass.setOnClickListener {
            showConfirmPassDialog()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntentAndRender(intent)
    }

    override fun onResume() {
        super.onResume()
        OverlayBlocker.dismiss()
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(tickRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        pauseTimer?.cancel()
        confirmDialog?.dismiss()
        super.onDestroy()
    }

    private fun readIntentAndRender(intent: Intent?) {
        targetPkg = intent?.getStringExtra(EXTRA_PACKAGE_NAME) ?: ""
        targetName = intent?.getStringExtra(EXTRA_APP_NAME) ?: "This app"
        reason = runCatching {
            BlockReason.valueOf(intent?.getStringExtra(EXTRA_REASON) ?: BlockReason.LIMIT_REACHED.name)
        }.getOrDefault(BlockReason.LIMIT_REACHED)

        val repo = AppRepository.get(this)
        val state = repo.getShieldState()

        if (reason == BlockReason.LIMIT_REACHED) {
            b.imgBlockedApp.setImageDrawable(AppIconCache.getIcon(this, targetPkg))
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
                b.txtPassStatusBadge.text = "1 emergency 5-min pass available today"
                b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.night_pass_ink))
            } else {
                b.btnEmergencyPass.visibility = View.GONE
                val badgeText = when {
                    item?.emergencyPassUsed == true -> "Emergency pass used today · 0 left"
                    !state.allowGlobalPass || item?.rule?.allowEmergencyPass == false -> "No emergency passes allowed"
                    else -> "Locked until tomorrow"
                }
                b.txtPassStatusBadge.text = badgeText
                b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.night_clay))
            }

            val attempts = item?.blockedAttempts ?: 1
            b.txtAttemptFooter.visibility = View.VISIBLE
            b.txtAttemptFooter.text = "Attempt #$attempts today"
        } else if (reason == BlockReason.FOCUS_SESSION) {
            val focus = repo.getActiveFocusState()
            b.imgBlockedApp.setImageDrawable(AppIconCache.getIcon(this, targetPkg))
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
            b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.night_sage))
            b.txtAttemptFooter.visibility = View.VISIBLE
            b.txtAttemptFooter.text = "${focus.label} · ${focus.packages.size} apps locked"
        } else {
            // Exact same calm editorial layout & rhythm as the daily-limit-reached message
            b.imgBlockedApp.setImageDrawable(AppIconCache.getIcon(this, packageName))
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
                b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.night_sage))
            } else {
                b.txtCountdownLabel.text = "UNLOCKS AGAIN IN"
                b.txtPassStatusBadge.text = "Protected until tomorrow · 24h cool-off in Shield"
                b.txtPassStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.night_clay))
            }

            val attempts = repo.getProtectionAttempts()
            b.txtAttemptFooter.visibility = View.VISIBLE
            b.txtAttemptFooter.text = "Attempt #$attempts today"
        }

        updateCountdown()
    }

    private fun updateCountdown() {
        val repo = AppRepository.get(this)
        val state = repo.getShieldState()
        val ms = when {
            reason == BlockReason.FOCUS_SESSION -> repo.getActiveFocusState().remainingMs
            reason != BlockReason.LIMIT_REACHED && state.coolOffActive -> state.coolOffRemainingMs
            else -> repo.clock.getMsUntilNextReset()
        }
        b.txtCountdownValue.text = TimeFormat.msLongCountdown(ms)
    }

    private fun showConfirmPassDialog() {
        confirmDialog?.dismiss()
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val db = DialogConfirmPassBinding.inflate(layoutInflater)
        dialog.setContentView(db.root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                (resources.displayMetrics.widthPixels * 0.88).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        db.txtConfirmPassBody.text =
            "This is your only 5-minute pass for $targetName today. When 5:00 reaches zero, it locks immediately until tomorrow."

        db.btnCancelPass.setOnClickListener {
            pauseTimer?.cancel()
            dialog.dismiss()
        }

        // Gentle 3-second intentional pause so user can't tap the pass purely on reflex
        db.btnConfirmStartPass.isEnabled = false
        db.btnConfirmStartPass.alpha = 0.55f
        pauseTimer?.cancel()
        pauseTimer = object : CountDownTimer(3_000L, 1_000L) {
            override fun onTick(millisUntilFinished: Long) {
                val s = ((millisUntilFinished + 999L) / 1000L).coerceAtLeast(1L)
                db.btnConfirmStartPass.text = "Wait ${s}s..."
            }

            override fun onFinish() {
                db.btnConfirmStartPass.isEnabled = true
                db.btnConfirmStartPass.alpha = 1f
                db.btnConfirmStartPass.text = "Use 5-min pass"
            }
        }.start()

        db.btnConfirmStartPass.setOnClickListener {
            val repo = AppRepository.get(this)
            val dayKey = repo.clock.getCurrentDayKey()
            val started = repo.clock.startEmergencyPass(dayKey, targetPkg)
            dialog.dismiss()
            if (started) {
                it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                GuardController.onEmergencyPassStarted(this, targetPkg)
                // Launch the target app cleanly so user gets their full 5 minutes immediately
                val launch = packageManager.getLaunchIntentForPackage(targetPkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                if (launch != null) {
                    runCatching { startActivity(launch) }
                }
                finish()
            } else {
                readIntentAndRender(intent)
            }
        }

        confirmDialog = dialog
        dialog.show()
    }

    private fun closeToHome() {
        GuardController.goHome(this)
        finish()
    }

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_pkg"
        const val EXTRA_APP_NAME = "extra_name"
        const val EXTRA_REASON = "extra_reason"
    }
}
