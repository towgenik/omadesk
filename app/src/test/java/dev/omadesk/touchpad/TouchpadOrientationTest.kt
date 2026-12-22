package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadOrientationTest {
    @Test
    fun launchPrefMapsToPolicy() {
        assertEquals(TouchpadOrientation.Policy.AUTO, TouchpadOrientation.policyForLaunch(0))
        assertEquals(TouchpadOrientation.Policy.LANDSCAPE, TouchpadOrientation.policyForLaunch(1))
        assertEquals(TouchpadOrientation.Policy.PORTRAIT, TouchpadOrientation.policyForLaunch(2))
        assertEquals(TouchpadOrientation.Policy.AUTO, TouchpadOrientation.policyForLaunch(99))
    }

    @Test
    fun sensorAnglesConvertToPhysicalSideAndUprightContentTurns() {
        assertEquals(0, TouchpadOrientation.sensorSide(0, -1))
        assertEquals(1, TouchpadOrientation.sensorSide(90, -1))
        assertEquals(2, TouchpadOrientation.sensorSide(180, -1))
        assertEquals(3, TouchpadOrientation.sensorSide(270, -1))
        assertEquals(-1, TouchpadOrientation.sensorSide(-1, -1))

        assertEquals(0, TouchpadOrientation.uprightContentTurns(0))
        assertEquals(3, TouchpadOrientation.uprightContentTurns(1))
        assertEquals(2, TouchpadOrientation.uprightContentTurns(2))
        assertEquals(1, TouchpadOrientation.uprightContentTurns(3))
    }

    @Test
    fun sensorSideUsesHysteresisAroundCardinalBoundaries() {
        // Moving from 0 toward 90: stays 0 until 15 degrees past the 45-degree boundary.
        assertEquals(0, TouchpadOrientation.sensorSide(50, 0))
        assertEquals(1, TouchpadOrientation.sensorSide(60, 0))
        // Moving back from 1 toward 0: stays 1 until 15 degrees before the boundary.
        assertEquals(1, TouchpadOrientation.sensorSide(50, 1))
        assertEquals(0, TouchpadOrientation.sensorSide(30, 1))
        // Unknown previous side picks the nearest cardinal immediately.
        assertEquals(1, TouchpadOrientation.sensorSide(50, -1))
    }

    @Test
    fun stageTurnsCombineContentAndDisplayRotation() {
        assertEquals(0, TouchpadOrientation.stageTurns(0, 0))
        assertEquals(1, TouchpadOrientation.stageTurns(1, 0))
        assertEquals(3, TouchpadOrientation.stageTurns(0, 1))
        assertEquals(2, TouchpadOrientation.stageTurns(1, 3))
        assertEquals(0, TouchpadOrientation.stageTurns(3, 3))
        assertEquals(270f, TouchpadOrientation.stageRotationDegrees(3), 0f)
        assertEquals(90f, TouchpadOrientation.stageRotationDegrees(5), 0f)
    }

    @Test
    fun stageSizeSwapsDimensionsForOddTurns() {
        assertEquals(TouchpadOrientation.Size(1080, 2400), TouchpadOrientation.stageSize(1080, 2400, 0))
        assertEquals(TouchpadOrientation.Size(1080, 2400), TouchpadOrientation.stageSize(1080, 2400, 2))
        assertEquals(TouchpadOrientation.Size(2400, 1080), TouchpadOrientation.stageSize(1080, 2400, 1))
        assertEquals(TouchpadOrientation.Size(2400, 1080), TouchpadOrientation.stageSize(1080, 2400, 3))
    }

    @Test
    fun insetsRotateWithStage() {
        val l = 1
        val t = 2
        val r = 3
        val b = 4
        assertEquals(TouchpadOrientation.Insets(1, 2, 3, 4), TouchpadOrientation.mapInsets(l, t, r, b, 0))
        assertEquals(TouchpadOrientation.Insets(2, 3, 4, 1), TouchpadOrientation.mapInsets(l, t, r, b, 1))
        assertEquals(TouchpadOrientation.Insets(3, 4, 1, 2), TouchpadOrientation.mapInsets(l, t, r, b, 2))
        assertEquals(TouchpadOrientation.Insets(4, 1, 2, 3), TouchpadOrientation.mapInsets(l, t, r, b, 3))
        // Round-trip: mapping back by the inverse rotation restores the original insets.
        val mapped = TouchpadOrientation.mapInsets(l, t, r, b, 1)
        assertEquals(
            TouchpadOrientation.Insets(l, t, r, b),
            TouchpadOrientation.mapInsets(mapped.left, mapped.top, mapped.right, mapped.bottom, 3),
        )
        // A portrait top cutout must move to logical left/right in the two landscape stage turns.
        assertEquals(TouchpadOrientation.Insets(144, 0, 0, 0), TouchpadOrientation.mapInsets(0, 144, 0, 0, 1))
        assertEquals(TouchpadOrientation.Insets(0, 0, 144, 0), TouchpadOrientation.mapInsets(0, 144, 0, 0, 3))
    }

    @Test
    fun defaultContentTurnsCoversPortraitLandscapeAndAuto() {
        assertEquals(0, TouchpadOrientation.defaultContentTurns(TouchpadOrientation.Policy.PORTRAIT, 0))
        assertEquals(0, TouchpadOrientation.defaultContentTurns(TouchpadOrientation.Policy.PORTRAIT, 1))
        assertEquals(1, TouchpadOrientation.defaultContentTurns(TouchpadOrientation.Policy.LANDSCAPE, 0))
        assertEquals(1, TouchpadOrientation.defaultContentTurns(TouchpadOrientation.Policy.LANDSCAPE, 2))
        assertEquals(1, TouchpadOrientation.defaultContentTurns(TouchpadOrientation.Policy.LANDSCAPE, 1))
        assertEquals(3, TouchpadOrientation.defaultContentTurns(TouchpadOrientation.Policy.LANDSCAPE, 3))
        assertEquals(0, TouchpadOrientation.defaultContentTurns(TouchpadOrientation.Policy.AUTO, 0))
        assertEquals(1, TouchpadOrientation.defaultContentTurns(TouchpadOrientation.Policy.AUTO, 1))
        assertFalse(TouchpadOrientation.isLandscape(0))
        assertTrue(TouchpadOrientation.isLandscape(1))
        assertFalse(TouchpadOrientation.isLandscape(2))
        assertTrue(TouchpadOrientation.isLandscape(3))
    }

    @Test
    fun autoPolicyFollowsSensorOnlyWhenAutoRotateEnabled() {
        val p = TouchpadOrientation.Policy.AUTO
        // Auto-rotate enabled: sensor drives full logical orientation.
        assertEquals(0, TouchpadOrientation.resolveContentTurns(p, 0, 0, 1, true))
        assertEquals(3, TouchpadOrientation.resolveContentTurns(p, 1, 0, 0, true))
        assertEquals(2, TouchpadOrientation.resolveContentTurns(p, 2, 0, 3, true))
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, 3, 0, 0, true))
        // Auto-rotate disabled: freeze current logical orientation.
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, 0, 0, 1, false))
        assertEquals(0, TouchpadOrientation.resolveContentTurns(p, 1, 0, 0, false))
        // Unknown sensor leaves state unchanged.
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, -1, 0, 1, true))
    }

    @Test
    fun landscapePolicyFlipsSideOnlyWhenSystemAutoRotateIsEnabled() {
        val p = TouchpadOrientation.Policy.LANDSCAPE
        // System rotation unlocked: either landscape sensor side flips the logical stage.
        assertEquals(3, TouchpadOrientation.resolveContentTurns(p, 1, 0, 1, true))
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, 3, 0, 3, true))
        // System rotation locked: keep the current landscape side even when tilted to the other side.
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, 3, 0, 1, false))
        assertEquals(3, TouchpadOrientation.resolveContentTurns(p, 1, 0, 3, false))
        // Locked portrait/unknown sensor starts on the standard landscape side, never portrait.
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, 0, 0, 0, false))
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, 2, 0, 0, false))
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, 3, 0, 0, false))
        assertTrue(TouchpadOrientation.isLandscape(TouchpadOrientation.resolveContentTurns(p, 0, 0, 1, false)))
    }

    @Test
    fun gamepadFollowsSystemRotationLock() {
        // Game mode uses Policy.LANDSCAPE; with Android rotation lock engaged it must not flip.
        val p = TouchpadOrientation.Policy.LANDSCAPE
        for (sensor in 0..3) {
            assertEquals(1, TouchpadOrientation.resolveContentTurns(p, sensor, 0, 1, autoRotateEnabled = false))
            assertEquals(3, TouchpadOrientation.resolveContentTurns(p, sensor, 0, 3, autoRotateEnabled = false))
        }
        // Unlocked, sensor side 1 maps to content turns 3 and side 3 maps to 1.
        assertEquals(3, TouchpadOrientation.resolveContentTurns(p, 1, 0, 1, autoRotateEnabled = true))
        assertEquals(1, TouchpadOrientation.resolveContentTurns(p, 3, 0, 1, autoRotateEnabled = true))
    }

    @Test
    fun portraitPolicyStaysNaturalPortrait() {
        val p = TouchpadOrientation.Policy.PORTRAIT
        assertEquals(0, TouchpadOrientation.resolveContentTurns(p, 1, 0, 1, true))
        assertEquals(0, TouchpadOrientation.resolveContentTurns(p, 0, 3, 2, true))
        assertEquals(0, TouchpadOrientation.defaultContentTurns(p, 3))
    }

    @Test
    fun deckTransitionMatchesOrientationDefaults() {
        assertEquals(
            DeckMode.KB,
            TouchpadDefaults.deckAfterOrientationChange(false, true, DeckMode.PAD, DeckMode.KB.ordinal, DeckMode.PAD.ordinal),
        )
        assertEquals(
            DeckMode.KEYS,
            TouchpadDefaults.deckAfterOrientationChange(false, true, DeckMode.KEYS, DeckMode.KB.ordinal, DeckMode.PAD.ordinal),
        )
        assertEquals(
            DeckMode.PAD,
            TouchpadDefaults.deckAfterOrientationChange(true, false, DeckMode.KB, DeckMode.KB.ordinal, DeckMode.PAD.ordinal),
        )
        assertEquals(
            DeckMode.PAD,
            TouchpadDefaults.deckAfterOrientationChange(true, false, DeckMode.GAME, DeckMode.KB.ordinal, DeckMode.PAD.ordinal),
        )
        assertEquals(
            DeckMode.MEDIA,
            TouchpadDefaults.deckAfterOrientationChange(true, false, DeckMode.MEDIA, DeckMode.KB.ordinal, DeckMode.PAD.ordinal),
        )
        assertEquals(
            DeckMode.KEYS,
            TouchpadDefaults.deckAfterOrientationChange(false, true, DeckMode.KEYS, DeckMode.KEYS.ordinal, DeckMode.PAD.ordinal),
        )
        assertEquals(
            DeckMode.PAD,
            TouchpadDefaults.deckAfterOrientationChange(false, false, DeckMode.PAD, DeckMode.KB.ordinal, DeckMode.PAD.ordinal),
        )
    }
}
