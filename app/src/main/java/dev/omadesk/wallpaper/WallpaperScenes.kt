package dev.omadesk.wallpaper

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * One composed theme frame: the base gradient, up to three soft radial glows and, for [LiveStyle.SHEEN],
 * the moving accent band. Reused by the painter between frames so rendering allocates nothing.
 *
 * Coordinates are normalised to the target surface; glow radii are fractions of the target WIDTH,
 * matching the legacy [dev.omadesk.wm.Wallpaper] look. Glow colours are ARGB with the legacy peak
 * alpha already applied; sheen alpha is a 0..1 multiplier whose legacy peak is about 0x1A/255.
 */
class ThemeFrame {
    var baseStart: Int = 0
    var baseEnd: Int = 0
    val glowX = FloatArray(3)
    val glowY = FloatArray(3)
    val glowRadius = FloatArray(3)
    val glowColor = IntArray(3)
    var sheenAlpha: Float = 0f
    var sheenCenterX: Float = 0f
    var sheenHalfWidth: Float = 0.225f
    var sheenAngleDeg: Float = 25f
}

/** Normalised source rectangle to sample from the photo; always inside 0..1 with the view's aspect. */
class CropRect {
    var left = 0f
    var top = 0f
    var right = 1f
    var bottom = 1f
}

/**
 * Pure, deterministic scene maths for the live wallpaper. Every output is a function of the target
 * size and the caller's time, so time can be paused, resumed, or supplied by tests without touching
 * Android. All arithmetic is done in Double and rounded once into the frame.
 */
object WallpaperScenes {
    /** Minimum spacing between animation frames: 30 fps, matching the touchpad glow loop. */
    const val FRAME_INTERVAL_MS = 33L

    /** Faintest grid dot alpha, used when animation is off. */
    const val GRID_BASE_ALPHA = 0.04f

    private const val TWO_PI = 2.0 * PI

    // Legacy static theme wallpaper (matches wm.Wallpaper.render): (x, y, radius/width, alpha, which).
    private const val LEGACY_X_A = 0.20
    private const val LEGACY_Y_A = 0.90
    private const val LEGACY_R_A = 0.55
    private const val LEGACY_ALPHA_A = 0x2E

    private const val LEGACY_X_B = 0.85
    private const val LEGACY_Y_B = 0.10
    private const val LEGACY_R_B = 0.50
    private const val LEGACY_ALPHA_B = 0x1F

    private const val LEGACY_X_C = 0.55
    private const val LEGACY_Y_C = 0.50
    private const val LEGACY_R_C = 0.40
    private const val LEGACY_ALPHA_C = 0x14

    // Drift: slow orbits of the three legacy glows around their rest positions.
    private const val DRIFT_PERIOD_A_S = 32.0
    private const val DRIFT_PERIOD_B_S = 40.0
    private const val DRIFT_PERIOD_C_S = 28.0
    private const val DRIFT_AMP_X_A = 0.07
    private const val DRIFT_AMP_Y_A = 0.05
    private const val DRIFT_AMP_R_A = 0.08
    private const val DRIFT_AMP_X_B = 0.06
    private const val DRIFT_AMP_Y_B = 0.05
    private const val DRIFT_AMP_X_C = 0.09
    private const val DRIFT_AMP_Y_C = 0.07
    private const val DRIFT_PHASE_X_C = 1.3
    private const val DRIFT_PHASE_Y_C = 0.4

    // Sheen: a soft diagonal band sweeps across in 9 s, then rests out of sight for 15 s.
    private const val SHEEN_CYCLE_S = 24.0
    private const val SHEEN_SWEEP_S = 9.0
    private const val SHEEN_START_X = -0.25
    private const val SHEEN_TRAVEL = 1.50
    private const val SHEEN_HALF_WIDTH = 0.225f
    private const val SHEEN_ANGLE_DEG = 25f
    private const val SHEEN_PEAK_ALPHA = 0x1A / 255.0

    // Grid: dot lattice breathing with a diagonal wave.
    private const val GRID_PERIOD_S = 12.0
    private const val GRID_LAMBDA_FRACTION = 0.9
    private const val GRID_WAVE_ALPHA = 0.06

    // Photo drift: work inside a 1.06x cover pre-crop so the slow zoom and pan never expose an edge.
    private const val PHOTO_PRE_CROP = 1.06
    private const val PHOTO_ZOOM_AMPLITUDE = 0.025
    private const val PHOTO_ZOOM_PERIOD_S = 36.0
    private const val PHOTO_PAN_X = 0.012
    private const val PHOTO_PAN_Y = 0.010
    private const val PHOTO_PAN_X_PERIOD_S = 44.0
    private const val PHOTO_PAN_Y_PERIOD_S = 52.0

    /**
     * Fills [out] with the frame for [style], [palette] and [timeMs].
     *
     * With [live] off the output is always the legacy static wallpaper (base gradient + the three
     * legacy glows, no style extras) regardless of [style], [timeMs] or [animate]. With [live] on
     * and [animate] off, each style returns its still fallback: legacy anchors for all three themes
     * (so Drift at rest equals the legacy wallpaper), no sheen band for Sheen, and Grid dots at
     * [GRID_BASE_ALPHA] (the painter reads [gridAlphaAt] separately).
     */
    fun compose(
        style: LiveStyle,
        palette: WallpaperPalette,
        timeMs: Long,
        live: Boolean,
        animate: Boolean,
        out: ThemeFrame,
    ) {
        out.baseStart = palette.bg
        out.baseEnd = palette.code
        resetSheen(out)
        legacyGlows(palette, out)
        if (!live || !animate) return
        when (style) {
            LiveStyle.DRIFT -> drift(palette, timeMs, out)
            LiveStyle.SHEEN -> sheen(timeMs, out)
            LiveStyle.GRID -> Unit // Static base/glows; the painter draws dots from gridAlphaAt.
        }
    }

    /**
     * Alpha for a grid dot centred at ([xPx], [yPx]) on a surface of [widthPx] pixels. With animation
     * on the lattice breathes between [GRID_BASE_ALPHA] and 0.10 with a 12 s diagonal wave; with it
     * off, or for an unusable width/coordinate, every dot sits at [GRID_BASE_ALPHA].
     */
    fun gridAlphaAt(xPx: Float, yPx: Float, widthPx: Float, timeMs: Long, animate: Boolean): Float {
        if (!animate || !(widthPx > 0f) || !widthPx.isFinite() || !xPx.isFinite() || !yPx.isFinite()) {
            return GRID_BASE_ALPHA
        }
        val t = positiveMod(timeMs / 1000.0, GRID_PERIOD_S)
        val lambda = GRID_LAMBDA_FRACTION * widthPx.toDouble()
        val phase = TWO_PI * (t / GRID_PERIOD_S - (xPx.toDouble() + yPx.toDouble()) / lambda)
        val alpha = (GRID_BASE_ALPHA.toDouble() + GRID_WAVE_ALPHA * (0.5 + 0.5 * sin(phase))).toFloat()
        return alpha.coerceIn(GRID_BASE_ALPHA, (GRID_BASE_ALPHA.toDouble() + GRID_WAVE_ALPHA).toFloat())
    }

    /**
     * Normalised source rectangle of the user's photo to draw into a `viewW x viewH` viewport,
     * always matching the viewport aspect and staying inside the source.
     *
     * [animate] off gives the exact centred cover crop used by the static wallpaper renderer.
     * [animate] on samples inside a centred 1.06x cover pre-crop: the window is
     * `cover / (1.06 * zoom)` with a 36 s gentle zoom (1.00..1.05) and a slow Lissajous pan of up to
     * 1.2% of the view width and 1.0% of its height (periods 44 s and 52 s); the travel stays within
     * the pre-crop slack, and the result is clamped so no edge can ever be exposed.
     *
     * Any non-positive dimension yields the full `[0, 0, 1, 1]` rect.
     */
    fun photoCrop(
        srcW: Int,
        srcH: Int,
        viewW: Int,
        viewH: Int,
        timeMs: Long,
        animate: Boolean,
        out: CropRect,
    ) {
        if (srcW <= 0 || srcH <= 0 || viewW <= 0 || viewH <= 0) {
            out.left = 0f
            out.top = 0f
            out.right = 1f
            out.bottom = 1f
            return
        }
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

        if (!animate) {
            val nw = coverW / sw
            val nh = coverH / sh
            val left = (1.0 - nw) * 0.5
            val top = (1.0 - nh) * 0.5
            writeRect(out, left, top, nw, nh)
            return
        }

        val t = timeMs / 1000.0
        val zoom = 1.0 + PHOTO_ZOOM_AMPLITUDE * (1.0 - cos(TWO_PI * t / PHOTO_ZOOM_PERIOD_S))
        val scale = PHOTO_PRE_CROP * zoom
        val nw = coverW / scale / sw
        val nh = coverH / scale / sh
        val panX = PHOTO_PAN_X * nw * sin(TWO_PI * t / PHOTO_PAN_X_PERIOD_S)
        val panY = PHOTO_PAN_Y * nh * sin(TWO_PI * t / PHOTO_PAN_Y_PERIOD_S)
        val maxLeft = (1.0 - nw).coerceAtLeast(0.0)
        val maxTop = (1.0 - nh).coerceAtLeast(0.0)
        val left = (0.5 - nw * 0.5 + panX).coerceIn(0.0, maxLeft)
        val top = (0.5 - nh * 0.5 + panY).coerceIn(0.0, maxTop)
        writeRect(out, left, top, nw, nh)
    }

    /**
     * Writes a Double normalised rect as floats inside [0, 1]. Bounds are rounded outwards: when a
     * normalised edge falls between two floats the rect grows to the enclosing floats instead of
     * collapsing. That keeps the crop non-empty for extreme aspects (a float rect centred near 0.5
     * cannot be narrower than one ulp) while staying clamped inside the source and view bounds.
     */
    private fun writeRect(out: CropRect, left: Double, top: Double, nw: Double, nh: Double) {
        val w = nw.coerceIn(0.0, 1.0)
        val h = nh.coerceIn(0.0, 1.0)
        val maxLeft = (1.0 - w).coerceAtLeast(0.0)
        val maxTop = (1.0 - h).coerceAtLeast(0.0)
        val lD = if (left.isFinite()) left.coerceIn(0.0, maxLeft) else 0.0
        val tD = if (top.isFinite()) top.coerceIn(0.0, maxTop) else 0.0
        val rD = (lD + w).coerceAtMost(1.0)
        val bD = (tD + h).coerceAtMost(1.0)

        var l = floorToFloat(lD)
        var t = floorToFloat(tD)
        var r = ceilToFloat(rD)
        var b = ceilToFloat(bD)
        // Outward rounding keeps l <= r; guard anyway so a positive crop can never become empty.
        if (w > 0.0 && r <= l) r = Math.nextUp(l)
        if (h > 0.0 && b <= t) b = Math.nextUp(t)

        l = l.coerceIn(0f, 1f)
        r = r.coerceIn(l, 1f)
        t = t.coerceIn(0f, 1f)
        b = b.coerceIn(t, 1f)
        out.left = l
        out.top = t
        out.right = r
        out.bottom = b
    }

    private fun floorToFloat(v: Double): Float {
        val f = v.toFloat()
        return if (f.toDouble() > v) Math.nextDown(f) else f
    }

    private fun ceilToFloat(v: Double): Float {
        val f = v.toFloat()
        return if (f.toDouble() < v) Math.nextUp(f) else f
    }

    private fun resetSheen(out: ThemeFrame) {
        out.sheenAlpha = 0f
        out.sheenCenterX = 0f
        out.sheenHalfWidth = SHEEN_HALF_WIDTH
        out.sheenAngleDeg = SHEEN_ANGLE_DEG
    }

    private fun legacyGlows(palette: WallpaperPalette, out: ThemeFrame) {
        out.glowX[0] = LEGACY_X_A.toFloat()
        out.glowY[0] = LEGACY_Y_A.toFloat()
        out.glowRadius[0] = LEGACY_R_A.toFloat()
        out.glowColor[0] = tint(palette.accent, LEGACY_ALPHA_A)

        out.glowX[1] = LEGACY_X_B.toFloat()
        out.glowY[1] = LEGACY_Y_B.toFloat()
        out.glowRadius[1] = LEGACY_R_B.toFloat()
        out.glowColor[1] = tint(palette.ok, LEGACY_ALPHA_B)

        out.glowX[2] = LEGACY_X_C.toFloat()
        out.glowY[2] = LEGACY_Y_C.toFloat()
        out.glowRadius[2] = LEGACY_R_C.toFloat()
        out.glowColor[2] = tint(palette.accent, LEGACY_ALPHA_C)
    }

    /** Drift: legacy anchors at t=0, then slow periodic orbits with the legacy alphas unchanged. */
    private fun drift(palette: WallpaperPalette, timeMs: Long, out: ThemeFrame) {
        val t = timeMs / 1000.0
        val a32 = TWO_PI * t / DRIFT_PERIOD_A_S
        val a40 = TWO_PI * t / DRIFT_PERIOD_B_S
        val a28 = TWO_PI * t / DRIFT_PERIOD_C_S

        out.glowX[0] = (LEGACY_X_A + DRIFT_AMP_X_A * sin(a32)).toFloat()
        out.glowY[0] = (LEGACY_Y_A + DRIFT_AMP_Y_A * (cos(a32) - 1.0)).toFloat()
        out.glowRadius[0] = (LEGACY_R_A * (1.0 + DRIFT_AMP_R_A * sin(a40))).toFloat()
        out.glowColor[0] = tint(palette.accent, LEGACY_ALPHA_A)

        out.glowX[1] = (LEGACY_X_B + DRIFT_AMP_X_B * (cos(a40) - 1.0)).toFloat()
        out.glowY[1] = (LEGACY_Y_B + DRIFT_AMP_Y_B * sin(a40)).toFloat()
        out.glowRadius[1] = LEGACY_R_B.toFloat()
        out.glowColor[1] = tint(palette.ok, LEGACY_ALPHA_B)

        out.glowX[2] = (LEGACY_X_C + DRIFT_AMP_X_C * (sin(a28 + DRIFT_PHASE_X_C) - sin(DRIFT_PHASE_X_C))).toFloat()
        out.glowY[2] = (LEGACY_Y_C + DRIFT_AMP_Y_C * (cos(a28 + DRIFT_PHASE_Y_C) - cos(DRIFT_PHASE_Y_C))).toFloat()
        out.glowRadius[2] = LEGACY_R_C.toFloat()
        out.glowColor[2] = tint(palette.accent, LEGACY_ALPHA_C)
    }

    /** Sheen: one soft band crosses in the first 9 s of every 24 s cycle, then rests off-screen. */
    private fun sheen(timeMs: Long, out: ThemeFrame) {
        val cycle = positiveMod(timeMs / 1000.0, SHEEN_CYCLE_S)
        if (cycle >= SHEEN_SWEEP_S) {
            out.sheenAlpha = 0f
            out.sheenCenterX = SHEEN_START_X.toFloat()
            return
        }
        val p = cycle / SHEEN_SWEEP_S
        val eased = p * p * (3.0 - 2.0 * p)
        val envelope = sin(PI * p).coerceAtLeast(0.0)
        out.sheenCenterX = (SHEEN_START_X + SHEEN_TRAVEL * eased).toFloat()
        out.sheenAlpha = (envelope * SHEEN_PEAK_ALPHA).toFloat()
        out.sheenHalfWidth = SHEEN_HALF_WIDTH
        out.sheenAngleDeg = SHEEN_ANGLE_DEG
    }

    private fun tint(color: Int, alpha: Int): Int = (alpha shl 24) or (color and 0x00FFFFFF)

    private fun positiveMod(value: Double, period: Double): Double {
        val r = value % period
        return if (r < 0.0) r + period else r
    }
}
