package dev.omadesk.wm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskHotplugPolicyTest {
    private fun ok(
        displayId: Int = 12,
        isDefault: Boolean = false,
        deskRunning: Boolean = false,
        failures: Int = 3,
        alreadyRebound: Boolean = false,
        canWrite: Boolean = true,
        since: Long = 15_000L,
    ) = DeskHotplugPolicy.shouldRebind(displayId, isDefault, deskRunning, failures, alreadyRebound, canWrite, since)

    @Test
    fun rebindsOnceAfterThreeFailuresOnSecondaryDisplay() {
        assertTrue(ok())
        assertFalse("default display", ok(displayId = 0, isDefault = true))
        assertFalse("flag says default", ok(isDefault = true))
        assertFalse("desk already running", ok(deskRunning = true))
        assertFalse("too few failures", ok(failures = 2))
        assertFalse("already rebound this display", ok(alreadyRebound = true))
        assertFalse("no WRITE_SECURE_SETTINGS", ok(canWrite = false))
        assertFalse("cooldown", ok(since = 14_999L))
    }

    @Test
    fun thresholdsAreStable() {
        assertTrue(DeskHotplugPolicy.REBIND_AFTER_FAILURES >= 2)
        assertTrue(DeskHotplugPolicy.REBIND_COOLDOWN_MS >= 5_000L)
    }
}
