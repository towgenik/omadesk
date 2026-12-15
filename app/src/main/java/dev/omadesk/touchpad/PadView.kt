package dev.omadesk.touchpad

import dev.omadesk.wm.*

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.ui.graphics.toArgb
import dev.omadesk.config.Prefs
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.ShellServer.Pointer
import dev.omadesk.ui.C
import dev.omadesk.wm.Desk
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

internal interface PadHost {
    val oledStage: Int
    val lastLitStage: Int
    val isLandscape: Boolean
    fun desk(): Desk?
    fun haptic(kind: HapticKind)
    fun flashHud(text: String)
    fun resetIdleTimer()
    fun rebuildWorkspaces()
    fun setOledStage(stage: Int)
}

/**
 * Precision OLED Trackpad surface with Bayer 4x4 touch dither feedback, multi-finger gestures,
 * pinch-to-zoom, edge swipes, double-tap / 3-finger drag, and inertial scrolling.
 */
internal class PadView(ctx: Context, private val host: PadHost) : View(ctx) {
    private fun dp(v: Int): Int = context.dp(v)

    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.stroke.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = dp(1).toFloat()
    }
    private val activeOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.accent.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = dp(2).toFloat()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.code.toArgb() }
    private val blackFill = Paint().apply { color = Color.BLACK }
    private val ditherHiPaint = Paint().apply {
        color = C.accent.toArgb()
        alpha = 215
    }
    private val ditherLoPaint = Paint().apply {
        color = C.accent.toArgb()
        alpha = 120
    }
    private val bayer4 = floatArrayOf(
        0f / 16f, 8f / 16f, 2f / 16f, 10f / 16f,
        12f / 16f, 4f / 16f, 14f / 16f, 6f / 16f,
        3f / 16f, 11f / 16f, 1f / 16f, 9f / 16f,
        15f / 16f, 7f / 16f, 13f / 16f, 5f / 16f,
    )
    private val maxTrail = 24
    private val trailMs = 260L
    private val trailX = FloatArray(maxTrail)
    private val trailY = FloatArray(maxTrail)
    private val trailR = FloatArray(maxTrail)
    private val trailT = LongArray(maxTrail)
    private var trailHead = 0
    private val drawStampX = FloatArray(maxTrail)
    private val drawStampY = FloatArray(maxTrail)
    private val drawStampR = FloatArray(maxTrail)
    private val drawStampDecay = FloatArray(maxTrail)
    private val lastTrailX = FloatArray(5)
    private val lastTrailY = FloatArray(5)
    private val padRect = RectF()
    private val touchXs = FloatArray(5)
    private val touchYs = FloatArray(5)
    private var touchCount = 0
    private var prevTouchCount = 0
    private var padTouching = false
    private var ditherAnimating = false

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var moved = false
    private var maxFingers = 0
    private var lastTapUp = 0L
    private var dragging = false
    private var threeFingerDragging = false
    private var palmIgnored = false
    private var edgeSide = 0 // -1 left, +1 right, 0 center

    private var remX = 0f
    private var remY = 0f
    private var scrollX = 0f
    private var scrollY = 0f
    private var gestureX = 0f
    private var gestureY = 0f

    // 2-finger pinch vs scroll arbitration & 4-finger spread/pinch
    private var startSpan2 = 0f
    private var lastPinchSpan = 0f
    private var panDist2 = 0f
    private var mode2F = 0 // 0 = undecided, 1 = scroll, 2 = pinch
    private var startSpan4 = 0f
    private var endSpan4 = 0f

    // Inertial scrolling
    private var velTracker: VelocityTracker? = null
    private var inertiaVx = 0f
    private var inertiaVy = 0f
    private var inertiaLastMs = 0L
    private var inertiaRunning = false

    private val endDragLock = Runnable {
        if (dragging || threeFingerDragging) {
            dragging = false
            threeFingerDragging = false
            ShellClient.pointer(Pointer.BUTTON, BTN_LEFT, 0)
        }
    }

    private val inertiaFrame = object : Runnable {
        override fun run() {
            if (!inertiaRunning) return
            val now = SystemClock.uptimeMillis()
            val dt = ((now - inertiaLastMs).coerceIn(1L, 50L)) / 1000f
            inertiaLastMs = now
            val mult = TouchpadMath.scrollMultiplier(Prefs.touchpadScrollSpeed, Prefs.touchpadNaturalScroll)
            scrollX += inertiaVx * dt * mult
            scrollY += inertiaVy * dt * mult
            emitScrollSteps()
            inertiaVx = TouchpadMath.inertiaStep(inertiaVx, dt)
            inertiaVy = TouchpadMath.inertiaStep(inertiaVy, dt)
            if (inertiaVx != 0f || inertiaVy != 0f) {
                postOnAnimation(this)
            } else {
                inertiaRunning = false
            }
        }
    }

    private fun pushTrail(x: Float, y: Float, radiusPx: Float, now: Long) {
        trailX[trailHead] = x
        trailY[trailHead] = y
        trailR[trailHead] = radiusPx
        trailT[trailHead] = now
        trailHead = (trailHead + 1) % maxTrail
    }

    private fun hasActiveDither(now: Long): Boolean {
        if (!Prefs.touchpadTouchGlow || host.oledStage == 2) return false
        if (touchCount > 0) return true
        for (i in 0 until maxTrail) {
            val t = trailT[i]
            if (t != 0L && (now - t) in 0L until trailMs) return true
        }
        return false
    }

    private val ditherFrame = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            if (!hasActiveDither(now)) {
                ditherAnimating = false
                invalidate()
                return
            }
            invalidate()
            // ~30fps decay for trail ripples cuts RenderThread/GPU wakeups 4x vs 120Hz VSYNC.
            postDelayed(this, 33L)
        }
    }

    private fun ensureDitherLoop() {
        if (!ditherAnimating && Prefs.touchpadTouchGlow && host.oledStage != 2) {
            ditherAnimating = true
            postDelayed(ditherFrame, 33L)
        }
    }

    fun clearDither() {
        touchCount = 0
        prevTouchCount = 0
        trailT.fill(0L)
        if (ditherAnimating) {
            ditherAnimating = false
            removeCallbacks(ditherFrame)
        }
    }

    private fun stopInertia() {
        if (!inertiaRunning) return
        inertiaRunning = false
        removeCallbacks(inertiaFrame)
        inertiaVx = 0f
        inertiaVy = 0f
    }

    fun cancelTransientState() {
        stopInertia()
        removeCallbacks(endDragLock)
        if (dragging || threeFingerDragging) {
            dragging = false
            threeFingerDragging = false
            ShellClient.pointer(Pointer.BUTTON, BTN_LEFT, 0)
        }
        velTracker?.recycle()
        velTracker = null
        clearDither()
        padTouching = false
        palmIgnored = false
        edgeSide = 0
        moved = false
        maxFingers = 0
        mode2F = 0
        lastTapUp = 0L
        invalidate()
    }

    fun isInteracting(): Boolean = padTouching || dragging || threeFingerDragging || inertiaRunning

    override fun onDraw(c: Canvas) {
        if (host.oledStage == 2) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), blackFill)
            return
        }
        padRect.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRect(padRect, fill)
        padRect.inset(dp(1).toFloat(), dp(1).toFloat())
        val active = padTouching || dragging || threeFingerDragging
        c.drawRect(padRect, if (active) activeOutline else outline)
        if (!Prefs.touchpadTouchGlow) return

        val now = SystemClock.uptimeMillis()
        val activeRad = dp(68).toFloat()
        val activeRadSq = activeRad * activeRad
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE

        for (i in 0 until touchCount) {
            val tx = touchXs[i]
            val ty = touchYs[i]
            if (tx - activeRad < minX) minX = tx - activeRad
            if (ty - activeRad < minY) minY = ty - activeRad
            if (tx + activeRad > maxX) maxX = tx + activeRad
            if (ty + activeRad > maxY) maxY = ty + activeRad
        }

        var stampCount = 0
        for (i in 0 until maxTrail) {
            val t = trailT[i]
            if (t == 0L) continue
            val age = now - t
            if (age < 0L || age >= trailMs) {
                trailT[i] = 0L
                continue
            }
            val decay = 1f - age.toFloat() / trailMs.toFloat()
            val sx = trailX[i]
            val sy = trailY[i]
            val sr = trailR[i] * (0.75f + 0.35f * (1f - decay))
            drawStampX[stampCount] = sx
            drawStampY[stampCount] = sy
            drawStampR[stampCount] = sr
            drawStampDecay[stampCount] = decay
            stampCount++
            if (sx - sr < minX) minX = sx - sr
            if (sy - sr < minY) minY = sy - sr
            if (sx + sr > maxX) maxX = sx + sr
            if (sy + sr > maxY) maxY = sy + sr
        }

        if (touchCount == 0 && stampCount == 0) return

        val cell = dp(4).toFloat()
        val density = resources.displayMetrics.density
        val gap = (0.75f * density).coerceAtLeast(1f)
        val cols = (width / cell).toInt()
        val rows = (height / cell).toInt()
        if (cols < 3 || rows < 3) return

        val gx0 = (minX / cell).toInt().coerceIn(1, cols - 2)
        val gx1 = (maxX / cell).toInt().coerceIn(1, cols - 2)
        val gy0 = (minY / cell).toInt().coerceIn(1, rows - 2)
        val gy1 = (maxY / cell).toInt().coerceIn(1, rows - 2)
        if (gx0 > gx1 || gy0 > gy1) return

        val waveLen = dp(14).toFloat()
        val phase = (now % 10_000L) * 0.011f

        for (gy in gy0..gy1) {
            val py = gy * cell
            val cy = py + cell * 0.5f
            val pyBottom = py + cell - gap
            val bRow = (gy and 3) shl 2
            for (gx in gx0..gx1) {
                val px = gx * cell
                val cx = px + cell * 0.5f
                var v = 0f

                for (i in 0 until touchCount) {
                    val dx = cx - touchXs[i]
                    val dy = cy - touchYs[i]
                    val d2 = dx * dx + dy * dy
                    if (d2 < activeRadSq) {
                        val dist = sqrt(d2)
                        var lv = 1f - dist / activeRad
                        lv += 0.06f * sin(dist / waveLen - phase)
                        if (lv > v) v = lv
                    }
                }

                for (s in 0 until stampCount) {
                    val sr = drawStampR[s]
                    val dx = cx - drawStampX[s]
                    val dy = cy - drawStampY[s]
                    val d2 = dx * dx + dy * dy
                    if (d2 < sr * sr) {
                        val dist = sqrt(d2)
                        val lv = (1f - dist / sr) * drawStampDecay[s] * 0.85f
                        if (lv > v) v = lv
                    }
                }

                if (v <= 0.04f) continue
                val t = bayer4[bRow or (gx and 3)]
                if (v > t + 0.04f) {
                    c.drawRect(
                        px,
                        py,
                        px + cell - gap,
                        pyBottom,
                        if (v > t + 0.36f) ditherHiPaint else ditherLoPaint,
                    )
                }
            }
        }
    }

    private fun centroid(e: MotionEvent, skip: Int = -1): Pair<Float, Float> {
        var x = 0f
        var y = 0f
        var n = 0
        for (i in 0 until e.pointerCount) {
            if (i == skip) continue
            x += e.getX(i)
            y += e.getY(i)
            n++
        }
        return if (n > 0) (x / n to y / n) else (lastX to lastY)
    }

    private fun span2(e: MotionEvent): Float =
        if (e.pointerCount >= 2) hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)) else 0f

    private fun spanAll(e: MotionEvent): Float {
        val (cx, cy) = centroid(e)
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += hypot(e.getX(i) - cx, e.getY(i) - cy)
        return if (e.pointerCount > 0) sum / e.pointerCount else 0f
    }

    private fun emitScrollSteps() {
        val step = dp(14).toFloat()
        val v = (scrollY / step).toInt()
        val h = (scrollX / step).toInt()
        if (v != 0 || h != 0) {
            ShellClient.pointer(Pointer.SCROLL, v, -h)
            scrollY -= v * step
            scrollX -= h * step
        }
    }

    private fun movePointer(dx: Float, dy: Float) {
        val speedDp = hypot(dx, dy) / resources.displayMetrics.density
        val gain = TouchpadMath.pointerGain(speedDp, Prefs.touchpadSensitivity, Prefs.touchpadAccel)
        remX += dx * gain
        remY += dy * gain
        val ix = remX.toInt()
        val iy = remY.toInt()
        if (ix != 0 || iy != 0) {
            ShellClient.pointer(Pointer.MOVE, ix, iy)
            remX -= ix
            remY -= iy
        }
    }

    private fun runMultiGesture(fingers: Int) {
        val d = host.desk() ?: return
        val dist = hypot(gestureX, gestureY)
        if (fingers >= 4 && startSpan4 > 0f && endSpan4 > 0f) {
            val spanDiff = endSpan4 - startSpan4
            if (abs(spanDiff) > dp(28) && abs(spanDiff) > dist * 0.6f) {
                if (spanDiff < 0f) {
                    d.toggleApps()
                    host.flashHud("Launchpad / Apps")
                } else {
                    d.focusedTask()?.let { d.minimize(it) }
                    host.flashHud("Minimize")
                }
                host.haptic(HapticKind.SNAP)
                return
            }
        }
        if (dist < dp(64)) return
        val horizontal = abs(gestureX) > abs(gestureY)
        val wsSwipe = (fingers == 3 && !Prefs.touchpadThreeFingerDrag)
        val moveWinSwipe = (fingers == 4)
        when {
            wsSwipe && horizontal -> {
                val next = if (gestureX < 0) {
                    if (d.workspace <= 1) d.wsCount else d.workspace - 1
                } else {
                    if (d.workspace >= d.wsCount) 1 else d.workspace + 1
                }
                d.switchWorkspace(next)
                host.rebuildWorkspaces()
                host.flashHud("Workspace $next")
                host.haptic(HapticKind.SNAP)
            }
            wsSwipe && gestureY < 0 -> {
                d.toggleOverview()
                host.flashHud("Overview")
                host.haptic(HapticKind.SNAP)
            }
            wsSwipe && gestureY > 0 -> {
                d.toggleApps()
                host.flashHud("Apps")
                host.haptic(HapticKind.SNAP)
            }
            moveWinSwipe && horizontal -> {
                val next = if (gestureX > 0) {
                    if (d.workspace >= d.wsCount) 1 else d.workspace + 1
                } else {
                    if (d.workspace <= 1) d.wsCount else d.workspace - 1
                }
                d.moveToWorkspace(next, follow = true)
                host.rebuildWorkspaces()
                host.flashHud("Moved → WS $next")
                host.haptic(HapticKind.SNAP)
            }
            moveWinSwipe && gestureY < 0 -> {
                d.focusedTask()?.let { d.toggleMaximize(it) }
                host.flashHud("Maximize")
                host.haptic(HapticKind.SNAP)
            }
            moveWinSwipe && gestureY > 0 -> {
                d.focusedTask()?.let { d.toggleFullscreen(it) }
                host.flashHud("Fullscreen")
                host.haptic(HapticKind.SNAP)
            }
        }
    }

    private fun isBlackoutWakeCorner(x: Float, y: Float): Boolean {
        val zone = dp(72).toFloat()
        return if (host.isLandscape) x >= width - zone && y <= zone
        else x >= width - zone && y >= height - zone
    }

    private fun syncHalos(e: MotionEvent, now: Long) {
        val action = e.actionMasked
        val down = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL
        val borderChanged = padTouching != down
        padTouching = down
        if (host.oledStage == 2) {
            clearDither()
            return
        }
        if (!Prefs.touchpadTouchGlow) {
            val hadGlow = touchCount > 0
            touchCount = 0
            prevTouchCount = 0
            if (borderChanged || hadGlow) invalidate()
            return
        }
        if (down) {
            var count = 0
            val skipIdx = if (action == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
            val stepThreshold = dp(6).toFloat()
            var pushedTrail = false
            for (i in 0 until e.pointerCount) {
                if (i == skipIdx || count >= touchXs.size) continue
                val tx = e.getX(i)
                val ty = e.getY(i)
                touchXs[count] = tx
                touchYs[count] = ty
                if (action == MotionEvent.ACTION_DOWN || (action == MotionEvent.ACTION_POINTER_DOWN && i == e.actionIndex)) {
                    pushTrail(tx, ty, dp(76).toFloat(), now)
                    lastTrailX[count] = tx
                    lastTrailY[count] = ty
                    pushedTrail = true
                } else if (count >= prevTouchCount || hypot(tx - lastTrailX[count], ty - lastTrailY[count]) >= stepThreshold) {
                    pushTrail(tx, ty, dp(54).toFloat(), now)
                    lastTrailX[count] = tx
                    lastTrailY[count] = ty
                    pushedTrail = true
                }
                count++
            }
            touchCount = count
            prevTouchCount = count
            if (pushedTrail) ensureDitherLoop()
            invalidate()
        } else {
            touchCount = 0
            prevTouchCount = 0
            if (hasActiveDither(now)) ensureDitherLoop()
            if (borderChanged) invalidate()
        }
    }

    private var blackoutArmed = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        host.resetIdleTimer()
        val act = e.actionMasked
        // OLED Blackout is a hidden, inert surface: only a short tap in the wake corner wakes it.
        if (host.oledStage == 2) {
            when (act) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; downTime = now
                    blackoutArmed = isBlackoutWakeCorner(e.x, e.y)
                    maxFingers = 1
                    moved = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    maxFingers = maxOf(maxFingers, e.pointerCount)
                    blackoutArmed = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(e.x - downX, e.y - downY) > slop) blackoutArmed = false
                }
                MotionEvent.ACTION_UP -> {
                    if (blackoutArmed && !moved && maxFingers == 1 && now - downTime < 350 &&
                        isBlackoutWakeCorner(downX, downY) && isBlackoutWakeCorner(e.x, e.y)
                    ) {
                        host.haptic(HapticKind.SNAP)
                        host.setOledStage(host.lastLitStage)
                    }
                    blackoutArmed = false
                }
                MotionEvent.ACTION_CANCEL -> blackoutArmed = false
            }
            return true
        }
        syncHalos(e, now)
        when (act) {
            MotionEvent.ACTION_DOWN -> {
                stopInertia()
                palmIgnored = !(host.oledStage == 2 && isBlackoutWakeCorner(e.x, e.y)) &&
                    TouchpadMath.isEdgePalm(e.x, width.toFloat(), 0f, e.touchMajor, dp(46).toFloat())
                val edgeMargin = dp(18).toFloat()
                edgeSide = if (Prefs.touchpadEdgeSwipes) {
                    when {
                        e.x <= edgeMargin -> -1
                        e.x >= width - edgeMargin -> 1
                        else -> 0
                    }
                } else 0
                downX = e.x
                downY = e.y
                lastX = e.x
                lastY = e.y
                downTime = now
                moved = false
                maxFingers = 1
                remX = 0f
                remY = 0f
                scrollX = 0f
                scrollY = 0f
                gestureX = 0f
                gestureY = 0f
                mode2F = 0
                startSpan4 = 0f
                endSpan4 = 0f
                velTracker?.clear()

                // Re-catch a drag within 280ms, or start a double-tap drag. Never arm a drag for a
                // palm, bezel edge-swipe, or OLED wake-corner tap; otherwise lifting early leaves BTN_LEFT down.
                val wakeCorner = host.oledStage == 2 && isBlackoutWakeCorner(e.x, e.y)
                if (!palmIgnored && edgeSide == 0 && !wakeCorner) {
                    if (dragging || threeFingerDragging) {
                        removeCallbacks(endDragLock)
                    } else if (now - lastTapUp < 280) {
                        dragging = true
                        ShellClient.pointer(Pointer.BUTTON, BTN_LEFT, 1)
                        host.haptic(HapticKind.CLICK)
                    }
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                edgeSide = 0
                stopInertia()
                if (dragging) {
                    endDragLock.run()
                    lastTapUp = 0
                }
                maxFingers = maxOf(maxFingers, e.pointerCount)
                val (cx, cy) = centroid(e)
                lastX = cx
                lastY = cy
                scrollX = 0f
                scrollY = 0f
                gestureX = 0f
                gestureY = 0f
                if (e.pointerCount == 2) {
                    startSpan2 = span2(e)
                    lastPinchSpan = startSpan2
                    panDist2 = 0f
                    mode2F = 0
                    if (Prefs.touchpadInertia) {
                        val vt = velTracker ?: VelocityTracker.obtain().also { velTracker = it }
                        vt.clear()
                        vt.addMovement(e)
                    }
                } else if (e.pointerCount == 4) {
                    startSpan4 = spanAll(e)
                    endSpan4 = startSpan4
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val (cx, cy) = centroid(e, skip = e.actionIndex)
                lastX = cx
                lastY = cy
                scrollX = 0f
                scrollY = 0f
            }

            MotionEvent.ACTION_MOVE -> {
                if (palmIgnored) return true
                if (e.pointerCount == 2 && Prefs.touchpadInertia) velTracker?.addMovement(e)
                val (x, y) = centroid(e)
                val dx = x - lastX
                val dy = y - lastY
                if (!moved && hypot(x - downX, y - downY) < slop && hypot(dx, dy) < slop) return true
                moved = true
                lastX = x
                lastY = y

                if (threeFingerDragging) {
                    movePointer(dx, dy)
                    return true
                }

                if (e.pointerCount >= 4) {
                    gestureX += dx
                    gestureY += dy
                    endSpan4 = spanAll(e)
                    return true
                }

                if (e.pointerCount == 3) {
                    if (Prefs.touchpadThreeFingerDrag) {
                        threeFingerDragging = true
                        removeCallbacks(endDragLock)
                        ShellClient.pointer(Pointer.BUTTON, BTN_LEFT, 1)
                        host.haptic(HapticKind.CLICK)
                        host.flashHud("3-finger drag")
                        movePointer(dx, dy)
                    } else {
                        gestureX += dx
                        gestureY += dy
                    }
                    return true
                }

                if (e.pointerCount == 2) {
                    val sp = span2(e)
                    panDist2 += hypot(dx, dy)
                    if (mode2F == 0) {
                        val spanDelta = abs(sp - startSpan2)
                        when {
                            Prefs.touchpadPinchZoom && spanDelta > dp(24) && spanDelta > panDist2 * 1.35f -> {
                                mode2F = 2
                                lastPinchSpan = sp
                            }
                            panDist2 > dp(10) -> mode2F = 1
                        }
                    }
                    if (mode2F == 2) {
                        val stepPx = dp(28).toFloat()
                        val diff = sp - lastPinchSpan
                        if (abs(diff) >= stepPx) {
                            val zoomIn = diff > 0
                            host.desk()?.sendKey(
                                if (zoomIn) KeyEvent.KEYCODE_EQUALS else KeyEvent.KEYCODE_MINUS,
                                KeyEvent.META_CTRL_ON,
                            )
                            lastPinchSpan = sp
                            host.haptic(HapticKind.TICK)
                            host.flashHud(if (zoomIn) "Zoom +" else "Zoom −")
                        }
                    } else {
                        val mult = TouchpadMath.scrollMultiplier(Prefs.touchpadScrollSpeed, Prefs.touchpadNaturalScroll)
                        scrollX += dx * mult
                        scrollY += dy * mult
                        emitScrollSteps()
                    }
                    return true
                }

                // Single finger move
                if (edgeSide != 0 && abs(x - downX) > dp(24)) {
                    // Inward edge swipe preview: don't jitter cursor while swiping from bezel.
                    val inward = (edgeSide < 0 && x - downX > dp(24)) || (edgeSide > 0 && downX - x > dp(24))
                    if (inward && abs(x - downX) > abs(y - downY) * 1.8f) return true
                    edgeSide = 0
                }
                movePointer(dx, dy)
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelTransientState()
                palmIgnored = false
                edgeSide = 0
                moved = false
                maxFingers = 0
                mode2F = 0
                lastTapUp = 0L
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (palmIgnored) {
                    palmIgnored = false
                    endDragLock.run()
                    velTracker?.recycle()
                    velTracker = null
                    touchCount = 0
                    padTouching = false
                    moved = false
                    maxFingers = 0
                    mode2F = 0
                    if (host.oledStage != 2) invalidate()
                    return true
                }
                val totalDx = e.x - downX
                val totalDy = e.y - downY

                // Check edge swipes first
                if (edgeSide != 0 && maxFingers == 1 && abs(totalDx) > dp(64) && abs(totalDx) > abs(totalDy) * 2f) {
                    if (edgeSide < 0 && totalDx > 0) {
                        host.desk()?.sendKey(KeyEvent.KEYCODE_BACK)
                        host.flashHud("Back")
                        host.haptic(HapticKind.SNAP)
                    } else if (edgeSide > 0 && totalDx < 0) {
                        host.desk()?.toggleQuick()
                        host.flashHud("Quick settings")
                        host.haptic(HapticKind.SNAP)
                    }
                    endDragLock.run()
                    velTracker?.recycle()
                    velTracker = null
                    touchCount = 0
                    padTouching = false
                    if (host.oledStage != 2) invalidate()
                    return true
                }

                if (host.oledStage == 2 && !moved && maxFingers == 1 && now - downTime < 350 &&
                    isBlackoutWakeCorner(downX, downY) && isBlackoutWakeCorner(e.x, e.y)
                ) {
                    endDragLock.run()
                    velTracker?.recycle()
                    velTracker = null
                    touchCount = 0
                    padTouching = false
                    host.haptic(HapticKind.SNAP)
                    host.setOledStage(host.lastLitStage)
                    return true
                }

                if (threeFingerDragging) {
                    // Brief grace period so you can re-place 3 fingers for long drags across big screens.
                    if (!moved && now - downTime < 220) endDragLock.run() else postDelayed(endDragLock, 280)
                } else if (dragging) {
                    if (!moved && now - downTime < 220) {
                        // Crisp double-click release.
                        endDragLock.run()
                        lastTapUp = 0
                    } else {
                        // Drag-lock grace period so lifting to reposition keeps the drag alive.
                        postDelayed(endDragLock, 260)
                        lastTapUp = now
                    }
                } else if (maxFingers >= 3 && moved) {
                    runMultiGesture(maxFingers)
                } else if (!moved && now - downTime < 260) {
                    when (maxFingers) {
                        4 -> {
                            host.desk()?.toggleMenu()
                            host.flashHud("Menu")
                            host.haptic(HapticKind.CLICK)
                        }
                        3 -> {
                            ShellClient.pointer(Pointer.BUTTON, BTN_MIDDLE, 1)
                            ShellClient.pointer(Pointer.BUTTON, BTN_MIDDLE, 0)
                            host.flashHud("Middle click")
                            host.haptic(HapticKind.CLICK)
                        }
                        2 -> {
                            ShellClient.pointer(Pointer.BUTTON, BTN_RIGHT, 1)
                            ShellClient.pointer(Pointer.BUTTON, BTN_RIGHT, 0)
                            host.haptic(HapticKind.CLICK)
                        }
                        else -> if (Prefs.touchpadTapClick) {
                            ShellClient.pointer(Pointer.BUTTON, BTN_LEFT, 1)
                            ShellClient.pointer(Pointer.BUTTON, BTN_LEFT, 0)
                            host.haptic(HapticKind.CLICK)
                            lastTapUp = now
                        }
                    }
                } else if (mode2F == 1 && Prefs.touchpadInertia && !inertiaRunning && maxFingers == 2) {
                    velTracker?.computeCurrentVelocity(1000, dp(4500).toFloat())
                    inertiaVx = velTracker?.xVelocity ?: 0f
                    inertiaVy = velTracker?.yVelocity ?: 0f
                    if (hypot(inertiaVx, inertiaVy) > dp(180)) {
                        inertiaLastMs = SystemClock.uptimeMillis()
                        inertiaRunning = true
                        postOnAnimation(inertiaFrame)
                    }
                }

                velTracker?.recycle()
                velTracker = null
                touchCount = 0
                padTouching = false
                if (host.oledStage != 2) invalidate()
            }
        }
        return true
    }
}
