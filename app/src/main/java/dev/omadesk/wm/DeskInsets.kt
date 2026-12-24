package dev.omadesk.wm

/** Where an element anchored to an axis sits inside the display. */
enum class InsetAlign { START, CENTER, END }

/**
 * System-bar insets (left, top, right, bottom) that shrink the usable desk area inside the display.
 * Pure Kotlin so the geometry can be unit-tested without Android framework state.
 */
data class DeskInsets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0) {
    val isEmpty: Boolean get() = left <= 0 && top <= 0 && right <= 0 && bottom <= 0

    /** Non-negative copy (platform insets are already non-negative; defensive for bad callers/tests). */
    fun sanitized(): DeskInsets = DeskInsets(
        left.coerceAtLeast(0), top.coerceAtLeast(0), right.coerceAtLeast(0), bottom.coerceAtLeast(0),
    )

    /** The usable area left inside [bounds] once the system bars are excluded. Never inverted. */
    fun usable(bounds: Box): Box {
        val l = bounds.left + left.coerceAtLeast(0)
        val t = bounds.top + top.coerceAtLeast(0)
        val r = (bounds.right - right.coerceAtLeast(0)).coerceAtLeast(l)
        val b = (bounds.bottom - bottom.coerceAtLeast(0)).coerceAtLeast(t)
        return Box(l, t, r, b)
    }

    /** Offset needed to centre a window in the usable area instead of the full display. */
    fun centerXShift(): Int = (left.coerceAtLeast(0) - right.coerceAtLeast(0)) / 2
    fun centerYShift(): Int = (top.coerceAtLeast(0) - bottom.coerceAtLeast(0)) / 2

    /** Offset from the display edge for a window aligned [align] on the horizontal axis. */
    fun offsetX(align: InsetAlign): Int = when (align) {
        InsetAlign.START -> left.coerceAtLeast(0)
        InsetAlign.CENTER -> centerXShift()
        InsetAlign.END -> right.coerceAtLeast(0)
    }

    /** Offset from the display edge for a window aligned [align] on the vertical axis. */
    fun offsetY(align: InsetAlign): Int = when (align) {
        InsetAlign.START -> top.coerceAtLeast(0)
        InsetAlign.CENTER -> centerYShift()
        InsetAlign.END -> bottom.coerceAtLeast(0)
    }

    companion object {
        val ZERO = DeskInsets()
    }
}
