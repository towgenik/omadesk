package dev.omadesk.config

import dev.omadesk.ui.C

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeymapTest {
    @Test
    fun defaultBindingsHaveUniqueChords() {
        val seen = HashMap<Chord, KeyBinding>()
        for (b in Keymap.bindings) {
            val chord = b.chord()
            val prev = seen.put(chord, b)
            assertNull(
                "Duplicate default chord ${chord.encode()}: ${prev?.id} and ${b.id}",
                prev,
            )
        }
    }

    @Test
    fun backHomeAndOverviewDefaultsExist() {
        val back = Keymap.bindings.firstOrNull { it.action == Keymap.BACK }
        assertNotNull(back)
        assertEquals(KeyEvent.KEYCODE_DEL, back!!.key)
        assertTrue(back.meta && !back.shift && !back.ctrl && !back.alt)

        val home = Keymap.bindings.firstOrNull { it.action == Keymap.HOME }
        assertNotNull(home)
        assertEquals(KeyEvent.KEYCODE_H, home!!.key)
        assertTrue(home.meta && !home.shift && !home.ctrl && !home.alt)

        val overview = Keymap.bindings.firstOrNull { it.action == Keymap.OVERVIEW }
        assertNotNull(overview)
        assertEquals(KeyEvent.KEYCODE_TAB, overview!!.key)
        assertTrue(overview.meta && overview.ctrl && !overview.shift && !overview.alt)
    }

    @Test
    fun chordEncodeDecodeRoundTrip() {
        val samples = listOf(
            Chord(KeyEvent.KEYCODE_DEL, meta = true),
            Chord(KeyEvent.KEYCODE_H, meta = true),
            Chord(KeyEvent.KEYCODE_TAB, meta = true, ctrl = true),
            Chord(KeyEvent.KEYCODE_S, meta = true, shift = true, alt = true),
            Chord(KeyEvent.KEYCODE_F11),
        )
        for (c in samples) {
            assertEquals(c, Chord.decode(c.encode()))
        }
        // A chord without a real key can never match a KeyEvent, so it is not accepted as an override.
        assertNull(Chord.decode("0:1"))
        assertNull(Chord.decode("-1:1"))
        assertNull(Chord.decode(""))
        assertNull(Chord.decode("abc"))
    }

    @Test
    fun reservedHardwareKeysAreRejected() {
        val reserved = listOf(
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_APP_SWITCH,
        )
        for (code in reserved) {
            assertNotNull(
                "Reserved key $code without Super should be rejected",
                Keymap.rejected(Chord(code), Keymap.BACK),
            )
            assertNotNull(
                "Reserved key $code with Super should be rejected",
                Keymap.rejected(Chord(code, meta = true), Keymap.BACK),
            )
        }
    }

    @Test
    fun humanReadableKeyNames() {
        assertEquals("Backspace", Keymap.keyName(KeyEvent.KEYCODE_DEL))
        assertEquals("Delete", Keymap.keyName(KeyEvent.KEYCODE_FORWARD_DEL))
        assertEquals("Left", Keymap.keyName(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("Esc", Keymap.keyName(KeyEvent.KEYCODE_ESCAPE))
        assertEquals("Print", Keymap.keyName(KeyEvent.KEYCODE_SYSRQ))
        assertEquals("Super + Backspace", Keymap.label(Chord(KeyEvent.KEYCODE_DEL, meta = true)))
    }

    @Test
    fun terminalAndHarnessDefaultsExist() {
        val terminal = Keymap.bindings.firstOrNull { it.action == Keymap.TERMINAL }
        assertNotNull(terminal)
        assertEquals(KeyEvent.KEYCODE_ENTER, terminal!!.key)
        assertTrue(terminal.meta && !terminal.ctrl && !terminal.shift && !terminal.alt)
        assertEquals("Super + Enter", Keymap.label(terminal))

        val harness = Keymap.bindings.firstOrNull { it.action == Keymap.HARNESS }
        assertNotNull(harness)
        assertEquals(KeyEvent.KEYCODE_ENTER, harness!!.key)
        assertTrue(harness.meta && harness.ctrl && !harness.shift && !harness.alt)
        assertEquals("Super + Ctrl + Enter", Keymap.label(harness))

        // The Help overlay is generated from the same table, so both actions must be listed there.
        val titles = Keymap.grouped(Keymap.bindings).map { it.title }
        assertTrue("Terminal (Termux)" in titles)
        assertTrue("CLI launcher" in titles)
    }

    @Test
    fun importedOverridesCannotShadowADefaultShortcut() {
        val terminal = Keymap.bindings.first { it.action == Keymap.TERMINAL }
        val copy = Keymap.bindings.first { it.action == Keymap.COPY }
        val shadow = Chord(terminal.key, meta = true)
        val rejected = resolveKeyOverrides("${copy.id}=${shadow.encode()}")
        assertEquals(emptyMap<String, Chord>(), rejected.overrides)
        assertEquals(Keymap.bindings, rejected.effective)

        val free = Chord(KeyEvent.KEYCODE_F12, meta = true, ctrl = true, alt = true, shift = true)
        val accepted = resolveKeyOverrides("${copy.id}=${free.encode()}")
        assertEquals(mapOf(copy.id to free), accepted.overrides)
        assertEquals(free, accepted.effective.first { it.id == copy.id }.chord())

        // Two overrides claiming one chord: the earlier binding in the table keeps it.
        val cut = Keymap.bindings.first { it.action == Keymap.CUT }
        val collide = resolveKeyOverrides("${copy.id}=${free.encode()},${cut.id}=${free.encode()}")
        assertEquals(setOf(copy.id), collide.overrides.keys)
        assertEquals(free, collide.effective.first { it.id == copy.id }.chord())
        assertEquals(Keymap.bindings.first { it.id == cut.id }.chord(), collide.effective.first { it.id == cut.id }.chord())
    }

    @Test
    fun groupedMergesMultiChordActions() {
        val groups = Keymap.grouped(Keymap.bindings)

        val close = groups.first { it.bindings.first().action == Keymap.CLOSE }
        assertEquals(listOf("Super + Q", "Super + W", "Alt + F4"), Keymap.groupLabels(close))

        val fs = groups.first { it.bindings.first().action == Keymap.FULLSCREEN }
        assertEquals(listOf("Super + F", "F11"), Keymap.groupLabels(fs))

        val wp = groups.first { it.bindings.first().action == Keymap.WALLPAPER }
        assertEquals(listOf("Super + Ctrl + W", "Super + Ctrl + Space"), Keymap.groupLabels(wp))

        val shot = groups.first { it.bindings.first().action == Keymap.SCREENSHOT }
        assertEquals(listOf("Super + Shift + S", "Super + Ctrl + Alt + C", "Print"), Keymap.groupLabels(shot))

        val overview = groups.first { it.bindings.first().action == Keymap.OVERVIEW }
        assertEquals(listOf("Super + Ctrl + Tab", "Super + Alt + Tab"), Keymap.groupLabels(overview))

        val wsCount = groups.count { it.bindings.first().action == Keymap.WORKSPACE }
        assertEquals(9, wsCount)
    }
}
