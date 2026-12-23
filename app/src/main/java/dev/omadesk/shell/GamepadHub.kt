package dev.omadesk.shell

/**
 * Pure-Kotlin helpers for multi-slot virtual uinput gamepads. Zero Android imports so it is
 * JVM-unit-tested.
 *
 * Slot 0 is the local phone gamepad and keeps the exact legacy identity and register/inject bytes
 * from [GamepadHid]. Slots 1..7 are independent remote-player pads: each owns uinput id
 * `9 + slot` and a distinct name ("Omadesk Remote Pad <slot>") while sharing the Xbox 360
 * VID/PID, descriptor layout and FF_RUMBLE capability.
 */
object GamepadHub {
    const val LOCAL_SLOT = 0
    const val FIRST_REMOTE_SLOT = 1
    const val MAX_SLOT = 7
    const val SLOT_COUNT = 8
    const val REMOTE_NAME_PREFIX = "Omadesk Remote Pad "

    fun isValidSlot(slot: Int): Boolean = slot in LOCAL_SLOT..MAX_SLOT

    fun isRemoteSlot(slot: Int): Boolean = slot in FIRST_REMOTE_SLOT..MAX_SLOT

    fun nameForSlot(slot: Int): String {
        require(isValidSlot(slot)) { "bad gamepad slot $slot" }
        return if (slot == LOCAL_SLOT) GamepadHid.NAME else "$REMOTE_NAME_PREFIX$slot"
    }

    /** Uinput JSON protocol id; slot 0 stays [GamepadHid.UINPUT_ID] (9), remote slots are 10..16. */
    fun uinputIdForSlot(slot: Int): Int {
        require(isValidSlot(slot)) { "bad gamepad slot $slot" }
        return GamepadHid.UINPUT_ID + slot
    }

    /**
     * Register JSON for [slot]. Slot 0 returns [GamepadHid.buildUinputRegisterJson] byte-for-byte;
     * remote slots reuse the same capability/abs template with their own id and name.
     */
    fun buildUinputRegisterJson(slot: Int): String {
        require(isValidSlot(slot)) { "bad gamepad slot $slot" }
        if (slot == LOCAL_SLOT) return GamepadHid.buildUinputRegisterJson()
        val base = GamepadHid.buildUinputRegisterJson()
        val localPrefix = """{"id":${GamepadHid.UINPUT_ID},"command":"register","name":"${GamepadHid.NAME}","""
        require(base.startsWith(localPrefix)) { "unexpected GamepadHid register template" }
        return """{"id":${uinputIdForSlot(slot)},"command":"register","name":"${nameForSlot(slot)}",""" +
            base.substring(localPrefix.length)
    }

    /** Inject command for [slot] (the uinput tool addresses the registered pad by its id). */
    fun buildInjectJson(slot: Int, events: List<Int>): String {
        require(isValidSlot(slot)) { "bad gamepad slot $slot" }
        if (slot == LOCAL_SLOT) return GamepadHid.buildInjectJson(events)
        val sb = StringBuilder(64 + events.size * 5)
        sb.append("""{"id":${uinputIdForSlot(slot)},"command":"inject","events":[""")
        for (i in events.indices) {
            if (i > 0) sb.append(',')
            sb.append(events[i])
        }
        sb.append("]}")
        return sb.toString()
    }

    /** Sanitized XInput-style pad snapshot (buttons mask, hat 0..8, sticks 0..65535, triggers 0..32767). */
    data class PadState(
        val buttons: Int,
        val hat: Int,
        val lx: Int,
        val ly: Int,
        val rx: Int,
        val ry: Int,
        val lt: Int,
        val rt: Int,
    )

    val NEUTRAL = PadState(
        buttons = 0,
        hat = 0,
        lx = GamepadHid.STICK_CENTER,
        ly = GamepadHid.STICK_CENTER,
        rx = GamepadHid.STICK_CENTER,
        ry = GamepadHid.STICK_CENTER,
        lt = 0,
        rt = 0,
    )

    /** Clamp/mask inputs exactly like the legacy gamepad path. Non-hat codes above 8 resolve neutral in hatAxes. */
    fun sanitize(
        buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int,
    ): PadState = PadState(
        buttons = buttons and GamepadHid.VALID_BUTTON_MASK,
        hat = hat and 0x0F,
        lx = lx.coerceIn(0, GamepadHid.STICK_MAX),
        ly = ly.coerceIn(0, GamepadHid.STICK_MAX),
        rx = rx.coerceIn(0, GamepadHid.STICK_MAX),
        ry = ry.coerceIn(0, GamepadHid.STICK_MAX),
        lt = lt.coerceIn(0, GamepadHid.TRIGGER_MAX),
        rt = rt.coerceIn(0, GamepadHid.TRIGGER_MAX),
    )
}
