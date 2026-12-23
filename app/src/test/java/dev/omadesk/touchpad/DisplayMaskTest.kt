package dev.omadesk.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class DisplayMaskTest {
    private val eps = 0.01f
    private fun assertClose(msg: String, expected: Float, actual: Float, tol: Float = eps) {
        assertEquals(msg, expected, actual, tol)
    }
    private fun assertRectClose(msg: String, expected: Rect2, actual: Rect2, tol: Float = eps) {
        assertClose("$msg l", expected.l, actual.l, tol)
        assertClose("$msg t", expected.t, actual.t, tol)
        assertClose("$msg r", expected.r, actual.r, tol)
        assertClose("$msg b", expected.b, actual.b, tol)
    }

    @Test
    fun referenceMaskMatchesSvgOn1200x2608AcrossAllStageTurns() {
        // turns 0: physical portrait, hole at top center (600, 55) r=28, bbox 572..628 x 27..83.
        val m0 = DisplayMask.reference(1200f, 2608f, 0)
        assertClose("w", 1200f, m0.width)
        assertClose("h", 2608f, m0.height)
        assertClose("corner", 138f, m0.cornerRadius)
        assertEquals(1, m0.holes.size)
        val h0 = m0.holes[0]
        assertRectClose("t0 hole rect", Rect2(572f, 27f, 628f, 83f), h0.rect)
        assertNotNull("t0 circle", h0.circle)
        assertClose("t0 cx", 600f, h0.circle!!.cx)
        assertClose("t0 cy", 55f, h0.circle!!.cy)
        assertClose("t0 r", 28f, h0.circle!!.r)

        // turns 1: stage 2608x1200, hole on LEFT edge midpoint (55, 600).
        val m1 = DisplayMask.reference(1200f, 2608f, 1)
        assertClose("t1 w", 2608f, m1.width)
        assertClose("t1 h", 1200f, m1.height)
        assertRectClose("t1 hole rect", Rect2(27f, 572f, 83f, 628f), m1.holes[0].rect)
        assertClose("t1 cx", 55f, m1.holes[0].circle!!.cx)
        assertClose("t1 cy", 600f, m1.holes[0].circle!!.cy)
        assertClose("t1 r", 28f, m1.holes[0].circle!!.r)

        // turns 2: upside-down portrait, hole at BOTTOM center (600, 2553).
        val m2 = DisplayMask.reference(1200f, 2608f, 2)
        assertClose("t2 w", 1200f, m2.width)
        assertClose("t2 h", 2608f, m2.height)
        assertRectClose("t2 hole rect", Rect2(572f, 2525f, 628f, 2581f), m2.holes[0].rect)
        assertClose("t2 cx", 600f, m2.holes[0].circle!!.cx)
        assertClose("t2 cy", 2553f, m2.holes[0].circle!!.cy)

        // turns 3: stage 2608x1200, hole on RIGHT edge midpoint (2553, 600).
        val m3 = DisplayMask.reference(1200f, 2608f, 3)
        assertClose("t3 w", 2608f, m3.width)
        assertClose("t3 h", 1200f, m3.height)
        assertRectClose("t3 hole rect", Rect2(2525f, 572f, 2581f, 628f), m3.holes[0].rect)
        assertClose("t3 cx", 2553f, m3.holes[0].circle!!.cx)
        assertClose("t3 cy", 600f, m3.holes[0].circle!!.cy)
    }

    @Test
    fun mapWindowPointAndRectInvertStageViewRotation() {
        val w = 1200f
        val h = 2608f
        assertClose("pt t0 x", 600f, DisplayMask.mapWindowPointToStage(600f, 55f, w, h, 0).first)
        assertClose("pt t0 y", 55f, DisplayMask.mapWindowPointToStage(600f, 55f, w, h, 0).second)

        val p1 = DisplayMask.mapWindowPointToStage(600f, 55f, w, h, 1)
        assertClose("pt t1 x", 55f, p1.first)
        assertClose("pt t1 y", 600f, p1.second)

        val p2 = DisplayMask.mapWindowPointToStage(600f, 55f, w, h, 2)
        assertClose("pt t2 x", 600f, p2.first)
        assertClose("pt t2 y", 2553f, p2.second)

        val p3 = DisplayMask.mapWindowPointToStage(600f, 55f, w, h, 3)
        assertClose("pt t3 x", 2553f, p3.first)
        assertClose("pt t3 y", 600f, p3.second)

        // Negative turns normalize modulo 4.
        assertEquals(p3, DisplayMask.mapWindowPointToStage(600f, 55f, w, h, -1))
        assertEquals(p1, DisplayMask.mapWindowPointToStage(600f, 55f, w, h, 5))

        val rect = Rect2(572f, 27f, 628f, 83f)
        assertRectClose("rect t0", rect, DisplayMask.mapWindowRectToStage(rect, w, h, 0))
        assertRectClose("rect t1", Rect2(27f, 572f, 83f, 628f), DisplayMask.mapWindowRectToStage(rect, w, h, 1))
        assertRectClose("rect t2", Rect2(572f, 2525f, 628f, 2581f), DisplayMask.mapWindowRectToStage(rect, w, h, 2))
        assertRectClose("rect t3", Rect2(2525f, 572f, 2581f, 628f), DisplayMask.mapWindowRectToStage(rect, w, h, 3))
        // Reversed input corners normalize to the same axis-aligned stage rect.
        assertRectClose("rect reversed", Rect2(27f, 572f, 83f, 628f),
            DisplayMask.mapWindowRectToStage(628f, 83f, 572f, 27f, w, h, 1))
    }

    @Test
    fun cornerClearanceUsesRoundedCornerFormula() {
        val expectedZeroMargin = 138f * (1f - 1f / sqrt(2f))
        assertClose("formula", expectedZeroMargin, DisplayMask.cornerClearance(138f, 0f))
        assertClose("with margin", expectedZeroMargin + 21f, DisplayMask.cornerClearance(138f, 21f))
        val mask = DisplayMask.reference(1200f, 2608f, 0)
        assertClose("instance", expectedZeroMargin, mask.cornerClearance(0f))
        assertClose("instance margin", expectedZeroMargin + 7.875f, mask.cornerClearance(7.875f))
        assertEquals(0f, DisplayMask.cornerClearance(0f, 21f), 0f)
        assertEquals(0f, DisplayMask.cornerClearance(-5f, 21f), 0f)
        assertEquals(0f, DisplayMask.cornerClearance(Float.NaN, 21f), 0f)
        assertClose("non-finite margin ignored", expectedZeroMargin, DisplayMask.cornerClearance(138f, Float.NaN))
        assertClose("negative margin ignored", expectedZeroMargin, DisplayMask.cornerClearance(138f, -10f))
    }

    @Test
    fun portraitNarrowTopCenterHoleDoesNotReserveTopBand() {
        val mask = DisplayMask.reference(1200f, 2608f, 0)
        val hole = mask.holes[0]
        assertTrue("SVG hole is narrow top-center", mask.isNarrowTopCenterHole(hole, 21f))
        val insets = mask.edgeInsets(0f, 21f)
        val corner = mask.cornerClearance(0f)
        // Top equals the rounded-corner clearance only: far above the hole bottom (83px) and no
        // status-bar-like band (safe line would be 110px).
        assertClose("top corner only", corner, insets.top)
        assertTrue("no top band", insets.top < 83f)
        assertTrue("no 110px status band", insets.top < 110f)
        assertClose("left corner", corner, insets.left)
        assertClose("right corner", corner, insets.right)
        assertClose("bottom corner", corner, insets.bottom)

        val gap = mask.topCenterGap(21f)
        assertNotNull("topCenterGap", gap)
        assertRectClose("gap rect", Rect2(572f - 21f, 27f - 21f, 628f + 21f, 83f + 21f), gap!!)
        assertClose("gap left", 551f, gap.l)
        assertClose("gap right", 649f, gap.r)
    }

    @Test
    fun rotatedSideHolesUseHoleSideInsetOnly() {
        val gap = 21f
        val corner = 138f * (1f - 1f / sqrt(2f))
        val m1 = DisplayMask.reference(1200f, 2608f, 1)
        val i1 = m1.edgeInsets(0f, gap)
        assertClose("t1 left clears hole", 83f + gap, i1.left)
        assertClose("t1 top corner", corner, i1.top)
        assertClose("t1 right corner", corner, i1.right)
        assertClose("t1 bottom corner", corner, i1.bottom)
        assertNull("t1 no top center gap", m1.topCenterGap(gap))
        assertFalse("t1 side hole not narrow top-center", m1.isNarrowTopCenterHole(m1.holes[0], gap))

        val m3 = DisplayMask.reference(1200f, 2608f, 3)
        val i3 = m3.edgeInsets(0f, gap)
        assertClose("t3 right clears hole", 83f + gap, i3.right)
        assertClose("t3 left corner", corner, i3.left)
        assertClose("t3 top corner", corner, i3.top)
        assertClose("t3 bottom corner", corner, i3.bottom)
        assertNull("t3 no top center gap", m3.topCenterGap(gap))

        // Extra corner margin adds uniformly to the non-hole sides and corner bottom.
        val i1m = m1.edgeInsets(7.875f, gap)
        assertClose("t1 margin left unchanged", 104f, i1m.left)
        assertClose("t1 margin top", corner + 7.875f, i1m.top)
    }

    @Test
    fun upsideDownBottomCenterHoleUsesBottomInset() {
        val mask = DisplayMask.reference(1200f, 2608f, 2)
        val gap = 21f
        val insets = mask.edgeInsets(0f, gap)
        assertClose("bottom clears hole", 2608f - 2525f + gap, insets.bottom)
        val corner = mask.cornerClearance(0f)
        assertClose("left corner", corner, insets.left)
        assertClose("top corner", corner, insets.top)
        assertClose("right corner", corner, insets.right)
    }

    @Test
    fun wideTopCenterNotchIsNotNarrowAndReservesActualHoleSpanOnly() {
        // Emulator waterfall cutout at 1080x2400: 252x126 top-center rect (23% of width).
        val mask = DisplayMask.fromWindow(
            1080f, 2400f, 0, 0f,
            listOf(Rect2(414f, 0f, 666f, 126f)),
        )
        assertClose("fallback corner radius", 1080f * 138f / 1200f, mask.cornerRadius)
        val hole = mask.holes[0]
        assertNull("wide notch is rect only", hole.circle)
        assertFalse("wide notch not narrow", mask.isNarrowTopCenterHole(hole, 21f))
        assertNull("wide notch no top center local gap", mask.topCenterGap(21f))
        val insets = mask.edgeInsets(0f, 21f)
        assertClose("top = notch bottom + gap", 126f + 21f, insets.top)
        val corner = mask.cornerClearance(0f)
        assertClose("left corner only", corner, insets.left)
        assertClose("right corner only", corner, insets.right)
        assertClose("bottom corner only", corner, insets.bottom)

        // Tall top+bottom cutout (378x84, 35% width) is also not narrow: it uses hole edges.
        val tall = DisplayMask.fromWindow(
            1080f, 2400f, 0, 0f,
            listOf(Rect2(351f, 0f, 729f, 84f), Rect2(351f, 2316f, 729f, 2400f)),
        )
        assertEquals(2, tall.holes.size)
        assertFalse("tall top not narrow", tall.isNarrowTopCenterHole(tall.holes[0], 21f))
        val ti = tall.edgeInsets(0f, 21f)
        assertClose("tall top inset", 84f + 21f, ti.top)
        assertClose("tall bottom inset", 84f + 21f, ti.bottom)
    }

    @Test
    fun cornerPunchHolePushesSidewaysInsteadOfTopBand() {
        val topLeft = DisplayMask.fromWindow(
            1080f, 2400f, 0, 0f,
            listOf(Rect2(0f, 0f, 136f, 136f)),
        )
        val tlHole = topLeft.holes[0]
        assertNotNull("square cutout becomes circle", tlHole.circle)
        assertClose("square circle r", 68f, tlHole.circle!!.r)
        assertFalse("corner punch not narrow top-center", topLeft.isNarrowTopCenterHole(tlHole, 21f))
        val tli = topLeft.edgeInsets(0f, 21f)
        assertClose("top-left pushes left", 136f + 21f, tli.left)
        assertClose("top-left top stays corner", topLeft.cornerClearance(0f), tli.top)

        val topRight = DisplayMask.fromWindow(
            1080f, 2400f, 0, 0f,
            listOf(Rect2(944f, 0f, 1080f, 136f)),
        )
        val tri = topRight.edgeInsets(0f, 21f)
        assertClose("top-right pushes right", 136f + 21f, tri.right)
        assertClose("top-right top stays corner", topRight.cornerClearance(0f), tri.top)
    }

    @Test
    fun gamepadInsetsKeepFullScaleDesignValues() {
        val t1 = DisplayMask.reference(1200f, 2608f, 1).gamepadInsets(sideCornerPx = 24f, holeGapPx = 21f)
        assertClose("t1 left", 104f, t1.left)
        assertClose("t1 top", 0f, t1.top)
        assertClose("t1 right", 24f, t1.right)
        assertClose("t1 bottom", 0f, t1.bottom)

        val t3 = DisplayMask.reference(1200f, 2608f, 3).gamepadInsets(sideCornerPx = 24f, holeGapPx = 21f)
        assertClose("t3 left", 24f, t3.left)
        assertClose("t3 top", 0f, t3.top)
        assertClose("t3 right", 104f, t3.right)
        assertClose("t3 bottom", 0f, t3.bottom)

        val noHole = DisplayMask(2608f, 1200f, 138f, emptyList())
        val n = noHole.gamepadInsets(sideCornerPx = 24f, holeGapPx = 21f)
        assertClose("no hole left", 24f, n.left)
        assertClose("no hole top", 0f, n.top)
        assertClose("no hole right", 24f, n.right)
        assertClose("no hole bottom", 0f, n.bottom)

        // Portrait/turns 0 or 2: protect all four corners uniformly; the hole span still wins.
        val t0 = DisplayMask.reference(1200f, 2608f, 0).gamepadInsets(sideCornerPx = 24f, holeGapPx = 21f)
        val portraitCorner = DisplayMask.reference(1200f, 2608f, 0).cornerClearance(0f) + 24f
        assertClose("t0 top hole span", 83f + 21f, t0.top)
        assertClose("t0 left side corner", portraitCorner, t0.left)
        assertClose("t0 right side corner", portraitCorner, t0.right)
        assertClose("t0 bottom side corner", portraitCorner, t0.bottom)

        val t2 = DisplayMask.reference(1200f, 2608f, 2).gamepadInsets(sideCornerPx = 24f, holeGapPx = 21f)
        assertClose("t2 bottom hole span", 83f + 21f, t2.bottom)
        assertClose("t2 top side corner", portraitCorner, t2.top)
        assertClose("t2 left side corner", portraitCorner, t2.left)
        assertClose("t2 right side corner", portraitCorner, t2.right)
    }

    @Test
    fun contentEdgeInsetsSkipsNarrowTopCenterAndSideCenterHoles() {
        val gap = 21f
        val margin = 7.875f

        // turns 0: narrow top-center hole is skipped (portrait top bar gap handles it).
        val m0 = DisplayMask.reference(1200f, 2608f, 0)
        val c0 = m0.cornerClearance(0f)
        val i0 = m0.contentEdgeInsets(0f, gap)
        assertClose("t0 content left corner", c0, i0.left)
        assertClose("t0 content top corner", c0, i0.top)
        assertClose("t0 content right corner", c0, i0.right)
        assertClose("t0 content bottom corner", c0, i0.bottom)
        assertFalse("t0 hole not side-center", m0.isSideCenterHole(m0.holes[0]))

        // turns 1: left mid-edge punch-hole is skipped: no 104px side gutter.
        val m1 = DisplayMask.reference(1200f, 2608f, 1)
        assertTrue("t1 hole is side-center", m1.isSideCenterHole(m1.holes[0]))
        val i1 = m1.contentEdgeInsets(0f, gap)
        assertClose("t1 content left corner only", c0, i1.left)
        assertClose("t1 content top corner", c0, i1.top)
        assertClose("t1 content right corner", c0, i1.right)
        assertClose("t1 content bottom corner", c0, i1.bottom)
        assertTrue("t1 no hole-side strip", i1.left < 83f)
        val i1m = m1.contentEdgeInsets(margin, gap)
        val c1m = m1.cornerClearance(margin)
        assertClose("t1 margin left corner only", c1m, i1m.left)
        assertClose("t1 margin top corner only", c1m, i1m.top)
        assertClose("t1 margin right corner only", c1m, i1m.right)
        assertClose("t1 margin bottom corner only", c1m, i1m.bottom)

        // turns 3: mirrored right mid-edge punch-hole is skipped too.
        val m3 = DisplayMask.reference(1200f, 2608f, 3)
        assertTrue("t3 hole is side-center", m3.isSideCenterHole(m3.holes[0]))
        val i3 = m3.contentEdgeInsets(0f, gap)
        assertClose("t3 content left corner", c0, i3.left)
        assertClose("t3 content top corner", c0, i3.top)
        assertClose("t3 content right corner only", c0, i3.right)
        assertClose("t3 content bottom corner", c0, i3.bottom)
        assertTrue("t3 no hole-side strip", i3.right < 83f)
    }

    @Test
    fun contentEdgeInsetsKeepsOtherHoleInsets() {
        val gap = 21f
        // turns 2: upside-down bottom-center hole still gets bottom = 83 + gap.
        val m2 = DisplayMask.reference(1200f, 2608f, 2)
        val c2 = m2.cornerClearance(0f)
        val i2 = m2.contentEdgeInsets(0f, gap)
        assertClose("t2 bottom hole", 83f + gap, i2.bottom)
        assertClose("t2 left corner", c2, i2.left)
        assertClose("t2 top corner", c2, i2.top)
        assertClose("t2 right corner", c2, i2.right)
        assertFalse("t2 bottom hole not side-center", m2.isSideCenterHole(m2.holes[0]))

        // Wide top notch (emulator waterfall 252x126 at 1080x2400): top = 126 + gap.
        val wide = DisplayMask.fromWindow(1080f, 2400f, 0, 0f, listOf(Rect2(414f, 0f, 666f, 126f)))
        assertFalse("wide notch not side-center", wide.isSideCenterHole(wide.holes[0]))
        val wi = wide.contentEdgeInsets(0f, gap)
        val wc = wide.cornerClearance(0f)
        assertClose("wide notch top", 126f + gap, wi.top)
        assertClose("wide notch left corner", wc, wi.left)
        assertClose("wide notch right corner", wc, wi.right)
        assertClose("wide notch bottom corner", wc, wi.bottom)

        // Tall top+bottom cutout still reserves both edges.
        val tall = DisplayMask.fromWindow(
            1080f, 2400f, 0, 0f,
            listOf(Rect2(351f, 0f, 729f, 84f), Rect2(351f, 2316f, 729f, 2400f)),
        )
        val ti = tall.contentEdgeInsets(0f, gap)
        assertClose("tall top", 84f + gap, ti.top)
        assertClose("tall bottom", 84f + gap, ti.bottom)

        // Corner punch-hole pushes sideways instead of using a top band.
        val tl = DisplayMask.fromWindow(1080f, 2400f, 0, 0f, listOf(Rect2(0f, 0f, 136f, 136f)))
        assertFalse("top-left punch not side-center", tl.isSideCenterHole(tl.holes[0]))
        val tli = tl.contentEdgeInsets(0f, gap)
        assertClose("corner punch left", 136f + gap, tli.left)
        assertClose("corner punch top corner", tl.cornerClearance(0f), tli.top)
        val tr = DisplayMask.fromWindow(1080f, 2400f, 0, 0f, listOf(Rect2(944f, 0f, 1080f, 136f)))
        val tri = tr.contentEdgeInsets(0f, gap)
        assertClose("corner punch right", 136f + gap, tri.right)
        assertClose("corner punch top corner", tr.cornerClearance(0f), tri.top)
    }

    @Test
    fun contentEdgeInsetsSideCenterCriteriaAndDegenerateInputs() {
        val w = 2608f
        val h = 1200f
        val gap = 21f
        fun maskWith(hole: DisplayMask.Hole) = DisplayMask(w, h, 138f, listOf(hole))
        fun rectHole(r: Rect2) = DisplayMask.Hole(r, null)
        val corner = DisplayMask.cornerClearance(138f, 0f)

        // Mid-height near left edge: skipped.
        val side = maskWith(rectHole(Rect2(27f, 572f, 83f, 628f)))
        assertTrue("side hole skipped", side.isSideCenterHole(side.holes[0]))
        assertClose("side skip", corner, side.contentEdgeInsets(0f, gap).left)
        // Mirrored near right edge: skipped.
        val sideR = maskWith(rectHole(Rect2(w - 83f, 572f, w - 27f, 628f)))
        assertTrue("right side hole skipped", sideR.isSideCenterHole(sideR.holes[0]))
        assertClose("right side skip", corner, sideR.contentEdgeInsets(0f, gap).right)
        // Vertical range boundaries are inclusive: cy == 0.25H and 0.75H are skipped.
        val atQuarter = maskWith(rectHole(Rect2(27f, h * 0.25f - 28f, 83f, h * 0.25f + 28f)))
        assertTrue("cy at 0.25H skipped", atQuarter.isSideCenterHole(atQuarter.holes[0]))
        assertClose("cy at 0.25H left corner", corner, atQuarter.contentEdgeInsets(0f, gap).left)
        val atThreeQuarter = maskWith(rectHole(Rect2(27f, h * 0.75f - 28f, 83f, h * 0.75f + 28f)))
        assertTrue("cy at 0.75H skipped", atThreeQuarter.isSideCenterHole(atThreeQuarter.holes[0]))
        assertClose("cy at 0.75H left corner", corner, atThreeQuarter.contentEdgeInsets(0f, gap).left)
        // Just above 0.25H near left edge is NOT side-center: keeps the left exclusion.
        val above = maskWith(rectHole(Rect2(27f, 260f, 83f, 316f)))
        assertFalse("cy 288 not side-center", above.isSideCenterHole(above.holes[0]))
        assertClose("cy 288 left inset", 83f + gap, above.contentEdgeInsets(0f, gap).left)
        // Just below 0.75H near left edge is NOT side-center.
        val below = maskWith(rectHole(Rect2(27f, 877f, 83f, 933f)))
        assertFalse("cy 905 not side-center", below.isSideCenterHole(below.holes[0]))
        assertClose("cy 905 left inset", 83f + gap, below.contentEdgeInsets(0f, gap).left)
        // Mid-height hole away from both side edges is NOT skipped (ordinary exclusion).
        val center = maskWith(rectHole(Rect2(1250f, 572f, 1306f, 628f)))
        assertFalse("center mid-height hole not side-center", center.isSideCenterHole(center.holes[0]))
        val ci = center.contentEdgeInsets(0f, gap)
        assertClose("center hole top", 628f + gap, ci.top)
        assertClose("center hole left corner", corner, ci.left)

        // A full-height synthesized edge band (waterfall fallback) is NOT a local side-center
        // punch-hole: it must keep its left/right inset.
        val band = DisplayMask(1080f, 2400f, 0f, listOf(rectHole(Rect2(0f, 0f, 53f, 2400f))))
        assertFalse("full-height edge band not side-center", band.isSideCenterHole(band.holes[0]))
        assertClose("full-height edge band left inset", 53f + gap, band.contentEdgeInsets(0f, gap).left)

        // Non-finite/degenerate holes ignored.
        val bad = DisplayMask(w, h, 138f, listOf(
            DisplayMask.Hole(Rect2(Float.NaN, 0f, 10f, 10f), null),
            DisplayMask.Hole(Rect2(0f, 0f, 0f, 0f), null),
        ))
        assertFalse(bad.isSideCenterHole(bad.holes[0]))
        val bi = bad.contentEdgeInsets(0f, gap)
        assertClose("bad hole ignored", corner, bi.left)
        val zero = DisplayMask(0f, 0f, 0f, emptyList())
        val zi = zero.contentEdgeInsets(5f, 5f)
        assertClose("zero content inset", 0f, zi.left)
        assertClose("zero content inset top", 0f, zi.top)
        assertTrue(zi.right.isFinite() && zi.bottom.isFinite())
    }

    @Test
    fun referenceScalesAt1080x2400AndFromWindowClassifiesSquareHoles() {
        val ref = DisplayMask.reference(1080f, 2400f, 0)
        assertClose("scaled width", 1080f, ref.width)
        assertClose("scaled height", 2400f, ref.height)
        assertClose("scaled corner", 124.2f, ref.cornerRadius)
        val hole = ref.holes[0]
        val expectedCy = 55f / 2608f * 2400f
        assertClose("scaled cx", 540f, hole.circle!!.cx)
        assertClose("scaled cy", expectedCy, hole.circle!!.cy)
        assertClose("scaled r", 25.2f, hole.circle!!.r)
        assertRectClose("scaled hole rect",
            Rect2(540f - 25.2f, expectedCy - 25.2f, 540f + 25.2f, expectedCy + 25.2f), hole.rect)
        assertTrue("scaled hole still narrow top-center", ref.isNarrowTopCenterHole(hole, 21f))
        val gap = ref.topCenterGap(21f)!!
        assertClose("scaled gap l", 540f - 25.2f - 21f, gap.l)
        assertClose("scaled gap r", 540f + 25.2f + 21f, gap.r)
        assertClose("scaled top corner only", ref.cornerClearance(0f), ref.edgeInsets(0f, 21f).top)

        val square = DisplayMask.fromWindow(1200f, 2608f, 0, 50f, listOf(Rect2(572f, 27f, 628f, 83f)))
        assertClose("reported corner wins", 50f, square.cornerRadius)
        assertNotNull("56x56 square yields circle", square.holes[0].circle)

        val nearlySquare = DisplayMask.fromWindow(1200f, 2608f, 0, 0f, listOf(Rect2(100f, 100f, 156f, 158f)))
        assertNotNull("56x58 within 2px yields circle", nearlySquare.holes[0].circle)
        assertClose("nearly square circle radius", 29f, nearlySquare.holes[0].circle!!.r)

        val oblong = DisplayMask.fromWindow(1200f, 2608f, 0, 0f, listOf(Rect2(100f, 100f, 156f, 159f)))
        assertNull("56x59 beyond 2px stays rect", oblong.holes[0].circle)

        val noCutout = DisplayMask.fromWindow(1200f, 2608f, 0, 0f, emptyList())
        assertEquals(0f, noCutout.cornerRadius, 0f)
        assertTrue(noCutout.holes.isEmpty())

        // Cutout mapped through stageTurns before squaring/narrow classification.
        val mapped = DisplayMask.fromWindow(1200f, 2608f, 1, 0f, listOf(Rect2(572f, 27f, 628f, 83f)))
        assertRectClose("fromWindow t1", Rect2(27f, 572f, 83f, 628f), mapped.holes[0].rect)
        assertNotNull("fromWindow t1 circle", mapped.holes[0].circle)
    }

    @Test
    fun nonFiniteAndDegenerateInputsAreSafe() {
        val p = DisplayMask.mapWindowPointToStage(Float.NaN, 10f, 1200f, 2608f, 1)
        assertEquals(0f, p.first, 0f)
        assertEquals(0f, p.second, 0f)
        val p2 = DisplayMask.mapWindowPointToStage(10f, 10f, 0f, 2608f, 1)
        assertEquals(0f, p2.first, 0f)
        assertEquals(0f, p2.second, 0f)

        assertRectClose("non-finite rect", Rect2(0f, 0f, 0f, 0f),
            DisplayMask.mapWindowRectToStage(Float.POSITIVE_INFINITY, 0f, 10f, 10f, 1200f, 2608f, 0))
        assertRectClose("zero window rect", Rect2(0f, 0f, 0f, 0f),
            DisplayMask.mapWindowRectToStage(Rect2(0f, 0f, 10f, 10f), 0f, 2608f, 0))

        val badRef = DisplayMask.reference(Float.NaN, 2608f, 0)
        assertEquals(0f, badRef.width, 0f)
        assertTrue(badRef.holes.isEmpty())
        assertEquals(0f, DisplayMask.reference(1200f, 0f, 0).width, 0f)

        val badFrom = DisplayMask.fromWindow(1200f, 2608f, 0, 0f, listOf(Rect2(Float.NaN, 0f, 10f, 10f)))
        assertTrue("non-finite cutout ignored", badFrom.holes.isEmpty())
        assertEquals(0f, badFrom.cornerRadius, 0f)

        val degenerate = DisplayMask(1200f, 2608f, 138f, listOf(
            DisplayMask.Hole(Rect2(Float.NaN, 0f, 10f, 10f), null),
            DisplayMask.Hole(Rect2(0f, 0f, 0f, 0f), null),
        ))
        val di = degenerate.edgeInsets(Float.NaN, Float.NaN)
        assertClose("bad corner margin ignored", degenerate.cornerClearance(0f), di.left)
        assertTrue(di.left.isFinite() && di.top.isFinite() && di.right.isFinite() && di.bottom.isFinite())
        assertFalse(degenerate.isNarrowTopCenterHole(degenerate.holes[0], 21f))
        assertNull(degenerate.topCenterGap(21f))

        val zero = DisplayMask(0f, 0f, 0f, emptyList())
        val zi = zero.edgeInsets(5f, 5f)
        assertClose("zero mask left", 0f, zi.left)
        assertClose("zero mask top", 0f, zi.top)
        val zg = zero.gamepadInsets(Float.NaN, 21f)
        assertClose("non-finite side corner ignored", 0f, zg.left)
        assertClose("non-finite side corner right", 0f, zg.right)
        val topGap = DisplayMask.reference(1200f, 2608f, 0).topCenterGap(Float.NaN)
        assertNotNull("non-finite gap treated as 0", topGap)
        assertClose("0-gap l", 572f, topGap!!.l)
        assertClose("0-gap r", 628f, topGap.r)
    }
}
