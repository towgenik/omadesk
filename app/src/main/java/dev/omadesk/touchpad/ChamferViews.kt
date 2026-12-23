package dev.omadesk.touchpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.min

/**
 * Shared 45-degree bottom-corner chamfer clipping for full-screen touchpad chrome/decks.
 * The display's rounded corners are approximated by a straight diagonal cut (a 45-degree
 * chamfer) so panels can run all the way to the screen edges without global side gutters.
 * Touch handling is untouched: only drawing is clipped.
 */
internal class ChamferClip {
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

    /** Draws [draw] clipped to the view rectangle with optional 45-degree bottom corners. */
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
            path.lineTo(w - cut, h)
        } else {
            path.lineTo(w, h)
        }
        if (bottomLeft) {
            path.lineTo(cut, h)
            path.lineTo(0f, h - cut)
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

internal class ChamferFrameLayout(ctx: Context) : FrameLayout(ctx) {
    private val chamfer = ChamferClip()

    fun setBottomChamfer(radius: Float, bottomLeft: Boolean, bottomRight: Boolean) {
        if (chamfer.set(radius, bottomLeft, bottomRight)) invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        chamfer.withClip(this, canvas) { super.dispatchDraw(canvas) }
    }
}

internal class ChamferLinearLayout(ctx: Context) : LinearLayout(ctx) {
    private val chamfer = ChamferClip()

    fun setBottomChamfer(radius: Float, bottomLeft: Boolean, bottomRight: Boolean) {
        if (chamfer.set(radius, bottomLeft, bottomRight)) invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        chamfer.withClip(this, canvas) { super.dispatchDraw(canvas) }
    }
}
