package dev.omadesk.touchpad

import dev.omadesk.wm.*

import dev.omadesk.config.Chord
import dev.omadesk.ui.C
import dev.omadesk.wm.Desk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.graphics.toArgb

/**
 * Canonical 16.0u ANSI 65% mechanical keyboard model with true staggered rows and an inverted-T
 * arrow cluster, kept free of View state so layout geometry is unit-tested on the JVM.
 */
object Ansi65Layout {
    enum class KeyKind { ALPHA, MOD, ACCENT }

    data class KeySpec(
        val label: String,
        val code: Int,
        val shiftLabel: String = "",
        val fnLabel: String? = null,
        val fnCode: Int? = null,
        val fnShift: Boolean = false,
        val weight: Float = 1f,
        val kind: KeyKind = KeyKind.ALPHA,
        val repeatable: Boolean = false,
        val modBit: Int = 0,
        val isFn: Boolean = false,
        val isCaps: Boolean = false,
        val showPopup: Boolean = true,
    ) {
        val isModifier get() = modBit != 0 || isFn || isCaps
        val upperLabel: String = if (label.length == 1 && label[0] in 'a'..'z') label.uppercase() else label
    }

    private fun letter(ch: Char): KeySpec =
        KeySpec(label = ch.lowercaseChar().toString(), code = KeyEvent.KEYCODE_A + (ch.lowercaseChar() - 'a'))

    val rows: List<List<KeySpec>> = listOf(
        // Row 1 (16.0u): Esc (1.0), 1..= (12x1.0), Bksp (2.0), Del (1.0)
        listOf(
            KeySpec("Esc", KeyEvent.KEYCODE_ESCAPE, fnLabel = "`", fnCode = KeyEvent.KEYCODE_GRAVE, weight = 1.0f, kind = KeyKind.MOD, showPopup = false),
            KeySpec("1", KeyEvent.KEYCODE_1, "!", fnLabel = "F1", fnCode = KeyEvent.KEYCODE_F1),
            KeySpec("2", KeyEvent.KEYCODE_2, "@", fnLabel = "F2", fnCode = KeyEvent.KEYCODE_F2),
            KeySpec("3", KeyEvent.KEYCODE_3, "#", fnLabel = "F3", fnCode = KeyEvent.KEYCODE_F3),
            KeySpec("4", KeyEvent.KEYCODE_4, "$", fnLabel = "F4", fnCode = KeyEvent.KEYCODE_F4),
            KeySpec("5", KeyEvent.KEYCODE_5, "%", fnLabel = "F5", fnCode = KeyEvent.KEYCODE_F5),
            KeySpec("6", KeyEvent.KEYCODE_6, "^", fnLabel = "F6", fnCode = KeyEvent.KEYCODE_F6),
            KeySpec("7", KeyEvent.KEYCODE_7, "&", fnLabel = "F7", fnCode = KeyEvent.KEYCODE_F7),
            KeySpec("8", KeyEvent.KEYCODE_8, "*", fnLabel = "F8", fnCode = KeyEvent.KEYCODE_F8),
            KeySpec("9", KeyEvent.KEYCODE_9, "(", fnLabel = "F9", fnCode = KeyEvent.KEYCODE_F9),
            KeySpec("0", KeyEvent.KEYCODE_0, ")", fnLabel = "F10", fnCode = KeyEvent.KEYCODE_F10),
            KeySpec("-", KeyEvent.KEYCODE_MINUS, "_", fnLabel = "F11", fnCode = KeyEvent.KEYCODE_F11),
            KeySpec("=", KeyEvent.KEYCODE_EQUALS, "+", fnLabel = "F12", fnCode = KeyEvent.KEYCODE_F12),
            KeySpec("⌫", KeyEvent.KEYCODE_DEL, weight = 2.0f, kind = KeyKind.MOD, repeatable = true, showPopup = false),
            KeySpec("Del", KeyEvent.KEYCODE_FORWARD_DEL, fnLabel = "~", fnCode = KeyEvent.KEYCODE_GRAVE, fnShift = true, weight = 1.0f, kind = KeyKind.MOD, repeatable = true, showPopup = false),
        ),
        // Row 2 (16.0u): Tab (1.5 -> Q starts at +0.5u), Q..P (10), [ ], \ (1.5), PgUp (1.0)
        listOf(
            KeySpec("Tab", KeyEvent.KEYCODE_TAB, weight = 1.5f, kind = KeyKind.MOD, showPopup = false),
            letter('q'),
            letter('w'),
            letter('e'),
            letter('r'),
            letter('t'),
            letter('y'),
            letter('u'),
            letter('i'),
            letter('o'),
            letter('p'),
            KeySpec("[", KeyEvent.KEYCODE_LEFT_BRACKET, "{"),
            KeySpec("]", KeyEvent.KEYCODE_RIGHT_BRACKET, "}"),
            KeySpec("\\", KeyEvent.KEYCODE_BACKSLASH, "|", weight = 1.5f),
            KeySpec("PgUp", KeyEvent.KEYCODE_PAGE_UP, weight = 1.0f, kind = KeyKind.MOD, repeatable = true, showPopup = false),
        ),
        // Row 3 (16.0u): Caps (1.75 -> A starts at +0.25u vs Q), A..L (9), ; ', Enter (2.25), PgDn (1.0)
        listOf(
            KeySpec("Caps", 0, weight = 1.75f, kind = KeyKind.MOD, isCaps = true, showPopup = false),
            letter('a'),
            letter('s'),
            letter('d'),
            letter('f'),
            letter('g'),
            letter('h'),
            letter('j'),
            letter('k'),
            letter('l'),
            KeySpec(";", KeyEvent.KEYCODE_SEMICOLON, ":"),
            KeySpec("'", KeyEvent.KEYCODE_APOSTROPHE, "\""),
            KeySpec("⏎", KeyEvent.KEYCODE_ENTER, weight = 2.25f, kind = KeyKind.ACCENT, showPopup = false),
            KeySpec("PgDn", KeyEvent.KEYCODE_PAGE_DOWN, weight = 1.0f, kind = KeyKind.MOD, repeatable = true, showPopup = false),
        ),
        // Row 4 (16.0u): LShift (2.25 -> Z starts at +0.5u vs A), Z..M (7), , . /, RShift (1.75), Up (1.0 @ 14..15u), End (1.0)
        listOf(
            KeySpec("⇧", 0, weight = 2.25f, kind = KeyKind.MOD, modBit = KeyEvent.META_SHIFT_ON, showPopup = false),
            letter('z'),
            letter('x'),
            letter('c'),
            letter('v'),
            letter('b'),
            letter('n'),
            letter('m'),
            KeySpec(",", KeyEvent.KEYCODE_COMMA, "<"),
            KeySpec(".", KeyEvent.KEYCODE_PERIOD, ">"),
            KeySpec("/", KeyEvent.KEYCODE_SLASH, "?"),
            KeySpec("⇧", 0, weight = 1.75f, kind = KeyKind.MOD, modBit = KeyEvent.META_SHIFT_ON, showPopup = false),
            KeySpec("↑", KeyEvent.KEYCODE_DPAD_UP, weight = 1.0f, kind = KeyKind.MOD, repeatable = true, showPopup = false),
            KeySpec("End", KeyEvent.KEYCODE_MOVE_END, weight = 1.0f, kind = KeyKind.MOD, showPopup = false),
        ),
        // Row 5 (16.0u): Ctrl (1.25), Sup (1.25), Alt (1.25), Space (6.25), Alt (1.0), Fn (1.0), Home (1.0), Left/Down(@14..15u)/Right
        listOf(
            KeySpec("Ctrl", 0, weight = 1.25f, kind = KeyKind.MOD, modBit = KeyEvent.META_CTRL_ON, showPopup = false),
            KeySpec("Sup", 0, weight = 1.25f, kind = KeyKind.MOD, modBit = KeyEvent.META_META_ON, showPopup = false),
            KeySpec("Alt", 0, weight = 1.25f, kind = KeyKind.MOD, modBit = KeyEvent.META_ALT_ON, showPopup = false),
            KeySpec("Space", KeyEvent.KEYCODE_SPACE, weight = 6.25f, kind = KeyKind.ALPHA, repeatable = true, showPopup = false),
            KeySpec("Alt", 0, weight = 1.0f, kind = KeyKind.MOD, modBit = KeyEvent.META_ALT_ON, showPopup = false),
            KeySpec("Fn", 0, weight = 1.0f, kind = KeyKind.MOD, isFn = true, showPopup = false),
            KeySpec("Home", KeyEvent.KEYCODE_MOVE_HOME, weight = 1.0f, kind = KeyKind.MOD, showPopup = false),
            KeySpec("←", KeyEvent.KEYCODE_DPAD_LEFT, weight = 1.0f, kind = KeyKind.MOD, repeatable = true, showPopup = false),
            KeySpec("↓", KeyEvent.KEYCODE_DPAD_DOWN, weight = 1.0f, kind = KeyKind.MOD, repeatable = true, showPopup = false),
            KeySpec("→", KeyEvent.KEYCODE_DPAD_RIGHT, weight = 1.0f, kind = KeyKind.MOD, repeatable = true, showPopup = false),
        ),
    )

    /** Compute horizontal `[startU, endU]` span in keyboard units for each key on [rowIndex]. */
    fun unitSpans(rowIndex: Int): List<Pair<Float, Float>> {
        var u = 0f
        return rows[rowIndex].map { spec ->
            val start = u
            u += spec.weight
            start to u
        }
    }

    /** Primary label shown on a keycap and its magnified popup for the active modifier state. */
    fun displayLabel(spec: KeySpec, shiftActive: Boolean, fnActive: Boolean, capsLock: Boolean): String = when {
        fnActive && spec.fnLabel != null -> spec.fnLabel
        spec.isCaps && capsLock -> "⇪"
        spec.modBit == KeyEvent.META_SHIFT_ON && capsLock -> "⇪"
        shiftActive && spec.shiftLabel.isNotEmpty() -> spec.shiftLabel
        (shiftActive xor capsLock) && spec.label.length == 1 && spec.label[0] in 'a'..'z' -> spec.upperLabel
        else -> spec.label
    }

    /** Secondary top-right sub-label shown on dual-legend keys (swaps with [displayLabel] under Shift). */
    fun subLabel(spec: KeySpec, shiftActive: Boolean, fnActive: Boolean): String = when {
        spec.shiftLabel.isEmpty() || (fnActive && spec.fnLabel != null) -> ""
        shiftActive -> spec.label
        else -> spec.shiftLabel
    }
}

/**
 * Pure popup/grid geometry shared by [LandscapeKeyboard], [KeyPopupOverlay], and JVM tests. By
 * default rows fill the full keyboard height with no reserved top band; the stage overlay lets
 * top-row popups render above the keyboard view within the stage. The optional [grid]
 * `reserveTopBand` mode is only a fallback for drawing popups inside the keyboard view itself.
 */
object KeyboardGeometry {
    const val POPUP_WIDTH_SCALE = 1.2f
    const val POPUP_MIN_WIDTH_DP = 28f
    const val POPUP_HEIGHT_RATIO = 0.72f
    const val POPUP_MARGIN_DP = 2f
    const val POPUP_GAP_DP = 4f

    data class Grid(val topInset: Float, val rowHeight: Float, val popupHeight: Float)

    data class Popup(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    fun grid(
        height: Float,
        density: Float,
        rowCount: Int,
        reserveTopBand: Boolean = false,
    ): Grid {
        val rows = rowCount.coerceAtLeast(1)
        if (!reserveTopBand) {
            val rowH = (height / rows).coerceAtLeast(0f)
            val ph = rowH * POPUP_HEIGHT_RATIO
            return Grid(0f, rowH, ph)
        }
        val margin = POPUP_MARGIN_DP * density
        val gap = POPUP_GAP_DP * density
        val usable = (height - margin - gap).coerceAtLeast(0f)
        val rowH = usable / (rows + POPUP_HEIGHT_RATIO)
        val ph = rowH * POPUP_HEIGHT_RATIO
        return Grid(ph + gap + margin, rowH, ph)
    }

    fun popupRect(
        keyLeft: Float,
        keyTop: Float,
        keyWidth: Float,
        viewWidth: Float,
        viewHeight: Float,
        density: Float,
        popupHeight: Float,
        minTop: Float = POPUP_MARGIN_DP * density,
        minLeft: Float = POPUP_MARGIN_DP * density,
        maxRight: Float = viewWidth - POPUP_MARGIN_DP * density,
    ): Popup {
        val margin = POPUP_MARGIN_DP * density
        val gap = POPUP_GAP_DP * density
        val maxWidth = (maxRight - minLeft).coerceAtLeast(0f)
        val pw = (keyWidth * POPUP_WIDTH_SCALE).coerceAtLeast(POPUP_MIN_WIDTH_DP * density).coerceAtMost(maxWidth)
        val cx = keyLeft + keyWidth / 2f
        val maxLeft = (maxRight - pw).coerceAtLeast(minLeft)
        val left = (cx - pw / 2f).coerceIn(minLeft, maxLeft)
        val ph = popupHeight.coerceAtLeast(0f)
        val maxTop = (viewHeight - margin - ph).coerceAtLeast(margin)
        val lo = minTop.coerceAtMost(maxTop)
        val top = (keyTop - gap - ph).coerceIn(lo, maxTop)
        // Never cover the pressed key; if clamped near the top the popup shrinks (height <= 0 is
        // skipped by the caller). Negative minTop lets top-row popups sit above the keyboard view.
        val bottom = minOf(top + ph, viewHeight - margin, keyTop - gap)
        return Popup(left, top, left + pw, bottom)
    }

    fun popupTextSize(popupHeight: Float, density: Float): Float =
        minOf(20f * density, popupHeight * 0.58f).coerceAtLeast(1f)

    /**
     * Horizontal key-row bounds `(left, right)` within a keyboard row spanning [rowTop]..
     * [rowBottom] of a view [width] wide, avoiding physical punch-hole rectangles [holeRects]
     * (view-local coordinates) with [gapPx] clearance.
     *
     * A row is shifted only when the hole's vertical span overlaps the row by at least 25% of
     * the hole height (grazing corners stay full width so only the row crossing the hole indents).
     * Holes near the left half push the row left bound to `hole.r + gap`;
     * holes near the right half pull the right bound to `hole.l - gap`. If the resulting row
     * would be narrower than 35% of the keyboard width, the full width is returned instead.
     * Degenerate/non-finite holes are ignored.
     */
    fun rowBoundsForMask(
        rowTop: Float,
        rowBottom: Float,
        width: Float,
        holeRects: List<Rect2>,
        gapPx: Float,
    ): Pair<Float, Float> {
        if (!width.isFinite() || width <= 0f) return 0f to 0f
        if (!rowTop.isFinite() || !rowBottom.isFinite()) return 0f to width
        val gap = if (gapPx.isFinite()) gapPx.coerceAtLeast(0f) else 0f
        var left = 0f
        var right = width
        for (hole in holeRects) {
            if (!hole.l.isFinite() || !hole.t.isFinite() || !hole.r.isFinite() || !hole.b.isFinite()) continue
            if (hole.w <= 0f || hole.h <= 0f) continue
            // Ignore grazing overlaps (e.g. a row only 6px under the hole top edge); shift a row
            // only when a meaningful part of the hole (>= 25% of its height) falls inside it.
            val overlap = minOf(rowBottom, hole.b) - maxOf(rowTop, hole.t)
            if (overlap <= 0f || overlap < hole.h * 0.25f) continue
            val cx = (hole.l + hole.r) * 0.5f
            if (cx < width * 0.5f) {
                left = maxOf(left, hole.r + gap)
            } else {
                right = minOf(right, hole.l - gap)
            }
        }
        left = left.coerceIn(0f, width)
        right = right.coerceIn(0f, width)
        if (right - left < width * 0.35f) return 0f to width
        return left to right
    }
}

/**
 * Single-canvas hardware keyboard view for Landscape mode featuring:
 * - Zero dead gaps between keycaps (visual gutters absorb into nearest hit zone + 2.5dp thumb bias),
 * - Multi-touch N-key modifier rollover (hold modifier with one thumb while tapping/chording with the other),
 * - Hybrid Tap-to-Stick / Hold-to-Chord modifiers + hold-to-chord Fn + double-tap Shift / dedicated Caps Lock,
 * - Key-up commit for printable keys with slide-to-correct and slide-to-cancel + magnified preview popup,
 * - Smooth auto-repeat that preserves held/armed modifiers across every tick.
 */
class LandscapeKeyboard(
    ctx: Context,
    private val deskProvider: () -> Desk?,
    private val hapticsEnabled: () -> Boolean,
    private val onKeyFlash: (String) -> Unit,
    private val onActivity: () -> Unit = {},
) : View(ctx) {

    private data class KeyBox(
        val spec: Ansi65Layout.KeySpec,
        val row: Int,
        val left: Float,
        val right: Float,
        val top: Float,
        val bottom: Float,
    )

    private inner class PointerTouch(
        val id: Int,
        var key: KeyBox?,
        var usedInChord: Boolean = false,
        var repeatCount: Int = 0,
        var capturedMeta: Int = 0,
        var capturedFn: Boolean = false,
        var repeatTask: Runnable? = null,
    )

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val keyBoxes = ArrayList<List<KeyBox>>()
    private val pointers = HashMap<Int, PointerTouch>()

    private var stickyMods = 0 // latched one-shot META_SHIFT_ON / META_CTRL_ON / META_ALT_ON / META_META_ON
    private var heldMods = 0 // actively pressed down by one or more fingers
    private var capsLock = false
    private var fnActive = false
    private var fnHeld = false
    private val effectiveFn: Boolean get() = fnActive || fnHeld
    private var lastShiftTapMs = 0L

    private val monoRegular = Typeface.MONOSPACE
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val mainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoBold
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = monoRegular
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoBold
    }
    private val drawRect = RectF()
    private val popupRect = RectF()
    private val fm = Paint.FontMetrics()
    private val drawnPressed = ArrayList<KeyBox>(4)
    private val popupBoxes = ArrayList<KeyBox>(4)
    /** Stage-space mask holes (only the rect is used) for local per-row hole avoidance. */
    internal var maskHolesProvider: (() -> List<DisplayMask.Hole>)? = null
    /** Offset of this view's top-left inside the stage, used to convert holes to view-local. */
    internal var stageOffsetProvider: (() -> Pair<Int, Int>)? = null
    internal var popupHostInvalidator: (() -> Unit)? = null
        set(value) {
            val previous = field
            val hostPresenceChanged = (previous == null) != (value == null)
            field = value
            if (hostPresenceChanged && width > 0 && height > 0) {
                rebuildBoxes(width.toFloat(), height.toFloat())
            }
            invalidate()
            // Notify both the previous and new hosts so a removed overlay clears its last frame
            // and a newly attached overlay redraws immediately.
            previous?.invoke()
            value?.invoke()
        }
    private var keyTopInset = 0f
    private var keyRowHeight = 0f
    private var popupHeight = 0f
    private var baseCacheBmp: Bitmap? = null
    private var baseCacheW = -1
    private var baseCacheH = -1
    private var layoutRevision = 0
    private var baseCacheLayoutRev = -1
    private var baseCacheShift = false
    private var baseCacheFnEffective = false
    private var baseCacheFnActive = false
    private var baseCacheCaps = false
    private var baseCacheSticky = 0
    private var baseCacheTheme: String? = null

    private fun invalidateAll() {
        invalidate()
        popupHostInvalidator?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildBoxes(w.toFloat(), h.toFloat())
        invalidateAll()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) cancelActivePointers() else invalidateAll()
    }

    /** Recompute key boxes after a stage mask/offset change without changing the full-width background. */
    internal fun onStageMaskChanged() {
        if (width > 0 && height > 0) {
            rebuildBoxes(width.toFloat(), height.toFloat())
            invalidateAll()
        }
    }

    private fun rebuildBoxes(w: Float, h: Float) {
        keyBoxes.clear()
        layoutRevision++
        if (w <= 0f || h <= 0f) return
        val rowCount = Ansi65Layout.rows.size
        val grid = KeyboardGeometry.grid(
            h,
            density,
            rowCount,
            reserveTopBand = popupHostInvalidator == null,
        )
        keyTopInset = grid.topInset
        keyRowHeight = grid.rowHeight.coerceAtLeast(0.001f)
        popupHeight = grid.popupHeight
        // Physical holes in view-local coordinates: only rows crossing the hole's vertical band
        // shift horizontally inside the row; the keyboard background stays full width.
        val localHoles = ArrayList<Rect2>(2)
        val holes = maskHolesProvider?.invoke().orEmpty()
        if (holes.isNotEmpty()) {
            val offset = stageOffsetProvider?.invoke() ?: (0 to 0)
            val offX = offset.first.toFloat()
            val offY = offset.second.toFloat()
            for (hole in holes) {
                val r = hole.rect
                if (r.l.isFinite() && r.t.isFinite() && r.r.isFinite() && r.b.isFinite() &&
                    r.w > 0f && r.h > 0f
                ) {
                    localHoles.add(Rect2(r.l - offX, r.t - offY, r.r - offX, r.b - offY))
                }
            }
        }
        val maskGap = dp(10f)
        for (r in 0 until rowCount) {
            val specs = Ansi65Layout.rows[r]
            val totalU = specs.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
            val top = keyTopInset + r * grid.rowHeight
            val bottom = top + grid.rowHeight
            val (rowLeft, rowRight) = if (localHoles.isEmpty()) {
                0f to w
            } else {
                KeyboardGeometry.rowBoundsForMask(top, bottom, w, localHoles, maskGap)
            }
            val rowSpan = (rowRight - rowLeft).coerceAtLeast(0f)
            var u = 0f
            val rowList = ArrayList<KeyBox>(specs.size)
            for (spec in specs) {
                val left = rowLeft + (u / totalU) * rowSpan
                u += spec.weight
                val right = rowLeft + (u / totalU) * rowSpan
                rowList.add(KeyBox(spec, r, left, right, top, bottom))
            }
            keyBoxes.add(rowList)
        }
    }

    private fun hitTest(x: Float, y: Float): KeyBox? {
        if (keyBoxes.isEmpty() || width <= 0 || height <= 0) return null
        if (y < 0f || y < keyTopInset) return null
        val cx = x.coerceIn(0f, width - 0.1f)
        // Human thumbs systematically land ~2.5dp below the visual center of keys.
        val cy = (y - dp(2.5f)).coerceAtLeast(keyTopInset).coerceAtMost((height - 0.1f).coerceAtLeast(keyTopInset))
        val rowIdx = ((cy - keyTopInset) / keyRowHeight).toInt().coerceIn(0, keyBoxes.lastIndex)
        val row = keyBoxes[rowIdx]
        if (row.isEmpty()) return null
        // The touch sensor works across the punch-hole too. A row shifted visually around the
        // hole reserves a blank notch; extend that notch's touch area to the nearest edge key
        // (first on the left, last on the right) instead of leaving a dead touch zone.
        if (cx < row.first().left - 0.01f) return row.first()
        if (cx > row.last().right + 0.01f) return row.last()
        var i = 0
        while (i < row.size) {
            val box = row[i]
            if (cx >= box.left && cx <= box.right) return box
            i++
        }
        return row.lastOrNull()
    }

    private fun effectiveMeta(): Int = heldMods or stickyMods

    private fun shiftModsActive(): Boolean = ((heldMods or stickyMods) and KeyEvent.META_SHIFT_ON) != 0

    private fun recomputeHeldMods() {
        var m = 0
        var fn = false
        for (pt in pointers.values) {
            val spec = pt.key?.spec ?: continue
            val bit = spec.modBit
            if (bit != 0) m = m or bit
            if (spec.isFn) fn = true
        }
        heldMods = m
        fnHeld = fn
    }

    private fun haptic(kind: Int) {
        if (!hapticsEnabled()) return
        performHapticFeedback(kind)
    }

    private fun pressHaptic() {
        val flag = if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
        haptic(flag)
    }

    private fun displayLabel(spec: Ansi65Layout.KeySpec): String =
        Ansi65Layout.displayLabel(spec, shiftModsActive(), effectiveFn, capsLock)

    private fun dispatchSpec(spec: Ansi65Layout.KeySpec, meta: Int, fnLayer: Boolean = effectiveFn) {
        val d = deskProvider() ?: return
        val useFn = fnLayer && spec.fnCode != null
        val code = if (useFn) spec.fnCode!! else spec.code
        var finalMeta = if (useFn && spec.fnShift) (meta or KeyEvent.META_SHIFT_ON) else meta
        // Caps Lock only affects single lowercase alpha keys (never symbols, navigation, or shortcuts),
        // and Shift inverts it when no Ctrl/Alt/Super chord modifier is held.
        if (capsLock && !useFn && spec.label.length == 1 && spec.label[0] in 'a'..'z') {
            val shortcutMods = KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON or KeyEvent.META_META_ON
            if ((finalMeta and shortcutMods) == 0) {
                finalMeta = finalMeta xor KeyEvent.META_SHIFT_ON
            }
        }
        d.dispatchVirtualKey(code, finalMeta)
    }

    private fun markActiveModifiersUsed() {
        for (pt in pointers.values) {
            if (pt.key?.spec?.isModifier == true) pt.usedInChord = true
        }
    }

    private fun startRepeat(pt: PointerTouch, box: KeyBox) {
        cancelRepeat(pt)
        pt.repeatCount = 0
        val runnable = object : Runnable {
            override fun run() {
                val cur = pointers[pt.id] ?: return
                val curBox = cur.key ?: return
                if (!curBox.spec.repeatable) return
                cur.repeatCount++
                if (cur.repeatCount % 2 == 1) haptic(HapticFeedbackConstants.CLOCK_TICK)
                dispatchSpec(curBox.spec, cur.capturedMeta, cur.capturedFn)
                val interval = if (curBox.spec.code == KeyEvent.KEYCODE_DEL && cur.repeatCount >= 10) 38L else 58L
                postDelayed(this, interval)
            }
        }
        pt.repeatTask = runnable
        postDelayed(runnable, 400L)
    }

    private fun cancelRepeat(pt: PointerTouch) {
        pt.repeatTask?.let { removeCallbacks(it) }
        pt.repeatTask = null
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        onActivity()
        val action = e.actionMasked
        val idx = e.actionIndex
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pid = e.getPointerId(idx)
                val box = hitTest(e.getX(idx), e.getY(idx))
                val pt = PointerTouch(pid, box)
                pointers[pid] = pt
                if (box != null) {
                    val spec = box.spec
                    pressHaptic()
                    if (spec.isModifier) {
                        recomputeHeldMods()
                    } else {
                        markActiveModifiersUsed()
                        pt.capturedMeta = effectiveMeta()
                        pt.capturedFn = effectiveFn
                        if (spec.repeatable) {
                            dispatchSpec(spec, pt.capturedMeta, pt.capturedFn)
                            startRepeat(pt, box)
                        }
                    }
                }
                invalidateAll()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val margin = dp(28f)
                for (i in 0 until e.pointerCount) {
                    val pid = e.getPointerId(i)
                    val pt = pointers[pid] ?: continue
                    if (pt.key?.spec?.isModifier == true) continue
                    val x = e.getX(i)
                    val y = e.getY(i)
                    if (x < -margin || x > width + margin || y < -margin || y > height + margin) {
                        if (pt.key != null) {
                            cancelRepeat(pt)
                            pt.key = null
                            invalidateAll()
                        }
                        continue
                    }
                    val next = hitTest(x, y)
                    if (next != null && next != pt.key && !next.spec.isModifier) {
                        cancelRepeat(pt)
                        pt.key = next
                        pt.capturedMeta = effectiveMeta()
                        pt.capturedFn = effectiveFn
                        haptic(HapticFeedbackConstants.CLOCK_TICK)
                        if (next.spec.repeatable) {
                            dispatchSpec(next.spec, pt.capturedMeta, pt.capturedFn)
                            startRepeat(pt, next)
                        }
                        invalidateAll()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pid = e.getPointerId(idx)
                val pt = pointers.remove(pid)
                if (pt != null) {
                    cancelRepeat(pt)
                    val box = pt.key
                    recomputeHeldMods()
                    if (box != null) {
                        val spec = box.spec
                        when {
                            spec.isCaps -> {
                                capsLock = !capsLock
                                stickyMods = stickyMods and KeyEvent.META_SHIFT_ON.inv()
                                onKeyFlash(if (capsLock) "Caps Lock ON" else "Caps Lock OFF")
                            }
                            spec.isFn -> {
                                if (!pt.usedInChord) {
                                    fnActive = !fnActive
                                    onKeyFlash(if (fnActive) "Fn layer" else "Standard keys")
                                }
                            }
                            spec.modBit != 0 -> {
                                if (!pt.usedInChord) {
                                    val now = SystemClock.uptimeMillis()
                                    if (spec.modBit == KeyEvent.META_SHIFT_ON) {
                                        when {
                                            capsLock -> capsLock = false
                                            (stickyMods and KeyEvent.META_SHIFT_ON) != 0 && now - lastShiftTapMs < 320L -> {
                                                stickyMods = stickyMods and KeyEvent.META_SHIFT_ON.inv()
                                                capsLock = true
                                                onKeyFlash("Caps Lock ON")
                                            }
                                            else -> stickyMods = stickyMods xor KeyEvent.META_SHIFT_ON
                                        }
                                        lastShiftTapMs = now
                                    } else {
                                        stickyMods = stickyMods xor spec.modBit
                                    }
                                }
                            }
                            else -> {
                                if (!spec.repeatable) dispatchSpec(spec, pt.capturedMeta, pt.capturedFn)
                                if (stickyMods != 0) stickyMods = 0
                            }
                        }
                    }
                }
                invalidateAll()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActivePointers()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    fun cancelActivePointers() {
        for (pt in pointers.values) cancelRepeat(pt)
        pointers.clear()
        heldMods = 0
        fnHeld = false
        invalidateAll()
    }

    /** Clear latched modifiers/Caps/Fn when the keyboard deck loses focus. */
    fun resetLatches() {
        stickyMods = 0
        capsLock = false
        fnActive = false
        lastShiftTapMs = 0L
        invalidateAll()
    }

    override fun onDetachedFromWindow() {
        for (pt in pointers.values) cancelRepeat(pt)
        pointers.clear()
        heldMods = 0
        fnHeld = false
        baseCacheBmp?.recycle()
        baseCacheBmp = null
        baseCacheW = -1
        baseCacheH = -1
        baseCacheLayoutRev = -1
        baseCacheTheme = null
        super.onDetachedFromWindow()
        invalidateAll()
    }

    private fun pressedBoxes(out: ArrayList<KeyBox>) {
        out.clear()
        for (pt in pointers.values) {
            val box = pt.key ?: continue
            var alreadyDrawn = false
            var di = 0
            while (di < out.size) {
                if (out[di] === box) {
                    alreadyDrawn = true
                    break
                }
                di++
            }
            if (!alreadyDrawn) out.add(box)
        }
    }

    private fun drawKey(
        c: Canvas,
        box: KeyBox,
        gutter: Float,
        pressed: Boolean,
        cAccent: Int,
        cOnAccent: Int,
        cSurface: Int,
        cCode: Int,
        cStroke: Int,
        cText: Int,
        cDim: Int,
    ) {
        val spec = box.spec
        val isSticky = spec.modBit != 0 && (stickyMods and spec.modBit) != 0
        val isModHeld = (spec.isCaps && capsLock) ||
            (spec.isFn && fnActive)

        val invertedAccent = spec.kind == Ansi65Layout.KeyKind.ACCENT && pressed
        val fillColor = when {
            invertedAccent -> cSurface
            pressed || isModHeld -> cAccent
            spec.kind == Ansi65Layout.KeyKind.ACCENT -> cAccent
            isSticky -> cSurface
            spec.kind == Ansi65Layout.KeyKind.MOD -> cCode
            else -> cSurface
        }
        val accentFill = !invertedAccent && (pressed || isModHeld || spec.kind == Ansi65Layout.KeyKind.ACCENT)

        drawRect.set(box.left + gutter, box.top + gutter, box.right - gutter, box.bottom - gutter)
        bgPaint.color = fillColor
        c.drawRect(drawRect, bgPaint)

        strokePaint.color = if (isSticky || accentFill || invertedAccent) cAccent else cStroke
        strokePaint.strokeWidth = if (isSticky || invertedAccent) dp(2f) else dp(1f)
        c.drawRect(drawRect, strokePaint)

        if (isSticky) {
            dotPaint.color = cAccent
            c.drawRect(drawRect.right - dp(7f), drawRect.top + dp(3f), drawRect.right - dp(3f), drawRect.top + dp(7f), dotPaint)
        }

        val shiftOn = shiftModsActive()
        val label = displayLabel(spec)
        val sub = Ansi65Layout.subLabel(spec, shiftOn, effectiveFn)
        mainPaint.color = when {
            invertedAccent -> cAccent
            accentFill -> cOnAccent
            else -> cText
        }
        mainPaint.textSize = when {
            label.length >= 4 -> dp(9.5f)
            label.length >= 2 -> dp(11f)
            else -> dp(14f)
        }
        mainPaint.getFontMetrics(fm)
        val centerY = drawRect.centerY() - (fm.ascent + fm.descent) / 2f +
            if (sub.isNotEmpty()) dp(2.5f) else 0f
        c.drawText(label, drawRect.centerX(), centerY, mainPaint)

        if (sub.isNotEmpty()) {
            subPaint.color = if (accentFill) cOnAccent else cDim
            subPaint.textSize = dp(9.5f)
            c.drawText(sub, drawRect.right - dp(4.5f), drawRect.top + dp(11.5f), subPaint)
        }
    }

    override fun onDraw(c: Canvas) {
        if (keyBoxes.isEmpty() || width <= 0 || height <= 0) return
        val gutter = dp(1.5f)
        val cAccent = C.accent.toArgb()
        val cOnAccent = C.onAccent.toArgb()
        val cSurface = C.surface.toArgb()
        val cCode = C.code.toArgb()
        val cStroke = C.stroke.toArgb()
        val cText = C.text.toArgb()
        val cDim = C.dim.toArgb()

        val shiftActive = shiftModsActive()
        val fnEffectiveNow = effectiveFn
        val fnActiveNow = fnActive
        val capsNow = capsLock
        val stickyNow = stickyMods
        val themeNow = C.theme.id
        var bmp = baseCacheBmp
        if (bmp == null || bmp.isRecycled ||
            baseCacheW != width || baseCacheH != height ||
            baseCacheLayoutRev != layoutRevision ||
            baseCacheShift != shiftActive || baseCacheFnEffective != fnEffectiveNow ||
            baseCacheFnActive != fnActiveNow || baseCacheCaps != capsNow ||
            baseCacheSticky != stickyNow || baseCacheTheme != themeNow
        ) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val bc = Canvas(bmp)
            for (row in keyBoxes) {
                for (box in row) {
                    drawKey(bc, box, gutter, false, cAccent, cOnAccent, cSurface, cCode, cStroke, cText, cDim)
                }
            }
            baseCacheBmp = bmp
            baseCacheW = width
            baseCacheH = height
            baseCacheLayoutRev = layoutRevision
            baseCacheShift = shiftActive
            baseCacheFnEffective = fnEffectiveNow
            baseCacheFnActive = fnActiveNow
            baseCacheCaps = capsNow
            baseCacheSticky = stickyNow
            baseCacheTheme = themeNow
        }
        c.drawBitmap(bmp, 0f, 0f, null)

        // Draw each actively pressed key once on top of the cached base layer (held modifiers included)
        pressedBoxes(drawnPressed)
        for (box in drawnPressed) {
            drawKey(c, box, gutter, true, cAccent, cOnAccent, cSurface, cCode, cStroke, cText, cDim)
        }

        // With a stage-level popup host attached, popups are drawn by KeyPopupOverlay so they can
        // safely render above this view; otherwise fall back to drawing them in-view.
        if (popupHostInvalidator == null) {
            drawPopups(c, KeyboardGeometry.POPUP_MARGIN_DP * density)
        }
    }

    /**
     * Draws magnified preview popups for all currently pressed printable keys, clamped so their
     * top never goes above [minTop] in this view's coordinates. Called by [onDraw] in fallback mode
     * and by [KeyPopupOverlay] (with a canvas translated to this view's top-left) when hosted.
     */
    internal fun drawPopups(
        c: Canvas,
        minTop: Float,
        minLeft: Float = KeyboardGeometry.POPUP_MARGIN_DP * density,
        maxRight: Float = width.toFloat() - KeyboardGeometry.POPUP_MARGIN_DP * density,
    ) {
        if (popupHeight <= 0f || keyBoxes.isEmpty() || width <= 0 || height <= 0) return
        pressedBoxes(popupBoxes)
        if (popupBoxes.isEmpty()) return
        val cAccent = C.accent.toArgb()
        val cBg = C.bg.toArgb()
        val cText = C.text.toArgb()
        for (box in popupBoxes) {
            if (!box.spec.showPopup) continue
            val label = displayLabel(box.spec)
            val keyW = box.right - box.left
            val popup = KeyboardGeometry.popupRect(
                keyLeft = box.left,
                keyTop = box.top,
                keyWidth = keyW,
                viewWidth = width.toFloat(),
                viewHeight = height.toFloat(),
                density = density,
                popupHeight = popupHeight,
                minTop = minTop,
                minLeft = minLeft,
                maxRight = maxRight,
            )
            if (popup.width <= 0f || popup.height <= 0f) continue
            popupRect.set(popup.left, popup.top, popup.right, popup.bottom)

            popupPaint.color = cBg
            c.drawRect(popupRect, popupPaint)
            strokePaint.color = cAccent
            strokePaint.strokeWidth = dp(2f)
            c.drawRect(popupRect, strokePaint)

            popupTextPaint.color = cText
            popupTextPaint.textSize = KeyboardGeometry.popupTextSize(popup.height, density)
            popupTextPaint.getFontMetrics(fm)
            val py = popupRect.centerY() - (fm.ascent + fm.descent) / 2f
            c.drawText(label, popupRect.centerX(), py, popupTextPaint)
        }
    }
}

/**
 * Non-interactive stage-level overlay that draws [LandscapeKeyboard] key preview popups in stage
 * coordinates, letting top-row popups extend above the keyboard view without drawing outside this
 * overlay's bounds. Add as a MATCH_PARENT child of the stage above the content layout and before
 * any tuning overlay; wire [LandscapeKeyboard.popupHostInvalidator] to [invalidate].
 */
internal class KeyPopupOverlay(
    ctx: Context,
    private val keyboard: () -> LandscapeKeyboard?,
    private val safeTop: () -> Int,
    private val safeLeft: () -> Int,
    private val safeRight: () -> Int,
) : View(ctx) {
    private val density = resources.displayMetrics.density
    private val kbRect = Rect()

    init {
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onDraw(c: Canvas) {
        val kb = keyboard() ?: return
        if (!kb.isShown || kb.visibility != VISIBLE || kb.width <= 0 || kb.height <= 0) return
        val hostParent = parent as? ViewGroup ?: return
        kbRect.set(0, 0, kb.width, kb.height)
        hostParent.offsetDescendantRectToMyCoords(kb, kbRect)
        val minTop = safeTop() + POPUP_SAFE_GAP_DP * density - kbRect.top
        val minLeft = (safeLeft() - kbRect.left).toFloat()
        val maxRight = (safeRight() - kbRect.left).toFloat()
        val save = c.save()
        c.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        c.translate(kbRect.left.toFloat(), kbRect.top.toFloat())
        kb.drawPopups(c, minTop, minLeft, maxRight)
        c.restoreToCount(save)
    }

    private companion object {
        const val POPUP_SAFE_GAP_DP = 2f
    }
}
