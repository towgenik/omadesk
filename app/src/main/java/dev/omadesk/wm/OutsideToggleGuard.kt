package dev.omadesk.wm

/**
 * Names the overlay an outside press dismissed. One channel per panel (the quick panel covers both
 * its GEAR and CLOCK buttons; the app launcher is separate from the start menu) so a press on one
 * button can never swallow the click meant for another panel's button.
 */
internal object OutsideChannel {
    const val MENU = "menu"
    const val APPS = "apps"
    const val QUICK = "quick"
    const val QUAKE = "quake"
    const val CLIPBOARD = "clipboard"
    const val HELP = "help"
    const val THEME = "theme"
    const val POPUP_BAR = "popup.bar"
    const val POPUP_DOCK = "popup.dock"
    const val POPUP_AT = "popup.at"
}

/**
 * Suppresses the click that would toggle a panel back open right after the same gesture dismissed it.
 *
 * Bar/dock buttons live in their own overlay windows, so a press on one is an outside touch for the
 * panel it toggles: the panel's `onOutside` handler runs at DOWN and hides it, then the button's
 * click runs at UP, sees the panel closed and reopens it: the flicker the user reported. [dismissed]
 * remembers that hide per channel; the matching toggle calls [consume] and closes instead.
 *
 * Plain Kotlin, no Android types, main thread only: unit-tested in OutsideToggleGuardTest.
 */
class OutsideToggleGuard(private val windowMs: Long = DEFAULT_WINDOW_MS) {

    private class Dismissal(val at: Long, val x: Int, val y: Int)

    private val dismissals = HashMap<String, Dismissal>()

    /** Record that [channel]'s panel was hidden by an outside press at [at] (uptime millis). */
    fun dismissed(channel: String, at: Long, x: Int = 0, y: Int = 0) {
        dismissals[channel] = Dismissal(at, x, y)
    }

    /**
     * True when [channel]'s panel was dismissed by an outside press no longer than [windowMs] ago:
     * the caller's click belongs to that same gesture and must only close, never reopen.
     *
     * The entry is consumed even when it does not match, so a stale dismissal can never eat a later
     * deliberate click. With [radius] >= 0 the press must also be within [radius] of the recorded
     * spot (0 = exact), which keeps an anchor-toggled context menu working on another icon while the
     * same anchor closes.
     */
    fun consume(channel: String, at: Long, x: Int = 0, y: Int = 0, radius: Int = -1): Boolean {
        val d = dismissals.remove(channel) ?: return false
        if (at < d.at || at - d.at > windowMs) return false
        if (radius >= 0) {
            val dx = (x - d.x).toLong()
            val dy = (y - d.y).toLong()
            if (dx * dx + dy * dy > radius.toLong() * radius) return false
        }
        return true
    }

    /** Forget every pending dismissal: another panel opened, so no click belongs to an old gesture. */
    fun clear() = dismissals.clear()

    companion object {
        /**
         * Covers a normal click (down + up) as well as the 500 ms long-press secondary gesture:
         * a bar/dock long-press dismisses the panel at DOWN and fires its anchor popup/toggle at
         * the long-press timeout, which must still be swallowed instead of reopening. The token is
         * consumed by the first toggle call, so a subsequent deliberate click opens normally.
         */
        const val DEFAULT_WINDOW_MS = 900L
    }
}
