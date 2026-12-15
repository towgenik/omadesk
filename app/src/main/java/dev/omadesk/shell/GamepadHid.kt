package dev.omadesk.shell

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-Kotlin HID protocol, report descriptor, and UHID packet builders for a kernel-level
 * virtual Xbox 360 USB gamepad (`/dev/uhid`). Zero Android imports so it is JVM-unit-tested.
 */
object GamepadHid {
    // Linux /dev/uhid constants (<linux/uhid.h>)
    const val UHID_DESTROY = 1
    const val UHID_START = 2
    const val UHID_STOP = 3
    const val UHID_OPEN = 4
    const val UHID_CLOSE = 5
    const val UHID_OUTPUT = 6
    const val UHID_CREATE2 = 11
    const val UHID_INPUT2 = 12
    const val UHID_EVENT_SIZE = 4380

    // USB bus ensures InputDevice.isExternal() == true and InputDevice.isVirtual() == false.
    const val BUS_USB = 0x0003
    const val VID = 0x045E
    const val PID = 0x028E
    const val VERSION = 0x0114
    const val NAME = "Omadesk Virtual Xbox 360 Pad"
    const val PHYS = "omadesk:gamepad"

    /**
     * Linux hid-input.c maps Usage Page 0x09 Button 1..16 sequentially from BTN_GAMEPAD (304):
     *   bit 0: BTN_A (304)
     *   bit 1: BTN_B (305)
     *   bit 2: BTN_C (306) -- unused gap, must stay 0
     *   bit 3: BTN_X (307)
     *   bit 4: BTN_Y (308)
     *   bit 5: BTN_Z (309) -- unused gap, must stay 0
     *   bit 6: BTN_TL (310) -> BUTTON_L1
     *   bit 7: BTN_TR (311) -> BUTTON_R1
     *   bit 8: BTN_TL2 (312) -- unused (triggers are analog axes; SDL3 maps 312 to MISC1!)
     *   bit 9: BTN_TR2 (313) -- unused
     *   bit 10: BTN_SELECT (314)
     *   bit 11: BTN_START (315)
     *   bit 12: BTN_MODE (316)
     *   bit 13: BTN_THUMBL (317)
     *   bit 14: BTN_THUMBR (318)
     *   bit 15: undefined (319) -- must stay 0
     */
    const val BTN_A = 1 shl 0
    const val BTN_B = 1 shl 1
    const val BTN_X = 1 shl 3
    const val BTN_Y = 1 shl 4
    const val BTN_L1 = 1 shl 6
    const val BTN_R1 = 1 shl 7
    const val BTN_SELECT = 1 shl 10
    const val BTN_START = 1 shl 11
    const val BTN_MODE = 1 shl 12
    const val BTN_THUMBL = 1 shl 13
    const val BTN_THUMBR = 1 shl 14

    const val VALID_BUTTON_MASK =
        BTN_A or BTN_B or BTN_X or BTN_Y or
            BTN_L1 or BTN_R1 or
            BTN_SELECT or BTN_START or BTN_MODE or
            BTN_THUMBL or BTN_THUMBR

    // 4-bit D-pad cardinal mask for hatFromMask()
    const val DPAD_UP = 1 shl 0
    const val DPAD_RIGHT = 1 shl 1
    const val DPAD_DOWN = 1 shl 2
    const val DPAD_LEFT = 1 shl 3

    const val STICK_CENTER = 32768
    const val STICK_MAX = 65535
    const val TRIGGER_MAX = 32767
    const val REPORT_SIZE = 15
    const val INPUT2_PACKET_SIZE = 6 + REPORT_SIZE

    // Android Vendor_045e_Product_028e.kl sets `flat 4096` (~12.5% of 32767.5) independently per
    // stick axis. Lift non-zero virtual stick magnitudes above that square deadzone with an
    // angle-aware floor so even 45-degree deflections clear flat 4096 on both axes.
    private const val FLAT_LIFT = 0.135f
    private const val MAX_LIFT = 0.22f

    /**
     * 86-byte HID Report Descriptor matching Android's Vendor_045e_Product_028e.kl:
     * - bytes 0..7:   X, Y, Rx, Ry (16-bit unsigned 0..65535 -> Left X/Y, Right X/Y)
     * - bytes 8..11:  Z, Rz (16-bit unsigned 0..32767 -> LTRIGGER, RTRIGGER)
     * - bytes 12..13: 16 buttons (Usage Page 0x09, 1..16)
     * - byte 14:      4-bit Hat Switch (1..8 clockwise from N, 0 = neutral) + 4-bit const pad
     */
    val REPORT_DESCRIPTOR = byteArrayOf(
        0x05, 0x01,                         // Usage Page (Generic Desktop)
        0x09, 0x05,                         // Usage (Game Pad)
        0xA1.toByte(), 0x01,                // Collection (Application)
        0xA1.toByte(), 0x00,                //   Collection (Physical)

        // Left Stick (X, Y) + Right Stick (Rx -> AXIS_Z, Ry -> AXIS_RZ)
        0x05, 0x01,                         //     Usage Page (Generic Desktop)
        0x09, 0x30,                         //     Usage (X)
        0x09, 0x31,                         //     Usage (Y)
        0x09, 0x33,                         //     Usage (Rx)
        0x09, 0x34,                         //     Usage (Ry)
        0x15, 0x00,                         //     Logical Minimum (0)
        0x27, 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00, // Logical Maximum (65535)
        0x75, 0x10,                         //     Report Size (16)
        0x95.toByte(), 0x04,                //     Report Count (4)
        0x81.toByte(), 0x02,                //     Input (Data, Variable, Absolute)

        // Analog Triggers (Z -> AXIS_LTRIGGER, Rz -> AXIS_RTRIGGER)
        0x05, 0x01,                         //     Usage Page (Generic Desktop)
        0x09, 0x32,                         //     Usage (Z)
        0x09, 0x35,                         //     Usage (Rz)
        0x15, 0x00,                         //     Logical Minimum (0)
        0x26, 0xFF.toByte(), 0x7F,          //     Logical Maximum (32767)
        0x75, 0x10,                         //     Report Size (16)
        0x95.toByte(), 0x02,                //     Report Count (2)
        0x81.toByte(), 0x02,                //     Input (Data, Variable, Absolute)

        // 16 Buttons
        0x05, 0x09,                         //     Usage Page (Button)
        0x19, 0x01,                         //     Usage Minimum (1)
        0x29, 0x10,                         //     Usage Maximum (16)
        0x15, 0x00,                         //     Logical Minimum (0)
        0x25, 0x01,                         //     Logical Maximum (1)
        0x95.toByte(), 0x10,                //     Report Count (16)
        0x75, 0x01,                         //     Report Size (1)
        0x81.toByte(), 0x02,                //     Input (Data, Variable, Absolute)

        // D-Pad Hat Switch (4 bits) + 4-bit Constant Padding
        0x05, 0x01,                         //     Usage Page (Generic Desktop)
        0x09, 0x39,                         //     Usage (Hat switch)
        0x15, 0x01,                         //     Logical Minimum (1)
        0x25, 0x08,                         //     Logical Maximum (8)
        0x75, 0x04,                         //     Report Size (4)
        0x95.toByte(), 0x01,                //     Report Count (1)
        0x81.toByte(), 0x42,                //     Input (Data, Variable, Absolute, Null State)
        0x75, 0x04,                         //     Report Size (4)
        0x95.toByte(), 0x01,                //     Report Count (1)
        0x81.toByte(), 0x03,                //     Input (Constant)

        0xC0.toByte(),                      //   End Collection
        0xC0.toByte(),                      // End Collection
    )

    /** Convert a 4-bit cardinal D-pad mask into a HID Hat Switch value (0=neutral, 1..8 clockwise from N). */
    fun hatFromMask(mask: Int): Int {
        var n = (mask and DPAD_UP) != 0
        var s = (mask and DPAD_DOWN) != 0
        var e = (mask and DPAD_RIGHT) != 0
        var w = (mask and DPAD_LEFT) != 0
        if (n && s) { n = false; s = false }
        if (e && w) { e = false; w = false }
        return when {
            n && e -> 2
            s && e -> 4
            s && w -> 6
            n && w -> 8
            n -> 1
            e -> 3
            s -> 5
            w -> 7
            else -> 0
        }
    }

    /** Map normalized 2D stick vector `[-1..1, -1..1]` to packed `(ly shl 16) or lx` in `0..65535`. */
    fun stickVecToU16(x: Float, y: Float): Int {
        val center = (STICK_CENTER shl 16) or STICK_CENTER
        if (!x.isFinite() || !y.isFinite()) return center
        val m = hypot(x.toDouble(), y.toDouble())
        if (m <= 0.0001) return center
        val clamped = m.coerceAtMost(1.0).toFloat()
        val dirX = (x.toDouble() / m).toFloat()
        val dirY = (y.toDouble() / m).toFloat()
        val axisScale = maxOf(abs(dirX), abs(dirY))
        if (!axisScale.isFinite() || axisScale <= 0f) return center
        // Lift radially, but raise the floor by 1/max(|dirX|, |dirY|) so the weaker axis still
        // clears Android's per-axis `flat 4096` deadzone (e.g. 45 degrees: 0.135 / 0.7071).
        val minLift = (FLAT_LIFT / axisScale).coerceAtMost(MAX_LIFT)
        val lifted = minLift + (1f - minLift) * clamped
        val nx = (dirX * lifted).coerceIn(-1f, 1f)
        val ny = (dirY * lifted).coerceIn(-1f, 1f)
        val ux = stickFloatToU16(nx)
        val uy = stickFloatToU16(ny)
        return (uy shl 16) or ux
    }

    fun stickFloatToU16(v: Float): Int {
        val c = v.coerceIn(-1f, 1f)
        if (c == 0f) return STICK_CENTER
        return if (c < 0f) {
            ((1f + c) * STICK_CENTER).toInt().coerceIn(0, STICK_CENTER)
        } else {
            (STICK_CENTER + c * (STICK_MAX - STICK_CENTER)).toInt().coerceIn(STICK_CENTER, STICK_MAX)
        }
    }

    fun triggerFloatToU15(v: Float): Int = (v.coerceIn(0f, 1f) * TRIGGER_MAX).toInt().coerceIn(0, TRIGGER_MAX)

    fun buildCreate2Packet(
        name: String = NAME,
        phys: String = PHYS,
        uniq: String = "",
        bus: Int = BUS_USB,
        vid: Int = VID,
        pid: Int = PID,
        version: Int = VERSION,
        rd: ByteArray = REPORT_DESCRIPTOR,
    ): ByteArray {
        val out = ByteArray(280 + rd.size)
        putLe32(out, 0, UHID_CREATE2)
        putAsciiZ(out, 4, 128, name)
        putAsciiZ(out, 132, 64, phys)
        putAsciiZ(out, 196, 64, uniq)
        putLe16(out, 260, rd.size)
        putLe16(out, 262, bus)
        putLe32(out, 264, vid)
        putLe32(out, 268, pid)
        putLe32(out, 272, version)
        putLe32(out, 276, 0) // country
        rd.copyInto(out, 280)
        return out
    }

    /** Zero-allocation write of a 21-byte `UHID_INPUT2` event into [out]. */
    fun writeInput2Packet(
        out: ByteArray,
        buttons: Int,
        hat: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        lt: Int,
        rt: Int,
    ) {
        putLe32(out, 0, UHID_INPUT2)
        putLe16(out, 4, REPORT_SIZE)
        putLe16(out, 6, lx.coerceIn(0, STICK_MAX))
        putLe16(out, 8, ly.coerceIn(0, STICK_MAX))
        putLe16(out, 10, rx.coerceIn(0, STICK_MAX))
        putLe16(out, 12, ry.coerceIn(0, STICK_MAX))
        putLe16(out, 14, lt.coerceIn(0, TRIGGER_MAX))
        putLe16(out, 16, rt.coerceIn(0, TRIGGER_MAX))
        putLe16(out, 18, buttons and VALID_BUTTON_MASK)
        out[20] = (if (hat in 1..8) hat else 0).toByte()
    }

    fun buildDestroyPacket(): ByteArray = ByteArray(4).also { putLe32(it, 0, UHID_DESTROY) }

    fun readLe32(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)

    private fun putLe16(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun putLe32(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun putAsciiZ(buf: ByteArray, off: Int, maxLen: Int, s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        val n = minOf(bytes.size, maxLen - 1)
        bytes.copyInto(buf, off, 0, n)
        buf[off + n] = 0
    }
}
