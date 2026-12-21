package app.still.focus.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import app.still.focus.R
import app.still.focus.StillApp
import app.still.focus.data.AppRepository
import app.still.focus.databinding.FragmentShieldBinding
import app.still.focus.databinding.ItemGuardRowBinding
import app.still.focus.util.PermissionHelper
import app.still.focus.util.TimeFormat

class ShieldFragment : Fragment() {

    private var _b: FragmentShieldBinding? = null
    private val b get() = _b!!

    private val handler = Handler(Looper.getMainLooper())
    private var suppressSwitchCallbacks = false

    private val adminLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        render()
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (_b != null) {
                updateCoolOffUi()
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentShieldBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        b.switchBlockSettings.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            val ctx = requireContext()
            val repo = AppRepository.get(ctx)
            val state = repo.getShieldState()
            if (!isChecked && repo.isShieldActivelyGuarding() && !state.isUnlockedWindow) {
                suppressSwitchCallbacks = true
                b.switchBlockSettings.isChecked = true
                suppressSwitchCallbacks = false
                Toast.makeText(ctx, "Locked. Start the 24-hour cool-off to change this.", Toast.LENGTH_SHORT).show()
            } else {
                repo.setBlockSettings(isChecked)
            }
        }

        b.switchBlockDateTime.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            val ctx = requireContext()
            val repo = AppRepository.get(ctx)
            val state = repo.getShieldState()
            if (!isChecked && repo.isShieldActivelyGuarding() && !state.isUnlockedWindow) {
                suppressSwitchCallbacks = true
                b.switchBlockDateTime.isChecked = true
                suppressSwitchCallbacks = false
                Toast.makeText(ctx, "Locked. Start the 24-hour cool-off to change this.", Toast.LENGTH_SHORT).show()
            } else {
                repo.setBlockDateTime(isChecked)
            }
        }

        b.switchGlobalPass.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            val ctx = requireContext()
            val repo = AppRepository.get(ctx)
            val state = repo.getShieldState()
            // Tightening (turning OFF passes) is always allowed immediately; loosening (turning ON) requires unlock window when armed
            if (isChecked && repo.isShieldActivelyGuarding() && !state.isUnlockedWindow) {
                suppressSwitchCallbacks = true
                b.switchGlobalPass.isChecked = false
                suppressSwitchCallbacks = false
                Toast.makeText(ctx, "Re-enabling emergency passes requires the unlock window.", Toast.LENGTH_SHORT).show()
            } else {
                repo.setAllowGlobalPass(isChecked)
            }
        }

        b.themeSystem.setOnClickListener { setThemeMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) }
        b.themeLight.setOnClickListener { setThemeMode(AppCompatDelegate.MODE_NIGHT_NO) }
        b.themeDark.setOnClickListener { setThemeMode(AppCompatDelegate.MODE_NIGHT_YES) }

        b.btnTestLock.setOnClickListener {
            val ctx = requireContext()
            app.still.focus.service.GuardController.enforceBlock(
                context = ctx,
                targetPackage = ctx.packageName,
                targetAppName = "Test preview",
                reason = app.still.focus.data.BlockReason.TAMPER_APP_INFO,
                incrementAttempt = false
            )
        }

        b.btnCoolOff.setOnClickListener {
            val ctx = requireContext()
            val repo = AppRepository.get(ctx)
            val state = repo.getShieldState()
            when {
                state.isUnlockedWindow -> {
                    repo.clock.endUnlockWindow()
                    Toast.makeText(ctx, "Shield re-locked.", Toast.LENGTH_SHORT).show()
                    render()
                }
                state.coolOffActive -> {
                    repo.clock.cancelCoolOff()
                    Toast.makeText(ctx, "Cool-off cancelled. Shield stays locked.", Toast.LENGTH_SHORT).show()
                    render()
                }
                else -> {
                    AlertDialog.Builder(ctx)
                        .setTitle("Start 24-hour cool-off?")
                        .setMessage("This countdown runs in real time and cannot be skipped by changing your clock. After 24 hours, Shield pauses for 15 minutes so you can edit protections or uninstall Still.")
                        .setNegativeButton("Keep locked", null)
                        .setPositiveButton("Start cool-off") { _, _ ->
                            repo.clock.startCoolOff()
                            render()
                        }
                        .show()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, 1_000L)
    }

    override fun onPause() {
        handler.removeCallbacks(tickRunnable)
        super.onPause()
    }

    private fun render() {
        val ctx = context ?: return
        val repo = AppRepository.get(ctx)
        val state = repo.getShieldState()

        // Hero status — verify BOTH Settings toggle AND live Accessibility binding!
        val ready = PermissionHelper.coreGuardsCount(ctx)
        val accOn = PermissionHelper.hasAccessibility(ctx)
        val accLive = app.still.focus.service.GuardController.isAccessibilityConnected()
        when {
            state.isUnlockedWindow -> {
                b.iconShieldWrap.setBackgroundResource(R.drawable.bg_pill_pass)
                b.imgShieldHero.setColorFilter(ContextCompat.getColor(ctx, R.color.pass))
                b.txtShieldHeroTitle.text = "Unlock window open"
                b.txtShieldHeroSub.text = "Edit protections or uninstall before time expires."
            }
            accOn && !accLive -> {
                b.iconShieldWrap.setBackgroundResource(R.drawable.bg_pill_lock)
                b.imgShieldHero.setColorFilter(ContextCompat.getColor(ctx, R.color.lock))
                b.txtShieldHeroTitle.text = "Guard needs restart"
                b.txtShieldHeroSub.text = "Tap App Guard Service below, toggle OFF then back ON."
            }
            ready == 4 && accLive -> {
                b.iconShieldWrap.setBackgroundResource(R.drawable.bg_pill_sage)
                b.imgShieldHero.setColorFilter(ContextCompat.getColor(ctx, R.color.accent))
                b.txtShieldHeroTitle.text = "All 4 guards active"
                b.txtShieldHeroSub.text = "Uninstall, Device Admin, and clock cheats are blocked."
            }
            else -> {
                b.iconShieldWrap.setBackgroundResource(R.drawable.bg_pill_warn)
                b.imgShieldHero.setColorFilter(ContextCompat.getColor(ctx, R.color.warn))
                b.txtShieldHeroTitle.text = "$ready of 4 guards active"
                b.txtShieldHeroSub.text = "Enable the remaining items below for full protection."
            }
        }

        // Weekly chart
        val days = repo.getWeeklyTotals()
        b.weeklyChart.setDays(days)
        val todayMins = days.lastOrNull()?.totalMinutes ?: 0
        b.txtWeeklySummary.text = "${TimeFormat.minutesShort(todayMins)} today"
        val blocked = repo.getTodayBlockedAttempts()
        b.txtBlockedNote.text = when {
            blocked == 0 -> "No blocked attempts yet today."
            blocked == 1 -> "You tried opening a locked app once today — Still held the line."
            else -> "You tried opening locked apps $blocked times today — Still held the line."
        }

        // Switches
        suppressSwitchCallbacks = true
        b.switchBlockSettings.isChecked = state.blockSettings
        b.switchBlockDateTime.isChecked = state.blockDateTime
        b.switchGlobalPass.isChecked = state.allowGlobalPass
        suppressSwitchCallbacks = false

        // Appearance pills
        updateThemePills()

        // System guards list
        renderSystemGuards()

        // Cool-off UI
        updateCoolOffUi()
    }

    private fun setThemeMode(mode: Int) {
        val ctx = context ?: return
        val repo = AppRepository.get(ctx)
        val current = repo.db.getMetaInt(StillApp.KEY_THEME_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        if (current == mode) return
        repo.db.putMeta(StillApp.KEY_THEME_MODE, mode)
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun updateThemePills() {
        val ctx = context ?: return
        val mode = AppRepository.get(ctx).db.getMetaInt(
            StillApp.KEY_THEME_MODE,
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        )
        val pairs = listOf(
            b.themeSystem to AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            b.themeLight to AppCompatDelegate.MODE_NIGHT_NO,
            b.themeDark to AppCompatDelegate.MODE_NIGHT_YES
        )
        pairs.forEach { (tv, m) ->
            if (m == mode) {
                tv.setBackgroundResource(R.drawable.bg_chip_active)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_on_accent))
            } else {
                tv.setBackgroundResource(R.color.transparent)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_secondary))
            }
        }
    }

    private fun renderSystemGuards() {
        val ctx = context ?: return
        b.systemGuardsContainer.removeAllViews()
        val inflater = LayoutInflater.from(ctx)

        data class GuardItem(
            val title: String,
            val desc: String,
            val active: Boolean,
            val onClick: () -> Unit
        )

        val accSetting = PermissionHelper.hasAccessibility(ctx)
        val accLive = app.still.focus.service.GuardController.isAccessibilityConnected()
        val guards = listOf(
            GuardItem(
                title = "Usage Access",
                desc = "Measures exact daily screen time for every app.",
                active = PermissionHelper.hasUsageAccess(ctx),
                onClick = { PermissionHelper.openUsageAccessSettings(ctx) }
            ),
            GuardItem(
                title = "App Guard Service",
                desc = if (accSetting && !accLive) {
                    "Service paused by Android. Toggle OFF then ON in Settings."
                } else {
                    "Enforces lockouts and blocks tampering in Settings."
                },
                active = accSetting && accLive,
                onClick = { PermissionHelper.openAccessibilitySettings(ctx) }
            ),
            GuardItem(
                title = "Display Over Apps",
                desc = "Draws the calm lock curtain instantaneously.",
                active = PermissionHelper.hasOverlay(ctx),
                onClick = { PermissionHelper.openOverlaySettings(ctx) }
            ),
            GuardItem(
                title = "Uninstall Lock",
                desc = "Device Admin blocks removing Still directly.",
                active = PermissionHelper.hasDeviceAdmin(ctx),
                onClick = { runCatching { adminLauncher.launch(PermissionHelper.createDeviceAdminIntent(ctx)) } }
            ),
            GuardItem(
                title = "Battery Unrestricted",
                desc = "Prevents Android from pausing background guarding.",
                active = PermissionHelper.isBatteryUnrestricted(ctx),
                onClick = { PermissionHelper.openBatterySettings(ctx) }
            )
        )

        guards.forEach { g ->
            val row = ItemGuardRowBinding.inflate(inflater, b.systemGuardsContainer, false)
            row.txtGuardTitle.text = g.title
            row.txtGuardDesc.text = g.desc
            if (g.active) {
                row.statusIconWrap.setBackgroundResource(R.drawable.bg_pill_sage)
                row.imgGuardStatus.setImageResource(R.drawable.ic_check)
                row.imgGuardStatus.setColorFilter(ContextCompat.getColor(ctx, R.color.accent))
                row.txtGuardAction.text = "Active"
                row.txtGuardAction.setBackgroundResource(R.drawable.bg_pill_sage)
                row.txtGuardAction.setTextColor(ContextCompat.getColor(ctx, R.color.accent))
            } else {
                row.statusIconWrap.setBackgroundResource(R.drawable.bg_muted_box)
                row.imgGuardStatus.setImageResource(R.drawable.ic_lock)
                row.imgGuardStatus.setColorFilter(ContextCompat.getColor(ctx, R.color.ink_tertiary))
                row.txtGuardAction.text = "Fix"
                row.txtGuardAction.setBackgroundResource(R.drawable.bg_pill_warn)
                row.txtGuardAction.setTextColor(ContextCompat.getColor(ctx, R.color.warn))
            }
            row.root.setOnClickListener { g.onClick() }
            b.systemGuardsContainer.addView(row.root)
        }

        renderOemKeepAlive(inflater)
    }

    private fun renderOemKeepAlive(inflater: LayoutInflater) {
        val ctx = context ?: return
        b.oemGuardsContainer.removeAllViews()
        val family = PermissionHelper.getDeviceFamily()
        b.txtKeepAliveHeader.text = "KEEP ALIVE · ${family.displayLabel.uppercase()}"

        data class ShortcutItem(
            val title: String,
            val desc: String,
            val onClick: () -> Unit
        )

        val shortcuts = when (family) {
            app.still.focus.util.DeviceFamily.XIAOMI -> listOf(
                ShortcutItem(
                    title = "Autostart",
                    desc = "Allow Still to stay alive and restart after reboot.",
                    onClick = { PermissionHelper.openMiuiAutostart(ctx) }
                ),
                ShortcutItem(
                    title = "Background Pop-ups",
                    desc = "Set 'Display pop-up windows in background' to Always allow.",
                    onClick = { PermissionHelper.openMiuiPermissions(ctx) }
                ),
                ShortcutItem(
                    title = "Lock in Memory (Boost Speed)",
                    desc = "Security → Boost speed → Lock apps → turn ON Still so Clear All never kills it.",
                    onClick = { PermissionHelper.openMiuiLockApps(ctx) }
                )
            )
            app.still.focus.util.DeviceFamily.SAMSUNG -> listOf(
                ShortcutItem(
                    title = "Never Sleeping Apps",
                    desc = "Add Still to Battery → Background usage limits → Never sleeping apps.",
                    onClick = { PermissionHelper.openSamsungBatteryLimits(ctx) }
                )
            )
            app.still.focus.util.DeviceFamily.HUAWEI -> listOf(
                ShortcutItem(
                    title = "App Launch (Manual)",
                    desc = "Enable Auto-launch, Secondary launch & Run in background for Still.",
                    onClick = { PermissionHelper.openHuaweiAppLaunch(ctx) }
                )
            )
            app.still.focus.util.DeviceFamily.OPPO_ONEPLUS -> listOf(
                ShortcutItem(
                    title = "Auto-Launch & Background",
                    desc = "Allow Still to run automatically and stay unrestricted in background.",
                    onClick = { PermissionHelper.openOppoAutoLaunch(ctx) }
                )
            )
            app.still.focus.util.DeviceFamily.VIVO -> listOf(
                ShortcutItem(
                    title = "Autostart & High Power",
                    desc = "Enable Autostart and Allow high background power usage for Still.",
                    onClick = { PermissionHelper.openVivoAutoStart(ctx) }
                )
            )
            app.still.focus.util.DeviceFamily.STANDARD -> listOf(
                ShortcutItem(
                    title = "Background App Settings",
                    desc = "Keep Battery set to Unrestricted so Android never pauses Still.",
                    onClick = { PermissionHelper.openAppInfo(ctx) }
                )
            )
        }

        shortcuts.forEach { s ->
            val row = ItemGuardRowBinding.inflate(inflater, b.oemGuardsContainer, false)
            row.txtGuardTitle.text = s.title
            row.txtGuardDesc.text = s.desc
            row.statusIconWrap.setBackgroundResource(R.drawable.bg_muted_box)
            row.imgGuardStatus.setImageResource(R.drawable.ic_nav_shield)
            row.imgGuardStatus.setColorFilter(ContextCompat.getColor(ctx, R.color.ink_secondary))
            row.txtGuardAction.text = "Open"
            row.txtGuardAction.setBackgroundResource(R.drawable.bg_muted_box)
            row.txtGuardAction.setTextColor(ContextCompat.getColor(ctx, R.color.ink_primary))
            row.root.setOnClickListener { s.onClick() }
            b.oemGuardsContainer.addView(row.root)
        }
    }

    private fun updateCoolOffUi() {
        val ctx = context ?: return
        val state = AppRepository.get(ctx).getShieldState()
        when {
            state.isUnlockedWindow -> {
                b.txtCoolOffTitle.text = "Unlock window is open"
                b.txtCoolOffDesc.text = "Anti-tamper guards are paused temporarily so you can change settings or uninstall Still."
                b.txtCoolOffTimer.visibility = View.VISIBLE
                b.txtCoolOffTimer.setTextColor(ContextCompat.getColor(ctx, R.color.pass))
                b.txtCoolOffTimer.text = TimeFormat.msCompactCountdown(state.unlockedWindowRemainingMs)
                b.btnCoolOff.text = "Re-lock Shield now"
            }
            state.coolOffActive -> {
                b.txtCoolOffTitle.text = "Cool-off in progress"
                b.txtCoolOffDesc.text = "Shield stays locked until this real-time timer reaches zero. Changing your clock won't speed it up."
                b.txtCoolOffTimer.visibility = View.VISIBLE
                b.txtCoolOffTimer.setTextColor(ContextCompat.getColor(ctx, R.color.warn))
                b.txtCoolOffTimer.text = TimeFormat.msLongCountdown(state.coolOffRemainingMs)
                b.btnCoolOff.text = "Cancel cool-off & stay locked"
            }
            else -> {
                b.txtCoolOffTitle.text = "Need to remove Still?"
                b.txtCoolOffDesc.text = "Start a 24-hour real-time cool-off. When it completes, Shield pauses for 15 minutes so you can legitimately adjust settings or uninstall."
                b.txtCoolOffTimer.visibility = View.GONE
                b.btnCoolOff.text = "Start 24-hour cool-off"
            }
        }
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }
}
