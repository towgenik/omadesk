package dev.omadesk.wm

import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A rectangle in screen pixels. Kept free of Android types so the layout maths runs (and is tested)
 * on the JVM.
 */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/** How a workspace arranges its tiled windows. The index is what gets persisted. */
enum class LayoutKind(val label: String) {
    MasterStack("Master"),
    Grid("Grid"),
    Monocle("Monocle"),
    Floating("Floating"),
    Dwindle("Dwindle"),
    ;

    companion object {
        fun of(index: Int): LayoutKind = entries[index.coerceIn(0, entries.size - 1)]
        fun next(current: LayoutKind, back: Boolean = false): LayoutKind =
            entries[(current.ordinal + if (back) -1 else 1).mod(entries.size)]
    }
}

/**
 * Pure geometry for a tiled workspace: given the area and the windows, where each window goes.
 *
 * The order matters: the first [masterCount] windows are masters (the left column in
 * [LayoutKind.MasterStack]) and the rest stack beside them. Gaps are applied around the whole area
 * and between cells, so adjacent windows never touch.
 */
object LayoutEngine {
    fun layout(
        kind: LayoutKind,
        area: Box,
        count: Int,
        ratio: Float = 0.5f,
        masterCount: Int = 1,
        gap: Int = 0,
        outerGap: Int = gap,
        maxWidths: List<Int> = emptyList(),
    ): List<Box> {
        if (count <= 0 || area.width <= 0 || area.height <= 0) return emptyList()
        val g = gap.coerceAtLeast(0)
        val o = outerGap.coerceAtLeast(0)
        val usable = Box(area.left + o, area.top + o, area.right - o, area.bottom - o)
        if (usable.width <= 0 || usable.height <= 0) return emptyList()
        val caps = IntArray(count) { i -> maxWidths.getOrElse(i) { 0 }.coerceAtLeast(0) }
        return when (kind) {
            LayoutKind.Floating -> emptyList()
            LayoutKind.Monocle -> List(count) { i -> usable.clampCenterW(caps[i]) }
            LayoutKind.Grid -> grid(usable, count, g, caps)
            LayoutKind.MasterStack -> masterStack(usable, count, ratio, masterCount, g, caps)
            LayoutKind.Dwindle -> dwindle(usable, count, ratio, g, caps)
        }
    }

    private fun masterStack(a: Box, n: Int, ratio: Float, masters: Int, g: Int, caps: IntArray): List<Box> {
        val m = masters.coerceIn(1, n)
        val stack = n - m
        if (stack == 0) {
            val h = (a.height - g * (m - 1)) / m
            return List(m) { i -> Box(a.left, a.top + i * (h + g), a.right, a.top + i * (h + g) + h).fit(a).clampCenterW(caps[i]) }
        }
        val desiredMaster = ((a.width - g) * ratio.coerceIn(0.2f, 0.8f)).roundToInt()
            .coerceIn(1, (a.width - g - 1).coerceAtLeast(1))
        val masterColMax = if ((0 until m).all { caps[it] > 0 }) (0 until m).maxOf { caps[it] } else 0
        val stackColMax = if ((m until n).all { caps[it] > 0 }) (m until n).maxOf { caps[it] } else 0
        val maxAvailCol = (a.width - g - 1).coerceAtLeast(1)
        val (startX, masterWidth, stackWidth) = when {
            masterColMax in 1 until desiredMaster && stackColMax == 0 -> {
                val mw = masterColMax.coerceIn(1, maxAvailCol)
                Triple(a.left, mw, (a.width - g - mw).coerceAtLeast(0))
            }
            stackColMax in 1 until (a.width - g - desiredMaster) && masterColMax == 0 -> {
                val sw = stackColMax.coerceIn(1, maxAvailCol)
                Triple(a.left, (a.width - g - sw).coerceAtLeast(1), sw)
            }
            masterColMax > 0 && stackColMax > 0 && masterColMax + g + stackColMax < a.width -> {
                val total = masterColMax + g + stackColMax
                Triple(a.left + (a.width - total) / 2, masterColMax, stackColMax)
            }
            else -> Triple(a.left, desiredMaster, a.width - g - desiredMaster)
        }
        val masterHeight = (a.height - g * (m - 1)) / m
        val stackHeight = (a.height - g * (stack - 1)) / stack
        return buildList {
            for (i in 0 until m) {
                val top = a.top + i * (masterHeight + g)
                add(Box(startX, top, startX + masterWidth, top + masterHeight).fit(a).clampCenterW(caps[i]))
            }
            for (j in 0 until stack) {
                val top = a.top + j * (stackHeight + g)
                val sx = startX + masterWidth + g
                add(Box(sx, top, sx + stackWidth, top + stackHeight).fit(a).clampCenterW(caps[m + j]))
            }
        }
    }

    /** Hyprland's default: each new window splits the largest cell in half (or [ratio]), along its longer side. */
    private fun dwindle(a: Box, n: Int, ratio: Float, g: Int, caps: IntArray): List<Box> {
        val rClamped = ratio.coerceIn(0.2f, 0.8f)
        val cells = ArrayList<Box>()
        cells.add(a)
        for (i in 1 until n) {
            // Hyprland's dwindle splits the newest window, alternating along the longer side.
            val at = cells.size - 1
            val r = cells[at]
            val (keep, fresh) = if (r.width >= r.height) {
                val avail = (r.width - g).coerceAtLeast(0)
                val split = if (ratio == 0.5f) avail / 2 else (avail * rClamped).roundToInt().coerceIn(0, avail)
                val mwKeep = caps[at]
                val mwFresh = if (i == n - 1) caps[i] else 0
                when {
                    mwKeep in 1 until split && mwFresh == 0 -> {
                        val w = mwKeep.coerceIn(0, avail)
                        Box(r.left, r.top, r.left + w, r.bottom) to Box(r.left + w + g, r.top, r.right, r.bottom)
                    }
                    mwFresh in 1 until (avail - split) && mwKeep == 0 -> {
                        val fw = mwFresh.coerceIn(0, avail)
                        val w = (avail - fw).coerceAtLeast(0)
                        Box(r.left, r.top, r.left + w, r.bottom) to Box(r.left + w + g, r.top, r.right, r.bottom)
                    }
                    mwKeep > 0 && mwFresh > 0 && mwKeep + g + mwFresh < r.width -> {
                        val total = mwKeep + g + mwFresh
                        val startX = r.left + (r.width - total) / 2
                        Box(startX, r.top, startX + mwKeep, r.bottom) to Box(startX + mwKeep + g, r.top, startX + total, r.bottom)
                    }
                    else -> Box(r.left, r.top, r.left + split, r.bottom) to Box(r.left + split + g, r.top, r.right, r.bottom)
                }
            } else {
                val availH = (r.height - g).coerceAtLeast(0)
                val h = if (ratio == 0.5f) availH / 2 else (availH * rClamped).roundToInt().coerceIn(0, availH)
                Box(r.left, r.top, r.right, r.top + h) to Box(r.left, r.top + h + g, r.right, r.bottom)
            }
            cells[at] = keep.fit(r)
            cells.add(fresh.fit(r))
        }
        return cells.mapIndexed { idx, box -> box.clampCenterW(caps[idx]) }
    }

    private fun grid(a: Box, n: Int, g: Int, caps: IntArray): List<Box> {
        val cols = ceil(sqrt(n.toDouble())).toInt().coerceAtLeast(1)
        val rows = ceil(n.toDouble() / cols).toInt().coerceAtLeast(1)
        val colMax = IntArray(cols) { c ->
            val colIndices = (0 until n).filter { it % cols == c }
            if (colIndices.isNotEmpty() && colIndices.all { caps[it] > 0 }) colIndices.maxOf { caps[it] } else 0
        }
        val availW = (a.width - g * (cols - 1)).coerceAtLeast(0)
        val colW = IntArray(cols)
        val fixed = BooleanArray(cols)
        var remW = availW
        var remCount = cols
        while (remCount > 0) {
            val share = (remW / remCount).coerceAtLeast(0)
            val toFix = (0 until cols).filter { !fixed[it] && colMax[it] in 1 until share }
            if (toFix.isEmpty()) {
                for (c in 0 until cols) if (!fixed[c]) colW[c] = share
                break
            }
            for (c in toFix) {
                fixed[c] = true
                colW[c] = colMax[c]
                remW = (remW - colMax[c]).coerceAtLeast(0)
                remCount--
            }
        }
        val totalUsed = colW.sum() + g * (cols - 1)
        val startX = if (totalUsed < a.width && fixed.all { it }) a.left + (a.width - totalUsed) / 2 else a.left
        val colLeft = IntArray(cols)
        var x = startX
        for (c in 0 until cols) {
            colLeft[c] = x
            x += colW[c] + g
        }
        val h = ((a.height - g * (rows - 1)) / rows).coerceAtLeast(0)
        return List(n) { i ->
            val c = i % cols
            val r = i / cols
            val top = a.top + r * (h + g)
            Box(colLeft[c], top, colLeft[c] + colW[c], top + h).fit(a).clampCenterW(caps[i])
        }
    }

    /** Center [this] horizontally within itself if [maxW] > 0 and narrower than its current width. */
    private fun Box.clampCenterW(maxW: Int): Box {
        if (maxW <= 0 || width <= maxW) return this
        val l = left + (width - maxW) / 2
        return Box(l, top, l + maxW, bottom)
    }

    /**
     * Where an app's content sits when its declared minimum is larger than the tile it got: the
     * minimum, centred, clipped to the tile. A dimension the tile cannot hold is the tile itself.
     */
    fun letterbox(tile: Box, minW: Int, minH: Int): Box {
        val w = minW.coerceAtMost(tile.width).coerceAtLeast(0)
        val h = minH.coerceAtMost(tile.height).coerceAtLeast(0)
        val l = tile.left + (tile.width - w) / 2
        val t = tile.top + (tile.height - h) / 2
        return Box(l, t, l + w, t + h)
    }

    /**
     * The same rect clipped to [a], so a window count or gap the area cannot hold still gives
     * non-inverted boxes inside it instead of negative sizes.
     */
    private fun Box.fit(a: Box): Box {
        val l = left.coerceIn(a.left, a.right)
        val t = top.coerceIn(a.top, a.bottom)
        return Box(l, t, right.coerceIn(l, a.right), bottom.coerceIn(t, a.bottom))
    }
}
