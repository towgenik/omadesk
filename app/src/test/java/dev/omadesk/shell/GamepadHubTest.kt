package dev.omadesk.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GamepadHubTest {
    @Test
    fun slotTableCoversLocalAndSevenRemotePads() {
        assertTrue(GamepadHub.isValidSlot(0))
        assertTrue(GamepadHub.isValidSlot(7))
        assertFalse(GamepadHub.isValidSlot(-1))
        assertFalse(GamepadHub.isValidSlot(8))
        assertFalse(GamepadHub.isValidSlot(Int.MAX_VALUE))

        assertFalse(GamepadHub.isRemoteSlot(0))
        for (slot in 1..7) assertTrue(GamepadHub.isRemoteSlot(slot))

        assertEquals(GamepadHid.NAME, GamepadHub.nameForSlot(0))
        assertEquals("Omadesk Remote Pad 1", GamepadHub.nameForSlot(1))
        assertEquals("Omadesk Remote Pad 7", GamepadHub.nameForSlot(7))

        assertEquals(9, GamepadHub.uinputIdForSlot(0))
        assertEquals(GamepadHid.UINPUT_ID, GamepadHub.uinputIdForSlot(0))
        assertEquals(10, GamepadHub.uinputIdForSlot(1))
        assertEquals(16, GamepadHub.uinputIdForSlot(7))
    }

    @Test
    fun invalidSlotsAreRejectedByHelpers() {
        for (slot in listOf(-1, 8, 99, Int.MIN_VALUE)) {
            expectIllegalArgument { GamepadHub.nameForSlot(slot) }
            expectIllegalArgument { GamepadHub.uinputIdForSlot(slot) }
            expectIllegalArgument { GamepadHub.buildUinputRegisterJson(slot) }
            expectIllegalArgument { GamepadHub.buildInjectJson(slot, listOf(1, 304, 1)) }
        }
    }

    @Test
    fun slotZeroKeepsLegacyRegisterAndInjectBytesIdentical() {
        val events = listOf(1, 304, 1, 3, 0, 40000, 0, 0, 0)
        assertEquals(GamepadHid.buildUinputRegisterJson(), GamepadHub.buildUinputRegisterJson(0))
        assertEquals(GamepadHid.buildInjectJson(events), GamepadHub.buildInjectJson(0, events))
    }

    @Test
    fun remoteRegisterJsonUsesSlotIdAndNameAndKeepsXboxDescriptor() {
        val local = GamepadHid.buildUinputRegisterJson()
        val localPrefix = """{"id":9,"command":"register","name":"${GamepadHid.NAME}","""
        assertTrue(local.startsWith(localPrefix))
        val remainder = local.substring(localPrefix.length)

        for (slot in 1..7) {
            val json = GamepadHub.buildUinputRegisterJson(slot)
            val expectedPrefix = """{"id":${9 + slot},"command":"register","name":"Omadesk Remote Pad $slot","""
            assertEquals(expectedPrefix, json.substring(0, expectedPrefix.length))
            assertEquals(remainder, json.substring(expectedPrefix.length))
            assertTrue(json.contains("\"vid\":${GamepadHid.VID}"))
            assertTrue(json.contains("\"pid\":${GamepadHid.PID}"))
            assertTrue(json.contains("\"bus\":\"usb\""))
            assertTrue(json.contains("\"ff_effects_max\":16"))
            assertTrue(json.contains("{\"type\":100,\"data\":[1,3,21]}"))
            assertTrue(json.contains("{\"type\":107,\"data\":[80]}"))
            assertTrue(json.contains("{\"type\":101,\"data\":[304,305,307,308,310,311,314,315,316,317,318]}"))
            assertTrue(json.contains("{\"type\":103,\"data\":[0,1,2,3,4,5,16,17]}"))
            assertTrue(json.endsWith("]}"))
            assertNotEquals(local, json)
            assertEquals(1, Regex("\"command\":\"register\"").findAll(json).count())
        }
    }

    @Test
    fun remoteInjectJsonAddressesTheSlotPadId() {
        val events = listOf(1, 304, 1, 3, 0, 40000, 0, 0, 0)
        assertEquals(
            """{"id":10,"command":"inject","events":[1,304,1,3,0,40000,0,0,0]}""",
            GamepadHub.buildInjectJson(1, events),
        )
        assertEquals(
            """{"id":16,"command":"inject","events":[1,304,1,3,0,40000,0,0,0]}""",
            GamepadHub.buildInjectJson(7, events),
        )
        assertEquals("""{"id":10,"command":"inject","events":[]}""", GamepadHub.buildInjectJson(1, emptyList()))
        assertEquals(
            GamepadHid.buildInjectJson(events),
            GamepadHub.buildInjectJson(0, events),
        )
    }

    @Test
    fun neutralStateIsCenteredWithNoButtonsOrTriggers() {
        assertEquals(0, GamepadHub.NEUTRAL.buttons)
        assertEquals(0, GamepadHub.NEUTRAL.hat)
        assertEquals(GamepadHid.STICK_CENTER, GamepadHub.NEUTRAL.lx)
        assertEquals(GamepadHid.STICK_CENTER, GamepadHub.NEUTRAL.ly)
        assertEquals(GamepadHid.STICK_CENTER, GamepadHub.NEUTRAL.rx)
        assertEquals(GamepadHid.STICK_CENTER, GamepadHub.NEUTRAL.ry)
        assertEquals(0, GamepadHub.NEUTRAL.lt)
        assertEquals(0, GamepadHub.NEUTRAL.rt)
    }

    @Test
    fun sanitizeMasksAndClampsExactlyLikeLegacyGamepadPath() {
        val valid = GamepadHub.sanitize(
            buttons = 0x7FF, hat = 8, lx = 0, ly = 65535, rx = 12345, ry = 54321, lt = 0, rt = 32767,
        )
        assertEquals(0x7FF, valid.buttons)
        assertEquals(8, valid.hat)
        assertEquals(0, valid.lx)
        assertEquals(65535, valid.ly)
        assertEquals(12345, valid.rx)
        assertEquals(54321, valid.ry)
        assertEquals(0, valid.lt)
        assertEquals(32767, valid.rt)

        val overflow = GamepadHub.sanitize(
            buttons = -1, hat = 0xFF, lx = -50, ly = 70000, rx = Int.MAX_VALUE, ry = Int.MIN_VALUE,
            lt = -1, rt = 40000,
        )
        assertEquals(GamepadHid.VALID_BUTTON_MASK, overflow.buttons)
        assertEquals(0x0F, overflow.hat)
        assertEquals(0, overflow.lx)
        assertEquals(GamepadHid.STICK_MAX, overflow.ly)
        assertEquals(GamepadHid.STICK_MAX, overflow.rx)
        assertEquals(0, overflow.ry)
        assertEquals(0, overflow.lt)
        assertEquals(GamepadHid.TRIGGER_MAX, overflow.rt)

        val highBitsOnly = GamepadHub.sanitize(
            buttons = 0x800, hat = 0x10, lx = 32768, ly = 32768, rx = 32768, ry = 32768, lt = 0, rt = 0,
        )
        assertEquals(0, highBitsOnly.buttons)
        assertEquals(0, highBitsOnly.hat)
        // Hat codes above 8 resolve neutral axes, matching hatAxes().
        assertEquals(0 to 0, GamepadHid.hatAxes(highBitsOnly.hat))
    }

    @Test
    fun uinputVibratingParserWorksForSlotIds() {
        assertEquals(true, GamepadHid.parseUinputVibrating("""{"reason":"vibrating","id":10,"status":1}"""))
        assertEquals(false, GamepadHid.parseUinputVibrating("""{"reason":"vibrating","id":16,"status":0}"""))
    }

    private inline fun expectIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }
}
