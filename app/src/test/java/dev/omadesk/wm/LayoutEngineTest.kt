package dev.omadesk.wm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutEngineTest {
    private val area = Box(0, 0, 1920, 1080)
    private val ultrawide = Box(0, 0, 5120, 1440)

    private fun assertInside(boxes: List<Box>, a: Box) {
        for (b in boxes) {
            assertTrue("$b inside $a", b.left >= a.left && b.top >= a.top && b.right <= a.right && b.bottom <= a.bottom)
            assertTrue("$b has no negative size", b.width >= 0 && b.height >= 0)
        }
    }

    private fun assertNoOverlap(boxes: List<Box>) {
        for (i in boxes.indices) for (j in i + 1 until boxes.size) {
            val a = boxes[i]
            val b = boxes[j]
            val overlapW = minOf(a.right, b.right) - maxOf(a.left, b.left)
            val overlapH = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
            assertTrue("$a and $b overlap", overlapW <= 0 || overlapH <= 0)
        }
    }

    /** Inside the area, no inverted rect, no two windows on top of each other. */
    private fun assertTiles(boxes: List<Box>, a: Box) {
        assertInside(boxes, a)
        assertNoOverlap(boxes)
    }

    private fun assertCovers(boxes: List<Box>, a: Box) {
        assertEquals(a.width.toLong() * a.height, boxes.sumOf { it.width.toLong() * it.height })
    }

    private fun shifted(b: Box, dx: Int, dy: Int) = Box(b.left + dx, b.top + dy, b.right + dx, b.bottom + dy)

    // ---- nothing to lay out ----------------------------------------------------------------------

    @Test fun nothingForNoWindows() {
        for (kind in LayoutKind.entries) {
            assertEquals("$kind", emptyList<Box>(), LayoutEngine.layout(kind, area, 0))
            assertEquals("$kind", emptyList<Box>(), LayoutEngine.layout(kind, area, -3))
        }
    }

    @Test fun nothingForAnAreaWithoutSize() {
        assertEquals(emptyList<Box>(), LayoutEngine.layout(LayoutKind.MasterStack, Box(0, 0, 0, 1080), 3))
        assertEquals(emptyList<Box>(), LayoutEngine.layout(LayoutKind.Grid, Box(0, 0, 1920, 0), 3))
        assertEquals(emptyList<Box>(), LayoutEngine.layout(LayoutKind.Dwindle, Box(0, 0, -5, 1080), 3))
    }

    @Test fun tinyAreaGivesNothingInsteadOfNegativeSizes() {
        assertEquals(emptyList<Box>(), LayoutEngine.layout(LayoutKind.MasterStack, Box(0, 0, 4, 4), 3, gap = 6))
    }

    @Test fun floatingHasNoLayout() {
        assertEquals(emptyList<Box>(), LayoutEngine.layout(LayoutKind.Floating, area, 3))
    }

    // ---- one window, and smart gaps ---------------------------------------------------------------

    @Test fun oneWindowFillsTheUsableAreaInEveryLayout() {
        val expected = listOf(Box(8, 8, 1912, 1072))
        for (kind in listOf(LayoutKind.MasterStack, LayoutKind.Grid, LayoutKind.Monocle, LayoutKind.Dwindle)) {
            assertEquals("$kind", expected, LayoutEngine.layout(kind, area, 1, gap = 8))
        }
    }

    @Test fun smartGapsGiveASingleWindowOnlyTheOuterGap() {
        // No inner gap without a neighbour to separate from.
        assertEquals(listOf(Box(10, 10, 1910, 1070)), LayoutEngine.layout(LayoutKind.MasterStack, area, 1, gap = 10))
        assertEquals(listOf(Box(0, 0, 1920, 1080)), LayoutEngine.layout(LayoutKind.MasterStack, area, 1, gap = 0))
        // ... and monocle has no inner gaps at all, however many windows it stacks.
        assertEquals(
            List(4) { Box(10, 10, 1910, 1070) },
            LayoutEngine.layout(LayoutKind.Monocle, area, 4, gap = 5, outerGap = 10),
        )
    }

    @Test fun negativeGapsAreTreatedAsZero() {
        assertEquals(
            LayoutEngine.layout(LayoutKind.MasterStack, area, 3),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 3, gap = -5, outerGap = -10),
        )
    }

    // ---- master-stack ----------------------------------------------------------------------------

    @Test fun twoWindowsAreSideBySide() {
        assertEquals(
            listOf(Box(0, 0, 960, 1080), Box(960, 0, 1920, 1080)),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 2, ratio = 0.5f, gap = 0),
        )
    }

    @Test fun masterStackWithThreeWindowsStacksTheTwoBesideTheMaster() {
        assertEquals(
            listOf(Box(0, 0, 960, 1080), Box(960, 0, 1920, 540), Box(960, 540, 1920, 1080)),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 3, ratio = 0.5f),
        )
    }

    @Test fun masterStackKeepsMastersInAColumn() {
        assertEquals(
            listOf(Box(0, 0, 955, 535), Box(0, 545, 955, 1080), Box(965, 0, 1920, 1080)),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 3, ratio = 0.5f, masterCount = 2, gap = 10, outerGap = 0),
        )
    }

    @Test fun masterStackWithFourWindowsAndTwoMasters() {
        assertEquals(
            listOf(Box(0, 0, 958, 538), Box(0, 542, 958, 1080), Box(962, 0, 1920, 538), Box(962, 542, 1920, 1080)),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 4, ratio = 0.5f, masterCount = 2, gap = 4, outerGap = 0),
        )
    }

    @Test fun masterCountIsClamped() {
        // At least one master...
        assertEquals(
            LayoutEngine.layout(LayoutKind.MasterStack, area, 3, masterCount = 1),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 3, masterCount = 0),
        )
        // ... and never more than the windows: everyone is a master, stacked vertically (1070 / 3 = 356).
        assertEquals(
            listOf(Box(0, 0, 1920, 356), Box(0, 361, 1920, 717), Box(0, 722, 1920, 1078)),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 3, masterCount = 99, gap = 5, outerGap = 0),
        )
    }

    @Test fun ratioMovesTheSplit() {
        assertEquals(Box(0, 0, 576, 1080), LayoutEngine.layout(LayoutKind.MasterStack, area, 2, ratio = 0.3f)[0])
        assertEquals(Box(0, 0, 1344, 1080), LayoutEngine.layout(LayoutKind.MasterStack, area, 2, ratio = 0.7f)[0])
    }

    @Test fun ratioIsClampedForExtremes() {
        assertEquals(Box(0, 0, 384, 1080), LayoutEngine.layout(LayoutKind.MasterStack, area, 2, ratio = -3f)[0])
        assertEquals(Box(0, 0, 384, 1080), LayoutEngine.layout(LayoutKind.MasterStack, area, 2, ratio = 0f)[0])
        assertEquals(Box(0, 0, 1536, 1080), LayoutEngine.layout(LayoutKind.MasterStack, area, 2, ratio = 9f)[0])
        assertEquals(Box(0, 0, 1536, 1080), LayoutEngine.layout(LayoutKind.MasterStack, area, 2, ratio = 1f)[0])
    }

    @Test fun masterStackHandlesEveryCount() {
        for (n in 1..8) {
            val boxes = LayoutEngine.layout(LayoutKind.MasterStack, area, n, ratio = 0.6f, masterCount = 1, gap = 5, outerGap = 10)
            assertEquals("n=$n", n, boxes.size)
            assertTiles(boxes, area)
            boxes.forEach { assertTrue("n=$n $it uses the gaps", it.left >= 10 && it.top >= 10 && it.right <= 1910 && it.bottom <= 1070) }
            // One master column on the left, every other window stacked to its right.
            boxes.drop(1).forEach { assertEquals("n=$n", boxes[0].right + 5, it.left) }
        }
    }

    // ---- dwindle ---------------------------------------------------------------------------------

    @Test fun dwindleHalvesTheLargestCell() {
        // 1920x1080: split vertically, then the new right half horizontally, then that new
        // bottom-right cell vertically again - the dwindle spiral.
        assertEquals(
            listOf(Box(0, 0, 960, 1080), Box(960, 0, 1920, 540), Box(960, 540, 1440, 1080), Box(1440, 540, 1920, 1080)),
            LayoutEngine.layout(LayoutKind.Dwindle, area, 4, gap = 0),
        )
    }

    @Test fun dwindleWithGaps() {
        // 1920 - 5 = 1915, halved: 957 / 958; then 1080 - 5 = 1075, halved: 537 / 538.
        assertEquals(
            listOf(Box(0, 0, 957, 1080), Box(962, 0, 1920, 537), Box(962, 542, 1920, 1080)),
            LayoutEngine.layout(LayoutKind.Dwindle, area, 3, gap = 5, outerGap = 0),
        )
    }

    @Test fun dwindleWithGapsStaysInside() {
        val boxes = LayoutEngine.layout(LayoutKind.Dwindle, area, 6, gap = 5, outerGap = 10)
        assertEquals(6, boxes.size)
        assertTiles(boxes, area)
        boxes.forEach { assertTrue(it.left >= 10 && it.top >= 10 && it.right <= 1910 && it.bottom <= 1070) }
    }

    @Test fun dwindleHandlesEveryCount() {
        for (n in 1..12) {
            val boxes = LayoutEngine.layout(LayoutKind.Dwindle, area, n, gap = 5, outerGap = 10)
            assertEquals("n=$n", n, boxes.size)
            assertTiles(boxes, area)
        }
    }

    @Test fun dwindleWithoutGapsCoversTheArea() {
        for (n in 1..8) {
            val boxes = LayoutEngine.layout(LayoutKind.Dwindle, area, n)
            assertTiles(boxes, area)
            assertCovers(boxes, area)
        }
    }

    // ---- grid ------------------------------------------------------------------------------------

    @Test fun gridOfFourIsTwoByTwo() {
        assertEquals(
            listOf(Box(0, 0, 960, 540), Box(960, 0, 1920, 540), Box(0, 540, 960, 1080), Box(960, 540, 1920, 1080)),
            LayoutEngine.layout(LayoutKind.Grid, area, 4),
        )
    }

    @Test fun gridOfFiveIsThreeByTwoWithTheLastCellEmpty() {
        assertEquals(
            listOf(
                Box(0, 0, 640, 540), Box(640, 0, 1280, 540), Box(1280, 0, 1920, 540),
                Box(0, 540, 640, 1080), Box(640, 540, 1280, 1080),
            ),
            LayoutEngine.layout(LayoutKind.Grid, area, 5),
        )
    }

    @Test fun gridWithGaps() {
        // 3x3: (1920 - 8) / 3 = 637 wide, (1080 - 8) / 3 = 357 high.
        assertEquals(
            listOf(
                Box(0, 0, 637, 357), Box(641, 0, 1278, 357), Box(1282, 0, 1919, 357),
                Box(0, 361, 637, 718), Box(641, 361, 1278, 718), Box(1282, 361, 1919, 718),
                Box(0, 722, 637, 1079), Box(641, 722, 1278, 1079), Box(1282, 722, 1919, 1079),
            ),
            LayoutEngine.layout(LayoutKind.Grid, area, 9, gap = 4, outerGap = 0),
        )
    }

    @Test fun gridHandlesEveryCount() {
        for (n in 1..10) {
            val boxes = LayoutEngine.layout(LayoutKind.Grid, area, n, gap = 4)
            assertEquals("n=$n", n, boxes.size)
            assertTiles(boxes, area)
        }
    }

    // ---- monocle ---------------------------------------------------------------------------------

    @Test fun monocleGivesEveryoneTheWholeArea() {
        assertEquals(List(3) { area }, LayoutEngine.layout(LayoutKind.Monocle, area, 3))
    }

    // ---- gaps ------------------------------------------------------------------------------------

    @Test fun gapsSeparateEverything() {
        val boxes = LayoutEngine.layout(LayoutKind.MasterStack, area, 3, gap = 10)
        assertTiles(boxes, area)
        boxes.forEach { assertTrue(it.left >= 10 && it.top >= 10 && it.right <= 1910 && it.bottom <= 1070) }
    }

    @Test fun outerGapIsIndependentOfInnerGap() {
        // 1900 usable: 945 master, 10 gap, 945 stack.
        assertEquals(
            listOf(Box(10, 10, 955, 1070), Box(965, 10, 1910, 1070)),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 2, gap = 10),
        )
        assertEquals(
            listOf(Box(20, 20, 960, 1060), Box(960, 20, 1900, 1060)),
            LayoutEngine.layout(LayoutKind.MasterStack, area, 2, gap = 0, outerGap = 20),
        )
    }

    @Test fun theLayoutOnlyDependsOnTheAreaSize() {
        val offset = Box(100, 50, 2020, 1130)
        for (kind in listOf(LayoutKind.MasterStack, LayoutKind.Grid, LayoutKind.Monocle, LayoutKind.Dwindle)) {
            val atOrigin = LayoutEngine.layout(kind, area, 5, gap = 6)
            val moved = LayoutEngine.layout(kind, offset, 5, gap = 6)
            assertEquals("$kind", atOrigin.map { shifted(it, 100, 50) }, moved)
        }
    }

    // ---- an ultrawide monitor (5120x1440) ---------------------------------------------------------

    @Test fun ultrawideTwoWindowsSplitInHalf() {
        assertEquals(
            listOf(Box(0, 0, 2560, 1440), Box(2560, 0, 5120, 1440)),
            LayoutEngine.layout(LayoutKind.MasterStack, ultrawide, 2),
        )
    }

    @Test fun ultrawideMasterStack() {
        // (5120 - 10) / 2 = 2555 wide; (1440 - 20) / 3 = 473 high.
        assertEquals(
            listOf(
                Box(0, 0, 2555, 1440),
                Box(2565, 0, 5120, 473), Box(2565, 483, 5120, 956), Box(2565, 966, 5120, 1439),
            ),
            LayoutEngine.layout(LayoutKind.MasterStack, ultrawide, 4, ratio = 0.5f, gap = 10, outerGap = 0),
        )
    }

    @Test fun ultrawideDwindle() {
        assertEquals(
            listOf(Box(0, 0, 2560, 1440), Box(2560, 0, 3840, 1440), Box(3840, 0, 5120, 720), Box(3840, 720, 5120, 1440)),
            LayoutEngine.layout(LayoutKind.Dwindle, ultrawide, 4),
        )
    }

    @Test fun ultrawideGrid() {
        // 3x2: (5120 - 20) / 3 = 1700 wide, (1440 - 10) / 2 = 715 high.
        assertEquals(
            listOf(
                Box(0, 0, 1700, 715), Box(1710, 0, 3410, 715), Box(3420, 0, 5120, 715),
                Box(0, 725, 1700, 1440), Box(1710, 725, 3410, 1440), Box(3420, 725, 5120, 1440),
            ),
            LayoutEngine.layout(LayoutKind.Grid, ultrawide, 6, gap = 10, outerGap = 0),
        )
    }

    // ---- more windows than the area can hold ------------------------------------------------------

    @Test fun moreWindowsThanPixelsStillReturnsRects() {
        val boxes = LayoutEngine.layout(LayoutKind.MasterStack, Box(0, 0, 120, 80), 12, gap = 2)
        assertEquals(12, boxes.size)
        assertTiles(boxes, Box(0, 0, 120, 80))
    }

    @Test fun dwindleOverflowStaysInsideWithoutInverting() {
        // 40 windows halve the newest cell down to a few pixels: the gaps no longer fit.
        val boxes = LayoutEngine.layout(LayoutKind.Dwindle, area, 40, gap = 5, outerGap = 10)
        assertEquals(40, boxes.size)
        assertTiles(boxes, area)
    }

    @Test fun masterStackOverflowStaysInsideWithoutInverting() {
        val boxes = LayoutEngine.layout(LayoutKind.MasterStack, area, 300, gap = 5)
        assertEquals(300, boxes.size)
        assertTiles(boxes, area)
    }

    @Test fun gridOverflowStaysInsideWithoutInverting() {
        // Four columns of five-pixel gaps do not fit in ten pixels.
        val boxes = LayoutEngine.layout(LayoutKind.Grid, Box(0, 0, 10, 10), 16, gap = 5, outerGap = 0)
        assertEquals(16, boxes.size)
        assertTiles(boxes, Box(0, 0, 10, 10))
    }

    @Test fun aTinyAreaNeverThrows() {
        val tiny = Box(0, 0, 11, 11)
        for (kind in LayoutKind.entries) {
            val boxes = LayoutEngine.layout(kind, tiny, 16, gap = 10, outerGap = 0)
            assertInside(boxes, tiny)
        }
    }

    // ---- letterboxing a window that wants more than its tile --------------------------------------

    @Test fun letterboxCentresTheMinimum() {
        assertEquals(Box(100, 100, 300, 200), LayoutEngine.letterbox(Box(0, 0, 400, 300), 200, 100))
    }

    @Test fun letterboxClipsEachOversizedDimensionToTheTile() {
        // Wider than the tile, shorter: full width, centred vertically.
        assertEquals(Box(0, 100, 400, 200), LayoutEngine.letterbox(Box(0, 0, 400, 300), 800, 100))
        // Taller than the tile, narrower: centred horizontally, full height.
        assertEquals(Box(100, 0, 300, 300), LayoutEngine.letterbox(Box(0, 0, 400, 300), 200, 900))
    }

    @Test fun letterboxOfSomethingThatCannotFitIsTheTile() {
        val tile = Box(10, 20, 410, 320)
        assertEquals(tile, LayoutEngine.letterbox(tile, 800, 900))
    }

    @Test fun letterboxWithoutAMinimumIsEmpty() {
        assertEquals(Box(200, 150, 200, 150), LayoutEngine.letterbox(Box(0, 0, 400, 300), 0, 0))
    }

    @Test fun letterboxStaysInsideTheTile() {
        val tile = Box(10, 20, 410, 320)
        for ((mw, mh) in listOf(0 to 0, 50 to 50, 400 to 300, 401 to 301, 900 to 900)) {
            val b = LayoutEngine.letterbox(tile, mw, mh)
            assertTrue("$mw x $mh: $b inside $tile", b.left >= tile.left && b.top >= tile.top && b.right <= tile.right && b.bottom <= tile.bottom)
        }
    }

    // ---- per-window maxWidth redistribution -------------------------------------------------------

    @Test fun singleNarrowWindowIsCentred() {
        for (kind in listOf(LayoutKind.Dwindle, LayoutKind.MasterStack, LayoutKind.Grid, LayoutKind.Monocle)) {
            assertEquals(
                "$kind",
                listOf(Box(660, 0, 1260, 1080)),
                LayoutEngine.layout(kind, area, 1, maxWidths = listOf(600)),
            )
        }
    }

    @Test fun siblingFillsLeftoverWidthWhenFirstWindowIsNarrow() {
        for (kind in listOf(LayoutKind.Dwindle, LayoutKind.MasterStack, LayoutKind.Grid)) {
            assertEquals(
                "$kind",
                listOf(Box(6, 6, 606, 1074), Box(611, 6, 1914, 1074)),
                LayoutEngine.layout(kind, area, 2, gap = 5, outerGap = 6, maxWidths = listOf(600, 0)),
            )
        }
    }

    @Test fun siblingFillsLeftoverWidthWhenSecondWindowIsNarrow() {
        for (kind in listOf(LayoutKind.Dwindle, LayoutKind.MasterStack, LayoutKind.Grid)) {
            assertEquals(
                "$kind",
                listOf(Box(6, 6, 1309, 1074), Box(1314, 6, 1914, 1074)),
                LayoutEngine.layout(kind, area, 2, gap = 5, outerGap = 6, maxWidths = listOf(0, 600)),
            )
        }
    }

    @Test fun twoNarrowWindowsPackSideBySideCentred() {
        for (kind in listOf(LayoutKind.Dwindle, LayoutKind.MasterStack, LayoutKind.Grid)) {
            val boxes = LayoutEngine.layout(kind, area, 2, gap = 10, outerGap = 0, maxWidths = listOf(600, 600))
            assertEquals("$kind", listOf(Box(355, 0, 955, 1080), Box(965, 0, 1565, 1080)), boxes)
        }
    }

    @Test fun threeDwindleWindowsGiveLeftoverWidthToStack() {
        val boxes = LayoutEngine.layout(LayoutKind.Dwindle, area, 3, gap = 10, outerGap = 0, maxWidths = listOf(600, 0, 0))
        // Window 0 is 600px wide, so the remaining 1310x1080 splits horizontally along its longer side.
        assertEquals(
            listOf(Box(0, 0, 600, 1080), Box(610, 0, 1260, 1080), Box(1270, 0, 1920, 1080)),
            boxes,
        )
    }

    @Test fun dwindleRespectsRatioAndStaysInBounds() {
        val boxes70 = LayoutEngine.layout(LayoutKind.Dwindle, area, 2, ratio = 0.7f, gap = 10, outerGap = 0)
        // (1920 - 10) * 0.7 = 1337
        assertEquals(listOf(Box(0, 0, 1337, 1080), Box(1347, 0, 1920, 1080)), boxes70)
        assertTiles(boxes70, area)

        val boxes25 = LayoutEngine.layout(LayoutKind.Dwindle, area, 3, ratio = 0.25f, gap = 10, outerGap = 6)
        assertEquals(3, boxes25.size)
        assertTiles(boxes25, area)
        boxes25.forEach { assertTrue(it.left >= 6 && it.top >= 6 && it.right <= 1914 && it.bottom <= 1074) }
    }
}
