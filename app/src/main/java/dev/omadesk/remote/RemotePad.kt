package dev.omadesk.remote

import dev.omadesk.shell.GamepadHid

/**
 * Normalized gamepad snapshot sent by a remote `gamepad` client (`{"type":"pad",...}`).
 *
 * Axes: lx/ly/rx/ry in -1..1 (y positive = down, standard browser Gamepad API convention).
 * Triggers: lt/rt in 0..1. Buttons: GamepadHid bitmask (0..0x7FF). Hat: 0 neutral, 1..8 clockwise
 * from north (Xbox HID convention).
 */
data class RemotePadState(
    val seq: Long,
    val lx: Float,
    val ly: Float,
    val rx: Float,
    val ry: Float,
    val lt: Float,
    val rt: Float,
    val buttons: Int,
    val hat: Int,
)

/** HID/uinput-ready integers for `ShellClient.remoteSlotGamepad`. */
data class RemoteGamepadWire(
    val buttons: Int,
    val hat: Int,
    val lx: Int,
    val ly: Int,
    val rx: Int,
    val ry: Int,
    val lt: Int,
    val rt: Int,
)

/** Pure-JVM validation/clamping/mapping for remote pad snapshots. */
object RemotePad {
    private const val MAX_SEQ = 0xFFFF_FFFFL
    private const val MAX_EXACT_DOUBLE_INT = 9_007_199_254_740_991.0

    /** Neutral snapshot: seq 0, centered sticks, released triggers, no buttons, neutral hat. */
    val NEUTRAL: RemotePadState = RemotePadState(
        seq = 0L,
        lx = 0f,
        ly = 0f,
        rx = 0f,
        ry = 0f,
        lt = 0f,
        rt = 0f,
        buttons = 0,
        hat = 0,
    )

    /** Neutral HID wire values: center sticks, zero triggers/buttons, neutral hat. */
    fun neutralWire(): RemoteGamepadWire = toGamepadInts(NEUTRAL)

    /** True when all inputs are neutral (seq is ignored). */
    fun isNeutral(state: RemotePadState): Boolean =
        state.lx == 0f && state.ly == 0f && state.rx == 0f && state.ry == 0f &&
            state.lt == 0f && state.rt == 0f && state.buttons == 0 && state.hat == 0

    /**
     * Build a validated snapshot from decoded JSON fields.
     *
     * Returns null only when [seq] is missing, non-numeric, non-finite, fractional, negative or
     * above uint32. All other fields default to neutral when missing/non-numeric, reject non-finite
     * values to neutral, and clamp to their valid ranges (axes -1..1, triggers 0..1, buttons
     * masked with [GamepadHid.VALID_BUTTON_MASK], hat 0..8 else 0).
     */
    fun fromFields(
        seq: Number?,
        lx: Number? = null,
        ly: Number? = null,
        rx: Number? = null,
        ry: Number? = null,
        lt: Number? = null,
        rt: Number? = null,
        buttons: Number? = null,
        hat: Number? = null,
    ): RemotePadState? {
        val seqValue = parseSeq(seq) ?: return null
        return RemotePadState(
            seq = seqValue,
            lx = axis(lx),
            ly = axis(ly),
            rx = axis(rx),
            ry = axis(ry),
            lt = trigger(lt),
            rt = trigger(rt),
            buttons = buttonMask(buttons),
            hat = hatValue(hat),
        )
    }

    /**
     * Parse an already-decoded `pad` message map. Wrong/missing field types neutralize that field;
     * invalid [seq] (or [previousSeq] >= seq, i.e. stale/out-of-order) returns null.
     */
    fun parse(obj: Map<String, Any?>, previousSeq: Long? = null): RemotePadState? {
        val state = fromFields(
            seq = obj["seq"] as? Number,
            lx = obj["lx"] as? Number,
            ly = obj["ly"] as? Number,
            rx = obj["rx"] as? Number,
            ry = obj["ry"] as? Number,
            lt = obj["lt"] as? Number,
            rt = obj["rt"] as? Number,
            buttons = obj["buttons"] as? Number,
            hat = obj["hat"] as? Number,
        ) ?: return null
        if (previousSeq != null && state.seq <= previousSeq) return null
        return state
    }

    /** Map a snapshot to HID values: sticks via stickFloatToU16, triggers via triggerFloatToU15. */
    fun toGamepadInts(state: RemotePadState): RemoteGamepadWire = RemoteGamepadWire(
        buttons = if (state.buttons < 0) 0 else state.buttons and GamepadHid.VALID_BUTTON_MASK,
        hat = if (state.hat in 0..8) state.hat else 0,
        lx = GamepadHid.stickFloatToU16(axis(state.lx)),
        ly = GamepadHid.stickFloatToU16(axis(state.ly)),
        rx = GamepadHid.stickFloatToU16(axis(state.rx)),
        ry = GamepadHid.stickFloatToU16(axis(state.ry)),
        lt = GamepadHid.triggerFloatToU15(trigger(state.lt)),
        rt = GamepadHid.triggerFloatToU15(trigger(state.rt)),
    )

    private fun parseSeq(seq: Number?): Long? {
        if (seq == null) return null
        val d = seq.toDouble()
        if (!d.isFinite() || d < 0.0 || d > MAX_SEQ) return null
        if (d != kotlin.math.floor(d)) return null
        return d.toLong()
    }

    private fun axis(value: Number?): Float {
        val d = value?.toDouble() ?: return 0f
        if (!d.isFinite()) return 0f
        return d.coerceIn(-1.0, 1.0).toFloat()
    }

    private fun trigger(value: Number?): Float {
        val d = value?.toDouble() ?: return 0f
        if (!d.isFinite()) return 0f
        return d.coerceIn(0.0, 1.0).toFloat()
    }

    private fun buttonMask(value: Number?): Int {
        val d = value?.toDouble() ?: return 0
        if (!d.isFinite() || d < 0.0 || d > MAX_EXACT_DOUBLE_INT) return 0
        return d.toLong().toInt() and GamepadHid.VALID_BUTTON_MASK
    }

    private fun hatValue(value: Number?): Int {
        val d = value?.toDouble() ?: return 0
        if (!d.isFinite()) return 0
        val v = d.toInt()
        return if (v in 0..8) v else 0
    }
}
