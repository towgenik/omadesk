package dev.omadesk.config

import dev.omadesk.wm.BarEdge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigTest {
    private val snapshot = ConfigSnapshot(
        theme = "tokyo-night",
        wallpaper = -1,
        wallpaperPhoto = "aGVsbG8=",
        liveWallpaper = true,
        liveStyle = "sheen",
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
        termuxShell = false,
        termuxAutoLaunch = "fastfetch",
        panelOff = true,
        dockDnd = true,
        fullScale = false,
        gamepadMiniPad = false,
        gamepadMiniPadMode = 1,
        gamepadPadButton = false,
        gamepadAnalogTrackpad = 2,
        gamepadRumble = false,
        gamepadGyroAim = true,
        gamepadGyroSensitivity = 180,
        gamepadGyroInvertY = true,
        gamepadTiltSteer = true,
        gamepadTiltSensitivity = 140,
        gamepadTiltDeadzone = 12,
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

    @Test fun absentNewKeysKeepTheBase() {
        val base = ConfigSnapshot(
            liveWallpaper = true,
            liveStyle = "grid",
            gamepadMiniPad = false,
            gamepadMiniPadMode = 1,
            gamepadPadButton = false,
            gamepadAnalogTrackpad = 3,
            gamepadRumble = false,
            gamepadGyroAim = true,
            gamepadGyroSensitivity = 220,
            gamepadGyroInvertY = true,
            gamepadTiltSteer = true,
            gamepadTiltSensitivity = 60,
            gamepadTiltDeadzone = 14,
        )
        assertEquals(base, Config.decode("""{"version":1}""", base))
        // A build that predates motion controls decodes with both features off and defaults.
        val defaults = Config.decode("""{"version":1}""")
        assertEquals(false, defaults.liveWallpaper)
        assertEquals("drift", defaults.liveStyle)
        assertEquals(false, defaults.gamepadGyroAim)
        assertEquals(100, defaults.gamepadGyroSensitivity)
        assertEquals(false, defaults.gamepadGyroInvertY)
        assertEquals(false, defaults.gamepadTiltSteer)
        assertEquals(100, defaults.gamepadTiltSensitivity)
        assertEquals(5, defaults.gamepadTiltDeadzone)
    }

    @Test fun motionFieldsRoundTripAndCoerceRanges() {
        val back = Config.decode(
            """{"version":1,"gamepadGyroAim":true,"gamepadGyroSensitivity":5000,"gamepadGyroInvertY":true,"gamepadTiltSteer":true,"gamepadTiltSensitivity":-3,"gamepadTiltDeadzone":99}""",
        )
        assertEquals(true, back.gamepadGyroAim)
        assertEquals(300, back.gamepadGyroSensitivity)
        assertEquals(true, back.gamepadGyroInvertY)
        assertEquals(true, back.gamepadTiltSteer)
        assertEquals(20, back.gamepadTiltSensitivity)
        assertEquals(20, back.gamepadTiltDeadzone)

        val low = Config.decode(
            """{"version":1,"gamepadGyroSensitivity":1,"gamepadTiltSensitivity":1,"gamepadTiltDeadzone":0,"gamepadGyroAim":false,"gamepadTiltSteer":false}""",
        )
        assertEquals(20, low.gamepadGyroSensitivity)
        assertEquals(20, low.gamepadTiltSensitivity)
        assertEquals(1, low.gamepadTiltDeadzone)
        assertEquals(false, low.gamepadGyroAim)
        assertEquals(false, low.gamepadTiltSteer)

        // Valid boundary values are preserved exactly.
        val bounds = Config.decode(
            """{"version":1,"gamepadGyroSensitivity":300,"gamepadTiltSensitivity":20,"gamepadTiltDeadzone":1}""",
        )
        assertEquals(300, bounds.gamepadGyroSensitivity)
        assertEquals(20, bounds.gamepadTiltSensitivity)
        assertEquals(1, bounds.gamepadTiltDeadzone)

        // Encoded JSON contains every new key so newer readers get explicit values.
        val encoded = Config.encode(snapshot)
        for (key in listOf(
            "gamepadGyroAim",
            "gamepadGyroSensitivity",
            "gamepadGyroInvertY",
            "gamepadTiltSteer",
            "gamepadTiltSensitivity",
            "gamepadTiltDeadzone",
        )) assertTrue(key in encoded)
    }

    @Test fun liveWallpaperRoundTripsEncodesAndCoercesUnknownStyle() {
        val encoded = Config.encode(snapshot)
        assertTrue("\"liveWallpaper\"" in encoded)
        assertTrue("\"liveStyle\"" in encoded)
        val back = Config.decode(encoded)
        assertEquals(true, back.liveWallpaper)
        assertEquals("sheen", back.liveStyle)

        for (raw in listOf("drift", "sheen", "grid")) {
            assertEquals(raw, Config.decode("""{"version":1,"liveStyle":"$raw"}""").liveStyle)
        }
        for (raw in listOf("", "  ", "neon", "DRIFT-ish")) {
            assertEquals("drift", Config.decode("""{"version":1,"liveStyle":"$raw"}""").liveStyle)
        }
        // An explicit value wins over the base; a missing key keeps the base.
        val base = ConfigSnapshot(liveWallpaper = false, liveStyle = "grid")
        assertEquals("sheen", Config.decode("""{"version":1,"liveStyle":"sheen"}""", base).liveStyle)
        assertEquals("grid", Config.decode("""{"version":1}""", base).liveStyle)
        val baseUnknown = ConfigSnapshot(liveStyle = "unknown")
        assertEquals("drift", Config.decode("""{"version":1}""", baseUnknown).liveStyle)
    }

    @Test fun legacyGamepadRumbleFallsBackToImportedTouchpadHaptics() {
        assertEquals(
            false,
            Config.decode("""{"version":1,"touchpadHaptics":false}""", ConfigSnapshot(gamepadRumble = true)).gamepadRumble,
        )
        assertEquals(
            true,
            Config.decode("""{"version":1,"touchpadHaptics":true}""", ConfigSnapshot(gamepadRumble = false)).gamepadRumble,
        )
    }

    @Test fun explicitGamepadRumbleWinsOverLegacyHaptics() {
        val explicitOn = Config.decode("""{"version":1,"touchpadHaptics":false,"gamepadRumble":true}""")
        assertEquals(false, explicitOn.touchpadHaptics)
        assertEquals(true, explicitOn.gamepadRumble)
        val explicitOff = Config.decode("""{"version":1,"touchpadHaptics":true,"gamepadRumble":false}""")
        assertEquals(true, explicitOff.touchpadHaptics)
        assertEquals(false, explicitOff.gamepadRumble)
    }

    @Test fun gamepadAnalogTrackpadClampsToRange() {
        for (raw in listOf(-99, -1)) {
            val back = Config.decode("""{"version":1,"gamepadAnalogTrackpad":$raw}""")
            assertEquals(0, back.gamepadAnalogTrackpad)
        }
        for (raw in listOf(4, 99)) {
            val back = Config.decode("""{"version":1,"gamepadAnalogTrackpad":$raw}""")
            assertEquals(3, back.gamepadAnalogTrackpad)
        }
        for (valid in 0..3) {
            val back = Config.decode("""{"version":1,"gamepadAnalogTrackpad":$valid}""")
            assertEquals(valid, back.gamepadAnalogTrackpad)
        }
    }

    @Test fun newGamepadDefaultsAndStoredMiniPadFalse() {
        val defaults = ConfigSnapshot()
        assertEquals(true, defaults.gamepadMiniPad)
        assertEquals(0, defaults.gamepadMiniPadMode)
        assertEquals(false, defaults.gamepadPadButton)
        assertEquals(0, defaults.gamepadAnalogTrackpad)
        assertEquals(true, defaults.gamepadRumble)
        assertEquals(true, Config.decode("""{"version":1}""").gamepadMiniPad)
        assertEquals(false, Config.decode("""{"version":1,"gamepadMiniPad":false}""").gamepadMiniPad)
        assertEquals(0, Config.decode("""{"version":1}""").gamepadAnalogTrackpad)
        assertEquals(false, Config.decode("""{"version":1}""").gamepadPadButton)
        // Legacy key: accepted for config compatibility, but ignored by the gamepad UI/view.
        assertEquals(true, Config.decode("""{"version":1,"gamepadPadButton":true}""").gamepadPadButton)
        assertEquals(false, Config.decode("""{"version":1,"gamepadPadButton":false}""").gamepadPadButton)
    }

    @Test fun unknownKeysAreIgnored() {
        val back = Config.decode("""{"version":1,"future":{"a":[1,2]},"theme":"nord","scale":120}""")
        assertEquals(ConfigSnapshot(theme = "nord", scale = 120), back)
    }

    @Test fun valuesAreClampedToTheirRange() {
        val back = Config.decode(
            """{"version":1,"scale":9999,"touchpadSensitivity":999,"touchpadScrollSpeed":999,"touchpadDefaultOled":9,"touchpadDimBrightness":99,"touchpadIdleBlackout":9999,"wsRatios":{"1":5.0},"touchpadStartOrientation":9,"touchpadLandscapeDeck":99,"touchpadPortraitDeck":5,"gamepadMiniPadMode":9}""",
        )
        assertEquals(200, back.scale)
        assertEquals(1, back.gamepadMiniPadMode)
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

    @Test fun weWallpaperRoundTripsAndDropsUnsafeIds() {
        val snap = ConfigSnapshot(weWallpaper = "we-1234_ab")
        assertEquals("we-1234_ab", Config.decode(Config.encode(snap)).weWallpaper)
        assertEquals("", Config.decode("""{"version":1,"weWallpaper":"../../etc"}""").weWallpaper)
        assertEquals("", Config.decode("""{"version":1,"weWallpaper":"a/b"}""").weWallpaper)
        assertThrows(IllegalArgumentException::class.java) {
            Config.decode("""{"version":1,"weWallpaper":42}""")
        }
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

    @Test fun termuxShellRoundTripsAndStaysBackwardCompatible() {
        val encoded = Config.encode(snapshot)
        assertTrue("\"termuxShell\"" in encoded)
        assertEquals(false, Config.decode(encoded).termuxShell)

        // Default when the key is absent (an older export).
        assertEquals(true, Config.decode("""{"version":1}""").termuxShell)

        // A missing key keeps the running base value.
        assertEquals(
            false,
            Config.decode("""{"version":1}""", ConfigSnapshot(termuxShell = false)).termuxShell,
        )

        // Wrong types are still configuration errors.
        assertThrows(IllegalArgumentException::class.java) { Config.decode("""{"version":1,"termuxShell":"yes"}""") }
    }

    @Test fun termuxAutoLaunchRoundTripsSanitizesAndStaysBackwardCompatible() {
        val encoded = Config.encode(snapshot)
        assertTrue("\"termuxAutoLaunch\"" in encoded)
        assertEquals("fastfetch", Config.decode(encoded).termuxAutoLaunch)

        // Missing key: default, or the running base value (also sanitized).
        assertEquals("", Config.decode("""{"version":1}""").termuxAutoLaunch)
        assertEquals(
            "opencode",
            Config.decode("""{"version":1}""", ConfigSnapshot(termuxAutoLaunch = "opencode")).termuxAutoLaunch,
        )
        assertEquals(
            "",
            Config.decode("""{"version":1}""", ConfigSnapshot(termuxAutoLaunch = "bad\ncommand")).termuxAutoLaunch,
        )

        // Valid commands survive; a newline, a control char or >256 chars sanitizes to "".
        assertEquals(
            "clear && fastfetch | head -5",
            Config.decode("""{"version":1,"termuxAutoLaunch":"clear && fastfetch | head -5"}""").termuxAutoLaunch,
        )
        assertEquals("fastfetch", Config.decode("""{"version":1,"termuxAutoLaunch":"  fastfetch  "}""").termuxAutoLaunch)
        for (bad in listOf("a\\nb", "a\\tb", "x".repeat(257))) {
            assertEquals("", Config.decode("""{"version":1,"termuxAutoLaunch":"$bad"}""").termuxAutoLaunch)
        }
        assertEquals("", Config.decode("""{"version":1,"termuxAutoLaunch":""}""").termuxAutoLaunch)
        // encode() never writes a value the decoder would reject.
        assertTrue(
            "\"termuxAutoLaunch\": \"\"" in
                Config.encode(ConfigSnapshot(termuxAutoLaunch = "bad\ncommand")),
        )
        assertThrows(IllegalArgumentException::class.java) {
            Config.decode("""{"version":1,"termuxAutoLaunch":3}""")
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
            """{"version":1,"gamepadRumble":"yes"}""",                  // wrong type
            """{"version":1,"gamepadPadButton":1}""",                  // wrong type
            """{"version":1,"gamepadAnalogTrackpad":"Left"}""",        // wrong type
            """{"version":1,"gamepadMiniPadMode":"right"}""",          // wrong type
            """{"version":1,"gamepadMiniPad":0}""",                    // wrong type
            """{"version":1,"gamepadGyroAim":1}""",                    // wrong type
            """{"version":1,"gamepadGyroSensitivity":"high"}""",       // wrong type
            """{"version":1,"gamepadGyroInvertY":"yes"}""",            // wrong type
            """{"version":1,"gamepadTiltSteer":0}""",                  // wrong type
            """{"version":1,"gamepadTiltSensitivity":"fast"}""",       // wrong type
            """{"version":1,"gamepadTiltDeadzone":"wide"}""",          // wrong type
            """{"version":1,"liveWallpaper":"yes"}""",                 // wrong type
            """{"version":1,"liveWallpaper":1}""",                     // wrong type
            """{"version":1,"liveStyle":1}""",                         // wrong type
            """{"version":1,"liveStyle":true}""",                      // wrong type
            """{"version":1,}""",                      // trailing comma
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { Config.decode(bad) }
        }
    }
}
