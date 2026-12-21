package app.still.focus.service

import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.still.focus.R
import app.still.focus.data.AppRepository
import app.still.focus.ui.MainActivity
import app.still.focus.util.TimeFormat

/**
 * Quick Settings Tile in Android's notification shade for 1-tap Focus Session access.
 */
class FocusTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val repo = AppRepository.get(this)
        val focus = repo.getActiveFocusState()
        if (!focus.active) {
            val pkgs = repo.getLastFocusPackages()
            if (pkgs.isNotEmpty()) {
                val mins = repo.getLastFocusMinutes()
                val label = repo.getLastFocusLabel()
                val strict = repo.getLastFocusStrict()
                repo.clock.startFocusSession(label, mins, pkgs, strict)
                GuardMonitorService.ensureRunning(this)
                GuardController.checkCurrentForegroundNow(this)
                updateTile()
                return
            }
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MainActivity.EXTRA_START_TAB, R.id.nav_focus)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    android.app.PendingIntent.getActivity(
                        this, 1001, intent,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val focus = AppRepository.get(this).getActiveFocusState()
        if (focus.active) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = "${focus.label} · ${TimeFormat.msShort(focus.remainingMs)}"
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = "Still Focus"
        }
        tile.updateTile()
    }
}
