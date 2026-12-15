package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Test

class LandscapeKeyboardTest {
    @Test
    fun allFiveAnsi65RowsSumToExact16Units() {
        assertEquals(5, Ansi65Layout.rows.size)
        for ((idx, row) in Ansi65Layout.rows.withIndex()) {
            val total = row.sumOf { it.weight.toDouble() }.toFloat()
            assertEquals("Row $idx total units", 16.0f, total, 0.001f)
        }
    }

    @Test
    fun ansiRowStaggerMatchesHardwareStandard() {
        fun startU(rowIdx: Int, label: String): Float {
            val spans = Ansi65Layout.unitSpans(rowIdx)
            val i = Ansi65Layout.rows[rowIdx].indexOfFirst { it.label == label }
            return spans[i].first
        }
        assertEquals(1.0f, startU(0, "1"), 0.001f)
        assertEquals(1.5f, startU(1, "q"), 0.001f) // +0.50u from 1
        assertEquals(1.75f, startU(2, "a"), 0.001f) // +0.25u from q
        assertEquals(2.25f, startU(3, "z"), 0.001f) // +0.50u from a
    }

    @Test
    fun invertedTArrowsAlignVertically() {
        fun span(rowIdx: Int, label: String): Pair<Float, Float> {
            val spans = Ansi65Layout.unitSpans(rowIdx)
            val i = Ansi65Layout.rows[rowIdx].indexOfFirst { it.label == label }
            return spans[i]
        }
        val up = span(3, "↑")
        val left = span(4, "←")
        val down = span(4, "↓")
        val right = span(4, "→")
        assertEquals(14.0f, up.first, 0.001f)
        assertEquals(15.0f, up.second, 0.001f)
        assertEquals(up.first, down.first, 0.001f)
        assertEquals(up.second, down.second, 0.001f)
        assertEquals(left.second, down.first, 0.001f)
        assertEquals(down.second, right.first, 0.001f)
    }

    @Test
    fun shiftSwapsSymbolKeycapsAndSubLabels() {
        val one = Ansi65Layout.rows[0].first { it.label == "1" }
        assertEquals("1", Ansi65Layout.displayLabel(one, shiftActive = false, fnActive = false, capsLock = false))
        assertEquals("!", Ansi65Layout.subLabel(one, shiftActive = false, fnActive = false))

        assertEquals("!", Ansi65Layout.displayLabel(one, shiftActive = true, fnActive = false, capsLock = false))
        assertEquals("1", Ansi65Layout.subLabel(one, shiftActive = true, fnActive = false))

        assertEquals("F1", Ansi65Layout.displayLabel(one, shiftActive = true, fnActive = true, capsLock = false))
        assertEquals("", Ansi65Layout.subLabel(one, shiftActive = true, fnActive = true))
    }
}
