package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class GamepadLayoutTest {
    @Test
    fun stickAxesRespectDeadzoneAndClampCircle() {
        assertEquals(0 to 0, GamepadLayout.stickAxes(4f, -4f, 100f))
        assertEquals(32767 to 0, GamepadLayout.stickAxes(100f, 0f, 100f))
        assertEquals(0 to -32767, GamepadLayout.stickAxes(0f, -150f, 100f))
        val (ax, ay) = GamepadLayout.stickAxes(200f, 200f, 100f)
        assertTrue(hypot(ax.toDouble(), ay.toDouble()) <= 32768.0)
    }

    @Test
    fun dpadMapsAllEightDirectionsAndDeadzone() {
        assertEquals(0 to 0, GamepadLayout.dpadHat(5f, 5f, 100f))
        assertEquals(1 to 0, GamepadLayout.dpadHat(80f, 0f, 100f))
        assertEquals(1 to 1, GamepadLayout.dpadHat(60f, 60f, 100f))
        assertEquals(0 to 1, GamepadLayout.dpadHat(0f, 80f, 100f))
        assertEquals(-1 to 1, GamepadLayout.dpadHat(-60f, 60f, 100f))
        assertEquals(-1 to 0, GamepadLayout.dpadHat(-80f, 0f, 100f))
        assertEquals(-1 to -1, GamepadLayout.dpadHat(-60f, -60f, 100f))
        assertEquals(0 to -1, GamepadLayout.dpadHat(0f, -80f, 100f))
        assertEquals(1 to -1, GamepadLayout.dpadHat(60f, -60f, 100f))
    }

    @Test
    fun layoutControlsStayInsideBoundsWithoutOverlap() {
        for ((w, h) in listOf(1920f to 1080f, 2400f to 1080f)) {
            val c = GamepadLayout.computeControls(w, h)
            assertTrue(hypot((c.leftStick.cx - c.dpad.cx).toDouble(), (c.leftStick.cy - c.dpad.cy).toDouble()) > c.leftStick.r + c.dpad.r)
            for (f in c.faceButtons) {
                assertTrue(hypot((f.cx - c.rightStick.cx).toDouble(), (f.cy - c.rightStick.cy).toDouble()) > f.r + c.rightStick.r)
            }
            for (i in c.rectButtons.indices) {
                val r = c.rectButtons[i].rect
                assertTrue(r.left >= 0f && r.top >= 0f && r.right <= w && r.bottom <= h)
                for (j in i + 1 until c.rectButtons.size) {
                    assertFalse(GamepadLayout.overlaps(r, c.rectButtons[j].rect))
                }
            }
        }
    }

    @Test
    fun hardwareGamepadPredicateIgnoresOmadeskAndVirtualDevices() {
        val gamepadSrc = 0x00000401
        val joySrc = 0x01000010
        val kbdSrc = 0x00000101
        assertFalse(GamepadLayout.isHardwareGamepad(isVirtual = true, isExternal = true, controllerNumber = 1, name = "Xbox Wireless Controller", sources = gamepadSrc))
        assertFalse(GamepadLayout.isHardwareGamepad(isVirtual = false, isExternal = false, controllerNumber = 0, name = "uinput-xiaomi", sources = gamepadSrc))
        assertFalse(GamepadLayout.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "Omadesk Gamepad", sources = gamepadSrc or joySrc))
        assertFalse(GamepadLayout.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 0, name = "Omadesk Touchpad", sources = kbdSrc))
        assertFalse(GamepadLayout.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 0, name = "Keychron K2", sources = kbdSrc))
        assertTrue(GamepadLayout.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "Xbox Wireless Controller", sources = gamepadSrc or joySrc))
        assertTrue(GamepadLayout.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 2, name = "DualSense Wireless Controller", sources = joySrc))
    }
}
