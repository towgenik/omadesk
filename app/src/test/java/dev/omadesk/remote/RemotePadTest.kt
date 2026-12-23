package dev.omadesk.remote

import dev.omadesk.shell.GamepadHid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePadTest {
    @Test
    fun neutralStateAndWireAreCenteredAndZeroed() {
        val n = RemotePad.NEUTRAL
        assertEquals(0L, n.seq)
        assertEquals(0f, n.lx)
        assertEquals(0f, n.ly)
        assertEquals(0f, n.rx)
        assertEquals(0f, n.ry)
        assertEquals(0f, n.lt)
        assertEquals(0f, n.rt)
        assertEquals(0, n.buttons)
        assertEquals(0, n.hat)
        assertTrue(RemotePad.isNeutral(n))

        val w = RemotePad.neutralWire()
        assertEquals(0, w.buttons)
        assertEquals(0, w.hat)
        assertEquals(GamepadHid.STICK_CENTER, w.lx)
        assertEquals(GamepadHid.STICK_CENTER, w.ly)
        assertEquals(GamepadHid.STICK_CENTER, w.rx)
        assertEquals(GamepadHid.STICK_CENTER, w.ry)
        assertEquals(0, w.lt)
        assertEquals(0, w.rt)
    }

    @Test
    fun fromFieldsUsesNeutralDefaultsForMissingValues() {
        val state = RemotePad.fromFields(seq = 1)
        assertEquals(
            RemotePadState(1L, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0),
            state,
        )
        assertTrue(RemotePad.isNeutral(state!!))
    }

    @Test
    fun fromFieldsMapsAllValues() {
        val state = RemotePad.fromFields(
            seq = 42,
            lx = 0.5,
            ly = -0.25,
            rx = -1,
            ry = 1,
            lt = 0.75,
            rt = 1,
            buttons = 0x7FF,
            hat = 8,
        )!!
        assertEquals(42L, state.seq)
        assertEquals(0.5f, state.lx)
        assertEquals(-0.25f, state.ly)
        assertEquals(-1f, state.rx)
        assertEquals(1f, state.ry)
        assertEquals(0.75f, state.lt)
        assertEquals(1f, state.rt)
        assertEquals(0x7FF, state.buttons)
        assertEquals(8, state.hat)
        assertFalse(RemotePad.isNeutral(state))
    }

    @Test
    fun seqValidationRejectsMissingNegativeFractionalNonFiniteAndOutOfRange() {
        assertNull(RemotePad.fromFields(null))
        assertNull(RemotePad.fromFields(-1))
        assertNull(RemotePad.fromFields(-1L))
        assertNull(RemotePad.fromFields(1.5))
        assertNull(RemotePad.fromFields(Double.NaN))
        assertNull(RemotePad.fromFields(Double.POSITIVE_INFINITY))
        assertNull(RemotePad.fromFields(Double.NEGATIVE_INFINITY))
        assertNull(RemotePad.fromFields(Float.NaN))
        assertNull(RemotePad.fromFields(0x1_0000_0000L))
        assertNull(RemotePad.fromFields(1e30))

        assertEquals(0L, RemotePad.fromFields(0)?.seq)
        assertEquals(0L, RemotePad.fromFields(0.0)?.seq)
        assertEquals(0xFFFF_FFFFL, RemotePad.fromFields(0xFFFF_FFFFL)?.seq)
        assertEquals(0xFFFF_FFFFL, RemotePad.fromFields(4294967295.0)?.seq)
        assertEquals(123456789L, RemotePad.fromFields(123456789L)?.seq)
    }

    @Test
    fun axesAreClampedToMinusOneThroughOne() {
        val high = RemotePad.fromFields(1, lx = 99.0, ly = 2.0, rx = 1.0001, ry = 2.5)!!
        assertEquals(1f, high.lx)
        assertEquals(1f, high.ly)
        assertEquals(1f, high.rx)
        assertEquals(1f, high.ry)
        val low = RemotePad.fromFields(1, lx = -99.0, ly = -2.0, rx = -1.0001, ry = -2.5)!!
        assertEquals(-1f, low.lx)
        assertEquals(-1f, low.ly)
        assertEquals(-1f, low.rx)
        assertEquals(-1f, low.ry)
    }

    @Test
    fun triggersAreClampedToZeroThroughOne() {
        val high = RemotePad.fromFields(1, lt = 5.0, rt = 1.234)!!
        assertEquals(1f, high.lt)
        assertEquals(1f, high.rt)
        val low = RemotePad.fromFields(1, lt = -3.0, rt = -0.001)!!
        assertEquals(0f, low.lt)
        assertEquals(0f, low.rt)
    }

    @Test
    fun nonFiniteFieldsDefaultToNeutral() {
        val state = RemotePad.fromFields(
            seq = 7,
            lx = Float.NaN,
            ly = Double.POSITIVE_INFINITY,
            rx = Double.NEGATIVE_INFINITY,
            ry = Float.NEGATIVE_INFINITY,
            lt = Float.NaN,
            rt = Double.POSITIVE_INFINITY,
            buttons = Double.NaN,
            hat = Float.NaN,
        )!!
        assertEquals(7L, state.seq)
        assertTrue(RemotePad.isNeutral(state))
    }

    @Test
    fun buttonsAreMaskedToElevenValidBits() {
        assertEquals(0x7FF, RemotePad.fromFields(1, buttons = 0x7FF)!!.buttons)
        assertEquals(0, RemotePad.fromFields(1, buttons = 0x800)!!.buttons)
        assertEquals(0x7FF, RemotePad.fromFields(1, buttons = 0xFFF)!!.buttons)
        assertEquals(GamepadHid.BTN_A, RemotePad.fromFields(1, buttons = GamepadHid.BTN_A)!!.buttons)
        assertEquals(GamepadHid.BTN_MODE, RemotePad.fromFields(1, buttons = GamepadHid.BTN_MODE)!!.buttons)
        assertEquals(0, RemotePad.fromFields(1, buttons = -1)!!.buttons)
        assertEquals(0, RemotePad.fromFields(1, buttons = -0x800)!!.buttons)
        assertEquals(0, RemotePad.fromFields(1, buttons = 1e20)!!.buttons)
        // Multiple bits combine; high unknown bits are ignored, not clamped into all-ones.
        val combo = GamepadHid.BTN_A or GamepadHid.BTN_START or 0x1000
        assertEquals(GamepadHid.BTN_A or GamepadHid.BTN_START, RemotePad.fromFields(1, buttons = combo)!!.buttons)
    }

    @Test
    fun hatAcceptsZeroThroughEightAndNeutralizesOthers() {
        for (hat in 0..8) {
            assertEquals(hat, RemotePad.fromFields(1, hat = hat)!!.hat)
        }
        assertEquals(0, RemotePad.fromFields(1, hat = -1)!!.hat)
        assertEquals(0, RemotePad.fromFields(1, hat = 9)!!.hat)
        assertEquals(0, RemotePad.fromFields(1, hat = 15)!!.hat)
        assertEquals(0, RemotePad.fromFields(1, hat = 1000)!!.hat)
        assertEquals(0, RemotePad.fromFields(1, hat = -1000)!!.hat)
        assertEquals(0, RemotePad.fromFields(1, hat = 1e20)!!.hat)
        assertEquals(3, RemotePad.fromFields(1, hat = 3.0)!!.hat)
    }

    @Test
    fun parseMapValidatesSeqAndDropsStaleOrEqualSnapshots() {
        val msg = mapOf(
            "seq" to 10,
            "lx" to 0.25,
            "ly" to -0.5,
            "rx" to 0.0,
            "ry" to 0.0,
            "lt" to 0.5,
            "rt" to 0.0,
            "buttons" to 3,
            "hat" to 2,
        )
        val parsed = RemotePad.parse(msg)
        assertNotNull(parsed)
        assertEquals(10L, parsed!!.seq)
        assertEquals(0.25f, parsed.lx)
        assertEquals(-0.5f, parsed.ly)
        assertEquals(0.5f, parsed.lt)
        assertEquals(3, parsed.buttons)
        assertEquals(2, parsed.hat)

        assertNull(RemotePad.parse(msg, previousSeq = 10L))
        assertNull(RemotePad.parse(msg, previousSeq = 11L))
        assertEquals(10L, RemotePad.parse(msg, previousSeq = 9L)?.seq)
        assertEquals(10L, RemotePad.parse(msg, previousSeq = 0L)?.seq)
        assertEquals(10L, RemotePad.parse(msg, previousSeq = -1L)?.seq)

        val next = msg + ("seq" to 11)
        assertEquals(11L, RemotePad.parse(next, previousSeq = 10L)?.seq)
        // seq 0 accepted when there is no previous seq, dropped when previous is 0.
        assertEquals(0L, RemotePad.parse(mapOf("seq" to 0))?.seq)
        assertNull(RemotePad.parse(mapOf("seq" to 0), previousSeq = 0L))
    }

    @Test
    fun parseMapRejectsMissingOrWrongTypedSeq() {
        assertNull(RemotePad.parse(emptyMap()))
        assertNull(RemotePad.parse(mapOf("seq" to "5")))
        assertNull(RemotePad.parse(mapOf("seq" to null)))
        assertNull(RemotePad.parse(mapOf("seq" to Double.NaN)))
        assertNull(RemotePad.parse(mapOf("seq" to -1)))
        assertNull(RemotePad.parse(mapOf("seq" to 5.5)))
        assertNull(RemotePad.parse(mapOf("seq" to true)))
    }

    @Test
    fun parseMapDefaultsMissingOrWrongTypedFieldsWithoutDroppingMessage() {
        val state = RemotePad.parse(
            mapOf(
                "seq" to 3,
                "lx" to "not-a-number",
                "ly" to null,
                "rx" to Double.NaN,
                "ry" to 0.5,
                "lt" to true,
                "rt" to 0.25,
                "buttons" to "A",
                "hat" to "N",
            ),
        )!!
        assertEquals(3L, state.seq)
        assertEquals(0f, state.lx)
        assertEquals(0f, state.ly)
        assertEquals(0f, state.rx)
        assertEquals(0.5f, state.ry)
        assertEquals(0f, state.lt)
        assertEquals(0.25f, state.rt)
        assertEquals(0, state.buttons)
        assertEquals(0, state.hat)
    }

    @Test
    fun parseMapAcceptsJvmAndJsNumericTypes() {
        val fromLong = RemotePad.parse(mapOf("seq" to 5L, "lx" to 1L, "lt" to 1))!!
        assertEquals(5L, fromLong.seq)
        assertEquals(1f, fromLong.lx)
        assertEquals(1f, fromLong.lt)
        val fromDouble = RemotePad.parse(mapOf("seq" to 6.0, "lx" to -0.5f, "lt" to 0.5))!!
        assertEquals(6L, fromDouble.seq)
        assertEquals(-0.5f, fromDouble.lx)
        assertEquals(0.5f, fromDouble.lt)
    }

    @Test
    fun wireMappingMatchesGamepadHidForSticksTriggersButtonsAndHat() {
        val state = RemotePadState(
            seq = 1,
            lx = 0.5f,
            ly = -0.5f,
            rx = 1f,
            ry = -1f,
            lt = 0.5f,
            rt = 1f,
            buttons = GamepadHid.BTN_A or GamepadHid.BTN_R1 or GamepadHid.BTN_THUMBR,
            hat = 6,
        )
        val wire = RemotePad.toGamepadInts(state)
        assertEquals(GamepadHid.stickFloatToU16(0.5f), wire.lx)
        assertEquals(GamepadHid.stickFloatToU16(-0.5f), wire.ly)
        assertEquals(GamepadHid.STICK_MAX, wire.rx)
        assertEquals(0, wire.ry)
        assertEquals(GamepadHid.triggerFloatToU15(0.5f), wire.lt)
        assertEquals(GamepadHid.TRIGGER_MAX, wire.rt)
        assertEquals(state.buttons, wire.buttons)
        assertEquals(6, wire.hat)
    }

    @Test
    fun yAxisPositiveIsDownAndNegativeIsUp() {
        val down = RemotePad.toGamepadInts(RemotePad.NEUTRAL.copy(seq = 1, ly = 1f, lt = 0f))
        val up = RemotePad.toGamepadInts(RemotePad.NEUTRAL.copy(seq = 1, ly = -1f))
        val center = RemotePad.neutralWire().ly
        assertTrue(down.ly > center)
        assertTrue(up.ly < center)
        assertEquals(GamepadHid.STICK_MAX, down.ly)
        assertEquals(0, up.ly)
    }

    @Test
    fun toGamepadIntsNeutralizesInvalidStateFields() {
        val bad = RemotePadState(
            seq = 1,
            lx = Float.NaN,
            ly = Float.POSITIVE_INFINITY,
            rx = Float.NEGATIVE_INFINITY,
            ry = Float.NaN,
            lt = Float.NaN,
            rt = Float.NEGATIVE_INFINITY,
            buttons = -1,
            hat = 12,
        )
        val wire = RemotePad.toGamepadInts(bad)
        assertEquals(0, wire.buttons)
        assertEquals(0, wire.hat)
        assertEquals(GamepadHid.STICK_CENTER, wire.lx)
        assertEquals(GamepadHid.STICK_CENTER, wire.ly)
        assertEquals(GamepadHid.STICK_CENTER, wire.rx)
        assertEquals(GamepadHid.STICK_CENTER, wire.ry)
        assertEquals(0, wire.lt)
        assertEquals(0, wire.rt)
    }

    @Test
    fun toGamepadIntsClampsOutOfRangeStateAndMasksButtons() {
        val state = RemotePadState(
            seq = 1,
            lx = 10f,
            ly = -10f,
            rx = 0.5f,
            ry = -0.5f,
            lt = 7f,
            rt = -2f,
            buttons = 0x7FF or 0x800,
            hat = 3,
        )
        val wire = RemotePad.toGamepadInts(state)
        assertEquals(GamepadHid.STICK_MAX, wire.lx)
        assertEquals(0, wire.ly)
        assertEquals(GamepadHid.stickFloatToU16(0.5f), wire.rx)
        assertEquals(GamepadHid.stickFloatToU16(-0.5f), wire.ry)
        assertEquals(GamepadHid.TRIGGER_MAX, wire.lt)
        assertEquals(0, wire.rt)
        assertEquals(0x7FF, wire.buttons)
        assertEquals(3, wire.hat)
    }

    @Test
    fun isNeutralIgnoresSeqAndDetectsAnyNonZeroInput() {
        assertTrue(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(seq = 999)))
        assertTrue(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(lx = -0.0f, lt = -0.0f)))
        assertFalse(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(lx = 0.01f)))
        assertFalse(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(ly = -0.01f)))
        assertFalse(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(rx = 0.01f)))
        assertFalse(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(ry = 0.01f)))
        assertFalse(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(lt = 0.01f)))
        assertFalse(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(rt = 0.01f)))
        assertFalse(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(buttons = GamepadHid.BTN_B)))
        assertFalse(RemotePad.isNeutral(RemotePad.NEUTRAL.copy(hat = 1)))
    }

    @Test
    fun neutralWireEqualsWireOfNeutralState() {
        assertEquals(RemotePad.toGamepadInts(RemotePad.NEUTRAL), RemotePad.neutralWire())
        val seqDifferent = RemotePad.NEUTRAL.copy(seq = 12345)
        assertEquals(RemotePad.neutralWire(), RemotePad.toGamepadInts(seqDifferent))
        assertNotEquals(RemotePad.toGamepadInts(RemotePad.NEUTRAL), RemotePad.toGamepadInts(RemotePad.NEUTRAL.copy(lx = 1f)))
    }
}
