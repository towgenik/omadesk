package dev.omadesk.touchpad

import dev.omadesk.shell.GamepadHid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class GamepadMathTest {
    @Test
    fun allViewportsPresetsAndCutoutsHaveZeroOverlapAndStayInBounds() {
        val viewports = listOf(
            560f to 340f,
            640f to 360f,
            800f to 360f,
            840f to 390f,
            869f to 400f, // exact physical device af3c5db2 landscape dp
            960f to 460f,
        )
        val insets = listOf(
            floatArrayOf(0f, 0f, 0f, 0f),
            floatArrayOf(38f, 0f, 0f, 0f), // left punch-hole cutout
            floatArrayOf(0f, 0f, 38f, 0f), // right punch-hole cutout
        )

        for ((w, h) in viewports) {
            for (ins in insets) {
                for (preset in GamepadPreset.entries) {
                    for (swap in listOf(false, true)) {
                        val l = GamepadLayout.compute(
                            width = w,
                            height = h,
                            insetL = ins[0],
                            insetT = ins[1],
                            insetR = ins[2],
                            insetB = ins[3],
                            preset = preset,
                            swapShoulders = swap,
                        )
                        val label = "${w}x$h ins=${ins.toList()} $preset swap=$swap"

                        val rects = listOf(
                            "l2" to l.l2Rect,
                            "l1" to l.l1Rect,
                            "r1" to l.r1Rect,
                            "r2" to l.r2Rect,
                            "l3" to l.l3Rect,
                            "r3" to l.r3Rect,
                            "select" to l.selectRect,
                            "guide" to l.guideRect,
                            "start" to l.startRect,
                            "back" to l.backBtn,
                            "preset" to l.presetBtn,
                            "dim" to l.dimBtn,
                            "settings" to l.settingsBtn,
                            "lock" to l.lockBtn,
                        ) + listOfNotNull(l.centerBay?.let { "bay" to it })

                        val circles = listOf(
                            "ls" to l.leftStick,
                            "rs" to l.rightStick,
                            "dpad" to l.dpad,
                            "face" to l.faceCluster,
                        )

                        // Bounds check
                        for ((name, r) in rects) {
                            assertTrue("$label $name out of bounds: $r",
                                r.l >= l.x0 && r.t >= l.y0 && r.r <= l.x0 + l.w + 0.01f && r.b <= l.y0 + l.h + 0.01f)
                        }
                        for ((name, c) in circles) {
                            assertTrue("$label $name out of bounds: $c",
                                c.cx - c.r >= l.x0 && c.cy - c.r >= l.y0 &&
                                    c.cx + c.r <= l.x0 + l.w + 0.01f && c.cy + c.r <= l.y0 + l.h + 0.01f)
                        }

                        // Pairwise rect-rect overlap check
                        for (i in rects.indices) {
                            for (j in i + 1 until rects.size) {
                                assertFalse("$label rect overlap ${rects[i].first} vs ${rects[j].first}",
                                    rects[i].second.overlaps(rects[j].second))
                            }
                        }
                        // Pairwise circle-circle overlap check
                        for (i in circles.indices) {
                            for (j in i + 1 until circles.size) {
                                assertFalse("$label circle overlap ${circles[i].first} vs ${circles[j].first}",
                                    circles[i].second.overlaps(circles[j].second))
                            }
                        }
                        // Pairwise circle-rect overlap check
                        for ((cn, c) in circles) {
                            for ((rn, r) in rects) {
                                assertFalse("$label circle-rect overlap $cn vs $rn", c.overlaps(r))
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun stickEvalAppliesScaledDeadzoneClampAndMonotonicCurve() {
        val inside = GamepadMath.evalStick(5f, 0f, 100f, deadzone = 0.14f, gamma = 1.4f)
        assertFalse(inside.active)
        assertEquals(0f, inside.x, 0.0001f)
        assertEquals(0f, inside.y, 0.0001f)

        val slight = GamepadMath.evalStick(20f, 0f, 100f, deadzone = 0.14f, gamma = 1.4f)
        val mid = GamepadMath.evalStick(60f, 0f, 100f, deadzone = 0.14f, gamma = 1.4f)
        val over = GamepadMath.evalStick(200f, 200f, 100f, deadzone = 0.14f, gamma = 1.4f)
        assertTrue(slight.active)
        assertTrue(slight.x in 0.001f..mid.x)
        assertTrue(mid.x < 1f)
        assertEquals(1f, hypot(over.x, over.y), 0.001f)
    }

    @Test
    fun dpadCoversEightDirectionsWithHysteresis() {
        val r = 100f
        assertEquals(0, GamepadMath.evalDpad(5f, 5f, r, 0))
        val up = GamepadMath.evalDpad(0f, -80f, r, 0)
        assertEquals(GamepadHid.DPAD_UP, up)
        // Slight drift past 22.5 deg (24 deg) stays UP due to +/-4 deg hysteresis
        val nearEdge = GamepadMath.evalDpad(39f, -90f, r, up) // ~23.4 deg
        assertEquals(GamepadHid.DPAD_UP, nearEdge)
        // Clear diagonal (45 deg) transitions cleanly to UP+RIGHT
        val ne = GamepadMath.evalDpad(70f, -70f, r, up)
        assertEquals(GamepadHid.DPAD_UP or GamepadHid.DPAD_RIGHT, ne)
    }

    @Test
    fun faceClusterSupportsSingleHitAndAdjacentThumbRollWithoutOpposites() {
        val l = GamepadLayout.compute(869f, 400f)
        val a = l.faceButtons[0]
        val b = l.faceButtons[1]
        val x = l.faceButtons[2]
        val y = l.faceButtons[3]

        assertEquals(GamepadHid.BTN_A, GamepadMath.evalFaceCluster(a.cx, a.cy, l.faceButtons, l.faceBtnRadius))
        assertEquals(GamepadHid.BTN_B, GamepadMath.evalFaceCluster(b.cx, b.cy, l.faceButtons, l.faceBtnRadius))

        val midABx = (a.cx + b.cx) * 0.5f
        val midABy = (a.cy + b.cy) * 0.5f
        val chord = GamepadMath.evalFaceCluster(midABx, midABy, l.faceButtons, l.faceBtnRadius)
        assertEquals(GamepadHid.BTN_A or GamepadHid.BTN_B, chord)

        // Opposite buttons (A + Y) must never chord from a single touch at center
        val centerMask = GamepadMath.evalFaceCluster(l.faceCluster.cx, l.faceCluster.cy, l.faceButtons, l.faceBtnRadius)
        assertFalse((centerMask and GamepadHid.BTN_A) != 0 && (centerMask and GamepadHid.BTN_Y) != 0)
        assertFalse((centerMask and GamepadHid.BTN_X) != 0 && (centerMask and GamepadHid.BTN_B) != 0)
    }

    @Test
    fun palmCornerRejectsOuterBottomCornersOnly() {
        val l = GamepadLayout.compute(869f, 400f)
        assertTrue(GamepadMath.isPalmCorner(l.x0 + 5f, l.y0 + l.h - 5f, l))
        assertTrue(GamepadMath.isPalmCorner(l.x0 + l.w - 5f, l.y0 + l.h - 5f, l))
        assertFalse(GamepadMath.isPalmCorner(l.leftStick.cx, l.leftStick.cy, l))
        assertFalse(GamepadMath.isPalmCorner(l.dpad.cx, l.dpad.cy, l))
    }

    @Test
    fun hardwareGamepadPredicateIgnoresOmadeskVirtualAndUhidDevices() {
        val gamepadSrc = 0x00000401
        val joySrc = 0x01000010
        val kbdSrc = 0x00000101
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = true, isExternal = true, controllerNumber = 1, name = "Xbox Wireless Controller", sources = gamepadSrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = false, controllerNumber = 0, name = "uinput-xiaomi", sources = gamepadSrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "uinput-xiaomi", sources = gamepadSrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "Omadesk Gamepad", sources = gamepadSrc or joySrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 0, name = "Omadesk Touchpad", sources = kbdSrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 0, name = "Keychron K2", sources = kbdSrc))
        // Our UHID virtual pad presents as a non-virtual external USB gamepad with an Omadesk-branded name.
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = GamepadHid.NAME, sources = gamepadSrc or joySrc))
        // A real wired Xbox 360 controller must still count as hardware (no name collision with our virtual pad).
        assertTrue(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "Microsoft X-Box 360 Pad", sources = gamepadSrc or joySrc))
        assertTrue(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "Xbox Wireless Controller", sources = gamepadSrc or joySrc))
        assertTrue(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 2, name = "DualSense Wireless Controller", sources = joySrc))
    }
}
