package dev.omadesk.touchpad

import dev.omadesk.shell.GamepadHid
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

enum class GamepadPreset(val shortLabel: String, val displayName: String) {
    XBOX("XBX", "Modern (Xbox)"),
    RETRO("PS", "Retro (D-Pad Top)"),
    DUAL_STICK("FPS", "Dual-Stick"),
}

enum class TriggerMode(val label: String) {
    QUICK_FULL("Quick"),
    SLIDE_ANALOG("Slide"),
}

enum class DpadBias(val label: String) {
    EIGHT_WAY("8-Way"),
    CARDINAL("4-Bias"),
}

enum class StickCurve(val gamma: Float, val label: String) {
    LINEAR(1.0f, "Lin"),
    BALANCED(1.4f, "Bal"),
    PRECISION(1.8f, "Fine"),
}

data class Rect2(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w: Float get() = r - l
    val h: Float get() = b - t
    val cx: Float get() = (l + r) * 0.5f
    val cy: Float get() = (t + b) * 0.5f

    fun contains(x: Float, y: Float, pad: Float = 0f): Boolean =
        x >= l - pad && x <= r + pad && y >= t - pad && y <= b + pad

    fun overlaps(other: Rect2): Boolean =
        l < other.r && r > other.l && t < other.b && b > other.t
}

data class Circle2(val cx: Float, val cy: Float, val r: Float) {
    fun distSq(x: Float, y: Float): Float {
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy
    }

    fun contains(x: Float, y: Float, extraR: Float = 0f): Boolean {
        val tr = r + extraR
        return distSq(x, y) <= tr * tr
    }

    fun overlaps(other: Circle2): Boolean {
        val dx = cx - other.cx
        val dy = cy - other.cy
        val rs = r + other.r
        return dx * dx + dy * dy < rs * rs
    }

    fun overlaps(rect: Rect2): Boolean {
        val nx = cx.coerceIn(rect.l, rect.r)
        val ny = cy.coerceIn(rect.t, rect.b)
        val dx = cx - nx
        val dy = cy - ny
        return dx * dx + dy * dy < r * r
    }
}

const val DPAD_DEADZONE_ENTER_FRAC = 0.22f
const val DPAD_DEADZONE_EXIT_FRAC = 0.16f
const val DPAD_ARM_HALF_FRAC = 0.30f
const val DPAD_ARM_LEN_FRAC = 0.92f
const val DPAD_HUB_R_FRAC = 0.22f
const val DPAD_ARROW_HALF_FRAC = 0.16f
const val DPAD_ARROW_BASE_FRAC = 0.48f
const val DPAD_ARROW_TIP_FRAC = 0.80f

data class DpadArrow(
    val tipX: Float,
    val tipY: Float,
    val baseAX: Float,
    val baseAY: Float,
    val baseBX: Float,
    val baseBY: Float,
)

data class DpadGeometry(
    val cx: Float,
    val cy: Float,
    val r: Float,
    val armHalf: Float,
    val armLen: Float,
    val hubR: Float,
    val arrowHalf: Float,
    val arrowBase: Float,
    val arrowTip: Float,
    val up: Rect2,
    val down: Rect2,
    val left: Rect2,
    val right: Rect2,
    val hub: Rect2,
) {
    val hubCircle: Circle2 get() = Circle2(cx, cy, hubR)
    val armRects: List<Rect2> get() = listOf(up, right, down, left)

    val upCenterX: Float get() = up.cx
    val upCenterY: Float get() = up.cy
    val downCenterX: Float get() = down.cx
    val downCenterY: Float get() = down.cy
    val leftCenterX: Float get() = left.cx
    val leftCenterY: Float get() = left.cy
    val rightCenterX: Float get() = right.cx
    val rightCenterY: Float get() = right.cy

    val upArrow: DpadArrow = DpadArrow(
        tipX = cx, tipY = cy - arrowTip,
        baseAX = cx - arrowHalf, baseAY = cy - arrowBase,
        baseBX = cx + arrowHalf, baseBY = cy - arrowBase,
    )
    val downArrow: DpadArrow = DpadArrow(
        tipX = cx, tipY = cy + arrowTip,
        baseAX = cx - arrowHalf, baseAY = cy + arrowBase,
        baseBX = cx + arrowHalf, baseBY = cy + arrowBase,
    )
    val leftArrow: DpadArrow = DpadArrow(
        tipX = cx - arrowTip, tipY = cy,
        baseAX = cx - arrowBase, baseAY = cy - arrowHalf,
        baseBX = cx - arrowBase, baseBY = cy + arrowHalf,
    )
    val rightArrow: DpadArrow = DpadArrow(
        tipX = cx + arrowTip, tipY = cy,
        baseAX = cx + arrowBase, baseAY = cy - arrowHalf,
        baseBX = cx + arrowBase, baseBY = cy + arrowHalf,
    )

    /** Diagonal pip offsets relative to (cx, cy) for NE/SE/SW/NW highlights. */
    val diagPipOffset: Float get() = armHalf + 0.06f * r
    val diagPipCenters: List<Pair<Float, Float>> = listOf(
        (cx + diagPipOffset) to (cy - diagPipOffset),
        (cx + diagPipOffset) to (cy + diagPipOffset),
        (cx - diagPipOffset) to (cy + diagPipOffset),
        (cx - diagPipOffset) to (cy - diagPipOffset),
    )

    /** 12-point symmetric plus contour as x,y pairs: 12 vertices = 24 floats. */
    val plusPoints: FloatArray = floatArrayOf(
        cx - armHalf, cy - armLen,
        cx + armHalf, cy - armLen,
        cx + armHalf, cy - armHalf,
        cx + armLen, cy - armHalf,
        cx + armLen, cy + armHalf,
        cx + armHalf, cy + armHalf,
        cx + armHalf, cy + armLen,
        cx - armHalf, cy + armLen,
        cx - armHalf, cy + armHalf,
        cx - armLen, cy + armHalf,
        cx - armLen, cy - armHalf,
        cx - armHalf, cy - armHalf,
    )

    fun hitTest(x: Float, y: Float, pad: Float = 0f): Boolean =
        crossContains(cx, cy, r, x, y, pad)
}

fun dpadGeometry(dpad: Circle2): DpadGeometry {
    val r = if (dpad.r.isFinite() && dpad.r > 0f) dpad.r else 0f
    val cx = if (dpad.cx.isFinite()) dpad.cx else 0f
    val cy = if (dpad.cy.isFinite()) dpad.cy else 0f
    val a = r * DPAD_ARM_HALF_FRAC
    val e = r * DPAD_ARM_LEN_FRAC
    val up = Rect2(cx - a, cy - e, cx + a, cy - a)
    val right = Rect2(cx + a, cy - a, cx + e, cy + a)
    val down = Rect2(cx - a, cy + a, cx + a, cy + e)
    val left = Rect2(cx - e, cy - a, cx - a, cy + a)
    val hub = Rect2(cx - a, cy - a, cx + a, cy + a)
    return DpadGeometry(
        cx = cx,
        cy = cy,
        r = r,
        armHalf = a,
        armLen = e,
        hubR = r * DPAD_HUB_R_FRAC,
        arrowHalf = r * DPAD_ARROW_HALF_FRAC,
        arrowBase = r * DPAD_ARROW_BASE_FRAC,
        arrowTip = r * DPAD_ARROW_TIP_FRAC,
        up = up,
        down = down,
        left = left,
        right = right,
        hub = hub,
    )
}

/** Union of the horizontal and vertical D-pad strips, grown by [pad]. */
fun crossContains(
    cx: Float,
    cy: Float,
    r: Float,
    x: Float,
    y: Float,
    pad: Float = 0f,
): Boolean {
    if (!cx.isFinite() || !cy.isFinite() || !r.isFinite() || r <= 0f) return false
    if (!x.isFinite() || !y.isFinite()) return false
    val p = if (pad.isFinite()) pad.coerceAtLeast(0f) else 0f
    val a = r * DPAD_ARM_HALF_FRAC
    val e = r * DPAD_ARM_LEN_FRAC
    val horizontal = Rect2(cx - e, cy - a, cx + e, cy + a)
    if (horizontal.contains(x, y, p)) return true
    val vertical = Rect2(cx - a, cy - e, cx + a, cy + e)
    return vertical.contains(x, y, p)
}

const val STICK_CAP_RADIUS_FRAC = 0.39f

data class StickKnob(
    val originX: Float,
    val originY: Float,
    val knobX: Float,
    val knobY: Float,
    val capRadius: Float,
    val travelRadius: Float,
)

/**
 * Ray-circle clamp for the analog cap center. The origin is leashed inside the allowed
 * cap-center circle (well.r - capRadius), then the knob is placed along origin -> finger
 * up to the first intersection with that circle. The tether direction is preserved exactly
 * and the rendered cap never leaves the well, even for floating origins.
 */
fun stickCapCenter(
    well: Circle2,
    ox: Float,
    oy: Float,
    kx: Float,
    ky: Float,
    capR: Float,
    out: FloatArray,
) {
    require(out.size >= 2) { "out must hold at least 2 floats" }
    val cx = if (well.cx.isFinite()) well.cx else 0f
    val cy = if (well.cy.isFinite()) well.cy else 0f
    val r = if (well.r.isFinite() && well.r > 0f) well.r else 0f
    val capRadius = (if (capR.isFinite()) capR else r * STICK_CAP_RADIUS_FRAC).coerceIn(0f, r)
    val travel = (r - capRadius).coerceAtLeast(0f)

    var oxv = if (ox.isFinite()) ox else cx
    var oyv = if (oy.isFinite()) oy else cy
    val odx = oxv - cx
    val ody = oyv - cy
    val od = hypot(odx, ody)
    if (od > travel && od > 0f) {
        val scale = travel / od
        oxv = cx + odx * scale
        oyv = cy + ody * scale
    }

    val kxv = if (kx.isFinite()) kx else oxv
    val kyv = if (ky.isFinite()) ky else oyv
    val dx = kxv - oxv
    val dy = kyv - oyv
    val len = hypot(dx, dy)
    if (!len.isFinite() || len <= 0.00001f || travel <= 0f) {
        out[0] = oxv
        out[1] = oyv
        return
    }

    val ux = dx / len
    val uy = dy / len
    val ex = oxv - cx
    val ey = oyv - cy
    val b = ex * ux + ey * uy
    val c = ex * ex + ey * ey - travel * travel
    val disc = (b * b - c).coerceAtLeast(0f)
    val tMax = (-b + kotlin.math.sqrt(disc)).coerceAtLeast(0f)
    val t = minOf(len, tMax).coerceAtLeast(0f)
    var rx = oxv + ux * t
    var ry = oyv + uy * t

    // Final numeric guard: keep the cap center inside travel circle.
    val rdx = rx - cx
    val rdy = ry - cy
    val rd = hypot(rdx, rdy)
    if (rd > travel && rd > 0f) {
        val scale = travel / rd
        rx = cx + rdx * scale
        ry = cy + rdy * scale
    }
    out[0] = if (rx.isFinite()) rx else cx
    out[1] = if (ry.isFinite()) ry else cy
}

fun stickCapCenter(
    well: Circle2,
    ox: Float,
    oy: Float,
    kx: Float,
    ky: Float,
    capR: Float = well.r * STICK_CAP_RADIUS_FRAC,
): Pair<Float, Float> {
    val out = FloatArray(2)
    stickCapCenter(well, ox, oy, kx, ky, capR, out)
    return out[0] to out[1]
}

fun stickKnob(
    well: Circle2,
    originX: Float,
    originY: Float,
    vx: Float,
    vy: Float,
): StickKnob {
    val r = if (well.r.isFinite() && well.r > 0f) well.r else 0f
    val capR = r * STICK_CAP_RADIUS_FRAC
    val travel = (r - capR).coerceAtLeast(0f)
    val leash = FloatArray(2)
    // Clamp a floating origin onto the allowed cap-center circle defensively.
    stickCapCenter(well, originX, originY, originX, originY, capR, leash)
    val ox = leash[0]
    val oy = leash[1]

    var svx = if (vx.isFinite()) vx else 0f
    var svy = if (vy.isFinite()) vy else 0f
    val mag = hypot(svx, svy)
    if (!mag.isFinite() || mag <= 0.00001f || travel <= 0f) {
        return StickKnob(ox, oy, ox, oy, capR, travel)
    }
    if (mag > 1f) {
        svx /= mag
        svy /= mag
    }
    val fx = ox + svx * travel
    val fy = oy + svy * travel
    val cap = FloatArray(2)
    stickCapCenter(well, ox, oy, fx, fy, capR, cap)
    return StickKnob(
        originX = ox,
        originY = oy,
        knobX = cap[0],
        knobY = cap[1],
        capRadius = capR,
        travelRadius = travel,
    )
}

const val TRIGGER_ACTIVE_EPS = 0.01f
const val TRIGGER_TICK_25 = 0.25f
const val TRIGGER_TICK_75 = 0.75f
const val TRIGGER_LABEL_ON_ACCENT = 0.5f

private fun triggerClamped(value: Float): Float =
    if (value.isNaN()) 0f else value.coerceIn(0f, 1f)

/** Top-down fill rect for an analog trigger gauge; null below the active threshold. */
fun triggerFillRect(rect: Rect2, value: Float): Rect2? {
    val v = triggerClamped(value)
    if (v <= TRIGGER_ACTIVE_EPS) return null
    return Rect2(rect.l, rect.t, rect.r, rect.t + rect.h * v)
}

/** Y coordinate of the top edge of a top-down trigger fill. */
fun triggerFillBottom(rect: Rect2, value: Float): Float =
    rect.t + rect.h * triggerClamped(value)

fun triggerTick25Lit(value: Float): Boolean = !value.isNaN() && value >= TRIGGER_TICK_25

fun triggerTick75Lit(value: Float): Boolean = !value.isNaN() && value >= TRIGGER_TICK_75

fun triggerLabelOnAccent(value: Float): Boolean = !value.isNaN() && value >= TRIGGER_LABEL_ON_ACCENT

data class FaceButtonSpec(
    val label: String,
    val bit: Int,
    val cx: Float,
    val cy: Float,
)

/** Rectangular Steam Deck-style trackpad width as a multiple of layout scale [GamepadLayout.s]. */
const val ANALOG_TRACKPAD_W_FRAC = 0.48f
/** Rectangular Steam Deck-style trackpad height as a multiple of layout scale [GamepadLayout.s]. */
const val ANALOG_TRACKPAD_H_FRAC = 0.39f

/** True when [analogTrackpad] (0 Off, 1 Left, 2 Right, 3 Both) replaces the left stick. */
fun analogTrackpadReplacesLeft(analogTrackpad: Int): Boolean =
    analogTrackpad == 1 || analogTrackpad == 3

/** True when [analogTrackpad] (0 Off, 1 Left, 2 Right, 3 Both) replaces the right stick. */
fun analogTrackpadReplacesRight(analogTrackpad: Int): Boolean =
    analogTrackpad == 2 || analogTrackpad == 3

/**
 * Touch roles shared by the gamepad touch engine and pure hit-testing. A role is held by at
 * most one pointer (trackpad zones and the face cluster allow two), so multiple pointers can
 * own independent controls at the same time.
 */
object GamepadRole {
    const val NONE = 0
    const val LS = 1
    const val RS = 2
    const val DPAD = 3
    const val FACE = 4
    const val L1 = 5
    const val R1 = 6
    const val L2 = 7
    const val R2 = 8
    const val L3 = 9
    const val R3 = 10
    const val SELECT = 11
    const val START = 12
    const val GUIDE = 13
    const val MINI_PAD = 14
    const val TOP_BACK = 16
    const val TOP_SETTINGS = 17
    const val LEFT_PAD = 20
    const val RIGHT_PAD = 21

    /** One past the highest role id; held-role count tables are sized with this. */
    const val COUNT = 22

    /** Maximum simultaneous pointers owned by one trackpad zone or the face cluster. */
    const val ZONE_MAX_POINTERS = 2

    /** Every role that owns a [GamepadTrackpad] gesture model. */
    val TRACKPAD = intArrayOf(MINI_PAD, LEFT_PAD, RIGHT_PAD)
}

data class GamepadLayout(
    val x0: Float,
    val y0: Float,
    val w: Float,
    val h: Float,
    val s: Float,
    val analogTrackpad: Int,
    val leftTrackpadRect: Rect2?,
    val rightTrackpadRect: Rect2?,
    val l2Rect: Rect2,
    val l1Rect: Rect2,
    val r1Rect: Rect2,
    val r2Rect: Rect2,
    val l3Rect: Rect2,
    val r3Rect: Rect2,
    val selectRect: Rect2,
    val guideRect: Rect2,
    val startRect: Rect2,
    val backBtn: Rect2,
    val settingsBtn: Rect2,
    val centerBay: Rect2?,
    val bayToggleRect: Rect2?,
    val leftStick: Circle2,
    val rightStick: Circle2,
    val dpad: Circle2,
    val faceCluster: Circle2,
    val faceBtnRadius: Float,
    val faceButtons: List<FaceButtonSpec>, // A, B, X, Y
    val stickTravelLeft: Float,
    val stickTravelRight: Float,
    val stickLeash: Float,
    val capturePad: Float,
    val palmCornerW: Float,
    val palmCornerH: Float,
) {
    companion object {
        fun compute(
            width: Float,
            height: Float,
            insetL: Float = 0f,
            insetT: Float = 0f,
            insetR: Float = 0f,
            insetB: Float = 0f,
            preset: GamepadPreset = GamepadPreset.XBOX,
            swapShoulders: Boolean = false,
            trackpadEnabled: Boolean = true,
            padButton: Boolean = true,
            analogTrackpad: Int = 0,
        ): GamepadLayout {
            val safeWidth = if (width.isFinite()) width else 0f
            val safeHeight = if (height.isFinite()) height else 0f
            val x0 = if (insetL.isFinite()) insetL else 0f
            val y0 = if (insetT.isFinite()) insetT else 0f
            val inR = if (insetR.isFinite()) insetR else 0f
            val inB = if (insetB.isFinite()) insetB else 0f
            val w = (safeWidth - x0 - inR).coerceAtLeast(1f)
            val h = (safeHeight - y0 - inB).coerceAtLeast(1f)
            val s = minOf(h, w / 1.95f)

            // Corner-safe shoulders with zero mask insets: outer top-left (0.055s, 0.04s) at the
            // reference 2608x1200 viewport (s=1200 -> 66,48) sits ~22 px inside the R=138 rounded
            // corner arc; the bay still starts 0.03s after the inner shoulder.
            val outerL = Rect2(x0 + 0.055f * s, y0 + 0.04f * s, x0 + 0.315f * s, y0 + 0.205f * s)
            val innerL = Rect2(x0 + 0.34f * s, y0 + 0.04f * s, x0 + 0.555f * s, y0 + 0.195f * s)
            val outerR = Rect2(x0 + w - 0.315f * s, y0 + 0.04f * s, x0 + w - 0.055f * s, y0 + 0.205f * s)
            val innerR = Rect2(x0 + w - 0.555f * s, y0 + 0.04f * s, x0 + w - 0.34f * s, y0 + 0.195f * s)

            val l2Rect = if (swapShoulders) innerL else outerL
            val l1Rect = if (swapShoulders) outerL else innerL
            val r2Rect = if (swapShoulders) innerR else outerR
            val r1Rect = if (swapShoulders) outerR else innerR

            val rPri = 0.215f * s
            val rSec = 0.215f * s
            val xPriL = x0 + 0.25f * s
            val xPriR = x0 + w - 0.25f * s
            val xSecL = x0 + 0.72f * s
            val xSecR = x0 + w - 0.72f * s
            val ySec = y0 + h - 0.035f * s - rSec
            // Primary wings sit at 0.56s (reference 2608x1200: y=672, 66 px above the old
            // 0.615s) so the big stick and ABXY cluster land in the natural thumb zone. The
            // ySec guard preserves the 0.085s edge gap to the secondary circles on short
            // viewports, where 0.50s would otherwise crowd or cross them.
            val yPri = maxOf(y0 + 0.50f * s, ySec - 0.30f * s)
            val leftPri = Circle2(xPriL, yPri, rPri)
            val leftSec = Circle2(xSecL, ySec, rSec)
            val rightPri = Circle2(xPriR, yPri, rPri)
            val rightSec = Circle2(xSecR, ySec, rSec)

            val leftStick: Circle2
            val dpad: Circle2
            val faceCluster: Circle2
            val rightStick: Circle2
            when (preset) {
                GamepadPreset.XBOX -> {
                    leftStick = leftPri
                    dpad = leftSec
                    faceCluster = rightPri
                    rightStick = rightSec
                }
                GamepadPreset.RETRO -> {
                    dpad = leftPri
                    leftStick = leftSec
                    faceCluster = rightPri
                    rightStick = rightSec
                }
                GamepadPreset.DUAL_STICK -> {
                    leftStick = leftPri
                    dpad = leftSec
                    rightStick = rightPri
                    faceCluster = rightSec
                }
            }

            // ABXY diamond tilted -8 deg counter-clockwise to match natural right-thumb pivot
            val orbit = 0.605f * faceCluster.r
            val faceBtnRadius = 0.355f * faceCluster.r
            val tilt = (-8.0 * PI / 180.0).toFloat()
            fun facePos(deg: Float): Pair<Float, Float> {
                val rad = (deg * PI / 180.0).toFloat() + tilt
                return (faceCluster.cx + cos(rad) * orbit) to (faceCluster.cy + sin(rad) * orbit)
            }
            val (ax, ay) = facePos(90f)
            val (bx, by) = facePos(0f)
            val (xx, xy) = facePos(180f)
            val (yx, yy) = facePos(-90f)
            val faceButtons = listOf(
                FaceButtonSpec("A", GamepadHid.BTN_A, ax, ay),
                FaceButtonSpec("B", GamepadHid.BTN_B, bx, by),
                FaceButtonSpec("X", GamepadHid.BTN_X, xx, xy),
                FaceButtonSpec("Y", GamepadHid.BTN_Y, yx, yy),
            )

            // Top-center middle trackpad bay between the inner shoulders.
            val bayL = x0 + 0.585f * s
            val bayR = x0 + w - 0.585f * s
            val bayT = y0 + 0.04f * s
            val bayB = y0 + 0.375f * s
            val centerBay = if ((trackpadEnabled || padButton) && bayR - bayL >= 0.24f * s && bayB - bayT >= 0.22f * s) {
                Rect2(bayL, bayT, bayR, bayB)
            } else null
            val bayToggleRect = if (padButton) centerBay?.let { b ->
                val tw = minOf(0.16f * s, b.w * 0.45f)
                val th = 0.068f * s
                Rect2(b.r - tw - 0.015f * s, b.t + 0.015f * s, b.r - 0.015f * s, b.t + 0.015f * s + th)
            } else null

            // Control row. With the center bay present: one seven-button row directly under
            // it (L3, Back/KB, Settings/SET, Select, Guide/Home, Start, R3) with equal gaps and
            // exact per-button widths. With the bay absent there is no surface to sit under,
            // so the five meta buttons reclaim the vacated top-center band and L3/R3 tuck in
            // above their primary wings instead of hugging a cramped empty center.
            val rowGap = 0.028f * s
            val l3Rect: Rect2
            val r3Rect: Rect2
            val backBtn: Rect2
            val settingsBtn: Rect2
            val selectRect: Rect2
            val guideRect: Rect2
            val startRect: Rect2
            if (centerBay == null) {
                // Five meta buttons centered in the old bay band (y 0.165s..0.265s, i.e.
                // center 0.215s) with the same widths/gaps as the small row buttons.
                val metaFracs = floatArrayOf(0.14f, 0.115f, 0.09f, 0.09f, 0.09f)
                val metaWidth = metaFracs.sum() * s + rowGap * (metaFracs.size - 1)
                val metaTop = y0 + 0.165f * s
                val metaBottom = metaTop + 0.10f * s
                var metaX = x0 + (w - metaWidth) * 0.5f
                val meta = Array(metaFracs.size) { i ->
                    val bw = metaFracs[i] * s
                    val r = Rect2(metaX, metaTop, metaX + bw, metaBottom)
                    metaX += bw + rowGap
                    r
                }
                backBtn = meta[0]
                settingsBtn = meta[1]
                selectRect = meta[2]
                guideRect = meta[3]
                startRect = meta[4]
                // L3/R3 sit in the open playfield between the meta row and the primary wells,
                // symmetric at 29% / 71% of the width (x 0.29w / 0.71w), centered at y 0.30s.
                // 0.10s square buttons: clear of the meta row/shoulders and far from the
                // primary circles horizontally, so they read as two deliberate targets.
                val sideW = 0.10f * s
                val sideH = 0.10f * s
                val sideCy = y0 + 0.30f * s
                val l3Cx = x0 + 0.29f * w
                val r3Cx = x0 + 0.71f * w
                l3Rect = Rect2(l3Cx - sideW * 0.5f, sideCy - sideH * 0.5f, l3Cx + sideW * 0.5f, sideCy + sideH * 0.5f)
                r3Rect = Rect2(r3Cx - sideW * 0.5f, sideCy - sideH * 0.5f, r3Cx + sideW * 0.5f, sideCy + sideH * 0.5f)
            } else {
                val rowTop = y0 + 0.40f * s
                val rowBottom = rowTop + 0.10f * s
                val rowWidth = 0.873f * s
                val rowLeft = x0 + (w - rowWidth) * 0.5f
                val rowFracs = floatArrayOf(0.09f, 0.14f, 0.115f, 0.09f, 0.09f, 0.09f, 0.09f)
                var rowX = rowLeft
                val rowRects = Array(rowFracs.size) { i ->
                    val bw = rowFracs[i] * s
                    val r = Rect2(rowX, rowTop, rowX + bw, rowBottom)
                    rowX += bw + rowGap
                    r
                }
                l3Rect = rowRects[0]
                backBtn = rowRects[1]
                settingsBtn = rowRects[2]
                selectRect = rowRects[3]
                guideRect = rowRects[4]
                startRect = rowRects[5]
                r3Rect = rowRects[6]
            }

            // Analog-as-trackpad: a real rounded trackpad rectangle centered on the replaced
            // stick's resting center. The base circle fields remain for layout provenance, but
            // hit-testing/drawing ignore a replaced stick's circle.
            val analog = analogTrackpad.coerceIn(0, 3)
            fun trackpadRect(c: Circle2): Rect2 {
                val hw = ANALOG_TRACKPAD_W_FRAC * s * 0.5f
                val hh = ANALOG_TRACKPAD_H_FRAC * s * 0.5f
                return Rect2(c.cx - hw, c.cy - hh, c.cx + hw, c.cy + hh)
            }
            val leftTrackpadRect = if (analogTrackpadReplacesLeft(analog)) trackpadRect(leftStick) else null
            val rightTrackpadRect = if (analogTrackpadReplacesRight(analog)) trackpadRect(rightStick) else null

            return GamepadLayout(
                x0 = x0,
                y0 = y0,
                w = w,
                h = h,
                s = s,
                analogTrackpad = analog,
                leftTrackpadRect = leftTrackpadRect,
                rightTrackpadRect = rightTrackpadRect,
                l2Rect = l2Rect,
                l1Rect = l1Rect,
                r1Rect = r1Rect,
                r2Rect = r2Rect,
                l3Rect = l3Rect,
                r3Rect = r3Rect,
                selectRect = selectRect,
                guideRect = guideRect,
                startRect = startRect,
                backBtn = backBtn,
                settingsBtn = settingsBtn,
                centerBay = centerBay,
                bayToggleRect = bayToggleRect,
                leftStick = leftStick,
                rightStick = rightStick,
                dpad = dpad,
                faceCluster = faceCluster,
                faceBtnRadius = faceBtnRadius,
                faceButtons = faceButtons,
                stickTravelLeft = leftStick.r * 0.72f,
                stickTravelRight = rightStick.r * 0.72f,
                stickLeash = 0.065f * s,
                capturePad = 0.055f * s,
                palmCornerW = 0.14f * s,
                palmCornerH = 0.18f * s,
            )
        }
    }
}

/**
 * Pure layout hit-testing in the exact priority order used by the touch engine: top meta
 * buttons, shoulders/triggers, control row, center and analog trackpads, then the four wing
 * controls with a Voronoi tie-break between adjacent wings.
 *
 * [held] is a role -> active-pointer-count table (size [GamepadRole.COUNT]) so a second
 * pointer is routed while the first one is held: a control already saturated by a held
 * pointer is skipped instead of swallowing the new touch. Returns a [GamepadRole].
 */
fun hitTestGamepadRole(
    l: GamepadLayout,
    dpad: DpadGeometry,
    x: Float,
    y: Float,
    miniPadEnabled: Boolean,
    held: IntArray,
    topPad: Float = 0f,
    shoulderPad: Float = 0f,
    buttonPad: Float = 0f,
): Int {
    fun heldCount(role: Int): Int = if (role in held.indices) held[role] else 0
    fun isHeld(role: Int): Boolean = heldCount(role) > 0

    // 1. Top meta row: Back/KB and Settings/SET (ignore a second finger on a held button).
    if (l.backBtn.contains(x, y, topPad)) {
        return if (isHeld(GamepadRole.TOP_BACK)) GamepadRole.NONE else GamepadRole.TOP_BACK
    }
    if (l.settingsBtn.contains(x, y, topPad)) {
        return if (isHeld(GamepadRole.TOP_SETTINGS)) GamepadRole.NONE else GamepadRole.TOP_SETTINGS
    }

    // 2. Shoulders & triggers (generous top bevel hit).
    if (l.l2Rect.contains(x, y, shoulderPad) && !isHeld(GamepadRole.L2)) return GamepadRole.L2
    if (l.l1Rect.contains(x, y, shoulderPad) && !isHeld(GamepadRole.L1)) return GamepadRole.L1
    if (l.r1Rect.contains(x, y, shoulderPad) && !isHeld(GamepadRole.R1)) return GamepadRole.R1
    if (l.r2Rect.contains(x, y, shoulderPad) && !isHeld(GamepadRole.R2)) return GamepadRole.R2

    // 3. Control row stick clicks & meta buttons.
    if (l.l3Rect.contains(x, y, buttonPad) && !isHeld(GamepadRole.L3)) return GamepadRole.L3
    if (l.r3Rect.contains(x, y, buttonPad) && !isHeld(GamepadRole.R3)) return GamepadRole.R3
    if (l.selectRect.contains(x, y, buttonPad) && !isHeld(GamepadRole.SELECT)) return GamepadRole.SELECT
    if (l.guideRect.contains(x, y, buttonPad) && !isHeld(GamepadRole.GUIDE)) return GamepadRole.GUIDE
    if (l.startRect.contains(x, y, buttonPad) && !isHeld(GamepadRole.START)) return GamepadRole.START

    // 4. Center middle trackpad bay + analog-as-trackpad zones (two pointers each).
    if (miniPadEnabled) {
        val bay = l.centerBay
        if (bay != null && bay.contains(x, y) && heldCount(GamepadRole.MINI_PAD) < GamepadRole.ZONE_MAX_POINTERS) {
            return GamepadRole.MINI_PAD
        }
    }
    val leftTp = l.leftTrackpadRect
    if (leftTp != null && leftTp.contains(x, y)) {
        return if (heldCount(GamepadRole.LEFT_PAD) < GamepadRole.ZONE_MAX_POINTERS) GamepadRole.LEFT_PAD else GamepadRole.NONE
    }
    val rightTp = l.rightTrackpadRect
    if (rightTp != null && rightTp.contains(x, y)) {
        return if (heldCount(GamepadRole.RIGHT_PAD) < GamepadRole.ZONE_MAX_POINTERS) GamepadRole.RIGHT_PAD else GamepadRole.NONE
    }

    // 5. Primary & secondary wing controls (Voronoi tie-break between adjacent wings).
    val pad = l.capturePad
    val lsDistSq = l.leftStick.distSq(x, y)
    val dpDistSq = l.dpad.distSq(x, y)
    val rsDistSq = l.rightStick.distSq(x, y)
    val fcDistSq = l.faceCluster.distSq(x, y)

    val leftPadOn = l.leftTrackpadRect != null
    val rightPadOn = l.rightTrackpadRect != null
    val inLs = !leftPadOn && !isHeld(GamepadRole.LS) && l.leftStick.contains(x, y, pad)
    val dpadCapturePad = minOf(l.capturePad, l.dpad.r * 0.12f)
    val inDp = !isHeld(GamepadRole.DPAD) && dpad.hitTest(x, y, dpadCapturePad)
    if (inLs && inDp) return if (lsDistSq <= dpDistSq) GamepadRole.LS else GamepadRole.DPAD
    if (inLs) return GamepadRole.LS
    if (inDp) return GamepadRole.DPAD

    // A replaced analog stick never participates in stick/face/dpad routing.
    val inRs = !rightPadOn && !isHeld(GamepadRole.RS) && l.rightStick.contains(x, y, pad)
    // The face cluster allows up to two simultaneous pointers for claw grip.
    val inFc = heldCount(GamepadRole.FACE) < GamepadRole.ZONE_MAX_POINTERS && l.faceCluster.contains(x, y, pad)
    if (inRs && inFc) return if (rsDistSq <= fcDistSq) GamepadRole.RS else GamepadRole.FACE
    if (inFc) return GamepadRole.FACE
    if (inRs) return GamepadRole.RS

    return GamepadRole.NONE
}

data class StickSample(
    val x: Float,
    val y: Float,
    val rawMag: Float,
    val active: Boolean,
)

object GamepadMath {
    const val MIN_DEADZONE_PCT = 5
    const val MAX_DEADZONE_PCT = 30

    // Android InputDevice.SOURCE_GAMEPAD (0x401) and SOURCE_JOYSTICK (0x1000010) non-class bits
    private const val SOURCE_GAMEPAD_BITS = 0x00000400
    private const val SOURCE_JOYSTICK_BITS = 0x01000000

    /**
     * Returns true when an attached [InputDevice] represents a real external physical controller
     * (Bluetooth or USB) rather than internal kernel virtual devices (such as `uinput-xiaomi`) or
     * Omadesk's own virtual `uinput`/UHID gamepad.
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

    /** True when an initial touchdown falls in the bottom-outer palm resting triangles. */
    fun isPalmCorner(x: Float, y: Float, layout: GamepadLayout): Boolean {
        val bottomY = layout.y0 + layout.h
        if (y < bottomY - layout.palmCornerH) return false
        val dy = (bottomY - y).coerceAtLeast(0f)
        val maxDx = layout.palmCornerW * (1f - dy / layout.palmCornerH)
        return x < layout.x0 + maxDx || x > layout.x0 + layout.w - maxDx
    }

    /** Evaluate circular-clamped analog stick with scaled radial deadzone and power response curve. */
    fun evalStick(
        dx: Float,
        dy: Float,
        travelR: Float,
        deadzone: Float,
        gamma: Float,
    ): StickSample {
        if (!dx.isFinite() || !dy.isFinite() || !travelR.isFinite() || travelR <= 0.001f) {
            return StickSample(0f, 0f, 0f, false)
        }
        val dist = hypot(dx, dy)
        if (!dist.isFinite() || dist <= 0.0001f) return StickSample(0f, 0f, 0f, false)
        val rawMag = (dist / travelR).coerceIn(0f, 1f)
        val dz = if (deadzone.isFinite()) deadzone.coerceIn(0.02f, 0.45f) else 0.02f
        if (rawMag <= dz) return StickSample(0f, 0f, rawMag, false)
        val norm = ((rawMag - dz) / (1f - dz)).coerceIn(0f, 1f)
        val g = if (gamma.isFinite()) gamma.coerceIn(0.5f, 3.0f) else 1f
        val curved = norm.pow(g)
        val ux = dx / dist
        val uy = dy / dist
        return StickSample(
            x = (ux * curved).coerceIn(-1f, 1f),
            y = (uy * curved).coerceIn(-1f, 1f),
            rawMag = rawMag,
            active = true,
        )
    }

    /**
     * Evaluate continuous 8-way D-pad with center deadzone hysteresis and +/-4 deg angular boundary
     * hysteresis so sliding across diagonals never chatters.
     */
    fun evalDpad(
        dx: Float,
        dy: Float,
        radius: Float,
        prevMask: Int,
        bias: DpadBias = DpadBias.EIGHT_WAY,
    ): Int {
        if (radius <= 0.001f) return 0
        val dist = hypot(dx, dy)
        val enterR = radius * DPAD_DEADZONE_ENTER_FRAC
        val exitR = radius * DPAD_DEADZONE_EXIT_FRAC
        if (prevMask == 0 && dist < enterR) return 0
        if (prevMask != 0 && dist < exitR) return 0

        // Screen coords: +x right (0 deg), +y down (90 deg), -y up (-90 deg)
        val deg = (atan2(dy, dx) * 180.0 / PI).toFloat()
        val cardHalf = if (bias == DpadBias.CARDINAL) 27f else 22.5f
        val diagHalf = 45f - cardHalf

        val rawSector = sectorForAngle(deg, cardHalf)
        if (prevMask == 0) return maskForSector(rawSector)
        val prevSector = sectorForMask(prevMask)
        if (prevSector < 0 || prevSector == rawSector) return maskForSector(rawSector)

        // Require crossing +/-4 deg past the sector boundary to switch sectors.
        val prevCenter = sectorCenterDeg(prevSector)
        val prevHalf = if (prevSector % 2 == 0) cardHalf else diagHalf
        val delta = abs(wrapAngleDiff(deg, prevCenter))
        return if (delta <= prevHalf + 4f) prevMask else maskForSector(rawSector)
    }

    private fun sectorForAngle(deg: Float, cardHalf: Float): Int {
        // Sectors 0..7 clockwise starting at East (0 deg): E=0, SE=1, S=2, SW=3, W=4, NW=5, N=6, NE=7
        val d = ((deg % 360f) + 360f) % 360f
        val diagHalf = 45f - cardHalf
        if (d < cardHalf) return 0
        if (d < cardHalf + 2f * diagHalf) return 1
        if (d < 90f + cardHalf) return 2
        if (d < 90f + cardHalf + 2f * diagHalf) return 3
        if (d < 180f + cardHalf) return 4
        if (d < 180f + cardHalf + 2f * diagHalf) return 5
        if (d < 270f + cardHalf) return 6
        if (d < 270f + cardHalf + 2f * diagHalf) return 7
        return 0
    }

    private fun sectorCenterDeg(sector: Int): Float = (sector * 45f)

    private fun wrapAngleDiff(a: Float, b: Float): Float {
        var d = (a - b) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    private fun maskForSector(sector: Int): Int = when (sector) {
        0 -> GamepadHid.DPAD_RIGHT
        1 -> GamepadHid.DPAD_RIGHT or GamepadHid.DPAD_DOWN
        2 -> GamepadHid.DPAD_DOWN
        3 -> GamepadHid.DPAD_DOWN or GamepadHid.DPAD_LEFT
        4 -> GamepadHid.DPAD_LEFT
        5 -> GamepadHid.DPAD_LEFT or GamepadHid.DPAD_UP
        6 -> GamepadHid.DPAD_UP
        7 -> GamepadHid.DPAD_UP or GamepadHid.DPAD_RIGHT
        else -> 0
    }

    private fun sectorForMask(mask: Int): Int = when (mask) {
        GamepadHid.DPAD_RIGHT -> 0
        GamepadHid.DPAD_RIGHT or GamepadHid.DPAD_DOWN -> 1
        GamepadHid.DPAD_DOWN -> 2
        GamepadHid.DPAD_DOWN or GamepadHid.DPAD_LEFT -> 3
        GamepadHid.DPAD_LEFT -> 4
        GamepadHid.DPAD_LEFT or GamepadHid.DPAD_UP -> 5
        GamepadHid.DPAD_UP -> 6
        GamepadHid.DPAD_UP or GamepadHid.DPAD_RIGHT -> 7
        else -> -1
    }

    /**
     * Evaluate continuous ABXY face cluster: supports primary circular cap hits, adjacent
     * thumb-roll chord lenses (A+B, B+Y, Y+X, X+A — never opposite pairs), and outer halo
     * snap-to-nearest.
     */
    fun evalFaceCluster(
        x: Float,
        y: Float,
        buttons: List<FaceButtonSpec>,
        btnRadius: Float,
    ): Int {
        if (buttons.size < 4 || btnRadius <= 0f) return 0
        val hitR = btnRadius * 1.18f
        val hitRSq = hitR * hitR

        val b0 = buttons[0]
        val b1 = buttons[1]
        val b2 = buttons[2]
        val b3 = buttons[3]

        val dx0 = x - b0.cx
        val dy0 = y - b0.cy
        val d0Sq = dx0 * dx0 + dy0 * dy0
        val dx1 = x - b1.cx
        val dy1 = y - b1.cy
        val d1Sq = dx1 * dx1 + dy1 * dy1
        val dx2 = x - b2.cx
        val dy2 = y - b2.cy
        val d2Sq = dx2 * dx2 + dy2 * dy2
        val dx3 = x - b3.cx
        val dy3 = y - b3.cy
        val d3Sq = dx3 * dx3 + dy3 * dy3

        var mask = 0
        if (d0Sq <= hitRSq) mask = mask or b0.bit
        if (d1Sq <= hitRSq) mask = mask or b1.bit
        if (d2Sq <= hitRSq) mask = mask or b2.bit
        if (d3Sq <= hitRSq) mask = mask or b3.bit

        var bestDistSq = d0Sq
        var bestBit = b0.bit
        if (d1Sq < bestDistSq) {
            bestDistSq = d1Sq
            bestBit = b1.bit
        }
        if (d2Sq < bestDistSq) {
            bestDistSq = d2Sq
            bestBit = b2.bit
        }
        if (d3Sq < bestDistSq) {
            bestBit = b3.bit
        }

        // Adjacent thumb-roll chords: (A=0,B=1), (B=1,Y=3), (Y=3,X=2), (X=2,A=0).
        // Lens radius stays below the cluster-center radius (dAdj / sqrt2 = 0.707 * dAdj) so a
        // center touch cannot trigger all pairs and chord opposite buttons.
        val lensAB = 0.65f * hypot(b0.cx - b1.cx, b0.cy - b1.cy)
        val lensABSq = lensAB * lensAB
        if (d0Sq <= lensABSq && d1Sq <= lensABSq) {
            mask = mask or b0.bit or b1.bit
        }
        val lensBY = 0.65f * hypot(b1.cx - b3.cx, b1.cy - b3.cy)
        val lensBYSq = lensBY * lensBY
        if (d1Sq <= lensBYSq && d3Sq <= lensBYSq) {
            mask = mask or b1.bit or b3.bit
        }
        val lensYX = 0.65f * hypot(b3.cx - b2.cx, b3.cy - b2.cy)
        val lensYXSq = lensYX * lensYX
        if (d3Sq <= lensYXSq && d2Sq <= lensYXSq) {
            mask = mask or b3.bit or b2.bit
        }
        val lensXA = 0.65f * hypot(b2.cx - b0.cx, b2.cy - b0.cy)
        val lensXASq = lensXA * lensXA
        if (d2Sq <= lensXASq && d0Sq <= lensXASq) {
            mask = mask or b2.bit or b0.bit
        }

        return if (mask != 0) mask else bestBit
    }

    fun evalTrigger(y: Float, rect: Rect2, mode: TriggerMode, s: Float): Float {
        if (mode == TriggerMode.QUICK_FULL) return 1f
        val pullSpan = (rect.h + 0.08f * s).coerceAtLeast(1f)
        return ((y - rect.t) / pullSpan).coerceIn(0.08f, 1f)
    }
}
