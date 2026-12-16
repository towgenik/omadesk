package dev.omadesk.config

import dev.omadesk.wm.BarEdge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ConfigTest {
    private val snapshot = ConfigSnapshot(
        theme = "tokyo-night",
        wallpaper = -1,
        wallpaperPhoto = "aGVsbG8=",
        scale = 115,
        dockMode = Prefs.DOCK_ALWAYS,
        tiling = false,
        gaps = false,
        barBackground = 2,
        barEdge = BarEdge.BOTTOM.name,
        barOrder = "menu,workspaces,apps;clock;gear,helper,mirror",
        wsCount = 3,
        wsLayouts = mapOf(1 to 1, 2 to 4, 3 to 0),
        wsRatios = mapOf(1 to 0.35f, 2 to 0.75f),
        pinned = listOf("com.android.chrome", "com.android.settings"),
        nightLight = true,
        notifications = false,
        autoMouse = false,
        autoTouchpad = false,
        touchpadStartOrientation = Prefs.ORIENT_PORTRAIT,
        touchpadLandscapeDeck = dev.omadesk.touchpad.DeckMode.MEDIA.ordinal,
        touchpadPortraitDeck = dev.omadesk.touchpad.DeckMode.KEYS.ordinal,
        touchpadSensitivity = 150,
        touchpadScrollSpeed = 140,
        touchpadAccel = false,
        touchpadNaturalScroll = false,
        touchpadInertia = false,
        touchpadTapClick = false,
        touchpadThreeFingerDrag = true,
        touchpadHaptics = false,
        touchpadDefaultOled = 2,
        touchpadDimBrightness = 15,
        touchpadIdleBlackout = 30,
        touchpadTouchGlow = false,
        touchpadKeepAwake = false,
        touchpadPinchZoom = false,
        touchpadEdgeSwipes = false,
        autoKeyboard = true,
        panelOff = true,
        dockDnd = true,
        fullScale = false,
    )

    @Test fun roundTripKeepsEveryField() {
        assertEquals(snapshot, Config.decode(Config.encode(snapshot)))
    }

    @Test fun aMissingPhotoRoundTripsAsNull() {
        val back = Config.decode(Config.encode(snapshot.copy(wallpaperPhoto = null)))
        assertEquals(snapshot.copy(wallpaperPhoto = null), back)
    }

    @Test fun missingKeysKeepTheBase() {
        val base = ConfigSnapshot(theme = "gruvbox", scale = 85, pinned = listOf("a"))
        assertEquals(base, Config.decode("""{"version":1}""", base))
    }

    @Test fun unknownKeysAreIgnored() {
        val back = Config.decode("""{"version":1,"future":{"a":[1,2]},"theme":"nord","scale":120}""")
        assertEquals(ConfigSnapshot(theme = "nord", scale = 120), back)
    }

    @Test fun valuesAreClampedToTheirRange() {
        val back = Config.decode(
            """{"version":1,"scale":9999,"touchpadSensitivity":999,"touchpadScrollSpeed":999,"touchpadDefaultOled":9,"touchpadDimBrightness":99,"touchpadIdleBlackout":9999,"wsRatios":{"1":5.0},"touchpadStartOrientation":9,"touchpadLandscapeDeck":99,"touchpadPortraitDeck":5}""",
        )
        assertEquals(200, back.scale)
        assertEquals(300, back.touchpadSensitivity)
        assertEquals(250, back.touchpadScrollSpeed)
        assertEquals(2, back.touchpadDefaultOled)
        assertEquals(50, back.touchpadDimBrightness)
        assertEquals(300, back.touchpadIdleBlackout)
        assertEquals(0.75f, back.wsRatios.getValue(1))
        assertEquals(Prefs.ORIENT_PORTRAIT, back.touchpadStartOrientation)
        assertEquals(dev.omadesk.touchpad.DeckMode.GAME.ordinal, back.touchpadLandscapeDeck)
        assertEquals(dev.omadesk.touchpad.DeckMode.PAD.ordinal, back.touchpadPortraitDeck)
    }

    @Test fun rulesFullscreenRoundTripsAndDefaultsFalse() {
        val rules = listOf(
            AppRule("com.example.game", fullscreen = true),
            AppRule("com.example.other", workspace = 2),
        )
        val snap = ConfigSnapshot(rules = rules)
        assertEquals(rules, Config.decode(Config.encode(snap)).rules)
        assertEquals(false, Config.decode("""{"version":1,"rules":[{"pkg":"a"}]}""").rules.single().fullscreen)
        assertEquals(true, Config.decode("""{"version":1,"rules":[{"pkg":"a","fullscreen":true}]}""").rules.single().fullscreen)
        assertThrows(IllegalArgumentException::class.java) {
            Config.decode("""{"version":1,"rules":[{"pkg":"a","fullscreen":"yes"}]}""")
        }
    }

    @Test fun badInputIsRejected() {
        for (bad in listOf(
            "",
            "not json",
            "[]",
            """{"theme":"white"}""",                    // no version
            """{"version":2}""",                       // a version this build does not know
            """{"version":"1"}""",                     // version is not a number
            """{"version":1,"scale":"big"}""",         // wrong type
            """{"version":1,"tiling":1}""",            // wrong type
            """{"version":1,"pinned":"chrome"}""",     // wrong type
            """{"version":1,"wsLayouts":{"x":0}}""",   // bad map key
            """{"version":1,"wsLayouts":{"1":99}}""",  // unknown layout
            """{"version":1,"dockMode":7}""",          // out of range
            """{"version":1,"barEdge":"SIDE"}""",      // unknown bar edge
            """{"version":1,"touchpadStartOrientation":"landscape"}""", // wrong type
            """{"version":1,"touchpadLandscapeDeck":"KB"}""",           // wrong type
            """{"version":1,}""",                      // trailing comma
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { Config.decode(bad) }
        }
    }
}
