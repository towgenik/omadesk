package dev.omadesk.wallpaper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperPlaybackTest {
    @Test fun animatingRequiresEveryCondition() {
        assertTrue(WallpaperPlayback.animating(true, true, true, true, true, false))
        assertFalse(WallpaperPlayback.animating(false, true, true, true, true, false))
        assertFalse(WallpaperPlayback.animating(true, false, true, true, true, false))
        assertFalse(WallpaperPlayback.animating(true, true, false, true, true, false))
        assertFalse(WallpaperPlayback.animating(true, true, true, false, true, false))
        assertFalse(WallpaperPlayback.animating(true, true, true, true, false, false))
        assertFalse(WallpaperPlayback.animating(true, true, true, true, true, true))
    }

    @Test fun animatingTruthTableIsTheConjunctionOfAllGates() {
        for (mask in 0 until 64) {
            val visible = mask and 1 != 0
            val displayOn = mask and 2 != 0
            val exposed = mask and 4 != 0
            val surfaceValid = mask and 8 != 0
            val live = mask and 16 != 0
            val reduceMotion = mask and 32 != 0
            val expected = visible && displayOn && exposed && surfaceValid && live && !reduceMotion
            assertEquals(
                "mask $mask",
                expected,
                WallpaperPlayback.animating(visible, displayOn, exposed, surfaceValid, live, reduceMotion),
            )
        }
    }

    @Test fun phaseClockStartsAtZeroOnFirstAnimatingAdvance() {
        val clock = PhaseClock()
        assertEquals(0L, clock.advance(1_000L, true))
        assertEquals(0L, clock.advance(1_000L, true))
        assertEquals(33L, clock.advance(1_033L, true))
    }

    @Test fun phaseClockDoesNotMoveBeforeAnimationStarts() {
        val clock = PhaseClock()
        assertEquals(0L, clock.advance(1_000L, false))
        assertEquals(0L, clock.advance(5_000L, false))
        assertEquals(0L, clock.advance(6_000L, true))
        assertEquals(50L, clock.advance(6_050L, true))
    }

    @Test fun phaseClockAccumulatesOnlyAnimatingIntervals() {
        val clock = PhaseClock()
        // animate 1000..1033 (33 ms) and 1033..1100 (67 ms) = 100 ms
        assertEquals(0L, clock.advance(1_000L, true))
        assertEquals(33L, clock.advance(1_033L, true))
        assertEquals(100L, clock.advance(1_100L, true))
        // 400 ms pause
        assertEquals(100L, clock.advance(1_200L, false))
        assertEquals(100L, clock.advance(1_500L, false))
        // resume at 2000: no paused time counted, next frames add active time only
        assertEquals(100L, clock.advance(2_000L, true))
        assertEquals(140L, clock.advance(2_040L, true))
        // pause again and finish at 9000
        assertEquals(140L, clock.advance(2_500L, false))
        assertEquals(140L, clock.advance(9_000L, false))
        assertEquals(140L, clock.advance(9_016L, true))
    }

    @Test fun phaseClockPauseHoldsPhaseAndResumeAddsNoJump() {
        val clock = PhaseClock()
        assertEquals(0L, clock.advance(10_000L, true))
        assertEquals(33L, clock.advance(10_033L, true))
        // long pause, polled repeatedly
        assertEquals(33L, clock.advance(10_100L, false))
        assertEquals(33L, clock.advance(60_000L, false))
        assertEquals(33L, clock.advance(600_000L, false))
        // resume much later: first animating call anchors, adds nothing
        assertEquals(33L, clock.advance(900_000L, true))
        assertEquals(66L, clock.advance(900_033L, true))
    }

    @Test fun phaseClockPauseAtSameTimestampThenResumeLaterAddsNothing() {
        val clock = PhaseClock()
        assertEquals(0L, clock.advance(5_000L, true))
        assertEquals(0L, clock.advance(5_000L, true))
        assertEquals(0L, clock.advance(5_000L, false))
        assertEquals(0L, clock.advance(6_000L, true))
        assertEquals(33L, clock.advance(6_033L, true))
    }

    @Test fun phaseClockResetZerosPhaseAndAnchorsAgain() {
        val clock = PhaseClock()
        assertEquals(0L, clock.advance(1_000L, true))
        assertEquals(250L, clock.advance(1_250L, true))
        clock.reset()
        assertEquals(0L, clock.advance(5_000L, false))
        assertEquals(0L, clock.advance(5_500L, true))
        assertEquals(50L, clock.advance(5_550L, true))
        clock.reset()
        clock.reset()
        assertEquals(0L, clock.advance(9_000L, true))
        assertEquals(16L, clock.advance(9_016L, true))
    }

    @Test fun phaseClockIgnoresBackwardClockJumps() {
        val clock = PhaseClock()
        assertEquals(0L, clock.advance(5_000L, true))
        assertEquals(100L, clock.advance(5_100L, true))
        // Clock went backwards: phase must not shrink; re-anchor at the new time.
        assertEquals(100L, clock.advance(5_050L, true))
        assertEquals(100L, clock.advance(5_050L, true))
        assertEquals(133L, clock.advance(5_083L, true))
    }

    @Test fun phaseClockSameTimestampAddsNothing() {
        val clock = PhaseClock()
        assertEquals(0L, clock.advance(7_000L, true))
        assertEquals(0L, clock.advance(7_000L, true))
        assertEquals(0L, clock.advance(7_000L, true))
    }

    @Test fun phaseClockAccumulatesLargeGapsWhileAnimating() {
        val clock = PhaseClock()
        assertEquals(0L, clock.advance(0L, true))
        assertEquals(60_000L, clock.advance(60_000L, true))
        // No artificial cap: the full animating interval is counted.
        assertEquals(600_000L, clock.advance(600_000L, true))
    }
}
