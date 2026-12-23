package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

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

    @Test
    fun popupRectClampsHorizontallyToMaskSafeBoundsAndKeepsDefaults() {
        val density = 2.625f
        val margin = KeyboardGeometry.POPUP_MARGIN_DP * density
        val viewW = 500f
        val viewH = 400f
        val keyW = 60f
        val gap = KeyboardGeometry.POPUP_GAP_DP * density

        // Default clamp equals explicit margin bounds exactly.
        val dKeyLeft = 20f
        val dKeyTop = 200f
        val default = KeyboardGeometry.popupRect(
            keyLeft = dKeyLeft, keyTop = dKeyTop, keyWidth = keyW,
            viewWidth = viewW, viewHeight = viewH, density = density, popupHeight = 80f,
        )
        val explicitDefault = KeyboardGeometry.popupRect(
            keyLeft = dKeyLeft, keyTop = dKeyTop, keyWidth = keyW,
            viewWidth = viewW, viewHeight = viewH, density = density, popupHeight = 80f,
            minLeft = margin, maxRight = viewW - margin,
        )
        assertEquals(default.left, explicitDefault.left, 0.001f)
        assertEquals(default.right, explicitDefault.right, 0.001f)
        assertEquals(default.top, explicitDefault.top, 0.001f)
        assertEquals(default.bottom, explicitDefault.bottom, 0.001f)
        assertTrue(default.left >= margin - 0.01f)
        assertTrue(default.right <= viewW - margin + 0.01f)
        assertTrue(default.width >= KeyboardGeometry.POPUP_MIN_WIDTH_DP * density - 0.01f)

        // Left clamp: key near x=0 would sit under a mask/root inset of 104px in stage coords.
        val leftClamped = KeyboardGeometry.popupRect(
            keyLeft = 0f, keyTop = 200f, keyWidth = 100f,
            viewWidth = 400f, viewHeight = viewH, density = density, popupHeight = 80f,
            minLeft = 40f, maxRight = 380f,
        )
        assertEquals(40f, leftClamped.left, 0.01f)
        assertEquals(40f + 100f * KeyboardGeometry.POPUP_WIDTH_SCALE, leftClamped.right, 0.01f)
        assertTrue(leftClamped.right <= 380f)

        // Right clamp: key near right edge is pulled left to maxRight.
        val rightClamped = KeyboardGeometry.popupRect(
            keyLeft = 400f, keyTop = 200f, keyWidth = keyW,
            viewWidth = viewW, viewHeight = viewH, density = density, popupHeight = 80f,
            minLeft = 40f, maxRight = 460f,
        )
        assertEquals(460f, rightClamped.right, 0.01f)
        assertTrue(rightClamped.left >= 40f - 0.01f)
        assertTrue(rightClamped.width >= KeyboardGeometry.POPUP_MIN_WIDTH_DP * density - 0.01f)

        // Vertical clamp (top) still works together with mask minTop.
        val topClamped = KeyboardGeometry.popupRect(
            keyLeft = 100f, keyTop = 40f, keyWidth = keyW,
            viewWidth = viewW, viewHeight = viewH, density = density, popupHeight = 80f,
            minTop = 12f, minLeft = 0f, maxRight = viewW,
        )
        assertEquals(12f, topClamped.top, 0.01f)
        assertTrue(topClamped.bottom <= 40f - gap + 0.01f)

        // Degenerate horizontal safe bounds do not crash and produce zero-width popup (skipped).
        val degenerate = KeyboardGeometry.popupRect(
            keyLeft = 100f, keyTop = 200f, keyWidth = keyW,
            viewWidth = viewW, viewHeight = viewH, density = density, popupHeight = 80f,
            minLeft = 300f, maxRight = 200f,
        )
        assertEquals(0f, degenerate.width, 0.01f)
    }

    @Test
    fun fullWidthKeyboardRowsStayAlignedBehindThePunchHole() {
        val density = 2.625f
        val sw = 2608f
        val sh = 1200f
        val cornerR = DisplayMask.REF_CORNER
        val holeGap = 8f * density
        val cornerMargin = 3f * density
        val topBarH = 48f * density + 8f * density
        val sideMargin = 8f * density
        fun pointCornerClearance(x: Float, y: Float): Float = when {
            x < cornerR && y < cornerR -> cornerR - kotlin.math.hypot(x - cornerR, y - cornerR)
            x > sw - cornerR && y < cornerR -> cornerR - kotlin.math.hypot(x - (sw - cornerR), y - cornerR)
            x < cornerR && y > sh - cornerR -> cornerR - kotlin.math.hypot(x - cornerR, y - (sh - cornerR))
            x > sw - cornerR && y > sh - cornerR -> cornerR - kotlin.math.hypot(x - (sw - cornerR), y - (sh - cornerR))
            else -> minOf(x, y, sw - x, sh - y)
        }
        fun rectOverlaps(a: Rect2, b: Rect2): Boolean = a.l < b.r && a.r > b.l && a.t < b.b && a.b > b.t

        for (turns in listOf(1, 3)) {
            val mask = DisplayMask.reference(1200f, 2608f, turns)
            val rootF = mask.contentEdgeInsets(cornerMargin, holeGap)
            val left = rootF.left.roundToInt().toFloat()
            val top = rootF.top.roundToInt().toFloat()
            val right = rootF.right.roundToInt().toFloat()
            val bottom = rootF.bottom.roundToInt().toFloat()
            assertEquals("t$turns root corner-only left", 48f, left, 0.01f)
            assertEquals("t$turns root corner-only right", 48f, right, 0.01f)
            assertEquals("t$turns root corner-only top", 48f, top, 0.01f)
            assertEquals("t$turns root corner-only bottom", 48f, bottom, 0.01f)

            val hole = mask.holes[0].rect
            val bodyW = sw - left - right
            val deckW = (bodyW - sideMargin) * 2.35f / 3.35f
            val deckLeft = left
            val deckRight = deckLeft + deckW
            val kbTop = top + topBarH
            val kbH = sh - top - topBarH - bottom
            assertTrue("t$turns keyboard positive", deckW > 0f && kbH > 0f)
            // Deck outer rectangle corners and top bar inside the rounded display corners.
            for ((x, y) in listOf(
                left to top, (sw - right) to top, left to (sh - bottom), (sw - right) to (sh - bottom),
                deckLeft to kbTop, deckRight to kbTop, deckLeft to (kbTop + kbH), deckRight to (kbTop + kbH),
            )) {
                assertTrue("t$turns point ($x,$y) inside arc: ${pointCornerClearance(x, y)}",
                    pointCornerClearance(x, y) >= 5f)
            }

            val grid = KeyboardGeometry.grid(kbH, density, Ansi65Layout.rows.size)
            assertEquals("t$turns rows fill deck height", kbH, grid.rowHeight * Ansi65Layout.rows.size, 0.1f)
            val rowH = grid.rowHeight
            var holeOverlappedKeys = 0
            for (r in Ansi65Layout.rows.indices) {
                val rowTop = r * rowH
                val rowBottom = rowTop + rowH
                val spans = Ansi65Layout.unitSpans(r)
                val u = deckW / 16f
                // Every row spans the full deck width: no gap or indentation under the punch-hole.
                assertEquals("t$turns row$r first key left", 0f, spans.first().first * u, 0.01f)
                assertEquals("t$turns row$r last key right", deckW, spans.last().second * u, 0.01f)
                for ((i, spec) in Ansi65Layout.rows[r].withIndex()) {
                    val (startU, endU) = spans[i]
                    val kl = deckLeft + startU * u
                    val kr = deckLeft + endU * u
                    val label = "t$turns row$r ${spec.label}"
                    assertTrue("$label in deck bounds", kl >= deckLeft - 0.1f && kr <= deckRight + 0.1f)
                    val keyRect = Rect2(kl, kbTop + rowTop, kr, kbTop + rowBottom)
                    if (rectOverlaps(keyRect, hole)) {
                        holeOverlappedKeys++
                        // Only graphics are overlapped by the physical punch-hole: the key label
                        // stays clear and the touch hit box remains full-width.
                        val cx = (keyRect.l + keyRect.r) * 0.5f
                        val cy = (keyRect.t + keyRect.b) * 0.5f
                        val hcx = (hole.l + hole.r) * 0.5f
                        val hcy = (hole.t + hole.b) * 0.5f
                        assertTrue("$label label centre clear of hole",
                            kotlin.math.hypot(cx - hcx, cy - hcy) >= 28f + 40f)
                    }
                    for ((x, y) in listOf(
                        kl to (kbTop + rowTop), kr to (kbTop + rowTop),
                        kl to (kbTop + rowBottom), kr to (kbTop + rowBottom),
                    )) {
                        assertTrue("$label corner ($x,$y) inside arc: ${pointCornerClearance(x, y)}",
                            pointCornerClearance(x, y) >= 5f)
                    }
                }
            }
            if (turns == 1) {
                assertTrue("t1 punch-hole overlaps Caps/Tab corner graphics only", holeOverlappedKeys in 1..2)
                assertTrue("t1 deck left passes behind hole (no gap)", deckLeft < hole.r)
            } else {
                assertEquals("t3 hole over PAD side; no keyboard key overlaps", 0, holeOverlappedKeys)
                assertTrue("t3 deck right clears hole by a wide margin", hole.l - deckRight >= holeGap)
            }

            // Caps row starts at the deck left edge (no notch gap); its popup still stays within
            // the safe stage bounds and above the key (hence clear of the hole).
            val capsRow = 2
            val capsSpans = Ansi65Layout.unitSpans(capsRow)
            val capsU = deckW / 16f
            val capsKeyLeft = deckLeft + capsSpans[0].first * capsU
            val capsKeyRight = deckLeft + capsSpans[0].second * capsU
            assertEquals("t$turns Caps first key starts at deck left (no gap)", deckLeft, capsKeyLeft, 0.01f)
            val capsTop = capsRow * rowH
            val capsWidth = capsKeyRight - capsKeyLeft
            val minTop = top + 2f * density - kbTop
            val minLeft = left - deckLeft
            val maxRight = (sw - right) - deckLeft
            val popup = KeyboardGeometry.popupRect(
                keyLeft = capsKeyLeft - deckLeft,
                keyTop = capsTop,
                keyWidth = capsWidth,
                viewWidth = deckW,
                viewHeight = kbH,
                density = density,
                popupHeight = grid.popupHeight,
                minTop = minTop,
                minLeft = minLeft,
                maxRight = maxRight,
            )
            assertTrue("t$turns Caps popup positive", popup.width > 0f && popup.height > 0f)
            val popupStage = Rect2(deckLeft + popup.left, kbTop + popup.top, deckLeft + popup.right, kbTop + popup.bottom)
            assertTrue("t$turns Caps popup inside safe bounds",
                popupStage.l >= left - 0.01f && popupStage.r <= sw - right + 0.01f &&
                    popupStage.t >= top + 2f * density - 0.01f)
            assertFalse("t$turns Caps popup above key avoids hole", rectOverlaps(popupStage, hole))
        }
    }
}
