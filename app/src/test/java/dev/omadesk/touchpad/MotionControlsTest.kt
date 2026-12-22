package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class MotionControlsTest {
    private val g = 9.81f
    private val step = 20_000_000L // 50 Hz

    private fun gyroOn(
        sensitivity: Int = 100,
        invertY: Boolean = false,
    ) = MotionController(
        MotionConfig(gyroAim = true, gyroSensitivity = sensitivity, gyroInvertY = invertY),
    )

    private fun tiltOn(
        sensitivity: Int = 100,
        deadzone: Int = 5,
    ) = MotionController(
        MotionConfig(tiltSteer = true, tiltSensitivity = sensitivity, tiltDeadzone = deadzone),
    )

    private fun gyroTarget(rateAbs: Float, sensitivity: Int = 100): Float = MotionControls.shapeAxis(
        rateAbs,
        MotionControls.GYRO_DEADZONE_RAD_S,
        MotionControls.GYRO_FULL_SCALE_RAD_S * 100f / sensitivity,
    )

    private fun tiltTarget(
        deltaDegAbs: Float,
        deadzone: Int = 5,
        sensitivity: Int = 100,
    ): Float = MotionControls.shapeAxis(
        deltaDegAbs,
        deadzone.toFloat(),
        deadzone + MotionControls.TILT_FULL_SCALE_DEG * 100f / sensitivity,
    )

    private fun feedGyro(
        c: MotionController,
        wx: Float,
        wy: Float,
        wz: Float,
        samples: Int = 80,
        startNs: Long = 1_000_000_000L,
        stepNs: Long = step,
    ) {
        for (i in 0 until samples) c.onGyro(wx, wy, wz, startNs + i * stepNs)
    }

    /** Device-frame planar vector that maps to logical (lx, ly) under [turns]. */
    private fun deviceForLogical(lx: Float, ly: Float, turns: Int): Pair<Float, Float> {
        val inverse = (4 - MotionControls.normalizeTurns(turns)) % 4
        return MotionControls.mapX(lx, ly, inverse) to MotionControls.mapY(lx, ly, inverse)
    }

    /**
     * Feed a gyroscope angular velocity expressed in logical screen axes: lx = pitch about
     * logical screen right (+ tilts top toward player), ly = yaw about logical screen up
     * (negative = right turn). lz (twist about the screen normal) is not rotated.
     */
    private fun onLogicalGyro(c: MotionController, lx: Float, ly: Float, lz: Float, timeNs: Long) {
        val (dx, dy) = deviceForLogical(lx, ly, c.contentTurns)
        c.onGyro(dx, dy, lz, timeNs)
    }

    private fun feedLogicalGyro(
        c: MotionController,
        lx: Float,
        ly: Float,
        lz: Float = 0f,
        samples: Int = 80,
        startNs: Long = 1_000_000_000L,
        stepNs: Long = step,
    ) {
        for (i in 0 until samples) onLogicalGyro(c, lx, ly, lz, startNs + i * stepNs)
    }

    /** Gravity vector in logical axes for a clockwise roll of [rollDeg] (right positive). */
    private fun gravityAtRoll(rollDeg: Float): Triple<Float, Float, Float> {
        val r = Math.toRadians(rollDeg.toDouble())
        return Triple((-g * sin(r)).toFloat(), (g * cos(r)).toFloat(), 0f)
    }

    private fun feedLogicalAccel(
        c: MotionController,
        lx: Float,
        ly: Float,
        lz: Float,
        startNs: Long,
        samples: Int,
        stepNs: Long = step,
    ) {
        val (dx, dy) = deviceForLogical(lx, ly, c.contentTurns)
        for (i in 0 until samples) c.onAccel(dx, dy, lz, startNs + i * stepNs)
    }

    private fun settleTilt(c: MotionController, rollDeg: Float, startNs: Long = 1_000_000_000L, samples: Int = 120) {
        val (lx, ly, lz) = gravityAtRoll(rollDeg)
        feedLogicalAccel(c, lx, ly, lz, startNs, samples)
    }

    // ---- axis mapping ----

    @Test fun mapDeviceAxesToLogicalAcrossTurns() {
        val x = 1.3f
        val y = -2.4f
        val expected = listOf(
            0 to (1.3f to -2.4f),
            1 to (2.4f to 1.3f),
            2 to (-1.3f to 2.4f),
            3 to (-2.4f to -1.3f),
        )
        for ((turns, want) in expected) {
            val lx = MotionControls.mapX(x, y, turns)
            val ly = MotionControls.mapY(x, y, turns)
            assertEquals("turns=$turns x", want.first, lx, 0f)
            assertEquals("turns=$turns y", want.second, ly, 0f)
            // Rotation preserves vector length.
            assertEquals(sqrt(1.3f * 1.3f + 2.4f * 2.4f), sqrt(lx * lx + ly * ly), 1e-4f)
        }
        // Normalization of negative and out-of-range turns.
        assertEquals(MotionControls.mapX(x, y, 3), MotionControls.mapX(x, y, -1), 0f)
        assertEquals(MotionControls.mapY(x, y, 1), MotionControls.mapY(x, y, 5), 0f)
        assertEquals(MotionControls.mapX(x, y, 0), MotionControls.mapX(x, y, 4), 0f)
        // Forward then inverse mapping is the identity on every side.
        for (turns in 0..3) {
            val lx = MotionControls.mapX(x, y, turns)
            val ly = MotionControls.mapY(x, y, turns)
            val (dx, dy) = deviceForLogical(lx, ly, turns)
            assertEquals(x, dx, 1e-5f)
            assertEquals(y, dy, 1e-5f)
            assertEquals(lx, MotionControls.mapX(dx, dy, turns), 1e-5f)
            assertEquals(ly, MotionControls.mapY(dx, dy, turns), 1e-5f)
        }
    }

    @Test fun mapMatchesTouchpadStageInsetsConventionForLandscape() {
        // contentTurns=1: logical right is physical bottom, logical up is physical right.
        assertEquals(1f, MotionControls.mapX(0f, -1f, 1), 0f)
        assertEquals(1f, MotionControls.mapY(1f, 0f, 1), 0f)
        // contentTurns=3 is the opposite landscape side: logical right is physical top,
        // logical up is physical left.
        assertEquals(1f, MotionControls.mapX(0f, 1f, 3), 0f)
        assertEquals(1f, MotionControls.mapY(-1f, 0f, 3), 0f)
    }

    // ---- gyro aiming ----

    @Test fun gyroRightTurnAboutLogicalUpAimsRightOnEveryContentRotation() {
        for (turns in 0..3) {
            val rate = 1.3f
            val c = gyroOn()
            c.setContentTurns(turns)
            // Right turn = negative rotation about logical screen-up (-Y).
            feedLogicalGyro(c, 0f, -rate)
            val want = gyroTarget(rate)
            assertTrue("turns=$turns gyroX=${c.gyroX}", c.gyroX > 0.9f * want)
            assertEquals("turns=$turns gyroY", 0f, c.gyroY, 0.01f)

            val left = gyroOn()
            left.setContentTurns(turns)
            feedLogicalGyro(left, 0f, rate)
            assertTrue("turns=$turns left gyroX=${left.gyroX}", left.gyroX < -0.9f * want)
            assertEquals("turns=$turns left gyroY", 0f, left.gyroY, 0.01f)
        }
    }

    @Test fun gyroRawRightTurnVectorsAimRightOnBothLandscapeSides() {
        // Emulator-verified device vectors for the same right turn: contentTurns=1 uses raw
        // gyro (-1.3, 0, 0); contentTurns=3 uses (+1.3, 0, 0).
        val side1 = gyroOn().apply { setContentTurns(1) }
        feedGyro(side1, -1.3f, 0f, 0f)
        val side3 = gyroOn().apply { setContentTurns(3) }
        feedGyro(side3, 1.3f, 0f, 0f)
        val want = gyroTarget(1.3f)
        assertEquals(want, side1.gyroX, 0.01f)
        assertEquals(want, side3.gyroX, 0.01f)
        assertEquals(side1.gyroX, side3.gyroX, 1e-4f)
        assertEquals(0f, side1.gyroY, 0.001f)
        assertEquals(0f, side3.gyroY, 0.001f)

        // Opposite sides of a left turn flip the device axis again.
        val left1 = gyroOn().apply { setContentTurns(1) }
        feedGyro(left1, 1.3f, 0f, 0f)
        val left3 = gyroOn().apply { setContentTurns(3) }
        feedGyro(left3, -1.3f, 0f, 0f)
        assertEquals(-want, left1.gyroX, 0.01f)
        assertEquals(-want, left3.gyroX, 0.01f)
    }

    @Test fun gyroTwistAboutScreenNormalIsIgnoredInUprightHold() {
        for (turns in 0..3) {
            val c = gyroOn()
            c.setContentTurns(turns)
            // Pure wz doorknob twist: v1 assumes the upright gamepad hold, so it must not aim.
            feedGyro(c, 0f, 0f, 5f)
            assertEquals("turns=$turns gyroX", 0f, c.gyroX, 0f)
            assertEquals("turns=$turns gyroY", 0f, c.gyroY, 0f)
            // Combining twist with a real turn only uses the up-projected yaw.
            val mixed = gyroOn()
            mixed.setContentTurns(turns)
            feedLogicalGyro(mixed, 0f, -1.3f, lz = 4f)
            assertEquals(gyroTarget(1.3f), mixed.gyroX, 0.01f)
            assertEquals(0f, mixed.gyroY, 0.001f)
        }
    }

    @Test fun gyroPitchMapsThroughEachContentRotation() {
        for (turns in 0..3) {
            val c = gyroOn()
            c.setContentTurns(turns)
            // Positive logical-X angular rate tilts the top edge toward the player -> aim down
            // (positive right-stick Y, matching GamepadView's touch-local / HID signs).
            val (dx, dy) = deviceForLogical(1.3f, 0f, turns)
            feedGyro(c, dx, dy, 0f)
            assertTrue("turns=$turns gyroY=${c.gyroY}", c.gyroY > 0.45f)
            assertEquals("turns=$turns gyroX", 0f, c.gyroX, 0.01f)
            // Negative logical-X rate (top edge away) aims up (negative stick Y).
            val (ux, uy) = deviceForLogical(-1.3f, 0f, turns)
            val up = gyroOn()
            up.setContentTurns(turns)
            feedGyro(up, ux, uy, 0f)
            assertTrue("turns=$turns up gyroY=${up.gyroY}", up.gyroY < -0.45f)
            assertEquals("turns=$turns up gyroX", 0f, up.gyroX, 0.01f)
        }
    }

    @Test fun sameUserGestureOnBothLandscapeSidesGivesSameOutput() {
        // Side 1 (contentTurns=1) and side 3 (contentTurns=3) are 180 degrees apart on the
        // panel. The same gesture in the user's frame produces device gyro vectors that are
        // negated in device X/Y; stage mapping must make aim/steering identical.
        val side1 = MotionController(MotionConfig(gyroAim = true, tiltSteer = true))
        val side3 = MotionController(MotionConfig(gyroAim = true, tiltSteer = true))
        side1.setContentTurns(1)
        side3.setContentTurns(3)
        // Goal logical rates: yaw right (-2.0 about logical up) and pitch +0.8 about logical X.
        val (gx1, gy1) = deviceForLogical(0.8f, -2.0f, 1)
        val (gx3, gy3) = deviceForLogical(0.8f, -2.0f, 3)
        assertEquals(-gx1, gx3, 1e-5f)
        assertEquals(-gy1, gy3, 1e-5f)
        feedGyro(side1, gx1, gy1, 0f, samples = 80)
        feedGyro(side3, gx3, gy3, 0f, samples = 80)
        assertEquals(side1.gyroX, side3.gyroX, 0.001f)
        assertEquals(side1.gyroY, side3.gyroY, 0.001f)
        assertTrue(side1.gyroX > 0.5f)
        assertTrue(side1.gyroY > 0.2f)

        // Tilt: same physical right-roll gesture held on both sides (logical gravity vector is
        // identical; device vector flips X/Y for side 3).
        fun accel(controller: MotionController, lx: Float, ly: Float, t: Long) {
            val (dx, dy) = deviceForLogical(lx, ly, controller.contentTurns)
            controller.onAccel(dx, dy, 0f, t)
        }
        val (lx, ly, _) = gravityAtRoll(0f)
        accel(side1, lx, ly, 1_000_000_000L)
        accel(side3, lx, ly, 1_000_000_000L)
        val (rx, ry, _) = gravityAtRoll(18f)
        for (i in 1..120) {
            val t = 1_000_000_000L + i * step
            accel(side1, rx, ry, t)
            accel(side3, rx, ry, t)
        }
        assertEquals(tiltTarget(18f), side1.tiltX, 0.02f)
        assertEquals(side1.tiltX, side3.tiltX, 0.001f)
        assertTrue(side1.tiltX > 0.3f)
    }

    @Test fun gyroDeadzoneTreatsSmallRatesAsStill() {
        val c = gyroOn()
        feedGyro(c, 0f, 0f, 0f)
        assertEquals(0f, c.gyroX, 0f)
        assertEquals(0f, c.gyroY, 0f)
        // Below the 0.02 rad/s rest deadzone on both axes.
        feedLogicalGyro(c, 0.015f, -0.019f, startNs = 3_000_000_000L)
        assertEquals(0f, c.gyroX, 0f)
        assertEquals(0f, c.gyroY, 0f)
        // Pitch inside deadzone mixed with a large yaw only moves the yaw axis.
        val mixed = gyroOn()
        feedLogicalGyro(mixed, 0.01f, -1.3f)
        assertEquals(0f, mixed.gyroY, 0f)
        assertTrue(mixed.gyroX > 0.45f)
    }

    @Test fun gyroFullScaleSensitivityAndDeadzoneShape() {
        // Rate that yields 0.5 at 100% sensitivity: deadzone + half the usable span.
        val rate = MotionControls.GYRO_DEADZONE_RAD_S +
            0.5f * (MotionControls.GYRO_FULL_SCALE_RAD_S - MotionControls.GYRO_DEADZONE_RAD_S)
        for ((sens, want) in listOf(50 to 0.25f, 100 to 0.5f, 200 to 1.0f)) {
            val c = gyroOn(sens)
            feedLogicalGyro(c, 0f, -rate)
            assertEquals("sens=$sens", want, c.gyroX, 0.01f)
        }
        // Sensitivity scales the full-scale input: 20% never caps output at 0.2; a big turn
        // reaches a large deflection. (Old multiply-by-sensitivity would cap at 0.2.)
        val low = gyroOn(20)
        feedLogicalGyro(low, 0f, -10f)
        assertEquals(gyroTarget(10f, 20), low.gyroX, 0.01f)
        assertTrue("20% must not be capped at 0.2: ${low.gyroX}", low.gyroX > 0.5f)
        // 300% saturates at a smaller turn than 100%.
        val high = gyroOn(300)
        feedLogicalGyro(high, 0f, -1.0f)
        val normal = gyroOn(100)
        feedLogicalGyro(normal, 0f, -1.0f)
        assertEquals(1f, high.gyroX, 0.01f)
        assertEquals(gyroTarget(1.0f, 100), normal.gyroX, 0.01f)
        assertTrue(high.gyroX > normal.gyroX + 0.4f)
        // Exact full-scale rate at 100% sensitivity reaches 1.
        val full = gyroOn(100)
        feedLogicalGyro(full, 0f, -MotionControls.GYRO_FULL_SCALE_RAD_S)
        assertEquals(1f, full.gyroX, 0.01f)
    }

    @Test fun gyroClampKeepsUnitCircleAndHonorsLimits() {
        val c = gyroOn(300)
        // Both aim axes driven hard past their range: (pitch +8 -> down, yaw right 8 -> right).
        feedLogicalGyro(c, 8f, -8f)
        assertTrue(c.gyroX <= 1f && c.gyroX >= -1f)
        assertTrue(c.gyroY <= 1f && c.gyroY >= -1f)
        assertTrue("magnitude must stay in unit circle", hypot(c.gyroX, c.gyroY) <= 1.001f)

        val onlyX = gyroOn(300)
        feedLogicalGyro(onlyX, 0f, -8f)
        assertEquals(1f, onlyX.gyroX, 0.001f)
        assertEquals(0f, onlyX.gyroY, 0.001f)

        val onlyY = gyroOn(300)
        feedLogicalGyro(onlyY, -8f, 0f)
        assertEquals(-1f, onlyY.gyroY, 0.001f)
        assertEquals(0f, onlyY.gyroX, 0.001f)
    }

    @Test fun gyroInvertYFlipsOnlyVerticalAim() {
        val normal = gyroOn(100, invertY = false)
        val inverted = gyroOn(100, invertY = true)
        // Top away (pitch -1.3) + right turn (-0.6 about up).
        feedLogicalGyro(normal, -1.3f, -0.6f)
        feedLogicalGyro(inverted, -1.3f, -0.6f)
        assertTrue(normal.gyroY < -0.4f)
        assertTrue(inverted.gyroY > 0.4f)
        assertEquals(-normal.gyroY, inverted.gyroY, 0.001f)
        assertEquals(normal.gyroX, inverted.gyroX, 0.001f)
        assertTrue(normal.gyroX > 0.2f)
    }

    @Test fun gyroLowPassIsFrameRateIndependent() {
        val rate = 2.0f
        val results = listOf(20_000_000L, 10_000_000L, 5_000_000L, 2_000_000L).map { stepNs ->
            val c = gyroOn()
            val start = 2_000_000_000L
            val totalNs = 500_000_000L
            val n = (totalNs / stepNs).toInt()
            for (i in 0..n) onLogicalGyro(c, 0f, -rate, 0f, start + i * stepNs)
            c.gyroX
        }
        val reference = results[0]
        assertEquals(gyroTarget(rate), reference, 0.01f)
        for (r in results.drop(1)) {
            assertEquals("frame-rate independent low-pass", reference, r, 0.005f)
        }
    }

    @Test fun gyroLowPassTimeConstantMatchesSpec() {
        // Step response after one time constant reaches 1 - 1/e (~63.2%) of target. The first
        // sample only seeds the timestamp, so 16 samples at 1 ms span 15 ms of filtering.
        val c = gyroOn()
        val tauMs = (MotionControls.GYRO_TAU_S * 1000f).toInt()
        assertEquals(15, tauMs)
        val rate = MotionControls.GYRO_DEADZONE_RAD_S +
            0.5f * (MotionControls.GYRO_FULL_SCALE_RAD_S - MotionControls.GYRO_DEADZONE_RAD_S)
        val start = 5_000_000_000L
        val stepNs = 1_000_000L
        for (i in 0..tauMs) onLogicalGyro(c, 0f, -rate, 0f, start + i * stepNs)
        val expected = 0.5f * (1f - exp(-1f))
        assertEquals("one-time-constant response", expected, c.gyroX, 0.02f)
        val first = c.gyroX
        val far = start + tauMs * stepNs
        for (i in 1..100) onLogicalGyro(c, 0f, -rate, 0f, far + i * stepNs)
        assertTrue(c.gyroX > first)
        assertTrue("gyro settled=${c.gyroX}", c.gyroX > 0.48f && c.gyroX <= 0.5f)
    }

    @Test fun gyroNoDriftWhenStillAfterMotion() {
        val c = gyroOn()
        feedLogicalGyro(c, 0f, -2.0f, samples = 30)
        assertTrue(c.gyroX > 0.6f)
        // Stop moving: zero input must decay to rest.
        val start = 5_000_000_000L
        feedLogicalGyro(c, 0f, 0f, samples = 120, startNs = start)
        assertTrue("still gyro=${c.gyroX}", abs(c.gyroX) < 0.005f)
        assertEquals(0f, c.gyroY, 0.005f)
    }

    @Test fun gyroDisabledOutputsZeroAndReenableStartsClean() {
        val disabled = MotionController(MotionConfig(gyroAim = false))
        feedLogicalGyro(disabled, 0f, -5f)
        assertEquals(0f, disabled.gyroX, 0f)
        assertEquals(0f, disabled.gyroY, 0f)

        val c = gyroOn()
        feedLogicalGyro(c, 0f, -2.0f, samples = 30)
        assertTrue(c.gyroX > 0.6f)
        c.setConfig(c.config.copy(gyroAim = false, tiltSteer = true))
        assertEquals(0f, c.gyroX, 0f)
        assertEquals(0f, c.gyroY, 0f)
        feedLogicalGyro(c, 0f, -2.0f, startNs = 6_000_000_000L)
        assertEquals(0f, c.gyroX, 0f)

        c.setConfig(c.config.copy(gyroAim = true))
        assertEquals(0f, c.gyroX, 0f)
        feedLogicalGyro(c, 0f, -2.0f, samples = 2, startNs = 7_000_000_000L)
        assertTrue(c.gyroX > 0f)
        assertTrue(c.gyroX < 0.8f) // restarted from zero, not stale full output
    }

    @Test fun gyroNonFiniteSamplesAreZeroSafeAndRecover() {
        val c = gyroOn()
        feedLogicalGyro(c, 0f, -2.0f, samples = 20)
        assertTrue(c.gyroX > 0.6f)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            c.onGyro(bad, 0f, 0f, 8_000_000_000L)
            assertTrue(c.gyroX.isFinite() && c.gyroY.isFinite())
            assertEquals(0f, c.gyroX, 0f)
            assertEquals(0f, c.gyroY, 0f)
        }
        c.onGyro(0f, Float.NaN, 0f, 9_000_000_000L)
        assertEquals(0f, c.gyroX, 0f)
        // Valid samples afterwards recover normally.
        feedLogicalGyro(c, 0f, -2.0f, samples = 80, startNs = 10_000_000_000L)
        assertTrue(c.gyroX > 0.6f)
        assertTrue(c.gyroX.isFinite())
    }

    @Test fun gyroEqualAndOutOfOrderTimestampsAreDropped() {
        val c = gyroOn()
        val t0 = 1_000_000_000L
        onLogicalGyro(c, 0f, -2.0f, 0f, t0) // seeds timestamp only
        assertEquals(0f, c.gyroX, 0f)
        onLogicalGyro(c, 0f, -2.0f, 0f, t0 + step)
        val advanced = c.gyroX
        assertTrue(advanced > 0f)
        // Duplicate timestamp is dropped without advancing the filter.
        repeat(5) { onLogicalGyro(c, 0f, -2.0f, 0f, t0 + step) }
        assertEquals(advanced, c.gyroX, 1e-6f)
        // Out-of-order timestamp is dropped and does not rewind the clock.
        onLogicalGyro(c, 0f, -2.0f, 0f, t0)
        onLogicalGyro(c, 0f, -2.0f, 0f, t0 + step / 2)
        assertEquals(advanced, c.gyroX, 1e-6f)
        // Next valid sample continues from the last accepted timestamp.
        onLogicalGyro(c, 0f, -2.0f, 0f, t0 + 2 * step)
        assertTrue(c.gyroX > advanced)
    }

    @Test fun gyroDtIsClampedForLongGaps() {
        val c = gyroOn()
        val t0 = 1_000_000_000L
        onLogicalGyro(c, 0f, -2.0f, 0f, t0)
        // Huge gap is clamped to MAX_DT_S (50 ms).
        onLogicalGyro(c, 0f, -2.0f, 0f, t0 + 5_000_000_000L)
        val withGap = c.gyroX
        val reference = gyroOn()
        onLogicalGyro(reference, 0f, -2.0f, 0f, t0)
        onLogicalGyro(reference, 0f, -2.0f, 0f, t0 + (MotionControls.MAX_DT_S * 1e9f).toLong())
        assertEquals(reference.gyroX, withGap, 1e-4f)
        // Target 0.767 * (1 - exp(-50 ms / 15 ms)) = 0.740.
        val expected = gyroTarget(2.0f) * (1f - exp(-MotionControls.MAX_DT_S / MotionControls.GYRO_TAU_S))
        assertEquals(expected, withGap, 0.01f)
    }

    // ---- tilt steering ----

    @Test fun tiltNeutralCalibrationIsZeroAtAnyHold() {
        val c = tiltOn()
        // Arbitrary tilted hold: non-zero logical X, Y and Z components of gravity (in-plane
        // magnitude hypot(3, 9) = 9.49 >= 2).
        val lx = 3.0f
        val ly = 9.0f
        val lz = 2.0f
        c.onAccel(lx, ly, lz, 1_000_000_000L)
        assertTrue(c.tiltCalibrated)
        assertEquals(0f, c.tiltX, 0f)
        // Holding the same attitude keeps steering exactly zero.
        for (i in 1..100) c.onAccel(lx, ly, lz, 1_000_000_000L + i * step)
        assertEquals(0f, c.tiltX, 1e-5f)
    }

    @Test fun tiltRollDeltaFromTiltedNeutralSteersRight() {
        val c = tiltOn()
        val radius = hypot(3.0, 9.0).toFloat()
        // Neutral roll from the arbitrary hold above: atan2(-3, 9) = -18.435 deg.
        c.onAccel(3f, 9f, 2f, 1_000_000_000L)
        val neutralDeg = Math.toDegrees(atan2(-3.0, 9.0)).toFloat()
        // Roll +12 degrees clockwise (right) from neutral, preserving z and in-plane radius.
        val targetRoll = neutralDeg + 12f
        val r = Math.toRadians(targetRoll.toDouble())
        val lx = (-radius * sin(r)).toFloat()
        val ly = (radius * cos(r)).toFloat()
        for (i in 1..120) c.onAccel(lx, ly, 2f, 1_000_000_000L + i * step)
        assertEquals(tiltTarget(12f), c.tiltX, 0.02f)
    }

    @Test fun tiltSignsLeftRightAndMagnitudeAcrossStageRotation() {
        for (turns in 0..3) {
            val want = tiltTarget(15f)
            val right = tiltOn()
            right.setContentTurns(turns)
            settleTilt(right, 0f, samples = 1)
            settleTilt(right, 15f, startNs = 1_100_000_000L, samples = 120)
            assertEquals("turns=$turns right", want, right.tiltX, 0.02f)

            val left = tiltOn()
            left.setContentTurns(turns)
            settleTilt(left, 0f, samples = 1)
            settleTilt(left, -15f, startNs = 1_100_000_000L, samples = 120)
            assertEquals("turns=$turns left", -want, left.tiltX, 0.02f)
        }
    }

    @Test fun tiltDeadzoneInDegreesIsZeroAtAndInsideBoundary() {
        for (angle in listOf(0f, 4f, 5f, -4f, -5f)) {
            val c = tiltOn(deadzone = 5)
            settleTilt(c, 0f, samples = 1)
            settleTilt(c, angle, startNs = 1_100_000_000L, samples = 80)
            assertEquals("angle=$angle", 0f, c.tiltX, 1e-4f)
        }
        // Just beyond the deadzone steers in the right direction.
        val want = tiltTarget(6f)
        val right = tiltOn(deadzone = 5)
        settleTilt(right, 0f, samples = 1)
        settleTilt(right, 6f, startNs = 1_100_000_000L, samples = 120)
        assertTrue(right.tiltX > 0.015f)
        assertEquals(want, right.tiltX, 0.005f)

        val left = tiltOn(deadzone = 5)
        settleTilt(left, 0f, samples = 1)
        settleTilt(left, -6f, startNs = 1_100_000_000L, samples = 120)
        assertTrue(left.tiltX < -0.015f)
        assertEquals(-want, left.tiltX, 0.005f)
    }

    @Test fun tiltCustomDeadzoneIsRespected() {
        val c = tiltOn(deadzone = 12)
        settleTilt(c, 0f, samples = 1)
        settleTilt(c, 10f, startNs = 1_100_000_000L, samples = 80)
        assertEquals(0f, c.tiltX, 1e-4f)
        settleTilt(c, 14f, startNs = 3_000_000_000L, samples = 120)
        assertEquals(tiltTarget(14f, deadzone = 12), c.tiltX, 0.01f)
    }

    @Test fun tiltSensitivityScalesFullScaleAndClamps() {
        // At 100%: delta 20 deg beyond a 5 deg deadzone is 15/35 of full-scale.
        val normal = tiltOn(100)
        settleTilt(normal, 0f, samples = 1)
        settleTilt(normal, 20f, startNs = 1_100_000_000L, samples = 140)
        assertEquals(15f / 35f, normal.tiltX, 0.01f)

        // 50%: the span beyond the deadzone doubles to 70 deg (15/70).
        val slow = tiltOn(50)
        settleTilt(slow, 0f, samples = 1)
        settleTilt(slow, 20f, startNs = 1_100_000_000L, samples = 200)
        assertEquals(15f / 70f, slow.tiltX, 0.01f)
        assertTrue(slow.tiltX < normal.tiltX)

        // 20%: must NOT be capped at 0.2; a large 120 deg delta reaches > 0.5.
        val lowSens = tiltOn(20)
        settleTilt(lowSens, 0f, samples = 1)
        settleTilt(lowSens, 120f, startNs = 1_100_000_000L, samples = 200)
        assertEquals(tiltTarget(120f, 5, 20), lowSens.tiltX, 0.02f)
        assertTrue("20% tilt=${lowSens.tiltX}", lowSens.tiltX > 0.5f)

        // 300%: the span beyond the deadzone shrinks to ~11.67 deg, saturating earlier than 100%.
        val high = tiltOn(300)
        settleTilt(high, 0f, samples = 1)
        settleTilt(high, 25f, startNs = 1_100_000_000L, samples = 140)
        assertEquals(1f, high.tiltX, 0.01f)
        val normal25 = tiltOn(100)
        settleTilt(normal25, 0f, samples = 1)
        settleTilt(normal25, 25f, startNs = 1_100_000_000L, samples = 140)
        assertEquals(tiltTarget(25f, 5, 100), normal25.tiltX, 0.01f)
        assertTrue(high.tiltX > normal25.tiltX + 0.4f)

        // Extreme deadzone + high sensitivity must still steer beyond the deadzone (the usable
        // span is measured beyond the deadzone, never swallowed by it).
        val tight = tiltOn(sensitivity = 300, deadzone = 20)
        settleTilt(tight, 0f, samples = 1)
        settleTilt(tight, 20f, startNs = 1_100_000_000L, samples = 80)
        assertEquals(0f, tight.tiltX, 1e-4f)
        settleTilt(tight, 30f, startNs = 3_000_000_000L, samples = 140)
        assertEquals(tiltTarget(30f, 20, 300), tight.tiltX, 0.01f)
        assertTrue("deadzone=20 sens=300 tilt=${tight.tiltX}", tight.tiltX > 0.5f)

        // Hard over-tilt far beyond full scale never exceeds 1.
        val hard = tiltOn(300)
        settleTilt(hard, 0f, samples = 1)
        settleTilt(hard, 70f, startNs = 1_100_000_000L, samples = 160)
        assertEquals(1f, hard.tiltX, 0.001f)
    }

    @Test fun tiltLowPassIsFrameRateIndependent() {
        val results = listOf(20_000_000L, 10_000_000L, 5_000_000L).map { stepNs ->
            val c = tiltOn()
            val start = 2_000_000_000L
            settleTilt(c, 0f, startNs = start, samples = 1)
            val totalNs = 600_000_000L
            val n = (totalNs / stepNs).toInt()
            val (lx, ly, lz) = gravityAtRoll(20f)
            val (dx, dy) = deviceForLogical(lx, ly, 0)
            for (i in 0..n) c.onAccel(dx, dy, lz, start + 20_000_000L + i * stepNs)
            c.tiltX
        }
        val reference = results[0]
        val want = tiltTarget(20f)
        assertEquals(want, reference, 0.02f)
        for (r in results.drop(1)) {
            assertEquals("frame-rate independent tilt smoothing", reference, r, 0.01f)
        }
    }

    @Test fun tiltNeutralNotBiasedByFlatHoldHistory() {
        val c = tiltOn()
        // Enter with the phone lying nearly flat: in-plane gravity is below the gate, so the
        // neutral cannot be captured and the flat-hold gravity history must be dropped.
        for (i in 0 until 20) c.onAccel(0.8f, 0.6f, 9.7f, 1_000_000_000L + i * step)
        assertFalse(c.tiltCalibrated)
        assertEquals(0f, c.tiltX, 0f)

        // Lift to a comfortable 30-degree hold: the very first well-conditioned upright sample
        // must seed the filter directly and capture the true neutral, not a blended flat+upright
        // direction (which used to latch ~14 degrees off and leave a permanent offset).
        val (nx, ny, nz) = gravityAtRoll(30f)
        c.onAccel(nx, ny, nz, 1_500_000_000L)
        assertTrue(c.tiltCalibrated)
        val neutralDeg = Math.toDegrees(atan2(-nx.toDouble(), ny.toDouble())).toFloat()
        assertEquals(30f, neutralDeg, 0.1f)
        assertEquals(0f, c.tiltX, 0f)
        for (i in 1..100) c.onAccel(nx, ny, nz, 1_500_000_000L + i * step)
        assertEquals(0f, c.tiltX, 1e-4f)

        // Rolling +15 degrees from that neutral steers by the full 15-degree delta.
        val (tx, ty, tz) = gravityAtRoll(45f)
        for (i in 1..140) c.onAccel(tx, ty, tz, 4_000_000_000L + i * step)
        assertEquals(tiltTarget(15f), c.tiltX, 0.02f)
    }

    @Test fun tiltFlatHoldGateDecaysSteeringAndSkipsCalibration() {
        val c = tiltOn()
        settleTilt(c, 0f, samples = 1)
        settleTilt(c, 15f, startNs = 1_100_000_000L, samples = 100)
        assertTrue(c.tiltX > 0.2f)
        // Flat on a table: gravity is along the screen normal (in-plane < 2 m/s²). Output
        // must decay to zero and the neutral must not be replaced by a flat reading.
        feedLogicalAccel(c, 0f, 0f, g, startNs = 4_000_000_000L, samples = 160)
        assertTrue("flat tilt=${c.tiltX}", abs(c.tiltX) < 0.005f)
        assertTrue(c.tiltCalibrated)
        // Returning upright with the original 15 degree roll steers right again.
        settleTilt(c, 15f, startNs = 8_000_000_000L, samples = 140)
        assertEquals(tiltTarget(15f), c.tiltX, 0.02f)

        // A session that starts flat never calibrates and outputs zero.
        val flatStart = tiltOn()
        feedLogicalAccel(flatStart, 0f, 0f, g, startNs = 1_000_000_000L, samples = 100)
        assertFalse(flatStart.tiltCalibrated)
        assertEquals(0f, flatStart.tiltX, 0f)
        // Standing upright lets it calibrate.
        settleTilt(flatStart, 0f, startNs = 4_000_000_000L, samples = 1)
        assertTrue(flatStart.tiltCalibrated)
        assertEquals(0f, flatStart.tiltX, 0f)
    }

    @Test fun tiltIsZeroForPitchOnlyChanges() {
        // Neutral upright: gravity along logical +Y.
        val c = tiltOn()
        c.onAccel(0f, g, 0f, 1_000_000_000L)
        assertEquals(0f, c.tiltX, 0f)
        // Pitch the phone forward/back around logical X: gravity shifts from Y to Z, X stays 0.
        for (i in 1..100) c.onAccel(0f, 8f, -5.5f, 1_000_000_000L + i * step)
        assertEquals(0f, c.tiltX, 1e-5f)
    }

    @Test fun tiltIgnoresFreeFallAndNonFiniteSamples() {
        val c = tiltOn()
        settleTilt(c, 0f, samples = 1)
        settleTilt(c, 15f, startNs = 1_100_000_000L, samples = 80)
        assertTrue(c.tiltX > 0.2f)
        // Free fall: near-zero gravity magnitude gives no reliable roll.
        c.onAccel(0.01f, 0.02f, 0.0f, 3_000_000_000L)
        assertEquals(0f, c.tiltX, 0f)
        // Non-finite sample: zero-safe, stays finite, calibration survives.
        c.onAccel(Float.NaN, 9f, 0f, 3_100_000_000L)
        assertEquals(0f, c.tiltX, 0f)
        assertTrue(c.tiltX.isFinite())
        assertTrue(c.tiltCalibrated)
        c.onAccel(9f, Float.POSITIVE_INFINITY, 0f, 3_200_000_000L)
        assertTrue(c.tiltX.isFinite())
        // Recovery with a valid tilted sample steers again (neutral still the original 0 deg).
        settleTilt(c, 15f, startNs = 4_000_000_000L, samples = 160)
        assertTrue(c.tiltX > 0.2f)
    }

    @Test fun tiltRecenterCapturesCurrentHoldAsNeutral() {
        val c = tiltOn()
        settleTilt(c, 0f, samples = 1)
        settleTilt(c, 15f, startNs = 1_100_000_000L, samples = 100)
        assertEquals(tiltTarget(15f), c.tiltX, 0.02f)

        c.recenter()
        assertFalse(c.tiltCalibrated)
        assertEquals(0f, c.tiltX, 0f)
        // Next sample at the new hold becomes neutral and reads zero.
        settleTilt(c, 15f, startNs = 4_000_000_000L, samples = 1)
        assertTrue(c.tiltCalibrated)
        assertEquals(0f, c.tiltX, 1e-4f)
        settleTilt(c, 15f, startNs = 4_100_000_000L, samples = 60)
        assertEquals(0f, c.tiltX, 1e-4f)
        // +12 degrees from the re-centered neutral steers right as usual.
        settleTilt(c, 27f, startNs = 5_000_000_000L, samples = 120)
        assertEquals(tiltTarget(12f), c.tiltX, 0.02f)
    }

    @Test fun resetTiltCalibrationAliasAndResetClearAllState() {
        val c = MotionController(MotionConfig(gyroAim = true, tiltSteer = true))
        c.setContentTurns(1)
        feedLogicalGyro(c, 0f, -2.0f, samples = 80, startNs = 1_000_000_000L)
        settleTilt(c, 0f, startNs = 1_000_000_000L, samples = 1)
        settleTilt(c, 15f, startNs = 1_100_000_000L, samples = 100)
        assertTrue(c.gyroX > 0.6f)
        assertTrue(c.tiltX > 0.25f)

        c.resetTiltCalibration()
        assertFalse(c.tiltCalibrated)
        assertEquals(0f, c.tiltX, 0f)
        // Gyro state is untouched by a tilt recenter.
        assertTrue(c.gyroX > 0.6f)

        c.reset()
        assertEquals(0f, c.gyroX, 0f)
        assertEquals(0f, c.gyroY, 0f)
        assertEquals(0f, c.tiltX, 0f)
        assertFalse(c.tiltCalibrated)
        assertEquals(1, c.contentTurns)
        assertTrue(c.config.gyroAim && c.config.tiltSteer)

        // Next accel sample recalibrates neutral; gyro restarts from zero (first sample seeds).
        settleTilt(c, 20f, startNs = 8_000_000_000L, samples = 1)
        assertTrue(c.tiltCalibrated)
        assertEquals(0f, c.tiltX, 0f)
        feedLogicalGyro(c, 0f, -2.0f, samples = 2, startNs = 8_000_000_000L)
        assertTrue(c.gyroX > 0f && c.gyroX < 0.95f)
    }

    @Test fun tiltDisabledOutputsZeroAndEnablingRecalibrates() {
        val off = MotionController(MotionConfig(tiltSteer = false))
        settleTilt(off, 20f, samples = 80)
        assertEquals(0f, off.tiltX, 0f)

        val c = tiltOn()
        settleTilt(c, 0f, samples = 1)
        settleTilt(c, 20f, startNs = 1_100_000_000L, samples = 100)
        assertEquals(15f / 35f, c.tiltX, 0.02f)
        c.setConfig(c.config.copy(tiltSteer = false))
        assertEquals(0f, c.tiltX, 0f)
        assertFalse(c.tiltCalibrated)
        settleTilt(c, 20f, startNs = 4_000_000_000L, samples = 20)
        assertEquals(0f, c.tiltX, 0f)

        // Re-enable: first valid sample is the new neutral (20 degrees), so output stays zero.
        c.setConfig(c.config.copy(tiltSteer = true))
        settleTilt(c, 20f, startNs = 5_000_000_000L, samples = 1)
        assertTrue(c.tiltCalibrated)
        assertEquals(0f, c.tiltX, 0f)
        settleTilt(c, 20f, startNs = 5_100_000_000L, samples = 60)
        assertEquals(0f, c.tiltX, 1e-4f)
        settleTilt(c, 32f, startNs = 6_000_000_000L, samples = 120)
        assertEquals(tiltTarget(12f), c.tiltX, 0.02f)
        assertTrue(c.tiltX > 0.15f)
    }

    @Test fun tiltDuplicateAndOutOfOrderSamplesAreDropped() {
        val c = tiltOn()
        val t0 = 1_000_000_000L
        settleTilt(c, 0f, startNs = t0, samples = 1)
        val (lx, ly, lz) = gravityAtRoll(15f)
        val (dx, dy) = deviceForLogical(lx, ly, 0)
        // Duplicate timestamp of the calibration sample: dropped, no steering advance.
        c.onAccel(dx, dy, lz, t0)
        assertEquals(0f, c.tiltX, 0f)
        var t = t0
        for (i in 1..60) {
            t = t0 + i * step
            c.onAccel(dx, dy, lz, t)
        }
        val advanced = c.tiltX
        assertTrue(advanced > 0.1f)
        // Duplicate and out-of-order timestamps leave state untouched.
        c.onAccel(dx, dy, lz, t)
        c.onAccel(dx, dy, lz, t0)
        c.onAccel(dx, dy, lz, t - 1)
        assertEquals(advanced, c.tiltX, 1e-6f)
        // A fresh later timestamp resumes the filter (stronger roll -> output grows).
        val (lx2, ly2, _) = gravityAtRoll(25f)
        val (dx2, dy2) = deviceForLogical(lx2, ly2, 0)
        c.onAccel(dx2, dy2, lz, t + step)
        assertTrue(c.tiltX > advanced + 0.005f)
    }

    @Test fun tiltReturnsToNeutralWithoutStuckSteer() {
        val c = tiltOn()
        settleTilt(c, 0f, samples = 1)
        settleTilt(c, 20f, startNs = 1_100_000_000L, samples = 120)
        assertTrue(c.tiltX > 0.3f)
        val back = 5_000_000_000L
        settleTilt(c, 0f, startNs = back, samples = 180)
        assertTrue("tilt=${c.tiltX}", abs(c.tiltX) < 0.005f)
        assertTrue(c.tiltX.isFinite())
    }

    // ---- orientation changes, config coercion, helpers ----

    @Test fun setContentTurnsResetsFiltersAndCalibrationOnlyWhenChanged() {
        val c = MotionController(MotionConfig(gyroAim = true, tiltSteer = true))
        feedLogicalGyro(c, 0f, -2.0f, samples = 80)
        settleTilt(c, 0f, samples = 1)
        settleTilt(c, 15f, startNs = 1_100_000_000L, samples = 100)
        assertTrue(c.gyroX > 0.6f)
        assertTrue(c.tiltX > 0.25f)

        c.setContentTurns(0)
        // Same normalized turns: no reset.
        assertEquals(0, c.contentTurns)
        assertTrue(c.gyroX > 0.6f)
        assertTrue(c.tiltX > 0.25f)

        c.setContentTurns(3)
        assertEquals(3, c.contentTurns)
        assertEquals(0f, c.gyroX, 0f)
        assertEquals(0f, c.tiltX, 0f)
        assertFalse(c.tiltCalibrated)
        c.setContentTurns(-1)
        assertEquals(3, c.contentTurns)

        // After the rotation change, steering signs still follow the new logical frame.
        settleTilt(c, 0f, startNs = 4_000_000_000L, samples = 1)
        settleTilt(c, 15f, startNs = 4_100_000_000L, samples = 120)
        assertEquals(tiltTarget(15f), c.tiltX, 0.02f)
        val (dx, dy) = deviceForLogical(0f, -2.0f, 3)
        feedGyro(c, dx, dy, 0f, samples = 80, startNs = 7_000_000_000L)
        assertTrue(c.gyroX > 0.6f)
    }

    @Test fun configCoercionClampsNumericRangesAndPreservesFlags() {
        val raw = MotionConfig(
            gyroAim = true,
            gyroSensitivity = 999,
            gyroInvertY = true,
            tiltSteer = true,
            tiltSensitivity = -5,
            tiltDeadzone = 99,
        )
        val c = raw.coerced()
        assertEquals(300, c.gyroSensitivity)
        assertEquals(20, c.tiltSensitivity)
        assertEquals(20, c.tiltDeadzone)
        assertTrue(c.gyroAim && c.gyroInvertY && c.tiltSteer)

        val low = MotionConfig(gyroSensitivity = 1, tiltSensitivity = 1, tiltDeadzone = 0).coerced()
        assertEquals(20, low.gyroSensitivity)
        assertEquals(20, low.tiltSensitivity)
        assertEquals(1, low.tiltDeadzone)
        assertFalse(low.gyroAim)
        assertFalse(low.gyroInvertY)
        assertFalse(low.tiltSteer)

        val defaults = MotionConfig()
        assertEquals(100, defaults.gyroSensitivity)
        assertEquals(100, defaults.tiltSensitivity)
        assertEquals(5, defaults.tiltDeadzone)
    }

    @Test fun controllerCoercesConfigAndTracksSensitivityChangesLive() {
        val c = MotionController(MotionConfig(gyroAim = true, gyroSensitivity = 5000))
        assertEquals(300, c.config.gyroSensitivity)
        // 1 rad/s turn: at 300% the effective full scale is 0.867 rad/s, so it saturates.
        feedLogicalGyro(c, 0f, -1.0f, samples = 100)
        assertEquals(1f, c.gyroX, 0.01f)
        // Lowering sensitivity keeps the running filter but converges to the new target.
        c.setConfig(c.config.copy(gyroSensitivity = 100))
        feedLogicalGyro(c, 0f, -1.0f, samples = 200, startNs = 5_000_000_000L)
        assertEquals(gyroTarget(1.0f, 100), c.gyroX, 0.01f)
        // Raising tilt sensitivity live scales its full-scale input too.
        val t = tiltOn(100)
        settleTilt(t, 0f, samples = 1)
        settleTilt(t, 20f, startNs = 1_100_000_000L, samples = 140)
        assertEquals(15f / 35f, t.tiltX, 0.02f)
        t.setConfig(t.config.copy(tiltSensitivity = 50))
        settleTilt(t, 20f, startNs = 4_000_000_000L, samples = 200)
        assertEquals(15f / 70f, t.tiltX, 0.01f)
    }

    @Test fun combineStickIsAdditiveClampedAndFiniteSafe() {
        assertEquals(0.5f, MotionControls.combineStick(0.3f, 0.2f), 0f)
        assertEquals(-0.25f, MotionControls.combineStick(0.25f, -0.5f), 0f)
        assertEquals(1f, MotionControls.combineStick(0.9f, 0.9f), 0f)
        assertEquals(-1f, MotionControls.combineStick(-0.8f, -0.7f), 0f)
        assertEquals(0.4f, MotionControls.combineStick(0f, 0.4f), 0f)
        assertEquals(0.4f, MotionControls.combineStick(0.4f, 0f), 0f)
        assertEquals(0f, MotionControls.combineStick(0f, 0f), 0f)
        // Non-finite physical or motion contributions never leak into the stick value.
        assertEquals(0f, MotionControls.combineStick(Float.NaN, Float.NaN), 0f)
        assertEquals(0.4f, MotionControls.combineStick(Float.NaN, 0.4f), 0f)
        assertEquals(0.4f, MotionControls.combineStick(0.4f, Float.POSITIVE_INFINITY), 0f)
        assertEquals(-0.6f, MotionControls.combineStick(-0.6f, Float.NaN), 0f)
        assertTrue(MotionControls.combineStick(0.5f, 0.5f).isFinite())
    }

    @Test fun shapeAxisAndLowPassAlphaEdgeCases() {
        assertEquals(0f, MotionControls.shapeAxis(0f, 0.02f, 2.6f), 0f)
        assertEquals(0f, MotionControls.shapeAxis(0.02f, 0.02f, 2.6f), 0f)
        assertEquals(0f, MotionControls.shapeAxis(-0.02f, 0.02f, 2.6f), 0f)
        assertEquals(0.5f, MotionControls.shapeAxis((0.02f + 2.6f) * 0.5f, 0.02f, 2.6f), 1e-4f)
        assertEquals(-0.5f, MotionControls.shapeAxis(-(0.02f + 2.6f) * 0.5f, 0.02f, 2.6f), 1e-4f)
        assertEquals(1f, MotionControls.shapeAxis(99f, 0.02f, 2.6f), 0f)
        assertEquals(-1f, MotionControls.shapeAxis(-99f, 0.02f, 2.6f), 0f)
        assertEquals(0f, MotionControls.shapeAxis(Float.NaN, 0.02f, 2.6f), 0f)
        assertEquals(0f, MotionControls.shapeAxis(1f, 2f, 1f), 0f)

        assertEquals(0f, MotionControls.lowPassAlpha(0f, 0.015f), 0f)
        assertEquals(0f, MotionControls.lowPassAlpha(-1f, 0.015f), 0f)
        assertEquals(0f, MotionControls.lowPassAlpha(Float.NaN, 0.015f), 0f)
        assertEquals(0f, MotionControls.lowPassAlpha(0.02f, 0f), 0f)
        val a50 = MotionControls.lowPassAlpha(0.02f, 0.015f)
        val a100 = MotionControls.lowPassAlpha(0.01f, 0.015f)
        val aNominal = MotionControls.lowPassAlpha(MotionControls.NOMINAL_DT_S, MotionControls.GYRO_TAU_S)
        assertEquals(1.0 - exp(-(0.02 / 0.015)), a50.toDouble(), 1e-5)
        assertTrue(a50 > a100)
        assertTrue(a100 > 0f)
        assertTrue(aNominal in 0f..1f)
        // dt is capped at MAX_DT_S (50 ms) so a long pause cannot jump the filter in one step.
        assertEquals(MotionControls.MAX_DT_S, 0.05f, 1e-9f)
        assertEquals(
            MotionControls.lowPassAlpha(MotionControls.MAX_DT_S, MotionControls.GYRO_TAU_S),
            MotionControls.lowPassAlpha(5f, MotionControls.GYRO_TAU_S),
            0f,
        )
    }

    @Test fun combinedGyroAndTiltRunIndependently() {
        val c = MotionController(MotionConfig(gyroAim = true, tiltSteer = true))
        settleTilt(c, 0f, samples = 1)
        settleTilt(c, 15f, startNs = 1_100_000_000L, samples = 100)
        val tiltBefore = c.tiltX
        assertTrue(tiltBefore > 0.25f)
        // Gyro samples alone must not disturb the tilt filter/calibration.
        feedLogicalGyro(c, 0f, -2.0f, startNs = 5_000_000_000L, samples = 80)
        assertTrue(c.gyroX > 0.6f)
        assertEquals(tiltBefore, c.tiltX, 0f)
        // Tilt samples alone must not disturb the gyro filter.
        settleTilt(c, 15f, startNs = 7_000_000_000L, samples = 40)
        assertTrue(c.gyroX > 0.6f)
    }
}
