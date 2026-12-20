package app.still.focus.ui

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import app.still.focus.R
import app.still.focus.data.AppCategory
import app.still.focus.data.AppRepository
import app.still.focus.data.SaveRuleResult
import app.still.focus.databinding.SheetRuleEditorBinding
import app.still.focus.util.AppIconCache
import app.still.focus.util.TimeFormat
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

class RuleBottomSheet : BottomSheetDialogFragment() {

    private var _b: SheetRuleEditorBinding? = null
    private val b get() = _b!!

    var onRuleChanged: (() -> Unit)? = null

    private var selectedMinutes: Int = 30
    private val presets = listOf(5, 15, 30, 45, 60, 120)
    private val presetViews = mutableListOf<Pair<Int, TextView>>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = SheetRuleEditorBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        val repo = AppRepository.get(ctx)

        val pkg = requireArguments().getString(ARG_PACKAGE) ?: run { dismiss(); return }
        val appName = requireArguments().getString(ARG_APP_NAME) ?: pkg
        val category = runCatching {
            AppCategory.valueOf(requireArguments().getString(ARG_CATEGORY) ?: "OTHER")
        }.getOrDefault(AppCategory.OTHER)

        val existing = repo.db.getRule(pkg)
        val usedTodayMs = repo.getTodayUsageForPackage(pkg)
        val unlockedWindow = repo.clock.isUnlockedWindow()

        b.txtSheetAppName.text = appName
        b.imgSheetIcon.setImageDrawable(AppIconCache.getIcon(ctx, pkg))
        b.txtSheetTodayUsage.text = if (usedTodayMs > 0L) {
            "Used ${TimeFormat.msShort(usedTodayMs)} today"
        } else {
            "Not opened yet today"
        }

        selectedMinutes = existing?.pendingLimitMin ?: existing?.dailyLimitMin ?: 30
        b.switchStrictLock.isChecked = existing?.strictLock ?: true
        b.switchAllowPass.isChecked = existing?.allowEmergencyPass ?: true

        // Build preset pills
        buildPresetPills()

        // Existing strict rule safeguards
        val isStrictlyLocked = existing != null && existing.strictLock && !unlockedWindow
        if (isStrictlyLocked) {
            b.txtStrictNotice.visibility = View.VISIBLE
            b.switchStrictLock.isEnabled = false
            b.btnSaveRule.text = "Update limit"
            b.btnRemoveRule.visibility = View.VISIBLE
            b.btnRemoveRule.text = if (existing!!.pendingDelete) {
                "Cancel scheduled removal"
            } else {
                "Schedule removal for tomorrow"
            }
            if (existing.pendingLimitMin != null) {
                b.txtStrictNotice.text =
                    "Currently ${TimeFormat.minutesShort(existing.dailyLimitMin)}/day. Pending change to ${TimeFormat.minutesShort(existing.pendingLimitMin)} starts tomorrow."
            }
            if (!existing.allowEmergencyPass) {
                b.txtPassOptionSub.text = "Emergency pass disabled under strict lock today."
                b.switchAllowPass.isEnabled = false
            }
        } else if (existing != null) {
            b.btnSaveRule.text = "Save limit"
            b.btnRemoveRule.visibility = View.VISIBLE
            b.btnRemoveRule.text = "Remove limit"
        } else {
            b.btnSaveRule.text = "Lock this limit"
            b.btnRemoveRule.visibility = View.GONE
        }

        b.seekLimit.max = 120
        b.seekLimit.progress = selectedMinutes.coerceIn(1, 120)
        updateMinutesDisplay(selectedMinutes)

        b.seekLimit.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val snapped = when {
                    progress < 1 -> 1
                    progress <= 30 -> progress
                    else -> ((progress + 2) / 5) * 5
                }.coerceIn(1, 240)
                if (snapped != selectedMinutes) {
                    selectedMinutes = snapped
                    updateMinutesDisplay(selectedMinutes)
                    seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        b.btnMinus.setOnClickListener {
            val step = if (selectedMinutes <= 15) 1 else 5
            selectedMinutes = (selectedMinutes - step).coerceAtLeast(1)
            b.seekLimit.progress = selectedMinutes.coerceAtMost(120)
            updateMinutesDisplay(selectedMinutes)
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        b.btnPlus.setOnClickListener {
            val step = if (selectedMinutes < 15) 1 else 5
            selectedMinutes = (selectedMinutes + step).coerceAtMost(240)
            b.seekLimit.progress = selectedMinutes.coerceAtMost(120)
            updateMinutesDisplay(selectedMinutes)
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        b.btnSheetClose.setOnClickListener { dismiss() }

        b.btnSaveRule.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            val result = repo.saveRule(
                packageName = pkg,
                appName = appName,
                limitMinutes = selectedMinutes,
                strictLock = b.switchStrictLock.isChecked,
                allowEmergencyPass = b.switchAllowPass.isChecked,
                category = category
            )
            val msg = when (result) {
                SaveRuleResult.APPLIED_IMMEDIATELY ->
                    "$appName limited to ${TimeFormat.minutesShort(selectedMinutes)}/day."
                SaveRuleResult.QUEUED_FOR_TOMORROW ->
                    "Strict lock held today's limit. Change applies tomorrow."
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            onRuleChanged?.invoke()
            dismiss()
        }

        b.btnRemoveRule.setOnClickListener {
            if (existing?.pendingDelete == true) {
                repo.cancelPendingDelete(pkg)
                Toast.makeText(ctx, "Scheduled removal cancelled.", Toast.LENGTH_SHORT).show()
            } else {
                val res = repo.removeRule(pkg)
                val msg = if (res == SaveRuleResult.APPLIED_IMMEDIATELY) {
                    "$appName limit removed."
                } else {
                    "Removal queued for tomorrow."
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            }
            onRuleChanged?.invoke()
            dismiss()
        }
    }

    private fun buildPresetPills() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        b.presetsRow.removeAllViews()
        presetViews.clear()

        presets.forEachIndexed { idx, mins ->
            val tv = TextView(ctx).apply {
                text = TimeFormat.minutesShort(mins)
                textSize = 12f
                fontFeatureSettings = "tnum"
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                gravity = android.view.Gravity.CENTER
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                setOnClickListener {
                    selectedMinutes = mins
                    b.seekLimit.progress = mins.coerceAtMost(120)
                    updateMinutesDisplay(selectedMinutes)
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = (6 * dp).toInt()
            }
            b.presetsRow.addView(tv, lp)
            presetViews.add(mins to tv)
        }
    }

    private fun updateMinutesDisplay(mins: Int) {
        b.txtLimitValue.text = TimeFormat.minutesShort(mins)
        val ctx = requireContext()
        presetViews.forEach { (value, tv) ->
            if (value == mins) {
                tv.setBackgroundResource(R.drawable.bg_chip_active)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_on_accent))
            } else {
                tv.setBackgroundResource(R.drawable.bg_card)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_secondary))
            }
        }
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_PACKAGE = "pkg"
        private const val ARG_APP_NAME = "name"
        private const val ARG_CATEGORY = "cat"

        fun newInstance(packageName: String, appName: String, category: AppCategory): RuleBottomSheet {
            return RuleBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_PACKAGE, packageName)
                    putString(ARG_APP_NAME, appName)
                    putString(ARG_CATEGORY, category.name)
                }
            }
        }
    }
}
