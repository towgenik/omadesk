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

data class FaceButtonSpec(
    val label: String,
    val bit: Int,
    val cx: Float,
    val cy: Float,
)

data class GamepadLayout(
    val x0: Float,
    val y0: Float,
    val w: Float,
    val h: Float,
    val s: Float,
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
    val presetBtn: Rect2,
    val dimBtn: Rect2,
    val settingsBtn: Rect2,
    val lockBtn: Rect2,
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
        ): GamepadLayout {
            val x0 = insetL
            val y0 = insetT
            val w = (width - insetL - insetR).coerceAtLeast(1f)
            val h = (height - insetT - insetB).coerceAtLeast(1f)
            val s = minOf(h, w / 1.95f)

            val playTop = y0 + 0.22f * s
            val playBottom = y0 + h - 0.04f * s
            val hp = (playBottom - playTop).coerceAtLeast(0.70f * s)

            val outerL = Rect2(x0 + 0.04f * s, y0 + 0.03f * s, x0 + 0.30f * s, y0 + 0.20f * s)
            val innerL = Rect2(x0 + 0.325f * s, y0 + 0.03f * s, x0 + 0.54f * s, y0 + 0.18f * s)
            val outerR = Rect2(x0 + w - 0.30f * s, y0 + 0.03f * s, x0 + w - 0.04f * s, y0 + 0.20f * s)
            val innerR = Rect2(x0 + w - 0.54f * s, y0 + 0.03f * s, x0 + w - 0.325f * s, y0 + 0.18f * s)

            val l2Rect = if (swapShoulders) innerL else outerL
            val l1Rect = if (swapShoulders) outerL else innerL
            val r2Rect = if (swapShoulders) innerR else outerR
            val r1Rect = if (swapShoulders) outerR else innerR

            val leftPri = Circle2(x0 + 0.25f * s, playTop + 0.36f * hp, 0.205f * s)
            val leftSec = Circle2(x0 + 0.65f * s, playTop + 0.74f * hp, 0.175f * s)
            val rightPri = Circle2(x0 + w - 0.25f * s, playTop + 0.36f * hp, 0.205f * s)
            val rightSec = Circle2(x0 + w - 0.65f * s, playTop + 0.74f * hp, 0.175f * s)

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

            val l3W = 0.14f * s
            val l3H = 0.085f * s
            val l3Cx = x0 + 0.56f * s
            val l3Cy = y0 + 0.30f * s
            val l3Rect = Rect2(l3Cx - l3W * 0.5f, l3Cy - l3H * 0.5f, l3Cx + l3W * 0.5f, l3Cy + l3H * 0.5f)
            val r3Cx = x0 + w - 0.56f * s
            val r3Rect = Rect2(r3Cx - l3W * 0.5f, l3Cy - l3H * 0.5f, r3Cx + l3W * 0.5f, l3Cy + l3H * 0.5f)

            val metaW = 0.14f * s
            val metaH = 0.09f * s
            val metaGap = 0.025f * s
            val metaCy = y0 + 0.31f * s
            val midX = x0 + w * 0.5f
            val guideRect = Rect2(midX - metaW * 0.5f, metaCy - metaH * 0.5f, midX + metaW * 0.5f, metaCy + metaH * 0.5f)
            val selectRect = Rect2(guideRect.l - metaGap - metaW, guideRect.t, guideRect.l - metaGap, guideRect.b)
            val startRect = Rect2(guideRect.r + metaGap, guideRect.t, guideRect.r + metaGap + metaW, guideRect.b)

            // Top utility strip cleanly partitioned between L1 and R1
            val stripL = x0 + 0.57f * s
            val stripR = x0 + w - 0.57f * s
            val stripT = y0 + 0.03f * s
            val stripB = y0 + 0.14f * s
            val stripGap = 0.014f * s
            val stripW = (stripR - stripL).coerceAtLeast(0.4f * s)
            val weights = floatArrayOf(1.25f, 1.0f, 0.9f, 0.8f, 0.85f)
            val totalWeight = weights.sum()
            val availW = stripW - stripGap * (weights.size - 1)
            var curX = stripL
            val topRects = Array(weights.size) { i ->
                val bw = availW * (weights[i] / totalWeight)
                val r = Rect2(curX, stripT, curX + bw, stripB)
                curX += bw + stripGap
                r
            }

            val bayL = x0 + 0.85f * s
            val bayR = x0 + w - 0.85f * s
            val bayT = y0 + 0.52f * s
            val bayB = y0 + h - 0.06f * s
            val centerBay = if (bayR - bayL >= 0.24f * s && bayB - bayT >= 0.22f * s) {
                Rect2(bayL, bayT, bayR, bayB)
            } else null
            val bayToggleRect = centerBay?.let { b ->
                val tw = minOf(0.16f * s, b.w * 0.45f)
                val th = 0.068f * s
                Rect2(b.r - tw - 0.015f * s, b.t + 0.015f * s, b.r - 0.015f * s, b.t + 0.015f * s + th)
            }

            return GamepadLayout(
                x0 = x0,
                y0 = y0,
                w = w,
                h = h,
                s = s,
                l2Rect = l2Rect,
                l1Rect = l1Rect,
                r1Rect = r1Rect,
                r2Rect = r2Rect,
                l3Rect = l3Rect,
                r3Rect = r3Rect,
                selectRect = selectRect,
                guideRect = guideRect,
                startRect = startRect,
                backBtn = topRects[0],
                presetBtn = topRects[1],
                dimBtn = topRects[2],
                settingsBtn = topRects[3],
                lockBtn = topRects[4],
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
        if (travelR <= 0.001f) return StickSample(0f, 0f, 0f, false)
        val dist = hypot(dx, dy)
        if (dist <= 0.0001f) return StickSample(0f, 0f, 0f, false)
        val rawMag = (dist / travelR).coerceIn(0f, 1f)
        val dz = deadzone.coerceIn(0.02f, 0.45f)
        if (rawMag <= dz) return StickSample(0f, 0f, rawMag, false)
        val norm = ((rawMag - dz) / (1f - dz)).coerceIn(0f, 1f)
        val curved = norm.pow(gamma.coerceIn(0.5f, 3.0f))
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
        val enterR = radius * 0.22f
        val exitR = radius * 0.16f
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
