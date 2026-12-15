package dev.omadesk.touchpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.graphics.toArgb
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.ShellServer.Gamepad
import dev.omadesk.touchpad.GamepadLayout.ControlKind
import dev.omadesk.touchpad.GamepadLayout.Controls
import dev.omadesk.touchpad.GamepadLayout.DpadSpec
import dev.omadesk.touchpad.GamepadLayout.RectBox
import dev.omadesk.touchpad.GamepadLayout.StickSpec
import dev.omadesk.ui.C
import kotlin.math.hypot
import kotlin.math.min

/**
 * Full-screen zero-chrome multi-touch virtual USB gamepad canvas styled in Omadesk's monochrome/accent
 * language, with a hardware-controller conflict pause overlay.
 */
internal class GamepadView(
    ctx: Context,
    private val hapticsEnabled: () -> Boolean,
    private val onExit: () -> Unit,
    private val onAllowPlayer2: () -> Unit,
) : View(ctx) {

    private sealed interface ActivePointer {
        data class Stick(val spec: StickSpec, var dx: Float, var dy: Float, var ax: Int, var ay: Int) : ActivePointer
        data class Dpad(var hatX: Int, var hatY: Int) : ActivePointer
        data class RectBtn(val ctrl: GamepadLayout.RectControl) : ActivePointer
        data class FaceBtn(val ctrl: GamepadLayout.CircleControl) : ActivePointer
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private var controls: Controls? = null
    private var safeLeft = 0f
    private var safeTop = 0f
    private var safeRight = 0f
    private var safeBottom = 0f
    private val pointers = HashMap<Int, ActivePointer>()
    private var pausedByController: String? = null
    private var overlayExitBox = RectBox(0f, 0f, 0f, 0f)
    private var overlayP2Box = RectBox(0f, 0f, 0f, 0f)
    private var overlayPressedId: String? = null

    private val monoRegular = Typeface.MONOSPACE
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoBold
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoRegular
    }
    private val tmpRect = RectF()

    fun setHardwareControllerBlocked(controllerName: String?) {
        if (pausedByController == controllerName) return
        pausedByController = controllerName
        if (controllerName != null) releaseAllInputs()
        invalidate()
    }

    fun releaseAllInputs() {
        if (pointers.isEmpty()) return
        for (p in pointers.values) {
            when (p) {
                is ActivePointer.Stick -> ShellClient.gamepad(Gamepad.STICK, p.spec.index, 0, 0)
                is ActivePointer.Dpad -> ShellClient.gamepad(Gamepad.HAT, 0, 0)
                is ActivePointer.FaceBtn -> ShellClient.gamepad(Gamepad.KEY, p.ctrl.code, 0)
                is ActivePointer.RectBtn -> when (p.ctrl.kind) {
                    ControlKind.BUTTON -> ShellClient.gamepad(Gamepad.KEY, p.ctrl.code, 0)
                    ControlKind.TRIGGER -> ShellClient.gamepad(Gamepad.TRIGGER, p.ctrl.triggerIndex, 0)
                    ControlKind.EXIT -> {}
                }
            }
        }
        pointers.clear()
        invalidate()
    }

    private fun tapHaptic() {
        if (hapticsEnabled()) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    fun setSafeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        val l = left.toFloat(); val t = top.toFloat(); val r = right.toFloat(); val b = bottom.toFloat()
        if (l == safeLeft && t == safeTop && r == safeRight && b == safeBottom) return
        safeLeft = l; safeTop = t; safeRight = r; safeBottom = b
        if (width > 0 && height > 0) {
            controls = GamepadLayout.computeControls(width.toFloat(), height.toFloat(), safeLeft, safeTop, safeRight, safeBottom)
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        controls = if (w > 0 && h > 0) {
            GamepadLayout.computeControls(w.toFloat(), h.toFloat(), safeLeft, safeTop, safeRight, safeBottom)
        } else null
    }

    override fun onDetachedFromWindow() {
        releaseAllInputs()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val action = e.actionMasked
        val idx = e.actionIndex

        if (pausedByController != null) {
            val x = e.getX(idx)
            val y = e.getY(idx)
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    overlayPressedId = when {
                        overlayExitBox.contains(x, y) -> "EXIT"
                        overlayP2Box.contains(x, y) -> "P2"
                        else -> null
                    }
                    if (overlayPressedId != null) tapHaptic()
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val target = overlayPressedId
                    overlayPressedId = null
                    invalidate()
                    if (target == "EXIT" && overlayExitBox.contains(x, y)) onExit()
                    else if (target == "P2" && overlayP2Box.contains(x, y)) onAllowPlayer2()
                }
                MotionEvent.ACTION_CANCEL -> {
                    overlayPressedId = null
                    invalidate()
                }
            }
            return true
        }

        val c = controls ?: return false
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pid = e.getPointerId(idx)
                val x = e.getX(idx)
                val y = e.getY(idx)
                val hit = hitTest(c, x, y) ?: return true
                pointers[pid] = hit
                when (hit) {
                    is ActivePointer.Stick -> updateStick(hit, x, y)
                    is ActivePointer.Dpad -> {
                        tapHaptic()
                        updateDpad(c.dpad, hit, x, y)
                    }
                    is ActivePointer.FaceBtn -> {
                        tapHaptic()
                        ShellClient.gamepad(Gamepad.KEY, hit.ctrl.code, 1)
                    }
                    is ActivePointer.RectBtn -> {
                        tapHaptic()
                        when (hit.ctrl.kind) {
                            ControlKind.BUTTON -> ShellClient.gamepad(Gamepad.KEY, hit.ctrl.code, 1)
                            ControlKind.TRIGGER -> ShellClient.gamepad(Gamepad.TRIGGER, hit.ctrl.triggerIndex, 255)
                            ControlKind.EXIT -> {}
                        }
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                var dirty = false
                for (i in 0 until e.pointerCount) {
                    val pid = e.getPointerId(i)
                    val active = pointers[pid] ?: continue
                    val x = e.getX(i)
                    val y = e.getY(i)
                    when (active) {
                        is ActivePointer.Stick -> {
                            updateStick(active, x, y)
                            dirty = true
                        }
                        is ActivePointer.Dpad -> {
                            updateDpad(c.dpad, active, x, y)
                            dirty = true
                        }
                        else -> {}
                    }
                }
                if (dirty) invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pid = e.getPointerId(idx)
                val x = e.getX(idx)
                val y = e.getY(idx)
                val active = pointers.remove(pid)
                if (active != null) {
                    releasePointer(active)
                    if (active is ActivePointer.RectBtn && active.ctrl.kind == ControlKind.EXIT && active.ctrl.rect.contains(x, y, dp(8f))) {
                        onExit()
                        return true
                    }
                    invalidate()
                }
            }
            MotionEvent.ACTION_CANCEL -> releaseAllInputs()
        }
        return true
    }

    private fun hitTest(c: Controls, x: Float, y: Float): ActivePointer? {
        for (btn in c.rectButtons) {
            if (btn.rect.contains(x, y, dp(6f))) return ActivePointer.RectBtn(btn)
        }
        for (btn in c.faceButtons) {
            if (btn.contains(x, y, dp(8f))) return ActivePointer.FaceBtn(btn)
        }
        if (c.leftStick.contains(x, y, dp(14f))) return ActivePointer.Stick(c.leftStick, 0f, 0f, 0, 0)
        if (c.rightStick.contains(x, y, dp(14f))) return ActivePointer.Stick(c.rightStick, 0f, 0f, 0, 0)
        if (c.dpad.contains(x, y, dp(14f))) return ActivePointer.Dpad(0, 0)
        return null
    }

    private fun updateStick(st: ActivePointer.Stick, x: Float, y: Float) {
        var dx = x - st.spec.cx
        var dy = y - st.spec.cy
        val d = hypot(dx, dy)
        if (d > st.spec.r && d > 0f) {
            dx = dx / d * st.spec.r
            dy = dy / d * st.spec.r
        }
        st.dx = dx
        st.dy = dy
        val (ax, ay) = GamepadLayout.stickAxes(dx, dy, st.spec.r)
        if (ax != st.ax || ay != st.ay) {
            st.ax = ax
            st.ay = ay
            ShellClient.gamepad(Gamepad.STICK, st.spec.index, ax, ay)
        }
    }

    private fun updateDpad(spec: DpadSpec, dp: ActivePointer.Dpad, x: Float, y: Float) {
        val (hx, hy) = GamepadLayout.dpadHat(x - spec.cx, y - spec.cy, spec.r)
        if (hx != dp.hatX || hy != dp.hatY) {
            dp.hatX = hx
            dp.hatY = hy
            ShellClient.gamepad(Gamepad.HAT, hx, hy)
        }
    }

    private fun releasePointer(p: ActivePointer) {
        when (p) {
            is ActivePointer.Stick -> ShellClient.gamepad(Gamepad.STICK, p.spec.index, 0, 0)
            is ActivePointer.Dpad -> ShellClient.gamepad(Gamepad.HAT, 0, 0)
            is ActivePointer.FaceBtn -> ShellClient.gamepad(Gamepad.KEY, p.ctrl.code, 0)
            is ActivePointer.RectBtn -> when (p.ctrl.kind) {
                ControlKind.BUTTON -> ShellClient.gamepad(Gamepad.KEY, p.ctrl.code, 0)
                ControlKind.TRIGGER -> ShellClient.gamepad(Gamepad.TRIGGER, p.ctrl.triggerIndex, 0)
                ControlKind.EXIT -> {}
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        bgPaint.color = C.bg.toArgb()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val c = controls ?: return
        val pressedIds = HashSet<String>()
        var activeLeft: ActivePointer.Stick? = null
        var activeRight: ActivePointer.Stick? = null
        var activeDpad: ActivePointer.Dpad? = null

        for (p in pointers.values) {
            when (p) {
                is ActivePointer.RectBtn -> pressedIds += p.ctrl.id
                is ActivePointer.FaceBtn -> pressedIds += p.ctrl.id
                is ActivePointer.Stick -> if (p.spec.index == 0) activeLeft = p else activeRight = p
                is ActivePointer.Dpad -> activeDpad = p
            }
        }

        // Rectangular buttons: L2, L1, R1, R2, View, Home, Menu, Exit, L3, R3
        for (btn in c.rectButtons) {
            val pressed = btn.id in pressedIds
            val isExit = btn.kind == ControlKind.EXIT
            fillPaint.color = when {
                pressed -> C.accent.toArgb()
                btn.kind == ControlKind.TRIGGER -> C.code.toArgb()
                else -> C.surface.toArgb()
            }
            strokePaint.color = if (pressed) C.accent.toArgb() else C.stroke.toArgb()
            strokePaint.strokeWidth = dp(if (pressed) 2f else 1f)
            tmpRect.set(btn.rect.left, btn.rect.top, btn.rect.right, btn.rect.bottom)
            canvas.drawRect(tmpRect, fillPaint)
            canvas.drawRect(tmpRect, strokePaint)

            labelPaint.color = when {
                pressed -> C.onAccent.toArgb()
                isExit -> C.dim.toArgb()
                else -> C.text.toArgb()
            }
            labelPaint.textSize = min(btn.rect.h * 0.42f, dp(14f))
            val fm = labelPaint.fontMetrics
            canvas.drawText(btn.label, tmpRect.centerX(), tmpRect.centerY() - (fm.ascent + fm.descent) * 0.5f, labelPaint)
        }

        // Analog thumbsticks
        drawStick(canvas, c.leftStick, activeLeft)
        drawStick(canvas, c.rightStick, activeRight)

        // 8-way D-Pad
        drawDpad(canvas, c.dpad, activeDpad)

        // A / B / X / Y diamond
        for (btn in c.faceButtons) {
            val pressed = btn.id in pressedIds
            fillPaint.color = if (pressed) C.accent.toArgb() else C.surface.toArgb()
            strokePaint.color = if (pressed) C.accent.toArgb() else C.stroke.toArgb()
            strokePaint.strokeWidth = dp(if (pressed) 2f else 1.25f)
            canvas.drawCircle(btn.cx, btn.cy, btn.r, fillPaint)
            canvas.drawCircle(btn.cx, btn.cy, btn.r, strokePaint)

            labelPaint.color = if (pressed) C.onAccent.toArgb() else C.text.toArgb()
            labelPaint.textSize = (btn.r * 0.72f).coerceIn(dp(12f), dp(20f))
            val fm = labelPaint.fontMetrics
            canvas.drawText(btn.label, btn.cx, btn.cy - (fm.ascent + fm.descent) * 0.5f, labelPaint)
        }

        pausedByController?.let { drawPausedOverlay(canvas, it) }
    }

    private fun drawStick(canvas: Canvas, spec: StickSpec, active: ActivePointer.Stick?) {
        fillPaint.color = C.surface.toArgb()
        strokePaint.color = if (active != null) C.accent.toArgb() else C.stroke.toArgb()
        strokePaint.strokeWidth = dp(if (active != null) 2f else 1.25f)
        canvas.drawCircle(spec.cx, spec.cy, spec.r, fillPaint)
        canvas.drawCircle(spec.cx, spec.cy, spec.r, strokePaint)

        // Crosshair ticks inside the gate
        strokePaint.color = C.stroke.toArgb()
        strokePaint.strokeWidth = dp(1f)
        canvas.drawLine(spec.cx - spec.r * 0.25f, spec.cy, spec.cx + spec.r * 0.25f, spec.cy, strokePaint)
        canvas.drawLine(spec.cx, spec.cy - spec.r * 0.25f, spec.cx, spec.cy + spec.r * 0.25f, strokePaint)

        val kx = spec.cx + (active?.dx ?: 0f)
        val ky = spec.cy + (active?.dy ?: 0f)
        val knobR = spec.r * 0.44f
        fillPaint.color = if (active != null) C.accent.toArgb() else C.code.toArgb()
        strokePaint.color = if (active != null) C.accent.toArgb() else C.dim.toArgb()
        strokePaint.strokeWidth = dp(1.5f)
        canvas.drawCircle(kx, ky, knobR, fillPaint)
        canvas.drawCircle(kx, ky, knobR, strokePaint)

        labelPaint.color = if (active != null) C.onAccent.toArgb() else C.dim.toArgb()
        labelPaint.textSize = (knobR * 0.55f).coerceIn(dp(11f), dp(16f))
        val fm = labelPaint.fontMetrics
        canvas.drawText(spec.label, kx, ky - (fm.ascent + fm.descent) * 0.5f, labelPaint)
    }

    private fun drawDpad(canvas: Canvas, spec: DpadSpec, active: ActivePointer.Dpad?) {
        fillPaint.color = C.surface.toArgb()
        strokePaint.color = if (active != null && (active.hatX != 0 || active.hatY != 0)) C.accent.toArgb() else C.stroke.toArgb()
        strokePaint.strokeWidth = dp(1.25f)
        canvas.drawCircle(spec.cx, spec.cy, spec.r, fillPaint)
        canvas.drawCircle(spec.cx, spec.cy, spec.r, strokePaint)

        val arm = spec.r * 0.34f
        val hx = active?.hatX ?: 0
        val hy = active?.hatY ?: 0
        val dirs = listOf(
            Triple(0, -1, "▲"),
            Triple(0, 1, "▼"),
            Triple(-1, 0, "◀"),
            Triple(1, 0, "▶"),
        )
        for ((dx, dy, glyph) in dirs) {
            val activeDir = (dx != 0 && dx == hx) || (dy != 0 && dy == hy)
            val rx = spec.cx + dx * spec.r * 0.52f
            val ry = spec.cy + dy * spec.r * 0.52f
            tmpRect.set(rx - arm, ry - arm, rx + arm, ry + arm)
            fillPaint.color = if (activeDir) C.accent.toArgb() else C.code.toArgb()
            strokePaint.color = if (activeDir) C.accent.toArgb() else C.stroke.toArgb()
            strokePaint.strokeWidth = dp(1f)
            canvas.drawRect(tmpRect, fillPaint)
            canvas.drawRect(tmpRect, strokePaint)

            labelPaint.color = if (activeDir) C.onAccent.toArgb() else C.text.toArgb()
            labelPaint.textSize = (arm * 0.85f).coerceIn(dp(11f), dp(16f))
            val fm = labelPaint.fontMetrics
            canvas.drawText(glyph, rx, ry - (fm.ascent + fm.descent) * 0.5f, labelPaint)
        }
    }

    private fun drawPausedOverlay(canvas: Canvas, name: String) {
        fillPaint.color = 0xD8000000.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)

        val cardW = min(width * 0.68f, dp(420f))
        val cardH = dp(170f)
        val cx = width * 0.5f
        val cy = height * 0.5f
        tmpRect.set(cx - cardW * 0.5f, cy - cardH * 0.5f, cx + cardW * 0.5f, cy + cardH * 0.5f)
        fillPaint.color = C.surface.toArgb()
        strokePaint.color = C.accent.toArgb()
        strokePaint.strokeWidth = dp(2f)
        canvas.drawRect(tmpRect, fillPaint)
        canvas.drawRect(tmpRect, strokePaint)

        labelPaint.color = C.text.toArgb()
        labelPaint.textSize = dp(15f)
        canvas.drawText("Controller connected: $name", cx, tmpRect.top + dp(38f), labelPaint)

        bodyPaint.color = C.dim.toArgb()
        bodyPaint.textSize = dp(12f)
        canvas.drawText("Virtual gamepad paused so yours stays Player 1.", cx, tmpRect.top + dp(68f), bodyPaint)

        val btnH = dp(42f)
        val btnY = tmpRect.bottom - dp(20f) - btnH
        val exitW = dp(110f)
        val p2W = dp(180f)
        val gap = dp(14f)
        val startX = cx - (exitW + gap + p2W) * 0.5f
        overlayExitBox = RectBox(startX, btnY, startX + exitW, btnY + btnH)
        overlayP2Box = RectBox(startX + exitW + gap, btnY, startX + exitW + gap + p2W, btnY + btnH)

        drawOverlayButton(canvas, overlayExitBox, "Exit", accent = true, pressed = overlayPressedId == "EXIT")
        drawOverlayButton(canvas, overlayP2Box, "Use as Player 2", accent = false, pressed = overlayPressedId == "P2")
    }

    private fun drawOverlayButton(canvas: Canvas, box: RectBox, label: String, accent: Boolean, pressed: Boolean) {
        val inverted = accent && pressed
        fillPaint.color = when {
            inverted -> C.surface.toArgb()
            accent || pressed -> C.accent.toArgb()
            else -> C.code.toArgb()
        }
        strokePaint.color = if (accent || pressed) C.accent.toArgb() else C.stroke.toArgb()
        strokePaint.strokeWidth = dp(if (inverted) 2f else 1f)
        tmpRect.set(box.left, box.top, box.right, box.bottom)
        canvas.drawRect(tmpRect, fillPaint)
        canvas.drawRect(tmpRect, strokePaint)

        labelPaint.color = when {
            inverted -> C.accent.toArgb()
            accent || pressed -> C.onAccent.toArgb()
            else -> C.text.toArgb()
        }
        labelPaint.textSize = dp(13f)
        val fm = labelPaint.fontMetrics
        canvas.drawText(label, tmpRect.centerX(), tmpRect.centerY() - (fm.ascent + fm.descent) * 0.5f, labelPaint)
    }
}
