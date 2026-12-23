package dev.omadesk.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxAutoLaunchTest {
    // ---- sanitizeCommand -----------------------------------------------------------------

    @Test
    fun sanitizeTrimsAndKeepsOrdinaryCommands() {
        assertEquals("fastfetch", TermuxAutoLaunch.sanitizeCommand("  fastfetch  "))
        assertEquals("fastfetch", TermuxAutoLaunch.sanitizeCommand("fastfetch"))
        assertEquals("opencode", TermuxAutoLaunch.sanitizeCommand("  opencode  "))
        assertEquals("clear && fastfetch | head -5", TermuxAutoLaunch.sanitizeCommand("clear && fastfetch | head -5"))
        assertEquals("echo 'hi there' \"quoted\"", TermuxAutoLaunch.sanitizeCommand("echo 'hi there' \"quoted\""))
        assertEquals("FOO=1 command --flag=value", TermuxAutoLaunch.sanitizeCommand("FOO=1 command --flag=value"))
    }

    @Test
    fun sanitizeRejectsNewlinesAndControlCharacters() {
        assertEquals("", TermuxAutoLaunch.sanitizeCommand("echo a\necho b"))
        assertEquals("", TermuxAutoLaunch.sanitizeCommand("echo a\rb"))
        assertEquals("", TermuxAutoLaunch.sanitizeCommand("a\tb"))
        assertEquals("", TermuxAutoLaunch.sanitizeCommand("a\u0000b"))
        assertEquals("", TermuxAutoLaunch.sanitizeCommand("a\u0007b"))
        assertEquals("", TermuxAutoLaunch.sanitizeCommand("\n"))
    }

    @Test
    fun sanitizeEnforcesTheLengthLimit() {
        val max = "x".repeat(TermuxAutoLaunch.MAX_COMMAND_LENGTH)
        assertEquals(max, TermuxAutoLaunch.sanitizeCommand(max))
        assertEquals("", TermuxAutoLaunch.sanitizeCommand(max + "x"))
        assertEquals("", TermuxAutoLaunch.sanitizeCommand("   "))
        assertEquals("", TermuxAutoLaunch.sanitizeCommand(""))
    }

    // ---- bashrcBlock ---------------------------------------------------------------------

    @Test
    fun blockHasMarkersAndRunsOnlyInteractively() {
        val expected = """
            # >>> omadesk auto-launch >>>
            if [[ $- == *i* ]]; then
              fastfetch
            fi
            # <<< omadesk auto-launch <<<
        """.trimIndent()
        assertEquals(expected, TermuxAutoLaunch.bashrcBlock("fastfetch"))
        assertTrue(TermuxAutoLaunch.bashrcBlock("fastfetch").contains("[[ \$- == *i* ]]"))
    }

    @Test
    fun emptyCommandHasNoBlock() {
        assertEquals("", TermuxAutoLaunch.bashrcBlock(""))
        assertEquals("", TermuxAutoLaunch.bashrcBlock("   "))
        assertEquals("", TermuxAutoLaunch.bashrcBlock("a\nb"))
    }

    // ---- applyToBashrc -------------------------------------------------------------------

    @Test
    fun appendsToAnEmptyOrMissingBashrc() {
        val expected = TermuxAutoLaunch.bashrcBlock("opencode") + "\n"
        assertEquals(expected, TermuxAutoLaunch.applyToBashrc("", "opencode"))
        // Blank lines are content like any other and stay before the block.
        assertEquals("\n\n$expected", TermuxAutoLaunch.applyToBashrc("\n\n", "opencode"))
    }

    @Test
    fun preservesCommentsOrderAndOtherLines() {
        val existing = "# mine\nexport PATH=\"\$PATH:\$HOME/bin\"\nalias ll='ls -l'\n"
        val applied = TermuxAutoLaunch.applyToBashrc(existing, "fastfetch")
        assertTrue(applied.startsWith(existing))
        assertEquals(existing + TermuxAutoLaunch.bashrcBlock("fastfetch") + "\n", applied)
        // Clearing removes only the managed block.
        assertEquals(existing, TermuxAutoLaunch.applyToBashrc(applied, ""))
    }

    @Test
    fun isIdempotent() {
        val once = TermuxAutoLaunch.applyToBashrc("# keep\n", "fastfetch")
        assertEquals(once, TermuxAutoLaunch.applyToBashrc(once, "fastfetch"))
        assertEquals(once, TermuxAutoLaunch.applyToBashrc(TermuxAutoLaunch.applyToBashrc(once, "grok"), "fastfetch"))
    }

    @Test
    fun replacesThePreviousCommandInsteadOfStacking() {
        val applied = TermuxAutoLaunch.applyToBashrc(
            TermuxAutoLaunch.applyToBashrc("# keep\n", "fastfetch"),
            "opencode",
        )
        assertEquals(1, Regex(Regex.escape(TermuxAutoLaunch.START_MARKER)).findAll(applied).count())
        assertEquals(1, Regex(Regex.escape(TermuxAutoLaunch.END_MARKER)).findAll(applied).count())
        assertTrue(applied.contains("  opencode\n"))
        assertFalse(applied.contains("fastfetch"))
        assertTrue(applied.startsWith("# keep\n"))
    }

    @Test
    fun clearRemovesTheBlockAndKeepsTheRest() {
        val withBlock = "# one\n${TermuxAutoLaunch.bashrcBlock("grok")}\n# two\n"
        assertEquals("# one\n# two\n", TermuxAutoLaunch.applyToBashrc(withBlock, ""))
        assertEquals("", TermuxAutoLaunch.applyToBashrc(TermuxAutoLaunch.applyToBashrc("", "pi"), ""))
    }

    @Test
    fun handlesCrlfAndNormalizesToLf() {
        val existing = "# one\r\nexport A=1\r\n"
        val applied = TermuxAutoLaunch.applyToBashrc(existing, "fastfetch")
        assertFalse(applied.contains("\r"))
        assertTrue(applied.startsWith("# one\nexport A=1\n"))
        assertEquals("# one\nexport A=1\n", TermuxAutoLaunch.applyToBashrc(applied, ""))
    }

    @Test
    fun removesPartialAndOrphanMarkerBlocks() {
        // A start marker without an end marker owns the rest of the file.
        val partial = "keep1\n${TermuxAutoLaunch.START_MARKER}\nold\nkeep2\n"
        assertEquals("keep1", TermuxAutoLaunch.applyToBashrc(partial, ""))
        // An orphan end marker is removed on its own.
        assertEquals("a\nb\n", TermuxAutoLaunch.applyToBashrc("a\n${TermuxAutoLaunch.END_MARKER}\nb\n", ""))
        // Two blocks collapse into one.
        val two = TermuxAutoLaunch.applyToBashrc(TermuxAutoLaunch.applyToBashrc("x\n", "a"), "b")
        val doubled = two + TermuxAutoLaunch.bashrcBlock("c") + "\n"
        val result = TermuxAutoLaunch.applyToBashrc(doubled, "pi")
        assertEquals(1, Regex(Regex.escape(TermuxAutoLaunch.START_MARKER)).findAll(result).count())
        assertTrue(result.contains("  pi\n"))
    }

    @Test
    fun markerLinesMayBeIndented() {
        val indented = "keep\n  ${TermuxAutoLaunch.START_MARKER}\nold\n  ${TermuxAutoLaunch.END_MARKER}\n"
        assertEquals("keep\n", TermuxAutoLaunch.applyToBashrc(indented, ""))
    }

    // ---- presets -------------------------------------------------------------------------

    @Test
    fun presetsAreUniqueAndSanitized() {
        val presets = TermuxAutoLaunch.presets
        assertEquals("None", presets.first().label)
        assertEquals("", presets.first().command)
        assertEquals(presets.size, presets.map { it.id }.distinct().size)
        assertEquals(presets.size, presets.map { it.command }.distinct().size)
        for (preset in presets) {
            assertEquals(preset.command, TermuxAutoLaunch.sanitizeCommand(preset.command))
        }
        assertEquals(
            listOf("", "fastfetch", "opencode", "grok", "claude", "codex", "pi"),
            presets.map { it.command },
        )
    }
}
