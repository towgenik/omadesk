package dev.omadesk.touchpad

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin Xbox-style virtual gamepad geometry, analog stick / D-pad math, and hardware-conflict
 * predicate, kept free of Android View state so everything is unit-tested on the JVM.
 */
object GamepadLayout {
    // Linux evdev keycodes matching Android's /system/usr/keylayout/Generic.kl
    const val BTN_A = 304
    const val BTN_B = 305
    const val BTN_X = 307
    const val BTN_Y = 308
    const val BTN_L1 = 310
    const val BTN_R1 = 311
    const val BTN_L2 = 312
    const val BTN_R2 = 313
    const val BTN_SELECT = 314
    const val BTN_START = 315
    const val BTN_MODE = 316
    const val BTN_THUMBL = 317
    const val BTN_THUMBR = 318

    // Android InputDevice.SOURCE_GAMEPAD (0x401) and SOURCE_JOYSTICK (0x1000010) non-class bits
    private const val SOURCE_GAMEPAD_BITS = 0x00000400
    private const val SOURCE_JOYSTICK_BITS = 0x01000000

    enum class ControlKind { BUTTON, TRIGGER, EXIT }

    data class RectBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val cx get() = (left + right) * 0.5f
        val cy get() = (top + bottom) * 0.5f
        val w get() = right - left
        val h get() = bottom - top
        fun contains(x: Float, y: Float, pad: Float = 0f): Boolean =
            x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad
    }

    data class CircleControl(val id: String, val label: String, val code: Int, val cx: Float, val cy: Float, val r: Float) {
        fun contains(x: Float, y: Float, extraR: Float = 0f): Boolean = hypot(x - cx, y - cy) <= r + extraR
    }

    data class RectControl(
        val id: String,
        val label: String,
        val code: Int,
        val rect: RectBox,
        val kind: ControlKind = ControlKind.BUTTON,
        val triggerIndex: Int = -1,
    )

    data class StickSpec(val id: String, val label: String, val index: Int, val cx: Float, val cy: Float, val r: Float) {
        fun contains(x: Float, y: Float, extraR: Float = 0f): Boolean = hypot(x - cx, y - cy) <= r + extraR
    }

    data class DpadSpec(val cx: Float, val cy: Float, val r: Float) {
        fun contains(x: Float, y: Float, extraR: Float = 0f): Boolean = hypot(x - cx, y - cy) <= r + extraR
    }

    data class Controls(
        val leftStick: StickSpec,
        val rightStick: StickSpec,
        val dpad: DpadSpec,
        val faceButtons: List<CircleControl>,
        val rectButtons: List<RectControl>,
    )

    /**
     * Returns true when an attached [InputDevice] represents a real external physical controller
     * (Bluetooth or USB) rather than internal kernel virtual devices (such as `uinput-xiaomi`) or
     * Omadesk's own `uinput` devices.
     */
    fun isHardwareGamepad(
        isVirtual: Boolean,
        isExternal: Boolean,
        controllerNumber: Int,
        name: String,
        sources: Int,
    ): Boolean {
        if (isVirtual || !isExternal || controllerNumber <= 0) return false
        if (name.contains("Omadesk", ignoreCase = true)) return false
        if (name.startsWith("uinput-", ignoreCase = true)) return false
        return (sources and (SOURCE_GAMEPAD_BITS or SOURCE_JOYSTICK_BITS)) != 0
    }

    /**
     * Converts touch displacement ([dx], [dy]) inside a thumbstick of [radius] into signed 16-bit
     * evdev axis values `(-32768..32767)` with a circular radial deadzone and smooth rescaling.
     */
    fun stickAxes(dx: Float, dy: Float, radius: Float, deadzone: Float = 0.08f): Pair<Int, Int> {
        if (radius <= 0f) return 0 to 0
        val dist = hypot(dx, dy)
        val norm = dist / radius
        if (norm <= deadzone) return 0 to 0
        val clamped = norm.coerceAtMost(1f)
        val rescaled = ((clamped - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val ux = dx / dist
        val uy = dy / dist
        val ax = (ux * rescaled * 32767f).roundToInt().coerceIn(-32767, 32767)
        val ay = (uy * rescaled * 32767f).roundToInt().coerceIn(-32767, 32767)
        return ax to ay
    }

    /**
     * Maps touch displacement ([dx], [dy]) on the D-pad of [radius] to an 8-way `(-1..1, -1..1)` hat vector.
     */
    fun dpadHat(dx: Float, dy: Float, radius: Float, deadzone: Float = 0.22f): Pair<Int, Int> {
        if (radius <= 0f) return 0 to 0
        if (hypot(dx, dy) < radius * deadzone) return 0 to 0
        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        val octant = ((deg + 360.0 + 22.5) % 360.0 / 45.0).toInt()
        return when (octant) {
            0 -> 1 to 0
            1 -> 1 to 1
            2 -> 0 to 1
            3 -> -1 to 1
            4 -> -1 to 0
            5 -> -1 to -1
            6 -> 0 to -1
            else -> 1 to -1
        }
    }

    /** Computes the responsive full-screen landscape gamepad layout inside the safe area for [width] × [height] pixels. */
    fun computeControls(
        width: Float,
        height: Float,
        safeLeft: Float = 0f,
        safeTop: Float = 0f,
        safeRight: Float = 0f,
        safeBottom: Float = 0f,
    ): Controls {
        val left = safeLeft.coerceAtLeast(0f)
        val top = safeTop.coerceAtLeast(0f)
        val w = (width - left - safeRight.coerceAtLeast(0f)).coerceAtLeast(1f)
        val h = (height - top - safeBottom.coerceAtLeast(0f)).coerceAtLeast(1f)
        val pad = min(w, h) * 0.032f
        val topH = min(h * 0.16f, w * 0.082f)
        val shoulderW = min(w * 0.115f, topH * 2.15f)
        val shoulderGap = pad * 0.55f
        val shoulderTop = top + pad * 0.9f

        val bodyTop = shoulderTop + topH + pad * 1.1f
        val bodyBottom = top + h - pad
        val bodyH = (bodyBottom - bodyTop).coerceAtLeast(1f)

        val unitR = min(w * 0.088f, bodyH * 0.235f)
        val leftStick = StickSpec("LS", "L", 0, left + w * 0.135f, bodyTop + bodyH * 0.31f, unitR)
        val dpad = DpadSpec(left + w * 0.295f, bodyTop + bodyH * 0.72f, unitR * 0.92f)

        val faceCx = left + w * 0.865f
        val faceCy = bodyTop + bodyH * 0.31f
        val btnR = unitR * 0.34f
        val offset = unitR * 0.68f
        val faceButtons = listOf(
            CircleControl("Y", "Y", BTN_Y, faceCx, faceCy - offset, btnR),
            CircleControl("X", "X", BTN_X, faceCx - offset, faceCy, btnR),
            CircleControl("B", "B", BTN_B, faceCx + offset, faceCy, btnR),
            CircleControl("A", "A", BTN_A, faceCx, faceCy + offset, btnR),
        )
        val rightStick = StickSpec("RS", "R", 1, left + w * 0.705f, bodyTop + bodyH * 0.72f, unitR)

        // Top-center utility cluster: View, Home, Menu, and Exit pill (inset below top edge gesture strip)
        val centerTop = top + pad * 1.2f
        val centerH = (topH - pad * 0.45f).coerceAtLeast(24f)
        val utilW = min(w * 0.064f, centerH * 1.45f)
        val utilGap = pad * 0.45f
        val totalCenterW = utilW * 4f + utilGap * 3f
        val centerStart = left + (w - totalCenterW) * 0.5f

        // L3 / R3 tucked cleanly in the outer lower corners under LS / Face diamond
        val thumbW = min(w * 0.072f, unitR * 0.85f)
        val thumbH = min(bodyH * 0.14f, unitR * 0.52f)
        val thumbY = bodyBottom - thumbH - pad * 0.25f

        val rectButtons = listOf(
            RectControl("L2", "L2", BTN_L2, RectBox(left + pad, shoulderTop, left + pad + shoulderW, shoulderTop + topH), ControlKind.TRIGGER, 0),
            RectControl("L1", "L1", BTN_L1, RectBox(left + pad + shoulderW + shoulderGap, shoulderTop, left + pad + shoulderW * 2f + shoulderGap, shoulderTop + topH)),
            RectControl("R1", "R1", BTN_R1, RectBox(left + w - pad - shoulderW * 2f - shoulderGap, shoulderTop, left + w - pad - shoulderW - shoulderGap, shoulderTop + topH)),
            RectControl("R2", "R2", BTN_R2, RectBox(left + w - pad - shoulderW, shoulderTop, left + w - pad, shoulderTop + topH), ControlKind.TRIGGER, 1),
            RectControl("SELECT", "⧉", BTN_SELECT, RectBox(centerStart, centerTop, centerStart + utilW, centerTop + centerH)),
            RectControl("MODE", "◈", BTN_MODE, RectBox(centerStart + (utilW + utilGap), centerTop, centerStart + utilW * 2f + utilGap, centerTop + centerH)),
            RectControl("START", "☰", BTN_START, RectBox(centerStart + (utilW + utilGap) * 2f, centerTop, centerStart + utilW * 3f + utilGap * 2f, centerTop + centerH)),
            RectControl("EXIT", "✕", 0, RectBox(centerStart + (utilW + utilGap) * 3f, centerTop, centerStart + totalCenterW, centerTop + centerH), ControlKind.EXIT),
            RectControl("L3", "L3", BTN_THUMBL, RectBox(left + pad, thumbY, left + pad + thumbW, thumbY + thumbH)),
            RectControl("R3", "R3", BTN_THUMBR, RectBox(left + w - pad - thumbW, thumbY, left + w - pad, thumbY + thumbH)),
        )
        return Controls(leftStick, rightStick, dpad, faceButtons, rectButtons)
    }

    /** True when two axis-aligned boxes overlap (used by layout tests). */
    fun overlaps(a: RectBox, b: RectBox): Boolean =
        abs(a.cx - b.cx) < (a.w + b.w) * 0.5f && abs(a.cy - b.cy) < (a.h + b.h) * 0.5f
}
