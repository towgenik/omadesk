package dev.omadesk.wallpaper

/**
 * Exact union coverage of the wallpaper area by the windows on top of it. The stage uses this to
 * stop animating when nothing of the wallpaper is exposed (e.g. a full-screen app).
 *
 * Windows are clipped to [area] first; overlapping and touching rectangles merge naturally. A
 * small epsilon treats float seams of a thousandth of a pixel or less as touching, so geometry
 * that tiles the screen exactly does not leave a phantom gap. An empty or inverted area is never
 * considered covered.
 */
object WallpaperCoverage {
    private const val EPS = 1e-3f

    fun covers(area: Box, windows: List<Box>): Boolean {
        if (!finite(area)) return false
        if (area.right - area.left <= EPS || area.bottom - area.top <= EPS) return false

        val clipped = ArrayList<Box>(windows.size)
        for (w in windows) {
            if (!finite(w)) continue
            val l = maxOf(w.left, area.left)
            val t = maxOf(w.top, area.top)
            val r = minOf(w.right, area.right)
            val b = minOf(w.bottom, area.bottom)
            if (r - l <= EPS || b - t <= EPS) continue
            if (l <= area.left + EPS && t <= area.top + EPS && r >= area.right - EPS && b >= area.bottom - EPS) return true
            clipped.add(Box(l, t, r, b))
        }
        if (clipped.isEmpty()) return false

        // Sweep vertical slabs between sorted x edges; inside each slab merge y intervals.
        val xs = FloatArray(2 + 2 * clipped.size)
        xs[0] = area.left
        xs[1] = area.right
        var n = 2
        for (c in clipped) {
            xs[n++] = c.left
            xs[n++] = c.right
        }
        xs.sort()
        val intervals = ArrayList<Pair<Float, Float>>(clipped.size)
        for (i in 0 until xs.size - 1) {
            val x0 = xs[i]
            val x1 = xs[i + 1]
            if (x1 - x0 <= EPS) continue
            val xm = (x0 + x1) * 0.5f
            if (xm <= area.left || xm >= area.right) continue
            intervals.clear()
            for (c in clipped) {
                if (c.left <= xm && xm <= c.right) intervals.add(c.top to c.bottom)
            }
            if (intervals.isEmpty()) return false
            intervals.sortBy { it.first }
            var reach = area.top
            for ((top, bottom) in intervals) {
                if (top > reach + EPS) return false
                if (bottom > reach) reach = bottom
                if (reach >= area.bottom - EPS) break
            }
            if (reach < area.bottom - EPS) return false
        }
        return true
    }

    private fun finite(b: Box): Boolean =
        b.left.isFinite() && b.top.isFinite() && b.right.isFinite() && b.bottom.isFinite()
}
