package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun popupGridReservesTopBandAndShrinksPopupsForAllRows() {
        val density = 2.625f
        for (heightDp in listOf(240, 300, 360, 420)) {
            val h = heightDp * density
            val grid = KeyboardGeometry.grid(h, density, Ansi65Layout.rows.size)
            val margin = KeyboardGeometry.POPUP_MARGIN_DP * density
            val gap = KeyboardGeometry.POPUP_GAP_DP * density
            // Top row starts exactly one popup + gap + margin below the top edge.
            assertEquals(margin + gap + grid.popupHeight, grid.topInset, 0.01f)
            // All five rows plus the popup band fill the view without overflow.
            assertEquals(h, grid.topInset + grid.rowHeight * Ansi65Layout.rows.size, 0.05f)
            // Popup is smaller than the old 1.25 * keyH geometry (and smaller than a key row).
            assertTrue(grid.popupHeight < grid.rowHeight)
            assertTrue(grid.popupHeight < 1.25f * (h / Ansi65Layout.rows.size))

            val rowH = grid.rowHeight
            for (rowIdx in 0 until Ansi65Layout.rows.size) {
                val top = grid.topInset + rowIdx * rowH
                val keyW = 0.04f * 600f * density
                val popup = KeyboardGeometry.popupRect(
                    keyLeft = 10f * density, keyTop = top, keyWidth = keyW,
                    viewWidth = 600f * density, viewHeight = h, density = density,
                    popupHeight = grid.popupHeight,
                )
                // Always above the pressed key and fully inside the view.
                assertTrue("$heightDp row $rowIdx popup below key", popup.bottom <= top - gap + 0.01f)
                assertTrue(popup.top >= margin - 0.01f)
                assertTrue(popup.bottom <= h - margin + 0.01f)
                assertTrue(popup.left >= margin - 0.01f)
                assertTrue(popup.right <= 600f * density - margin + 0.01f)
                assertTrue(popup.width > 0f && popup.height > 0f)
            }
            val topPopup = KeyboardGeometry.popupRect(
                keyLeft = 10f * density, keyTop = grid.topInset, keyWidth = 0.04f * 600f * density,
                viewWidth = 600f * density, viewHeight = h, density = density,
                popupHeight = grid.popupHeight,
            )
            assertEquals(margin, topPopup.top, 0.01f)
            assertEquals(grid.topInset - gap, topPopup.bottom, 0.01f)
        }
    }

    @Test
    fun popupWidthAndTextSizeClampForNarrowViewsAndSmallPopups() {
        val density = 2f
        val w = 60f
        val popup = KeyboardGeometry.popupRect(
            keyLeft = 20f, keyTop = 80f, keyWidth = 40f,
            viewWidth = w, viewHeight = 200f, density = density, popupHeight = 20f,
        )
        assertTrue(popup.left >= KeyboardGeometry.POPUP_MARGIN_DP * density - 0.01f)
        assertTrue(popup.right <= w - KeyboardGeometry.POPUP_MARGIN_DP * density + 0.01f)
        assertTrue(popup.width > 0f)
        val small = KeyboardGeometry.popupTextSize(10f, density)
        val large = KeyboardGeometry.popupTextSize(100f, density)
        assertFalse(small <= 0f)
        assertTrue(small <= 10f * 0.6f)
        assertTrue(large <= 20f * density + 0.01f)
    }
}
