package ua.sunline.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts live mode and the periodic refresh after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val prefs = Prefs(context)
                if (!prefs.isConfigured) return
                SunlineWidget.schedulePeriodic(context)
                runCatching { LiveService.sync(context) }
            }
        }
    }
}
