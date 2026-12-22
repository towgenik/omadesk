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
    fun gridFillsFullHeightWithNoReservedTopBand() {
        val rowCount = Ansi65Layout.rows.size
        for (density in listOf(1.5f, 2f, 2.625f, 3f)) {
            for (heightDp in listOf(160, 240, 300, 360, 420)) {
                val h = heightDp * density
                val grid = KeyboardGeometry.grid(h, density, rowCount)
                // No reserved top band; rows fill the entire keyboard height.
                assertEquals(0f, grid.topInset, 0.001f)
                assertEquals(h, grid.rowHeight * rowCount, 0.01f)
                assertEquals(h, grid.topInset + grid.rowHeight * rowCount, 0.01f)
                assertTrue(grid.rowHeight > 0f)
                assertTrue(grid.popupHeight > 0f)
                assertTrue(grid.popupHeight < grid.rowHeight)
                assertEquals(
                    grid.rowHeight * KeyboardGeometry.POPUP_HEIGHT_RATIO,
                    grid.popupHeight,
                    0.01f,
                )
            }
        }
    }

    @Test
    fun lowerRowPopupsStayInsideViewWithDefaultMinTop() {
        val rowCount = Ansi65Layout.rows.size
        for (density in listOf(1.5f, 2f, 2.625f, 3f)) {
            for (heightDp in listOf(240, 300, 360, 420)) {
                val h = heightDp * density
                val viewW = 600f * density
                val margin = KeyboardGeometry.POPUP_MARGIN_DP * density
                val gap = KeyboardGeometry.POPUP_GAP_DP * density
                val grid = KeyboardGeometry.grid(h, density, rowCount)
                val rowH = grid.rowHeight
                val keyW = 0.04f * viewW

                for (rowIdx in 1 until rowCount) {
                    val keyTop = grid.topInset + rowIdx * rowH
                    val popup = KeyboardGeometry.popupRect(
                        keyLeft = 10f * density, keyTop = keyTop, keyWidth = keyW,
                        viewWidth = viewW, viewHeight = h, density = density,
                        popupHeight = grid.popupHeight,
                    )
                    assertTrue("$density/$heightDp row $rowIdx width", popup.width > 0f)
                    assertTrue("$density/$heightDp row $rowIdx height", popup.height > 0f)
                    assertTrue(
                        "$density/$heightDp row $rowIdx popup bottom above key",
                        popup.bottom <= keyTop - gap + 0.01f,
                    )
                    assertTrue(
                        "$density/$heightDp row $rowIdx popup top inside view",
                        popup.top >= margin - 0.01f,
                    )
                    assertTrue(popup.bottom <= h - margin + 0.01f)
                    assertTrue(popup.left >= margin - 0.01f)
                    assertTrue(popup.right <= viewW - margin + 0.01f)
                }
            }
        }
    }

    @Test
    fun topRowPopupWithNegativeMinTopSitsAboveViewAndClampsToStageTop() {
        val rowCount = Ansi65Layout.rows.size
        val density = 2.625f
        val h = 300f * density
        val viewW = 600f * density
        val margin = KeyboardGeometry.POPUP_MARGIN_DP * density
        val gap = KeyboardGeometry.POPUP_GAP_DP * density
        val grid = KeyboardGeometry.grid(h, density, rowCount)
        val keyTop = grid.topInset
        val keyW = 0.04f * viewW
        val ph = grid.popupHeight

        // Negative minTop small enough to clamp the popup top (stage top below desired top).
        val clampedMinTop = -(gap + ph * 0.5f)
        val clamped = KeyboardGeometry.popupRect(
            keyLeft = 10f * density, keyTop = keyTop, keyWidth = keyW,
            viewWidth = viewW, viewHeight = h, density = density,
            popupHeight = ph, minTop = clampedMinTop,
        )
        assertEquals(clampedMinTop, clamped.top, 0.01f)
        assertTrue(clamped.top < 0f)
        assertTrue(clamped.bottom <= keyTop - gap + 0.01f)
        assertEquals(keyTop - gap, clamped.bottom, 0.01f)
        assertTrue(clamped.top + clamped.height <= keyTop - gap + 0.01f)
        assertTrue(clamped.height > 0f)
        assertTrue(clamped.height < ph)
        assertTrue(clamped.left >= margin - 0.01f)
        assertTrue(clamped.right <= viewW - margin + 0.01f)

        // Negative minTop high enough above the stage top lets the full popup sit above the view.
        val freeMinTop = -(gap + ph + margin)
        val free = KeyboardGeometry.popupRect(
            keyLeft = 10f * density, keyTop = keyTop, keyWidth = keyW,
            viewWidth = viewW, viewHeight = h, density = density,
            popupHeight = ph, minTop = freeMinTop,
        )
        assertTrue(free.top >= freeMinTop - 0.01f)
        assertTrue(free.top < 0f)
        assertEquals(keyTop - gap, free.bottom, 0.01f)
        assertEquals(ph, free.height, 0.01f)
        assertTrue(free.left >= margin - 0.01f)
        assertTrue(free.right <= viewW - margin + 0.01f)
    }

    @Test
    fun popupShrinksRatherThanCoveringKeyWhenSpaceIsTight() {
        val density = 2f
        val margin = KeyboardGeometry.POPUP_MARGIN_DP * density
        val gap = KeyboardGeometry.POPUP_GAP_DP * density
        val keyTop = 10f
        val popup = KeyboardGeometry.popupRect(
            keyLeft = 80f, keyTop = keyTop, keyWidth = 80f,
            viewWidth = 400f, viewHeight = 300f, density = density,
            popupHeight = 50f, minTop = 0f,
        )
        assertEquals(0f, popup.top, 0.01f)
        assertTrue(popup.height > 0f)
        assertTrue(popup.height < 50f)
        assertTrue(popup.bottom <= keyTop - gap + 0.01f)
        assertEquals(keyTop - gap, popup.bottom, 0.01f)
        assertTrue(popup.left >= margin - 0.01f)
        assertTrue(popup.right <= 400f - margin + 0.01f)

        // No room at all between minTop and keyTop - gap: height is non-positive so caller skips it.
        val none = KeyboardGeometry.popupRect(
            keyLeft = 80f, keyTop = 2f, keyWidth = 80f,
            viewWidth = 400f, viewHeight = 300f, density = density,
            popupHeight = 50f, minTop = 0f,
        )
        assertTrue(none.height <= 0f)
    }

    @Test
    fun reserveTopBandFallbackKeepsPopupsInsideKeyboardView() {
        val rowCount = Ansi65Layout.rows.size
        val density = 2.625f
        val heightDp = 300
        val h = heightDp * density
        val viewW = 600f * density
        val margin = KeyboardGeometry.POPUP_MARGIN_DP * density
        val gap = KeyboardGeometry.POPUP_GAP_DP * density
        val grid = KeyboardGeometry.grid(h, density, rowCount, reserveTopBand = true)
        assertEquals(margin + gap + grid.popupHeight, grid.topInset, 0.01f)
        assertEquals(h, grid.topInset + grid.rowHeight * rowCount, 0.05f)
        val keyW = 0.04f * viewW
        for (rowIdx in 0 until rowCount) {
            val keyTop = grid.topInset + rowIdx * grid.rowHeight
            val popup = KeyboardGeometry.popupRect(
                keyLeft = 10f * density, keyTop = keyTop, keyWidth = keyW,
                viewWidth = viewW, viewHeight = h, density = density,
                popupHeight = grid.popupHeight,
            )
            assertTrue("row $rowIdx width", popup.width > 0f)
            assertTrue("row $rowIdx height", popup.height > 0f)
            assertTrue("row $rowIdx above key", popup.bottom <= keyTop - gap + 0.01f)
            assertTrue("row $rowIdx top inside view", popup.top >= margin - 0.01f)
            assertTrue("row $rowIdx bottom inside view", popup.bottom <= h - margin + 0.01f)
            assertTrue(popup.left >= margin - 0.01f)
            assertTrue(popup.right <= viewW - margin + 0.01f)
            if (rowIdx == 0) {
                assertEquals(margin, popup.top, 0.01f)
                assertEquals(grid.topInset - gap, popup.bottom, 0.01f)
            }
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
