package dev.omadesk.touchpad

import kotlin.math.hypot
import kotlin.math.pow

/** Output primitives for the gamepad center trackpad (mouse buttons, wheel, right stick, haptics). */
interface TrackpadSink {
    fun move(dx: Int, dy: Int)
    fun scroll(v: Int, h: Int)
    fun button(code: Int, down: Boolean)
    fun stick(x: Float, y: Float)
    fun haptic(kind: Int)
}

/**
 * Pure-JVM Steam Deck-style center trackpad gesture state machine for the virtual gamepad bay.
 *
 * Mouse mode: single-finger relative cursor, tap-to-click, double-tap drag with lock grace and
 * re-touch, two-finger centroid scrolling with optional inertia, and two-finger right click.
 * Right-stick mode: floating-origin single-finger stick with radial deadzone, gamma and unit clamp.
 * The hot path reads caller arrays in place and keeps all state in primitive fields (no allocations).
 */
class GamepadTrackpad(private val sink: TrackpadSink) {

    companion object {
        // MotionEvent-compatible action ints.
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val CANCEL = 3
        const val POINTER_DOWN = 5
        const val POINTER_UP = 6

        const val BTN_LEFT = 272
        const val BTN_RIGHT = 273
        const val BTN_MIDDLE = 274

        const val HAPTIC_TICK = 0
        const val HAPTIC_CLICK = 1
        const val HAPTIC_SNAP = 2

        const val MODE_MOUSE = 0
        const val MODE_STICK = 1
        const val MODE_RIGHT_STICK = 1

        const val SLOP_DP = 6f
        const val TAP_MAX_MS = 250L
        const val QUICK_RELEASE_MS = 250L
        const val DOUBLE_TAP_MS = 280L
        const val DRAG_LOCK_MS = 260L
        const val SCROLL_STEP_DP = 14f
        const val EDGE_REJECT_DP = 6f
        const val MAX_CONTACT_DP = 46f
        const val JITTER_DP = 0.3f

        private const val INERTIA_MIN_SPEED_DP = 120f
        private const val INERTIA_MAX_LAG_MS = 120L
    }

    // Instance-visible copies of the tuning constants.
    val slopDp: Float = SLOP_DP
    val tapMaxMs: Long = TAP_MAX_MS
    val quickReleaseMs: Long = QUICK_RELEASE_MS
    val doubleTapMs: Long = DOUBLE_TAP_MS
    val dragLockMs: Long = DRAG_LOCK_MS
    val scrollStepDp: Float = SCROLL_STEP_DP
    val edgeRejectDp: Float = EDGE_REJECT_DP
    val maxContactDp: Float = MAX_CONTACT_DP
    val jitterDp: Float = JITTER_DP

    // Mutable configuration primitives; call applyConfig() after changing geometry-dependent values.
    var density = 1f
    var sensitivityPct = 100
    var acceleration = true
    var naturalScroll = true
    var scrollSpeedPct = 100
    var inertia = true
    var tapClick = true
    var deadzone = 0.14f
    var gamma = 1.4f
    var outputMode = MODE_MOUSE
    var stickTapButtons = false

    private var densityEff = 1f
    private var slopPx = SLOP_DP
    private var scrollStepPx = SCROLL_STEP_DP
    private var edgeRejectPx = EDGE_REJECT_DP
    private var maxContactPx = MAX_CONTACT_DP
    private var jitterPx = JITTER_DP

    private var boundL = 0f
    private var boundT = 0f
    private var boundR = 0f
    private var boundB = 0f
    private var hasBounds = false

    // Touch gesture state.
    private var active = false
    private var ignored = false
    private var maxFingers = 0
    private var moved = false
    private var downTimeMs = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastCx = 0f
    private var lastCy = 0f
    private var slopAccX = 0f
    private var slopAccY = 0f
    private var jitterX = 0f
    private var jitterY = 0f
    private var remX = 0.0
    private var remY = 0.0
    private var preScrollX = 0f
    private var preScrollY = 0f
    private var scrollAccX = 0.0
    private var scrollAccY = 0.0
    private var scrollLatched = false
    private var scrolling = false
    private var cursorSuppressed = false

    // Click / drag state.
    private var lastTapUpMs = -1L
    private var dragging = false
    private var dragRecaught = false
    private var dragLockUntilMs = 0L
    private var leftHeld = false
    private var rightHeld = false

    // Scroll velocity and inertia.
    private var velX = 0f
    private var velY = 0f
    private var velLastMs = 0L
    private var hadVelocity = false
    private var inertiaRunning = false
    private var inertiaVx = 0f
    private var inertiaVy = 0f
    private var inertiaLastMs = 0L

    // Right-stick mode.
    private var stickActive = false
    private var stickOutX = 0f
    private var stickOutY = 0f
    private var stickRadiusPx = 1f

    init {
        applyConfig()
    }

    val needsFrames: Boolean get() = dragLockUntilMs != 0L || inertiaRunning
    val isDragging: Boolean get() = dragging
    val isScrolling: Boolean get() = scrolling
    val isInertiaRunning: Boolean get() = inertiaRunning
    val stickX: Float get() = stickOutX
    val stickY: Float get() = stickOutY

    fun setBounds(l: Float, t: Float, r: Float, b: Float) {
        boundL = l
        boundT = t
        boundR = r
        boundB = b
        hasBounds = r > l && b > t
    }

    fun setMode(mode: Int) {
        val next = if (mode == MODE_STICK) MODE_STICK else MODE_MOUSE
        if (next == outputMode) return
        releaseHeldButtons()
        val zeroStick = outputMode == MODE_STICK || stickActive || stickOutX != 0f || stickOutY != 0f
        clearStick(emit = zeroStick, force = outputMode == MODE_STICK)
        clearAllGesture()
        outputMode = next
    }

    fun applyConfig() {
        val d = density.coerceAtLeast(0.01f)
        densityEff = d
        slopPx = SLOP_DP * d
        scrollStepPx = SCROLL_STEP_DP * d
        edgeRejectPx = EDGE_REJECT_DP * d
        maxContactPx = MAX_CONTACT_DP * d
        jitterPx = JITTER_DP * d
    }

    fun reset() {
        releaseHeldButtons()
        if (outputMode == MODE_STICK) {
            clearStick(emit = true, force = true)
        } else {
            clearStick(emit = false, force = false)
        }
        clearAllGesture()
    }

    fun cancelAll() {
        releaseHeldButtons()
        clearStick(emit = outputMode == MODE_STICK, force = false)
        clearAllGesture()
    }

    fun onTouch(
        action: Int,
        pointerCount: Int,
        actionIndex: Int,
        xs: FloatArray,
        ys: FloatArray,
        majors: FloatArray,
        timeMs: Long,
    ) {
        if (xs.isEmpty() || ys.isEmpty()) return
        val count = minOf(pointerCount.coerceAtLeast(1), minOf(xs.size, ys.size))
        when (action) {
            DOWN -> onDown(count, actionIndex, xs, ys, majors, timeMs)
            POINTER_DOWN -> onPointerDown(count, actionIndex, xs, ys, timeMs)
            MOVE -> onMove(count, actionIndex, xs, ys, timeMs)
            POINTER_UP -> onPointerUp(count, actionIndex, xs, ys, timeMs)
            UP -> onUp(count, actionIndex, xs, ys, timeMs)
            CANCEL -> cancelAll()
        }
    }

    fun onFrame(timeMs: Long) {
        if (dragLockUntilMs != 0L && timeMs >= dragLockUntilMs) {
            dragLockUntilMs = 0L
            releaseLeft()
            dragging = false
            dragRecaught = false
        }
        if (!inertiaRunning) return
        val dtMs = timeMs - inertiaLastMs
        if (dtMs <= 0L) return
        val dt = dtMs.coerceIn(1L, 50L) / 1000f
        inertiaLastMs = timeMs
        val mult = TouchpadMath.scrollMultiplier(scrollSpeedPct, naturalScroll)
        scrollAccX += inertiaVx.toDouble() * dt * mult
        scrollAccY += inertiaVy.toDouble() * dt * mult
        emitScrollSteps()
        inertiaVx = TouchpadMath.inertiaStep(inertiaVx, dt)
        inertiaVy = TouchpadMath.inertiaStep(inertiaVy, dt)
        if (inertiaVx == 0f && inertiaVy == 0f) {
            inertiaRunning = false
            inertiaLastMs = 0L
        }
    }

    // --- Touch handlers -----------------------------------------------------------------------

    private fun onDown(
        count: Int,
        actionIndex: Int,
        xs: FloatArray,
        ys: FloatArray,
        majors: FloatArray,
        timeMs: Long,
    ) {
        val idx = if (actionIndex in 0 until count) actionIndex else 0
        val x = xs[idx]
        val y = ys[idx]
        val major = if (idx < majors.size) majors[idx] else 0f
        stopInertia()

        // Re-touch inside the drag-lock grace re-anchors and keeps the held button untouched.
        if (outputMode == MODE_MOUSE && dragLockUntilMs != 0L) {
            if (timeMs <= dragLockUntilMs) {
                if (isRejected(x, y, major)) {
                    ignored = true
                    return
                }
                dragLockUntilMs = 0L
                dragRecaught = true
                active = true
                ignored = false
                maxFingers = count
                downTimeMs = timeMs
                downX = x
                downY = y
                lastX = x
                lastY = y
                lastCx = x
                lastCy = y
                moved = false
                slopAccX = 0f; slopAccY = 0f; jitterX = 0f; jitterY = 0f
                preScrollX = 0f; preScrollY = 0f
                remX = 0.0; remY = 0.0
                scrollAccX = 0.0; scrollAccY = 0.0
                scrollLatched = false; scrolling = false; cursorSuppressed = false
                velX = 0f; velY = 0f; hadVelocity = false; velLastMs = timeMs
                return
            }
            dragLockUntilMs = 0L
            releaseLeft()
            dragging = false
            dragRecaught = false
        }

        active = true
        ignored = false
        maxFingers = count
        downTimeMs = timeMs
        downX = x; downY = y; lastX = x; lastY = y; lastCx = x; lastCy = y
        moved = false
        slopAccX = 0f; slopAccY = 0f; jitterX = 0f; jitterY = 0f
        preScrollX = 0f; preScrollY = 0f
        remX = 0.0; remY = 0.0
        scrollAccX = 0.0; scrollAccY = 0.0
        scrollLatched = false; scrolling = false; cursorSuppressed = false
        velX = 0f; velY = 0f; hadVelocity = false; velLastMs = timeMs
        dragging = false
        dragRecaught = false

        if (isRejected(x, y, major)) {
            active = false
            ignored = true
            return
        }

        if (outputMode == MODE_STICK) {
            stickActive = true
            stickOutX = 0f
            stickOutY = 0f
            stickRadiusPx = if (hasBounds) {
                minOf(boundR - boundL, boundB - boundT).coerceAtLeast(1f) * 0.5f
            } else {
                100f * densityEff
            }
            return
        }

        if (lastTapUpMs >= 0L) {
            val dt = timeMs - lastTapUpMs
            if (dt in 0..DOUBLE_TAP_MS) {
                dragging = true
                dragLockUntilMs = 0L
                lastTapUpMs = -1L
                pressLeft()
                sink.haptic(HAPTIC_SNAP)
            } else if (dt > DOUBLE_TAP_MS) {
                lastTapUpMs = -1L
            }
        }
    }

    private fun onPointerDown(
        count: Int,
        actionIndex: Int,
        xs: FloatArray,
        ys: FloatArray,
        timeMs: Long,
    ) {
        if (ignored) return
        if (outputMode == MODE_STICK) return
        if (!active) return
        stopInertia()
        maxFingers = maxOf(maxFingers, count, 2)
        if (dragging) {
            releaseLeft()
            dragging = false
            dragRecaught = false
            dragLockUntilMs = 0L
        }
        lastTapUpMs = -1L
        val cx = centroidX(xs, ys, count, -1)
        val cy = centroidY(xs, ys, count, -1)
        lastCx = cx; lastCy = cy
        lastX = cx; lastY = cy
        preScrollX = 0f; preScrollY = 0f
        scrollAccX = 0.0; scrollAccY = 0.0
        scrollLatched = false
        scrolling = false
        cursorSuppressed = false
        slopAccX = 0f; slopAccY = 0f; jitterX = 0f; jitterY = 0f
        velX = 0f; velY = 0f; hadVelocity = false; velLastMs = timeMs
    }

    private fun onMove(
        count: Int,
        actionIndex: Int,
        xs: FloatArray,
        ys: FloatArray,
        timeMs: Long,
    ) {
        if (ignored) return
        if (outputMode == MODE_STICK) {
            if (!stickActive || count != 1) return
            if (!moved && hypot(xs[0] - downX, ys[0] - downY) > slopPx) moved = true
            updateStick(xs[0], ys[0])
            return
        }
        if (!active) return

        if (count >= 2) {
            if (count > 2) {
                moved = true
                return
            }
            val cx = centroidX(xs, ys, 2, -1)
            val cy = centroidY(xs, ys, 2, -1)
            val dx = cx - lastCx
            val dy = cy - lastCy
            lastCx = cx; lastCy = cy
            if (!scrollLatched) {
                preScrollX += dx; preScrollY += dy
                if (hypot(preScrollX, preScrollY) > slopPx) {
                    scrollLatched = true
                    moved = true
                    scrolling = true
                    cursorSuppressed = true
                    val fdx = preScrollX
                    val fdy = preScrollY
                    preScrollX = 0f; preScrollY = 0f
                    updateScrollVelocity(fdx, fdy, timeMs)
                    feedScroll(fdx, fdy)
                }
                return
            }
            updateScrollVelocity(dx, dy, timeMs)
            feedScroll(dx, dy)
            return
        }

        if (count == 1) {
            val x = xs[0]
            val y = ys[0]
            if (cursorSuppressed || maxFingers >= 2) {
                val dx = x - lastX
                val dy = y - lastY
                lastX = x; lastY = y
                slopAccX += dx; slopAccY += dy
                if (!moved && hypot(slopAccX, slopAccY) > slopPx) moved = true
                return
            }
            val dx = x - lastX
            val dy = y - lastY
            lastX = x; lastY = y
            if (!moved) {
                slopAccX += dx; slopAccY += dy
                if (hypot(slopAccX, slopAccY) <= slopPx) return
                moved = true
                jitterX += slopAccX; jitterY += slopAccY
                slopAccX = 0f; slopAccY = 0f
            } else {
                jitterX += dx; jitterY += dy
            }
            if (hypot(jitterX, jitterY) < jitterPx) return
            val mdx = jitterX
            val mdy = jitterY
            jitterX = 0f; jitterY = 0f
            movePointer(mdx, mdy)
        }
    }

    private fun onPointerUp(
        count: Int,
        actionIndex: Int,
        xs: FloatArray,
        ys: FloatArray,
        timeMs: Long,
    ) {
        if (ignored) return
        if (outputMode == MODE_STICK) return
        if (!active) return
        val remaining = count - 1
        if (maxFingers < 2) return
        cursorSuppressed = true
        if (remaining > 0) {
            val cx = centroidX(xs, ys, count, actionIndex)
            val cy = centroidY(xs, ys, count, actionIndex)
            lastX = cx; lastY = cy
            lastCx = cx; lastCy = cy
            slopAccX = 0f; slopAccY = 0f
        }
    }

    private fun onUp(
        count: Int,
        actionIndex: Int,
        xs: FloatArray,
        ys: FloatArray,
        timeMs: Long,
    ) {
        if (ignored) {
            resetGestureTracking()
            if (outputMode == MODE_STICK) clearStick(emit = true, force = false) else clearStick(emit = false, force = false)
            return
        }
        if (!active) return
        val idx = if (actionIndex in 0 until count) actionIndex else 0
        val x = xs[idx]
        val y = ys[idx]
        if (outputMode == MODE_STICK) {
            val dur = timeMs - downTimeMs
            if (stickTapButtons && tapClick && !moved && dur < TAP_MAX_MS) {
                pressLeft()
                releaseLeft()
                sink.haptic(HAPTIC_CLICK)
            }
            clearStick(emit = true, force = false)
            resetGestureTracking()
            return
        }

        val dur = timeMs - downTimeMs
        if (maxFingers <= 1) {
            if (!moved && hypot(x - downX, y - downY) > slopPx) moved = true
            if (dragging) {
                if (!dragRecaught && !moved && dur < quickReleaseMs) {
                    releaseLeft()
                    dragging = false
                    dragLockUntilMs = 0L
                    dragRecaught = false
                } else {
                    dragLockUntilMs = timeMs + DRAG_LOCK_MS
                }
                lastTapUpMs = -1L
            } else if (!moved && dur < TAP_MAX_MS) {
                lastTapUpMs = timeMs
                if (tapClick) {
                    pressLeft()
                    releaseLeft()
                    sink.haptic(HAPTIC_CLICK)
                }
            } else {
                lastTapUpMs = -1L
            }
        } else if (maxFingers == 2) {
            if (!moved && !scrollLatched && !scrolling && dur < TAP_MAX_MS) {
                pressRight()
                releaseRight()
                sink.haptic(HAPTIC_CLICK)
            } else if (scrollLatched) {
                startScrollInertia(timeMs)
                scrolling = false
                scrollLatched = false
            }
            lastTapUpMs = -1L
        } else {
            lastTapUpMs = -1L
        }
        resetGestureTracking()
    }

    // --- Physics / output helpers --------------------------------------------------------------

    private fun isRejected(x: Float, y: Float, major: Float): Boolean {
        if (maxContactPx > 0f && major > maxContactPx) return true
        if (hasBounds) {
            if (x < boundL + edgeRejectPx || x > boundR - edgeRejectPx ||
                y < boundT + edgeRejectPx || y > boundB - edgeRejectPx
            ) return true
        }
        return false
    }

    private fun movePointer(dx: Float, dy: Float) {
        val speedDp = (hypot(dx, dy) / densityEff).coerceIn(0f, 100f)
        val gain = TouchpadMath.pointerGain(speedDp, sensitivityPct, acceleration)
        remX += dx.toDouble() * gain
        remY += dy.toDouble() * gain
        val ix = remX.toInt()
        val iy = remY.toInt()
        if (ix != 0 || iy != 0) {
            sink.move(ix, iy)
            remX -= ix.toDouble()
            remY -= iy.toDouble()
        }
    }

    private fun feedScroll(dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        val mult = TouchpadMath.scrollMultiplier(scrollSpeedPct, naturalScroll)
        val cdx = dx.toDouble() * mult
        val cdy = dy.toDouble() * mult
        // Flush leftover fractional wheel remainder when the scroll direction reverses.
        if (scrollAccX != 0.0 && cdx != 0.0 && (scrollAccX > 0.0) != (cdx > 0.0)) scrollAccX = 0.0
        if (scrollAccY != 0.0 && cdy != 0.0 && (scrollAccY > 0.0) != (cdy > 0.0)) scrollAccY = 0.0
        scrollAccX += cdx
        scrollAccY += cdy
        emitScrollSteps()
    }

    private fun emitScrollSteps() {
        if (scrollStepPx <= 0f) return
        val step = scrollStepPx.toDouble()
        val v = (scrollAccY / step).toInt()
        val h = (scrollAccX / step).toInt()
        if (v != 0 || h != 0) {
            sink.scroll(v, -h)
            sink.haptic(HAPTIC_TICK)
            scrollAccY -= v * step
            scrollAccX -= h * step
        }
    }

    private fun updateScrollVelocity(dx: Float, dy: Float, timeMs: Long) {
        val rawDt = timeMs - velLastMs
        if (rawDt <= 0L) return
        val dt = rawDt.coerceIn(1L, 50L)
        val ivx = dx * 1000f / dt
        val ivy = dy * 1000f / dt
        if (hadVelocity) {
            velX = velX * 0.35f + ivx * 0.65f
            velY = velY * 0.35f + ivy * 0.65f
        } else {
            velX = ivx
            velY = ivy
            hadVelocity = true
        }
        velLastMs = timeMs
    }

    private fun startScrollInertia(timeMs: Long) {
        if (!inertia) return
        if (timeMs - velLastMs > INERTIA_MAX_LAG_MS) return
        if (hypot(velX, velY) <= INERTIA_MIN_SPEED_DP * densityEff) return
        inertiaVx = velX
        inertiaVy = velY
        inertiaLastMs = timeMs
        inertiaRunning = true
    }

    private fun stopInertia() {
        inertiaRunning = false
        inertiaVx = 0f
        inertiaVy = 0f
        inertiaLastMs = 0L
    }

    private fun updateStick(x: Float, y: Float) {
        val dx = x - downX
        val dy = y - downY
        val dist = hypot(dx, dy)
        val dz = deadzone.coerceIn(0.02f, 0.45f)
        var nx = 0f
        var ny = 0f
        if (dist > 0.0001f) {
            val raw = (dist / stickRadiusPx).coerceIn(0f, 1f)
            if (raw > dz) {
                val norm = ((raw - dz) / (1f - dz)).coerceIn(0f, 1f)
                val curved = norm.pow(gamma.coerceIn(0.5f, 3f))
                nx = (dx / dist * curved).coerceIn(-1f, 1f)
                ny = (dy / dist * curved).coerceIn(-1f, 1f)
            }
        }
        val mag = hypot(nx, ny)
        if (mag > 1f) {
            nx /= mag
            ny /= mag
        }
        if (nx != stickOutX || ny != stickOutY) {
            stickOutX = nx
            stickOutY = ny
            sink.stick(nx, ny)
        }
    }

    // --- State reset helpers -------------------------------------------------------------------

    private fun pressLeft() {
        if (!leftHeld) {
            leftHeld = true
            sink.button(BTN_LEFT, true)
        }
    }

    private fun releaseLeft() {
        if (leftHeld) {
            leftHeld = false
            sink.button(BTN_LEFT, false)
        }
    }

    private fun pressRight() {
        if (!rightHeld) {
            rightHeld = true
            sink.button(BTN_RIGHT, true)
        }
    }

    private fun releaseRight() {
        if (rightHeld) {
            rightHeld = false
            sink.button(BTN_RIGHT, false)
        }
    }

    private fun releaseHeldButtons() {
        releaseLeft()
        releaseRight()
    }

    private fun clearStick(emit: Boolean, force: Boolean) {
        val wasActiveOrNonzero = stickActive || stickOutX != 0f || stickOutY != 0f
        stickActive = false
        stickOutX = 0f
        stickOutY = 0f
        if (emit && (force || wasActiveOrNonzero)) sink.stick(0f, 0f)
    }

    /** Clears per-touch state while preserving held-button drag lock, pending tap and inertia. */
    private fun resetGestureTracking() {
        active = false
        ignored = false
        maxFingers = 0
        moved = false
        scrolling = false
        scrollLatched = false
        cursorSuppressed = false
        downTimeMs = 0L
        downX = 0f; downY = 0f; lastX = 0f; lastY = 0f; lastCx = 0f; lastCy = 0f
        slopAccX = 0f; slopAccY = 0f; jitterX = 0f; jitterY = 0f
        preScrollX = 0f; preScrollY = 0f
        velX = 0f; velY = 0f; velLastMs = 0L; hadVelocity = false
    }

    private fun clearAllGesture() {
        stopInertia()
        resetGestureTracking()
        dragging = false
        dragRecaught = false
        dragLockUntilMs = 0L
        lastTapUpMs = -1L
        remX = 0.0; remY = 0.0
        scrollAccX = 0.0; scrollAccY = 0.0
        stickActive = false
        stickOutX = 0f
        stickOutY = 0f
    }

    private fun centroidX(xs: FloatArray, ys: FloatArray, count: Int, skip: Int): Float {
        val n = minOf(count, minOf(xs.size, ys.size))
        var sum = 0f
        var c = 0
        for (i in 0 until n) {
            if (i == skip) continue
            sum += xs[i]
            c++
        }
        return if (c > 0) sum / c else 0f
    }

    private fun centroidY(xs: FloatArray, ys: FloatArray, count: Int, skip: Int): Float {
        val n = minOf(count, minOf(xs.size, ys.size))
        var sum = 0f
        var c = 0
        for (i in 0 until n) {
            if (i == skip) continue
            sum += ys[i]
            c++
        }
        return if (c > 0) sum / c else 0f
    }
}
