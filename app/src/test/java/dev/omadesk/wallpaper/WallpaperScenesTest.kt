package dev.omadesk.wallpaper

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperScenesTest {
    private val palette = WallpaperPalette(
        bg = 0xFF102030.toInt(),
        code = 0xFF010203.toInt(),
        accent = 0xFF3366CC.toInt(),
        ok = 0xFF44AA55.toInt(),
        stroke = 0x26C0CAF5.toInt(),
        dark = true,
    )
    private val tau = 2.0 * PI
    private val sheenPeak = 0x1A / 255f

    private fun tint(color: Int, alpha: Int): Int = (alpha shl 24) or (color and 0x00FFFFFF)

    private fun legacy(): ThemeFrame {
        val out = ThemeFrame()
        WallpaperScenes.compose(LiveStyle.DRIFT, palette, 0L, live = false, animate = false, out = out)
        return out
    }

    private fun compose(
        style: LiveStyle,
        timeMs: Long,
        live: Boolean = true,
        animate: Boolean = true,
        out: ThemeFrame = ThemeFrame(),
    ): ThemeFrame {
        WallpaperScenes.compose(style, palette, timeMs, live, animate, out)
        return out
    }

    private fun assertFrameEquals(expected: ThemeFrame, actual: ThemeFrame, delta: Float = 0f) {
        assertEquals(expected.baseStart, actual.baseStart)
        assertEquals(expected.baseEnd, actual.baseEnd)
        for (i in 0 until 3) {
            assertEquals("glowX[$i]", expected.glowX[i], actual.glowX[i], delta)
            assertEquals("glowY[$i]", expected.glowY[i], actual.glowY[i], delta)
            assertEquals("glowRadius[$i]", expected.glowRadius[i], actual.glowRadius[i], delta)
            assertEquals("glowColor[$i]", expected.glowColor[i], actual.glowColor[i])
        }
        assertEquals("sheenAlpha", expected.sheenAlpha, actual.sheenAlpha, delta)
        assertEquals("sheenCenterX", expected.sheenCenterX, actual.sheenCenterX, delta)
        assertEquals("sheenHalfWidth", expected.sheenHalfWidth, actual.sheenHalfWidth, delta)
        assertEquals("sheenAngleDeg", expected.sheenAngleDeg, actual.sheenAngleDeg, delta)
    }

    private fun expectedDrift(timeMs: Long): ThemeFrame {
        val out = ThemeFrame()
        out.baseStart = palette.bg
        out.baseEnd = palette.code
        out.sheenAlpha = 0f
        out.sheenCenterX = 0f
        out.sheenHalfWidth = 0.225f
        out.sheenAngleDeg = 25f
        val t = timeMs / 1000.0
        out.glowX[0] = (0.20 + 0.07 * sin(tau * t / 32.0)).toFloat()
        out.glowY[0] = (0.90 + 0.05 * (cos(tau * t / 32.0) - 1.0)).toFloat()
        out.glowRadius[0] = (0.55 * (1.0 + 0.08 * sin(tau * t / 40.0))).toFloat()
        out.glowColor[0] = tint(palette.accent, 0x2E)
        out.glowX[1] = (0.85 + 0.06 * (cos(tau * t / 40.0) - 1.0)).toFloat()
        out.glowY[1] = (0.10 + 0.05 * sin(tau * t / 40.0)).toFloat()
        out.glowRadius[1] = 0.50f
        out.glowColor[1] = tint(palette.ok, 0x1F)
        out.glowX[2] = (0.55 + 0.09 * (sin(tau * t / 28.0 + 1.3) - sin(1.3))).toFloat()
        out.glowY[2] = (0.50 + 0.07 * (cos(tau * t / 28.0 + 0.4) - cos(0.4))).toFloat()
        out.glowRadius[2] = 0.40f
        out.glowColor[2] = tint(palette.accent, 0x14)
        return out
    }

    private fun coverNorm(srcW: Int, srcH: Int, viewW: Int, viewH: Int): DoubleArray {
        val sw = srcW.toDouble()
        val sh = srcH.toDouble()
        val viewAspect = viewW.toDouble() / viewH.toDouble()
        val srcAspect = sw / sh
        val coverW: Double
        val coverH: Double
        if (srcAspect >= viewAspect) {
            coverH = sh
            coverW = sh * viewAspect
        } else {
            coverW = sw
            coverH = sw / viewAspect
        }
        return doubleArrayOf((1.0 - coverW / sw) * 0.5, (1.0 - coverH / sh) * 0.5, coverW / sw, coverH / sh)
    }

    private fun crop(
        srcW: Int, srcH: Int, viewW: Int, viewH: Int, timeMs: Long, animate: Boolean,
    ): CropRect {
        val out = CropRect()
        WallpaperScenes.photoCrop(srcW, srcH, viewW, viewH, timeMs, animate, out)
        return out
    }

    private fun assertCropInsideAndAspect(
        out: CropRect, srcW: Int, srcH: Int, viewW: Int, viewH: Int, label: String,
    ) {
        val values = floatArrayOf(out.left, out.top, out.right, out.bottom)
        assertTrue("$label finite", values.all { it.isFinite() })
        assertTrue("$label left", out.left >= 0f && out.left <= 1f)
        assertTrue("$label top", out.top >= 0f && out.top <= 1f)
        assertTrue("$label right", out.right >= 0f && out.right <= 1f)
        assertTrue("$label bottom", out.bottom >= 0f && out.bottom <= 1f)
        assertTrue("$label non-empty", out.right > out.left && out.bottom > out.top)
        assertTrue("$label left<right", out.left < out.right)
        val cropAspect = ((out.right - out.left).toDouble() * srcW) / ((out.bottom - out.top).toDouble() * srcH)
        val viewAspect = viewW.toDouble() / viewH.toDouble()
        assertTrue("$label aspect $cropAspect vs $viewAspect", abs(cropAspect - viewAspect) <= 1e-3 * viewAspect)
    }

    // ---- LiveStyle-agnostic legacy static wallpaper ----

    @Test fun legacyFrameMatchesWallpaperRenderConstants() {
        val f = compose(LiveStyle.DRIFT, timeMs = 987_654L, live = false, animate = true)
        assertEquals(palette.bg, f.baseStart)
        assertEquals(palette.code, f.baseEnd)

        assertEquals(0.20f, f.glowX[0], 0f)
        assertEquals(0.90f, f.glowY[0], 0f)
        assertEquals(0.55f, f.glowRadius[0], 0f)
        assertEquals(tint(palette.accent, 0x2E), f.glowColor[0])

        assertEquals(0.85f, f.glowX[1], 0f)
        assertEquals(0.10f, f.glowY[1], 0f)
        assertEquals(0.50f, f.glowRadius[1], 0f)
        assertEquals(tint(palette.ok, 0x1F), f.glowColor[1])

        assertEquals(0.55f, f.glowX[2], 0f)
        assertEquals(0.50f, f.glowY[2], 0f)
        assertEquals(0.40f, f.glowRadius[2], 0f)
        assertEquals(tint(palette.accent, 0x14), f.glowColor[2])

        assertEquals(0f, f.sheenAlpha, 0f)
        assertEquals(0f, f.sheenCenterX, 0f)
        assertEquals(0.225f, f.sheenHalfWidth, 0f)
        assertEquals(25f, f.sheenAngleDeg, 0f)
    }

    @Test fun legacyFrameIgnoresStyleTimeAndAnimate() {
        val reference = legacy()
        for (style in LiveStyle.entries) {
            for (time in listOf(-50_000L, 0L, 1L, 12_345L, 123_456_789L)) {
                for (animate in listOf(false, true)) {
                    val out = compose(LiveStyle.SHEEN, timeMs = 4_500L, live = false, animate = true)
                    WallpaperScenes.compose(style, palette, time, live = false, animate = animate, out = out)
                    assertFrameEquals(reference, out)
                }
            }
        }
    }

    @Test fun legacyGlowTintUsesLegacyAlphaOverRgbIgnoringSourceAlpha() {
        val translucent = WallpaperPalette(
            bg = 0x00112233, code = 0x00445566, accent = 0x80778899.toInt(),
            ok = 0x40556677, stroke = 0x10223344, dark = false,
        )
        val out = ThemeFrame()
        WallpaperScenes.compose(LiveStyle.GRID, translucent, 7_777L, live = false, animate = true, out)
        assertEquals(0x2E778899, out.glowColor[0])
        assertEquals(0x1F556677, out.glowColor[1])
        assertEquals(0x14778899, out.glowColor[2])
        assertEquals(0x00112233, out.baseStart)
        assertEquals(0x00445566, out.baseEnd)
    }

    @Test fun composeResetsSheenStateLeftOverFromPreviousStyle() {
        val out = compose(LiveStyle.SHEEN, timeMs = 4_500L)
        assertTrue(out.sheenAlpha > 0.09f)
        WallpaperScenes.compose(LiveStyle.DRIFT, palette, 1_000L, live = false, animate = true, out)
        assertEquals(0f, out.sheenAlpha, 0f)
        assertEquals(0f, out.sheenCenterX, 0f)
        assertEquals(0.225f, out.sheenHalfWidth, 0f)
        assertEquals(25f, out.sheenAngleDeg, 0f)
    }

    // ---- Drift ----

    @Test fun driftAtZeroEqualsLegacyFrame() {
        val drift = compose(LiveStyle.DRIFT, timeMs = 0L)
        assertFrameEquals(legacy(), drift)
        // Exact, not just within tolerance: t=0 orbits are normalised to the legacy anchors.
        for (i in 0 until 3) {
            assertEquals(legacy().glowX[i], drift.glowX[i], 0f)
            assertEquals(legacy().glowY[i], drift.glowY[i], 0f)
            assertEquals(legacy().glowRadius[i], drift.glowRadius[i], 0f)
        }
    }

    @Test fun liveStylesWithoutAnimationFallBackToLegacyGlows() {
        for (style in LiveStyle.entries) {
            for (time in listOf(0L, 4_500L, 17_000L, 999_999L)) {
                val still = compose(style, timeMs = time, live = true, animate = false)
                assertFrameEquals(legacy(), still)
                assertEquals(0f, still.sheenAlpha, 0f)
            }
        }
    }

    @Test fun driftIsDeterministic() {
        val a = compose(LiveStyle.DRIFT, 37_123L)
        val b = compose(LiveStyle.DRIFT, 37_123L)
        assertFrameEquals(a, b)
        val reused = ThemeFrame()
        WallpaperScenes.compose(LiveStyle.DRIFT, palette, 37_123L, true, true, reused)
        val first = reused.copyForTest()
        WallpaperScenes.compose(LiveStyle.DRIFT, palette, 73_456L, true, true, reused)
        WallpaperScenes.compose(LiveStyle.DRIFT, palette, 37_123L, true, true, reused)
        assertFrameEquals(first, reused)
    }

    @Test fun driftMatchesFormulasAtSampleTimes() {
        for (t in listOf(1_000L, 8_000L, 17_500L, 40_000L, 100_000L, 123_456L)) {
            val expected = expectedDrift(t)
            val actual = compose(LiveStyle.DRIFT, t)
            assertFrameEquals(expected, actual, 1e-5f)
            assertEquals(0f, actual.sheenAlpha, 0f)
        }
    }

    @Test fun driftMovesGlowsSlowlyWithinBoundsAndKeepsAlphasFixed() {
        for (t in 0L..120_000L step 137L) {
            val f = compose(LiveStyle.DRIFT, t)
            val xa = f.glowX[0]
            val ya = f.glowY[0]
            assertTrue("A x $xa @$t", xa in 0.13f..0.27f)
            assertTrue("A y $ya @$t", ya in 0.799f..0.901f)
            assertTrue("A r ${f.glowRadius[0]} @$t", f.glowRadius[0] in 0.505f..0.595f)
            // B orbits the top-right anchor, never right of or below it.
            assertTrue("B x ${f.glowX[1]}", f.glowX[1] in 0.729f..0.851f)
            assertTrue("B y ${f.glowY[1]}", f.glowY[1] in 0.049f..0.151f)
            assertEquals(0.50f, f.glowRadius[1], 0f)
            // C extrema: x in 0.55 + 0.09*[-1-sin(1.3), 1-sin(1.3)] = [0.37328, 0.55328],
            // y in 0.50 + 0.07*[-1-cos(0.4), 1-cos(0.4)] = [0.36553, 0.50553].
            assertTrue("C x ${f.glowX[2]}", f.glowX[2] in 0.3732f..0.5534f)
            assertTrue("C y ${f.glowY[2]}", f.glowY[2] in 0.3654f..0.5057f)
            assertEquals(0.40f, f.glowRadius[2], 0f)
            assertEquals(tint(palette.accent, 0x2E), f.glowColor[0])
            assertEquals(tint(palette.ok, 0x1F), f.glowColor[1])
            assertEquals(tint(palette.accent, 0x14), f.glowColor[2])
            for (i in 0 until 3) {
                assertTrue(f.glowX[i].isFinite() && f.glowY[i].isFinite() && f.glowRadius[i].isFinite())
            }
        }
    }

    @Test fun driftIsContinuousFrameToFrame() {
        var prev = compose(LiveStyle.DRIFT, 0L)
        for (t in 33L..66_000L step 33L) {
            val cur = compose(LiveStyle.DRIFT, t)
            for (i in 0 until 3) {
                assertTrue("x[$i] jump @$t", abs(cur.glowX[i] - prev.glowX[i]) < 0.002f)
                assertTrue("y[$i] jump @$t", abs(cur.glowY[i] - prev.glowY[i]) < 0.002f)
                assertTrue("r[$i] jump @$t", abs(cur.glowRadius[i] - prev.glowRadius[i]) < 0.002f)
            }
            prev = cur
        }
    }

    @Test fun driftRepeatsAfterCombinedPeriodOf1120Seconds() {
        // LCM(32 s, 40 s, 28 s) = 1120 s: all three orbits and the breathing radius realign at once.
        for (t in listOf(0L, 1_000L, 17_123L, 543_210L)) {
            assertFrameEquals(
                compose(LiveStyle.DRIFT, t),
                compose(LiveStyle.DRIFT, t + 1_120_000L),
                1e-5f,
            )
        }
        // The wrap is continuous: the last frame before the period matches the start.
        val before = compose(LiveStyle.DRIFT, 1_120_000L - 33L)
        val start = compose(LiveStyle.DRIFT, 0L)
        for (i in 0 until 3) {
            assertTrue(abs(before.glowX[i] - start.glowX[i]) < 0.002f)
            assertTrue(abs(before.glowY[i] - start.glowY[i]) < 0.002f)
            assertTrue(abs(before.glowRadius[i] - start.glowRadius[i]) < 0.002f)
        }
    }

    @Test fun driftHandlesNegativeAndVeryLargeTimes() {
        for (t in listOf(-1L, -33_000L, -1_000_000_000L, Long.MIN_VALUE / 2, Long.MAX_VALUE / 2)) {
            val f = compose(LiveStyle.DRIFT, t)
            for (i in 0 until 3) {
                assertTrue("x[$i] @$t", f.glowX[i].isFinite() && f.glowX[i] in 0f..1f)
                assertTrue("y[$i] @$t", f.glowY[i].isFinite() && f.glowY[i] in 0f..1f)
                assertTrue("r[$i] @$t", f.glowRadius[i].isFinite() && f.glowRadius[i] > 0f)
            }
        }
    }

    // ---- Sheen ----

    @Test fun sheenAtCycleStartIsHiddenAtTheStartEdge() {
        val f = compose(LiveStyle.SHEEN, 0L)
        assertEquals(0f, f.sheenAlpha, 0f)
        assertEquals(-0.25f, f.sheenCenterX, 1e-6f)
        assertEquals(0.225f, f.sheenHalfWidth, 0f)
        assertEquals(25f, f.sheenAngleDeg, 0f)
        assertLegacyGlows(f)
    }

    @Test fun sheenPeaksAtMidSweep() {
        val f = compose(LiveStyle.SHEEN, 4_500L)
        assertEquals(sheenPeak, f.sheenAlpha, 1e-6f)
        assertEquals(0f, f.sheenAlpha - 0.10196078f, 1e-7f)
        assertEquals(0.5f, f.sheenCenterX, 1e-6f)
        assertLegacyGlows(f)
    }

    @Test fun sheenUsesSmoothstepEase() {
        // p=.25 -> eased .15625 -> center -0.25 + 1.5*.15625 = -0.015625, alpha sin(pi/4)*peak
        val quarter = compose(LiveStyle.SHEEN, 2_250L)
        assertEquals(-0.015625f, quarter.sheenCenterX, 1e-5f)
        assertEquals((sin(PI * 0.25) * sheenPeak).toFloat(), quarter.sheenAlpha, 1e-6f)
        // p=.75 -> eased .84375 -> center 1.015625, symmetric alpha
        val threeQuarter = compose(LiveStyle.SHEEN, 6_750L)
        assertEquals(1.015625f, threeQuarter.sheenCenterX, 1e-5f)
        assertEquals(quarter.sheenAlpha, threeQuarter.sheenAlpha, 1e-6f)
    }

    @Test fun sheenSweepsLeftToRightMonotonically() {
        var prevX = Float.NEGATIVE_INFINITY
        for (t in 0L..8_900L step 100L) {
            val f = compose(LiveStyle.SHEEN, t)
            assertTrue("center ${f.sheenCenterX} @$t", f.sheenCenterX >= prevX - 1e-6f)
            prevX = f.sheenCenterX
        }
        assertTrue(prevX > 1.24f)
        assertEquals(-0.25f, compose(LiveStyle.SHEEN, 0L).sheenCenterX, 1e-6f)
        assertEquals(-0.25f, compose(LiveStyle.SHEEN, 9_000L).sheenCenterX, 1e-6f)
        // Limit at the end of the sweep (just before 9 s) approaches 1.25.
        assertTrue(compose(LiveStyle.SHEEN, 8_999L).sheenCenterX > 1.249f)
    }

    @Test fun sheenAlphaProfileIsSymmetricAndBounded() {
        for (t in 0L..9_000L step 75L) {
            val a = compose(LiveStyle.SHEEN, t).sheenAlpha
            val b = compose(LiveStyle.SHEEN, 9_000L - t).sheenAlpha
            assertEquals("symmetric @$t", a, b, 1e-5f)
            assertTrue("range @$t", a >= 0f && a <= sheenPeak + 1e-7f)
        }
    }

    @Test fun sheenRestsHiddenForFifteenSeconds() {
        for (t in listOf(9_000L, 9_001L, 12_000L, 15_000L, 20_000L, 23_999L)) {
            val f = compose(LiveStyle.SHEEN, t)
            assertEquals("alpha @$t", 0f, f.sheenAlpha, 0f)
            assertEquals("center @$t", -0.25f, f.sheenCenterX, 1e-6f)
            assertLegacyGlows(f)
        }
    }

    @Test fun sheenHasNoFlashAtSweepBoundaries() {
        assertEquals(0f, compose(LiveStyle.SHEEN, 0L).sheenAlpha, 0f)
        assertTrue(compose(LiveStyle.SHEEN, 1L).sheenAlpha in 0f..1e-4f)
        assertTrue(compose(LiveStyle.SHEEN, 8_999L).sheenAlpha in 0f..1e-4f)
        assertEquals(0f, compose(LiveStyle.SHEEN, 9_000L).sheenAlpha, 0f)
        assertEquals(0f, compose(LiveStyle.SHEEN, 24_000L).sheenAlpha, 0f)
    }

    @Test fun sheenRepeatsEvery24SecondsAndWrapsNegativeTime() {
        for (t in listOf(0L, 1_000L, 4_500L, 8_999L, 9_000L, 12_000L, 23_999L)) {
            assertFrameEquals(compose(LiveStyle.SHEEN, t), compose(LiveStyle.SHEEN, t + 24_000L), 1e-6f)
            assertFrameEquals(compose(LiveStyle.SHEEN, t), compose(LiveStyle.SHEEN, t + 240_000L), 1e-5f)
        }
        // Negative times wrap into the same cycle.
        assertFrameEquals(compose(LiveStyle.SHEEN, 23_000L), compose(LiveStyle.SHEEN, -1_000L), 1e-6f)
        assertFrameEquals(compose(LiveStyle.SHEEN, 4_000L), compose(LiveStyle.SHEEN, -20_000L), 1e-5f)
    }

    @Test fun sheenDoesNotMoveGlows() {
        val f = compose(LiveStyle.SHEEN, 4_500L)
        assertLegacyGlows(f)
    }

    @Test fun sheenWithoutAnimationHasNoBand() {
        val f = compose(LiveStyle.SHEEN, 4_500L, animate = false)
        assertFrameEquals(legacy(), f)
    }

    // ---- Grid ----

    @Test fun gridAlphaAtNotAnimatingIsAlwaysBase() {
        for (x in listOf(-50f, 0f, 123.5f, 1000f)) {
            for (y in listOf(-50f, 0f, 77f, 2000f)) {
                for (t in listOf(-5_000L, 0L, 3_000L, 12_000L)) {
                    assertEquals(0.04f, WallpaperScenes.gridAlphaAt(x, y, 1000f, t, animate = false), 0f)
                }
            }
        }
    }

    @Test fun gridAlphaAtMatchesFormula() {
        val cases = listOf(
            longArrayOf(0, 0, 1000, 0),
            longArrayOf(100, 50, 1000, 3_000),
            longArrayOf(250, -75, 1200, 7_000),
            longArrayOf(999, 333, 640, 12_000),
            longArrayOf(640, 360, 1920, 1_234),
            longArrayOf(-40, 80, 2560, 54_321),
        )
        for (c in cases) {
            val x = c[0].toFloat()
            val y = c[1].toFloat()
            val w = c[2].toFloat()
            val t = c[3]
            val expected = expectedGrid(x, y, w, t)
            assertEquals("grid $x,$y w$w t$t", expected, WallpaperScenes.gridAlphaAt(x, y, w, t, animate = true), 1e-6f)
        }
        // At the origin and t=0 the wave sits at its midpoint: 0.04 + 0.06*0.5.
        assertEquals(0.07f, WallpaperScenes.gridAlphaAt(0f, 0f, 1000f, 0L, animate = true), 1e-6f)
    }

    @Test fun gridAlphaAtHasTwelveSecondPeriodAndWrapsNegativeTime() {
        for (t in listOf(-12_000L, -3_000L, 0L, 1_500L, 5_000L, 11_999L)) {
            val a = WallpaperScenes.gridAlphaAt(123f, 456f, 1080f, t, animate = true)
            assertEquals(a, WallpaperScenes.gridAlphaAt(123f, 456f, 1080f, t + 12_000L, animate = true), 1e-6f)
            assertEquals(a, WallpaperScenes.gridAlphaAt(123f, 456f, 1080f, t + 120_000L, animate = true), 1e-5f)
        }
        assertEquals(
            WallpaperScenes.gridAlphaAt(10f, 20f, 1000f, 9_000L, animate = true),
            WallpaperScenes.gridAlphaAt(10f, 20f, 1000f, -3_000L, animate = true),
            1e-6f,
        )
    }

    @Test fun gridAlphaAtStaysInRangeAndReachesBothExtremes() {
        var min = Float.MAX_VALUE
        var max = Float.MIN_VALUE
        for (t in 0L..12_000L step 250L) {
            for (i in 0..12) {
                val x = i * 180f
                val y = i * 97f
                val a = WallpaperScenes.gridAlphaAt(x, y, 2160f, t, animate = true)
                assertTrue("alpha $a", a >= 0.04f && a <= 0.10f)
                if (a < min) min = a
                if (a > max) max = a
            }
        }
        assertTrue("min $min", min <= 0.0401f)
        assertTrue("max $max", max >= 0.0999f)
    }

    @Test fun gridAlphaAtRejectsUnusableWidthAndCoordinates() {
        for (w in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(0.04f, WallpaperScenes.gridAlphaAt(10f, 10f, w, 3_000L, animate = true), 0f)
        }
        assertEquals(0.04f, WallpaperScenes.gridAlphaAt(Float.NaN, 10f, 1000f, 3_000L, animate = true), 0f)
        assertEquals(0.04f, WallpaperScenes.gridAlphaAt(10f, Float.POSITIVE_INFINITY, 1000f, 3_000L, animate = true), 0f)
        assertEquals(0.04f, WallpaperScenes.gridAlphaAt(10f, 10f, 1000f, 3_000L, animate = false), 0f)
    }

    @Test fun gridWaveTravelsDiagonally() {
        // Same x+y gives the same phase.
        assertEquals(
            WallpaperScenes.gridAlphaAt(100f, 100f, 1000f, 2_500L, animate = true),
            WallpaperScenes.gridAlphaAt(50f, 150f, 1000f, 2_500L, animate = true),
            1e-6f,
        )
        // Advancing 1 s shifts the wave by c = 0.9*w/24 = 37.5 px along the diagonal.
        val shifted = WallpaperScenes.gridAlphaAt(-37.5f, -37.5f, 1000f, 0L, animate = true)
        val advanced = WallpaperScenes.gridAlphaAt(0f, 0f, 1000f, 1_000L, animate = true)
        assertEquals(shifted, advanced, 1e-5f)
        assertNotEquals(
            WallpaperScenes.gridAlphaAt(0f, 0f, 1000f, 0L, animate = true),
            WallpaperScenes.gridAlphaAt(0f, 0f, 1000f, 3_000L, animate = true),
        )
    }

    @Test fun gridComposeKeepsBaseAndGlowsStatic() {
        val a = compose(LiveStyle.GRID, 0L)
        val b = compose(LiveStyle.GRID, 12_345L)
        assertFrameEquals(legacy(), a)
        assertFrameEquals(legacy(), b)
        assertEquals(0f, b.sheenAlpha, 0f)
    }

    // ---- Photo drift ----

    @Test fun photoCropGuardsNonPositiveDimensions() {
        val invalid = listOf(
            intArrayOf(0, 100, 100, 100),
            intArrayOf(-1, 100, 100, 100),
            intArrayOf(100, 0, 100, 100),
            intArrayOf(100, -5, 100, 100),
            intArrayOf(100, 100, 0, 100),
            intArrayOf(100, 100, -2, 100),
            intArrayOf(100, 100, 100, 0),
            intArrayOf(100, 100, 100, -7),
            intArrayOf(0, 0, 0, 0),
        )
        for (c in invalid) {
            for (animate in listOf(false, true)) {
                val out = CropRect().apply { left = 0.2f; top = 0.3f; right = 0.4f; bottom = 0.5f }
                WallpaperScenes.photoCrop(c[0], c[1], c[2], c[3], 12_345L, animate, out)
                assertEquals(0f, out.left, 0f)
                assertEquals(0f, out.top, 0f)
                assertEquals(1f, out.right, 0f)
                assertEquals(1f, out.bottom, 0f)
            }
        }
    }

    @Test fun photoCropStaticMatchesCenteredCoverCrop() {
        val cases = listOf(
            // source wider than viewport -> vertical band in the middle
            intArrayOf(4000, 2000, 1000, 1000),
            // source taller than viewport -> horizontal band in the middle
            intArrayOf(2000, 4000, 1000, 1000),
            // real monitor/photo aspect mismatch
            intArrayOf(2048, 1536, 2608, 1200),
            intArrayOf(4000, 1000, 1200, 2608),
            // matching aspects fill the source exactly
            intArrayOf(1200, 2608, 1200, 2608),
            intArrayOf(1920, 1080, 3840, 2160),
        )
        for (c in cases) {
            val srcW = c[0]; val srcH = c[1]; val viewW = c[2]; val viewH = c[3]
            val cover = coverNorm(srcW, srcH, viewW, viewH)
            for (t in listOf(0L, 18_000L, 123_456L)) {
                val out = crop(srcW, srcH, viewW, viewH, t, animate = false)
                assertEquals("left $srcW x $srcH", cover[0].toFloat(), out.left, 1e-6f)
                assertEquals("top $srcW x $srcH", cover[1].toFloat(), out.top, 1e-6f)
                assertEquals("right $srcW x $srcH", (cover[0] + cover[2]).toFloat(), out.right, 1e-6f)
                assertEquals("bottom $srcW x $srcH", (cover[1] + cover[3]).toFloat(), out.bottom, 1e-6f)
                assertEquals("centered x $srcW x $srcH", 1f, out.left + out.right, 1e-5f)
                assertEquals("centered y $srcW x $srcH", 1f, out.top + out.bottom, 1e-5f)
                assertCropInsideAndAspect(out, srcW, srcH, viewW, viewH, "static $srcW x $srcH")
            }
        }
        val wide = crop(4000, 2000, 1000, 1000, 0L, animate = false)
        assertEquals(0.25f, wide.left, 1e-6f)
        assertEquals(0.75f, wide.right, 1e-6f)
        assertEquals(0f, wide.top, 1e-6f)
        assertEquals(1f, wide.bottom, 1e-6f)
    }

    @Test fun photoCropAnimatedAtZeroIsCenteredPreCrop() {
        val cases = listOf(
            intArrayOf(1200, 2608, 1200, 2608),
            intArrayOf(2048, 1536, 1200, 2608),
            intArrayOf(4000, 2000, 1000, 1000),
            intArrayOf(4000, 1000, 1200, 2608),
            intArrayOf(1600, 900, 1600, 900),
        )
        for (c in cases) {
            val cover = coverNorm(c[0], c[1], c[2], c[3])
            val out = crop(c[0], c[1], c[2], c[3], 0L, animate = true)
            val expectedW = cover[2] / 1.06
            val expectedH = cover[3] / 1.06
            assertEquals("width ${c.contentToString()}", expectedW.toFloat(), out.right - out.left, 1e-5f)
            assertEquals("height ${c.contentToString()}", expectedH.toFloat(), out.bottom - out.top, 1e-5f)
            assertEquals("center x ${c.contentToString()}", 0.5f, (out.left + out.right) * 0.5f, 1e-5f)
            assertEquals("center y ${c.contentToString()}", 0.5f, (out.top + out.bottom) * 0.5f, 1e-5f)
            assertCropInsideAndAspect(out, c[0], c[1], c[2], c[3], "animate t=0 ${c.contentToString()}")
        }
    }

    @Test fun photoCropAnimatedZoomsBetweenOneAndOnePointZeroFive() {
        val srcW = 1600; val srcH = 900; val viewW = 1600; val viewH = 900
        val w0 = crop(srcW, srcH, viewW, viewH, 0L, animate = true).let { it.right - it.left }
        val w18 = crop(srcW, srcH, viewW, viewH, 18_000L, animate = true).let { it.right - it.left }
        val w36 = crop(srcW, srcH, viewW, viewH, 36_000L, animate = true).let { it.right - it.left }
        assertEquals(w0 / 1.05f, w18, 1e-5f)
        assertEquals(w0, w36, 1e-5f)
        for (t in 0L..36_000L step 500L) {
            val out = crop(srcW, srcH, viewW, viewH, t, animate = true)
            val w = out.right - out.left
            assertTrue("width $w @$t", w <= w0 + 1e-5f && w >= w0 / 1.05f - 1e-5f)
            assertCropInsideAndAspect(out, srcW, srcH, viewW, viewH, "zoom @$t")
        }
    }

    @Test fun photoCropAnimatedPanMatchesViewPixelAmplitudes() {
        val srcW = 1600; val srcH = 900; val viewW = 1600; val viewH = 900
        // Horizontal pan reaches +0.012*viewW at t=11 s and -0.012*viewW at t=33 s.
        for ((t, expectedPx) in listOf(11_000L to 0.012 * viewW, 33_000L to -0.012 * viewW)) {
            val out = crop(srcW, srcH, viewW, viewH, t, animate = true)
            val nw = (out.right - out.left).toDouble()
            val center = ((out.left + out.right) * 0.5).toDouble()
            val actualPx = ((center - 0.5) / nw) * viewW
            assertEquals("panX @$t", expectedPx.toFloat(), actualPx.toFloat(), 0.05f)
        }
        // Vertical pan reaches +0.010*viewH at t=13 s and -0.010*viewH at t=39 s.
        for ((t, expectedPx) in listOf(13_000L to 0.010 * viewH, 39_000L to -0.010 * viewH)) {
            val out = crop(srcW, srcH, viewW, viewH, t, animate = true)
            val nh = (out.bottom - out.top).toDouble()
            val center = ((out.top + out.bottom) * 0.5).toDouble()
            val actualPx = ((center - 0.5) / nh) * viewH
            assertEquals("panY @$t", expectedPx.toFloat(), actualPx.toFloat(), 0.05f)
        }
        // Both axes follow their own sine; verify the full centre vector at a mixed instant.
        val t = 11.0
        val zoom = 1.0 + 0.025 * (1.0 - cos(tau * t / 36.0))
        val n = 1.0 / (1.06 * zoom)
        val mixed = crop(srcW, srcH, viewW, viewH, 11_000L, animate = true)
        assertEquals(
            (0.5 + 0.012 * n * sin(tau * t / 44.0)).toFloat(),
            ((mixed.left + mixed.right) * 0.5f),
            1e-5f,
        )
        assertEquals(
            (0.5 + 0.010 * n * sin(tau * t / 52.0)).toFloat(),
            ((mixed.top + mixed.bottom) * 0.5f),
            1e-5f,
        )
        // At t=0 both offsets are zero.
        val zero = crop(srcW, srcH, viewW, viewH, 0L, animate = true)
        assertEquals(0.5f, (zero.left + zero.right) * 0.5f, 0f)
        assertEquals(0.5f, (zero.top + zero.bottom) * 0.5f, 0f)
    }

    @Test fun photoCropAnimatedStaysInsideAcrossExtremeAspectsAndTimes() {
        val pairs = listOf(
            intArrayOf(1200, 2608, 1200, 2608),
            intArrayOf(2048, 1536, 1200, 2608),
            intArrayOf(4000, 1000, 2608, 1200),
            intArrayOf(100, 50, 1200, 2608),
            intArrayOf(10000, 10, 1200, 2608),
            intArrayOf(10, 10000, 2608, 1200),
            intArrayOf(1920, 1080, 3840, 2160),
            intArrayOf(1000, 1000, 1000, 1000),
            intArrayOf(3000, 4000, 2608, 1200),
            intArrayOf(1, 1, 1200, 2608),
            intArrayOf(1200, 2608, 2608, 1200),
            intArrayOf(1600, 900, 1600, 900),
        )
        for (c in pairs) {
            val srcW = c[0]; val srcH = c[1]; val viewW = c[2]; val viewH = c[3]
            val cover = coverNorm(srcW, srcH, viewW, viewH)
            val minW = (cover[2] / 1.113).toFloat()
            val minH = (cover[3] / 1.113).toFloat()
            for (t in listOf(-8_000L, 0L, 1_500L, 11_000L, 13_000L, 18_000L, 36_000L, 123_456L, 5_148_000L)) {
                val out = crop(srcW, srcH, viewW, viewH, t, animate = true)
                assertCropInsideAndAspect(out, srcW, srcH, viewW, viewH, "${c.contentToString()} @$t")
                val w = out.right - out.left
                val h = out.bottom - out.top
                assertTrue("w $w <= cover ${cover[2]} @$t", w <= cover[2].toFloat() + 1e-6f)
                assertTrue("h $h <= cover ${cover[3]} @$t", h <= cover[3].toFloat() + 1e-6f)
                assertTrue("w $w >= min $minW @$t", w >= minW - 1e-5f)
                assertTrue("h $h >= min $minH @$t", h >= minH - 1e-5f)
            }
        }
    }

    @Test fun photoCropExtremeAspectsNeverCollapseToEmptyRect() {
        val extremes = listOf(
            // QA sample: normalized crop width is far below one float ulp around 0.5.
            intArrayOf(10000, 1, 1, 10000),
            intArrayOf(1, 10000, 10000, 1),
            intArrayOf(1, 1, 100000, 1),
            intArrayOf(100000, 1, 1, 100000),
            // Even widths below Double's resolution at 0.5 must still produce a positive float rect.
            intArrayOf(2000000000, 1, 1, 2000000000),
            intArrayOf(10_000, 3, 2, 20_000),
            intArrayOf(3, 10_000, 20_000, 2),
            intArrayOf(4096, 1, 3, 8192),
        )
        for (c in extremes) {
            val srcW = c[0]; val srcH = c[1]; val viewW = c[2]; val viewH = c[3]
            val label = c.contentToString()

            val still = crop(srcW, srcH, viewW, viewH, 0L, animate = false)
            assertTrue("static finite $label", listOf(still.left, still.top, still.right, still.bottom).all { it.isFinite() })
            assertTrue("static bounds $label", still.left >= 0f && still.top >= 0f && still.right <= 1f && still.bottom <= 1f)
            assertTrue("static width $label ${still.left}..${still.right}", still.right > still.left)
            assertTrue("static height $label ${still.top}..${still.bottom}", still.bottom > still.top)
            assertEquals("static centered x $label", 1f, still.left + still.right, 1e-5f)
            assertEquals("static centered y $label", 1f, still.top + still.bottom, 1e-5f)

            for (t in listOf(-7_000L, 0L, 5_000L, 11_000L, 18_000L, 33_000L, 123_456L)) {
                val out = crop(srcW, srcH, viewW, viewH, t, animate = true)
                val at = "$label @$t"
                assertTrue("finite $at", listOf(out.left, out.top, out.right, out.bottom).all { it.isFinite() })
                assertTrue("bounds $at", out.left >= 0f && out.top >= 0f && out.right <= 1f && out.bottom <= 1f)
                assertTrue("non-empty width $at ${out.left}..${out.right}", out.right > out.left)
                assertTrue("non-empty height $at ${out.top}..${out.bottom}", out.bottom > out.top)
                assertTrue("strict margins $at", out.left > 0f && out.top > 0f && out.right < 1f && out.bottom < 1f)
            }
            val atZero = crop(srcW, srcH, viewW, viewH, 0L, animate = true)
            assertEquals("animated t=0 centered x $label", 0.5f, (atZero.left + atZero.right) * 0.5f, 1e-5f)
            assertEquals("animated t=0 centered y $label", 0.5f, (atZero.top + atZero.bottom) * 0.5f, 1e-5f)
        }
    }

    @Test fun photoCropAnimatedAlwaysKeepsStrictPreCropMargins() {
        val pairs = listOf(
            intArrayOf(1200, 2608, 1200, 2608),
            intArrayOf(2048, 1536, 1200, 2608),
            intArrayOf(4000, 3000, 2608, 1200),
            intArrayOf(4000, 1000, 2608, 1200),
            intArrayOf(1600, 900, 1600, 900),
            intArrayOf(3000, 4000, 2608, 1200),
            intArrayOf(2048, 1536, 2608, 1200),
        )
        for (c in pairs) {
            for (t in 0L..60_000L step 1_700L) {
                val out = crop(c[0], c[1], c[2], c[3], t, animate = true)
                val label = "${c.contentToString()} @$t"
                assertTrue("left ${out.left} $label", out.left > 0f)
                assertTrue("top ${out.top} $label", out.top > 0f)
                assertTrue("right ${out.right} $label", out.right < 1f)
                assertTrue("bottom ${out.bottom} $label", out.bottom < 1f)
                assertCropInsideAndAspect(out, c[0], c[1], c[2], c[3], label)
            }
        }
    }

    @Test fun photoCropAnimatedNeverExposesEdgesForEqualAspect() {
        val srcW = 1600; val srcH = 900
        for (t in 0L..120_000L step 1_700L) {
            val out = crop(srcW, srcH, srcW, srcH, t, animate = true)
            assertTrue("left ${out.left} @$t", out.left > 0.01f)
            assertTrue("right ${out.right} @$t", out.right < 0.99f)
            assertTrue("top ${out.top} @$t", out.top > 0.01f)
            assertTrue("bottom ${out.bottom} @$t", out.bottom < 0.99f)
        }
    }

    @Test fun photoCropAnimatedRepeatsFullStateAfterCombinedPeriod() {
        val srcW = 2048; val srcH = 1536; val viewW = 1200; val viewH = 2608
        val lcmMs = 5_148_000L // 36 s zoom, 44 s pan-x and 52 s pan-y all realign here
        for (t in listOf(0L, 7_000L, 33_000L)) {
            val a = crop(srcW, srcH, viewW, viewH, t, animate = true)
            val b = crop(srcW, srcH, viewW, viewH, t + lcmMs, animate = true)
            assertEquals(a.left, b.left, 1e-5f)
            assertEquals(a.top, b.top, 1e-5f)
            assertEquals(a.right, b.right, 1e-5f)
            assertEquals(a.bottom, b.bottom, 1e-5f)
        }
    }

    @Test fun photoCropAnimatedIsContinuousAndDiffersFromStatic() {
        val srcW = 1600; val srcH = 900
        val still = crop(srcW, srcH, srcW, srcH, 0L, animate = false)
        val live = crop(srcW, srcH, srcW, srcH, 0L, animate = true)
        assertTrue(live.right - live.left < still.right - still.left)
        var prev = live
        for (t in 33L..120_000L step 33L) {
            val cur = crop(srcW, srcH, srcW, srcH, t, animate = true)
            assertTrue("left jump @$t", abs(cur.left - prev.left) < 0.001f)
            assertTrue("top jump @$t", abs(cur.top - prev.top) < 0.001f)
            assertTrue("right jump @$t", abs(cur.right - prev.right) < 0.001f)
            assertTrue("bottom jump @$t", abs(cur.bottom - prev.bottom) < 0.001f)
            prev = cur
        }
    }

    private fun assertLegacyGlows(f: ThemeFrame) {
        val ref = legacy()
        for (i in 0 until 3) {
            assertEquals("glowX[$i]", ref.glowX[i], f.glowX[i], 0f)
            assertEquals("glowY[$i]", ref.glowY[i], f.glowY[i], 0f)
            assertEquals("glowRadius[$i]", ref.glowRadius[i], f.glowRadius[i], 0f)
            assertEquals("glowColor[$i]", ref.glowColor[i], f.glowColor[i])
        }
    }

    private fun expectedGrid(xPx: Float, yPx: Float, widthPx: Float, timeMs: Long): Float {
        val t = ((timeMs / 1000.0) % 12.0 + 12.0) % 12.0
        val phase = tau * (t / 12.0 - (xPx.toDouble() + yPx.toDouble()) / (0.9 * widthPx.toDouble()))
        val a = 0.04 + 0.06 * (0.5 + 0.5 * sin(phase))
        return a.toFloat().coerceIn(0.04f, 0.10f)
    }

    private fun ThemeFrame.copyForTest(): ThemeFrame {
        val c = ThemeFrame()
        c.baseStart = baseStart
        c.baseEnd = baseEnd
        glowX.copyInto(c.glowX)
        glowY.copyInto(c.glowY)
        glowRadius.copyInto(c.glowRadius)
        glowColor.copyInto(c.glowColor)
        c.sheenAlpha = sheenAlpha
        c.sheenCenterX = sheenCenterX
        c.sheenHalfWidth = sheenHalfWidth
        c.sheenAngleDeg = sheenAngleDeg
        return c
    }
}
