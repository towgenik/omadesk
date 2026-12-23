package dev.omadesk.config

import dev.omadesk.wm.*

import dev.omadesk.ui.Theme
import dev.omadesk.wm.Wallpaper

import android.view.KeyEvent

/**
 * One desktop shortcut, in the Omarchy/Hyprland grammar: Super is the desktop modifier, Shift moves or
 * reverses, Ctrl takes a bigger step or opens a panel, Alt is a variant of the same thing.
 *
 * The table is the single source of truth for both the dispatcher and the Super+K help overlay, so a
 * binding can never be listed but not work, or work but not be listed.
 */
data class KeyBinding(
    val key: Int,
    val action: String,
    val title: String,
    val meta: Boolean = true,
    val shift: Boolean = false,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    /** Resize deltas, in pixels, for [Keymap.RESIZE]. */
    val dx: Int = 0,
    val dy: Int = 0,
    /** Action argument (workspace number, tab slot). */
    val arg: Int = 0,
    /** Repeat while the key is held (resizing, scrolling). */
    val repeat: Boolean = false,
    /** Stable id for user overrides: the action, or `action#n` when one action owns several bindings. */
    val id: String = action,
) {
    fun chord() = Chord(key, meta, shift, ctrl, alt)

    /** The same binding on another chord; the action, its [arg] and the resize deltas stay. */
    fun with(c: Chord) = copy(key = c.key, meta = c.meta, shift = c.shift, ctrl = c.ctrl, alt = c.alt)
}

/** One shortcut chord: the key plus its modifiers. Stored as `keycode:mask` (Super 1, Shift 2, Ctrl 4, Alt 8). */
data class Chord(
    val key: Int,
    val meta: Boolean = false,
    val shift: Boolean = false,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
) {
    fun matches(e: KeyEvent) = e.keyCode == key && e.isMetaPressed == meta && e.isShiftPressed == shift &&
        e.isCtrlPressed == ctrl && e.isAltPressed == alt

    fun encode() = "$key:" +
        ((if (meta) 1 else 0) or (if (shift) 2 else 0) or (if (ctrl) 4 else 0) or (if (alt) 8 else 0))

    companion object {
        fun decode(s: String): Chord? {
            val key = s.substringBefore(':').toIntOrNull() ?: return null
            if (key <= 0) return null // keyCodes are positive; 0 can never match a real key
            val mask = s.substringAfter(':', "").toIntOrNull() ?: return null
            return Chord(key, meta = mask and 1 != 0, shift = mask and 2 != 0, ctrl = mask and 4 != 0, alt = mask and 8 != 0)
        }
    }
}

object Keymap {
    const val MENU = "menu"
    const val DESKTOP = "desktop-menu"
    const val APPS = "apps"
    const val SYSTEM_MENU = "system-menu"
    const val LOCK = "lock"
    const val HELP = "help"
    const val VOICE = "voice"
    const val CLOSE = "close"
    const val BACK = "back"
    const val HOME = "home"
    const val MINIMIZE = "minimize"
    const val MAXIMIZE = "maximize"
    const val FULLSCREEN = "fullscreen"
    const val TOGGLE_BAR = "toggle-bar"
    const val DOCK = "dock"
    const val STICKY = "sticky"
    const val SCRATCHPAD = "scratchpad"
    const val SCRATCHPAD_SEND = "scratchpad-send"
    const val TOGGLE_GAPS = "toggle-gaps"
    const val FULLSCREEN_DESK = "fullscreen-desk"
    const val NOTIFICATIONS = "notifications"
    const val CLEAR_NOTIFICATIONS = "clear-notifications"
    const val DISMISS_NOTIFICATION = "dismiss-notification"
    const val THEME = "theme"
    const val WALLPAPER = "wallpaper"
    const val SCALE_UP = "scale-up"
    const val SCALE_DOWN = "scale-down"
    const val RESIZE = "resize"
    const val SCREENSHOT = "screenshot"
    const val REGION_SCREENSHOT = "region-screenshot"
    const val COLOUR_PICKER = "colour-picker"
    const val NIGHT_LIGHT = "night-light"
    const val RECORD = "record"
    const val OVERVIEW = "overview"
    const val QUAKE = "quake"
    const val TERMINAL = "terminal"
    const val HARNESS = "harness"
    const val QUICK = "quick-settings"
    const val SELECT_ALL = "select-all"
    const val COPY = "copy"
    const val CUT = "cut"
    const val PASTE = "paste"
    const val CLIPBOARD = "clipboard"
    const val FLOAT = "float"
    const val LAYOUT = "layout"
    const val LAYOUT_BACK = "layout-back"
    const val WORKSPACE = "workspace"
    const val MOVE_WORKSPACE = "move-workspace"
    const val MOVE_WORKSPACE_SILENT = "move-workspace-silent"
    const val WORKSPACE_NEXT = "workspace-next"
    const val WORKSPACE_PREV = "workspace-prev"
    const val FOCUS_LEFT = "focus-left"
    const val FOCUS_RIGHT = "focus-right"
    const val FOCUS_UP = "focus-up"
    const val FOCUS_DOWN = "focus-down"
    const val MOVE_LEFT = "move-left"
    const val MOVE_RIGHT = "move-right"
    const val MOVE_UP = "move-up"
    const val MOVE_DOWN = "move-down"
    const val GROUP = "group"
    const val GROUP_OUT = "group-out"
    const val GROUP_CYCLE = "group-cycle"
    const val GROUP_TAB = "group-tab"
    const val PHONE_SEND = "phone-send"
    const val PHONE_PULL = "phone-pull"
    const val DISPLAY_NEXT = "display-next"
    const val DISPLAY_PREV = "display-prev"
    const val DISPLAY_CYCLE = "display-cycle"

    private const val MINUS = KeyEvent.KEYCODE_MINUS
    private const val EQUALS = KeyEvent.KEYCODE_EQUALS

    /** Keys the phone owns: they are never recordable as a shortcut, whatever the modifiers. */
    private val RESERVED = setOf(
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH,
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP,
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_ENDCALL, KeyEvent.KEYCODE_CAMERA,
        KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_RECORD,
    )

    /** Keys that only modify others: a chord needs a real key besides them. */
    val MODIFIERS = setOf(
        KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT,
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
        KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_NUM_LOCK, KeyEvent.KEYCODE_SCROLL_LOCK,
        KeyEvent.KEYCODE_FUNCTION,
    )

    /** True while the Settings shortcut recorder is open: the desk leaves every key to the app. */
    @Volatile
    var capturing = false

    val bindings: List<KeyBinding> = buildList {
        // ---- menus and help (Omarchy: Super+Space = Apps launcher, Super+Alt+Space = Omarchy Menu) ----
        add(KeyBinding(KeyEvent.KEYCODE_SPACE, APPS, "App launcher"))
        add(KeyBinding(KeyEvent.KEYCODE_SPACE, MENU, "Omarchy menu", alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_D, DESKTOP, "Desktop menu", alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_ESCAPE, SYSTEM_MENU, "System menu"))
        add(KeyBinding(KeyEvent.KEYCODE_L, LOCK, "Lock screen", ctrl = true))
        add(KeyBinding(KeyEvent.KEYCODE_K, HELP, "Keyboard shortcuts"))

        // ---- windows and focus ----
        add(KeyBinding(KeyEvent.KEYCODE_Q, CLOSE, "Close window"))
        add(KeyBinding(KeyEvent.KEYCODE_W, CLOSE, "Close window"))
        add(KeyBinding(KeyEvent.KEYCODE_DEL, BACK, "Back"))
        add(KeyBinding(KeyEvent.KEYCODE_H, HOME, "Home (show desktop)"))
        add(KeyBinding(KeyEvent.KEYCODE_M, MINIMIZE, "Minimize window"))
        add(KeyBinding(KeyEvent.KEYCODE_F, FULLSCREEN, "Full screen"))
        add(KeyBinding(KeyEvent.KEYCODE_F11, FULLSCREEN, "Full screen", meta = false))
        add(KeyBinding(KeyEvent.KEYCODE_F, MAXIMIZE, "Full width", alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_D, VOICE, "Voice assistant"))

        // ---- windows, focus and workspaces (Omarchy's Super plane) ----
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_LEFT, FOCUS_LEFT, "Focus left"))
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_RIGHT, FOCUS_RIGHT, "Focus right"))
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_UP, FOCUS_UP, "Focus up"))
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_DOWN, FOCUS_DOWN, "Focus down"))
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_LEFT, MOVE_LEFT, "Swap left", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_RIGHT, MOVE_RIGHT, "Swap right", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_UP, MOVE_UP, "Swap up", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_DOWN, MOVE_DOWN, "Swap down", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_T, FLOAT, "Toggle floating"))
        add(KeyBinding(KeyEvent.KEYCODE_O, STICKY, "Pop out (all workspaces)"))
        add(KeyBinding(KeyEvent.KEYCODE_P, PHONE_SEND, "Send window to the phone"))
        add(KeyBinding(KeyEvent.KEYCODE_P, PHONE_PULL, "Bring a window from the phone", shift = true))
        // Displays: the focused window cycles through the extended ones. Ctrl+Alt+Tab is Omarchy's
        // cycle-monitors chord; with one desk it is the same move to the next display.
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_RIGHT, DISPLAY_NEXT, "Move window to next display", shift = true, ctrl = true))
        add(KeyBinding(KeyEvent.KEYCODE_DPAD_LEFT, DISPLAY_PREV, "Move window to previous display", shift = true, ctrl = true))
        add(KeyBinding(KeyEvent.KEYCODE_TAB, DISPLAY_CYCLE, "Cycle displays", meta = false, ctrl = true, alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_S, SCRATCHPAD, "Scratchpad"))
        add(KeyBinding(KeyEvent.KEYCODE_S, SCRATCHPAD_SEND, "Send to scratchpad", alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_L, LAYOUT, "Cycle layout"))
        add(KeyBinding(KeyEvent.KEYCODE_L, LAYOUT_BACK, "Cycle layout back", alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_G, GROUP, "Group / ungroup"))
        add(KeyBinding(KeyEvent.KEYCODE_G, GROUP_OUT, "Move out of group", alt = true))
        // Before the overview binding: Super+Alt+Tab cycles a focused group's tabs, otherwise it opens the overview.
        add(KeyBinding(KeyEvent.KEYCODE_TAB, GROUP_CYCLE, "Cycle group tabs", alt = true))
        for (i in 1..5) add(KeyBinding(KeyEvent.KEYCODE_0 + i, GROUP_TAB, "Group tab $i", alt = true, arg = i))
        add(KeyBinding(KeyEvent.KEYCODE_TAB, WORKSPACE_NEXT, "Next workspace"))
        add(KeyBinding(KeyEvent.KEYCODE_TAB, WORKSPACE_PREV, "Previous workspace", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_TAB, OVERVIEW, "Overview (recents)", ctrl = true))
        for (i in 1..9) {
            add(KeyBinding(KeyEvent.KEYCODE_0 + i, WORKSPACE, "Workspace $i", arg = i))
            add(KeyBinding(KeyEvent.KEYCODE_0 + i, MOVE_WORKSPACE, "Move to workspace $i", shift = true, arg = i))
            add(KeyBinding(KeyEvent.KEYCODE_0 + i, MOVE_WORKSPACE_SILENT, "Move silently to workspace $i", shift = true, alt = true, arg = i))
        }

        // ---- resizing (Omarchy: Super+-/= adjusts, Shift for height, Alt small, Ctrl big) ----
        for ((ctrl, alt, step) in listOf(Triple(false, false, 100), Triple(false, true, 25), Triple(true, false, 300))) {
            val tag = if (ctrl) " (big)" else if (alt) " (fine)" else ""
            add(KeyBinding(MINUS, RESIZE, "Shrink window$tag", ctrl = ctrl, alt = alt, dx = -step, repeat = true))
            add(KeyBinding(EQUALS, RESIZE, "Expand window$tag", ctrl = ctrl, alt = alt, dx = step, repeat = true))
            add(KeyBinding(MINUS, RESIZE, "Shrink window up$tag", shift = true, ctrl = ctrl, alt = alt, dy = -step, repeat = true))
            add(KeyBinding(EQUALS, RESIZE, "Expand window down$tag", shift = true, ctrl = ctrl, alt = alt, dy = step, repeat = true))
        }

        // ---- panels, style and toggles ----
        add(KeyBinding(KeyEvent.KEYCODE_GRAVE, QUAKE, "Quake console"))
        add(KeyBinding(KeyEvent.KEYCODE_ENTER, TERMINAL, "Terminal (Termux)"))
        add(KeyBinding(KeyEvent.KEYCODE_ENTER, HARNESS, "CLI launcher", ctrl = true))
        add(KeyBinding(KeyEvent.KEYCODE_A, QUICK, "Quick settings", ctrl = true))
        add(KeyBinding(KeyEvent.KEYCODE_COMMA, NOTIFICATIONS, "Notifications"))
        add(KeyBinding(KeyEvent.KEYCODE_COMMA, CLEAR_NOTIFICATIONS, "Clear notifications", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_COMMA, DISMISS_NOTIFICATION, "Dismiss latest notification", alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_T, THEME, "Theme", ctrl = true))
        add(KeyBinding(KeyEvent.KEYCODE_W, WALLPAPER, "Wallpaper", ctrl = true))
        add(KeyBinding(KeyEvent.KEYCODE_SPACE, WALLPAPER, "Wallpaper", ctrl = true))
        add(KeyBinding(KeyEvent.KEYCODE_SLASH, SCALE_UP, "Interface size up"))
        add(KeyBinding(KeyEvent.KEYCODE_SLASH, SCALE_DOWN, "Interface size down", alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_SPACE, TOGGLE_BAR, "Toggle the top bar", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_N, NIGHT_LIGHT, "Night light", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_D, DOCK, "Dock: auto / always / off", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_DEL, TOGGLE_GAPS, "Toggle window gaps", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_F, FULLSCREEN_DESK, "Full screen desktop", ctrl = true, alt = true))

        // ---- capture ----
        add(KeyBinding(KeyEvent.KEYCODE_S, SCREENSHOT, "Screenshot", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_S, REGION_SCREENSHOT, "Region screenshot", shift = true, alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_R, RECORD, "Record the screen", shift = true))
        add(KeyBinding(KeyEvent.KEYCODE_C, SCREENSHOT, "Screenshot", ctrl = true, alt = true))
        add(KeyBinding(KeyEvent.KEYCODE_SYSRQ, SCREENSHOT, "Screenshot", meta = false))
        add(KeyBinding(KeyEvent.KEYCODE_SYSRQ, COLOUR_PICKER, "Pick a colour"))

        // ---- clipboard: the universal Ctrl shortcuts, sent to the focused app ----
        add(KeyBinding(KeyEvent.KEYCODE_A, SELECT_ALL, "Select all in the app"))
        add(KeyBinding(KeyEvent.KEYCODE_C, COPY, "Copy"))
        add(KeyBinding(KeyEvent.KEYCODE_X, CUT, "Cut"))
        add(KeyBinding(KeyEvent.KEYCODE_V, PASTE, "Paste"))
        add(KeyBinding(KeyEvent.KEYCODE_V, CLIPBOARD, "Clipboard history", ctrl = true))
    }.withIds()

    /**
     * Give every binding its override id: the action, or `action#n` when one action owns several
     * bindings (workspace keys, resize steps, aliases), numbered in table order.
     */
    private fun List<KeyBinding>.withIds(): List<KeyBinding> {
        val counts = groupingBy { it.action }.eachCount()
        val seen = HashMap<String, Int>()
        return map { b ->
            val n = (seen[b.action] ?: 0) + 1
            seen[b.action] = n
            if (counts[b.action] == 1) b else b.copy(id = "${b.action}#$n")
        }
    }

    // ---- user overrides: cached to keep every keystroke zero-allocation ----

    /** One immutable snapshot of the overrides and the resulting bindings, published atomically. */
    private class Cache(
        val raw: String,
        val overrides: Map<String, Chord>,
        val effective: List<KeyBinding>,
    )

    private val cacheLock = Any()
    @Volatile private var cache: Cache? = null

    private fun buildCache(raw: String): Cache {
        val resolved = resolveKeyOverrides(raw)
        return Cache(raw, resolved.overrides, resolved.effective)
    }

    private fun ensureCache(): Cache {
        val raw = Prefs.keyOverrides
        val cached = cache
        if (cached != null && cached.raw == raw) return cached
        return synchronized(cacheLock) {
            val latestRaw = Prefs.keyOverrides
            val current = cache
            if (current != null && current.raw == latestRaw) current
            else buildCache(latestRaw).also { cache = it }
        }
    }

    /** The table with the user's overrides applied, in table order: what the dispatcher and the help use. */
    fun effective(): List<KeyBinding> = ensureCache().effective

    fun overrides(): Map<String, Chord> = ensureCache().overrides

    fun setOverride(id: String, c: Chord) {
        val b = bindings.firstOrNull { it.id == id } ?: return
        val map = overrides().toMutableMap()
        if (b.chord() == c) map.remove(id) else map[id] = c
        save(map)
    }

    fun resetOverride(id: String) = save(overrides() - id)

    fun resetOverrides() = save(emptyMap())

    private fun save(map: Map<String, Chord>) {
        synchronized(cacheLock) {
            val raw = map.entries.joinToString(",") { "${it.key}=${it.value.encode()}" }
            Prefs.keyOverrides = raw
            cache = buildCache(raw)
        }
    }

    fun match(event: KeyEvent): KeyBinding? {
        val list = ensureCache().effective
        for (i in list.indices) {
            val b = list[i]
            if (b.chord().matches(event)) return b
        }
        return null
    }

    /** Why [c] cannot become the shortcut of [id], or null when it can. */
    fun rejected(c: Chord, id: String): String? = when {
        c.key in RESERVED -> "The phone keeps this key"
        c.key in MODIFIERS -> "Add a key to the modifiers"
        !c.meta && !free(c) -> "Hold Super too"
        else -> effective().firstOrNull { it.id != id && it.chord() == c }?.let { "Already used for ${it.title}" }
    }

    /** Bare function keys and Print Screen are safe on their own; every other key without Super would be
     *  taken from the apps (typing, Ctrl/Alt shortcuts). */
    private fun free(c: Chord) =
        (c.key in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 || c.key == KeyEvent.KEYCODE_SYSRQ) &&
            !c.shift && !c.ctrl && !c.alt

    /** One action plus every way to trigger it (primary binding, alias bindings, and built-in fallbacks). */
    data class ShortcutGroup(
        val title: String,
        val bindings: List<KeyBinding>,
        val extraLabels: List<String> = emptyList(),
    )

    private data class GroupKey(
        val action: String,
        val title: String,
        val arg: Int,
        val dx: Int,
        val dy: Int,
    )

    fun grouped(list: List<KeyBinding> = effective()): List<ShortcutGroup> {
        val buckets = LinkedHashMap<GroupKey, MutableList<KeyBinding>>()
        for (b in list) {
            buckets.getOrPut(GroupKey(b.action, b.title, b.arg, b.dx, b.dy)) { ArrayList(2) }.add(b)
        }
        return buckets.entries.map { (k, items) ->
            val extras = when (k.action) {
                CLOSE -> listOf("Alt + F4")
                OVERVIEW -> listOf("Super + Alt + Tab")
                else -> emptyList()
            }
            ShortcutGroup(k.title, items, extras)
        }
    }

    fun groupLabels(g: ShortcutGroup): List<String> = (g.bindings.map(::label) + g.extraLabels).distinct()

    /** How a binding or a chord prints: `Super + Shift + Space`. */
    fun label(b: KeyBinding): String = label(b.chord())

    fun label(c: Chord): String {
        val parts = ArrayList<String>()
        if (c.meta) parts += "Super"
        if (c.ctrl) parts += "Ctrl"
        if (c.alt) parts += "Alt"
        if (c.shift) parts += "Shift"
        if (c.key != 0 && c.key !in MODIFIERS) parts += keyName(c.key)
        return if (parts.isEmpty()) "…" else parts.joinToString(" + ")
    }

    internal fun keyName(key: Int): String = when (key) {
        KeyEvent.KEYCODE_DEL -> "Backspace"
        KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
        KeyEvent.KEYCODE_ESCAPE -> "Esc"
        KeyEvent.KEYCODE_TAB -> "Tab"
        KeyEvent.KEYCODE_SPACE -> "Space"
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "Enter"
        KeyEvent.KEYCODE_DPAD_LEFT -> "Left"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"
        KeyEvent.KEYCODE_DPAD_UP -> "Up"
        KeyEvent.KEYCODE_DPAD_DOWN -> "Down"
        KeyEvent.KEYCODE_SYSRQ -> "Print"
        KeyEvent.KEYCODE_GRAVE -> "`"
        KeyEvent.KEYCODE_MINUS -> "-"
        KeyEvent.KEYCODE_EQUALS -> "="
        KeyEvent.KEYCODE_COMMA -> ","
        KeyEvent.KEYCODE_PERIOD -> "."
        KeyEvent.KEYCODE_SLASH -> "/"
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('A' + (key - KeyEvent.KEYCODE_A)).toString()
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ('0' + (key - KeyEvent.KEYCODE_0)).toString()
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "F${key - KeyEvent.KEYCODE_F1 + 1}"
        else -> KeyEvent.keyCodeToString(key).removePrefix("KEYCODE_")
            .replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
    }
}

/** A validated override map and the binding table it produces. */
internal data class ResolvedOverrides(val overrides: Map<String, Chord>, val effective: List<KeyBinding>)

/**
 * Parse the stored `id=key:mask` override string against [table].
 *
 * An entry is dropped when it names an unknown binding, when its chord is the default of any
 * binding (an imported configuration must never silently shadow Super+Enter, Super+Ctrl+Enter or
 * anything else), or when another override already claimed the chord. Ties are resolved in table
 * order, the same order [Keymap.match] dispatches in.
 */
internal fun resolveKeyOverrides(raw: String, table: List<KeyBinding> = Keymap.bindings): ResolvedOverrides {
    val byId = table.associateBy { it.id }
    val defaults = table.map { it.chord() }.toHashSet()
    val parsed = LinkedHashMap<String, Chord>()
    for (entry in raw.split(',')) {
        val i = entry.indexOf('=')
        if (i <= 0) continue
        val id = entry.substring(0, i)
        if (id !in byId) continue
        val chord = Chord.decode(entry.substring(i + 1)) ?: continue
        parsed[id] = chord
    }
    val accepted = LinkedHashMap<String, Chord>()
    for (b in table) {
        val chord = parsed[b.id] ?: continue
        if (chord in defaults) continue
        if (accepted.values.any { it == chord }) continue
        accepted[b.id] = chord
    }
    return ResolvedOverrides(accepted, table.map { b -> accepted[b.id]?.let(b::with) ?: b })
}
