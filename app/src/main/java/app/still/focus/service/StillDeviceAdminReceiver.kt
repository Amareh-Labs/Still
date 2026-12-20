package app.still.focus.service

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import app.still.focus.data.AppRepository

/**
 * Minimal Device Admin receiver whose sole purpose is to prevent accidental
 * or impulsive uninstallation of Still while protection is active.
 */
class StillDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        val repo = AppRepository.get(context)
        return if (repo.isShieldActivelyGuarding()) {
            "Uninstall is locked. You reached your commitment — please wait until tomorrow's reset or complete the 24-hour cool-off inside Still before removing protection."
        } else {
            "Deactivating allows Still to be uninstalled."
        }
    }

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        GuardMonitorService.ensureRunning(context)
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
    }
}
