package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchpadDefaultsTest {
    @Test
    fun launchOrientationMapsSupportedValues() {
        assertEquals(TouchpadDefaults.LaunchOrientation.AUTO, TouchpadDefaults.launchOrientation(0))
        assertEquals(TouchpadDefaults.LaunchOrientation.LANDSCAPE, TouchpadDefaults.launchOrientation(1))
        assertEquals(TouchpadDefaults.LaunchOrientation.PORTRAIT, TouchpadDefaults.launchOrientation(2))
        assertEquals(TouchpadDefaults.LaunchOrientation.AUTO, TouchpadDefaults.launchOrientation(99))
        assertEquals(TouchpadDefaults.LaunchOrientation.AUTO, TouchpadDefaults.launchOrientation(-3))
    }

    @Test
    fun landscapeDefaultSupportsEveryDeckAndFallsBackToKb() {
        for (mode in DeckMode.entries) {
            assertEquals(
                mode,
                TouchpadDefaults.defaultMode(isLandscape = true, landscapeIndex = mode.ordinal, portraitIndex = DeckMode.KEYS.ordinal),
            )
        }
        assertEquals(DeckMode.KB, TouchpadDefaults.defaultMode(isLandscape = true, landscapeIndex = 99, portraitIndex = 0))
        assertEquals(DeckMode.KB, TouchpadDefaults.defaultMode(isLandscape = true, landscapeIndex = -1, portraitIndex = 0))
    }

    @Test
    fun portraitDefaultExcludesKeyboardAndGameAndFallsBackToPad() {
        assertEquals(DeckMode.PAD, TouchpadDefaults.defaultMode(isLandscape = false, landscapeIndex = 1, portraitIndex = DeckMode.PAD.ordinal))
        assertEquals(DeckMode.KEYS, TouchpadDefaults.defaultMode(isLandscape = false, landscapeIndex = 1, portraitIndex = DeckMode.KEYS.ordinal))
        assertEquals(DeckMode.MEDIA, TouchpadDefaults.defaultMode(isLandscape = false, landscapeIndex = 1, portraitIndex = DeckMode.MEDIA.ordinal))
        assertEquals(DeckMode.NUMPAD, TouchpadDefaults.defaultMode(isLandscape = false, landscapeIndex = 1, portraitIndex = DeckMode.NUMPAD.ordinal))
        assertEquals(DeckMode.PAD, TouchpadDefaults.defaultMode(isLandscape = false, landscapeIndex = 1, portraitIndex = DeckMode.KB.ordinal))
        assertEquals(DeckMode.PAD, TouchpadDefaults.defaultMode(isLandscape = false, landscapeIndex = 1, portraitIndex = DeckMode.GAME.ordinal))
        assertEquals(DeckMode.PAD, TouchpadDefaults.defaultMode(isLandscape = false, landscapeIndex = 1, portraitIndex = 42))
        assertEquals(DeckMode.PAD.ordinal, TouchpadDefaults.normalizePortraitIndex(DeckMode.GAME.ordinal))
        assertEquals(DeckMode.PAD.ordinal, TouchpadDefaults.normalizePortraitIndex(DeckMode.KB.ordinal))
    }
}
