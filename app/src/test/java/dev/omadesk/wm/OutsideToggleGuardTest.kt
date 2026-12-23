package dev.omadesk.wm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The guard that stops a bar/dock button from reopening the panel its own press just dismissed. */
class OutsideToggleGuardTest {

    private val window = 350L

    @Test
    fun defaultWindowCoversLongPressSecondaryGesture() {
        assertTrue(OutsideToggleGuard.DEFAULT_WINDOW_MS >= 650L)
        val g = OutsideToggleGuard()
        g.dismissed("popup.bar", 1_000L, 140, 200)
        assertTrue("long-press at 500ms belongs to the same gesture", g.consume("popup.bar", 1_500L, 140, 200, 24))
        assertFalse("token consumed: next press opens", g.consume("popup.bar", 1_700L, 140, 200, 24))
    }

    @Test
    fun dismissThenToggleWithinWindowIsSwallowedOnce() {
        val g = OutsideToggleGuard(window)
        g.dismissed("menu", 1_000)
        assertTrue("the click of the dismissing gesture must only close", g.consume("menu", 1_050))
        assertFalse("the token is consumed: a later press opens again", g.consume("menu", 1_060))
    }

    @Test
    fun staleDismissalDoesNotSwallowTheNextClick() {
        val g = OutsideToggleGuard(window)
        g.dismissed("menu", 1_000)
        assertFalse(g.consume("menu", 1_000 + window + 1))
        assertFalse("a stale entry is dropped, not kept", g.consume("menu", 1_000 + window + 2))
    }

    @Test
    fun windowEdgeIsInclusive() {
        val g = OutsideToggleGuard(window)
        g.dismissed("quick", 5_000)
        assertTrue(g.consume("quick", 5_000 + window))
    }

    @Test
    fun noOutsidePressNeverSwallows() {
        val g = OutsideToggleGuard(window)
        assertFalse(g.consume("menu", 1_000))
    }

    @Test
    fun channelsAreIndependent() {
        val g = OutsideToggleGuard(window)
        g.dismissed("menu", 1_000)
        // Pressing GEAR while the menu was open must still open the quick panel.
        assertFalse(g.consume("quick", 1_050))
        // The menu's token is still there for its own button.
        assertTrue(g.consume("menu", 1_060))
    }

    @Test
    fun aDismissedTokenNeverHelpsAnotherChannel() {
        val g = OutsideToggleGuard(window)
        g.dismissed("apps", 1_000)
        assertFalse(g.consume("menu", 1_050))
        assertTrue("the apps token survives a different channel's check", g.consume("apps", 1_060))
    }

    @Test
    fun triplePressClosesThenReopens() {
        val g = OutsideToggleGuard(window)
        // 1st press opened the panel (no outside event yet). 2nd press: outside dismisses at DOWN...
        g.dismissed("quick", 10_000)
        // ...and the click at UP is swallowed, closing.
        assertTrue(g.consume("quick", 10_080))
        // 3rd press: the panel is closed, so no outside event; the click reopens normally.
        assertFalse(g.consume("quick", 10_200))
    }

    @Test
    fun latestDismissalReplacesTheOlderOne() {
        val g = OutsideToggleGuard(100)
        g.dismissed("menu", 1_000)
        g.dismissed("menu", 1_200)
        assertTrue("the second press is the one remembered", g.consume("menu", 1_280))
    }

    @Test
    fun aTimeBeforeTheDismissalIsNotTheSameGesture() {
        val g = OutsideToggleGuard(window)
        g.dismissed("menu", 1_000)
        assertFalse(g.consume("menu", 999))
    }

    @Test
    fun clearForgetsPendingDismissals() {
        val g = OutsideToggleGuard(window)
        g.dismissed("menu", 1_000)
        g.clear()
        assertFalse(g.consume("menu", 1_050))
    }

    @Test
    fun anchorMatchSuppressesSamePopup() {
        val g = OutsideToggleGuard(window)
        g.dismissed(OutsideChannel.POPUP_BAR, 1_000, x = 640, y = 12)
        assertTrue(g.consume(OutsideChannel.POPUP_BAR, 1_050, x = 640, y = 12, radius = 0))
    }

    @Test
    fun anchorMismatchOpensThePopupSomewhereElse() {
        val g = OutsideToggleGuard(window)
        g.dismissed(OutsideChannel.POPUP_BAR, 1_000, x = 640, y = 12)
        assertFalse(
            "right-clicking another icon right after must open its own menu",
            g.consume(OutsideChannel.POPUP_BAR, 1_050, x = 760, y = 12, radius = 0),
        )
    }

    @Test
    fun anchorRadiusToleratesPointerJitter() {
        val g = OutsideToggleGuard(window)
        g.dismissed(OutsideChannel.POPUP_AT, 1_000, x = 200, y = 300)
        assertTrue(g.consume(OutsideChannel.POPUP_AT, 1_050, x = 210, y = 308, radius = 24))
        g.dismissed(OutsideChannel.POPUP_AT, 2_000, x = 200, y = 300)
        assertFalse(g.consume(OutsideChannel.POPUP_AT, 2_050, x = 240, y = 300, radius = 24))
    }

    @Test
    fun noAnchorCheckWithoutRadius() {
        val g = OutsideToggleGuard(window)
        g.dismissed("menu", 1_000, x = 10, y = 10)
        assertTrue(g.consume("menu", 1_050, x = 500, y = 500))
    }
}
