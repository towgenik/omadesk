package dev.omadesk.touchpad

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * User-tunable gamepad motion settings, free of Android framework state so the math and the
 * controller can be unit-tested on the JVM.
 */
data class MotionConfig(
    val gyroAim: Boolean = false,
    val gyroSensitivity: Int = MotionControls.DEFAULT_SENSITIVITY_PCT,
    val gyroInvertY: Boolean = false,
    val tiltSteer: Boolean = false,
    val tiltSensitivity: Int = MotionControls.DEFAULT_SENSITIVITY_PCT,
    val tiltDeadzone: Int = MotionControls.DEFAULT_TILT_DEADZONE_DEG,
) {
    /** Same config with every numeric field inside its supported range. */
    fun coerced(): MotionConfig = copy(
        gyroSensitivity = gyroSensitivity.coerceIn(
            MotionControls.MIN_SENSITIVITY_PCT,
            MotionControls.MAX_SENSITIVITY_PCT,
        ),
        tiltSensitivity = tiltSensitivity.coerceIn(
            MotionControls.MIN_SENSITIVITY_PCT,
            MotionControls.MAX_SENSITIVITY_PCT,
        ),
        tiltDeadzone = tiltDeadzone.coerceIn(
            MotionControls.MIN_TILT_DEADZONE_DEG,
            MotionControls.MAX_TILT_DEADZONE_DEG,
        ),
    )
}

/**
 * Pure-JVM motion-control math for the virtual gamepad: gyroscope aiming drives the right stick
 * and accelerometer tilt steering drives the left stick's horizontal axis. Both are additive on
 * top of whatever the touch sticks (or analog-as-trackpad replacements) produce, so a physical
 * stick, the center bay, or a trackpad can be mixed with motion without special cases.
 *
 * ## Coordinate conventions
 * Android's raw gyroscope and accelerometer axes are fixed to the phone's natural portrait
 * panel: +X points right, +Y points up, +Z points out of the screen toward the user.
 *
 * The touchpad stage does not rotate the display. Instead the logical content is rotated
 * clockwise on the panel by `contentTurns` quarter-turns (the same convention as
 * [TouchpadOrientation]). A device-frame planar vector `(x, y)` therefore maps into the logical
 * screen frame by rotating it counter-clockwise by `contentTurns * 90°`:
 *
 * | contentTurns | logical X (screen right) | logical Y (screen up) |
 * |---|---|---|
 * | 0 | `x` | `y` |
 * | 1 | `-y` | `x` |
 * | 2 | `-x` | `-y` |
 * | 3 | `y` | `-x` |
 *
 * For example Game in landscape is logical `contentTurns = 1` or `3`; the table matches
 * [TouchpadOrientation.mapInsets]'s stage rotation on both landscape sides when the locked
 * display rotation is 0 (`stageTurns == contentTurns`). The +Z axis is perpendicular to the
 * screen, so it is unchanged by an in-plane rotation.
 *
 * ## Gyro aiming signs
 * Logical angular rates are `(gx, gy, gz)` around logical screen right, screen up and out of
 * the screen. Positive rotation follows the right-hand rule. The outputs are additive stick
 * values in the same numeric convention as [GamepadView]'s physical sticks (touch-local
 * screen coordinates: X positive right, Y positive down / negative up; the HID report packs
 * that directly, so a negative Y reads as stick-up).
 * - Yaw: v1 assumes the normal upright "hold it like a gamepad" grip, where turning the
 *   controller left/right is a rotation about the logical screen-up axis. A right turn is a
 *   negative rotation about logical +Y, so the right-stick X contribution is
 *   `-(omega · logicalUp) = -mapY(wx, wy, contentTurns)`. Rotation about the screen normal
 *   (`wz`, doorknob twist / flat-on-table yaw) is ignored.
 * - Pitch: tilting the top edge away from the player (screen tilts up) is a negative rotation
 *   about logical +X and aims up, which is negative right-stick Y; the contribution is
 *   `+mapX(wx, wy, contentTurns)`. `gyroInvertY` flips this axis.
 *
 * Each axis removes a small rest deadzone ([GYRO_DEADZONE_RAD_S]) and is shaped from 0 at the
 * deadzone to 1 at the effective full-scale rate
 * `GYRO_FULL_SCALE_RAD_S * 100 / sensitivity` (higher sensitivity reaches full deflection with
 * a smaller motion; lower sensitivity needs proportionally larger motion and is never capped
 * by the percentage itself). The result is low-pass filtered with a first-order filter (time
 * constant [GYRO_TAU_S], `dt` from sensor timestamps) and finally clamped to the unit circle.
 * Still gyro output decays to zero, so there is no drift.
 *
 * ## Tilt steering signs and calibration
 * The accelerometer is a gravity/proper-acceleration vector; at rest it points toward world up
 * expressed in device axes (face up, +Z reads about +9.81 m/s²). After mapping into logical axes
 * it is low-pass filtered (time constant [GRAVITY_TAU_S]). Roll is measured in the logical
 * screen plane:
 *
 * `roll = atan2(-gx, gy)` (degrees)
 *
 * When the right side of the phone dips (clockwise roll as seen by the player), `gx` becomes
 * negative and `roll` positive, steering right. The in-plane gravity magnitude
 * `hypot(gx, gy)` must be at least [MIN_TILT_INPLANE] m/s²; in a flat-on-table hold gravity is
 * along the screen normal and roll is unobservable, so tilt output decays smoothly to zero and
 * neutral is neither captured nor changed. At calibration time the current roll becomes the
 * neutral reference; steering is the signed angular delta from that neutral (wrapped to
 * ±180°), so the output is exactly zero while holding the phone however it was calibrated
 * (including a tilted hold). A deadzone in degrees ([MotionConfig.tiltDeadzone]) is removed,
 * the remaining delta is shaped from 0 at the deadzone edge to 1 after a span of
 * `TILT_FULL_SCALE_DEG * 100 / sensitivity` degrees, smoothed (time constant [TILT_TAU_S]) and
 * clamped to `[-1, 1]`.
 */
object MotionControls {
    const val MIN_SENSITIVITY_PCT = 20
    const val MAX_SENSITIVITY_PCT = 300
    const val DEFAULT_SENSITIVITY_PCT = 100
    const val MIN_TILT_DEADZONE_DEG = 1
    const val MAX_TILT_DEADZONE_DEG = 20
    const val DEFAULT_TILT_DEADZONE_DEG = 5

    /** Logical angular rates at or below this magnitude are treated as rest. */
    const val GYRO_DEADZONE_RAD_S = 0.02f
    /** Logical angular rate beyond the deadzone that drives a 100% axis to full deflection. */
    const val GYRO_FULL_SCALE_RAD_S = 2.6f
    /** First-order low-pass time constant for gyro aim, seconds (responsive aim). */
    const val GYRO_TAU_S = 0.015f
    /** Low-pass time constant for the accelerometer gravity vector, seconds. */
    const val GRAVITY_TAU_S = 0.06f
    /** Low-pass time constant for the shaped tilt output, seconds. */
    const val TILT_TAU_S = 0.04f
    /** Tilt delta beyond the deadzone that drives a 100% axis to full deflection, degrees. */
    const val TILT_FULL_SCALE_DEG = 35f
    /** Nominal 50 Hz sample period used only for a filter's very first sample. */
    const val NOMINAL_DT_S = 0.02f
    /** Largest `dt` a filter accepts, seconds (guards against long gaps / timestamp jumps). */
    const val MAX_DT_S = 0.05f
    /** Filtered gravity magnitudes below this (m/s²) are treated as free-fall/invalid. */
    const val MIN_GRAVITY = 0.5f
    /** Minimum in-plane gravity (m/s²) for roll to be observable (flat-hold gate). */
    const val MIN_TILT_INPLANE = 2.0f

    fun normalizeTurns(turns: Int): Int = ((turns % 4) + 4) % 4

    /**
     * Logical screen X component of a device-frame planar vector `(x, y)` for [turns]
     * `contentTurns` (see the table above).
     */
    fun mapX(x: Float, y: Float, turns: Int): Float = when (normalizeTurns(turns)) {
        0 -> x
        1 -> -y
        2 -> -x
        else -> y
    }

    /**
     * Logical screen Y component of a device-frame planar vector `(x, y)` for [turns]
     * `contentTurns` (see the table above).
     */
    fun mapY(x: Float, y: Float, turns: Int): Float = when (normalizeTurns(turns)) {
        0 -> y
        1 -> x
        2 -> -y
        else -> -x
    }

    /**
     * Per-axis deadzone + full-scale shaping. Returns 0 inside `+/-deadzone`, then rises linearly
     * from 0 at the deadzone edge to 1 at `+/-fullScale`, clamped to `[-1, 1]`.
     */
    fun shapeAxis(value: Float, deadzone: Float, fullScale: Float): Float {
        if (!value.isFinite()) return 0f
        if (!deadzone.isFinite() || !fullScale.isFinite() || fullScale <= deadzone) return 0f
        val mag = abs(value)
        if (mag <= deadzone) return 0f
        val norm = ((mag - deadzone) / (fullScale - deadzone)).coerceIn(0f, 1f)
        return if (value < 0f) -norm else norm
    }

    /**
     * Frame-rate independent first-order low-pass alpha for a step of [dtSeconds] and time
     * constant [tauSeconds]: `1 - exp(-dt / tau)`. Non-positive or non-finite inputs yield 0;
     * `dt` is capped at [MAX_DT_S].
     */
    fun lowPassAlpha(dtSeconds: Float, tauSeconds: Float): Float {
        if (!dtSeconds.isFinite() || !tauSeconds.isFinite() || tauSeconds <= 0f) return 0f
        if (dtSeconds <= 0f) return 0f
        val dt = dtSeconds.coerceAtMost(MAX_DT_S).toDouble()
        return (1.0 - exp(-dt / tauSeconds.toDouble())).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Additive stick combine used for every axis: physical input + motion input, clamped to
     * `[-1, 1]`. Non-finite contributions are ignored so a bad sample can never poison the HID.
     */
    fun combineStick(physical: Float, motion: Float): Float {
        val p = if (physical.isFinite()) physical else 0f
        val m = if (motion.isFinite()) motion else 0f
        return (p + m).coerceIn(-1f, 1f)
    }
}

/**
 * Stateful, allocation-free motion processor. Feed raw sensor samples with [onGyro] and
 * [onAccel]; read the additive stick contributions from [gyroX], [gyroY] (right stick) and
 * [tiltX] (left stick X). All outputs are finite, inside `[-1, 1]`, and zero while their
 * feature is disabled or before calibration.
 *
 * [setConfig] reacts to on/off transitions: gyro filtering restarts whenever gyro aim is
 * switched, and tilt steering calibrates its neutral on the first valid accelerometer sample
 * after it is switched on (or after [resetTiltCalibration]/[recenter]/[reset]).
 */
class MotionController(config: MotionConfig = MotionConfig()) {
    var config: MotionConfig = config.coerced()
        private set

    var contentTurns: Int = 0
        private set

    /** True once a neutral roll reference has been captured for the current tilt session. */
    var tiltCalibrated: Boolean = false
        private set

    /** Additive right-stick X from gyro aiming, `[-1, 1]`. */
    var gyroX: Float = 0f
        private set
    /** Additive right-stick Y from gyro aiming, `[-1, 1]`. */
    var gyroY: Float = 0f
        private set
    /** Additive left-stick X from tilt steering, `[-1, 1]`. */
    var tiltX: Float = 0f
        private set

    private var gyroFilterX = 0f
    private var gyroFilterY = 0f
    private var lastGyroTimeNs = 0L
    private var hasGyroSample = false

    private var gravFilterX = 0f
    private var gravFilterY = 0f
    private var gravFilterZ = 0f
    private var gravInitialized = false
    private var lastAccelTimeNs = 0L

    private var neutralRollDeg = 0f
    private var tiltFilter = 0f
    private var lastTiltTimeNs = 0L
    private var hasTiltSample = false

    /**
     * Update the active configuration. Ranges are coerced. Switching gyro aim on or off resets
     * the gyro filter; switching tilt steering on or off drops the old neutral so the next
     * valid accelerometer sample recalibrates it. Sensitivity/deadzone edits keep the running
     * filter and neutral.
     */
    fun setConfig(next: MotionConfig) {
        val c = next.coerced()
        val old = config
        config = c
        if (c.gyroAim != old.gyroAim) clearGyro()
        if (c.tiltSteer != old.tiltSteer) {
            clearTilt(resetCalibration = true)
            gravInitialized = false
        }
    }

    /**
     * Set the logical stage rotation (`contentTurns` 0..3, clockwise quarter-turns of logical
     * content on the panel). Changing it invalidates filtered device-frame vectors and the tilt
     * neutral, so both are reset; setting the same value is a no-op.
     */
    fun setContentTurns(turns: Int) {
        val n = MotionControls.normalizeTurns(turns)
        if (n == contentTurns) return
        contentTurns = n
        reset()
    }

    /**
     * Process one gyroscope sample in device axes, rad/s. Non-finite samples drop the filter
     * and yield zero outputs safely. No-op output (zeros) while gyro aim is disabled.
     */
    fun onGyro(wx: Float, wy: Float, wz: Float, timeNs: Long) {
        if (!config.gyroAim) {
            clearGyro()
            return
        }
        if (!wx.isFinite() || !wy.isFinite() || !wz.isFinite()) {
            clearGyro()
            return
        }
        val logicalX = MotionControls.mapX(wx, wy, contentTurns)
        val logicalY = MotionControls.mapY(wx, wy, contentTurns)
        // Upright gamepad hold: turning left/right rotates about logical screen-up, so a right
        // turn (negative about logical +Y) aims right. wz (twist about the screen normal / flat
        // table yaw) is deliberately ignored in v1. Pitch: positive logical X tilts the top
        // toward the player = down; HID/stick Y is down-positive, so +logicalX is the stick Y.
        val aimRight = -logicalY
        val aimVertical = logicalX
        // Sensitivity scales the full-scale input, not the output ceiling: 20% needs a
        // proportionally larger turn for full deflection, 300% saturates with a smaller turn.
        val fullRate = MotionControls.GYRO_FULL_SCALE_RAD_S * 100f / config.gyroSensitivity.coerceAtLeast(1)
        val targetX = MotionControls.shapeAxis(aimRight, MotionControls.GYRO_DEADZONE_RAD_S, fullRate)
        var targetY = MotionControls.shapeAxis(aimVertical, MotionControls.GYRO_DEADZONE_RAD_S, fullRate)
        if (config.gyroInvertY) targetY = -targetY

        if (!hasGyroSample) {
            lastGyroTimeNs = timeNs
            hasGyroSample = true
        } else {
            if (timeNs <= lastGyroTimeNs) return // duplicate or out-of-order timestamp: drop
            val dt = ((timeNs - lastGyroTimeNs) / 1_000_000_000.0).toFloat()
                .coerceIn(0f, MotionControls.MAX_DT_S)
            lastGyroTimeNs = timeNs
            val alpha = MotionControls.lowPassAlpha(dt, MotionControls.GYRO_TAU_S)
            gyroFilterX += alpha * (targetX - gyroFilterX)
            gyroFilterY += alpha * (targetY - gyroFilterY)
        }
        val mag = hypot(gyroFilterX, gyroFilterY)
        if (!mag.isFinite()) {
            clearGyro()
            return
        }
        if (mag > 1f) {
            gyroFilterX /= mag
            gyroFilterY /= mag
        }
        gyroX = gyroFilterX.finiteCoerced()
        gyroY = gyroFilterY.finiteCoerced()
    }

    /**
     * Process one accelerometer sample in device axes, m/s² (including gravity). The first
     * valid sample after enabling tilt, resetting, recentering, or changing orientation also
     * captures the neutral roll reference and outputs zero. Non-finite or free-fall samples are
     * ignored safely (outputs zero, gravity filter restarts).
     */
    fun onAccel(ax: Float, ay: Float, az: Float, timeNs: Long) {
        if (!config.tiltSteer) {
            clearTilt(resetCalibration = false)
            return
        }
        if (!ax.isFinite() || !ay.isFinite() || !az.isFinite()) {
            clearTilt(resetCalibration = false)
            gravInitialized = false
            return
        }
        val rawMagnitude = sqrt(ax * ax + ay * ay + az * az)
        if (!rawMagnitude.isFinite() || rawMagnitude < MotionControls.MIN_GRAVITY) {
            // Free fall or a bogus magnitude: no reliable roll, drop the gravity history so the
            // next valid sample does not interpolate from a stale vector.
            clearTilt(resetCalibration = false)
            gravInitialized = false
            return
        }
        if (gravInitialized && timeNs <= lastAccelTimeNs) return // duplicate/out-of-order: drop
        val logicalX = MotionControls.mapX(ax, ay, contentTurns)
        val logicalY = MotionControls.mapY(ax, ay, contentTurns)
        val logicalZ = az

        if (!gravInitialized) {
            gravFilterX = logicalX
            gravFilterY = logicalY
            gravFilterZ = logicalZ
            gravInitialized = true
            lastAccelTimeNs = timeNs
        } else {
            val dtG = ((timeNs - lastAccelTimeNs) / 1_000_000_000.0).toFloat()
                .coerceIn(0f, MotionControls.MAX_DT_S)
            lastAccelTimeNs = timeNs
            val alphaG = MotionControls.lowPassAlpha(dtG, MotionControls.GRAVITY_TAU_S)
            gravFilterX += alphaG * (logicalX - gravFilterX)
            gravFilterY += alphaG * (logicalY - gravFilterY)
            gravFilterZ += alphaG * (logicalZ - gravFilterZ)
        }

        val inPlane = hypot(gravFilterX, gravFilterY)
        if (!inPlane.isFinite() || inPlane < MotionControls.MIN_TILT_INPLANE) {
            // Flat-on-table hold: gravity lies along the screen normal, so roll is unobservable.
            // Drop the gravity history too, so lifting the phone upright re-seeds the filter from
            // the actual current gravity direction instead of blending in stale flat-hold data
            // (which would bias the neutral captured when tilt first becomes measurable).
            // Leave an existing neutral untouched and decay the steering output smoothly to zero.
            gravInitialized = false
            val dt = if (!hasTiltSample) {
                MotionControls.NOMINAL_DT_S
            } else {
                ((timeNs - lastTiltTimeNs) / 1_000_000_000.0).toFloat().coerceIn(0f, MotionControls.MAX_DT_S)
            }
            lastTiltTimeNs = timeNs
            hasTiltSample = true
            val alpha = MotionControls.lowPassAlpha(dt, MotionControls.TILT_TAU_S)
            tiltFilter += alpha * (0f - tiltFilter)
            tiltX = tiltFilter.finiteCoerced()
            return
        }
        val rollDeg = Math.toDegrees(atan2(-gravFilterX.toDouble(), gravFilterY.toDouble())).toFloat()
        if (!rollDeg.isFinite()) {
            tiltFilter = 0f
            tiltX = 0f
            return
        }
        if (!tiltCalibrated) {
            neutralRollDeg = rollDeg
            tiltCalibrated = true
            tiltFilter = 0f
            tiltX = 0f
            hasTiltSample = false
            lastTiltTimeNs = timeNs
            return
        }

        val deltaDeg = wrap180(rollDeg - neutralRollDeg)
        val deadzone = config.tiltDeadzone.toFloat()
        val fullDeg = MotionControls.TILT_FULL_SCALE_DEG * 100f / config.tiltSensitivity.coerceAtLeast(1)
        val target = MotionControls.shapeAxis(deltaDeg, deadzone, deadzone + fullDeg)

        val dt = if (!hasTiltSample) {
            MotionControls.NOMINAL_DT_S
        } else {
            ((timeNs - lastTiltTimeNs) / 1_000_000_000.0).toFloat().coerceIn(0f, MotionControls.MAX_DT_S)
        }
        lastTiltTimeNs = timeNs
        hasTiltSample = true
        val alpha = MotionControls.lowPassAlpha(dt, MotionControls.TILT_TAU_S)
        tiltFilter += alpha * (target - tiltFilter)
        tiltX = tiltFilter.finiteCoerced()
    }

    /**
     * Capture a fresh neutral roll reference from the next valid accelerometer sample. Tilt
     * output is zero until that sample arrives. Call when Game starts, when tilt is enabled, or
     * after the user changes how they hold the phone. [recenter] is an alias.
     */
    fun resetTiltCalibration() {
        tiltCalibrated = false
        tiltFilter = 0f
        tiltX = 0f
        hasTiltSample = false
    }

    fun recenter() = resetTiltCalibration()

    /**
     * Clear every runtime output, filter, timestamp and neutral calibration. The configuration
     * and [contentTurns] are kept.
     */
    fun reset() {
        clearGyro()
        clearTilt(resetCalibration = true)
        gravInitialized = false
        lastAccelTimeNs = 0L
        gravFilterX = 0f
        gravFilterY = 0f
        gravFilterZ = 0f
    }

    private fun clearGyro() {
        gyroFilterX = 0f
        gyroFilterY = 0f
        gyroX = 0f
        gyroY = 0f
        lastGyroTimeNs = 0L
        hasGyroSample = false
    }

    private fun clearTilt(resetCalibration: Boolean) {
        tiltFilter = 0f
        tiltX = 0f
        lastTiltTimeNs = 0L
        hasTiltSample = false
        if (resetCalibration) {
            tiltCalibrated = false
            neutralRollDeg = 0f
        }
    }

    private fun Float.finiteCoerced(): Float = if (isFinite()) coerceIn(-1f, 1f) else 0f

    private fun wrap180(degrees: Float): Float {
        var d = (degrees + 180f) % 360f
        if (d < 0f) d += 360f
        return d - 180f
    }
}
