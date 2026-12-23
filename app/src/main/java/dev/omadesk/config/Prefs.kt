package dev.omadesk.config

import dev.omadesk.wm.*

import dev.omadesk.termux.TermuxAutoLaunch
import dev.omadesk.touchpad.DeckMode
import dev.omadesk.touchpad.GamepadMath
import dev.omadesk.touchpad.HapticsPolicy
import dev.omadesk.touchpad.MotionControls
import dev.omadesk.touchpad.TouchpadDefaults
import dev.omadesk.touchpad.TouchpadMath
import dev.omadesk.ui.C
import dev.omadesk.ui.Themes
import dev.omadesk.wm.BarEdge
import dev.omadesk.wm.BarLayout
import dev.omadesk.wm.LayoutKind
import dev.omadesk.wallpaper.LiveStyle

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

    /** Touchpad launch orientation: follow system, force landscape, or force portrait. */
    const val ORIENT_AUTO = 0
    const val ORIENT_LANDSCAPE = 1
    const val ORIENT_PORTRAIT = 2

    private lateinit var sp: SharedPreferences
    lateinit var files: java.io.File
        private set

    private val initLock = Any()
    @Volatile private var ready = false
    @Volatile private var keyOverridesPreInit: String? = null

    @Volatile private var _tpSensitivity = 100
    @Volatile private var _tpScrollSpeed = 100
    @Volatile private var _tpAccel = true
    @Volatile private var _tpNaturalScroll = true
    @Volatile private var _tpInertia = true
    @Volatile private var _tpTapClick = true
    @Volatile private var _tpThreeFingerDrag = false
    @Volatile private var _tpHaptics = true
    @Volatile private var _tpDefaultOled = 0
    @Volatile private var _tpDimBrightness = 3
    @Volatile private var _tpIdleBlackout = 0
    @Volatile private var _tpTouchGlow = true
    @Volatile private var _tpKeepAwake = true
    @Volatile private var _tpPinchZoom = true
    @Volatile private var _tpEdgeSwipes = true

    @Volatile private var _gpPreset = 0
    @Volatile private var _gpDeadzone = 14
    @Volatile private var _gpCurve = 1
    @Volatile private var _gpFloatingStick = true
    @Volatile private var _gpTriggerMode = 0
    @Volatile private var _gpSwapShoulders = false
    @Volatile private var _gpDpadBias = 0
    @Volatile private var _gpL3Latch = false
    @Volatile private var _gpMiniPad = true
    @Volatile private var _gpMiniPadMode = 0
    @Volatile private var _gpPadButton = false
    @Volatile private var _gpAnalogTrackpad = 0
    @Volatile private var _gpRumble = true
    @Volatile private var _gpGyroAim = false
    @Volatile private var _gpGyroSensitivity = 100
    @Volatile private var _gpGyroInvertY = false
    @Volatile private var _gpTiltSteer = false
    @Volatile private var _gpTiltSensitivity = 100
    @Volatile private var _gpTiltDeadzone = 5

    fun init(ctx: Context) {
        if (ready) return
        synchronized(initLock) {
            if (ready) return
            val app = ctx.applicationContext
            val prefs = app.getSharedPreferences("omadesk", Context.MODE_PRIVATE)
            val dir = app.filesDir
            // Publish the hot caches, files and SharedPreferences before ready so anyone observing
            // ready or entering init sees a complete configuration.
            loadHotCaches(prefs)
            keyOverridesPreInit?.let { prefs.edit().putString("keyOverrides", it).apply() }
            keyOverridesPreInit = null
            rulesCache?.let { prefs.edit().putString("rules", encodeRules(it)).apply() }
            files = dir
            sp = prefs
            C.apply(app)
            ready = true
        }
    }

    private fun persist(block: SharedPreferences.Editor.() -> Unit) {
        if (!ready) return
        val editor = sp.edit()
        editor.block()
        editor.apply()
    }

    private fun loadHotCaches(prefs: SharedPreferences) {
        _tpSensitivity = prefs.getInt("touchpadSensitivity", 100).coerceIn(TouchpadMath.MIN_SENSITIVITY, TouchpadMath.MAX_SENSITIVITY)
        _tpScrollSpeed = prefs.getInt("touchpadScrollSpeed", 100).coerceIn(TouchpadMath.MIN_SCROLL_SPEED, TouchpadMath.MAX_SCROLL_SPEED)
        _tpAccel = prefs.getBoolean("touchpadAccel", true)
        _tpNaturalScroll = prefs.getBoolean("touchpadNaturalScroll", true)
        _tpInertia = prefs.getBoolean("touchpadInertia", true)
        _tpTapClick = prefs.getBoolean("touchpadTapClick", true)
        _tpThreeFingerDrag = prefs.getBoolean("touchpadThreeFingerDrag", false)
        _tpHaptics = prefs.getBoolean("touchpadHaptics", true)
        _gpRumble = if (prefs.contains("gamepadRumble")) {
            prefs.getBoolean("gamepadRumble", true)
        } else {
            // One-time migration: the old shared haptics toggle becomes the initial rumble setting.
            HapticsPolicy.migratedRumble(null, _tpHaptics).also { migrated ->
                prefs.edit().putBoolean("gamepadRumble", migrated).apply()
            }
        }
        _tpDefaultOled = prefs.getInt("touchpadDefaultOled", 0).coerceIn(0, 2)
        _tpDimBrightness = prefs.getInt("touchpadDimBrightness", 3).coerceIn(1, 50)
        _tpIdleBlackout = prefs.getInt("touchpadIdleBlackout", 0).coerceIn(0, 300)
        _tpTouchGlow = prefs.getBoolean("touchpadTouchGlow", true)
        _tpKeepAwake = prefs.getBoolean("touchpadKeepAwake", true)
        _tpPinchZoom = prefs.getBoolean("touchpadPinchZoom", true)
        _tpEdgeSwipes = prefs.getBoolean("touchpadEdgeSwipes", true)

        _gpPreset = prefs.getInt("gamepadPreset", 0).coerceIn(0, 2)
        _gpDeadzone = prefs.getInt("gamepadDeadzone", 14).coerceIn(GamepadMath.MIN_DEADZONE_PCT, GamepadMath.MAX_DEADZONE_PCT)
        _gpCurve = prefs.getInt("gamepadCurve", 1).coerceIn(0, 2)
        _gpFloatingStick = prefs.getBoolean("gamepadFloatingStick", true)
        _gpTriggerMode = prefs.getInt("gamepadTriggerMode", 0).coerceIn(0, 1)
        _gpSwapShoulders = prefs.getBoolean("gamepadSwapShoulders", false)
        _gpDpadBias = prefs.getInt("gamepadDpadBias", 0).coerceIn(0, 1)
        _gpL3Latch = prefs.getBoolean("gamepadL3Latch", false)
        _gpMiniPad = prefs.getBoolean("gamepadMiniPad", true)
        _gpMiniPadMode = prefs.getInt("gamepadMiniPadMode", 0).coerceIn(0, 1)
        _gpPadButton = prefs.getBoolean("gamepadPadButton", false)
        _gpAnalogTrackpad = prefs.getInt("gamepadAnalogTrackpad", 0).coerceIn(0, 3)
        _gpGyroAim = prefs.getBoolean("gamepadGyroAim", false)
        _gpGyroSensitivity = prefs.getInt("gamepadGyroSensitivity", 100)
            .coerceIn(MotionControls.MIN_SENSITIVITY_PCT, MotionControls.MAX_SENSITIVITY_PCT)
        _gpGyroInvertY = prefs.getBoolean("gamepadGyroInvertY", false)
        _gpTiltSteer = prefs.getBoolean("gamepadTiltSteer", false)
        _gpTiltSensitivity = prefs.getInt("gamepadTiltSensitivity", 100)
            .coerceIn(MotionControls.MIN_SENSITIVITY_PCT, MotionControls.MAX_SENSITIVITY_PCT)
        _gpTiltDeadzone = prefs.getInt("gamepadTiltDeadzone", 5)
            .coerceIn(MotionControls.MIN_TILT_DEADZONE_DEG, MotionControls.MAX_TILT_DEADZONE_DEG)
    }

    var pinned: List<String>
        get() = (sp.getString("pinned", null) ?: "com.android.chrome,com.android.settings,com.android.fileexplorer,com.mi.android.globalFileexplorer")
            .split(',').filter { it.isNotEmpty() }
        set(v) = persist { putString("pinned", v.joinToString(",")) }

    /** Bind external mice and touchpads to the monitor while it is connected. */
    var autoMouse: Boolean
        get() = sp.getBoolean("autoMouse", true)
        set(v) = persist { putBoolean("autoMouse", v) }

    /** Force every new window on the monitor to 1:1 scale instead of Xiaomi's shrunken floating window. */
    var fullScale: Boolean
        get() = sp.getBoolean("fullScale", true)
        set(v) = persist { putBoolean("fullScale", v) }

    /** Turn the phone panel off while the monitor is connected. */
    var panelOff: Boolean
        get() = sp.getBoolean("panelOff", false)
        set(v) = persist { putBoolean("panelOff", v) }

    /** Keep the warm night-light tint over the monitor. */
    var nightLight: Boolean
        get() = sp.getBoolean("nightLight", false)
        set(v) = persist { putBoolean("nightLight", v) }

    /** True while we are the ones holding Xiaomi's window dots off, so we know to turn them back on. */
    var dotsManaged: Boolean
        get() = sp.getBoolean("dotsManaged", false)
        set(v) = persist { putBoolean("dotsManaged", v) }

    /** Interface size on the monitor, in percent of its native density. */
    var scale: Int
        get() = sp.getInt("scale", 100)
        set(v) = persist { putInt("scale", v) }

    /** Show the phone's notifications on the monitor. */
    var notifications: Boolean
        get() = sp.getBoolean("notifications", true)
        set(v) = persist { putBoolean("notifications", v) }

    /** Turn off the desktop's window animations (open, maximize, minimize) for motion sensitivity. */
    var reduceMotion: Boolean
        get() = sp.getBoolean("reduceMotion", false)
        set(v) = persist { putBoolean("reduceMotion", v) }

    /** Open the touchpad on the phone when a monitor is connected and no mouse is attached. */
    var autoTouchpad: Boolean
        get() = sp.getBoolean("autoTouchpad", true)
        set(v) = persist { putBoolean("autoTouchpad", v) }

    /** Startup orientation for the touchpad: 0 = follow system, 1 = landscape, 2 = portrait. */
    var touchpadStartOrientation: Int
        get() = if (ready) sp.getInt("touchpadStartOrientation", ORIENT_AUTO).coerceIn(ORIENT_AUTO, ORIENT_PORTRAIT) else ORIENT_AUTO
        set(v) = persist { putInt("touchpadStartOrientation", v.coerceIn(ORIENT_AUTO, ORIENT_PORTRAIT)) }

    /** Deck mode opened when the touchpad starts landscape (DeckMode ordinal; default KB). */
    var touchpadLandscapeDeck: Int
        get() = if (ready) sp.getInt("touchpadLandscapeDeck", DeckMode.KB.ordinal).coerceIn(0, DeckMode.entries.size - 1) else DeckMode.KB.ordinal
        set(v) = persist { putInt("touchpadLandscapeDeck", v.coerceIn(0, DeckMode.entries.size - 1)) }

    /** Deck mode opened when the touchpad starts portrait (DeckMode ordinal; default PAD). */
    var touchpadPortraitDeck: Int
        get() = if (ready) TouchpadDefaults.normalizePortraitIndex(sp.getInt("touchpadPortraitDeck", DeckMode.PAD.ordinal)) else DeckMode.PAD.ordinal
        set(v) = persist { putInt("touchpadPortraitDeck", TouchpadDefaults.normalizePortraitIndex(v)) }

    /** On-screen touchpad pointer speed in percent (20..300, 100 is default). */
    var touchpadSensitivity: Int
        get() = _tpSensitivity
        set(v) {
            val c = v.coerceIn(TouchpadMath.MIN_SENSITIVITY, TouchpadMath.MAX_SENSITIVITY)
            _tpSensitivity = c
            persist { putInt("touchpadSensitivity", c) }
        }

    fun previewTouchpadSensitivity(v: Int) {
        if (!ready) return
        _tpSensitivity = v.coerceIn(TouchpadMath.MIN_SENSITIVITY, TouchpadMath.MAX_SENSITIVITY)
    }

    /** Two-finger scroll speed in percent (25..250, 100 is default). */
    var touchpadScrollSpeed: Int
        get() = _tpScrollSpeed
        set(v) {
            val c = v.coerceIn(TouchpadMath.MIN_SCROLL_SPEED, TouchpadMath.MAX_SCROLL_SPEED)
            _tpScrollSpeed = c
            persist { putInt("touchpadScrollSpeed", c) }
        }

    fun previewTouchpadScrollSpeed(v: Int) {
        if (!ready) return
        _tpScrollSpeed = v.coerceIn(TouchpadMath.MIN_SCROLL_SPEED, TouchpadMath.MAX_SCROLL_SPEED)
    }

    /** MacBook-style speed curve: slow moves are extra precise, fast flicks cross the monitor. */
    var touchpadAccel: Boolean
        get() = _tpAccel
        set(v) { _tpAccel = v; persist { putBoolean("touchpadAccel", v) } }

    /** Content follows your fingers (macOS / phone style). */
    var touchpadNaturalScroll: Boolean
        get() = _tpNaturalScroll
        set(v) { _tpNaturalScroll = v; persist { putBoolean("touchpadNaturalScroll", v) } }

    /** Glide briefly after lifting two fingers from a fast scroll. */
    var touchpadInertia: Boolean
        get() = _tpInertia
        set(v) { _tpInertia = v; persist { putBoolean("touchpadInertia", v) } }

    /** Tap the touchpad surface to click instead of pressing the bottom buttons. */
    var touchpadTapClick: Boolean
        get() = _tpTapClick
        set(v) { _tpTapClick = v; persist { putBoolean("touchpadTapClick", v) } }

    /** Drag windows and selections with three fingers without holding a button. */
    var touchpadThreeFingerDrag: Boolean
        get() = _tpThreeFingerDrag
        set(v) { _tpThreeFingerDrag = v; persist { putBoolean("touchpadThreeFingerDrag", v) } }

    /** Taptic-style micro vibrations on clicks, snaps, and gesture detents. */
    var touchpadHaptics: Boolean
        get() = _tpHaptics
        set(v) { _tpHaptics = v; persist { putBoolean("touchpadHaptics", v) } }

    /** Default OLED power mode when opening the touchpad: 0 = Normal, 1 = Dim, 2 = Blackout. */
    var touchpadDefaultOled: Int
        get() = _tpDefaultOled
        set(v) { val c = v.coerceIn(0, 2); _tpDefaultOled = c; persist { putInt("touchpadDefaultOled", c) } }

    /** Screen brightness percentage (1..50) used when the touchpad is in Dim mode. */
    var touchpadDimBrightness: Int
        get() = _tpDimBrightness
        set(v) { val c = v.coerceIn(1, 50); _tpDimBrightness = c; persist { putInt("touchpadDimBrightness", c) } }

    fun previewTouchpadDimBrightness(v: Int) {
        if (!ready) return
        _tpDimBrightness = v.coerceIn(1, 50)
    }

    /** Auto-enter OLED Blackout after N seconds of no touch (0 = off, up to 300). */
    var touchpadIdleBlackout: Int
        get() = _tpIdleBlackout
        set(v) { val c = v.coerceIn(0, 300); _tpIdleBlackout = c; persist { putInt("touchpadIdleBlackout", c) } }

    /** Draw subtle accent halos only while fingers are touching the pad. */
    var touchpadTouchGlow: Boolean
        get() = _tpTouchGlow
        set(v) { _tpTouchGlow = v; persist { putBoolean("touchpadTouchGlow", v) } }

    /** Prevent the phone display from sleeping while the touchpad screen is open. */
    var touchpadKeepAwake: Boolean
        get() = _tpKeepAwake
        set(v) { _tpKeepAwake = v; persist { putBoolean("touchpadKeepAwake", v) } }

    /** Allow two-finger pinch/spread to send Ctrl+- / Ctrl+= zoom shortcuts. */
    var touchpadPinchZoom: Boolean
        get() = _tpPinchZoom
        set(v) { _tpPinchZoom = v; persist { putBoolean("touchpadPinchZoom", v) } }

    /** Allow inward bezel swipes from the left/right edges (Back / Quick Settings). */
    var touchpadEdgeSwipes: Boolean
        get() = _tpEdgeSwipes
        set(v) { _tpEdgeSwipes = v; persist { putBoolean("touchpadEdgeSwipes", v) } }

    // ---- virtual gamepad preferences ----

    var gamepadPreset: Int
        get() = _gpPreset
        set(v) { val c = v.coerceIn(0, 2); _gpPreset = c; persist { putInt("gamepadPreset", c) } }

    var gamepadDeadzone: Int
        get() = _gpDeadzone
        set(v) {
            val c = v.coerceIn(GamepadMath.MIN_DEADZONE_PCT, GamepadMath.MAX_DEADZONE_PCT)
            _gpDeadzone = c
            persist { putInt("gamepadDeadzone", c) }
        }

    fun previewGamepadDeadzone(v: Int) {
        if (!ready) return
        _gpDeadzone = v.coerceIn(GamepadMath.MIN_DEADZONE_PCT, GamepadMath.MAX_DEADZONE_PCT)
    }

    var gamepadCurve: Int
        get() = _gpCurve
        set(v) { val c = v.coerceIn(0, 2); _gpCurve = c; persist { putInt("gamepadCurve", c) } }

    var gamepadFloatingStick: Boolean
        get() = _gpFloatingStick
        set(v) { _gpFloatingStick = v; persist { putBoolean("gamepadFloatingStick", v) } }

    var gamepadTriggerMode: Int
        get() = _gpTriggerMode
        set(v) { val c = v.coerceIn(0, 1); _gpTriggerMode = c; persist { putInt("gamepadTriggerMode", c) } }

    var gamepadSwapShoulders: Boolean
        get() = _gpSwapShoulders
        set(v) { _gpSwapShoulders = v; persist { putBoolean("gamepadSwapShoulders", v) } }

    var gamepadDpadBias: Int
        get() = _gpDpadBias
        set(v) { val c = v.coerceIn(0, 1); _gpDpadBias = c; persist { putInt("gamepadDpadBias", c) } }

    var gamepadL3Latch: Boolean
        get() = _gpL3Latch
        set(v) { _gpL3Latch = v; persist { putBoolean("gamepadL3Latch", v) } }

    var gamepadMiniPad: Boolean
        get() = _gpMiniPad
        set(v) { _gpMiniPad = v; persist { putBoolean("gamepadMiniPad", v) } }

    /** Game-originated force-feedback rumble; independent of local button/deck haptics. */
    var gamepadRumble: Boolean
        get() = _gpRumble
        set(v) { _gpRumble = v; persist { putBoolean("gamepadRumble", v) } }

    /** Legacy ignored key kept only for config/prefs compatibility; the center-bay PAD pill was removed. */
    var gamepadPadButton: Boolean
        get() = _gpPadButton
        set(v) { _gpPadButton = v; persist { putBoolean("gamepadPadButton", v) } }

    /** Analog stick area that becomes a rectangular trackpad: 0 = Off, 1 = Left, 2 = Right, 3 = Both. */
    var gamepadAnalogTrackpad: Int
        get() = _gpAnalogTrackpad
        set(v) { val c = v.coerceIn(0, 3); _gpAnalogTrackpad = c; persist { putInt("gamepadAnalogTrackpad", c) } }

    /** Center bay mode: 0 = Mouse/trackpad, 1 = Right stick. */
    var gamepadMiniPadMode: Int
        get() = _gpMiniPadMode
        set(v) { val c = v.coerceIn(0, 1); _gpMiniPadMode = c; persist { putInt("gamepadMiniPadMode", c) } }

    /** Gyroscope aiming: tilt the phone to add to the right stick's X/Y. Off by default. */
    var gamepadGyroAim: Boolean
        get() = _gpGyroAim
        set(v) { _gpGyroAim = v; persist { putBoolean("gamepadGyroAim", v) } }

    /** Gyro aiming sensitivity in percent (20..300, default 100). */
    var gamepadGyroSensitivity: Int
        get() = _gpGyroSensitivity
        set(v) {
            val c = v.coerceIn(MotionControls.MIN_SENSITIVITY_PCT, MotionControls.MAX_SENSITIVITY_PCT)
            _gpGyroSensitivity = c
            persist { putInt("gamepadGyroSensitivity", c) }
        }

    /** Flip the vertical gyro aiming axis (pitch). */
    var gamepadGyroInvertY: Boolean
        get() = _gpGyroInvertY
        set(v) { _gpGyroInvertY = v; persist { putBoolean("gamepadGyroInvertY", v) } }

    /** Accelerometer tilt steering: roll the phone to add to the left stick's X. Off by default. */
    var gamepadTiltSteer: Boolean
        get() = _gpTiltSteer
        set(v) { _gpTiltSteer = v; persist { putBoolean("gamepadTiltSteer", v) } }

    /** Tilt steering sensitivity in percent (20..300, default 100). */
    var gamepadTiltSensitivity: Int
        get() = _gpTiltSensitivity
        set(v) {
            val c = v.coerceIn(MotionControls.MIN_SENSITIVITY_PCT, MotionControls.MAX_SENSITIVITY_PCT)
            _gpTiltSensitivity = c
            persist { putInt("gamepadTiltSensitivity", c) }
        }

    /** Tilt steering deadzone in degrees from the calibrated neutral (1..20, default 5). */
    var gamepadTiltDeadzone: Int
        get() = _gpTiltDeadzone
        set(v) {
            val c = v.coerceIn(MotionControls.MIN_TILT_DEADZONE_DEG, MotionControls.MAX_TILT_DEADZONE_DEG)
            _gpTiltDeadzone = c
            persist { putInt("gamepadTiltDeadzone", c) }
        }

    /** Bring up the phone's keyboard when a text field is picked on the monitor and no keyboard is attached. */
    var autoKeyboard: Boolean
        get() = sp.getBoolean("autoKeyboard", false)
        set(v) = persist { putBoolean("autoKeyboard", v) }

    /** Omadesk has paired with the phone's Wireless debugging at least once. */
    var paired: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("paired", false) else false
        set(v) { if (paired != v) persist { putBoolean("paired", v) } }

    /** The first-run setup guide has been finished or skipped. */
    var onboarded: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("onboarded", false) else false
        set(v) = persist { putBoolean("onboarded", v) }


    /** Recent Quake console commands, oldest first. */
    var shellHistory: List<String>
        get() = (sp.getString("shellHistory", "") ?: "").split('\n').filter { it.isNotEmpty() }
        set(v) = persist { putString("shellHistory", v.joinToString("\n")) }

    /** Run console commands in Termux; off means the built-in helper shell. */
    var termuxShell: Boolean
        get() = sp.getBoolean("termuxShell", true)
        set(v) = persist { putBoolean("termuxShell", v) }

    /**
     * Command an interactive Termux shell runs on start, written by the user's explicit Apply into
     * a managed `~/.bashrc` block; "" is off. Invalid values (newlines, control characters, more
     * than [TermuxAutoLaunch.MAX_COMMAND_LENGTH] chars) read and write as "".
     */
    var termuxAutoLaunch: String
        get() = TermuxAutoLaunch.sanitizeCommand(sp.getString("termuxAutoLaunch", "") ?: "")
        set(v) = persist { putString("termuxAutoLaunch", TermuxAutoLaunch.sanitizeCommand(v)) }

    /** The console's first-run Termux hint has been shown. */
    var termuxTipSeen: Boolean
        get() = sp.getBoolean("termuxTipSeen", false)
        set(v) = persist { putBoolean("termuxTipSeen", v) }

    /** Shortcut overrides as `id=key:mods` pairs; the keymap reads and writes them. */
    var keyOverrides: String
        get() {
            if (ready) return sp.getString("keyOverrides", "") ?: ""
            return synchronized(initLock) {
                if (ready) sp.getString("keyOverrides", "") ?: "" else keyOverridesPreInit ?: ""
            }
        }
        set(v) {
            synchronized(initLock) {
                if (ready) sp.edit().putString("keyOverrides", v).apply()
                else keyOverridesPreInit = v
            }
        }

    /** The chosen desktop theme: an Omarchy theme id, or "dynamic" for the OS palette. */
    var themeName: String
        get() = sp.getString("themeName", Themes.DEFAULT) ?: Themes.DEFAULT
        set(v) = persist { putString("themeName", v) }

    /** Bar background: 0 clear, 1 glassy, 2 opaque. */
    var barBackground: Int
        get() = sp.getInt("barBackground", 0)
        set(v) = persist { putInt("barBackground", v) }

    /** Which edge of the monitor the bar sits on. */
    var barEdge: BarEdge
        get() = BarEdge.entries.firstOrNull { it.name == sp.getString("barEdge", null) } ?: BarEdge.TOP
        set(v) = persist { putString("barEdge", v.name) }

    /** Widget order per bar section (see [BarLayout]); empty means the default order. */
    var barOrder: String
        get() = sp.getString("barOrder", "") ?: ""
        set(v) = persist { putString("barOrder", v) }

    /** Dock behaviour: [DOCK_AUTO], [DOCK_ALWAYS] or [DOCK_OFF]. */
    var dockMode: Int
        get() = sp.getInt("dockMode", DOCK_AUTO)
        set(v) = persist { putInt("dockMode", v) }

    /** Window gaps between tiles. */
    var gaps: Boolean
        get() = sp.getBoolean("gaps", true)
        set(v) = persist { putBoolean("gaps", v) }

    /** Tiling window manager on the monitor. */
    var tiling: Boolean
        get() = sp.getBoolean("tiling", true)
        set(v) = persist { putBoolean("tiling", v) }

    /** Number of virtual workspaces on the monitor. */
    var wsCount: Int
        get() = sp.getInt("wsCount", 5)
        set(v) = persist { putInt("wsCount", v) }

    /** Workspace shown last, restored when the desktop comes back. */
    var activeWorkspace: Int
        get() = sp.getInt("activeWorkspace", 1)
        set(v) = persist { putInt("activeWorkspace", v) }

    /** Workspace remembered for an app (0 = none yet). */
    fun workspaceOf(pkg: String) = if (ready) sp.getInt("ws:$pkg", 0) else 0
    fun setWorkspace(pkg: String, ws: Int) = persist { putInt("ws:$pkg", ws) }

    // Rules are read on every window refresh, so the decoded list is kept until it changes.
    private val rulesLock = Any()
    @Volatile private var rulesCache: List<AppRule>? = null

    /** Per-app window rules the user set; the shipped defaults live in [Rules]. */
    var rules: List<AppRule>
        get() {
            rulesCache?.let { return it }
            if (!ready) return emptyList()
            return synchronized(rulesLock) {
                rulesCache ?: decodeRules(sp.getString("rules", null)).also { rulesCache = it }
            }
        }
        set(v) {
            val copy = v.toList()
            synchronized(rulesLock) { rulesCache = copy }
            persist { putString("rules", encodeRules(copy)) }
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
                    o.optBoolean("fullscreen", false),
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
            if (r.fullscreen) put("fullscreen", true)
        })
        return arr.toString()
    }

    /** Layout of a workspace, as a LayoutKind index. */
    fun wsLayout(ws: Int) = if (ready) sp.getInt("wsLayout:$ws", LayoutKind.Dwindle.ordinal) else LayoutKind.Dwindle.ordinal
    fun setWsLayout(ws: Int, v: Int) = persist { putInt("wsLayout:$ws", v) }

    /** Master split of a workspace, 0.25..0.75. */
    fun wsRatio(ws: Int) = if (ready) sp.getFloat("wsRatio:$ws", 0.5f) else 0.5f
    fun setWsRatio(ws: Int, v: Float) = persist { putFloat("wsRatio:$ws", v) }


    /** Switch the phone to do-not-disturb while a monitor is connected. */
    var dockDnd: Boolean
        get() = sp.getBoolean("dockDnd", false)
        set(v) = persist { putBoolean("dockDnd", v) }

    /** Navigation settings as they were before full screen changed them ("" = nothing to restore). */
    var navSaved: String
        get() = sp.getString("navSaved", "") ?: ""
        set(v) = persist { putString("navSaved", v) }

    var dndManaged: Boolean
        get() = sp.getBoolean("dndManaged", false)
        set(v) = persist { putBoolean("dndManaged", v) }

    /** Apps the user last left maximized open maximized again. */
    fun maximized(pkg: String) = if (ready) sp.getBoolean("m:$pkg", false) else false
    fun setMaximized(pkg: String, v: Boolean) { if (maximized(pkg) != v) persist { putBoolean("m:$pkg", v) } }

    /** -1 = the user's own photo (stored as wallpaper.jpg), otherwise a built-in preset. */
    var wallpaper: Int
        get() = sp.getInt("wallpaper", 0)
        set(v) = persist { putInt("wallpaper", v) }

    /** Bumped whenever the custom wallpaper photo is written or removed so hosts reload it. */
    var wallpaperRevision: Long
        get() = sp.getLong("wallpaperRevision", 0L)
        set(v) = persist { putLong("wallpaperRevision", v) }

    /** Gentle motion on the monitor wallpaper; pauses on sleep, covered windows or reduce motion. */
    var liveWallpaper: Boolean
        get() = sp.getBoolean("liveWallpaper", false)
        set(v) = persist { putBoolean("liveWallpaper", v) }

    /** Live style id: [LiveStyle.DRIFT], [LiveStyle.SHEEN], or [LiveStyle.GRID]. */
    var liveStyle: String
        get() = LiveStyle.parse(sp.getString("liveStyle", LiveStyle.DRIFT.id)).id
        set(v) = persist { putString("liveStyle", LiveStyle.parse(v).id) }

    /** Active imported Wallpaper Engine item id ("" means the built-in theme/photo wallpaper). */
    var weWallpaper: String
        get() = sp.getString("weWallpaper", "") ?: ""
        set(v) = persist { if ((sp.getString("weWallpaper", "") ?: "") != v) putString("weWallpaper", v) }

    /** Bumped after a Wallpaper Engine import, removal or asset-folder change so hosts reload. */
    var weRevision: Long
        get() = sp.getLong("weRevision", 0L)
        set(v) = persist { putLong("weRevision", v) }

    /** Launcher icon variant: [ICON_AUTO], [ICON_LIGHT], or [ICON_DARK]. */
    var iconMode: Int
        get() = sp.getInt("iconMode", ICON_AUTO).coerceIn(ICON_AUTO, ICON_DARK)
        set(v) = persist { putInt("iconMode", v.coerceIn(ICON_AUTO, ICON_DARK)) }

    /** Most recent ADB port that connected, paired with [lastAdbPortBoot] to avoid stale reuse across reboots. */
    var lastAdbPort: Int
        get() = sp.getInt("lastAdbPort", 0)
        set(v) = persist { putInt("lastAdbPort", v) }

    /** Boot count corresponding to [lastAdbPort]. */
    var lastAdbPortBoot: Int
        get() = sp.getInt("lastAdbPortBoot", -1)
        set(v) = persist { putInt("lastAdbPortBoot", v) }

    /** Keep Developer options switched off for sensitive apps while keeping ADB toggles usable. */
    var hideDevOptions: Boolean
        get() = sp.getBoolean("hideDevOptions", false)
        set(v) = persist { putBoolean("hideDevOptions", v) }

    fun bounds(pkg: String): Rect? = if (ready) sp.getString("b3:$pkg", null)?.let(Rect::unflattenFromString) else null

    fun saveBounds(pkg: String, r: Rect) = persist { putString("b3:$pkg", r.flattenToString()) }
}
