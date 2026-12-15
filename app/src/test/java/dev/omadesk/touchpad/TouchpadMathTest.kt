package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadMathTest {
    @Test
    fun acceleratedPrecisionZoneIsFinerThanLinearAndFlicksAreFaster() {
        val slowAccel = TouchpadMath.pointerGain(0.5f, 100, acceleration = true)
        val slowLinear = TouchpadMath.pointerGain(0.5f, 100, acceleration = false)
        assertTrue(slowAccel < slowLinear)

        val midAccel = TouchpadMath.pointerGain(10f, 100, acceleration = true)
        val fastAccel = TouchpadMath.pointerGain(25f, 100, acceleration = true)
        assertTrue(midAccel > slowAccel)
        assertTrue(fastAccel > midAccel)
        assertEquals(4.8f, TouchpadMath.pointerGain(80f, 100, acceleration = true), 0.001f)
    }

    @Test
    fun linearModeScalesStrictlyWithClampedSensitivity() {
        assertEquals(0.32f, TouchpadMath.pointerGain(5f, 5, acceleration = false), 0.001f)
        assertEquals(1.6f, TouchpadMath.pointerGain(5f, 100, acceleration = false), 0.001f)
        assertEquals(4.8f, TouchpadMath.pointerGain(5f, 500, acceleration = false), 0.001f)
    }

    @Test
    fun scrollMultiplierFlipsPolarityAndClampsSpeed() {
        assertEquals(1.5f, TouchpadMath.scrollMultiplier(150, natural = true), 0.001f)
        assertEquals(-1.5f, TouchpadMath.scrollMultiplier(150, natural = false), 0.001f)
        assertEquals(0.25f, TouchpadMath.scrollMultiplier(1, natural = true), 0.001f)
        assertEquals(-2.5f, TouchpadMath.scrollMultiplier(999, natural = false), 0.001f)
    }

    @Test
    fun inertiaDecaysSmoothlyAndStopsAtThreshold() {
        val step1 = TouchpadMath.inertiaStep(1000f, 0.016f)
        val step2 = TouchpadMath.inertiaStep(step1, 0.016f)
        assertTrue(step1 in 0f..1000f)
        assertTrue(step2 in 0f..step1)
        assertEquals(0f, TouchpadMath.inertiaStep(40f, 0.016f), 0.001f)
        assertEquals(0f, TouchpadMath.inertiaStep(1000f, 0f), 0.001f)
    }

    @Test
    fun edgePalmDetectsLargeContactAndBezelTouchesOnly() {
        assertTrue(TouchpadMath.isEdgePalm(500f, 1000f, 20f, 95f, 80f))
        assertTrue(TouchpadMath.isEdgePalm(10f, 1000f, 20f, 30f, 80f))
        assertTrue(TouchpadMath.isEdgePalm(990f, 1000f, 20f, 30f, 80f))
        assertFalse(TouchpadMath.isEdgePalm(500f, 1000f, 20f, 30f, 80f))
    }

    @Test
    fun dimBrightnessStaysStrictlyDimmerThanSystemAndMonotonic() {
        val sys = 0.054f
        val d1 = TouchpadMath.dimBrightness(1, sys)
        val d3 = TouchpadMath.dimBrightness(3, sys)
        val d50 = TouchpadMath.dimBrightness(50, sys)
        assertTrue(d1 >= 0.001f)
        assertTrue(d3 >= d1 && d3 < sys)
        assertTrue(d50 > d3 && d50 <= 0.0271f && d50 < sys)

        val f1 = TouchpadMath.dimBrightness(1, null)
        val f25 = TouchpadMath.dimBrightness(25, null)
        val f50 = TouchpadMath.dimBrightness(50, null)
        assertEquals(0.001f, f1, 0.0001f)
        assertTrue(f25 in f1..f50)
        assertEquals(0.150f, f50, 0.001f)
    }
}
