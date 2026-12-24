package dev.omadesk.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.View
import android.widget.FrameLayout
import dev.omadesk.config.Prefs
import dev.omadesk.we.WeActive
import dev.omadesk.we.WeStore
import dev.omadesk.we.WeType
import dev.omadesk.ui.C
import dev.omadesk.wm.Wallpaper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Full-screen, non-touchable desktop wallpaper layer. Added in [dev.omadesk.wm.Decor] just before the
 * chrome [dev.omadesk.wm.StageView] so it sits below title bars and window transitions but above the
 * apps. It paints only where no window is: the area is clipped to [area] and each managed window rect
 * is clipped out.
 *
 * Built-in modes (unchanged): when [Prefs.liveWallpaper] is off it draws the legacy static bitmap from
 * [Wallpaper.render] (pixel identical to the old StageView path). When it is on it delegates to
 * [LiveWallpaperRenderer] and runs a 30 fps Handler loop, gated by [WallpaperPlayback.animating] so
 * hidden, covered, display-off, helper-offline or motion-reduced surfaces schedule no frames at all.
 * [PhaseClock] holds the phase while paused so resuming never jumps.
 *
 * Wallpaper Engine mode: when [Prefs.weWallpaper] resolves to a valid project through [WeStore.active],
 * the Canvas stops its loop and paints the decoded preview (or theme fallback) as a still, while a
 * child [WeDynamicWallpaper] renders Video/GIF projects only while the same animating predicate holds.
 * The child is clipped with the same [area]/[clippedRects] in [dispatchDraw]. Switching/removing the
 * WE item, detaching or releasing fully destroys the child player/decoder; Reduce motion/live off
 * release it too so no decoder or GIF animation keeps running.
 */
class StageWallpaperView(
    ctx: Context,
    private val displayId: Int,
    private val monitorDisplayId: Int,
    area: Rect,
) : FrameLayout(ctx) {

    private companion object {
        const val TAG = "Omadesk"
    }

    private data class WeSourceKey(
        val id: String,
        val revision: Long,
        val type: String,
        val dir: String,
        val entry: String,
        val preview: String,
    )

    private val area = Rect(area)
    private val handler = Handler(Looper.getMainLooper())
    private val phaseClock = PhaseClock()
    private val displayManager: DisplayManager? = ctx.getSystemService(DisplayManager::class.java)
    private val previewPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val bgPaint = Paint()
    private val gradientPaint = Paint()

    private var liveMode = false
    private var renderer: LiveWallpaperRenderer? = null
    private var legacy: Bitmap? = null

    // Wallpaper Engine state.
    private var weMode = false
    private var weActive: WeActive? = null
    private var weKey: WeSourceKey? = null
    private var weHost: WeDynamicWallpaper? = null
    private var wePreview: Bitmap? = null
    @Volatile private var wePreviewGen = 0
    private var wePreviewRequestedW = 0
    private var wePreviewRequestedH = 0
    private var wePreviewLoading = false
    private var weSupported = false
    private var weDynamicReady = false
    private var weFailed = false
    private var weFallbackReason: String? = null
    private var decodeExecutor: ExecutorService? = null

    private var drawWallpaper = true
    private var wins: List<Rect> = emptyList()
    private var clippedRects: List<Rect> = emptyList()
    private var clippedBoxes: List<Box> = emptyList()
    private var exposed = true

    private var displayOn = true
    private var attached = false
    @Volatile private var released = false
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
        // Load the initial static/live/WE state immediately so the first frame matches the old StageView.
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
        val weId = Prefs.weWallpaper
        var resolved: WeActive? = null
        if (weId.isNotEmpty()) {
            resolved = try {
                WeStore.active(context)
            } catch (t: Throwable) {
                Log.w(TAG, "Wallpaper Engine active lookup failed", t)
                null
            }
            if (resolved == null) {
                Log.w(TAG, "Wallpaper Engine item unavailable ($weId); using built-in wallpaper")
            }
        }
        if (resolved != null) {
            applyWeWallpaper(resolved)
            return
        }
        teardownWe()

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
        teardownWe()
        decodeExecutor?.shutdownNow()
        decodeExecutor = null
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

    /** Updates the usable display rectangle (system-bar insets changed), keeping the view full-display. */
    fun setArea(r: Rect) {
        if (released || area == r) return
        val resized = area.width() != r.width() || area.height() != r.height()
        area.set(r)
        syncHostSize()
        rebuildClips()
        if (resized) reloadWallpaper() else invalidate()
        updateLoop()
    }

    private fun syncHostSize() {
        val h = weHost ?: return
        val w = area.width().coerceAtLeast(1)
        val ht = area.height().coerceAtLeast(1)
        val lp = h.layoutParams
        if (lp == null || lp.width != w || lp.height != ht) {
            h.layoutParams = LayoutParams(w, ht)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (released || w <= 0 || h <= 0) return
        if (area.width() <= 0 || area.height() <= 0) {
            // No explicit usable area: fall back to the laid-out view.
            area.set(0, 0, w, h)
            syncHostSize()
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

        if (weMode) {
            drawWeStatic(canvas, aw, ah)
        } else if (liveMode) {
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

    /**
     * Draws the dynamic child (TextureView for video, ImageView for GIF) clipped with the exact
     * same area/window exclusions as the Canvas. Both are ordinary children in this window's
     * hierarchy, so the parent clip applies to them.
     */
    override fun dispatchDraw(canvas: Canvas) {
        val host = weHost
        if (released || !drawWallpaper || host == null || host.visibility != View.VISIBLE) return
        val aw = area.width()
        val ah = area.height()
        if (aw <= 0 || ah <= 0) return
        canvas.save()
        canvas.clipRect(area)
        for (r in clippedRects) canvas.clipOutRect(r)
        canvas.translate(area.left.toFloat(), area.top.toFloat())
        super.dispatchDraw(canvas)
        canvas.restore()
    }

    // ---- Wallpaper Engine ----

    private fun applyWeWallpaper(active: WeActive) {
        val key = weKeyOf(active)
        val aw = area.width()
        val ah = area.height()
        if (weMode && key == weKey && weActive != null) {
            // Same project: keep the running video/GIF across theme/style toggles, but refresh
            // playback state and re-decode the preview when the surface size changed.
            if (aw > 0 && ah > 0 && (wePreviewRequestedW != aw || wePreviewRequestedH != ah)) {
                loadWePreview(active, aw, ah)
            }
            updateWePlayback()
            invalidate()
            return
        }

        // Entering WE mode or switching/removing/reimporting the project: release everything old.
        // Keep the old preview bitmap briefly while the new project's preview decodes so switching
        // or resizing does not flash the theme gradient; a project without a preview clears it.
        cancelWePreview(keepBitmap = active.previewFile != null)
        destroyWeHost()
        stopBuiltInForWe()

        weMode = true
        weActive = active
        weKey = key
        weSupported = false
        weDynamicReady = false
        weFailed = false
        weFallbackReason = null

        val host = WeDynamicWallpaper(context)
        host.onReady = {
            if (!released && weMode && weHost === host) {
                weDynamicReady = true
                invalidate()
            }
        }
        host.onNotReady = {
            if (!released && weMode && weHost === host) {
                if (weDynamicReady) {
                    weDynamicReady = false
                    invalidate()
                }
            }
        }
        host.onFallback = { reason ->
            if (!released && weMode && weHost === host) {
                weFailed = true
                weDynamicReady = false
                weFallbackReason = reason
                Log.w(TAG, "Wallpaper Engine desktop fallback: $reason (${active.item.id})")
                updateWePlayback()
                invalidate()
            }
        }
        weHost = host
        addView(host, LayoutParams(area.width().coerceAtLeast(1), area.height().coerceAtLeast(1)))
        host.visibility = View.GONE
        // The host can only play VIDEO/GIF projects that actually resolve an entry file; legacy
        // unsupported items and missing files stay on the preview/theme fallback.
        val supported = active.entryFile != null && try {
            host.setSource(active)
        } catch (t: Throwable) {
            Log.w(TAG, "Wallpaper Engine source setup failed", t)
            false
        }
        weSupported = supported
        if (!supported) {
            weFailed = true
            weFallbackReason = if (active.entryFile == null) {
                "wallpaper entry missing: ${active.item.type.label}"
            } else {
                "unsupported wallpaper type: ${active.item.type.label}"
            }
            Log.w(TAG, "Wallpaper Engine desktop fallback: $weFallbackReason (${active.item.id})")
        }
        if (aw > 0 && ah > 0) loadWePreview(active, aw, ah)
        updateWePlayback()
        invalidate()
    }

    private fun weKeyOf(active: WeActive): WeSourceKey = WeSourceKey(
        id = active.item.id,
        revision = Prefs.weRevision,
        type = active.item.type.name,
        dir = active.dir.absolutePath,
        entry = active.entryFile?.absolutePath ?: active.item.entry,
        preview = active.previewFile?.absolutePath ?: "",
    )

    private fun stopBuiltInForWe() {
        ticking = false
        handler.removeCallbacks(frameRunnable)
        phaseClock.advance(SystemClock.uptimeMillis(), false)
        releaseRenderer()
        recycleLegacy()
        liveMode = false
    }

    private fun loadWePreview(active: WeActive, aw: Int, ah: Int) {
        if (aw <= 0 || ah <= 0) return
        val gen = ++wePreviewGen
        wePreviewRequestedW = aw
        wePreviewRequestedH = ah
        // A GIF may have no separate preview; its first frame is a valid still.
        val file = active.previewFile
            ?: active.entryFile?.takeIf { active.item.type == WeType.GIF }
        if (file == null) {
            wePreview = null
            wePreviewLoading = false
            invalidate()
            return
        }
        wePreviewLoading = true
        val ex = decodeExecutor ?: Executors.newSingleThreadExecutor { r ->
            Thread(r, "omadesk-we-preview").apply { isDaemon = true }
        }.also { decodeExecutor = it }
        try {
            ex.execute {
                if (released || gen != wePreviewGen) return@execute
                val bmp = try {
                    WePreviewBitmap.load(file, aw, ah)
                } catch (_: Throwable) {
                    null
                }
                // Preview bitmaps may be shared through a cache: never recycle a result here, a
                // stale one can still be referenced by HWUI or by the cache itself.
                if (released || gen != wePreviewGen) return@execute
                handler.post {
                    if (released || gen != wePreviewGen || !weMode) return@post
                    wePreviewLoading = false
                    // Swap references without calling recycle() on the old bitmap: a prior HWUI
                    // display list may still reference it. GC reclaims it once unreferenced.
                    wePreview = bmp
                    invalidate()
                }
            }
        } catch (_: Throwable) {
            wePreviewLoading = false
        }
    }

    private fun cancelWePreview(keepBitmap: Boolean = false) {
        wePreviewGen++
        wePreviewLoading = false
        wePreviewRequestedW = 0
        wePreviewRequestedH = 0
        if (!keepBitmap) wePreview = null
    }

    private fun updateWePlayback() {
        val host = weHost ?: return
        if (released || !weMode) {
            host.pause(release = true)
            return
        }
        val motionAllowed = Prefs.liveWallpaper && !Prefs.reduceMotion
        if (!motionAllowed) {
            // Reduce motion / static wallpaper: no decoder may exist at all.
            host.pause(release = true)
            if (weDynamicReady) {
                weDynamicReady = false
                invalidate()
            }
            return
        }
        if (!weSupported || weFailed) {
            host.pause(release = true)
            return
        }
        if (weAnimatingNow()) host.start() else host.pause(release = false)
    }

    private fun weAnimatingNow(): Boolean {
        if (released || !weMode) return false
        val livePref = Prefs.liveWallpaper
        if (!livePref) return false
        val visible = attached && windowVisibility == View.VISIBLE && visibility == View.VISIBLE && drawWallpaper
        val surfaceValid = width > 0 && height > 0 && area.width() > 0 && area.height() > 0
        return WallpaperPlayback.animating(
            visible = visible,
            displayOn = displayOn,
            exposed = exposed,
            surfaceValid = surfaceValid,
            live = livePref,
            reduceMotion = Prefs.reduceMotion,
        )
    }

    private fun drawWeStatic(canvas: Canvas, aw: Int, ah: Int) {
        val pal = WallpaperPalette.of(C.theme)
        bgPaint.color = pal.bg
        canvas.drawRect(0f, 0f, aw.toFloat(), ah.toFloat(), bgPaint)
        val dynamicShowing = weSupported && !weFailed && weDynamicReady && weAnimatingNow()
        if (dynamicShowing) return
        val b = wePreview
        if (b != null && !b.isRecycled) {
            WePreviewBitmap.drawCover(canvas, b, aw, ah, previewPaint)
        } else {
            // Missing/failed preview: keep the theme base with a subtle accent hint (no text/jank).
            val bottom = blendColor(pal.bg, pal.accent, 0.10f)
            gradientPaint.shader = LinearGradient(
                0f, 0f, 0f, ah.toFloat(), pal.bg, bottom, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, aw.toFloat(), ah.toFloat(), gradientPaint)
            gradientPaint.shader = null
        }
    }

    private fun blendColor(a: Int, b: Int, t: Float): Int {
        val r = (((a ushr 16) and 0xFF) * (1f - t) + ((b ushr 16) and 0xFF) * t).toInt().coerceIn(0, 255)
        val g = (((a ushr 8) and 0xFF) * (1f - t) + ((b ushr 8) and 0xFF) * t).toInt().coerceIn(0, 255)
        val bl = ((a and 0xFF) * (1f - t) + (b and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }

    private fun destroyWeHost() {
        val host = weHost ?: return
        weHost = null
        try {
            host.release()
        } catch (t: Throwable) {
            Log.w(TAG, "Wallpaper Engine host release failed", t)
        }
        try {
            removeView(host)
        } catch (_: Throwable) {
        }
    }

    private fun teardownWe() {
        cancelWePreview()
        destroyWeHost()
        weMode = false
        weActive = null
        weKey = null
        weSupported = false
        weDynamicReady = false
        weFailed = false
        weFallbackReason = null
    }

    // ---- loop ----

    private fun frameTick() {
        if (released || weMode || !animatingNow()) {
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
        if (released || weMode || !liveMode) return false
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
        if (weMode) {
            ticking = false
            handler.removeCallbacks(frameRunnable)
            updateWePlayback()
            return
        }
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
        teardownWe()
        decodeExecutor?.shutdownNow()
        decodeExecutor = null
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
