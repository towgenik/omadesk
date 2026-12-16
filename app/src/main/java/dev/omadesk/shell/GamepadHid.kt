package dev.omadesk.shell

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-Kotlin protocol helpers for the virtual USB Xbox 360 gamepad registered through Android's
 * `uinput` command with force-feedback (`FF_RUMBLE`) capability. Zero Android imports so it is
 * JVM-unit-tested.
 */
object GamepadHid {
    const val NAME = "Omadesk Virtual Xbox 360 Pad"
    const val VID = 0x045E
    const val PID = 0x028E
    const val UINPUT_ID = 9

    // Linux evdev event/axis codes used by the uinput JSON protocol.
    const val EV_SYN = 0
    const val EV_KEY = 1
    const val EV_ABS = 3
    const val ABS_X = 0
    const val ABS_Y = 1
    const val ABS_Z = 2
    const val ABS_RX = 3
    const val ABS_RY = 4
    const val ABS_RZ = 5
    const val ABS_HAT0X = 16
    const val ABS_HAT0Y = 17
    const val FF_RUMBLE = 0x50

    // Logical button mask bits (not raw Linux key codes; see BUTTON_LINUX_CODES).
    const val BTN_A = 1 shl 0
    const val BTN_B = 1 shl 1
    const val BTN_X = 1 shl 2
    const val BTN_Y = 1 shl 3
    const val BTN_L1 = 1 shl 4
    const val BTN_R1 = 1 shl 5
    const val BTN_SELECT = 1 shl 6
    const val BTN_START = 1 shl 7
    const val BTN_THUMBL = 1 shl 8
    const val BTN_THUMBR = 1 shl 9
    const val BTN_MODE = 1 shl 10
    const val VALID_BUTTON_MASK = 0x7FF

    /**
     * Linux key codes mapped by Android's Vendor_045e_Product_028e.kl for bits 0..10:
     * A=304, B=305, X=307, Y=308, L1=310, R1=311, SELECT=314, START=315, MODE=316,
     * THUMBL=317, THUMBR=318.
     */
    val BUTTON_LINUX_CODES = intArrayOf(
        304, 305, 307, 308, 310, 311, 314, 315, 317, 318, 316,
    )

    // 4-bit D-pad cardinal mask for hatFromMask()
    const val DPAD_UP = 1 shl 0
    const val DPAD_RIGHT = 1 shl 1
    const val DPAD_DOWN = 1 shl 2
    const val DPAD_LEFT = 1 shl 3

    const val STICK_CENTER = 32768
    const val STICK_MAX = 65535
    const val TRIGGER_MAX = 32767

    // Android Vendor_045e_Product_028e.kl sets `flat 4096` (~12.5% of 32767.5) independently per
    // stick axis. Lift non-zero virtual stick magnitudes above that square deadzone with an
    // angle-aware floor so even 45-degree deflections clear flat 4096 on both axes.
    private const val FLAT_LIFT = 0.135f
    private const val MAX_LIFT = 0.22f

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

    /** Convert hat value 1..8 (or 0/neutral) to ABS_HAT0X, ABS_HAT0Y values (-1, 0, 1). */
    fun hatAxes(hat: Int): Pair<Int, Int> = when (hat) {
        1 -> 0 to -1
        2 -> 1 to -1
        3 -> 1 to 0
        4 -> 1 to 1
        5 -> 0 to 1
        6 -> -1 to 1
        7 -> -1 to 0
        8 -> -1 to -1
        else -> 0 to 0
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
        // Lift radially, but raise the floor by 1/max(|dirX|,|dirY|) so the weaker axis still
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

    /** Register JSON for `/system/bin/uinput -`: Xbox 360 identity, sticks/triggers/hat, and FF_RUMBLE. */
    fun buildUinputRegisterJson(): String = buildString {
        append("""{"id":$UINPUT_ID,"command":"register","name":""")
        append('"').append(NAME).append('"')
        append(""","vid":$VID,"pid":$PID,"bus":"usb","ff_effects_max":16,""")
        append(""""configuration":[""")
        append("""{"type":100,"data":[1,3,21]},""") // UI_SET_EVBIT: EV_KEY, EV_ABS, EV_FF
        append("""{"type":101,"data":[304,305,307,308,310,311,314,315,316,317,318]},""") // UI_SET_KEYBIT
        append("""{"type":103,"data":[0,1,2,3,4,5,16,17]},""") // UI_SET_ABSBIT
        append("""{"type":107,"data":[$FF_RUMBLE]}""") // UI_SET_FFBIT: FF_RUMBLE
        append("""],"abs_info":[""")
        fun abs(code: Int, value: Int, min: Int, max: Int, fuzz: Int, flat: Int) {
            append("""{"code":$code,"info":{"value":$value,"minimum":$min,"maximum":$max,"fuzz":$fuzz,"flat":$flat,"resolution":0}}""")
        }
        abs(ABS_X, 32768, 0, 65535, 255, 4095)
        append(',')
        abs(ABS_Y, 32768, 0, 65535, 255, 4095)
        append(',')
        abs(ABS_Z, 0, 0, 32767, 127, 2047)
        append(',')
        abs(ABS_RX, 32768, 0, 65535, 255, 4095)
        append(',')
        abs(ABS_RY, 32768, 0, 65535, 255, 4095)
        append(',')
        abs(ABS_RZ, 0, 0, 32767, 127, 2047)
        append(',')
        abs(ABS_HAT0X, 0, -1, 1, 0, 0)
        append(',')
        abs(ABS_HAT0Y, 0, -1, 1, 0, 0)
        append("""]}""")
    }

    /** Build one inject command from flat (type, code, value) triples. */
    fun buildInjectJson(events: List<Int>): String {
        val sb = StringBuilder(64 + events.size * 5)
        sb.append("""{"id":$UINPUT_ID,"command":"inject","events":[""")
        for (i in events.indices) {
            if (i > 0) sb.append(',')
            sb.append(events[i])
        }
        sb.append("]}")
        return sb.toString()
    }

    /**
     * Parse one JSON object emitted by the uinput tool for force-feedback playback; returns true for
     * `status > 0` (vibrating) and false for a stop, or null for unrelated objects.
     */
    fun parseUinputVibrating(obj: String): Boolean? {
        if (!obj.contains("\"reason\"") || !obj.contains("\"vibrating\"")) return null
        val m = Regex("\"status\"\\s*:\\s*(-?\\d+)").find(obj) ?: return null
        val status = m.groupValues[1].toIntOrNull() ?: return null
        return status > 0
    }
}
