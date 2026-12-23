package dev.omadesk.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.View
import dev.omadesk.config.Prefs
import dev.omadesk.ui.C
import dev.omadesk.wm.Wallpaper

/**
 * Full-screen, non-touchable desktop wallpaper layer. Added in [dev.omadesk.wm.Decor] just before the
 * chrome [dev.omadesk.wm.StageView] so it sits below title bars and window transitions but above the
 * apps. It paints only where no window is: the area is clipped to [area] and each managed window rect
 * is clipped out.
 *
 * When [Prefs.liveWallpaper] is off it draws the legacy static bitmap from [Wallpaper.render] (pixel
 * identical to the old StageView path). When it is on it delegates to [LiveWallpaperRenderer] and runs
 * a 30 fps Handler loop, gated by [WallpaperPlayback.animating] so hidden, covered, display-off,
 * helper-offline or motion-reduced surfaces schedule no frames at all. [PhaseClock] holds the phase
 * while paused so resuming never jumps.
 */
class StageWallpaperView(
    ctx: Context,
    private val displayId: Int,
    private val monitorDisplayId: Int,
    area: Rect,
) : View(ctx) {

    private val area = Rect(area)
    private val handler = Handler(Looper.getMainLooper())
    private val phaseClock = PhaseClock()
    private val displayManager: DisplayManager? = ctx.getSystemService(DisplayManager::class.java)

    private var liveMode = false
    private var renderer: LiveWallpaperRenderer? = null
    private var legacy: Bitmap? = null

    private var drawWallpaper = true
    private var wins: List<Rect> = emptyList()
    private var clippedRects: List<Rect> = emptyList()
    private var clippedBoxes: List<Box> = emptyList()
    private var exposed = true

    private var displayOn = true
    private var attached = false
    private var released = false
    private var needsReloadOnAttach = false
    private var ticking = false
    private var listenerRegistered = false

    private val frameRunnable = Runnable { frameTick() }

    private val displayListener = object : DisplayManager.DisplayListener {
        private fun relevant(id: Int) = id == this@StageWallpaperView.displayId || id == monitorDisplayId

        override fun onDisplayAdded(displayId: Int) {
            if (!relevant(displayId)) return
            val on = readDisplayOn()
            if (on != displayOn) {
                displayOn = on
                updateLoop()
                invalidate()
            }
        }

        override fun onDisplayRemoved(displayId: Int) {
            if (!relevant(displayId)) return
            if (displayOn) {
                displayOn = false
                updateLoop()
                invalidate()
            }
        }

        override fun onDisplayChanged(displayId: Int) {
            if (!relevant(displayId)) return
            val on = readDisplayOn()
            if (on != displayOn) {
                displayOn = on
                updateLoop()
                invalidate()
            }
        }
    }

    init {
        setWillNotDraw(false)
        background = null
        // Load the initial static/live state immediately so the first frame matches the old StageView.
        reloadWallpaper()
    }

    /**
     * Updates the window rectangles (full-display coordinates) that the wallpaper must stay out of,
     * and whether the helper is online ([drawWallpaper]). Window changes only trigger work when the
     * clipped geometry actually changed.
     */
    fun setScene(wins: List<Rect>, drawWallpaper: Boolean) {
        if (released) return
        val copy = ArrayList<Rect>(wins.size)
        for (r in wins) copy.add(Rect(r))
        if (copy == this.wins && drawWallpaper == this.drawWallpaper) {
            updateLoop()
            return
        }
        this.wins = copy
        this.drawWallpaper = drawWallpaper
        rebuildClips()
        updateLoop()
        invalidate()
    }

    /** Re-reads live style, source, theme and reduce-motion prefs. Must run on the main thread. */
    fun reloadWallpaper() {
        if (released) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { if (!released) reloadWallpaper() }
            return
        }
        val live = Prefs.liveWallpaper
        liveMode = live
        if (!live) {
            // Keep the renderer/executor dormant between live toggles so rapid toggles cannot
            // stack overlapping photo decoders; release()/detach() still tears it down fully.
            renderer?.let {
                it.onPhotoReady = null
                it.clearPhoto()
            }
            val w = area.width()
            val h = area.height()
            if (w > 0 && h > 0) {
                recycleLegacy()
                legacy = try {
                    Wallpaper.render(w, h, Prefs.wallpaper)
                } catch (_: Throwable) {
                    null
                }
            }
        } else {
            recycleLegacy()
            val r = renderer ?: LiveWallpaperRenderer(resources.displayMetrics.density).also { renderer = it }
            r.onPhotoReady = {
                post {
                    if (!released) {
                        invalidate()
                        updateLoop()
                    }
                }
            }
            val photoFile = Wallpaper.photo
            val photoExists = Prefs.wallpaper == -1 && photoFile.exists()
            val spec = WallpaperSpec(
                palette = WallpaperPalette.of(C.theme),
                photo = photoExists,
                photoPath = if (photoExists) photoFile.absolutePath else null,
                photoRevision = if (photoExists) (Prefs.wallpaperRevision xor photoFile.lastModified() xor photoFile.length()) else 0L,
                live = true,
                style = LiveStyle.parse(Prefs.liveStyle),
                reduceMotion = Prefs.reduceMotion,
            )
            if (area.width() > 0 && area.height() > 0) {
                r.setSpec(spec, area.width(), area.height())
            }
        }
        invalidate()
        updateLoop()
    }

    /** Permanently tears the view down (Decor.stop): stops the loop, listener worker and bitmaps. */
    fun release() {
        if (released) return
        released = true
        attached = false
        ticking = false
        handler.removeCallbacksAndMessages(null)
        unregisterDisplayListener()
        releaseRenderer()
        recycleLegacy()
        wins = emptyList()
        clippedRects = emptyList()
        clippedBoxes = emptyList()
        exposed = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (released) return
        attached = true
        displayOn = readDisplayOn()
        registerDisplayListener()
        if (needsReloadOnAttach) {
            needsReloadOnAttach = false
            reloadWallpaper()
        } else {
            invalidate()
            updateLoop()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        attached = false
        teardownRuntime()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (released) return
        if (visibility == View.VISIBLE) invalidate()
        updateLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (released) return
        if (visibility == View.VISIBLE) invalidate()
        updateLoop()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (released || w <= 0 || h <= 0) return
        if (area.width() != w || area.height() != h) {
            // Full-screen overlay: keep the painted area matched to the laid-out view.
            area.set(0, 0, w, h)
            rebuildClips()
            reloadWallpaper()
        } else {
            rebuildClips()
            updateLoop()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (released || !drawWallpaper) return
        val aw = area.width()
        val ah = area.height()
        if (aw <= 0 || ah <= 0) return

        canvas.save()
        canvas.clipRect(area)
        for (r in clippedRects) canvas.clipOutRect(r)
        canvas.translate(area.left.toFloat(), area.top.toFloat())

        if (liveMode) {
            val r = renderer
            if (r != null) {
                val animating = animatingNow()
                val now = SystemClock.uptimeMillis()
                val timeMs = phaseClock.advance(now, animating)
                r.draw(canvas, timeMs)
                if (animating) {
                    if (!ticking) {
                        ticking = true
                        handler.removeCallbacks(frameRunnable)
                        handler.postDelayed(frameRunnable, WallpaperScenes.FRAME_INTERVAL_MS)
                    }
                } else if (ticking) {
                    ticking = false
                    handler.removeCallbacks(frameRunnable)
                }
            }
        } else {
            val b = legacy
            if (b != null && !b.isRecycled) canvas.drawBitmap(b, 0f, 0f, null)
        }
        canvas.restore()
    }

    // ---- loop ----

    private fun frameTick() {
        if (released || !animatingNow()) {
            ticking = false
            handler.removeCallbacks(frameRunnable)
            phaseClock.advance(SystemClock.uptimeMillis(), false)
            return
        }
        invalidate()
        handler.removeCallbacks(frameRunnable)
        handler.postDelayed(frameRunnable, WallpaperScenes.FRAME_INTERVAL_MS)
    }

    private fun animatingNow(): Boolean {
        if (released || !liveMode) return false
        val livePref = Prefs.liveWallpaper
        if (!livePref) return false
        val visible = attached && windowVisibility == View.VISIBLE && visibility == View.VISIBLE && drawWallpaper
        val surfaceValid = width > 0 && height > 0 && area.width() > 0 && area.height() > 0
        return WallpaperPlayback.animating(
            visible = visible,
            displayOn = displayOn,
            exposed = exposed,
            surfaceValid = surfaceValid,
            live = liveMode && livePref,
            reduceMotion = Prefs.reduceMotion,
        )
    }

    private fun updateLoop() {
        if (animatingNow()) {
            if (!ticking) {
                ticking = true
                handler.removeCallbacks(frameRunnable)
                handler.postDelayed(frameRunnable, WallpaperScenes.FRAME_INTERVAL_MS)
                invalidate()
            }
        } else {
            ticking = false
            handler.removeCallbacks(frameRunnable)
            // Drop the clock anchor while paused so resuming continues from the held phase.
            phaseClock.advance(SystemClock.uptimeMillis(), false)
        }
    }

    // ---- geometry / coverage ----

    private fun rebuildClips() {
        val aw = area.width()
        val ah = area.height()
        if (aw <= 0 || ah <= 0) {
            clippedRects = emptyList()
            clippedBoxes = emptyList()
            exposed = true
            return
        }
        val rects = ArrayList<Rect>(wins.size)
        val boxes = ArrayList<Box>(wins.size)
        for (r in wins) {
            val l = maxOf(r.left, area.left)
            val t = maxOf(r.top, area.top)
            val rr = minOf(r.right, area.right)
            val bb = minOf(r.bottom, area.bottom)
            if (l < rr && t < bb) {
                rects.add(Rect(l, t, rr, bb))
                boxes.add(
                    Box(
                        (l - area.left).toFloat(),
                        (t - area.top).toFloat(),
                        (rr - area.left).toFloat(),
                        (bb - area.top).toFloat(),
                    ),
                )
            }
        }
        clippedRects = rects
        clippedBoxes = boxes
        exposed = if (boxes.isEmpty()) {
            true
        } else {
            !WallpaperCoverage.covers(Box(0f, 0f, aw.toFloat(), ah.toFloat()), boxes)
        }
    }

    // ---- display state / lifecycle ----

    private fun readDisplayOn(): Boolean {
        val dm = displayManager ?: return true
        val desk = dm.getDisplay(displayId) ?: return false
        if (desk.state != Display.STATE_ON) return false
        if (monitorDisplayId != displayId) {
            val monitor = dm.getDisplay(monitorDisplayId) ?: return false
            if (monitor.state != Display.STATE_ON) return false
        }
        return true
    }

    private fun registerDisplayListener() {
        val dm = displayManager ?: return
        if (listenerRegistered) return
        try {
            dm.registerDisplayListener(displayListener, handler)
            listenerRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterDisplayListener() {
        val dm = displayManager ?: return
        if (!listenerRegistered) return
        try {
            dm.unregisterDisplayListener(displayListener)
        } catch (_: Throwable) {
        }
        listenerRegistered = false
    }

    private fun teardownRuntime() {
        ticking = false
        handler.removeCallbacks(frameRunnable)
        unregisterDisplayListener()
        releaseRenderer()
        recycleLegacy()
        if (!released) {
            needsReloadOnAttach = true
            phaseClock.advance(SystemClock.uptimeMillis(), false)
        }
    }

    private fun releaseRenderer() {
        val r = renderer ?: return
        r.onPhotoReady = null
        r.release()
        renderer = null
    }

    private fun recycleLegacy() {
        legacy?.let { if (!it.isRecycled) it.recycle() }
        legacy = null
    }
}
