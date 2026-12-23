package dev.omadesk.wallpaper

import java.util.Random

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperCoverageTest {
    private val area = Box(0f, 0f, 100f, 100f)

    @Test fun noWindowsDoNotCover() {
        assertFalse(WallpaperCoverage.covers(area, emptyList()))
    }

    @Test fun emptyOrInvertedAreaIsNeverCovered() {
        val full = listOf(Box(-10f, -10f, 110f, 110f))
        assertFalse(WallpaperCoverage.covers(Box(10f, 10f, 10f, 50f), full))
        assertFalse(WallpaperCoverage.covers(Box(10f, 10f, 50f, 10f), full))
        assertFalse(WallpaperCoverage.covers(Box(50f, 0f, 10f, 100f), full))
        assertFalse(WallpaperCoverage.covers(Box(0f, 0f, 0.0005f, 100f), full))
        assertFalse(WallpaperCoverage.covers(Box(0f, 0f, 0f, 0f), full))
    }

    @Test fun exactWindowCovers() {
        assertTrue(WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 100f, 100f))))
    }

    @Test fun oversizeWindowCovers() {
        assertTrue(WallpaperCoverage.covers(area, listOf(Box(-500f, -200f, 900f, 800f))))
        assertTrue(WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 100f, 500f))))
        assertTrue(WallpaperCoverage.covers(area, listOf(Box(-20f, 0f, 100f, 100f))))
    }

    @Test fun partialWindowDoesNotCover() {
        assertFalse(WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 99f, 100f))))
        assertFalse(WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 100f, 80f))))
        assertFalse(WallpaperCoverage.covers(area, listOf(Box(10f, 10f, 90f, 90f))))
    }

    @Test fun touchingVerticalHalvesCover() {
        assertTrue(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 50f, 100f), Box(50f, 0f, 100f, 100f))),
        )
    }

    @Test fun touchingHorizontalHalvesCover() {
        assertTrue(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 100f, 50f), Box(0f, 50f, 100f, 100f))),
        )
    }

    @Test fun subPixelGapsAreTolerated() {
        // A 0.0005 px seam is smaller than the tolerance and counts as touching.
        assertTrue(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 50f, 100f), Box(50.0005f, 0f, 100f, 100f))),
        )
        assertTrue(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 100f, 50f), Box(0f, 50.0004f, 100f, 100f))),
        )
        // A 0.0004 px short edge on one side is also treated as covered.
        assertTrue(WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 100f, 99.9996f))))
    }

    @Test fun realGapsAreNotCovered() {
        assertFalse(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 49.9f, 100f), Box(50f, 0f, 100f, 100f))),
        )
        assertFalse(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 49.99f, 100f), Box(50f, 0f, 100f, 100f))),
        )
        assertFalse(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 100f, 50f), Box(0f, 50.01f, 100f, 100f))),
        )
    }

    @Test fun overlappingWindowsMergeToCover() {
        assertTrue(
            WallpaperCoverage.covers(
                area,
                listOf(
                    Box(0f, 0f, 40f, 100f),
                    Box(30f, 0f, 70f, 100f),
                    Box(60f, 0f, 100f, 100f),
                ),
            ),
        )
    }

    @Test fun unionOfOverlappingWindowsMustStillCoverEverySlab() {
        assertFalse(
            WallpaperCoverage.covers(
                area,
                listOf(
                    Box(0f, 0f, 60f, 100f),
                    Box(40f, 0f, 90f, 100f),
                    Box(0f, 0f, 100f, 60f),
                ),
            ),
        )
        // Three of four quadrants, with overlap at the edges, still leave the bottom-right corner.
        assertFalse(
            WallpaperCoverage.covers(
                area,
                listOf(
                    Box(0f, 0f, 55f, 55f),
                    Box(45f, 0f, 100f, 50f),
                    Box(0f, 45f, 50f, 100f),
                ),
            ),
        )
    }

    @Test fun windowsExtendingOutsideTheAreaAreClipped() {
        assertTrue(
            WallpaperCoverage.covers(
                area,
                listOf(Box(-100f, -100f, 40f, 200f), Box(40f, 20f, 200f, 80f), Box(40f, -50f, 300f, 20f), Box(40f, 80f, 150f, 500f)),
            ),
        )
        // A gap remains between the clipped edges.
        assertFalse(
            WallpaperCoverage.covers(
                area,
                listOf(Box(-100f, 0f, 40f, 100f), Box(60f, -50f, 200f, 150f)),
            ),
        )
    }

    @Test fun offscreenAndZeroSizeWindowsAreIgnored() {
        assertFalse(
            WallpaperCoverage.covers(area, listOf(Box(200f, 200f, 300f, 300f), Box(-50f, -50f, 0f, 0f))),
        )
        // A zero-width window beside a full-covering window changes nothing.
        assertTrue(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 100f, 100f), Box(10f, 10f, 10f, 90f))),
        )
        // A zero-width window inside the area changes nothing about a real gap.
        assertFalse(
            WallpaperCoverage.covers(area, listOf(Box(0f, 0f, 45f, 100f), Box(45f, 0f, 45f, 100f))),
        )
    }

    @Test fun fourQuadrantsCoverOnlyWhenTheyMeet() {
        val quadrants = listOf(
            Box(0f, 0f, 50f, 50f),
            Box(50f, 0f, 100f, 50f),
            Box(0f, 50f, 50f, 100f),
            Box(50f, 50f, 100f, 100f),
        )
        assertTrue(WallpaperCoverage.covers(area, quadrants))
        assertTrue(WallpaperCoverage.covers(area, quadrants.reversed()))
        val short = quadrants.toMutableList()
        short[3] = Box(50.02f, 50.02f, 100f, 100f)
        assertFalse(WallpaperCoverage.covers(area, short))
        // Tiny overlaps are fine too.
        val overlapping = listOf(
            Box(-5f, -5f, 51f, 51f),
            Box(49f, -5f, 105f, 51f),
            Box(-5f, 49f, 51f, 105f),
            Box(49f, 49f, 105f, 105f),
        )
        assertTrue(WallpaperCoverage.covers(area, overlapping))
    }

    @Test fun mixedVerticalAndHorizontalUnionCovers() {
        val covered = listOf(
            Box(0f, 0f, 30f, 100f),
            Box(30f, 0f, 100f, 40f),
            Box(30f, 40f, 100f, 100f),
        )
        assertTrue(WallpaperCoverage.covers(area, covered))
        assertFalse(WallpaperCoverage.covers(area, covered.dropLast(1)))
    }

    @Test fun negativeCoordinateAreasWorkTheSame() {
        val neg = Box(-100f, -100f, 100f, 100f)
        assertTrue(
            WallpaperCoverage.covers(neg, listOf(Box(-100f, -100f, 0f, 100f), Box(0f, -100f, 100f, 100f))),
        )
        assertFalse(
            WallpaperCoverage.covers(neg, listOf(Box(-100f, -100f, -0.5f, 100f), Box(0f, -100f, 100f, 100f))),
        )
    }

    @Test fun thirdStripsWithRoundingSeamsCover() {
        val third = 100f / 3f
        assertTrue(
            WallpaperCoverage.covers(
                Box(0f, 0f, 100f, 40f),
                listOf(
                    Box(0f, 0f, third, 40f),
                    Box(third, 0f, third * 2f, 40f),
                    Box(third * 2f, 0f, 100f, 40f),
                ),
            ),
        )
    }

    @Test fun nonFiniteBoxesAreIgnored() {
        assertTrue(
            WallpaperCoverage.covers(area, listOf(Box(Float.NaN, 0f, 100f, 100f), Box(0f, 0f, 100f, 100f))),
        )
        assertFalse(WallpaperCoverage.covers(area, listOf(Box(Float.NaN, 0f, 100f, 100f))))
        assertFalse(WallpaperCoverage.covers(area, listOf(Box(0f, Float.NEGATIVE_INFINITY, 100f, 100f))))
        assertFalse(WallpaperCoverage.covers(Box(Float.NaN, 0f, 100f, 100f), listOf(Box(0f, 0f, 100f, 100f))))
    }

    @Test fun coveredAreaWithSubPixelTinyWindowStillCoversWithFullWindow() {
        assertTrue(
            WallpaperCoverage.covers(
                Box(0f, 0f, 100f, 100f),
                listOf(Box(0f, 0f, 0.0005f, 0.0005f), Box(0f, 0f, 100f, 100f)),
            ),
        )
        assertTrue(WallpaperCoverage.covers(Box(-1f, -1f, 1f, 1f), listOf(Box(-1f, -1f, 1f, 1f))))
    }

    /**
     * Property test against brute-force point sampling on integer-aligned geometry. Windows and
     * areas use integer coordinates in an 8..40 px box, so every unit cell is either fully covered
     * or fully uncovered and a 40x40 grid of cell centres visits every cell exactly. The union
     * check therefore agrees with [WallpaperCoverage.covers] (whose epsilon only forgives gaps
     * below a thousandth of a pixel, far smaller than the 1 px minimum integer gap).
     */
    @Test fun randomizedCoversMatchesBruteForceSamplingOnIntegerGrids() {
        val rnd = Random(0x0C0FFEEL)
        val samples = 40
        repeat(300) { case ->
            val aw = 8 + rnd.nextInt(33)
            val ah = 8 + rnd.nextInt(33)
            val ox = rnd.nextInt(41) - 20
            val oy = rnd.nextInt(41) - 20
            val area = Box(ox.toFloat(), oy.toFloat(), (ox + aw).toFloat(), (oy + ah).toFloat())
            val windows: List<Box> = when (case % 5) {
                0 -> {
                    // Full cover: random vertical strips, optionally extending past the area.
                    val cuts = sortedSetOf(ox, ox + aw)
                    repeat(rnd.nextInt(3)) { cuts.add(ox + 1 + rnd.nextInt(aw - 1)) }
                    val xs = cuts.toList()
                    (0 until xs.size - 1).map { i ->
                        val extL = if (rnd.nextBoolean()) rnd.nextInt(5) else 0
                        val extR = if (rnd.nextBoolean()) rnd.nextInt(5) else 0
                        Box((xs[i] - extL).toFloat(), oy.toFloat(), (xs[i + 1] + extR).toFloat(), (oy + ah).toFloat())
                    }
                }
                1 -> {
                    // Tiled grid of cells, with one side of many cells shrunk by 1 px (creates gaps).
                    val cols = 1 + rnd.nextInt(3)
                    val rows = 1 + rnd.nextInt(3)
                    val xCuts = (0..cols).map { ox + it * aw / cols }
                    val yCuts = (0..rows).map { oy + it * ah / rows }
                    val list = ArrayList<Box>()
                    for (r in 0 until rows) {
                        for (c in 0 until cols) {
                            var l = xCuts[c]
                            var rr = xCuts[c + 1]
                            var t = yCuts[r]
                            var b = yCuts[r + 1]
                            when (rnd.nextInt(6)) {
                                0 -> l += 1
                                1 -> rr -= 1
                                2 -> t += 1
                                3 -> b -= 1
                                else -> {}
                            }
                            list.add(Box(l.toFloat(), t.toFloat(), rr.toFloat(), b.toFloat()))
                        }
                    }
                    list.shuffled(rnd)
                }
                2 -> {
                    // Random overlapping boxes, including degenerate and fully off-screen ones.
                    (0 until (1 + rnd.nextInt(6))).map {
                        val x1 = ox - 8 + rnd.nextInt(aw + 16)
                        val x2 = ox - 8 + rnd.nextInt(aw + 16)
                        val y1 = oy - 8 + rnd.nextInt(ah + 16)
                        val y2 = oy - 8 + rnd.nextInt(ah + 16)
                        Box(
                            minOf(x1, x2).toFloat(), minOf(y1, y2).toFloat(),
                            maxOf(x1, x2).toFloat(), maxOf(y1, y2).toFloat(),
                        )
                    }
                }
                3 -> {
                    // Horizontal strips covering the area, extending outside and overlapping slightly.
                    val rows = 1 + rnd.nextInt(4)
                    (0 until rows).map { i ->
                        val t = oy + i * ah / rows
                        val b = oy + (i + 1) * ah / rows
                        val overlap = if (i < rows - 1) rnd.nextInt(2) else 0
                        Box(
                            (ox - rnd.nextInt(6)).toFloat(), t.toFloat(),
                            (ox + aw + rnd.nextInt(6)).toFloat(), (b + overlap).toFloat(),
                        )
                    }
                }
                else -> {
                    // Two halves, optionally one removed or trimmed by 1..2 px.
                    val midX = ox + aw / 2
                    val list = mutableListOf(
                        Box(ox.toFloat(), oy.toFloat(), midX.toFloat(), (oy + ah).toFloat()),
                        Box(midX.toFloat(), oy.toFloat(), (ox + aw).toFloat(), (oy + ah).toFloat()),
                    )
                    when (rnd.nextInt(3)) {
                        0 -> list.removeAt(rnd.nextInt(list.size))
                        1 -> {
                            val trim = 1 + rnd.nextInt(2)
                            val idx = rnd.nextInt(list.size)
                            val b = list[idx]
                            list[idx] = if (b.left == ox.toFloat()) b.copy(right = b.right - trim) else b.copy(left = b.left + trim)
                        }
                        else -> {}
                    }
                    list
                }
            }

            var allCovered = true
            outer@ for (i in 0 until samples) {
                val x = ox + (i + 0.5f) * aw / samples
                for (j in 0 until samples) {
                    val y = oy + (j + 0.5f) * ah / samples
                    val hit = windows.any { w -> x >= w.left && x < w.right && y >= w.top && y < w.bottom }
                    if (!hit) {
                        allCovered = false
                        break@outer
                    }
                }
            }
            val actual = WallpaperCoverage.covers(area, windows)
            assertEquals("case $case area=$area windows=$windows", allCovered, actual)
            if (case % 6 == 0) {
                assertEquals("order case $case", actual, WallpaperCoverage.covers(area, windows.reversed()))
            }
        }
    }

    @Test fun hundredWindowsCoverageIsCheapAndCorrect() {
        val big = Box(0f, 0f, 4000f, 3000f)
        val tiles = ArrayList<Box>(100)
        for (row in 0 until 10) {
            for (col in 0 until 10) {
                val l = (col * 400).toFloat()
                val t = (row * 300).toFloat()
                tiles.add(Box(l, t, l + 400f, t + 300f))
            }
        }
        val startNs = System.nanoTime()
        assertTrue(WallpaperCoverage.covers(big, tiles))
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertTrue("covers(100 boxes) took ${elapsedMs}ms", elapsedMs < 1_000.0)
        assertFalse(WallpaperCoverage.covers(big, tiles.drop(1)))
        assertFalse(WallpaperCoverage.covers(big, tiles.drop(55)))
    }
}
