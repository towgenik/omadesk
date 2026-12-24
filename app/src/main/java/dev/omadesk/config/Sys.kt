package dev.omadesk.config

import dev.omadesk.wm.*

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.Display
import dev.omadesk.BootReceiver
import dev.omadesk.DeskService
import dev.omadesk.adb.DebugSwitchState
import dev.omadesk.adb.debugSwitchState

object Sys {
    private val FLAGS = listOf("force_desktop_mode_on_external_displays", "enable_freeform_support", "force_resizable_activities")
    private const val SERVICE = "dev.omadesk/dev.omadesk.DeskService"

    fun canWrite(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun flagsOn(ctx: Context) = FLAGS.all { Settings.Global.getInt(ctx.contentResolver, it, 0) == 1 }

    fun enableFlags(ctx: Context) = FLAGS.forEach { Settings.Global.putInt(ctx.contentResolver, it, 1) }

    fun serviceOn(ctx: Context) =
        (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').any { it.startsWith("dev.omadesk/") }

    fun enableService(ctx: Context) {
        val cr = ctx.contentResolver
        val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (cur.isEmpty()) SERVICE else "$cur:$SERVICE")
        Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    fun disableService(ctx: Context) {
        val cr = ctx.contentResolver
        val others = (Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').filter { it.isNotEmpty() && !it.startsWith("dev.omadesk/") }.joinToString(":")
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others)
        if (others.isEmpty()) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
    }

    /**
     * HyperOS kills the app when it is swiped away from recents (or by "clear all"), and Android then lists the
     * taskbar service as crashed without starting it again. If the service is switched on but not running,
     * switch it off and on, which makes the system bind it afresh.
     */
    fun ensureServiceBound(ctx: Context) {
        val app = ctx.applicationContext
        if (!canWrite(app) || !serviceOn(app) || DeskService.instance != null) return
        toggleService(app)
    }

    /**
     * Switches the service off and on again so the system reconnects it. A reconnect recreates the
     * accessibility overlay tokens for every connected display, which is what recovers a display
     * hot-plugged after the service first bound (see DeskHotplugPolicy).
     */
    fun rebindService(ctx: Context) {
        val app = ctx.applicationContext
        if (!canWrite(app) || !serviceOn(app)) return
        toggleService(app)
    }

    private fun toggleService(app: Context, delayMs: Long = 700) {
        val cr = app.contentResolver
        val others = (Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').filter { it.isNotEmpty() && !it.startsWith("dev.omadesk/") }.joinToString(":")
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (others.isEmpty()) SERVICE else "$others:$SERVICE")
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }, delayMs)
    }

    fun applyHideDevOptions(ctx: Context, enable: Boolean, syncBoot: Boolean = true): Boolean {
        val cr = ctx.contentResolver
        return try {
            if (enable) {
                Settings.Global.putInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
                Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
            } else {
                Settings.Global.putInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
            }
            if (syncBoot) BootReceiver.syncEnabled(ctx, enable)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openDevOptions(ctx: Context) {
        if (Prefs.hideDevOptions && canWrite(ctx)) {
            try { Settings.Global.putInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1) } catch (_: Throwable) {}
        }
        open(ctx, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    }

    fun openWirelessDebugging(ctx: Context) {
        if (Prefs.hideDevOptions && canWrite(ctx)) {
            try { Settings.Global.putInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1) } catch (_: Throwable) {}
        }
        val brand = Build.BRAND.lowercase()
        val highlighted = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (brand in setOf("xiaomi", "redmi", "poco")) {
            try {
                ctx.startActivity(highlighted)
                return
            } catch (_: Exception) {
            }
            open(ctx, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            return
        }
        val qsTile = Intent(TileService.ACTION_QS_TILE_PREFERENCES)
            .setPackage("com.android.settings")
            .putExtra(
                Intent.EXTRA_COMPONENT_NAME,
                ComponentName("com.android.settings", "com.android.settings.development.qstile.DevelopmentTiles\$WirelessDebugging"),
            )
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(qsTile)
        } catch (_: Exception) {
            try {
                ctx.startActivity(highlighted)
            } catch (_: Exception) {
                open(ctx, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            }
        }
    }

    fun openAppInfo(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
        }
    }

    fun openNotificationSettings(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
        }
    }

    fun devOptionsState(ctx: Context) =
        debugSwitchState(ctx, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)

    fun devOptionsOn(ctx: Context) = devOptionsState(ctx) != DebugSwitchState.OFF

    fun wifiConnected(ctx: Context): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    fun open(ctx: Context, action: String) {
        try { ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    fun monitor(ctx: Context): Display? = ctx.getSystemService(DisplayManager::class.java).displays
        .firstOrNull { it.displayId != 0 && it.flags and Display.FLAG_PRESENTATION != 0 }
}
