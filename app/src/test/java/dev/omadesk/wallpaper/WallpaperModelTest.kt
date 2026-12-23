package dev.omadesk.wallpaper

import dev.omadesk.ui.Theme
import dev.omadesk.ui.Themes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperModelTest {
    private fun theme(
        id: String = "test",
        dark: Boolean = true,
        bg: Long = 0xFF102030L,
        code: Long = 0xFF010203L,
        accent: Long = 0xFF7AA2F7L,
        ok: Long = 0xFF9ECE6AL,
        stroke: Long = 0x26C0CAF5L,
    ) = Theme(
        id = id, name = id, dark = dark,
        bg = bg, bar = 0xFF000000L, surface = 0xFF111111L, card = 0xFF222222L, code = code,
        field = 0x55222222L, hover = 0x14FFFFFFL, active = 0x28FFFFFFL, stroke = stroke,
        tip = 0xFF333333L, preview = 0xFF444444L, accent = accent, text = 0xFFFFFFFFL,
        dim = 0xFF888888L, danger = 0xFFFF0000L, ok = ok,
    )

    @Test fun liveStylesExposeStableIdsAndLabels() {
        assertEquals(3, LiveStyle.entries.size)
        assertEquals("drift", LiveStyle.DRIFT.id)
        assertEquals("sheen", LiveStyle.SHEEN.id)
        assertEquals("grid", LiveStyle.GRID.id)
        assertEquals("Drift", LiveStyle.DRIFT.label)
        assertEquals("Sheen", LiveStyle.SHEEN.label)
        assertEquals("Grid", LiveStyle.GRID.label)
    }

    @Test fun liveStyleParseAcceptsEveryStoredId() {
        assertEquals(LiveStyle.DRIFT, LiveStyle.parse("drift"))
        assertEquals(LiveStyle.SHEEN, LiveStyle.parse("sheen"))
        assertEquals(LiveStyle.GRID, LiveStyle.parse("grid"))
    }

    @Test fun liveStyleParseFallsBackToDriftForUnknownOrMissingIds() {
        assertEquals(LiveStyle.DRIFT, LiveStyle.parse(null))
        assertEquals(LiveStyle.DRIFT, LiveStyle.parse(""))
        assertEquals(LiveStyle.DRIFT, LiveStyle.parse("   "))
        assertEquals(LiveStyle.DRIFT, LiveStyle.parse("plasma"))
        // Stored ids are exact lowercase tokens; labels or padded values are not ids.
        assertEquals(LiveStyle.DRIFT, LiveStyle.parse("Sheen"))
        assertEquals(LiveStyle.DRIFT, LiveStyle.parse(" sheen"))
        assertEquals(LiveStyle.DRIFT, LiveStyle.parse("SHEEN"))
    }

    @Test fun paletteOfCopiesThemeColorsAndDarkFlag() {
        val dark = Themes.all.first { it.id == "tokyo-night" }
        val light = Themes.all.first { !it.dark }
        for (t in listOf(dark, light)) {
            val p = WallpaperPalette.of(t)
            assertEquals(t.bg.toInt(), p.bg)
            assertEquals(t.code.toInt(), p.code)
            assertEquals(t.accent.toInt(), p.accent)
            assertEquals(t.ok.toInt(), p.ok)
            assertEquals(t.stroke.toInt(), p.stroke)
            assertEquals(t.dark, p.dark)
        }
        assertTrue(WallpaperPalette.of(dark).dark)
        assertFalse(WallpaperPalette.of(light).dark)
    }

    @Test fun paletteOfKeepsAlphaChannelsIncludingNegativeInts() {
        val p = WallpaperPalette.of(
            theme(
                bg = 0x80112233L, code = 0x00010203L, accent = 0x8077AA55L,
                ok = 0xFF112233L, stroke = 0x26C0CAF5L,
            ),
        )
        assertEquals(0x80112233L.toInt(), p.bg)
        assertEquals(0x80, p.bg ushr 24)
        assertEquals(0x00010203L.toInt(), p.code)
        assertEquals(0x8077AA55L.toInt(), p.accent)
        assertEquals(0x26, p.stroke ushr 24)
        assertEquals(0x26C0CAF5L.toInt(), p.stroke)
    }

    @Test fun wallpaperSpecIsAValueWithAllInputs() {
        val p = WallpaperPalette(1, 2, 3, 4, 5, true)
        val s = WallpaperSpec(
            palette = p, photo = true, photoPath = "/data/wallpaper.jpg", photoRevision = 42L,
            live = true, style = LiveStyle.GRID, reduceMotion = false,
        )
        assertEquals(p, s.palette)
        assertTrue(s.photo)
        assertEquals("/data/wallpaper.jpg", s.photoPath)
        assertEquals(42L, s.photoRevision)
        assertTrue(s.live)
        assertEquals(LiveStyle.GRID, s.style)
        assertFalse(s.reduceMotion)
        assertEquals(s, s.copy(reduceMotion = false))
        assertFalse(s == s.copy(reduceMotion = true))
    }

    @Test fun paletteSupportsDarkTextOnLightAndDarkThemes() {
        assertTrue(WallpaperPalette.of(Themes.all.first { it.id == "white" }).supportsDarkText())
        assertTrue(WallpaperPalette.of(Themes.all.first { it.id == "catppuccin-latte" }).supportsDarkText())
        assertFalse(WallpaperPalette.of(Themes.all.first { it.id == "tokyo-night" }).supportsDarkText())
        assertFalse(WallpaperPalette.of(Themes.all.first { it.id == "vantablack" }).supportsDarkText())
    }

    @Test fun paletteSupportsDarkTextUsesWeightedLuminanceThreshold() {
        assertTrue(WallpaperPalette(0xFFFFFFFF.toInt(), 0, 0, 0, 0, false).supportsDarkText())
        assertTrue(WallpaperPalette(0xFF808080.toInt(), 0, 0, 0, 0, true).supportsDarkText())
        assertFalse(WallpaperPalette(0xFF7F7F7F.toInt(), 0, 0, 0, 0, true).supportsDarkText())
        assertFalse(WallpaperPalette(0xFF000000.toInt(), 0, 0, 0, 0, true).supportsDarkText())
        // Alpha channel must not affect the RGB luminance decision.
        assertTrue(WallpaperPalette(0x00FFFFFF, 0, 0, 0, 0, true).supportsDarkText())
        assertFalse(WallpaperPalette(0x00102030, 0, 0, 0, 0, true).supportsDarkText())
    }
}
