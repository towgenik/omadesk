package dev.omadesk.touchpad

/**
 * Pure haptics/rumble policy for the touchpad and virtual gamepad.
 *
 * Local button/deck/keyboard/gamepad-button haptics and game-originated force-feedback rumble are separate
 * user settings: disabling local haptics keeps game rumble, and local haptics are suppressed while a game
 * rumble is active so the two do not stack.
 */
object HapticsPolicy {
    /**
     * Resolve the first-run rumble preference. An explicit stored value wins; when it was never stored
     * (null), the legacy shared touchpad haptics setting seeds it once.
     */
    fun migratedRumble(explicit: Boolean?, legacyHaptics: Boolean): Boolean = explicit ?: legacyHaptics

    /** Whether local button/deck/keyboard haptics should fire right now. */
    fun localEnabled(localHaptics: Boolean, rumbleActive: Boolean): Boolean = localHaptics && !rumbleActive

    /** Whether a game-originated rumble request should play on the phone vibrator. */
    fun rumbleEnabled(
        gamepadRumble: Boolean,
        level: Int,
        hasVibrator: Boolean,
        systemVibratesInputDevices: Boolean,
    ): Boolean = gamepadRumble && level > 0 && hasVibrator && !systemVibratesInputDevices
}
