package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Test

class HapticsPolicyTest {
    @Test fun migratedRumbleUsesExplicitValueOrFallsBackToLegacyHaptics() {
        assertEquals(true, HapticsPolicy.migratedRumble(true, true))
        assertEquals(true, HapticsPolicy.migratedRumble(true, false))
        assertEquals(false, HapticsPolicy.migratedRumble(false, true))
        assertEquals(false, HapticsPolicy.migratedRumble(false, false))
        assertEquals(true, HapticsPolicy.migratedRumble(null, true))
        assertEquals(false, HapticsPolicy.migratedRumble(null, false))
    }

    @Test fun localHapticsRespectLocalToggleAndRumbleSuppression() {
        assertEquals(true, HapticsPolicy.localEnabled(localHaptics = true, rumbleActive = false))
        assertEquals(false, HapticsPolicy.localEnabled(localHaptics = true, rumbleActive = true))
        assertEquals(false, HapticsPolicy.localEnabled(localHaptics = false, rumbleActive = false))
        assertEquals(false, HapticsPolicy.localEnabled(localHaptics = false, rumbleActive = true))
    }

    @Test fun rumbleRequiresToggleLevelVibratorAndNoSystemForwarding() {
        assertEquals(
            true,
            HapticsPolicy.rumbleEnabled(
                gamepadRumble = true,
                level = 1,
                hasVibrator = true,
                systemVibratesInputDevices = false,
            ),
        )
        assertEquals(
            true,
            HapticsPolicy.rumbleEnabled(
                gamepadRumble = true,
                level = 255,
                hasVibrator = true,
                systemVibratesInputDevices = false,
            ),
        )
        for (args in listOf(
            RumbleCase(gamepadRumble = false, level = 255, hasVibrator = true, systemVibratesInputDevices = false),
            RumbleCase(gamepadRumble = true, level = 0, hasVibrator = true, systemVibratesInputDevices = false),
            RumbleCase(gamepadRumble = true, level = -5, hasVibrator = true, systemVibratesInputDevices = false),
            RumbleCase(gamepadRumble = true, level = 255, hasVibrator = false, systemVibratesInputDevices = false),
            RumbleCase(gamepadRumble = true, level = 255, hasVibrator = true, systemVibratesInputDevices = true),
            RumbleCase(gamepadRumble = false, level = 0, hasVibrator = false, systemVibratesInputDevices = true),
        )) {
            assertEquals(
                false,
                HapticsPolicy.rumbleEnabled(args.gamepadRumble, args.level, args.hasVibrator, args.systemVibratesInputDevices),
            )
        }
    }

    private data class RumbleCase(
        val gamepadRumble: Boolean,
        val level: Int,
        val hasVibrator: Boolean,
        val systemVibratesInputDevices: Boolean,
    )
}
