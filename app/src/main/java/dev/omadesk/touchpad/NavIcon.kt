package dev.omadesk.touchpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import androidx.compose.ui.graphics.toArgb
import dev.omadesk.ui.C

enum class NavIcon { BACK, HOME, OVERVIEW }

/** Code-drawn Android-style navigation glyph on a 24dp viewport with a 2dp round stroke. */
class NavIconDrawable(
    context: Context,
    private val icon: NavIcon,
    color: Int,
) : Drawable() {
    private val intrinsicPx = context.dp(24)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val path = Path()
    private val oval = RectF()
    private val square = RectF()

    override fun getIntrinsicWidth(): Int = intrinsicPx
    override fun getIntrinsicHeight(): Int = intrinsicPx

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val size = minOf(b.width(), b.height()).toFloat()
        val scale = size / 24f
        val tx = b.left + (b.width() - size) / 2f
        val ty = b.top + (b.height() - size) / 2f
        val save = canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        paint.strokeWidth = 2f
        path.reset()
        when (icon) {
            NavIcon.BACK -> {
                path.moveTo(19f, 5f)
                path.lineTo(5f, 12f)
                path.lineTo(19f, 19f)
                path.close()
            }
            NavIcon.HOME -> {
                oval.set(4.5f, 4.5f, 19.5f, 19.5f)
                path.addOval(oval, Path.Direction.CW)
            }
            NavIcon.OVERVIEW -> {
                square.set(5f, 5f, 19f, 19f)
                path.addRoundRect(square, 2.5f, 2.5f, Path.Direction.CW)
            }
        }
        canvas.drawPath(path, paint)
        canvas.restoreToCount(save)
    }
}

fun navIconSelector(context: Context, icon: NavIcon): StateListDrawable {
    val idle = NavIconDrawable(context, icon, C.text.toArgb())
    val active = NavIconDrawable(context, icon, C.onAccent.toArgb())
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), active)
        addState(intArrayOf(android.R.attr.state_focused), active)
        addState(intArrayOf(android.R.attr.state_selected), active)
        addState(intArrayOf(), idle)
    }
}
