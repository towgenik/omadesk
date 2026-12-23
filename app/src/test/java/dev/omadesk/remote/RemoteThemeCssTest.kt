package dev.omadesk.remote

import dev.omadesk.ui.Theme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteThemeCssTest {
    private fun theme(
        id: String = "test",
        dark: Boolean = true,
        bg: Long = 0xFF1A1B26L,
        accent: Long = 0xFF7AA2F7L,
        text: Long = 0xFFC0CAF5L,
    ) = Theme(
        id = id, name = id, dark = dark,
        bg = bg, bar = 0xFF13141CL, surface = 0xFF24283BL, card = 0xFF24283BL,
        code = 0xFF0E0E14L, field = 0x55292E42L, hover = 0x14C0CAF5L, active = 0x28C0CAF5L,
        stroke = 0x26C0CAF5L, tip = 0xFF24283BL, preview = 0xFF0E0E14L,
        accent = accent, text = text, dim = 0xFF565F89L,
        danger = 0xFFFF7A93L, ok = 0xFF9ECE6AL,
    )

    @Test fun darkThemeSetsTokensAndScheme() {
        val css = RemoteThemeCss.build(theme())
        assertTrue(css.contains("color-scheme: dark;"))
        assertTrue(css.contains("--bg: #1a1b26;"))
        assertTrue(css.contains("--accent: #7aa2f7;"))
        assertTrue(css.contains("--text: #c0caf5;"))
        assertTrue(css.contains("--field: rgba(41, 46, 66, 0.333);"))
        assertTrue(css.contains("--stroke: rgba(192, 202, 245, 0.149);"))
        assertTrue(css.contains("--a: #9ece6a;"))
        assertTrue(css.contains("--b: #ff7a93;"))
        assertTrue(css.contains("/* Generated from the active Omadesk theme: test */"))
    }

    @Test fun lightThemeSetsLightSchemeAndDarkAccentInk() {
        val css = RemoteThemeCss.build(theme(id = "catppuccin-latte", dark = false, bg = 0xFFEFF1F5L, accent = 0xFF1E66F5L, text = 0xFF4C4F69L))
        assertTrue(css.contains("color-scheme: light;"))
        assertTrue(css.contains("--bg: #eff1f5;"))
        assertTrue(css.contains("--accent-ink: #ffffff;"))
        assertTrue(css.contains("--scrim: rgba(0, 0, 0, 0.38);"))
    }

    @Test fun brightAccentGetsBlackInk() {
        val css = RemoteThemeCss.build(theme(accent = 0xFFFFE066L))
        assertTrue(css.contains("--accent-ink: #000000;"))
    }

    @Test fun neverExposesSessionOrTicketData() {
        val css = RemoteThemeCss.build(theme())
        assertFalse(css.contains("ticket", ignoreCase = true))
        assertFalse(css.contains("session", ignoreCase = true))
        assertFalse(css.contains("otpauth", ignoreCase = true))
    }
}
