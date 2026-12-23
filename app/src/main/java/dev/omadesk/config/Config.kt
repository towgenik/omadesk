package dev.omadesk.config

import dev.omadesk.wm.*

import dev.omadesk.termux.TermuxAutoLaunch
import dev.omadesk.touchpad.DeckMode
import dev.omadesk.touchpad.GamepadMath
import dev.omadesk.touchpad.MotionControls
import dev.omadesk.touchpad.TouchpadDefaults
import dev.omadesk.touchpad.TouchpadMath
import dev.omadesk.ui.Theme
import dev.omadesk.ui.Themes
import dev.omadesk.wallpaper.LiveStyle
import dev.omadesk.wm.BarEdge
import dev.omadesk.wm.BarLayout
import dev.omadesk.wm.LayoutKind

/**
 * The desktop configuration as one plain value: every [Prefs] entry that is a user setting, and nothing that
 * is a secret (the Wireless debugging pairing and its key) or runtime bookkeeping (window bounds, the saved
 * navigation state). [Config] writes it as JSON and reads it back.
 */
data class ConfigSnapshot(
    /** Theme id: an Omarchy theme or [Themes.DYNAMIC]. */
    val theme: String = Themes.DEFAULT,
    /** -1 for the user's photo, otherwise a built-in wallpaper. */
    val wallpaper: Int = 0,
    /** The user's wallpaper picture, base64, when one is set. */
    val wallpaperPhoto: String? = null,
    val liveWallpaper: Boolean = false,
    val liveStyle: String = LiveStyle.DRIFT.id,
    /** Active imported Wallpaper Engine item id ("" means built-in theme/photo). */
    val weWallpaper: String = "",
    val scale: Int = 100,
    val dockMode: Int = Prefs.DOCK_AUTO,
    val tiling: Boolean = true,
    val gaps: Boolean = true,
    val barBackground: Int = 0,
    /** Which edge the bar sits on: [BarEdge] name. */
    val barEdge: String = BarEdge.TOP.name,
    /** Bar widget order per section, as [BarLayout] encodes it ("" is the default). */
    val barOrder: String = "",
    val wsCount: Int = 5,
    /** Workspace number -> [LayoutKind] ordinal. */
    val wsLayouts: Map<Int, Int> = emptyMap(),
    /** Workspace number -> master split, 0.25..0.75. */
    val wsRatios: Map<Int, Float> = emptyMap(),
    val pinned: List<String> = emptyList(),
    val nightLight: Boolean = false,
    val notifications: Boolean = true,
    val autoMouse: Boolean = true,
    val autoTouchpad: Boolean = true,
    /** Startup orientation: 0 = auto, 1 = landscape, 2 = portrait. */
    val touchpadStartOrientation: Int = Prefs.ORIENT_AUTO,
    /** Default deck mode when opened landscape (DeckMode ordinal, default KB). */
    val touchpadLandscapeDeck: Int = DeckMode.KB.ordinal,
    /** Default deck mode when opened portrait (DeckMode ordinal, default PAD). */
    val touchpadPortraitDeck: Int = DeckMode.PAD.ordinal,
    val touchpadSensitivity: Int = 100,
    val touchpadScrollSpeed: Int = 100,
    val touchpadAccel: Boolean = true,
    val touchpadNaturalScroll: Boolean = true,
    val touchpadInertia: Boolean = true,
    val touchpadTapClick: Boolean = true,
    val touchpadThreeFingerDrag: Boolean = false,
    val touchpadHaptics: Boolean = true,
    val touchpadDefaultOled: Int = 0,
    val touchpadDimBrightness: Int = 3,
    val touchpadIdleBlackout: Int = 0,
    val touchpadTouchGlow: Boolean = true,
    val touchpadKeepAwake: Boolean = true,
    val touchpadPinchZoom: Boolean = true,
    val touchpadEdgeSwipes: Boolean = true,
    val autoKeyboard: Boolean = false,
    /** Run console commands in Termux instead of the built-in helper shell. */
    val termuxShell: Boolean = true,
    /** Command an interactive Termux shell auto-runs (managed ~/.bashrc block); "" is off. */
    val termuxAutoLaunch: String = "",
    val panelOff: Boolean = false,
    val dockDnd: Boolean = false,
    val fullScale: Boolean = true,
    val reduceMotion: Boolean = false,
    /** Launcher icon mode: [Prefs.ICON_AUTO], [Prefs.ICON_LIGHT], or [Prefs.ICON_DARK]. */
    val iconMode: Int = Prefs.ICON_AUTO,
    /** Shortcut overrides as `id=key:mods` pairs; [Keymap] reads and writes them. */
    val keyOverrides: String = "",
    /** Per-app window rules the user set; the shipped defaults live in [Rules]. */
    val rules: List<AppRule> = emptyList(),
    val gamepadPreset: Int = 0,
    val gamepadDeadzone: Int = 14,
    val gamepadCurve: Int = 1,
    val gamepadFloatingStick: Boolean = true,
    val gamepadTriggerMode: Int = 0,
    val gamepadSwapShoulders: Boolean = false,
    val gamepadDpadBias: Int = 0,
    val gamepadL3Latch: Boolean = false,
    val gamepadMiniPad: Boolean = true,
    val gamepadMiniPadMode: Int = 0,
    val gamepadPadButton: Boolean = false,
    val gamepadAnalogTrackpad: Int = 0,
    val gamepadRumble: Boolean = true,
    val gamepadGyroAim: Boolean = false,
    val gamepadGyroSensitivity: Int = 100,
    val gamepadGyroInvertY: Boolean = false,
    val gamepadTiltSteer: Boolean = false,
    val gamepadTiltSensitivity: Int = 100,
    val gamepadTiltDeadzone: Int = 5,
)

/**
 * The JSON codec for [ConfigSnapshot], pure Kotlin so the round trip and the validation are unit-tested on
 * the JVM.
 *
 * The file is one object with a required "version". Unknown keys are ignored, so a newer export still loads
 * the settings this build knows; a wrong type or an unsupported version is an error; a missing key keeps the
 * value from [decode]'s base, which the settings screen fills with the running configuration.
 */
object Config {
    /** Bumped when the shape changes in a way older readers must not guess at. */
    const val VERSION = 1

    fun encode(c: ConfigSnapshot): String {
        val fields = linkedMapOf<String, Any?>(
            "version" to VERSION,
            "theme" to c.theme,
            "wallpaper" to c.wallpaper,
        )
        if (c.wallpaperPhoto != null) fields["wallpaperPhoto"] = c.wallpaperPhoto
        fields["liveWallpaper"] = c.liveWallpaper
        fields["liveStyle"] = LiveStyle.parse(c.liveStyle).id
        fields["weWallpaper"] = c.weWallpaper
        fields["scale"] = c.scale
        fields["dockMode"] = c.dockMode
        fields["tiling"] = c.tiling
        fields["gaps"] = c.gaps
        fields["barBackground"] = c.barBackground
        fields["barEdge"] = c.barEdge
        fields["barOrder"] = c.barOrder
        fields["wsCount"] = c.wsCount
        fields["wsLayouts"] = c.wsLayouts
        fields["wsRatios"] = c.wsRatios
        fields["pinned"] = c.pinned
        fields["nightLight"] = c.nightLight
        fields["notifications"] = c.notifications
        fields["autoMouse"] = c.autoMouse
        fields["autoTouchpad"] = c.autoTouchpad
        fields["touchpadStartOrientation"] = c.touchpadStartOrientation
        fields["touchpadLandscapeDeck"] = c.touchpadLandscapeDeck
        fields["touchpadPortraitDeck"] = c.touchpadPortraitDeck
        fields["touchpadSensitivity"] = c.touchpadSensitivity
        fields["touchpadScrollSpeed"] = c.touchpadScrollSpeed
        fields["touchpadAccel"] = c.touchpadAccel
        fields["touchpadNaturalScroll"] = c.touchpadNaturalScroll
        fields["touchpadInertia"] = c.touchpadInertia
        fields["touchpadTapClick"] = c.touchpadTapClick
        fields["touchpadThreeFingerDrag"] = c.touchpadThreeFingerDrag
        fields["touchpadHaptics"] = c.touchpadHaptics
        fields["touchpadDefaultOled"] = c.touchpadDefaultOled
        fields["touchpadDimBrightness"] = c.touchpadDimBrightness
        fields["touchpadIdleBlackout"] = c.touchpadIdleBlackout
        fields["touchpadTouchGlow"] = c.touchpadTouchGlow
        fields["touchpadKeepAwake"] = c.touchpadKeepAwake
        fields["touchpadPinchZoom"] = c.touchpadPinchZoom
        fields["touchpadEdgeSwipes"] = c.touchpadEdgeSwipes
        fields["autoKeyboard"] = c.autoKeyboard
        fields["termuxShell"] = c.termuxShell
        fields["termuxAutoLaunch"] = TermuxAutoLaunch.sanitizeCommand(c.termuxAutoLaunch)
        fields["panelOff"] = c.panelOff
        fields["dockDnd"] = c.dockDnd
        fields["fullScale"] = c.fullScale
        fields["reduceMotion"] = c.reduceMotion
        fields["iconMode"] = c.iconMode
        fields["keyOverrides"] = c.keyOverrides
        fields["rules"] = c.rules.map { r ->
            linkedMapOf<String, Any?>("pkg" to r.pkg).also { m ->
                if (r.float != FloatMode.Default) m["float"] = if (r.float == FloatMode.Always) "always" else "never"
                if (r.workspace != 0) m["workspace"] = r.workspace
                if (r.remember) m["remember"] = true
                if (r.maximize) m["maximize"] = true
                if (r.dpi != 0) m["dpi"] = r.dpi
                if (r.maxWidth != 0) m["maxWidth"] = r.maxWidth
                if (r.fullscreen) m["fullscreen"] = true
            }
        }
        fields["gamepadPreset"] = c.gamepadPreset
        fields["gamepadDeadzone"] = c.gamepadDeadzone
        fields["gamepadCurve"] = c.gamepadCurve
        fields["gamepadFloatingStick"] = c.gamepadFloatingStick
        fields["gamepadTriggerMode"] = c.gamepadTriggerMode
        fields["gamepadSwapShoulders"] = c.gamepadSwapShoulders
        fields["gamepadDpadBias"] = c.gamepadDpadBias
        fields["gamepadL3Latch"] = c.gamepadL3Latch
        fields["gamepadMiniPad"] = c.gamepadMiniPad
        fields["gamepadMiniPadMode"] = c.gamepadMiniPadMode
        fields["gamepadPadButton"] = c.gamepadPadButton
        fields["gamepadAnalogTrackpad"] = c.gamepadAnalogTrackpad
        fields["gamepadRumble"] = c.gamepadRumble
        fields["gamepadGyroAim"] = c.gamepadGyroAim
        fields["gamepadGyroSensitivity"] = c.gamepadGyroSensitivity
        fields["gamepadGyroInvertY"] = c.gamepadGyroInvertY
        fields["gamepadTiltSteer"] = c.gamepadTiltSteer
        fields["gamepadTiltSensitivity"] = c.gamepadTiltSensitivity
        fields["gamepadTiltDeadzone"] = c.gamepadTiltDeadzone
        return fields.entries.joinToString(",\n", "{\n", "\n}\n") { "  ${quote(it.key)}: ${json(it.value)}" }
    }

    fun decode(text: String, base: ConfigSnapshot = ConfigSnapshot()): ConfigSnapshot {
        val root = JsonParser(text).parse() as? J.Obj
            ?: throw IllegalArgumentException("not a Omadesk configuration: expected a JSON object")
        val f = root.fields
        val version = f["version"]?.int("version")
            ?: throw IllegalArgumentException("not a Omadesk configuration: version is missing")
        if (version != VERSION) {
            throw IllegalArgumentException("unsupported configuration version $version (this build reads $VERSION)")
        }

        fun string(name: String, def: String) = f[name]?.let { it.string(name) } ?: def
        fun bool(name: String, def: Boolean) = f[name]?.let { it.bool(name) } ?: def
        fun int(name: String, def: Int) = f[name]?.let { it.int(name) } ?: def

        val dock = int("dockMode", base.dockMode)
        if (dock !in Prefs.DOCK_AUTO..Prefs.DOCK_OFF) throw IllegalArgumentException("dockMode must be 0..2")
        val bar = int("barBackground", base.barBackground)
        if (bar !in 0..2) throw IllegalArgumentException("barBackground must be 0..2")
        val edge = string("barEdge", base.barEdge)
        if (BarEdge.entries.none { it.name == edge }) throw IllegalArgumentException("barEdge must be TOP or BOTTOM")
        val wallpaper = int("wallpaper", base.wallpaper)
        if (wallpaper < -1) throw IllegalArgumentException("wallpaper must be -1 or more")
        val wsCount = int("wsCount", base.wsCount)
        if (wsCount !in 1..9) throw IllegalArgumentException("wsCount must be 1..9")

        val layouts = f["wsLayouts"]?.intMap("wsLayouts") ?: base.wsLayouts
        layouts.forEach { (ws, kind) ->
            if (ws !in 1..9) throw IllegalArgumentException("wsLayouts: workspace $ws is not 1..9")
            if (kind !in LayoutKind.entries.indices) throw IllegalArgumentException("wsLayouts: unknown layout $kind")
        }
        val ratios = f["wsRatios"]?.floatMap("wsRatios") ?: base.wsRatios
        ratios.forEach { (ws, _) -> if (ws !in 1..9) throw IllegalArgumentException("wsRatios: workspace $ws is not 1..9") }

        val haptics = bool("touchpadHaptics", base.touchpadHaptics)
        // Old exports only had the shared touchpadHaptics switch; seed rumble from it once.
        val rumble = when {
            "gamepadRumble" in f -> bool("gamepadRumble", base.gamepadRumble)
            "touchpadHaptics" in f -> haptics
            else -> base.gamepadRumble
        }

        return ConfigSnapshot(
            theme = string("theme", base.theme).ifBlank { throw IllegalArgumentException("theme must not be empty") },
            wallpaper = wallpaper,
            wallpaperPhoto = if ("wallpaperPhoto" in f) {
                f["wallpaperPhoto"]!!.let { if (it is J.Null) null else it.string("wallpaperPhoto") }
            } else {
                base.wallpaperPhoto
            },
            liveWallpaper = bool("liveWallpaper", base.liveWallpaper),
            liveStyle = if ("liveStyle" in f) LiveStyle.parse(string("liveStyle", base.liveStyle)).id else LiveStyle.parse(base.liveStyle).id,
            weWallpaper = string("weWallpaper", base.weWallpaper).let { s ->
                if (s.length <= 200 && s.all { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' }) s else ""
            },
            scale = int("scale", base.scale).coerceIn(70, 200),
            dockMode = dock,
            tiling = bool("tiling", base.tiling),
            gaps = bool("gaps", base.gaps),
            barBackground = bar,
            barEdge = edge,
            barOrder = string("barOrder", base.barOrder),
            wsCount = wsCount,
            wsLayouts = layouts,
            wsRatios = ratios.mapValues { (_, r) -> r.coerceIn(0.25f, 0.75f) },
            pinned = f["pinned"]?.let { v ->
                (v as? J.Arr ?: throw IllegalArgumentException("pinned: expected a list")).items
                    .map { it.string("pinned") }.filter { it.isNotEmpty() }
            } ?: base.pinned,
            nightLight = bool("nightLight", base.nightLight),
            notifications = bool("notifications", base.notifications),
            autoMouse = bool("autoMouse", base.autoMouse),
            autoTouchpad = bool("autoTouchpad", base.autoTouchpad),
            touchpadStartOrientation = int("touchpadStartOrientation", base.touchpadStartOrientation)
                .coerceIn(Prefs.ORIENT_AUTO, Prefs.ORIENT_PORTRAIT),
            touchpadLandscapeDeck = int("touchpadLandscapeDeck", base.touchpadLandscapeDeck)
                .coerceIn(0, DeckMode.entries.size - 1),
            touchpadPortraitDeck = TouchpadDefaults.normalizePortraitIndex(
                int("touchpadPortraitDeck", base.touchpadPortraitDeck).coerceIn(0, DeckMode.entries.size - 1),
            ),
            touchpadSensitivity = int("touchpadSensitivity", base.touchpadSensitivity)
                .coerceIn(TouchpadMath.MIN_SENSITIVITY, TouchpadMath.MAX_SENSITIVITY),
            touchpadScrollSpeed = int("touchpadScrollSpeed", base.touchpadScrollSpeed)
                .coerceIn(TouchpadMath.MIN_SCROLL_SPEED, TouchpadMath.MAX_SCROLL_SPEED),
            touchpadAccel = bool("touchpadAccel", base.touchpadAccel),
            touchpadNaturalScroll = bool("touchpadNaturalScroll", base.touchpadNaturalScroll),
            touchpadInertia = bool("touchpadInertia", base.touchpadInertia),
            touchpadTapClick = bool("touchpadTapClick", base.touchpadTapClick),
            touchpadThreeFingerDrag = bool("touchpadThreeFingerDrag", base.touchpadThreeFingerDrag),
            touchpadHaptics = haptics,
            touchpadDefaultOled = int("touchpadDefaultOled", base.touchpadDefaultOled).coerceIn(0, 2),
            touchpadDimBrightness = int("touchpadDimBrightness", base.touchpadDimBrightness).coerceIn(1, 50),
            touchpadIdleBlackout = int("touchpadIdleBlackout", base.touchpadIdleBlackout).coerceIn(0, 300),
            touchpadTouchGlow = bool("touchpadTouchGlow", base.touchpadTouchGlow),
            touchpadKeepAwake = bool("touchpadKeepAwake", base.touchpadKeepAwake),
            touchpadPinchZoom = bool("touchpadPinchZoom", base.touchpadPinchZoom),
            touchpadEdgeSwipes = bool("touchpadEdgeSwipes", base.touchpadEdgeSwipes),
            autoKeyboard = bool("autoKeyboard", base.autoKeyboard),
            termuxShell = bool("termuxShell", base.termuxShell),
            termuxAutoLaunch = TermuxAutoLaunch.sanitizeCommand(string("termuxAutoLaunch", base.termuxAutoLaunch)),
            panelOff = bool("panelOff", base.panelOff),
            dockDnd = bool("dockDnd", base.dockDnd),
            fullScale = bool("fullScale", base.fullScale),
            reduceMotion = bool("reduceMotion", base.reduceMotion),
            iconMode = int("iconMode", base.iconMode).coerceIn(Prefs.ICON_AUTO, Prefs.ICON_DARK),
            keyOverrides = string("keyOverrides", base.keyOverrides),
            rules = f["rules"]?.let { it.ruleList("rules") } ?: base.rules,
            gamepadPreset = int("gamepadPreset", base.gamepadPreset).coerceIn(0, 2),
            gamepadDeadzone = int("gamepadDeadzone", base.gamepadDeadzone)
                .coerceIn(GamepadMath.MIN_DEADZONE_PCT, GamepadMath.MAX_DEADZONE_PCT),
            gamepadCurve = int("gamepadCurve", base.gamepadCurve).coerceIn(0, 2),
            gamepadFloatingStick = bool("gamepadFloatingStick", base.gamepadFloatingStick),
            gamepadTriggerMode = int("gamepadTriggerMode", base.gamepadTriggerMode).coerceIn(0, 1),
            gamepadSwapShoulders = bool("gamepadSwapShoulders", base.gamepadSwapShoulders),
            gamepadDpadBias = int("gamepadDpadBias", base.gamepadDpadBias).coerceIn(0, 1),
            gamepadL3Latch = bool("gamepadL3Latch", base.gamepadL3Latch),
            gamepadMiniPad = bool("gamepadMiniPad", base.gamepadMiniPad),
            gamepadMiniPadMode = int("gamepadMiniPadMode", base.gamepadMiniPadMode).coerceIn(0, 1),
            gamepadPadButton = bool("gamepadPadButton", base.gamepadPadButton),
            gamepadAnalogTrackpad = int("gamepadAnalogTrackpad", base.gamepadAnalogTrackpad).coerceIn(0, 3),
            gamepadRumble = rumble,
            gamepadGyroAim = bool("gamepadGyroAim", base.gamepadGyroAim),
            gamepadGyroSensitivity = int("gamepadGyroSensitivity", base.gamepadGyroSensitivity)
                .coerceIn(MotionControls.MIN_SENSITIVITY_PCT, MotionControls.MAX_SENSITIVITY_PCT),
            gamepadGyroInvertY = bool("gamepadGyroInvertY", base.gamepadGyroInvertY),
            gamepadTiltSteer = bool("gamepadTiltSteer", base.gamepadTiltSteer),
            gamepadTiltSensitivity = int("gamepadTiltSensitivity", base.gamepadTiltSensitivity)
                .coerceIn(MotionControls.MIN_SENSITIVITY_PCT, MotionControls.MAX_SENSITIVITY_PCT),
            gamepadTiltDeadzone = int("gamepadTiltDeadzone", base.gamepadTiltDeadzone)
                .coerceIn(MotionControls.MIN_TILT_DEADZONE_DEG, MotionControls.MAX_TILT_DEADZONE_DEG),
        )
    }
}

// ---------------------------------------------------------------- tiny JSON tree, writer and parser
//
// org.json is an Android API with no real implementation on the JVM, so the codec brings its own: a few
// lines of writer and a strict recursive-descent parser. Only what a configuration file needs.

private sealed interface J {
    data class Obj(val fields: Map<String, J>) : J
    data class Arr(val items: List<J>) : J
    data class Str(val value: String) : J
    data class Num(val raw: String) : J
    data class Bool(val value: Boolean) : J
    data object Null : J
}

private fun json(v: Any?): String = when (v) {
    null -> "null"
    is String -> quote(v)
    is Boolean -> v.toString()
    is Int -> v.toString()
    is Float -> v.toString()
    is List<*> -> v.joinToString(", ", "[", "]") { json(it) }
    is Map<*, *> -> v.entries.joinToString(", ", "{", "}") { quote(it.key.toString()) + ": " + json(it.value) }
    else -> throw IllegalArgumentException("cannot write ${v::class}")
}

private fun quote(s: String): String = buildString {
    append('"')
    for (ch in s) when {
        ch == '"' -> append("\\\"")
        ch == '\\' -> append("\\\\")
        ch == '\n' -> append("\\n")
        ch == '\r' -> append("\\r")
        ch == '\t' -> append("\\t")
        ch < ' ' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
        else -> append(ch)
    }
    append('"')
}

private fun J.string(name: String): String =
    (this as? J.Str)?.value ?: throw IllegalArgumentException("$name: expected a string")

private fun J.bool(name: String): Boolean =
    (this as? J.Bool)?.value ?: throw IllegalArgumentException("$name: expected true or false")

private fun J.int(name: String): Int =
    (this as? J.Num)?.raw?.toIntOrNull() ?: throw IllegalArgumentException("$name: expected a whole number")

private fun J.float(name: String): Float =
    (this as? J.Num)?.raw?.toFloatOrNull() ?: throw IllegalArgumentException("$name: expected a number")

private fun J.intMap(name: String): Map<Int, Int> {
    val o = this as? J.Obj ?: throw IllegalArgumentException("$name: expected an object")
    return o.fields.entries.associate { (k, v) ->
        (k.toIntOrNull() ?: throw IllegalArgumentException("$name: \"$k\" is not a number")) to v.int("$name.$k")
    }
}

private fun J.floatMap(name: String): Map<Int, Float> {
    val o = this as? J.Obj ?: throw IllegalArgumentException("$name: expected an object")
    return o.fields.entries.associate { (k, v) ->
        (k.toIntOrNull() ?: throw IllegalArgumentException("$name: \"$k\" is not a number")) to v.float("$name.$k")
    }
}

private fun J.ruleList(name: String): List<AppRule> {
    val arr = this as? J.Arr ?: throw IllegalArgumentException("$name: expected a list")
    return arr.items.mapIndexed { idx, item ->
        val m = (item as? J.Obj ?: throw IllegalArgumentException("$name[$idx]: expected an object")).fields
        val pkg = m["pkg"]?.string("$name[$idx].pkg")?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("$name[$idx].pkg: expected a package name")
        val float = m["float"]?.let { v ->
            when (v.string("$name[$idx].float")) {
                "always" -> FloatMode.Always
                "never" -> FloatMode.Never
                else -> throw IllegalArgumentException("$name[$idx].float: expected always or never")
            }
        } ?: FloatMode.Default
        val workspace = m["workspace"]?.int("$name[$idx].workspace") ?: 0
        if (workspace < 0 || workspace > 9) throw IllegalArgumentException("$name[$idx].workspace must be 0..9")
        val dpiRaw = m["dpi"]?.int("$name[$idx].dpi") ?: 0
        val dpi = if (dpiRaw == -1) -1 else if (dpiRaw == 0) 0 else dpiRaw.coerceIn(96, 640)
        val maxWidthRaw = m["maxWidth"]?.int("$name[$idx].maxWidth") ?: 0
        val maxWidth = if (maxWidthRaw < 0) -1 else maxWidthRaw.coerceIn(0, 4000)
        AppRule(
            pkg = pkg,
            float = float,
            workspace = workspace,
            remember = m["remember"]?.bool("$name[$idx].remember") ?: false,
            maximize = m["maximize"]?.bool("$name[$idx].maximize") ?: false,
            dpi = dpi,
            maxWidth = maxWidth,
            fullscreen = m["fullscreen"]?.bool("$name[$idx].fullscreen") ?: false,
        )
    }
}

/** Recursive descent over one JSON document; every syntax error is an [IllegalArgumentException]. */
private class JsonParser(private val text: String) {
    private var i = 0
    private var depth = 0

    private companion object {
        const val MAX_DEPTH = 32
    }

    fun parse(): J {
        val v = value()
        space()
        if (i != text.length) fail("trailing characters")
        return v
    }

    private fun fail(msg: String): Nothing = throw IllegalArgumentException("$msg at $i")

    private fun space() { while (i < text.length && text[i].isWhitespace()) i++ }

    private fun value(): J {
        space()
        if (i >= text.length) fail("unexpected end of the file")
        return when (val ch = text[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> J.Str(string())
            't' -> word("true", J.Bool(true))
            'f' -> word("false", J.Bool(false))
            'n' -> word("null", J.Null)
            else -> if (ch == '-' || ch.isDigit()) number() else fail("unexpected '$ch'")
        }
    }

    private fun word(w: String, v: J): J {
        if (!text.startsWith(w, i)) fail("expected $w")
        i += w.length
        return v
    }

    private fun obj(): J.Obj {
        if (depth >= MAX_DEPTH) fail("too deeply nested")
        depth++
        try {
            i++
            val m = LinkedHashMap<String, J>()
            space()
            if (i < text.length && text[i] == '}') { i++; return J.Obj(m) }
            while (true) {
                space()
                if (i >= text.length || text[i] != '"') fail("expected a key")
                val k = string()
                space()
                if (i >= text.length || text[i] != ':') fail("expected ':'")
                i++
                m[k] = value()
                space()
                when {
                    i >= text.length -> fail("unterminated object")
                    text[i] == ',' -> i++
                    text[i] == '}' -> { i++; return J.Obj(m) }
                    else -> fail("expected ',' or '}'")
                }
            }
        } finally {
            depth--
        }
    }

    private fun arr(): J.Arr {
        if (depth >= MAX_DEPTH) fail("too deeply nested")
        depth++
        try {
            i++
            val list = ArrayList<J>()
            space()
            if (i < text.length && text[i] == ']') { i++; return J.Arr(list) }
            while (true) {
                list += value()
                space()
                when {
                    i >= text.length -> fail("unterminated list")
                    text[i] == ',' -> i++
                    text[i] == ']' -> { i++; return J.Arr(list) }
                    else -> fail("expected ',' or ']'")
                }
            }
        } finally {
            depth--
        }
    }

    private fun string(): String {
        i++
        val sb = StringBuilder()
        while (true) {
            if (i >= text.length) fail("unterminated string")
            when (val ch = text[i++]) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= text.length) fail("unterminated escape")
                    when (val e = text[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > text.length) fail("bad unicode escape")
                            val hex = text.substring(i, i + 4)
                            sb.append(hex.toIntOrNull(16)?.toChar() ?: fail("bad unicode escape"))
                            i += 4
                        }
                        else -> fail("bad escape '$e'")
                    }
                }
                else -> sb.append(ch)
            }
        }
    }

    private fun number(): J.Num {
        val start = i
        if (i < text.length && text[i] == '-') i++
        while (i < text.length && text[i].isDigit()) i++
        if (i < text.length && text[i] == '.') {
            i++
            while (i < text.length && text[i].isDigit()) i++
        }
        if (i < text.length && (text[i] == 'e' || text[i] == 'E')) {
            i++
            if (i < text.length && (text[i] == '+' || text[i] == '-')) i++
            while (i < text.length && text[i].isDigit()) i++
        }
        if (i == start) fail("expected a number")
        return J.Num(text.substring(start, i))
    }
}
