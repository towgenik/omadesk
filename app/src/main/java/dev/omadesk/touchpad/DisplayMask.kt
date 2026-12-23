package dev.omadesk.touchpad

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Float inset values in logical stage pixels. */
data class InsetsF(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Pure-JVM logical-stage display mask: rounded screen corners plus physical cutout/hole regions.
 *
 * Reference SVG geometry for the 1200x2608 portrait panel:
 * - rectangular canvas 1200 x 2608 px,
 * - rounded screen corners radius [REF_CORNER] = 138 px on all four corners,
 * - circular punch-hole centered at ([REF_HOLE_CX], [REF_HOLE_CY]) = (600, 55) px with radius
 *   [REF_HOLE_R] = 28 px (bounding box x 572..628, y 27..83).
 *
 * Stage rotation convention (same as [TouchpadOrientation]): `stageTurns` is the clockwise rotation
 * of the logical stage inside the locked Activity window, and these helpers are the inverse mapping
 * from physical window coordinates to logical stage coordinates:
 * - turns 0: `(x, y)`
 * - turns 1: `(y, W - x)`            (stage W/H swapped: physical top edge becomes logical left)
 * - turns 2: `(W - x, H - y)`
 * - turns 3: `(H - y, x)`            (physical top edge becomes logical right)
 *
 * For the SVG reference at stageTurns 1 the hole lands at (55, 600) on the left edge; at turns 3
 * it lands at (2553, 600) on the right edge; at turns 2 at (600, 2553) on the bottom edge; at
 * turns 0 at (600, 55) on the top edge.
 *
 * All entry points are finite-safe: non-finite or degenerate dimensions/rects are ignored (zero
 * insets / empty holes).
 */
data class DisplayMask(
    val width: Float,
    val height: Float,
    val cornerRadius: Float,
    val holes: List<Hole>,
) {
    /**
     * A cutout/hole exclusion region in stage coordinates. [circle] is non-null when the cutout
     * bounding box is square-ish (`abs(w - h) <= 2px`) or created from the circular SVG reference;
     * wide notches keep only the rect.
     */
    data class Hole(val rect: Rect2, val circle: Circle2?)

    /** Corner-safe uniform inset for [marginPx] extra margin: R*(1 - 1/sqrt(2)) + margin. */
    fun cornerClearance(marginPx: Float): Float =
        DisplayMask.cornerClearance(cornerRadius, marginPx)

    /**
     * A narrow top-center camera cutout (portrait punch-hole) that should be avoided locally by
     * the top bar rather than turning a whole screen edge into a status-bar-like band.
     *
     * Criteria: hole center within the top 15% of the stage, horizontally centered within 8% of
     * the stage width, and hole width <= 18% of the stage width. The user's 56 px hole is 4.7%
     * of 1200 px (narrow); an emulator waterfall cutout (252/1080 = 23%) or tall notch (35%) is
     * not narrow.
     */
    fun isNarrowTopCenterHole(hole: Hole, @Suppress("UNUSED_PARAMETER") gapPx: Float): Boolean {
        if (!isFinitePositive(width) || !isFinitePositive(height)) return false
        val r = hole.rect
        if (!isFiniteRect(r)) return false
        if (r.w <= 0f || r.h <= 0f) return false
        if (r.cy >= height * TOP_CENTER_MAX_CENTER_Y_FRAC) return false
        if (abs(r.cx - width * 0.5f) > width * TOP_CENTER_CENTER_TOL_FRAC) return false
        if (r.w > width * TOP_CENTER_MAX_WIDTH_FRAC) return false
        return true
    }

    /**
     * Per-side stage insets that keep rectangular content clear of the rounded corners and every
     * hole, without reserving status-bar or gesture bands.
     *
     * Start all four sides at [cornerClearance]. For each hole choose the cheapest exclusion side
     * (left = hole.r + gap, right = width - hole.l + gap, top = hole.b + gap, bottom = height -
     * hole.t + gap), preferring left/right over top/bottom when within 4 px so a corner punch-hole
     * pushes content sideways rather than creating a top band. Narrow top-center holes are skipped
     * when [skipNarrowTopCenter] is true (handled locally around the hole by the portrait top bar).
     */
    fun edgeInsets(
        cornerMarginPx: Float,
        holeGapPx: Float,
        skipNarrowTopCenter: Boolean = true,
    ): InsetsF {
        val corner = cornerClearance(cornerMarginPx)
        if (!isFinitePositive(width) || !isFinitePositive(height)) {
            return InsetsF(corner, corner, corner, corner)
        }
        val gap = if (holeGapPx.isFinite()) holeGapPx.coerceAtLeast(0f) else 0f
        var left = corner
        var top = corner
        var right = corner
        var bottom = corner
        for (hole in holes) {
            val r = hole.rect
            if (!isFiniteRect(r) || r.w <= 0f || r.h <= 0f) continue
            if (skipNarrowTopCenter && isNarrowTopCenterHole(hole, gap)) continue
            val costLeft = r.r + gap
            val costRight = width - r.l + gap
            val costTop = r.b + gap
            val costBottom = height - r.t + gap
            val minLR = min(costLeft, costRight)
            val minTB = min(costTop, costBottom)
            if (minLR <= minTB + EDGE_SIDE_PREFERENCE_PX) {
                if (costLeft <= costRight) left = max(left, costLeft) else right = max(right, costRight)
            } else {
                if (costTop <= costBottom) top = max(top, costTop) else bottom = max(bottom, costBottom)
            }
        }
        return InsetsF(
            left = if (left.isFinite()) left else 0f,
            top = if (top.isFinite()) top else 0f,
            right = if (right.isFinite()) right else 0f,
            bottom = if (bottom.isFinite()) bottom else 0f,
        )
    }

    /**
     * True when [hole] is a mid-edge side punch-hole that should be avoided locally by the
     * surface that crosses it (gamepad hole punch, keyboard per-row shift) instead of turning a
     * whole side of the root chrome into a blank gutter.
     *
     * Criteria: hole center vertically within the middle half of the stage (`[0.25H, 0.75H]`)
     * and horizontally near the left or right edge (left edge <= 15% W or right edge >= 85% W).
     * The SVG reference at turns 1 (rect 27..83 x 572..628 on 2608x1200) and turns 3 (mirrored
     * 2525..2581) qualify; a top/bottom corner punch or wide top notch does not.
     */
    fun isSideCenterHole(hole: Hole): Boolean {
        if (!isFinitePositive(width) || !isFinitePositive(height)) return false
        val r = hole.rect
        if (!isFiniteRect(r) || r.w <= 0f || r.h <= 0f) return false
        if (r.cy < height * SIDE_CENTER_MIN_CENTER_Y_FRAC || r.cy > height * SIDE_CENTER_MAX_CENTER_Y_FRAC) {
            return false
        }
        // Only small local punch-holes are handled locally; tall/full-height synthesized edge
        // bands (e.g. a platform reporting waterfall edge insets without boundingRects) must
        // still reserve their edge inset.
        if (r.h > height * SIDE_CENTER_MAX_HEIGHT_FRAC || r.w > width * SIDE_CENTER_MAX_WIDTH_FRAC) {
            return false
        }
        return r.l <= width * SIDE_CENTER_EDGE_FRAC || r.r >= width * (1f - SIDE_CENTER_EDGE_FRAC)
    }

    /**
     * Per-side stage insets for root chrome that must not reserve global side gutters for
     * punch-holes which are handled locally by the surface crossing them.
     *
     * Starts all four sides at [cornerClearance]. Skips:
     * - narrow top-center holes (handled by the portrait top bar gap, see [topCenterGap]);
     * - mid-edge side-center holes (see [isSideCenterHole]), handled locally by the gamepad
     *   hole punch and the landscape keyboard's per-row hole avoidance.
     *
     * Every other hole uses the same cheapest-side exclusion as [edgeInsets] (wide top notches,
     * tall top+bottom cutouts, corner punch-holes, upside-down bottom holes, and synthesized
     * full-height edge bands); holes large enough to be edge bands are never skipped as
     * side-center. For the SVG reference this yields corner clearance only on all four sides at
     * turns 0, 1 and 3, and bottom = 83 + gap at turns 2.
     */
    fun contentEdgeInsets(cornerMarginPx: Float, holeGapPx: Float): InsetsF {
        val corner = cornerClearance(cornerMarginPx)
        if (!isFinitePositive(width) || !isFinitePositive(height)) {
            return InsetsF(corner, corner, corner, corner)
        }
        val gap = if (holeGapPx.isFinite()) holeGapPx.coerceAtLeast(0f) else 0f
        var left = corner
        var top = corner
        var right = corner
        var bottom = corner
        for (hole in holes) {
            val r = hole.rect
            if (!isFiniteRect(r) || r.w <= 0f || r.h <= 0f) continue
            if (isNarrowTopCenterHole(hole, gap)) continue
            if (isSideCenterHole(hole)) continue
            val costLeft = r.r + gap
            val costRight = width - r.l + gap
            val costTop = r.b + gap
            val costBottom = height - r.t + gap
            val minLR = min(costLeft, costRight)
            val minTB = min(costTop, costBottom)
            if (minLR <= minTB + EDGE_SIDE_PREFERENCE_PX) {
                if (costLeft <= costRight) left = max(left, costLeft) else right = max(right, costRight)
            } else {
                if (costTop <= costBottom) top = max(top, costTop) else bottom = max(bottom, costBottom)
            }
        }
        return InsetsF(
            left = if (left.isFinite()) left else 0f,
            top = if (top.isFinite()) top else 0f,
            right = if (right.isFinite()) right else 0f,
            bottom = if (bottom.isFinite()) bottom else 0f,
        )
    }

    /**
     * Rect (stage coordinates) spanning the first narrow top-center hole expanded by [gapPx] on
     * all sides: horizontal `[hole.l - gap, hole.r + gap]`, vertical `[hole.t - gap, hole.b +
     * gap]`. Returns null when there is no narrow top-center hole (e.g. rotated stage).
     */
    fun topCenterGap(gapPx: Float): Rect2? {
        val gap = if (gapPx.isFinite()) gapPx.coerceAtLeast(0f) else 0f
        val hole = holes.firstOrNull { isNarrowTopCenterHole(it, gap) } ?: return null
        val r = hole.rect
        return Rect2(r.l - gap, r.t - gap, r.r + gap, r.b + gap)
    }

    /**
     * Insets for the full-screen gamepad, which must preserve its full layout scale `s = min(h,
     * w/1.95)` at the 2608x1200 landscape stage. Uses the same hole exclusion as [edgeInsets]
     * with narrow top-center skipping disabled, and raises left/right to at least [sideCornerPx]
     * so the outer shoulders clear the rounded top corners. For the SVG reference at turns 1 with
     * `holeGapPx = 21` and `sideCornerPx = 24` this yields (104, 0, 24, 0); turns 3 mirrors it to
     * (24, 0, 104, 0); with no hole it yields (24, 0, 24, 0).
     */
    fun gamepadInsets(sideCornerPx: Float, holeGapPx: Float): InsetsF {
        val side = if (sideCornerPx.isFinite()) sideCornerPx.coerceAtLeast(0f) else 0f
        if (isFinitePositive(width) && isFinitePositive(height) && width < height) {
            // Portrait/turns 0 or 2 (display not in portrait-locked rotation): the corner radius
            // is large relative to the layout scale, so protect all four corners uniformly.
            val c = cornerClearance(0f) + side
            val base = copy(cornerRadius = 0f).edgeInsets(0f, holeGapPx, skipNarrowTopCenter = false)
            return InsetsF(
                left = max(base.left, c),
                top = max(base.top, c),
                right = max(base.right, c),
                bottom = max(base.bottom, c),
            )
        }
        // Landscape: hole-only exclusions, with sideCornerPx on left/right so the outer shoulders
        // clear the rounded top corners while the full play-field height stays available.
        val base = copy(cornerRadius = 0f).edgeInsets(0f, holeGapPx, skipNarrowTopCenter = false)
        return InsetsF(
            left = max(base.left, side),
            top = base.top,
            right = max(base.right, side),
            bottom = base.bottom,
        )
    }

    companion object {
        // Reference SVG (1200x2608 portrait panel).
        const val REF_WIDTH = 1200f
        const val REF_HEIGHT = 2608f
        const val REF_CORNER = 138f
        const val REF_HOLE_CX = 600f
        const val REF_HOLE_CY = 55f
        const val REF_HOLE_R = 28f
        const val REF_CORNER_FRAC_OF_SHORT_SIDE = REF_CORNER / REF_WIDTH

        private const val SQUARE_HOLE_TOLERANCE_PX = 2f
        private const val TOP_CENTER_MAX_CENTER_Y_FRAC = 0.15f
        private const val TOP_CENTER_CENTER_TOL_FRAC = 0.08f
        private const val TOP_CENTER_MAX_WIDTH_FRAC = 0.18f
        private const val SIDE_CENTER_MIN_CENTER_Y_FRAC = 0.25f
        private const val SIDE_CENTER_MAX_CENTER_Y_FRAC = 0.75f
        private const val SIDE_CENTER_EDGE_FRAC = 0.15f
        private const val SIDE_CENTER_MAX_HEIGHT_FRAC = 0.25f
        private const val SIDE_CENTER_MAX_WIDTH_FRAC = 0.25f
        private const val EDGE_SIDE_PREFERENCE_PX = 4f

        private fun normalizeTurns(turns: Int): Int = ((turns % 4) + 4) % 4

        private fun isFinitePositive(v: Float): Boolean = v.isFinite() && v > 0f

        private fun isFiniteRect(r: Rect2): Boolean =
            r.l.isFinite() && r.t.isFinite() && r.r.isFinite() && r.b.isFinite()

        /**
         * Map a physical window point (x, y) into logical stage coordinates for a stage rotated
         * clockwise by 90 * stageTurns inside the locked window (inverse of the View rotation).
         */
        fun mapWindowPointToStage(
            x: Float,
            y: Float,
            windowW: Float,
            windowH: Float,
            stageTurns: Int,
        ): Pair<Float, Float> {
            if (!x.isFinite() || !y.isFinite() || !isFinitePositive(windowW) || !isFinitePositive(windowH)) {
                return 0f to 0f
            }
            return when (normalizeTurns(stageTurns)) {
                0 -> x to y
                1 -> y to (windowW - x)
                2 -> (windowW - x) to (windowH - y)
                else -> (windowH - y) to x
            }
        }

        /**
         * Map an axis-aligned physical window rect into logical stage coordinates. The rotation
         * keeps rects axis-aligned; the result is normalized (l <= r, t <= b).
         */
        fun mapWindowRectToStage(
            l: Float,
            t: Float,
            r: Float,
            b: Float,
            windowW: Float,
            windowH: Float,
            stageTurns: Int,
        ): Rect2 {
            if (!l.isFinite() || !t.isFinite() || !r.isFinite() || !b.isFinite() ||
                !isFinitePositive(windowW) || !isFinitePositive(windowH)
            ) {
                return Rect2(0f, 0f, 0f, 0f)
            }
            val l0 = min(l, r)
            val r0 = max(l, r)
            val t0 = min(t, b)
            val b0 = max(t, b)
            val (ax, ay) = mapWindowPointToStage(l0, t0, windowW, windowH, stageTurns)
            val (bx, by) = mapWindowPointToStage(r0, b0, windowW, windowH, stageTurns)
            return Rect2(min(ax, bx), min(ay, by), max(ax, bx), max(ay, by))
        }

        fun mapWindowRectToStage(
            rect: Rect2,
            windowW: Float,
            windowH: Float,
            stageTurns: Int,
        ): Rect2 = mapWindowRectToStage(rect.l, rect.t, rect.r, rect.b, windowW, windowH, stageTurns)

        /**
         * Build the stage mask from real window insets: cutout bounding rects in window
         * coordinates, mapped into the logical stage and made circular when square-ish. The
         * corner radius is [reportedCornerRadius] when positive; otherwise, when there is a cutout,
         * it falls back to the reference SVG corner ratio of the short window side; otherwise 0.
         */
        fun fromWindow(
            windowW: Float,
            windowH: Float,
            stageTurns: Int,
            reportedCornerRadius: Float,
            cutoutRects: List<Rect2>,
        ): DisplayMask {
            if (!isFinitePositive(windowW) || !isFinitePositive(windowH)) {
                return DisplayMask(0f, 0f, 0f, emptyList())
            }
            val turns = normalizeTurns(stageTurns)
            val stageW = if (turns % 2 == 1) windowH else windowW
            val stageH = if (turns % 2 == 1) windowW else windowH
            val cleanRects = cutoutRects.filter {
                isFiniteRect(it) && abs(it.r - it.l) > 0f && abs(it.b - it.t) > 0f
            }
            val corner = when {
                reportedCornerRadius.isFinite() && reportedCornerRadius > 0f -> reportedCornerRadius
                cleanRects.isNotEmpty() -> min(windowW, windowH) * REF_CORNER_FRAC_OF_SHORT_SIDE
                else -> 0f
            }
            val holes = cleanRects.map { r ->
                val sr = mapWindowRectToStage(r, windowW, windowH, turns)
                val circle = if (abs(sr.w - sr.h) <= SQUARE_HOLE_TOLERANCE_PX) {
                    Circle2(sr.cx, sr.cy, max(sr.w, sr.h) * 0.5f)
                } else {
                    null
                }
                Hole(sr, circle)
            }
            return DisplayMask(stageW, stageH, corner, holes)
        }

        /**
         * Build the reference SVG mask normalized to a window of [windowW] x [windowH] and mapped
         * into the stage for [stageTurns]. For 1200x2608 at turns 0 this matches the SVG exactly:
         * corner radius 138, hole center (600, 55) radius 28. Other window sizes scale corner by
         * the short side and hole center/radius proportionally.
         */
        fun reference(windowW: Float, windowH: Float, stageTurns: Int): DisplayMask {
            if (!isFinitePositive(windowW) || !isFinitePositive(windowH)) {
                return DisplayMask(0f, 0f, 0f, emptyList())
            }
            val turns = normalizeTurns(stageTurns)
            val stageW = if (turns % 2 == 1) windowH else windowW
            val stageH = if (turns % 2 == 1) windowW else windowH
            val corner = min(windowW, windowH) * REF_CORNER_FRAC_OF_SHORT_SIDE
            val cx = windowW * 0.5f
            val cy = (REF_HOLE_CY / REF_HEIGHT) * windowH
            val r = (REF_HOLE_R / REF_WIDTH) * windowW
            val (scx, scy) = mapWindowPointToStage(cx, cy, windowW, windowH, turns)
            val mappedRect = mapWindowRectToStage(
                cx - r, cy - r, cx + r, cy + r,
                windowW, windowH, turns,
            )
            val hole = Hole(mappedRect, Circle2(scx, scy, r))
            return DisplayMask(stageW, stageH, corner, listOf(hole))
        }

        /** Uniform corner-safe inset: R*(1 - 1/sqrt(2)) + marginPx, or 0 for radius <= 0. */
        fun cornerClearance(cornerRadius: Float, marginPx: Float): Float {
            if (!cornerRadius.isFinite() || cornerRadius <= 0f) return 0f
            val margin = if (marginPx.isFinite()) marginPx.coerceAtLeast(0f) else 0f
            return cornerRadius * (1f - 1f / sqrt(2f)) + margin
        }
    }
}
