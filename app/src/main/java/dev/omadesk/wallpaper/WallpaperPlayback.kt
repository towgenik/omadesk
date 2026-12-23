package dev.omadesk.wallpaper

/**
 * The single rule for whether live wallpaper frames should be produced right now. Any host
 * (desktop overlay view or system wallpaper engine) combines its own visibility facts here so
 * hidden, covered, sleeping or motion-reduced surfaces never schedule frame work.
 */
object WallpaperPlayback {
    fun animating(
        visible: Boolean,
        displayOn: Boolean,
        exposed: Boolean,
        surfaceValid: Boolean,
        live: Boolean,
        reduceMotion: Boolean,
    ): Boolean = visible && displayOn && exposed && surfaceValid && live && !reduceMotion
}

/**
 * Accumulated animation time that only moves while playback is running.
 *
 * Feed it the host's monotonic clock and the current [WallpaperPlayback.animating] result. While
 * animating, the first call anchors the clock (adding no elapsed time), and later calls add the
 * time since the previous call. While paused, the phase holds and the anchor is cleared, so the
 * pause duration is never counted and resuming continues from the held phase without a jump.
 * [reset] returns to zero and clears the anchor.
 */
class PhaseClock {
    private var phaseMs: Long = 0L
    private var anchorMs: Long = 0L
    private var anchored: Boolean = false

    fun advance(nowMs: Long, animating: Boolean): Long {
        if (!animating) {
            anchored = false
            return phaseMs
        }
        if (!anchored) {
            anchorMs = nowMs
            anchored = true
            return phaseMs
        }
        val dt = nowMs - anchorMs
        if (dt > 0L) phaseMs += dt
        anchorMs = nowMs
        return phaseMs
    }

    fun reset() {
        phaseMs = 0L
        anchorMs = 0L
        anchored = false
    }
}
