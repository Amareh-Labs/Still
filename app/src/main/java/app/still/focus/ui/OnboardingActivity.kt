package app.still.focus.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import app.still.focus.R
import app.still.focus.data.AppRepository
import app.still.focus.databinding.ActivityOnboardingBinding
import app.still.focus.databinding.ItemGuardRowBinding
import app.still.focus.service.GuardMonitorService
import app.still.focus.util.PermissionHelper

class OnboardingActivity : AppCompatActivity() {

    private lateinit var b: ActivityOnboardingBinding

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshChecklist()
    }

    private val adminLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshChecklist()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.btnContinue.setOnClickListener {
            AppRepository.get(this).setOnboardingDone(true)
            GuardMonitorService.ensureRunning(this)
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }

        b.txtSkipSetup.setOnClickListener {
            AppRepository.get(this).setOnboardingDone(true)
            GuardMonitorService.ensureRunning(this)
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshChecklist()
    }

    private fun refreshChecklist() {
        b.setupChecklistContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)

        data class GuardSpec(
            val title: String,
            val desc: String,
            val granted: Boolean,
            val onClick: () -> Unit
        )

        val guards = mutableListOf(
            GuardSpec(
                title = "Usage Access",
                desc = "Reads today's real screen time for each app.",
                granted = PermissionHelper.hasUsageAccess(this),
                onClick = { PermissionHelper.openUsageAccessSettings(this) }
            ),
            GuardSpec(
                title = "App Guard Service",
                desc = "Instantly locks apps and blocks tampering in Settings.",
                granted = PermissionHelper.hasAccessibility(this),
                onClick = { PermissionHelper.openAccessibilitySettings(this) }
            ),
            GuardSpec(
                title = "Display Over Apps",
                desc = "Pulls the calm lock curtain up without delay.",
                granted = PermissionHelper.hasOverlay(this),
                onClick = { PermissionHelper.openOverlaySettings(this) }
            ),
            GuardSpec(
                title = "Uninstall Lock",
                desc = "Device Admin blocks removing Still impulsively.",
                granted = PermissionHelper.hasDeviceAdmin(this),
                onClick = { runCatching { adminLauncher.launch(PermissionHelper.createDeviceAdminIntent(this)) } }
            )
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            guards.add(
                GuardSpec(
                    title = "Notifications",
                    desc = "Shows live countdown during a 5-min emergency pass.",
                    granted = PermissionHelper.hasNotificationPermission(this),
                    onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                )
            )
        }

        guards.forEach { spec ->
            val row = ItemGuardRowBinding.inflate(inflater, b.setupChecklistContainer, false)
            row.txtGuardTitle.text = spec.title
            row.txtGuardDesc.text = spec.desc
            if (spec.granted) {
                row.statusIconWrap.setBackgroundResource(R.drawable.bg_pill_sage)
                row.imgGuardStatus.setImageResource(R.drawable.ic_check)
                row.imgGuardStatus.setColorFilter(ContextCompat.getColor(this, R.color.accent))
                row.txtGuardAction.text = "Ready"
                row.txtGuardAction.setBackgroundResource(R.drawable.bg_pill_sage)
                row.txtGuardAction.setTextColor(ContextCompat.getColor(this, R.color.accent))
            } else {
                row.statusIconWrap.setBackgroundResource(R.drawable.bg_muted_box)
                row.imgGuardStatus.setImageResource(R.drawable.ic_lock)
                row.imgGuardStatus.setColorFilter(ContextCompat.getColor(this, R.color.ink_tertiary))
                row.txtGuardAction.text = "Enable"
                row.txtGuardAction.setBackgroundResource(R.drawable.bg_pill_warn)
                row.txtGuardAction.setTextColor(ContextCompat.getColor(this, R.color.warn))
            }
            row.root.setOnClickListener { spec.onClick() }
            b.setupChecklistContainer.addView(row.root)
        }

        val readyCount = PermissionHelper.coreGuardsCount(this)
        b.btnContinue.text = if (readyCount == 4) {
            "Start using Still"
        } else {
            "Continue ($readyCount of 4 enabled)"
        }
    }
}
