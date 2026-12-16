package dev.omadesk.wm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskGuardPolicyTest {
    private fun b(l: Int, t: Int, r: Int, b: Int) = Box(l, t, r, b)

    private fun task(
        id: Int,
        bounds: Box,
        intended: Box? = b(0, 0, 100, 100),
        mode: Int = DeskGuardPolicy.MODE_WINDOW,
        eligible: Boolean = true,
        settled: Boolean = true,
    ) = GuardTask(id, bounds, mode, intended, eligible, settled)

    private fun sig(
        id: Int = 0,
        w: Int = 1280,
        h: Int = 720,
        density: Int = 160,
        rotation: Int = 0,
        pw: Int = 1280,
        ph: Int = 720,
        refresh: Float = 60f,
    ) = DisplaySig(id, w, h, density, rotation, pw, ph, refresh)

    // ---- display classification -------------------------------------------------------------------

    @Test fun phoneRotationIsDisplayZeroRotationChangeOnly() {
        val portrait = sig(rotation = 0)
        val landscape = sig(rotation = 1)
        assertTrue(landscape.phoneRotationFrom(portrait))
        assertTrue(portrait.phoneRotationFrom(landscape))
        assertFalse(landscape.phoneRotationFrom(null))
        val otherDisplay = sig(id = 10, rotation = 1)
        assertFalse(otherDisplay.phoneRotationFrom(sig(id = 10, rotation = 0)))
        // A refresh-rate-only callback is not a phone rotation.
        assertFalse(sig(rotation = 0, refresh = 120f).phoneRotationFrom(portrait))
    }

    @Test fun phoneConfigChangeCoversRotationAndBoundsButNotRefresh() {
        val base = sig(rotation = 0)
        assertFalse(sig(rotation = 0).phoneConfigChangedFrom(base))
        assertFalse(sig(rotation = 0, refresh = 120f).phoneConfigChangedFrom(sig(rotation = 0, refresh = 60f)))
        // rotation or size/density on display 0 both count
        assertTrue(sig(rotation = 1).phoneConfigChangedFrom(base))
        assertTrue(sig(w = 720, h = 1280, rotation = 1).phoneConfigChangedFrom(base))
        assertTrue(sig(density = 320).phoneConfigChangedFrom(base))
        // other displays never trigger the phone hook
        assertFalse(sig(id = 10, w = 1920).phoneConfigChangedFrom(sig(id = 10)))
    }

    @Test fun geometryChangeIgnoresOnlyRefreshRateChanges() {
        val base = sig(id = 10, w = 1280, h = 720, density = 160, rotation = 0)
        assertFalse(sig(id = 10, w = 1280, h = 720, density = 160, rotation = 0, refresh = 120f).geometryChangedFrom(base))
        assertTrue(sig(id = 10, w = 1280, h = 720, density = 160, rotation = 1).geometryChangedFrom(base))
        assertTrue(sig(id = 10, w = 1920, h = 1080, density = 160).geometryChangedFrom(base))
        assertTrue(sig(id = 10, w = 1280, h = 720, density = 240).geometryChangedFrom(base))
        assertTrue(sig(id = 10, pw = 1920, ph = 1080).geometryChangedFrom(base))
        assertTrue(sig(id = 10, rotation = 1).rotationChangedFrom(base))
        assertFalse(base.geometryChangedFrom(null))
    }

    // ---- drift policy -----------------------------------------------------------------------------

    @Test fun corruptedPhoneAspectBoundsTriggerResize() {
        val intended = b(6, 32, 637, 714)
        val corrupted = b(213, 44, 1413, 1844)
        assertEquals(RecoveryAction.RESIZE, DeskGuardPolicy.action(corrupted, 6, intended, slop = 4))
        assertEquals(RecoveryAction.NONE, DeskGuardPolicy.action(b(7, 33, 638, 715), 6, intended, slop = 4))
        assertEquals(RecoveryAction.NONE, DeskGuardPolicy.action(corrupted, 6, null, slop = 4))
        assertEquals(RecoveryAction.WINDOW_MODE, DeskGuardPolicy.action(intended, 5, intended, slop = 4))
    }

    // ---- rotation recovery epoch ------------------------------------------------------------------

    @Test fun rotationSnapshotProtectsIdsAndExpires() {
        val tracker = GuardTracker()
        val epoch = tracker.beginRotation(1_000L, setOf(1, 2))
        assertTrue(tracker.active(1_000L))
        assertTrue(tracker.active(4_000L))
        assertFalse(tracker.active(4_001L))
        assertTrue(tracker.isProtected(1, 1_000L))
        assertTrue(tracker.isProtected(2, 3_500L))
        assertFalse(tracker.isProtected(3, 1_000L))
        assertFalse(tracker.isProtected(1, 4_500L))
        assertEquals(1L, epoch)
        assertEquals(2L, tracker.beginRotation(4_100L, emptySet()))
    }

    @Test fun rotationPassRecoversDriftedAndModeDriftedTasksOnly() {
        val t = GuardTracker()
        t.beginRotation(1_000L, setOf(1, 2, 3, 4, 5))
        val tasks = listOf(
            task(1, b(213, 44, 1413, 1844), b(6, 32, 637, 714)), // drifted tiled
            task(2, b(100, 100, 400, 400), b(100, 100, 400, 400)), // matches
            task(3, b(100, 100, 400, 400), b(100, 100, 400, 400), mode = 5), // mode drift
            task(4, b(9, 9, 9, 9), b(0, 0, 100, 100), eligible = false), // decor/parked
            task(5, b(500, 500, 900, 900), intended = null), // no authoritative target
            task(6, b(510, 500, 910, 900), b(500, 500, 900, 900), settled = false), // rotation pass ignores watchdog settle gate
        )
        val plan = t.planRotation(1_000L, tasks)
        assertEquals(listOf(1 to RecoveryAction.RESIZE, 3 to RecoveryAction.WINDOW_MODE, 6 to RecoveryAction.RESIZE), plan.commands.map { it.id to it.action })
        assertEquals(b(6, 32, 637, 714), plan.commands[0].target)
        assertFalse(plan.confirmSoon)
    }

    @Test fun rotationRetriesAreGapLimitedAndCappedPerEpoch() {
        val t = GuardTracker()
        t.beginRotation(1_000L, setOf(1))
        val drift = listOf(task(1, b(213, 44, 1413, 1844), b(6, 32, 637, 714)))
        assertEquals(1, t.planRotation(1_000L, drift).commands.size)
        assertEquals(0, t.planRotation(1_100L, drift).commands.size) // retry gap/skips without spending an attempt
        assertEquals(1, t.planRotation(1_300L, drift).commands.size)
        assertEquals(1, t.planRotation(1_600L, drift).commands.size)
        assertEquals(0, t.planRotation(2_000L, drift).commands.size) // max 3 attempts
        // A new phone rotation opens a fresh bounded recovery epoch.
        t.beginRotation(5_000L, setOf(1))
        assertEquals(1, t.planRotation(5_000L, drift).commands.size)
    }

    @Test fun rotationRetryBudgetResetsWhenIntendedTargetChanges() {
        val t = GuardTracker()
        t.beginRotation(1_000L, setOf(1))
        val first = listOf(task(1, b(213, 44, 1413, 1844), b(6, 32, 637, 714)))
        assertEquals(1, t.planRotation(1_000L, first).commands.size)
        assertEquals(1, t.planRotation(1_300L, first).commands.size)
        assertEquals(1, t.planRotation(1_600L, first).commands.size)
        assertEquals(0, t.planRotation(1_900L, first).commands.size)
        // The user dragged the floating window during recovery: the new target gets a fresh budget.
        val moved = listOf(task(1, b(213, 44, 1413, 1844), b(50, 60, 700, 620)))
        assertEquals(1, t.planRotation(2_200L, moved).commands.size)
    }

    @Test fun autoMinimizeHoldIsBoundedToRecoveryOrShortCommandGrace() {
        // Active recovery/protection/suspicion always protects against misreading corruption as a minimize.
        assertTrue(DeskGuardPolicy.holdsAutoMinimize(true, false, false, 0L, 10_000L, null, 1280, false))
        assertTrue(DeskGuardPolicy.holdsAutoMinimize(false, true, false, 0L, 10_000L, null, 1280, false))
        assertTrue(DeskGuardPolicy.holdsAutoMinimize(false, false, true, 0L, 10_000L, null, 1280, false))
        // A recent on-screen command holds only briefly, and only while the target is actually on screen.
        assertTrue(DeskGuardPolicy.holdsAutoMinimize(false, false, false, 10_000L, 10_500L, 100, 1280, true))
        assertFalse(DeskGuardPolicy.holdsAutoMinimize(false, false, false, 10_000L, 10_500L, 1280, 1280, true))
        assertFalse(DeskGuardPolicy.holdsAutoMinimize(false, false, false, 10_000L, 10_500L, 100, 1280, false))
        // After the grace window a legitimate off-screen minimize is recognized again.
        assertFalse(DeskGuardPolicy.holdsAutoMinimize(false, false, false, 10_000L, 12_001L, 100, 1280, true))
        // No recorded command never holds.
        assertFalse(DeskGuardPolicy.holdsAutoMinimize(false, false, false, 0L, 1_000L, 100, 1280, true))
        assertFalse(DeskGuardPolicy.holdsAutoMinimize(false, false, false, 10_000L, 9_000L, 100, 1280, true))
    }

    @Test fun trackerTrackedIdsCoverRotationWatchAndAttempts() {
        val t = GuardTracker()
        assertTrue(t.trackedIds().isEmpty())
        t.beginRotation(1_000L, setOf(1))
        assertEquals(setOf(1), t.trackedIds())
        val drift1 = listOf(task(1, b(213, 44, 1413, 1844), b(6, 32, 637, 714)))
        t.planRotation(1_000L, drift1)
        assertTrue(1 in t.trackedIds())
        // A new epoch resets old tracking; a first watchdog sighting tracks its suspect task.
        t.beginRotation(5_000L, setOf(2))
        t.planWatchdog(10_000L, listOf(task(3, b(213, 44, 1413, 1844), b(6, 32, 637, 714))))
        assertEquals(setOf(2, 3), t.trackedIds())
        t.resetTask(3)
        assertEquals(setOf(2), t.trackedIds())
        t.stop()
        assertTrue(t.trackedIds().isEmpty())
    }

    @Test fun ineligibleTaskIsSkippedByRotationAndWatchdog() {
        // The Desk side marks a task eligible=false while launch migration is sanitizing it, so neither
        // recovery path may issue a competing resize/wmode for it.
        val t = GuardTracker()
        val drift = listOf(task(7, b(213, 44, 1413, 1844), b(6, 32, 637, 714), eligible = false))
        t.beginRotation(1_000L, setOf(7))
        assertTrue(t.planRotation(1_000L, drift).commands.isEmpty())
        assertTrue(t.planWatchdog(10_000L, drift).commands.isEmpty())
    }

    @Test fun rotationPassDoesNotLoopWhenAlreadyMatched() {
        val t = GuardTracker()
        t.beginRotation(1_000L, setOf(1))
        val ok = listOf(task(1, b(6, 32, 637, 714), b(6, 32, 637, 714)))
        assertTrue(t.planRotation(1_000L, ok).commands.isEmpty())
        assertTrue(t.planRotation(1_300L, ok).commands.isEmpty())
        assertTrue(t.planRotation(1_600L, ok).commands.isEmpty())
    }

    // ---- passive drift watchdog -------------------------------------------------------------------

    @Test fun watchdogNeedsTwoStableSightingsBeforeCommanding() {
        val t = GuardTracker()
        val drift = listOf(task(1, b(213, 44, 1413, 1844), b(6, 32, 637, 714)))
        val first = t.planWatchdog(10_000L, drift)
        assertTrue(first.commands.isEmpty())
        assertTrue(first.confirmSoon)
        assertTrue(t.isSuspect(1))
        // Too soon for a second independent sighting: still only confirming, no command.
        val tooSoon = t.planWatchdog(10_050L, drift)
        assertTrue(tooSoon.commands.isEmpty())
        assertTrue(tooSoon.confirmSoon)
        val second = t.planWatchdog(10_150L, drift)
        assertEquals(listOf(1 to RecoveryAction.RESIZE), second.commands.map { it.id to it.action })
        assertFalse(second.confirmSoon)
        assertTrue(t.isProtected(1, 10_150L + 1_000L))
        assertFalse(t.isSuspect(1))
        // Just after the command, verification refreshes are coalesced by cooldown (no tight loop).
        val after = t.planWatchdog(10_330L, drift)
        assertTrue(after.commands.isEmpty())
        assertFalse(after.confirmSoon)
    }

    @Test fun watchdogBacksOffAndCapsAttempts() {
        val t = GuardTracker()
        val drift = listOf(task(1, b(213, 44, 1413, 1844), b(6, 32, 637, 714)))
        // Attempt 1 at 10_150, requires two sightings.
        t.planWatchdog(10_000L, drift)
        assertEquals(1, t.planWatchdog(10_150L, drift).commands.size)
        // Inside 1.5s cooldown: even two sightings must not issue.
        t.planWatchdog(10_500L, drift)
        assertTrue(t.planWatchdog(10_650L, drift).commands.isEmpty())
        // After cooldown: two fresh sightings (the old state persisted) produce attempt 2.
        val attempt2 = t.planWatchdog(11_800L, drift)
        assertEquals(1, attempt2.commands.size)
        // Third attempt after the next backoff (3s).
        t.planWatchdog(12_000L, drift)
        assertTrue(t.planWatchdog(12_150L, drift).commands.isEmpty())
        val attempt3 = t.planWatchdog(15_200L, drift)
        assertEquals(1, attempt3.commands.size)
        // Cap reached: no more commands from the passive watchdog even much later.
        t.planWatchdog(20_000L, drift)
        assertTrue(t.planWatchdog(40_000L, drift).commands.isEmpty())
    }

    @Test fun watchdogMatchingBoundsClearsBackoffAndIneligibleIsIgnored() {
        val t = GuardTracker()
        val drift = listOf(task(1, b(213, 44, 1413, 1844), b(6, 32, 637, 714)))
        t.planWatchdog(10_000L, drift)
        assertEquals(1, t.planWatchdog(10_150L, drift).commands.size)
        // Window returns to intended: clears suspicion and retry state.
        val ok = listOf(task(1, b(6, 32, 637, 714), b(6, 32, 637, 714)))
        assertTrue(t.planWatchdog(10_300L, ok).commands.isEmpty())
        assertFalse(t.isSuspect(1))
        // Ineligible and non-settled tasks are never touched.
        val ineligible = listOf(
            task(2, b(900, 900, 1200, 1200), b(6, 32, 637, 714), eligible = false),
            task(3, b(900, 900, 1200, 1200), b(6, 32, 637, 714), settled = false),
        )
        for (i in 0..3) {
            val plan = t.planWatchdog(20_000L + i * 1_000L, ineligible)
            assertTrue(plan.commands.isEmpty())
            assertFalse(plan.confirmSoon)
        }
        assertFalse(t.isSuspect(2))
        assertFalse(t.isSuspect(3))
    }

    @Test fun watchdogDoesNotRunInsideRotationWindow() {
        val t = GuardTracker()
        t.beginRotation(1_000L, setOf(1))
        val drift = listOf(task(1, b(213, 44, 1413, 1844), b(6, 32, 637, 714)))
        val plan = t.planWatchdog(1_500L, drift)
        assertTrue(plan.commands.isEmpty())
        assertFalse(plan.confirmSoon)
        assertFalse(t.isSuspect(1))
    }

    @Test fun noteDeskCommandAndResetTaskDropStaleState() {
        val t = GuardTracker()
        t.beginRotation(1_000L, setOf(1, 2))
        assertTrue(t.isProtected(1, 1_000L))
        t.noteDeskCommand(1)
        assertTrue(t.isProtected(1, 1_000L)) // still protected during rotation window
        t.resetTask(1)
        assertFalse(t.isProtected(1, 1_000L))
        assertTrue(t.isProtected(2, 1_000L))
        t.beginRotation(2_000L, setOf(2))
        t.planWatchdog(10_000L, listOf(task(2, b(213, 44, 1413, 1844), b(6, 32, 637, 714))))
        assertTrue(t.isSuspect(2))
        t.noteDeskCommand(2)
        assertFalse(t.isSuspect(2))
        t.retainTasks(setOf(2))
        t.stop()
        assertFalse(t.active(2_000L))
        assertFalse(t.isProtected(2, 2_000L))
    }
}
