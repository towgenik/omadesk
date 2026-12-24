package dev.omadesk.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayCaptureIdsTest {
    @Test
    fun physicalLocalUniqueIdYieldsNumericId() {
        val id = DisplayCaptureIds.localPhysicalId("local:4619827259835644672")
        assertEquals("4619827259835644672", id)
        assertTrue(id!!.matches(Regex("[0-9]+")))
        assertNull(DisplayCaptureIds.localPhysicalId("virtual:com.android.shell,2000,scrcpy,0"))
        assertNull(DisplayCaptureIds.localPhysicalId("local:"))
        assertNull(DisplayCaptureIds.localPhysicalId("local:12x"))
        assertNull(DisplayCaptureIds.localPhysicalId(null))
        assertFalse(DisplayCaptureIds.isVirtual("local:0"))
        assertTrue(DisplayCaptureIds.isVirtual("virtual:com.android.shell,2000,scrcpy,0"))
    }

    @Test
    fun resolvePhysicalDoesNotQuerySurfaceFlinger() {
        val resolved = DisplayCaptureIds.resolve(
            uniqueId = "local:4619827259835644672",
            displayName = "EMU_display_0",
            displayIdDump = { error("must not query --display-id for physical displays") },
            displaysDump = { error("must not query --displays for physical displays") },
        )
        assertEquals("4619827259835644672", resolved)
    }

    @Test
    fun resolveRejectsBadLocalId() {
        val e = assertThrows(IllegalStateException::class.java) {
            DisplayCaptureIds.resolve(
                uniqueId = "local:not-a-number",
                displayName = null,
                displayIdDump = { error("must not query --display-id") },
                displaysDump = { error("must not query --displays") },
            )
        }
        assertEquals("bad display id", e.message)
    }

    @Test
    fun android16DisplayIdVirtualLinesAreParsed() {
        val dump = """
            Display 4619827259835644672 (HWC display 0): port=0 pnpId=GGL displayName="EMU_display_0"
            Display 11529215046664542483 (Virtual display): port=1 pnpId= displayName="scrcpy"
            Display 11529215046664542999 (Virtual display): port=2 pnpId= displayName="Omadesk"
        """.trimIndent()
        val ids = DisplayCaptureIds.parseDisplayIdVirtuals(dump)
        assertEquals(listOf("11529215046664542483", "11529215046664542999"), ids)
        assertTrue(ids.all { it.matches(Regex("[0-9]+")) })

        val physicalOnly = "Display 4619827259835644672 (HWC display 0): port=0 pnpId=GGL displayName=\"EMU_display_0\""
        assertTrue(DisplayCaptureIds.parseDisplayIdVirtuals(physicalOnly).isEmpty())

        val resolved = DisplayCaptureIds.resolve(
            uniqueId = "virtual:com.android.shell,2000,scrcpy,0",
            displayName = "scrcpy",
            displayIdDump = { dump },
            displaysDump = { error("should prefer --display-id when it lists a virtual display") },
        )
        assertEquals("11529215046664542999", resolved)
    }

    @Test
    fun android15DisplaysBlocksAreParsed() {
        val displaysDump = """
            Display 4619827259835644672
                powerMode=On
            Virtual Display 11529215046664542483
                name="scrcpy"
                powerMode=On
            Virtual Display 11529215046664542484
                name="Omadesk"
                powerMode=On
        """.trimIndent()
        assertEquals(
            listOf(
                DisplayCaptureIds.VirtualDisplay("11529215046664542483", "scrcpy"),
                DisplayCaptureIds.VirtualDisplay("11529215046664542484", "Omadesk"),
            ),
            DisplayCaptureIds.parseVirtualDisplays(displaysDump),
        )
    }

    @Test
    fun android15FallbackUsesDisplaysDumpWhenDisplayIdHasNoVirtuals() {
        val displayIdDump = "Display 4619827259835644672 (HWC display 0): port=0 pnpId=GGL displayName=\"EMU_display_0\""
        val displaysDump = """
            Virtual Display 11529215046664542483
                name="Omadesk"
                powerMode=On
            Virtual Display 11529215046664542484
                name="scrcpy"
                powerMode=On
        """.trimIndent()
        val unique = "virtual:com.android.shell,2000,scrcpy,0"
        assertEquals(
            "11529215046664542484",
            DisplayCaptureIds.resolve(unique, "scrcpy", { displayIdDump }, { displaysDump }),
        )
        assertEquals(
            "11529215046664542483",
            DisplayCaptureIds.resolve(unique, "Omadesk", { displayIdDump }, { displaysDump }),
        )
    }

    @Test
    fun android15MultipleVirtualDisplaysMatchByDisplayName() {
        val displays = listOf(
            DisplayCaptureIds.VirtualDisplay("111", "scrcpy"),
            DisplayCaptureIds.VirtualDisplay("222", "scrcpy-2"),
            DisplayCaptureIds.VirtualDisplay("333", null),
        )
        assertEquals("111", DisplayCaptureIds.matchVirtualByName(displays, "scrcpy"))
        assertEquals("222", DisplayCaptureIds.matchVirtualByName(displays, "scrcpy-2"))
        // No exact match (or unknown name): fall back to the last virtual display.
        assertEquals("333", DisplayCaptureIds.matchVirtualByName(displays, "unknown"))
        assertEquals("333", DisplayCaptureIds.matchVirtualByName(displays, null))
        assertEquals("333", DisplayCaptureIds.matchVirtualByName(displays, ""))
        assertNull(DisplayCaptureIds.matchVirtualByName(emptyList(), "scrcpy"))
    }

    @Test
    fun android15AmbiguousDuplicateNamesFallBackToLastVirtualDisplay() {
        val displays = listOf(
            DisplayCaptureIds.VirtualDisplay("111", "scrcpy"),
            DisplayCaptureIds.VirtualDisplay("222", "scrcpy"),
            DisplayCaptureIds.VirtualDisplay("333", "other"),
        )
        // Two blocks share the target name, so matching is ambiguous: use the last virtual display.
        assertEquals("333", DisplayCaptureIds.matchVirtualByName(displays, "scrcpy"))
    }

    @Test
    fun displayNamesWithQuotesAndEscapesAreDecoded() {
        val displaysDump = "Virtual Display 900\n    name=\"desk \\\"work\\\" \\\\ 1\"\n    powerMode=On\n"
        val parsed = DisplayCaptureIds.parseVirtualDisplays(displaysDump)
        assertEquals(1, parsed.size)
        assertEquals("900", parsed[0].id)
        assertEquals("desk \"work\" \\ 1", parsed[0].name)
        assertEquals("900", DisplayCaptureIds.matchVirtualByName(parsed, "desk \"work\" \\ 1"))
    }

    @Test
    fun displayNameIsScopedToItsVirtualDisplayBlock() {
        val displaysDump = """
            Virtual Display 111
                powerMode=On
            Some Other Section
                name="should-not-attach"
            Virtual Display 222
                name="scrcpy"
                powerMode=On
        """.trimIndent()
        assertEquals(
            listOf(
                DisplayCaptureIds.VirtualDisplay("111", null),
                DisplayCaptureIds.VirtualDisplay("222", "scrcpy"),
            ),
            DisplayCaptureIds.parseVirtualDisplays(displaysDump),
        )
    }

    @Test
    fun noVirtualDisplayFailsClearly() {
        val physicalOnly = "Display 4619827259835644672 (HWC display 0): port=0 pnpId=GGL displayName=\"EMU_display_0\""
        val emptyDisplays = """
            Display 4619827259835644672
                powerMode=On
        """.trimIndent()
        assertTrue(DisplayCaptureIds.parseVirtualDisplays(emptyDisplays).isEmpty())
        val e = assertThrows(IllegalStateException::class.java) {
            DisplayCaptureIds.resolve(
                uniqueId = "virtual:com.android.shell,2000,scrcpy,0",
                displayName = "scrcpy",
                displayIdDump = { physicalOnly },
                displaysDump = { emptyDisplays },
            )
        }
        assertTrue(e.message!!.contains("no surfaceflinger id"))
    }

    @Test
    fun android16MultipleVirtualsMatchNameViaDisplaysWhenAvailable() {
        val displayIdDump = """
            Display 4619827259835644672 (HWC display 0): port=0 pnpId=GGL displayName="EMU_display_0"
            Display 11529215046664542483 (Virtual display): port=1 pnpId= displayName="scrcpy"
            Display 11529215046664542999 (Virtual display): port=2 pnpId= displayName="Omadesk"
        """.trimIndent()
        val displaysDump = """
            Virtual Display 11529215046664542483
                name="scrcpy"
                powerMode=On
            Virtual Display 11529215046664542999
                name="Omadesk"
                powerMode=On
        """.trimIndent()
        val unique = "virtual:com.android.shell,2000,scrcpy,0"
        assertEquals(
            "11529215046664542483",
            DisplayCaptureIds.resolve(unique, "scrcpy", { displayIdDump }, { displaysDump }),
        )
        assertEquals(
            "11529215046664542999",
            DisplayCaptureIds.resolve(unique, "Omadesk", { displayIdDump }, { displaysDump }),
        )
        // Unknown name falls back to the newest virtual display; a throwing --displays dump does too.
        assertEquals(
            "11529215046664542999",
            DisplayCaptureIds.resolve(unique, "missing", { displayIdDump }, { displaysDump }),
        )
        assertEquals(
            "11529215046664542999",
            DisplayCaptureIds.resolve(unique, "scrcpy", { displayIdDump }, { error("unavailable") }),
        )
    }

    @Test
    fun recordingIsRejectedOnlyOnAndroid15VirtualDisplays() {
        val virtual = "virtual:com.android.shell,2000,scrcpy,0"
        val physical = "local:4619827259835644672"
        assertTrue(DisplayCaptureIds.recordingUnsupportedOnVirtual(virtual, 35))
        assertFalse(DisplayCaptureIds.recordingUnsupportedOnVirtual(virtual, 36))
        assertFalse(DisplayCaptureIds.recordingUnsupportedOnVirtual(virtual, 37))
        assertFalse(DisplayCaptureIds.recordingUnsupportedOnVirtual(physical, 35))
        assertFalse(DisplayCaptureIds.recordingUnsupportedOnVirtual(physical, 36))
        assertEquals(
            "Recording is not supported on this display on Android 15",
            DisplayCaptureIds.RECORD_VIRTUAL_UNSUPPORTED_A15,
        )
    }
}
