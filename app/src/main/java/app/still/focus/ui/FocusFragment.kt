package app.still.focus.ui

import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import app.still.focus.R
import app.still.focus.data.AppRepository
import app.still.focus.databinding.FragmentFocusBinding
import app.still.focus.service.GuardController
import app.still.focus.service.GuardMonitorService
import app.still.focus.util.AppIconCache
import app.still.focus.util.TimeFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FocusFragment : Fragment() {

    private var _b: FragmentFocusBinding? = null
    private val b get() = _b!!

    private val handler = Handler(Looper.getMainLooper())
    private val endTimeFmt = SimpleDateFormat("HH:mm", Locale.US)

    private var durationMinutes = 45
    private var selectedLabel = "Study"
    private var selectedPackages: Set<String> = emptySet()

    private val durationPresets = listOf(25, 45, 60, 120, 180)
    private val intents = listOf("Study", "Work", "Read", "Sleep")
    private val presetViews = mutableListOf<Pair<Int, TextView>>()
    private val intentViews = mutableListOf<Pair<String, TextView>>()

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (_b != null) renderState()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentFocusBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val repo = AppRepository.get(requireContext())

        durationMinutes = repo.getLastFocusMinutes()
        selectedLabel = repo.getLastFocusLabel()
        selectedPackages = repo.getLastFocusPackages()
        b.switchFocusStrict.isChecked = repo.getLastFocusStrict()

        buildDurationPresets()
        buildIntentChips()
        updateDurationUi()
        updateSelectedAppsUi()

        b.seekFocusDuration.max = 240
        b.seekFocusDuration.progress = durationMinutes
        b.seekFocusDuration.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val snapped = ((progress + 2) / 5 * 5).coerceIn(5, 240)
                if (snapped != durationMinutes) {
                    durationMinutes = snapped
                    updateDurationUi()
                    seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        b.btnFocusMinus.setOnClickListener {
            durationMinutes = (durationMinutes - 5).coerceAtLeast(5)
            b.seekFocusDuration.progress = durationMinutes
            updateDurationUi()
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        b.btnFocusPlus.setOnClickListener {
            durationMinutes = (durationMinutes + 5).coerceAtMost(240)
            b.seekFocusDuration.progress = durationMinutes
            updateDurationUi()
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        b.cardPickApps.setOnClickListener {
            val sheet = FocusAppsBottomSheet.newInstance(selectedPackages)
            sheet.onSelectionConfirmed = { picked ->
                selectedPackages = picked
                updateSelectedAppsUi()
            }
            sheet.show(parentFragmentManager, "focus_apps")
        }

        b.btnStartFocus.setOnClickListener {
            val ctx = requireContext()
            if (selectedPackages.isEmpty()) {
                Toast.makeText(ctx, "Choose at least one app to block.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val strict = b.switchFocusStrict.isChecked
            repo.saveLastFocusSelection(selectedPackages, durationMinutes, selectedLabel, strict)
            repo.clock.startFocusSession(selectedLabel, durationMinutes, selectedPackages, strict)
            GuardMonitorService.ensureRunning(ctx)
            GuardController.checkCurrentForegroundNow(ctx)
            it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            renderState()
        }

        b.btnEndFocus.setOnClickListener {
            val ctx = requireContext()
            val focus = repo.getActiveFocusState()
            if (focus.strictLock) {
                Toast.makeText(ctx, "Strict session cannot be stopped early.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            repo.clock.endFocusSession()
            Toast.makeText(ctx, "Focus session ended.", Toast.LENGTH_SHORT).show()
            renderState()
        }

        renderState()
    }

    override fun onResume() {
        super.onResume()
        renderState()
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, 1_000L)
    }

    override fun onPause() {
        handler.removeCallbacks(tickRunnable)
        super.onPause()
    }

    private fun renderState() {
        val ctx = context ?: return
        val focus = AppRepository.get(ctx).getActiveFocusState()

        if (focus.active) {
            b.groupSetup.visibility = View.GONE
            b.groupActive.visibility = View.VISIBLE

            b.txtActiveFocusLabel.text = "${focus.label.uppercase(Locale.US)} SESSION"
            val fraction = (focus.remainingMs.toFloat() / focus.totalMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            b.activeFocusRing.setData(
                fraction = fraction,
                valueText = TimeFormat.msCompactCountdown(focus.remainingMs),
                caption = "REMAINING",
                colorRes = R.color.accent
            )

            val endAt = Date(System.currentTimeMillis() + focus.remainingMs)
            b.txtActiveEndsAt.text = "Ends at ${endTimeFmt.format(endAt)}"
            renderIconStrip(b.activeIconsStrip, focus.packages)
            b.txtActiveAppsNote.text =
                "Blocking ${focus.packages.size} ${if (focus.packages.size == 1) "app" else "apps"}"

            if (focus.strictLock) {
                b.txtStrictActiveBadge.visibility = View.VISIBLE
                b.btnEndFocus.visibility = View.GONE
            } else {
                b.txtStrictActiveBadge.visibility = View.GONE
                b.btnEndFocus.visibility = View.VISIBLE
            }
        } else {
            b.groupSetup.visibility = View.VISIBLE
            b.groupActive.visibility = View.GONE
        }
    }

    private fun buildDurationPresets() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        b.focusPresetsRow.removeAllViews()
        presetViews.clear()
        durationPresets.forEachIndexed { idx, mins ->
            val tv = TextView(ctx).apply {
                text = TimeFormat.minutesShort(mins)
                textSize = 12f
                fontFeatureSettings = "tnum"
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding((8 * dp).toInt(), (7 * dp).toInt(), (8 * dp).toInt(), (7 * dp).toInt())
                setOnClickListener {
                    durationMinutes = mins
                    b.seekFocusDuration.progress = mins
                    updateDurationUi()
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = (6 * dp).toInt()
            }
            b.focusPresetsRow.addView(tv, lp)
            presetViews.add(mins to tv)
        }
    }

    private fun buildIntentChips() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        b.intentChipsRow.removeAllViews()
        intentViews.clear()
        intents.forEachIndexed { idx, label ->
            val tv = TextView(ctx).apply {
                text = label
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
                setOnClickListener {
                    selectedLabel = label
                    updateIntentStyles()
                }
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = (8 * dp).toInt()
            }
            b.intentChipsRow.addView(tv, lp)
            intentViews.add(label to tv)
        }
        updateIntentStyles()
    }

    private fun updateDurationUi() {
        val ctx = context ?: return
        b.txtFocusDuration.text = TimeFormat.minutesShort(durationMinutes)
        presetViews.forEach { (mins, tv) ->
            if (mins == durationMinutes) {
                tv.setBackgroundResource(R.drawable.bg_chip_active)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_on_accent))
            } else {
                tv.setBackgroundResource(R.drawable.bg_muted_box)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_secondary))
            }
        }
    }

    private fun updateIntentStyles() {
        val ctx = context ?: return
        intentViews.forEach { (label, tv) ->
            if (label == selectedLabel) {
                tv.setBackgroundResource(R.drawable.bg_chip_active)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_on_accent))
            } else {
                tv.setBackgroundResource(R.drawable.bg_card)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_secondary))
            }
        }
    }

    private fun updateSelectedAppsUi() {
        val count = selectedPackages.size
        b.txtSelectedCount.text = when (count) {
            0 -> "No apps selected"
            1 -> "1 app blocked"
            else -> "$count apps blocked"
        }
        renderIconStrip(b.selectedIconsStrip, selectedPackages)
    }

    private fun renderIconStrip(container: LinearLayout, pkgs: Set<String>) {
        val ctx = context ?: return
        val dp = resources.displayMetrics.density
        container.removeAllViews()
        if (pkgs.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        pkgs.take(6).forEachIndexed { idx, pkg ->
            val iv = ImageView(ctx).apply {
                setImageDrawable(AppIconCache.getIcon(ctx, pkg))
            }
            val lp = LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt()).apply {
                if (idx > 0) marginStart = (6 * dp).toInt()
            }
            container.addView(iv, lp)
        }
        if (pkgs.size > 6) {
            val more = TextView(ctx).apply {
                text = "+${pkgs.size - 6}"
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(ctx, R.color.ink_tertiary))
                setPadding((6 * dp).toInt(), 0, 0, 0)
            }
            container.addView(more)
        }
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }
}
