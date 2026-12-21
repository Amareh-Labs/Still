package app.still.focus.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import app.still.focus.R
import app.still.focus.data.AppRepository
import app.still.focus.databinding.ActivityMainBinding
import app.still.focus.service.GuardMonitorService

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private var currentTabId = R.id.nav_today

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val repo = AppRepository.get(this)
        if (!repo.getShieldState().onboardingDone) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }

        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        GuardMonitorService.ensureRunning(this)
        app.still.focus.service.GuardController.attachContext(this)

        if (savedInstanceState == null) {
            val startTab = intent.getIntExtra(EXTRA_START_TAB, R.id.nav_today)
            b.bottomNav.selectedItemId = startTab
            showTab(startTab)
        } else {
            currentTabId = savedInstanceState.getInt(KEY_TAB, R.id.nav_today)
        }

        b.bottomNav.setOnItemSelectedListener { item ->
            if (item.itemId != currentTabId) {
                showTab(item.itemId)
            }
            true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val tab = intent.getIntExtra(EXTRA_START_TAB, -1)
        if (tab != -1 && ::b.isInitialized) {
            b.bottomNav.selectedItemId = tab
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, currentTabId)
    }

    fun switchToTab(tabId: Int) {
        if (::b.isInitialized) {
            b.bottomNav.selectedItemId = tabId
        }
    }

    private fun showTab(tabId: Int) {
        currentTabId = tabId
        val fragment: Fragment = when (tabId) {
            R.id.nav_focus -> FocusFragment()
            R.id.nav_apps -> AppsFragment()
            R.id.nav_shield -> ShieldFragment()
            else -> TodayFragment()
        }
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
            .replace(R.id.fragmentContainer, fragment)
            .commit()
    }

    companion object {
        private const val KEY_TAB = "active_tab"
        const val EXTRA_START_TAB = "start_tab"
    }
}
