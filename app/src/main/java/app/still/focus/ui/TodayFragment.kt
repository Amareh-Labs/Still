package app.still.focus.ui

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import app.still.focus.R
import app.still.focus.data.AppRepository
import app.still.focus.databinding.FragmentTodayBinding
import app.still.focus.ui.adapters.GuardedAppAdapter
import app.still.focus.util.PermissionHelper
import app.still.focus.util.TimeFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TodayFragment : Fragment() {

    private var _b: FragmentTodayBinding? = null
    private val b get() = _b!!

    private lateinit var adapter: GuardedAppAdapter
    private val handler = Handler(Looper.getMainLooper())
    private val dateFormat = SimpleDateFormat("EEEE, MMM d", Locale.US)

    private val refreshTicker = object : Runnable {
        override fun run() {
            if (_b != null) {
                render(reconcileUsageStats = false)
            }
            handler.postDelayed(this, 5_000L)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentTodayBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        adapter = GuardedAppAdapter { item ->
            val sheet = RuleBottomSheet.newInstance(
                packageName = item.rule.packageName,
                appName = item.rule.appName,
                category = item.rule.category
            )
            sheet.onRuleChanged = { render(reconcileUsageStats = true) }
            sheet.show(parentFragmentManager, "rule_editor")
        }

        b.recyclerGuarded.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerGuarded.adapter = adapter

        b.fabAddApp.setOnClickListener {
            (activity as? MainActivity)?.switchToTab(R.id.nav_apps)
        }
        b.btnEmptyAdd.setOnClickListener {
            (activity as? MainActivity)?.switchToTab(R.id.nav_apps)
        }
        b.pillShieldStatus.setOnClickListener {
            (activity as? MainActivity)?.switchToTab(R.id.nav_shield)
        }
        b.cardSetupPrompt.setOnClickListener {
            (activity as? MainActivity)?.switchToTab(R.id.nav_shield)
        }
    }

    override fun onResume() {
        super.onResume()
        context?.let { app.still.focus.service.GuardMonitorService.ensureRunning(it) }
        render(reconcileUsageStats = true)
        handler.removeCallbacks(refreshTicker)
        handler.postDelayed(refreshTicker, 5_000L)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshTicker)
        super.onPause()
    }

    private fun render(reconcileUsageStats: Boolean) {
        val ctx = context ?: return
        val repo = AppRepository.get(ctx)
        val state = repo.getShieldState()
        val items = repo.getGuardedAppItems(reconcileUsageStats)

        b.txtDateSubtitle.text = dateFormat.format(Date()).uppercase(Locale.US)
        b.bannerTamper.visibility = if (state.tamperWarning) View.VISIBLE else View.GONE

        // Shield pill — verify BOTH system toggle AND live Accessibility connection!
        val readyCount = PermissionHelper.coreGuardsCount(ctx)
        val hasAccSetting = PermissionHelper.hasAccessibility(ctx)
        val accLive = app.still.focus.service.GuardController.isAccessibilityConnected()
        val dotDrawable = (b.dotShieldStatus.background?.mutate() as? GradientDrawable)
        when {
            state.isUnlockedWindow -> {
                b.pillShieldStatus.setBackgroundResource(R.drawable.bg_pill_pass)
                dotDrawable?.setColor(ContextCompat.getColor(ctx, R.color.pass))
                b.txtShieldStatusPill.text = "Unlocked"
                b.txtShieldStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.pass))
            }
            hasAccSetting && !accLive -> {
                b.pillShieldStatus.setBackgroundResource(R.drawable.bg_pill_lock)
                dotDrawable?.setColor(ContextCompat.getColor(ctx, R.color.lock))
                b.txtShieldStatusPill.text = "Restart guard"
                b.txtShieldStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.lock))
            }
            readyCount == 4 && accLive -> {
                b.pillShieldStatus.setBackgroundResource(R.drawable.bg_pill_sage)
                dotDrawable?.setColor(ContextCompat.getColor(ctx, R.color.accent))
                b.txtShieldStatusPill.text = "Shield active"
                b.txtShieldStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.accent))
            }
            else -> {
                b.pillShieldStatus.setBackgroundResource(R.drawable.bg_pill_warn)
                dotDrawable?.setColor(ContextCompat.getColor(ctx, R.color.warn))
                b.txtShieldStatusPill.text = "$readyCount/4 guards"
                b.txtShieldStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.warn))
            }
        }

        // Setup prompt card if missing any core guard OR Accessibility stopped running
        if (hasAccSetting && !accLive) {
            b.cardSetupPrompt.visibility = View.VISIBLE
            b.txtSetupPromptTitle.text = "Reconnect App Guard Service"
            b.txtSetupPromptSub.text =
                "Android paused the guard service. Toggle Still Guard OFF and back ON in Accessibility Settings."
        } else if (readyCount < 4) {
            b.cardSetupPrompt.visibility = View.VISIBLE
            b.txtSetupPromptTitle.text = "Finish shield setup ($readyCount of 4)"
            val missing = 4 - readyCount
            b.txtSetupPromptSub.text =
                "Enable $missing remaining ${if (missing == 1) "guard" else "guards"} to lock apps and prevent uninstall."
        } else {
            b.cardSetupPrompt.visibility = View.GONE
        }

        // Hero budget ring summary
        val totalLimitMs = items.sumOf { it.rule.dailyLimitMs }
        val totalUsedMs = items.sumOf { it.usedMs.coerceAtMost(it.rule.dailyLimitMs) }
        val totalRemainingMs = (totalLimitMs - totalUsedMs).coerceAtLeast(0L)
        val lockedCount = items.count { it.isLocked }
        val blockedAttempts = repo.getTodayBlockedAttempts()

        b.txtStatLocked.text = lockedCount.toString()
        b.txtStatResets.text = TimeFormat.resetLabel(state.resetHour, state.resetMinute)
        b.txtStatBlocked.text = blockedAttempts.toString()

        if (items.isEmpty()) {
            b.dailyRingView.setData(0f, "0m", "USED", R.color.accent)
            b.txtHeroRemaining.text = "No limits yet"
            b.txtHeroSub.text = "Pick an app to begin"
            b.emptyState.visibility = View.VISIBLE
            b.recyclerGuarded.visibility = View.GONE
            b.txtGuardedCount.text = "0 apps"
        } else {
            val fraction = if (totalLimitMs > 0L) (totalUsedMs.toFloat() / totalLimitMs.toFloat()) else 0f
            val ringColor = when {
                fraction >= 1f -> R.color.lock
                fraction >= 0.8f -> R.color.warn
                else -> R.color.accent
            }
            b.dailyRingView.setData(
                fraction = fraction,
                valueText = TimeFormat.msShort(totalUsedMs),
                caption = "OF ${TimeFormat.msShort(totalLimitMs).uppercase(Locale.US)}",
                colorRes = ringColor
            )
            b.txtHeroRemaining.text = if (totalRemainingMs > 0L) {
                "${TimeFormat.msShort(totalRemainingMs)} left"
            } else {
                "All limits reached"
            }
            b.txtHeroSub.text = "${items.size} guarded ${if (items.size == 1) "app" else "apps"} · ${TimeFormat.msShort(totalUsedMs)} used today"
            b.emptyState.visibility = View.GONE
            b.recyclerGuarded.visibility = View.VISIBLE
            b.txtGuardedCount.text = "${items.size} ${if (items.size == 1) "app" else "apps"}"
        }

        adapter.submitList(items)
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }
}
