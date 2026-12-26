package top.wsdx233.r2droid.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import top.wsdx233.r2droid.core.data.prefs.SettingsManager

/**
 * Restarts the keep-alive foreground service after a reboot or a vendor "quick boot",
 * so long running sessions are not lost when Android clears the process.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != ACTION_QUICKBOOT_POWERON &&
            action != ACTION_LOCKED_BOOT_COMPLETED
        ) {
            return
        }
        val appContext = context.applicationContext
        runCatching { SettingsManager.initialize(appContext) }
        if (SettingsManager.keepAliveNotification) {
            runCatching { KeepAliveService.start(appContext) }
        }
    }

    private companion object {
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        const val ACTION_LOCKED_BOOT_COMPLETED = "android.intent.action.LOCKED_BOOT_COMPLETED"
    }
}
