package dev.omadesk.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GamepadHidTest {
    @Test
    fun uinputRegisterJsonUsesXboxIdentityAndRumbleCapability() {
        val json = GamepadHid.buildUinputRegisterJson()
        assertTrue(json.contains("\"name\":\"${GamepadHid.NAME}\""))
        assertTrue(json.contains("\"vid\":${GamepadHid.VID}"))
        assertTrue(json.contains("\"pid\":${GamepadHid.PID}"))
        assertTrue(json.contains("\"bus\":\"usb\""))
        assertTrue(json.contains("\"ff_effects_max\":16"))
        // EV_KEY, EV_ABS, EV_FF
        assertTrue(json.contains("{\"type\":100,\"data\":[1,3,21]}"))
        // FF_RUMBLE bit
        assertTrue(json.contains("{\"type\":107,\"data\":[80]}"))
        // Mapped Xbox key layout key codes
        assertTrue(json.contains("{\"type\":101,\"data\":[304,305,307,308,310,311,314,315,316,317,318]}"))
        // Sticks, triggers and hat axes
        assertTrue(json.contains("{\"type\":103,\"data\":[0,1,2,3,4,5,16,17]}"))
        // Trigger axes use 0..32767 like the UHID descriptor; sticks use 0..65535 with flat 4095
        assertTrue(json.contains("{\"code\":2,\"info\":{\"value\":0,\"minimum\":0,\"maximum\":32767,\"fuzz\":127,\"flat\":2047,\"resolution\":0}}"))
        assertTrue(json.contains("{\"code\":0,\"info\":{\"value\":32768,\"minimum\":0,\"maximum\":65535,\"fuzz\":255,\"flat\":4095,\"resolution\":0}}"))
        assertTrue(json.endsWith("]}"))
    }

    @Test
    fun buttonMaskBitsMapToXboxLinuxKeyCodes() {
        assertEquals(11, GamepadHid.BUTTON_LINUX_CODES.size)
        assertEquals(304, GamepadHid.BUTTON_LINUX_CODES[0]) // A
        assertEquals(307, GamepadHid.BUTTON_LINUX_CODES[2]) // X
        assertEquals(317, GamepadHid.BUTTON_LINUX_CODES[8]) // THUMBL
        assertEquals(318, GamepadHid.BUTTON_LINUX_CODES[9]) // THUMBR
        assertEquals(316, GamepadHid.BUTTON_LINUX_CODES[10]) // MODE
        assertEquals(GamepadHid.BTN_A, 1 shl 0)
        assertEquals(GamepadHid.BTN_B, 1 shl 1)
        assertEquals(GamepadHid.BTN_X, 1 shl 2)
        assertEquals(GamepadHid.BTN_Y, 1 shl 3)
        assertEquals(GamepadHid.BTN_L1, 1 shl 4)
        assertEquals(GamepadHid.BTN_R1, 1 shl 5)
        assertEquals(GamepadHid.BTN_SELECT, 1 shl 6)
        assertEquals(GamepadHid.BTN_START, 1 shl 7)
        assertEquals(GamepadHid.BTN_THUMBL, 1 shl 8)
        assertEquals(GamepadHid.BTN_THUMBR, 1 shl 9)
        assertEquals(GamepadHid.BTN_MODE, 1 shl 10)
        assertEquals(0x7FF, GamepadHid.VALID_BUTTON_MASK)
    }

    @Test
    fun injectJsonFormatsEventTriples() {
        val json = GamepadHid.buildInjectJson(listOf(1, 304, 1, 3, 0, 40000, 0, 0, 0))
        assertEquals("""{"id":9,"command":"inject","events":[1,304,1,3,0,40000,0,0,0]}""", json)
    }

    @Test
    fun uinputVibratingJsonParsesOnOffAndIgnoresUnrelated() {
        assertEquals(true, GamepadHid.parseUinputVibrating("""{"reason":"vibrating","id":9,"status":1}"""))
        assertEquals(false, GamepadHid.parseUinputVibrating("""{"reason":"vibrating","id":9,"status":0}"""))
        assertNull(GamepadHid.parseUinputVibrating("""{"reason":"register","id":9}"""))
        assertNull(GamepadHid.parseUinputVibrating("not json"))
        assertNull(GamepadHid.parseUinputVibrating("{\"reason\":\"vibrating\"}"))
    }

    @Test
    fun hatAxesCoverAllEightDirectionsAndNeutral() {
        assertEquals(0 to 0, GamepadHid.hatAxes(0))
        assertEquals(0 to -1, GamepadHid.hatAxes(1))
        assertEquals(1 to -1, GamepadHid.hatAxes(2))
        assertEquals(1 to 0, GamepadHid.hatAxes(3))
        assertEquals(1 to 1, GamepadHid.hatAxes(4))
        assertEquals(0 to 1, GamepadHid.hatAxes(5))
        assertEquals(-1 to 1, GamepadHid.hatAxes(6))
        assertEquals(-1 to 0, GamepadHid.hatAxes(7))
        assertEquals(-1 to -1, GamepadHid.hatAxes(8))
        assertEquals(0 to 0, GamepadHid.hatAxes(99))
    }

    @Test
    fun hatFromMaskCoversAllEightDirectionsAndCancelsOpposites() {
        assertEquals(0, GamepadHid.hatFromMask(0))
        assertEquals(1, GamepadHid.hatFromMask(GamepadHid.DPAD_UP))
        assertEquals(2, GamepadHid.hatFromMask(GamepadHid.DPAD_UP or GamepadHid.DPAD_RIGHT))
        assertEquals(3, GamepadHid.hatFromMask(GamepadHid.DPAD_RIGHT))
        assertEquals(4, GamepadHid.hatFromMask(GamepadHid.DPAD_RIGHT or GamepadHid.DPAD_DOWN))
        assertEquals(5, GamepadHid.hatFromMask(GamepadHid.DPAD_DOWN))
        assertEquals(6, GamepadHid.hatFromMask(GamepadHid.DPAD_DOWN or GamepadHid.DPAD_LEFT))
        assertEquals(7, GamepadHid.hatFromMask(GamepadHid.DPAD_LEFT))
        assertEquals(8, GamepadHid.hatFromMask(GamepadHid.DPAD_UP or GamepadHid.DPAD_LEFT))
        assertEquals(0, GamepadHid.hatFromMask(GamepadHid.DPAD_UP or GamepadHid.DPAD_DOWN))
        assertEquals(3, GamepadHid.hatFromMask(GamepadHid.DPAD_UP or GamepadHid.DPAD_DOWN or GamepadHid.DPAD_RIGHT))
    }

    @Test
    fun stickVecLiftsTinyNonZeroInputsPastKernelFlatZone() {
        val center = GamepadHid.stickVecToU16(0f, 0f)
        assertEquals(GamepadHid.STICK_CENTER, center and 0xFFFF)
        assertEquals(GamepadHid.STICK_CENTER, (center ushr 16) and 0xFFFF)

        val tinyRight = GamepadHid.stickVecToU16(0.01f, 0f)
        val ux = tinyRight and 0xFFFF
        // Must clear flat 4096 above 32768 -> >= 32768 + 4096 = 36864
        assertTrue("Expected ux=$ux > 36864", ux > 36864)
        assertEquals(GamepadHid.STICK_CENTER, (tinyRight ushr 16) and 0xFFFF)
    }

    @Test
    fun stickVecLiftsDiagonalMicroDeflectionsPastPerAxisFlat4096() {
        val center = GamepadHid.STICK_CENTER
        val flat = 4096
        for ((sx, sy) in listOf(1f to 1f, -1f to 1f, 1f to -1f, -1f to -1f)) {
            val packed = GamepadHid.stickVecToU16(0.001f * sx, 0.001f * sy)
            val ux = packed and 0xFFFF
            val uy = (packed ushr 16) and 0xFFFF
            if (sx > 0f) {
                assertTrue("Expected positive diagonal ux=$ux > ${center + flat}", ux > center + flat)
            } else {
                assertTrue("Expected negative diagonal ux=$ux < ${center - flat}", ux < center - flat)
            }
            if (sy > 0f) {
                assertTrue("Expected positive diagonal uy=$uy > ${center + flat}", uy > center + flat)
            } else {
                assertTrue("Expected negative diagonal uy=$uy < ${center - flat}", uy < center - flat)
            }
            val dx = abs(ux - center)
            val dy = abs(uy - center)
            assertTrue("Diagonal direction must stay symmetric dx=$dx dy=$dy", abs(dx - dy) <= 2)
        }
    }

    @Test
    fun stickVecPreservesFullScaleAndExtremeEndpoints() {
        val center = GamepadHid.STICK_CENTER

        val right = GamepadHid.stickVecToU16(1f, 0f)
        assertEquals(GamepadHid.STICK_MAX, right and 0xFFFF)
        assertEquals(center, (right ushr 16) and 0xFFFF)

        val left = GamepadHid.stickVecToU16(-1f, 0f)
        assertEquals(0, left and 0xFFFF)
        assertEquals(center, (left ushr 16) and 0xFFFF)

        val up = GamepadHid.stickVecToU16(0f, -1f)
        assertEquals(center, up and 0xFFFF)
        assertEquals(0, (up ushr 16) and 0xFFFF)

        val down = GamepadHid.stickVecToU16(0f, 1f)
        assertEquals(center, down and 0xFFFF)
        assertEquals(GamepadHid.STICK_MAX, (down ushr 16) and 0xFFFF)

        val diag = GamepadHid.stickVecToU16(1f, 1f)
        val ux = diag and 0xFFFF
        val uy = (diag ushr 16) and 0xFFFF
        assertTrue("Expected full-scale diagonal ux=$ux", ux > center + 20000)
        assertTrue("Expected full-scale diagonal uy=$uy", uy > center + 20000)
        assertTrue("Expected radial diagonal symmetry ux=$ux uy=$uy", abs(ux - uy) <= 1)
        assertEquals(diag, GamepadHid.stickVecToU16(2f, 2f))
    }

    @Test
    fun stickVecSanitizesNonFiniteInputsToPackedCenter() {
        val center = (GamepadHid.STICK_CENTER shl 16) or GamepadHid.STICK_CENTER
        val nonFinite = listOf(
            Float.NaN to 0f,
            0f to Float.NaN,
            Float.NaN to Float.NaN,
            Float.POSITIVE_INFINITY to 0.5f,
            Float.NEGATIVE_INFINITY to -0.5f,
            0.5f to Float.POSITIVE_INFINITY,
            -0.5f to Float.NEGATIVE_INFINITY,
        )
        for ((x, y) in nonFinite) {
            assertEquals("Expected center for ($x, $y)", center, GamepadHid.stickVecToU16(x, y))
        }
    }

    @Test
    fun triggerMappingClampsAndPreservesEndpoints() {
        assertEquals(0, GamepadHid.triggerFloatToU15(-1f))
        assertEquals(0, GamepadHid.triggerFloatToU15(0f))
        assertEquals(GamepadHid.TRIGGER_MAX, GamepadHid.triggerFloatToU15(1f))
        assertEquals(GamepadHid.TRIGGER_MAX, GamepadHid.triggerFloatToU15(2f))
        assertEquals(GamepadHid.TRIGGER_MAX / 2, GamepadHid.triggerFloatToU15(0.5f))
        assertFalse(GamepadHid.triggerFloatToU15(0.5f) < 0)
    }
}
