package dev.omadesk.touchpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.min

/**
 * Shared bottom rounded-corner clipping for full-screen touchpad chrome/decks.
 * Corners are clipped along a circular arc matching the display's rounded-corner radius so
 * panels can run all the way to the screen edges without global side gutters. Touch handling is
 * untouched: only drawing is clipped.
 */
internal class CornerClip {
    private val path = Path()
    var radius: Float = 0f
        private set
    var bottomLeft: Boolean = false
        private set
    var bottomRight: Boolean = false
        private set

    fun set(radius: Float, bottomLeft: Boolean, bottomRight: Boolean): Boolean {
        val r = if (radius.isFinite() && radius > 0f) radius else 0f
        if (r == this.radius && bottomLeft == this.bottomLeft && bottomRight == this.bottomRight) return false
        this.radius = r
        this.bottomLeft = bottomLeft
        this.bottomRight = bottomRight
        return true
    }

    /** Draws [draw] clipped to the view rectangle with optional rounded bottom corners. */
    fun withClip(view: View, canvas: Canvas, draw: () -> Unit) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        val r = radius
        if (r <= 0f || w <= 0f || h <= 0f || (!bottomLeft && !bottomRight)) {
            draw()
            return
        }
        val cut = min(r, min(w, h) * 0.5f)
        path.reset()
        path.moveTo(0f, 0f)
        path.lineTo(w, 0f)
        if (bottomRight) {
            path.lineTo(w, h - cut)
            // Bottom-right corner arc: right edge -> bottom edge, inside the circle of radius cut.
            path.arcTo(w - 2f * cut, h - 2f * cut, w, h, 0f, 90f, false)
        } else {
            path.lineTo(w, h)
        }
        if (bottomLeft) {
            path.lineTo(cut, h)
            // Bottom-left corner arc: bottom edge -> left edge.
            path.arcTo(0f, h - 2f * cut, 2f * cut, h, 90f, 90f, false)
        } else {
            path.lineTo(0f, h)
        }
        path.close()
        val save = canvas.save()
        canvas.clipPath(path)
        try {
            draw()
        } finally {
            canvas.restoreToCount(save)
        }
    }
}

internal class CornerClipFrameLayout(ctx: Context) : FrameLayout(ctx) {
    private val cornerClip = CornerClip()

    fun setBottomRoundedClip(radius: Float, bottomLeft: Boolean, bottomRight: Boolean) {
        if (cornerClip.set(radius, bottomLeft, bottomRight)) invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        cornerClip.withClip(this, canvas) { super.dispatchDraw(canvas) }
    }
}

internal class CornerClipLinearLayout(ctx: Context) : LinearLayout(ctx) {
    private val cornerClip = CornerClip()

    fun setBottomRoundedClip(radius: Float, bottomLeft: Boolean, bottomRight: Boolean) {
        if (cornerClip.set(radius, bottomLeft, bottomRight)) invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        cornerClip.withClip(this, canvas) { super.dispatchDraw(canvas) }
    }
}
