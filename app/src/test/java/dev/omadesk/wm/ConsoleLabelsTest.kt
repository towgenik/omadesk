package dev.omadesk.wm

import dev.omadesk.termux.TermuxReadiness
import org.junit.Assert.assertEquals
import org.junit.Test

/** The console's pure label helpers: readiness headers and the running clock. */
class ConsoleLabelsTest {
    @Test
    fun readinessLabelsCoverEveryState() {
        assertEquals("NOT INSTALLED", readinessLabel(TermuxReadiness.NOT_INSTALLED))
        assertEquals("UPDATE NEEDED", readinessLabel(TermuxReadiness.OLD_TERMUX))
        assertEquals("PERMISSION MISSING", readinessLabel(TermuxReadiness.PERMISSION_MISSING))
        assertEquals("EXTERNAL COMMANDS BLOCKED", readinessLabel(TermuxReadiness.EXTERNAL_APPS_BLOCKED))
        assertEquals("NOT CHECKED", readinessLabel(TermuxReadiness.UNKNOWN_EXTERNAL_APPS))
        assertEquals("READY", readinessLabel(TermuxReadiness.READY))
        // Every state has a label: a new enum entry must not silently print a stale one.
        assertEquals(TermuxReadiness.entries.size, TermuxReadiness.entries.map(::readinessLabel).toSet().size)
    }

    @Test
    fun elapsedLabelIsMinutesAndPaddedSeconds() {
        assertEquals("0:00", elapsedLabel(0))
        assertEquals("0:00", elapsedLabel(-500))
        assertEquals("0:07", elapsedLabel(7_000))
        assertEquals("0:59", elapsedLabel(59_999))
        assertEquals("1:00", elapsedLabel(60_000))
        assertEquals("12:05", elapsedLabel(725_000))
    }
}
