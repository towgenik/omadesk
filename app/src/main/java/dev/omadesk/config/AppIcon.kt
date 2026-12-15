package dev.omadesk.config

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * Synchronizes the active launcher `<activity-alias>` (`.LauncherLight` / `.LauncherDark`) with the user's
 * preference and Android OS light/dark mode. Xiaomi HyperOS Launcher ignores `-night` resource qualifiers
 * on third-party adaptive icons, whereas toggling an `<activity-alias>` triggers `ACTION_PACKAGE_CHANGED`
 * so the home screen reloads the icon reliably.
 */
object AppIcon {
    private const val LIGHT_ALIAS = "dev.omadesk.LauncherLight"
    private const val DARK_ALIAS = "dev.omadesk.LauncherDark"

    fun sync(ctx: Context, config: Configuration = ctx.resources.configuration) {
        try {
            val app = ctx.applicationContext
            Prefs.init(app)
            val wantDark = when (Prefs.iconMode) {
                Prefs.ICON_LIGHT -> false
                Prefs.ICON_DARK -> true
                else -> (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            }
            val pm = app.packageManager
            val light = ComponentName(app, LIGHT_ALIAS)
            val dark = ComponentName(app, DARK_ALIAS)
            val lightState = pm.getComponentEnabledSetting(light)
            val darkState = pm.getComponentEnabledSetting(dark)
            // Manifest defaults: LauncherLight is enabled, LauncherDark is disabled.
            val lightEnabled = lightState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                lightState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            val darkEnabled = darkState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            if (wantDark && darkEnabled && !lightEnabled) return
            if (!wantDark && lightEnabled && !darkEnabled) return

            // Enable the target alias before disabling the old one so Android never sees zero launcher entries.
            val enableTarget = if (wantDark) dark else light
            val disableOld = if (wantDark) light else dark
            pm.setComponentEnabledSetting(
                enableTarget,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            pm.setComponentEnabledSetting(
                disableOld,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        } catch (e: Exception) {
            android.util.Log.w("Omadesk", "AppIcon sync failed", e)
        }
    }
}
