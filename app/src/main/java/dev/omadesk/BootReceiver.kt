package dev.omadesk

import dev.omadesk.config.Prefs
import dev.omadesk.config.Sys

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** Re-applies the hidden Developer options flag at boot when enabled. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return
        Prefs.init(context)
        if (Prefs.hideDevOptions && Sys.canWrite(context)) {
            Sys.applyHideDevOptions(context, enable = true, syncBoot = false)
        }
    }

    companion object {
        fun syncEnabled(ctx: Context, enabled: Boolean) {
            runCatching {
                val app = ctx.applicationContext
                app.packageManager.setComponentEnabledSetting(
                    ComponentName(app, BootReceiver::class.java),
                    if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
    }
}
