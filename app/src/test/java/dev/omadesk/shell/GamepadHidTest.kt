package dev.omadesk.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GamepadHidTest {
    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    @Test
    fun reportDescriptorHasExpectedLengthAndUnsigned65535Max() {
        assertEquals(86, GamepadHid.REPORT_DESCRIPTOR.size)
        // Verify Logical Maximum (65535) uses 4-byte 0x27 encoding, never signed 0x26 0xFF 0xFF (-1).
        val rd = GamepadHid.REPORT_DESCRIPTOR
        var found = false
        for (i in 0..rd.size - 5) {
            if (rd[i] == 0x27.toByte() && rd[i + 1] == 0xFF.toByte() && rd[i + 2] == 0xFF.toByte() &&
                rd[i + 3] == 0x00.toByte() && rd[i + 4] == 0x00.toByte()
            ) {
                found = true
            }
        }
        assertTrue("Expected 4-byte 0x27 0xFF 0xFF 0x00 0x00 logical max", found)
    }

    @Test
    fun create2PacketMatchesKernelStructOffsets() {
        val pkt = GamepadHid.buildCreate2Packet()
        assertEquals(280 + 86, pkt.size)
        assertEquals(GamepadHid.UHID_CREATE2, GamepadHid.readLe32(pkt, 0))
        assertEquals(GamepadHid.NAME, pkt.copyOfRange(4, 4 + GamepadHid.NAME.length).decodeToString())
        assertEquals(0, pkt[4 + GamepadHid.NAME.length].toInt())
        assertEquals("omadesk:gamepad", pkt.copyOfRange(132, 147).decodeToString())
        assertEquals(0, pkt[147].toInt())
        assertEquals(86, le16(pkt, 260))
        assertEquals(GamepadHid.BUS_USB, le16(pkt, 262))
        assertEquals(GamepadHid.VID, GamepadHid.readLe32(pkt, 264))
        assertEquals(GamepadHid.PID, GamepadHid.readLe32(pkt, 268))
        assertEquals(GamepadHid.VERSION, GamepadHid.readLe32(pkt, 272))
        assertEquals(0, GamepadHid.readLe32(pkt, 276))
        assertEquals(GamepadHid.REPORT_DESCRIPTOR.toList(), pkt.copyOfRange(280, pkt.size).toList())
    }

    @Test
    fun input2PacketMasksOutLinuxGapAndTriggerBits() {
        val out = ByteArray(GamepadHid.INPUT2_PACKET_SIZE)
        val dirtyMask = 0xFFFF // includes forbidden bits 2 (BTN_C), 5 (BTN_Z), 8/9 (L2/R2), 15
        GamepadHid.writeInput2Packet(
            out = out,
            buttons = dirtyMask,
            hat = 3,
            lx = 0,
            ly = GamepadHid.STICK_MAX,
            rx = GamepadHid.STICK_CENTER,
            ry = 12345,
            lt = 1000,
            rt = GamepadHid.TRIGGER_MAX,
        )
        assertEquals(GamepadHid.UHID_INPUT2, GamepadHid.readLe32(out, 0))
        assertEquals(GamepadHid.REPORT_SIZE, le16(out, 4))
        assertEquals(0, le16(out, 6))
        assertEquals(GamepadHid.STICK_MAX, le16(out, 8))
        assertEquals(GamepadHid.STICK_CENTER, le16(out, 10))
        assertEquals(12345, le16(out, 12))
        assertEquals(1000, le16(out, 14))
        assertEquals(GamepadHid.TRIGGER_MAX, le16(out, 16))
        assertEquals(GamepadHid.VALID_BUTTON_MASK, le16(out, 18))
        assertEquals(0, le16(out, 18) and (1 shl 2))
        assertEquals(0, le16(out, 18) and (1 shl 5))
        assertEquals(0, le16(out, 18) and (1 shl 8))
        assertEquals(0, le16(out, 18) and (1 shl 9))
        assertEquals(0, le16(out, 18) and (1 shl 15))
        assertEquals(3, out[20].toInt())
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
    fun input2PacketSanitizesOutOfRangeHatToNeutral() {
        val out = ByteArray(GamepadHid.INPUT2_PACKET_SIZE)
        for (bad in listOf(-100, -1, 9, 15, 16, 99, Int.MIN_VALUE, Int.MAX_VALUE)) {
            GamepadHid.writeInput2Packet(
                out = out,
                buttons = 0,
                hat = bad,
                lx = GamepadHid.STICK_CENTER,
                ly = GamepadHid.STICK_CENTER,
                rx = GamepadHid.STICK_CENTER,
                ry = GamepadHid.STICK_CENTER,
                lt = 0,
                rt = 0,
            )
            assertEquals("hat=$bad must map to neutral 0", 0, out[20].toInt())
        }
        for (valid in 0..8) {
            GamepadHid.writeInput2Packet(
                out = out,
                buttons = 0,
                hat = valid,
                lx = 0,
                ly = 0,
                rx = 0,
                ry = 0,
                lt = 0,
                rt = 0,
            )
            assertEquals(valid, out[20].toInt())
        }
    }
}
