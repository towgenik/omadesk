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
    fun rowBoundsForMaskShiftsOnlyRowsCrossingLeftOrRightHoleBand() {
        val density = 2.625f
        val gap = 10f * density // 26.25 px
        val width = 1762f
        // User stage keyboard offset (48,195): hole stage rect (27..83, 572..628) becomes
        // view-local rect (-21..35, 377..433).
        val localLeftHole = Rect2(-21f, 377f, 35f, 433f)
        val crossing = KeyboardGeometry.rowBoundsForMask(382.8f, 574.2f, width, listOf(localLeftHole), gap)
        assertEquals(35f + gap, crossing.first, 0.01f)
        assertEquals(61.25f, crossing.first, 0.01f)
        assertEquals(width, crossing.second, 0.01f)
        // Grazing rows with <25% hole overlap stay full width; rows clear of the hole keep full width.
        val nearAbove = KeyboardGeometry.rowBoundsForMask(200f, 360f, width, listOf(localLeftHole), gap)
        assertEquals(0f to width, nearAbove)
        val grazing = KeyboardGeometry.rowBoundsForMask(191.4f, 382.8f, width, listOf(localLeftHole), gap)
        assertEquals(0f to width, grazing)
        val above = KeyboardGeometry.rowBoundsForMask(0f, 191.4f, width, listOf(localLeftHole), gap)
        assertEquals(0f to width, above)
        val below = KeyboardGeometry.rowBoundsForMask(574.2f, 765.6f, width, listOf(localLeftHole), gap)
        assertEquals(0f to width, below)
        // Full 957px-tall deck at stage offset 195: only the Caps row containing the hole
        // (row2 382.8..574.2) shifts; rows 0, 1, 3 and 4 stay full width.
        val rowH = 957f / 5f
        val bounds = (0 until 5).map { r ->
            KeyboardGeometry.rowBoundsForMask(r * rowH, (r + 1) * rowH, width, listOf(localLeftHole), gap)
        }
        assertEquals(0f to width, bounds[0])
        assertEquals(0f to width, bounds[1])
        assertEquals(61.25f, bounds[2].first, 0.01f)
        assertEquals(width, bounds[2].second, 0.01f)
        assertEquals(0f to width, bounds[3])
        assertEquals(0f to width, bounds[4])

        // Mirror hole on the right edge pulls the right bound to hole.l - gap.
        val localRightHole = Rect2(width - 35f, 377f, width + 21f, 433f)
        val mirrored = KeyboardGeometry.rowBoundsForMask(382.8f, 574.2f, width, listOf(localRightHole), gap)
        assertEquals(0f, mirrored.first, 0.01f)
        assertEquals(width - 35f - gap, mirrored.second, 0.01f)

        // Wide no-intersection (vertical far from hole) returns full width.
        val far = Rect2(-21f, 900f, 35f, 1000f)
        assertEquals(0f to width, KeyboardGeometry.rowBoundsForMask(0f, 191.4f, width, listOf(far), gap))
        // A hole to the right of the keyboard (turns 3 hole lies over the PAD side, not this deck)
        // does not narrow any row.
        val offDeckRight = Rect2(width + 697f, 377f, width + 753f, 433f)
        assertEquals(0f to width, KeyboardGeometry.rowBoundsForMask(382.8f, 574.2f, width, listOf(offDeckRight), gap))

        // Degenerate/non-finite holes are ignored.
        val badHoles = listOf(
            Rect2(Float.NaN, 0f, 10f, 10f),
            Rect2(0f, 377f, 0f, 433f),
            Rect2(-21f, 433f, 35f, 433f),
        )
        assertEquals(0f to width, KeyboardGeometry.rowBoundsForMask(300f, 500f, width, badHoles, gap))

        // Narrowing guard: a hole spanning most of the row falls back to full width.
        val hugeLeft = Rect2(0f, 377f, width * 0.7f, 433f)
        assertEquals(0f to width, KeyboardGeometry.rowBoundsForMask(382.8f, 574.2f, width, listOf(hugeLeft), gap))
        val hugeRight = Rect2(width * 0.3f, 377f, width, 433f)
        assertEquals(0f to width, KeyboardGeometry.rowBoundsForMask(382.8f, 574.2f, width, listOf(hugeRight), gap))

        // Non-finite gap treated as zero; non-finite row/width safe (hole center is in row 382.8..574.2).
        assertEquals(35f to width, KeyboardGeometry.rowBoundsForMask(382.8f, 574.2f, width, listOf(localLeftHole), Float.NaN))
        assertEquals(0f to width, KeyboardGeometry.rowBoundsForMask(Float.NaN, 574.2f, width, listOf(localLeftHole), gap))
        assertEquals(0f to 0f, KeyboardGeometry.rowBoundsForMask(0f, 10f, 0f, listOf(localLeftHole), gap))
    }

    @Test
    fun maskRootInsetsKeepKeyboardDeckAndTopBarClearOfHoleAndCorners() {
        val density = 2.625f
        val sw = 2608f
        val sh = 1200f
        val cornerR = DisplayMask.REF_CORNER
        val holeGap = 8f * density
        val cornerMargin = 3f * density
        val rowMaskGap = 10f * density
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
            // Corner clearance only (~48 px) on both sides: no global 104 px hole-side gutter.
            assertEquals("t$turns root left corner", 48f, left, 0.01f)
            assertEquals("t$turns root right corner", 48f, right, 0.01f)
            assertEquals("t$turns root top corner", 48f, top, 0.01f)
            assertEquals("t$turns root bottom corner", 48f, bottom, 0.01f)

            val hole = mask.holes[0].rect
            val bodyW = sw - left - right
            val deckW = (bodyW - sideMargin) * 2.35f / 3.35f
            val deckLeft = left
            val deckRight = deckLeft + deckW
            val kbTop = top + topBarH
            val kbH = sh - top - topBarH - bottom
            assertTrue("t$turns keyboard positive", deckW > 0f && kbH > 0f)
            // Top bar / body corners sit inside the rounded display corners with margin.
            for ((x, y) in listOf(
                left to top, (sw - right) to top, left to (sh - bottom), (sw - right) to (sh - bottom),
            )) {
                assertTrue("t$turns root corner ($x,$y) inside arc: ${pointCornerClearance(x, y)}",
                    pointCornerClearance(x, y) >= 5f)
            }
            // Deck outer rectangle corners inside the rounded corners.
            for ((x, y) in listOf(deckLeft to kbTop, deckRight to kbTop, deckLeft to (kbTop + kbH), deckRight to (kbTop + kbH))) {
                assertTrue("t$turns keyboard corner ($x,$y) inside arc: ${pointCornerClearance(x, y)}",
                    pointCornerClearance(x, y) >= 5f)
            }

            // Simulate all ANSI-65 key boxes with per-row mask avoidance (only rows crossing the
            // hole's vertical band shift inside the row; keyboard background stays full width).
            val grid = KeyboardGeometry.grid(kbH, density, Ansi65Layout.rows.size)
            assertEquals("t$turns rows fill deck height", kbH, grid.rowHeight * Ansi65Layout.rows.size, 0.1f)
            val rowH = grid.rowHeight
            val localHole = Rect2(hole.l - deckLeft, hole.t - kbTop, hole.r - deckLeft, hole.b - kbTop)
            val expandedHole = Rect2(hole.l - holeGap, hole.t - holeGap, hole.r + holeGap, hole.b + holeGap)
            var shiftedRows = 0
            for (r in Ansi65Layout.rows.indices) {
                val rowTop = r * rowH
                val rowBottom = rowTop + rowH
                val (rowLeft, rowRight) = KeyboardGeometry.rowBoundsForMask(
                    rowTop, rowBottom, deckW, listOf(localHole), rowMaskGap,
                )
                if (rowLeft != 0f || rowRight != deckW) shiftedRows++
                assertTrue("t$turns row$r bounds", rowLeft >= 0f && rowRight <= deckW && rowRight > rowLeft)
                val rowSpan = rowRight - rowLeft
                val u = rowSpan / 16f
                val spans = Ansi65Layout.unitSpans(r)
                for ((i, spec) in Ansi65Layout.rows[r].withIndex()) {
                    val (startU, endU) = spans[i]
                    val kl = deckLeft + rowLeft + startU * u
                    val kr = deckLeft + rowLeft + endU * u
                    val label = "t$turns row$r ${spec.label}"
                    assertTrue("$label in deck bounds", kl >= deckLeft - 0.1f && kr <= deckRight + 0.1f)
                    val keyRect = Rect2(kl, kbTop + rowTop, kr, kbTop + rowBottom)
                    // No key intersects the punch-hole bounding box expanded by the 8 dp root gap,
                    // except a grazing corner (< 8% of the hole area) where shifting the whole
                    // row would add a larger blank strip than the physical cutout itself.
                    if (rectOverlaps(keyRect, expandedHole)) {
                        val ol = maxOf(keyRect.l, hole.l)
                        val ot = maxOf(keyRect.t, hole.t)
                        val or = minOf(keyRect.r, hole.r)
                        val ob = minOf(keyRect.b, hole.b)
                        val overlapArea = (or - ol).coerceAtLeast(0f) * (ob - ot).coerceAtLeast(0f)
                        val holeArea = hole.w * hole.h
                        assertTrue("$label overlaps expanded hole significantly: $keyRect vs $expandedHole",
                            overlapArea <= holeArea * 0.08f)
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
                assertTrue("t1 rows crossing the left hole band shift", shiftedRows >= 1)
                assertTrue("t1 deck left would overlap hole without local row shift",
                    deckLeft < hole.r + holeGap)
            } else {
                // turns 3: hole is on the right edge over the PAD side; the left keyboard deck
                // clears it without any row shift and every row stays full width.
                assertEquals("t3 no keyboard row shift needed", 0, shiftedRows)
                assertTrue("t3 deck right clears hole by a wide margin",
                    hole.l - deckRight >= holeGap)
            }

            // Caps row (row 2): on the hole side (turns 1) the first key starts at the hole edge
            // + 10dp row gap; turns 3 stays at the corner-inset deck left edge.
            val capsTop = 2 * rowH
            val capsBounds = KeyboardGeometry.rowBoundsForMask(capsTop, capsTop + rowH, deckW, listOf(localHole), rowMaskGap)
            val capsKeyLeft = deckLeft + capsBounds.first
            val capsKeyRight = deckLeft + capsBounds.second
            if (turns == 1) {
                assertTrue("t1 Caps row first key clears hole right by 10dp gap: left=$capsKeyLeft",
                    capsKeyLeft >= hole.r + rowMaskGap - 0.01f)
                assertTrue("t1 Caps row shifted only by the local hole gap, not a 104px strip",
                    capsKeyLeft < hole.r + rowMaskGap + 1f)
            } else {
                assertEquals("t3 Caps row starts at corner-inset deck left", deckLeft, capsKeyLeft, 0.01f)
                assertTrue("t3 Caps row last key clears hole left by a wide margin",
                    capsKeyRight <= hole.l - rowMaskGap + 0.01f)
            }

            // First Caps key popup (stage-level overlay clamp values) clears the actual hole and
            // stays inside the stage safe bounds.
            val capsWidth = (1.75f / 16f) * (capsKeyRight - capsKeyLeft)
            val popupHeight = grid.popupHeight
            val minTop = top + 2f * density - kbTop
            val minLeft = left - deckLeft
            val maxRight = (sw - right) - deckLeft
            val popup = KeyboardGeometry.popupRect(
                keyLeft = capsBounds.first,
                keyTop = capsTop,
                keyWidth = capsWidth,
                viewWidth = deckW,
                viewHeight = kbH,
                density = density,
                popupHeight = popupHeight,
                minTop = minTop,
                minLeft = minLeft,
                maxRight = maxRight,
            )
            assertTrue("t$turns Caps popup positive", popup.width > 0f && popup.height > 0f)
            val popupStage = Rect2(deckLeft + popup.left, kbTop + popup.top, deckLeft + popup.right, kbTop + popup.bottom)
            assertFalse("t$turns Caps popup must not cover the physical hole", rectOverlaps(popupStage, hole))
            assertTrue("t$turns Caps popup inside safe left", popupStage.l >= left - 0.01f)
            assertTrue("t$turns Caps popup inside safe right", popupStage.r <= sw - right + 0.01f)
            assertTrue("t$turns Caps popup inside safe top", popupStage.t >= top + 2f * density - 0.01f)
            if (turns == 1) {
                assertTrue("t1 Caps popup left >= hole right", popupStage.l >= hole.r - 0.01f)
            }
        }
    }
}
