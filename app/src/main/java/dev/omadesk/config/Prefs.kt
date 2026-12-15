package dev.omadesk.config

import dev.omadesk.wm.*

import dev.omadesk.touchpad.TouchpadMath
import dev.omadesk.ui.C
import dev.omadesk.ui.Themes
import dev.omadesk.wm.BarEdge
import dev.omadesk.wm.BarLayout
import dev.omadesk.wm.LayoutKind

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject

object Prefs {
    /** The dock is out of the way while the workspace has windows and slides back in on demand. */
    const val DOCK_AUTO = 0
    /** The dock is always on screen. */
    const val DOCK_ALWAYS = 1
    /** No dock: running apps stay in the top bar. */
    const val DOCK_OFF = 2

    /** Launcher icon mode: 0 = Auto (follows OS light/dark), 1 = Light, 2 = Dark. */
    const val ICON_AUTO = 0
    const val ICON_LIGHT = 1
    const val ICON_DARK = 2

    private lateinit var sp: SharedPreferences
    lateinit var files: java.io.File
        private set

    fun init(ctx: Context) {
        if (!::sp.isInitialized) {
            sp = ctx.applicationContext.getSharedPreferences("omadesk", Context.MODE_PRIVATE)
            files = ctx.applicationContext.filesDir
            C.apply(ctx)
        }
    }

    var pinned: List<String>
        get() = (sp.getString("pinned", null) ?: "com.android.chrome,com.android.settings,com.android.fileexplorer,com.mi.android.globalFileexplorer")
            .split(',').filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("pinned", v.joinToString(",")).apply()

    /** Bind external mice and touchpads to the monitor while it is connected. */
    var autoMouse: Boolean
        get() = sp.getBoolean("autoMouse", true)
        set(v) = sp.edit().putBoolean("autoMouse", v).apply()

    /** Force every new window on the monitor to 1:1 scale instead of Xiaomi's shrunken floating window. */
    var fullScale: Boolean
        get() = sp.getBoolean("fullScale", true)
        set(v) = sp.edit().putBoolean("fullScale", v).apply()

    /** Turn the phone panel off while the monitor is connected. */
    var panelOff: Boolean
        get() = sp.getBoolean("panelOff", false)
        set(v) = sp.edit().putBoolean("panelOff", v).apply()

    /** Keep the warm night-light tint over the monitor. */
    var nightLight: Boolean
        get() = sp.getBoolean("nightLight", false)
        set(v) = sp.edit().putBoolean("nightLight", v).apply()

    /** True while we are the ones holding Xiaomi's window dots off, so we know to turn them back on. */
    var dotsManaged: Boolean
        get() = sp.getBoolean("dotsManaged", false)
        set(v) = sp.edit().putBoolean("dotsManaged", v).apply()

    /** Interface size on the monitor, in percent of its native density. */
    var scale: Int
        get() = sp.getInt("scale", 100)
        set(v) = sp.edit().putInt("scale", v).apply()

    /** Show the phone's notifications on the monitor. */
    var notifications: Boolean
        get() = sp.getBoolean("notifications", true)
        set(v) = sp.edit().putBoolean("notifications", v).apply()

    /** Turn off the desktop's window animations (open, maximize, minimize) for motion sensitivity. */
    var reduceMotion: Boolean
        get() = sp.getBoolean("reduceMotion", false)
        set(v) = sp.edit().putBoolean("reduceMotion", v).apply()

    /** Open the touchpad on the phone when a monitor is connected and no mouse is attached. */
    var autoTouchpad: Boolean
        get() = sp.getBoolean("autoTouchpad", true)
        set(v) = sp.edit().putBoolean("autoTouchpad", v).apply()

    /** On-screen touchpad pointer speed in percent (20..300, 100 is default). */
    var touchpadSensitivity: Int
        get() = sp.getInt("touchpadSensitivity", 100).coerceIn(TouchpadMath.MIN_SENSITIVITY, TouchpadMath.MAX_SENSITIVITY)
        set(v) = sp.edit().putInt("touchpadSensitivity", v.coerceIn(TouchpadMath.MIN_SENSITIVITY, TouchpadMath.MAX_SENSITIVITY)).apply()

    /** Two-finger scroll speed in percent (25..250, 100 is default). */
    var touchpadScrollSpeed: Int
        get() = sp.getInt("touchpadScrollSpeed", 100).coerceIn(TouchpadMath.MIN_SCROLL_SPEED, TouchpadMath.MAX_SCROLL_SPEED)
        set(v) = sp.edit().putInt("touchpadScrollSpeed", v.coerceIn(TouchpadMath.MIN_SCROLL_SPEED, TouchpadMath.MAX_SCROLL_SPEED)).apply()

    /** MacBook-style speed curve: slow moves are extra precise, fast flicks cross the monitor. */
    var touchpadAccel: Boolean
        get() = sp.getBoolean("touchpadAccel", true)
        set(v) = sp.edit().putBoolean("touchpadAccel", v).apply()

    /** Content follows your fingers (macOS / phone style). */
    var touchpadNaturalScroll: Boolean
        get() = sp.getBoolean("touchpadNaturalScroll", true)
        set(v) = sp.edit().putBoolean("touchpadNaturalScroll", v).apply()

    /** Glide briefly after lifting two fingers from a fast scroll. */
    var touchpadInertia: Boolean
        get() = sp.getBoolean("touchpadInertia", true)
        set(v) = sp.edit().putBoolean("touchpadInertia", v).apply()

    /** Tap the touchpad surface to click instead of pressing the bottom buttons. */
    var touchpadTapClick: Boolean
        get() = sp.getBoolean("touchpadTapClick", true)
        set(v) = sp.edit().putBoolean("touchpadTapClick", v).apply()

    /** Drag windows and selections with three fingers without holding a button. */
    var touchpadThreeFingerDrag: Boolean
        get() = sp.getBoolean("touchpadThreeFingerDrag", false)
        set(v) = sp.edit().putBoolean("touchpadThreeFingerDrag", v).apply()

    /** Taptic-style micro vibrations on clicks, snaps, and gesture detents. */
    var touchpadHaptics: Boolean
        get() = sp.getBoolean("touchpadHaptics", true)
        set(v) = sp.edit().putBoolean("touchpadHaptics", v).apply()

    /** Default OLED power mode when opening the touchpad: 0 = Normal, 1 = Dim, 2 = Blackout. */
    var touchpadDefaultOled: Int
        get() = sp.getInt("touchpadDefaultOled", 1).coerceIn(0, 2)
        set(v) = sp.edit().putInt("touchpadDefaultOled", v.coerceIn(0, 2)).apply()

    /** Screen brightness percentage (1..50) used when the touchpad is in Dim mode. */
    var touchpadDimBrightness: Int
        get() = sp.getInt("touchpadDimBrightness", 3).coerceIn(1, 50)
        set(v) = sp.edit().putInt("touchpadDimBrightness", v.coerceIn(1, 50)).apply()

    /** Auto-enter OLED Blackout after N seconds of no touch (0 = off, up to 300). */
    var touchpadIdleBlackout: Int
        get() = sp.getInt("touchpadIdleBlackout", 0).coerceIn(0, 300)
        set(v) = sp.edit().putInt("touchpadIdleBlackout", v.coerceIn(0, 300)).apply()

    /** Draw subtle accent halos only while fingers are touching the pad. */
    var touchpadTouchGlow: Boolean
        get() = sp.getBoolean("touchpadTouchGlow", true)
        set(v) = sp.edit().putBoolean("touchpadTouchGlow", v).apply()

    /** Prevent the phone display from sleeping while the touchpad screen is open. */
    var touchpadKeepAwake: Boolean
        get() = sp.getBoolean("touchpadKeepAwake", true)
        set(v) = sp.edit().putBoolean("touchpadKeepAwake", v).apply()

    /** Allow two-finger pinch/spread to send Ctrl+- / Ctrl+= zoom shortcuts. */
    var touchpadPinchZoom: Boolean
        get() = sp.getBoolean("touchpadPinchZoom", true)
        set(v) = sp.edit().putBoolean("touchpadPinchZoom", v).apply()

    /** Allow inward bezel swipes from the left/right edges (Back / Quick Settings). */
    var touchpadEdgeSwipes: Boolean
        get() = sp.getBoolean("touchpadEdgeSwipes", true)
        set(v) = sp.edit().putBoolean("touchpadEdgeSwipes", v).apply()

    /** Bring up the phone's keyboard when a text field is picked on the monitor and no keyboard is attached. */
    var autoKeyboard: Boolean
        get() = sp.getBoolean("autoKeyboard", false)
        set(v) = sp.edit().putBoolean("autoKeyboard", v).apply()

    /** Omadesk has paired with the phone's Wireless debugging at least once. */
    var paired: Boolean
        get() = sp.getBoolean("paired", false)
        set(v) { if (paired != v) sp.edit().putBoolean("paired", v).apply() }

    /** The first-run setup guide has been finished or skipped. */
    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(v) = sp.edit().putBoolean("onboarded", v).apply()


    /** Recent Quake console commands, oldest first. */
    var shellHistory: List<String>
        get() = (sp.getString("shellHistory", "") ?: "").split('\n').filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("shellHistory", v.joinToString("\n")).apply()

    /** Shortcut overrides as `id=key:mods` pairs; the keymap reads and writes them. */
    var keyOverrides: String
        get() = sp.getString("keyOverrides", "") ?: ""
        set(v) = sp.edit().putString("keyOverrides", v).apply()

    /** The chosen desktop theme: an Omarchy theme id, or "dynamic" for the OS palette. */
    var themeName: String
        get() = sp.getString("themeName", Themes.DEFAULT) ?: Themes.DEFAULT
        set(v) = sp.edit().putString("themeName", v).apply()

    /** Bar background: 0 clear, 1 glassy, 2 opaque. */
    var barBackground: Int
        get() = sp.getInt("barBackground", 0)
        set(v) = sp.edit().putInt("barBackground", v).apply()

    /** Which edge of the monitor the bar sits on. */
    var barEdge: BarEdge
        get() = BarEdge.entries.firstOrNull { it.name == sp.getString("barEdge", null) } ?: BarEdge.TOP
        set(v) = sp.edit().putString("barEdge", v.name).apply()

    /** Widget order per bar section (see [BarLayout]); empty means the default order. */
    var barOrder: String
        get() = sp.getString("barOrder", "") ?: ""
        set(v) = sp.edit().putString("barOrder", v).apply()

    /** Dock behaviour: [DOCK_AUTO], [DOCK_ALWAYS] or [DOCK_OFF]. */
    var dockMode: Int
        get() = sp.getInt("dockMode", DOCK_AUTO)
        set(v) = sp.edit().putInt("dockMode", v).apply()

    /** Window gaps between tiles. */
    var gaps: Boolean
        get() = sp.getBoolean("gaps", true)
        set(v) = sp.edit().putBoolean("gaps", v).apply()

    /** Tiling window manager on the monitor. */
    var tiling: Boolean
        get() = sp.getBoolean("tiling", true)
        set(v) = sp.edit().putBoolean("tiling", v).apply()

    /** Number of virtual workspaces on the monitor. */
    var wsCount: Int
        get() = sp.getInt("wsCount", 5)
        set(v) = sp.edit().putInt("wsCount", v).apply()

    /** Workspace shown last, restored when the desktop comes back. */
    var activeWorkspace: Int
        get() = sp.getInt("activeWorkspace", 1)
        set(v) = sp.edit().putInt("activeWorkspace", v).apply()

    /** Workspace remembered for an app (0 = none yet). */
    fun workspaceOf(pkg: String) = sp.getInt("ws:$pkg", 0)
    fun setWorkspace(pkg: String, ws: Int) = sp.edit().putInt("ws:$pkg", ws).apply()

    // Rules are read on every window refresh, so the decoded list is kept until it changes.
    private var rulesCache: List<AppRule>? = null

    /** Per-app window rules the user set; the shipped defaults live in [Rules]. */
    var rules: List<AppRule>
        get() = rulesCache ?: decodeRules(sp.getString("rules", null)).also { rulesCache = it }
        set(v) {
            rulesCache = v
            sp.edit().putString("rules", encodeRules(v)).apply()
        }

    fun setRule(rule: AppRule) { rules = Rules.put(rules, rule) }
    fun deleteRule(pkg: String) { rules = Rules.remove(rules, pkg) }
    fun resetRules() { rules = emptyList() }

    private fun decodeRules(raw: String?): List<AppRule> {
        if (raw.isNullOrEmpty()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val pkg = o.optString("pkg").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                AppRule(
                    pkg,
                    when (o.optString("float")) {
                        "always" -> FloatMode.Always
                        "never" -> FloatMode.Never
                        else -> FloatMode.Default
                    },
                    o.optInt("workspace", 0),
                    o.optBoolean("remember", false),
                    o.optBoolean("maximize", false),
                    o.optInt("dpi", if (o.optBoolean("phoneDpi", false)) -1 else 0),
                    o.optInt("maxWidth", 0),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun encodeRules(list: List<AppRule>): String {
        val arr = JSONArray()
        for (r in list) arr.put(JSONObject().apply {
            put("pkg", r.pkg)
            if (r.float != FloatMode.Default) put("float", if (r.float == FloatMode.Always) "always" else "never")
            if (r.workspace > 0) put("workspace", r.workspace)
            if (r.remember) put("remember", true)
            if (r.maximize) put("maximize", true)
            if (r.dpi != 0) put("dpi", r.dpi)
            if (r.maxWidth != 0) put("maxWidth", r.maxWidth)
        })
        return arr.toString()
    }

    /** Layout of a workspace, as a LayoutKind index. */
    fun wsLayout(ws: Int) = sp.getInt("wsLayout:$ws", LayoutKind.Dwindle.ordinal)
    fun setWsLayout(ws: Int, v: Int) = sp.edit().putInt("wsLayout:$ws", v).apply()

    /** Master split of a workspace, 0.25..0.75. */
    fun wsRatio(ws: Int) = sp.getFloat("wsRatio:$ws", 0.5f)
    fun setWsRatio(ws: Int, v: Float) = sp.edit().putFloat("wsRatio:$ws", v).apply()


    /** Switch the phone to do-not-disturb while a monitor is connected. */
    var dockDnd: Boolean
        get() = sp.getBoolean("dockDnd", false)
        set(v) = sp.edit().putBoolean("dockDnd", v).apply()

    /** Navigation settings as they were before full screen changed them ("" = nothing to restore). */
    var navSaved: String
        get() = sp.getString("navSaved", "") ?: ""
        set(v) = sp.edit().putString("navSaved", v).apply()

    var dndManaged: Boolean
        get() = sp.getBoolean("dndManaged", false)
        set(v) = sp.edit().putBoolean("dndManaged", v).apply()

    /** Apps the user last left maximized open maximized again. */
    fun maximized(pkg: String) = sp.getBoolean("m:$pkg", false)
    fun setMaximized(pkg: String, v: Boolean) { if (maximized(pkg) != v) sp.edit().putBoolean("m:$pkg", v).apply() }

    /** -1 = the user's own photo (stored as wallpaper.jpg), otherwise a built-in preset. */
    var wallpaper: Int
        get() = sp.getInt("wallpaper", 0)
        set(v) = sp.edit().putInt("wallpaper", v).apply()

    /** Launcher icon variant: [ICON_AUTO], [ICON_LIGHT], or [ICON_DARK]. */
    var iconMode: Int
        get() = sp.getInt("iconMode", ICON_AUTO).coerceIn(ICON_AUTO, ICON_DARK)
        set(v) = sp.edit().putInt("iconMode", v.coerceIn(ICON_AUTO, ICON_DARK)).apply()

    /** Most recent ADB port that connected, paired with [lastAdbPortBoot] to avoid stale reuse across reboots. */
    var lastAdbPort: Int
        get() = sp.getInt("lastAdbPort", 0)
        set(v) = sp.edit().putInt("lastAdbPort", v).apply()

    /** Boot count corresponding to [lastAdbPort]. */
    var lastAdbPortBoot: Int
        get() = sp.getInt("lastAdbPortBoot", -1)
        set(v) = sp.edit().putInt("lastAdbPortBoot", v).apply()

    /** Keep Developer options switched off for sensitive apps while keeping ADB toggles usable. */
    var hideDevOptions: Boolean
        get() = sp.getBoolean("hideDevOptions", false)
        set(v) = sp.edit().putBoolean("hideDevOptions", v).apply()

    fun bounds(pkg: String): Rect? = sp.getString("b3:$pkg", null)?.let(Rect::unflattenFromString)

    fun saveBounds(pkg: String, r: Rect) = sp.edit().putString("b3:$pkg", r.flattenToString()).apply()
}
