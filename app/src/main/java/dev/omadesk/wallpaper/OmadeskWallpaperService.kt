package dev.omadesk.wallpaper

import android.content.Context
import android.content.SharedPreferences
import android.app.WallpaperColors
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import dev.omadesk.config.Prefs
import dev.omadesk.ui.Themes
import dev.omadesk.we.WeStore
import dev.omadesk.we.WeType
import dev.omadesk.wm.Wallpaper
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * System live-wallpaper host for the phone's home screen, lock screen and the system picker
 * preview. It shares the pure scene model and [LiveWallpaperRenderer] with the desktop shell,
 * but owns its own worker thread, renderer and phase clock per engine so the picker preview
 * and the active wallpaper never interfere with each other.
 *
 * Every Engine callback only posts work to that engine's [HandlerThread]; drawing and renderer
 * lifecycle run there. Surface validity is guarded synchronously so [onSurfaceDestroyed] waits
 * for an in-flight frame and no frame can start after the surface is gone.
 *
 * When the user has activated an imported Wallpaper Engine project (`Prefs.weWallpaper`), the
 * engine renders it instead of the built-in theme:
 *  - `VIDEO`: muted looping [MediaPlayer] straight onto the engine surface. It owns the surface
 *    while attached, so the Canvas frame loop and every `lockCanvas` call stay off until the
 *    player is released (switch, surface loss, error, shutdown).
 *  - `SCENE`: native GLES3 rendering through [EglSceneRenderer] (its own EGL thread and surface
 *    wrapper, never releasing the service's Surface). While attached, no Canvas frame loop or lock
 *    runs. A renderer/GL failure falls back to the preview/built-in path.
 *  - `PREVIEW` (web with a preview, or the fallback after a video/scene error): static
 *    cover-cropped preview bitmap drawn on Canvas on demand, never per frame.
 *  - No usable preview (for example a web wallpaper on the phone, where there is no Activity to
 *    host a sandboxed WebView, or a missing preview file): the existing built-in renderer runs
 *    unchanged. Stale active ids or unreadable items also fall back to the built-in path.
 * Playback is independent of the desktop `liveWallpaper`/`reduceMotion` switches just like the
 * built-in phone wallpaper: it plays whenever the engine is visible and has a ready surface.
 */
class OmadeskWallpaperService : WallpaperService() {

    private enum class WeMode { NONE, VIDEO, SCENE, PREVIEW }

    private data class WeResolution(
        val key: String?,
        val mode: WeMode,
        val videoFile: File?,
        val previewFile: File?,
        val sceneDir: String? = null,
        val sceneAssetsDir: String? = null,
    )

    private class SceneAttachment(val surface: Surface, val width: Int, val height: Int)

    private val engines = CopyOnWriteArraySet<OmadeskEngine>()
    private var prefs: SharedPreferences? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in WALLPAPER_PREF_KEYS) {
            engines.forEach { it.onPrefsChanged() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Prefs.init(applicationContext)
        val appPrefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = appPrefs
        appPrefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    override fun onCreateEngine(): Engine = OmadeskEngine()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Dynamic themes follow the OS light/dark palette; rebuild them for every live engine.
        engines.forEach { it.onThemeContextChanged() }
    }

    override fun onDestroy() {
        prefs?.unregisterOnSharedPreferenceChangeListener(prefsListener)
        prefs = null
        super.onDestroy()
        engines.toList().forEach { it.shutdown() }
        engines.clear()
    }

    private inner class OmadeskEngine : Engine() {

        private val surfaceLock = Any()
        @Volatile private var surfaceValid = false
        private var holderRef: SurfaceHolder? = null
        @Volatile private var surfaceGen = 0
        private var nextSurfaceGen = 0
        @Volatile private var sizedGen = -1

        private lateinit var workerThread: HandlerThread
        private lateinit var handler: Handler
        private lateinit var renderer: LiveWallpaperRenderer
        private val phaseClock = PhaseClock()

        // Worker-thread state.
        private var spec: WallpaperSpec? = null
        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var animating = false
        private var useHardwareCanvas = true

        // Wallpaper Engine source state. All fields are touched on the worker thread only.
        @Volatile private var weMode = WeMode.NONE
        private var weKey: String? = null
        private var weLastResolvedKey: String? = null
        private var weFailedVideoKey: String? = null
        private var weFailedSceneKey: String? = null
        private var weFailedPreviewKey: String? = null
        private var weVideoFile: File? = null
        private var weSceneDir: String? = null
        private var weSceneAssetsDir: String? = null
        private var wePreviewFile: File? = null
        private var wePreview: Bitmap? = null
        private var wePreviewDecodeKey: String? = null

        private var mediaPlayer: MediaPlayer? = null
        private var mediaPrepared = false
        private var mediaGen = 0L
        private var mediaSurfaceGen = -1
        private var mediaKey: String? = null

        @Volatile private var sceneRenderer: EglSceneRenderer? = null
        private var sceneGen = 0L
        private var sceneKey: String? = null

        @Volatile private var visible = false
        @Volatile private var released = false
        @Volatile private var shutdownStarted = false
        @Volatile private var currentPalette: WallpaperPalette? = null

        private val mainHandler = Handler(Looper.getMainLooper())
        private val frameRunnable = Runnable { frameTick() }
        private val reloadRunnable = Runnable { reloadFromPrefs() }
        private var nextFrameAtMs = 0L
        private var rendererDensity = 0f

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            Prefs.init(applicationContext)
            setTouchEventsEnabled(false)
            setOffsetNotificationsEnabled(false)

            workerThread = HandlerThread("omadesk-wallpaper")
            workerThread.start()
            handler = Handler(workerThread.looper)

            currentPalette = readPalette()
            rendererDensity = currentDensity()
            renderer = newRenderer(rendererDensity)

            engines.add(this)
        }

        override fun onComputeColors(): WallpaperColors? {
            val p = currentPalette ?: readPalette()
            val hints = if (p.supportsDarkText()) {
                WallpaperColors.HINT_SUPPORTS_DARK_TEXT
            } else {
                WallpaperColors.HINT_SUPPORTS_DARK_THEME
            }
            return WallpaperColors(Color.valueOf(p.bg), Color.valueOf(p.accent), Color.valueOf(p.ok), hints)
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            if (shutdownStarted || !::handler.isInitialized) return
            val gen = synchronized(surfaceLock) {
                holderRef = holder
                surfaceValid = false
                surfaceGen = ++nextSurfaceGen
                surfaceGen
            }
            handler.removeCallbacks(frameRunnable)
            handler.post {
                if (released) return@post
                val current = synchronized(surfaceLock) {
                    surfaceGen == gen && holderRef === holder
                }
                if (current) {
                    stopFrames()
                    releasePlayer()
                    releaseSceneOnWorker()
                    surfaceWidth = 0
                    surfaceHeight = 0
                    phaseClock.advance(SystemClock.uptimeMillis(), false)
                }
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (shutdownStarted || !::handler.isInitialized) return
            val gen = synchronized(surfaceLock) {
                if (holderRef !== holder) {
                    holderRef = holder
                    surfaceValid = false
                    surfaceGen = ++nextSurfaceGen
                }
                surfaceGen
            }
            handler.post { handleSurfaceReady(holder, gen, width, height) }
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            if (shutdownStarted || !::handler.isInitialized) return
            handler.post { redrawNeededOnWorker(holder) }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            if (!::handler.isInitialized) return
            val current = synchronized(surfaceLock) {
                if (holderRef === holder) {
                    holderRef = null
                    surfaceValid = false
                    surfaceGen = ++nextSurfaceGen
                    true
                } else {
                    // Tolerate duplicate destroy callbacks, but ignore a stale holder that was
                    // already replaced by a newer surface.
                    holderRef == null
                }
            }
            if (!current) return
            // Prevent queued frame callbacks from starting; any draw already holding surfaceLock
            // has completed before the synchronized block above returned.
            handler.removeCallbacks(frameRunnable)
            if (shutdownStarted) return
            val activeWe = weMode != WeMode.NONE
            if (weMode == WeMode.SCENE) {
                // Destroy the EGL surface wrapper before the framework tears down holder.surface;
                // waiting is bounded by EglSceneRenderer's detach latch.
                try {
                    sceneRenderer?.detach(holder.surface, block = true)
                } catch (_: Exception) {
                }
            }
            val latch = if (activeWe) java.util.concurrent.CountDownLatch(1) else null
            val posted = handler.post {
                try {
                    if (released) return@post
                    stopFrames()
                    releasePlayer()
                    releaseSceneOnWorker()
                    phaseClock.advance(SystemClock.uptimeMillis(), false)
                } finally {
                    latch?.countDown()
                }
            }
            if (!posted) latch?.countDown()
            if (latch != null) {
                try {
                    latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            if (shutdownStarted || !::handler.isInitialized) return
            this.visible = visible
            if (!visible) {
                handler.removeCallbacks(frameRunnable)
            }
            handler.post { handleVisibilityOnWorker(visible) }
        }

        override fun onDestroy() {
            shutdown()
            super.onDestroy()
        }

        internal fun onPrefsChanged() {
            if (shutdownStarted || !::handler.isInitialized) return
            handler.removeCallbacks(reloadRunnable)
            handler.postDelayed(reloadRunnable, 50L)
        }

        internal fun onThemeContextChanged() {
            if (shutdownStarted || !::handler.isInitialized) return
            handler.removeCallbacks(reloadRunnable)
            handler.postDelayed(reloadRunnable, 50L)
        }

        internal fun shutdown() {
            if (shutdownStarted) return
            shutdownStarted = true
            released = true
            engines.remove(this)
            if (::handler.isInitialized) {
                handler.removeCallbacks(frameRunnable)
                handler.removeCallbacks(reloadRunnable)
            }
            val activeWe = weMode != WeMode.NONE
            if (weMode == WeMode.SCENE) {
                try {
                    sceneRenderer?.detach(null, block = true)
                } catch (_: Exception) {
                }
            }
            // Invalidate the surface synchronously and wait for any in-flight draw to finish.
            synchronized(surfaceLock) {
                surfaceValid = false
                holderRef = null
                surfaceGen = ++nextSurfaceGen
            }
            if (::handler.isInitialized) {
                val latch = if (activeWe) java.util.concurrent.CountDownLatch(1) else null
                val cleanup = Runnable {
                    try {
                        handler.removeCallbacks(frameRunnable)
                        handler.removeCallbacks(reloadRunnable)
                        releasePlayer()
                        releaseSceneOnWorker()
                        recyclePreview()
                        if (::renderer.isInitialized) {
                            renderer.onPhotoReady = null
                            renderer.release()
                        }
                        if (::workerThread.isInitialized) {
                            workerThread.quitSafely()
                        }
                    } finally {
                        latch?.countDown()
                    }
                }
                if (!handler.post(cleanup)) {
                    latch?.countDown()
                    cleanupOnCallerThread()
                }
                if (latch != null) {
                    try {
                        latch.await(2500, java.util.concurrent.TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            } else {
                cleanupOnCallerThread()
            }
        }

        private fun cleanupOnCallerThread() {
            releasePlayer()
            releaseSceneOnWorker()
            recyclePreview()
            if (::renderer.isInitialized) {
                renderer.onPhotoReady = null
                renderer.release()
            }
            if (::workerThread.isInitialized) {
                workerThread.quitSafely()
            }
        }

        private fun handleSurfaceReady(
            holder: SurfaceHolder,
            gen: Int,
            width: Int,
            height: Int,
        ) {
            if (released) return
            val matches = synchronized(surfaceLock) {
                surfaceGen == gen && holderRef === holder
            }
            if (!matches) return
            if (width <= 0 || height <= 0) {
                synchronized(surfaceLock) {
                    if (surfaceGen == gen && holderRef === holder) {
                        surfaceValid = false
                    }
                }
                handler.removeCallbacks(frameRunnable)
                animating = false
                if (weMode == WeMode.VIDEO) pauseVideoOnWorker()
                if (weMode == WeMode.SCENE) sceneRenderer?.setPlaying(false)
                return
            }

            surfaceWidth = width
            surfaceHeight = height
            useHardwareCanvas = true
            val mode = refreshSource()
            if (released) return
            val fresh = spec ?: return

            val stillCurrent = synchronized(surfaceLock) {
                if (surfaceGen == gen && holderRef === holder) {
                    sizedGen = gen
                    surfaceValid = true
                    true
                } else {
                    false
                }
            }
            if (!stillCurrent) return

            stopFrames()
            if (!visible) return

            if (mode != WeMode.NONE) {
                when (mode) {
                    WeMode.VIDEO -> syncVideoPlayback()
                    WeMode.SCENE -> syncScenePlayback()
                    WeMode.PREVIEW -> drawPreviewNow()
                    WeMode.NONE -> Unit
                }
                return
            }

            replaceRendererIfDensityChanged()
            renderer.setSpec(fresh, width, height)
            val animate = shouldAnimateNow()
            val time = phaseClock.advance(SystemClock.uptimeMillis(), animate)
            if (!drawFrame(time)) {
                stopFrames()
                return
            }
            if (animate && shouldAnimateNow()) {
                animating = true
                scheduleNextFrame()
            } else {
                stopFrames()
            }
        }

        private fun handleVisibilityOnWorker(show: Boolean) {
            if (released) return
            // A newer onVisibilityChanged callback has already superseded this one.
            if (show != visible) return
            if (!show) {
                stopFrames()
                if (weMode == WeMode.VIDEO) pauseVideoOnWorker()
                if (weMode == WeMode.SCENE) sceneRenderer?.setPlaying(false)
                phaseClock.advance(SystemClock.uptimeMillis(), false)
                return
            }

            stopFrames()
            val mode = refreshSource()
            if (released) return
            val fresh = spec ?: return

            val ready = revalidateSurfaceIfAttached()
            if (mode != WeMode.NONE) {
                if (!ready) {
                    // Anchor the clock while waiting for the surface.
                    phaseClock.advance(SystemClock.uptimeMillis(), false)
                    return
                }
                when (mode) {
                    WeMode.VIDEO -> syncVideoPlayback()
                    WeMode.SCENE -> syncScenePlayback()
                    WeMode.PREVIEW -> drawPreviewNow()
                    WeMode.NONE -> Unit
                }
                return
            }
            if (!ready) {
                // Anchor the clock while waiting for the surface.
                phaseClock.advance(SystemClock.uptimeMillis(), false)
                return
            }
            replaceRendererIfDensityChanged()
            renderer.setSpec(fresh, surfaceWidth, surfaceHeight)
            val animate = shouldAnimateNow()
            val time = phaseClock.advance(SystemClock.uptimeMillis(), animate)
            if (!drawFrame(time)) {
                stopFrames()
                return
            }
            if (animate && shouldAnimateNow()) {
                animating = true
                scheduleNextFrame()
            } else {
                stopFrames()
            }
        }

        private fun reloadFromPrefs() {
            if (released) return
            val mode = refreshSource()
            if (released) return
            val fresh = spec ?: return
            if (surfaceWidth <= 0 || surfaceHeight <= 0) {
                stopFrames()
                if (mode == WeMode.VIDEO) pauseVideoOnWorker()
                if (mode == WeMode.SCENE) sceneRenderer?.setPlaying(false)
                return
            }

            val ready = revalidateSurfaceIfAttached()
            stopFrames()
            if (mode != WeMode.NONE) {
                if (!ready || !visible) {
                    phaseClock.advance(SystemClock.uptimeMillis(), false)
                    return
                }
                when (mode) {
                    WeMode.VIDEO -> syncVideoPlayback()
                    WeMode.SCENE -> syncScenePlayback()
                    WeMode.PREVIEW -> drawPreviewNow()
                    WeMode.NONE -> Unit
                }
                return
            }
            if (!ready || !visible) {
                phaseClock.advance(SystemClock.uptimeMillis(), false)
                return
            }
            replaceRendererIfDensityChanged()
            renderer.setSpec(fresh, surfaceWidth, surfaceHeight)
            val animate = shouldAnimateNow()
            val time = phaseClock.advance(SystemClock.uptimeMillis(), animate)
            if (!drawFrame(time)) {
                stopFrames()
                return
            }
            if (animate && shouldAnimateNow()) {
                animating = true
                scheduleNextFrame()
            } else {
                stopFrames()
            }
        }

        private fun redrawNeededOnWorker(holder: SurfaceHolder) {
            if (released || !visible) return
            if (!revalidateSurfaceIfAttached(holder)) return
            if (spec == null) {
                val mode = refreshSource(notifyPalette = false)
                if (released) return
                when (mode) {
                    WeMode.VIDEO -> return
                    WeMode.SCENE -> {
                        syncScenePlayback()
                        return
                    }
                    WeMode.PREVIEW -> {
                        drawPreviewNow()
                        return
                    }
                    WeMode.NONE -> {
                        val fresh = spec ?: return
                        renderer.setSpec(fresh, surfaceWidth, surfaceHeight)
                    }
                }
            } else {
                when (weMode) {
                    WeMode.VIDEO -> return
                    WeMode.SCENE -> {
                        syncScenePlayback()
                        return
                    }
                    WeMode.PREVIEW -> {
                        drawPreviewNow()
                        return
                    }
                    WeMode.NONE -> Unit
                }
            }
            val animate = shouldAnimateNow()
            val time = phaseClock.advance(SystemClock.uptimeMillis(), animate)
            if (!drawFrame(time)) {
                stopFrames()
                return
            }
            if (animate && !animating && shouldAnimateNow()) {
                animating = true
                scheduleNextFrame()
            }
        }

        private fun onPhotoReadyOnWorker() {
            if (weMode != WeMode.NONE) return
            if (released || !visible || !surfaceIsValidForDraw()) return
            if (surfaceWidth <= 0 || surfaceHeight <= 0) return
            val animate = shouldAnimateNow()
            val time = phaseClock.advance(SystemClock.uptimeMillis(), animate)
            if (!drawFrame(time)) {
                stopFrames()
                return
            }
            if (animate && !animating && shouldAnimateNow()) {
                animating = true
                scheduleNextFrame()
            }
        }

        private fun surfaceIsValidForDraw(): Boolean = surfaceValid && sizedGen == surfaceGen && surfaceWidth > 0 && surfaceHeight > 0

        /**
         * Marks the current surface valid again when it is still attached and has a usable size.
         * Used by redraw/visibility/config paths so a transient frame error can recover without
         * waiting for the framework to recreate the surface.
         */
        private fun revalidateSurfaceIfAttached(holder: SurfaceHolder? = null): Boolean {
            synchronized(surfaceLock) {
                val current = holderRef ?: return false
                if (holder != null && current !== holder) return false
                if (sizedGen != surfaceGen) return false
                if (surfaceWidth <= 0 || surfaceHeight <= 0) return false
                surfaceValid = true
                return true
            }
        }

        private fun shouldAnimateNow(): Boolean {
            if (released || !visible || weMode != WeMode.NONE || surfaceWidth <= 0 || surfaceHeight <= 0) return false
            val s = spec ?: return false
            return s.live && !s.reduceMotion && surfaceValid
        }

        private fun stopFrames() {
            handler.removeCallbacks(frameRunnable)
            animating = false
            nextFrameAtMs = 0L
            phaseClock.advance(SystemClock.uptimeMillis(), false)
        }

        private fun currentDensity(): Float = try {
            displayOrAppContext().resources.displayMetrics.density.takeIf { it > 0f }
                ?: applicationContext.resources.displayMetrics.density.takeIf { it > 0f }
                ?: 1f
        } catch (_: Exception) {
            applicationContext.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        }

        private fun newRenderer(density: Float): LiveWallpaperRenderer {
            val r = LiveWallpaperRenderer(density)
            r.onPhotoReady = {
                if (!released && ::handler.isInitialized) {
                    handler.post { onPhotoReadyOnWorker() }
                }
            }
            return r
        }

        private fun replaceRendererIfDensityChanged() {
            if (!::renderer.isInitialized) return
            val next = currentDensity()
            if (next == rendererDensity) return
            renderer.onPhotoReady = null
            renderer.release()
            rendererDensity = next
            renderer = newRenderer(next)
        }

        private fun scheduleNextFrame() {
            if (!shouldAnimateNow()) {
                stopFrames()
                return
            }
            val now = SystemClock.uptimeMillis()
            if (nextFrameAtMs <= now) nextFrameAtMs = now + WallpaperScenes.FRAME_INTERVAL_MS
            val delay = (nextFrameAtMs - now).coerceAtLeast(0L)
            handler.removeCallbacks(frameRunnable)
            handler.postDelayed(frameRunnable, delay)
            nextFrameAtMs += WallpaperScenes.FRAME_INTERVAL_MS
        }

        private fun frameTick() {
            if (released) return
            if (weMode != WeMode.NONE) {
                stopFrames()
                return
            }
            if (!shouldAnimateNow()) {
                stopFrames()
                return
            }
            val time = phaseClock.advance(SystemClock.uptimeMillis(), true)
            if (!drawFrame(time)) {
                stopFrames()
                return
            }
            if (shouldAnimateNow()) {
                animating = true
                scheduleNextFrame()
            } else {
                stopFrames()
            }
        }

        /**
         * Locks, draws and posts one frame while holding [surfaceLock]. A concurrent
         * [onSurfaceDestroyed] or [shutdown] waits here for the in-flight frame to finish, and
         * cannot observe a draw starting afterwards because [surfaceValid] is checked inside.
         * Returns true only when a frame was posted successfully.
         */
        private fun drawFrame(timeMs: Long): Boolean {
            synchronized(surfaceLock) {
                // MediaPlayer owns the surface in WE video mode; never lock it on the Canvas path.
                if (weMode != WeMode.NONE) return false
                if (!surfaceValid) return false
                val holder = holderRef ?: run {
                    surfaceValid = false
                    return false
                }
                var canvas: Canvas? = null
                if (useHardwareCanvas) {
                    try {
                        canvas = holder.lockHardwareCanvas()
                    } catch (e: Exception) {
                        useHardwareCanvas = false
                        Log.w(TAG, "lockHardwareCanvas unavailable, using lockCanvas", e)
                    } catch (e: LinkageError) {
                        useHardwareCanvas = false
                        Log.w(TAG, "lockHardwareCanvas linkage error, using lockCanvas", e)
                    }
                }
                if (canvas == null) {
                    try {
                        canvas = holder.lockCanvas()
                    } catch (e: Exception) {
                        Log.w(TAG, "lockCanvas failed", e)
                    }
                }
                if (canvas == null) {
                    // Treat a null lock (or exception) as surface loss; never spin on a dead surface.
                    surfaceValid = false
                    return false
                }
                var ok = true
                try {
                    renderer.draw(canvas, timeMs)
                } catch (e: Exception) {
                    Log.w(TAG, "wallpaper draw failed", e)
                    surfaceValid = false
                    ok = false
                } catch (e: LinkageError) {
                    Log.w(TAG, "wallpaper draw linkage error", e)
                    surfaceValid = false
                    ok = false
                } finally {
                    try {
                        holder.unlockCanvasAndPost(canvas)
                    } catch (e: Exception) {
                        Log.w(TAG, "unlockCanvasAndPost failed", e)
                        surfaceValid = false
                        ok = false
                    }
                }
                return ok && surfaceValid
            }
        }

        /**
         * Resolves the active Wallpaper Engine source plus the built-in spec on the worker thread.
         * The built-in spec is always rebuilt so palette notifications keep working in every mode.
         */
        private fun refreshSource(notifyPalette: Boolean = true): WeMode {
            val oldPalette = spec?.palette
            val fresh = buildSpec()
            spec = fresh
            if (notifyPalette && oldPalette != fresh.palette) notifyColorsOnMain()

            var previewAttempt = 0
            while (true) {
                val res = resolveWe()
                applyWeState(res)
                if (released) return weMode
                if (res.mode == WeMode.PREVIEW && surfaceWidth > 0 && surfaceHeight > 0) {
                    if (!ensurePreviewBitmap(res.previewFile, surfaceWidth, surfaceHeight)) {
                        if (released) return weMode
                        val preview = res.previewFile
                        if (preview != null && previewAttempt == 0) {
                            // The preview exists but cannot be decoded: fall back to built-in.
                            weFailedPreviewKey = previewFileKey(preview)
                            recyclePreview()
                            wePreviewDecodeKey = null
                            previewAttempt++
                            continue
                        }
                    }
                }
                return weMode
            }
        }

        private fun resolveWe(): WeResolution {
            val active = try {
                WeStore.active(applicationContext)
            } catch (e: Exception) {
                Log.w(TAG, "WE library lookup failed", e)
                null
            }
            if (active == null) {
                weLastResolvedKey = null
                weFailedVideoKey = null
                weFailedSceneKey = null
                weFailedPreviewKey = null
                return WeResolution(null, WeMode.NONE, null, null)
            }
            val type = active.item.type
            val entry = active.entryFile?.takeIf { it.isFile && it.length() > 0L }
            val preview = active.previewFile?.takeIf { it.isFile && it.length() > 0L }
            val sceneFile = if (type == WeType.SCENE) {
                (active.scenePkgFile ?: active.entryFile)?.takeIf { it.isFile && it.length() > 0L }
            } else {
                null
            }
            val key = buildString {
                append(Prefs.weWallpaper)
                append('|').append(Prefs.weRevision)
                append('|').append(type.name)
                append('|').append(active.item.id)
                append('|').append(active.dir.absolutePath)
                append('|').append(active.assetsDir?.absolutePath ?: "-")
                append('|').append(entry?.absolutePath ?: "-")
                append('|').append(entry?.length() ?: 0L)
                append('|').append(sceneFile?.absolutePath ?: "-")
                append('|').append(sceneFile?.length() ?: 0L)
                append('|').append(preview?.absolutePath ?: "-")
                append('|').append(preview?.length() ?: 0L)
            }
            if (key != weLastResolvedKey) {
                weLastResolvedKey = key
                weFailedVideoKey = null
                weFailedSceneKey = null
                weFailedPreviewKey = null
            }
            if (type == WeType.VIDEO && entry != null && weFailedVideoKey != key) {
                return WeResolution(key, WeMode.VIDEO, entry, preview)
            }
            val sceneDirsSafe = if (type == WeType.SCENE && sceneFile != null) {
                try {
                    val appDir = java.io.File(applicationContext.applicationInfo.dataDir).canonicalFile
                    val projectDir = active.dir.canonicalFile
                    fun inside(dir: java.io.File): Boolean {
                        val prefix = if (appDir.path.endsWith(java.io.File.separator)) appDir.path else appDir.path + java.io.File.separator
                        return dir.path.startsWith(prefix)
                    }
                    projectDir.isDirectory && inside(projectDir) &&
                        (active.assetsDir == null || active.assetsDir!!.canonicalFile.let { it.isDirectory && inside(it) })
                } catch (_: Throwable) {
                    false
                }
            } else {
                false
            }
            if (type == WeType.SCENE && sceneFile != null && weFailedSceneKey != key && sceneDirsSafe) {
                // Native GLES3 scene via Apolline; if it cannot start, onFallback marks this key
                // failed and the next resolution falls through to the preview/built-in path.
                return WeResolution(
                    key = key,
                    mode = WeMode.SCENE,
                    videoFile = null,
                    previewFile = preview,
                    sceneDir = active.dir.absolutePath,
                    sceneAssetsDir = active.assetsDir?.absolutePath,
                )
            }
            if (preview != null && previewFileKey(preview) != weFailedPreviewKey) {
                // WEB (no Activity on a phone wallpaper surface), a failed VIDEO/SCENE, or a
                // scene without native support share the static preview fallback.
                return WeResolution(key, WeMode.PREVIEW, null, preview)
            }
            return WeResolution(key, WeMode.NONE, null, null)
        }

        private fun applyWeState(res: WeResolution) {
            if (res.mode != WeMode.NONE) stopFrames()
            val samePreview = res.mode == WeMode.PREVIEW &&
                res.key == weKey && res.previewFile == wePreviewFile
            if (!samePreview) {
                recyclePreview()
                wePreviewDecodeKey = null
            }
            if (mediaPlayer != null && (res.mode != WeMode.VIDEO || res.key != mediaKey)) {
                releasePlayer()
            }
            if (sceneRenderer != null && (res.mode != WeMode.SCENE || res.key != sceneKey)) {
                releaseSceneOnWorker()
            }
            weMode = res.mode
            weKey = res.key
            weVideoFile = if (res.mode == WeMode.VIDEO) res.videoFile else null
            weSceneDir = if (res.mode == WeMode.SCENE) res.sceneDir else null
            weSceneAssetsDir = if (res.mode == WeMode.SCENE) res.sceneAssetsDir else null
            wePreviewFile = res.previewFile
        }

        private fun previewFileKey(file: File): String =
            file.absolutePath + "|" + file.length() + "|" + file.lastModified()

        private fun previewDecodeKey(file: File, width: Int, height: Int): String =
            previewFileKey(file) + "|" + width + "x" + height

        private fun ensurePreviewBitmap(file: File?, width: Int, height: Int): Boolean {
            val f = file ?: return false
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val key = previewDecodeKey(f, w, h)
            if (wePreviewDecodeKey == key) return wePreview?.let { !it.isRecycled } ?: false
            wePreviewDecodeKey = key
            val decoded = WePreviewBitmap.load(f, w, h)
            if (released) {
                if (decoded != null && !decoded.isRecycled) decoded.recycle()
                return false
            }
            if (decoded != null) {
                // Drop the old reference without recycling: the render thread may still be
                // uploading it from the previous frame. GC reclaims it once unreferenced.
                wePreview = decoded
                return true
            }
            return wePreview?.let { !it.isRecycled } ?: false
        }

        private fun recyclePreview() {
            wePreview = null
        }

        private fun mediaSurfaceStillReady(): Boolean = synchronized(surfaceLock) {
            surfaceValid && holderRef != null && sizedGen == surfaceGen &&
                mediaSurfaceGen == surfaceGen && surfaceWidth > 0 && surfaceHeight > 0
        }

        private fun syncVideoPlayback() {
            if (released || weMode != WeMode.VIDEO) return
            val key = weKey ?: return
            val file = weVideoFile ?: return
            if (!visible) {
                pauseVideoOnWorker()
                return
            }
            val p = mediaPlayer
            if (p != null) {
                if (mediaKey != key || !mediaSurfaceStillReady()) {
                    releasePlayer()
                } else if (mediaPrepared) {
                    startPlayerOnWorker(mediaGen)
                    return
                } else {
                    // Still preparing on the current surface; onPrepared will start playback.
                    return
                }
            }
            createAndPreparePlayer(file, key)
        }

        private fun createAndPreparePlayer(file: File, key: String) {
            if (released || weMode != WeMode.VIDEO || !visible) return
            var created: MediaPlayer? = null
            var gen = 0L
            try {
                // Borrow the current Surface under surfaceLock, then release the lock before
                // MediaPlayer construction/datasource/prepare work so surface callbacks on the
                // main thread cannot be stalled by disk or codec setup.
                val borrowed = synchronized(surfaceLock) {
                    if (released || weMode != WeMode.VIDEO || !visible) return
                    if (mediaPlayer != null) return
                    if (!surfaceValid || sizedGen != surfaceGen) return
                    val holder = holderRef ?: return
                    val surface = try {
                        holder.surface
                    } catch (e: Exception) {
                        Log.w(TAG, "WE surface unavailable", e)
                        null
                    } ?: return
                    if (!surface.isValid) return
                    Triple(surface, surfaceGen, key)
                }
                val surface = borrowed.first
                val surfaceGenAtStart = borrowed.second
                if (!surface.isValid) return

                gen = ++mediaGen
                mediaPrepared = false
                mediaSurfaceGen = surfaceGenAtStart
                mediaKey = key
                val player = MediaPlayer()
                created = player
                mediaPlayer = player
                player.setVolume(0f, 0f)
                player.setLooping(true)
                player.setOnPreparedListener { mp ->
                    // MediaPlayer usually calls back on this worker looper; post defensively so
                    // all player state changes stay confined to the engine worker thread.
                    handler.post {
                        if (!released && gen == mediaGen && mp === mediaPlayer) {
                            onMediaPrepared(gen)
                        }
                    }
                }
                player.setOnCompletionListener { mp ->
                    if (!released && mp === mediaPlayer) {
                        handler.post {
                            if (!released && mp === mediaPlayer) startPlayerOnWorker(gen)
                        }
                    }
                }
                player.setOnErrorListener { mp, what, extra ->
                    if (released || mp !== mediaPlayer || gen != mediaGen) {
                        return@setOnErrorListener true
                    }
                    Log.w(TAG, "WE video playback error what=$what extra=$extra")
                    handler.post {
                        if (!released && mp === mediaPlayer && gen == mediaGen) {
                            handleVideoFailureOnWorker(key)
                        }
                    }
                    true
                }
                player.setDataSource(file.absolutePath)
                // Re-check the borrowed surface is still the current one before binding it.
                if (!mediaSurfaceStillReady()) {
                    releasePlayer()
                    return
                }
                player.setSurface(surface)
                // Wallpapers fill the screen: crop the overhang instead of distorting the video.
                try {
                    player.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                } catch (_: Exception) {
                }
                player.prepareAsync()
            } catch (e: Exception) {
                Log.w(TAG, "WE video setup failed", e)
                failMediaSetup(key, created)
            } catch (e: LinkageError) {
                Log.w(TAG, "WE video linkage error", e)
                failMediaSetup(key, created)
            }
        }

        private fun failMediaSetup(key: String, created: MediaPlayer?) {
            val current = created != null && mediaPlayer === created
            val surfaceLost = !mediaSurfaceStillReady()
            if (created != null) {
                if (current) {
                    releasePlayer()
                } else {
                    try {
                        created.release()
                    } catch (_: Exception) {
                    }
                }
            }
            if (!released && !surfaceLost) handleVideoFailureOnWorker(key)
        }

        private fun onMediaPrepared(gen: Long) {
            if (released || gen != mediaGen) return
            if (mediaPlayer == null) return
            if (weMode != WeMode.VIDEO) return
            mediaPrepared = true
            if (visible && mediaKey == weKey) startPlayerOnWorker(gen)
        }

        private fun startPlayerOnWorker(gen: Long) {
            if (released || gen != mediaGen || !mediaPrepared) return
            val p = mediaPlayer ?: return
            if (weMode != WeMode.VIDEO || !visible || mediaKey != weKey) return
            if (!mediaSurfaceStillReady()) return
            try {
                if (!p.isPlaying) p.start()
            } catch (e: Exception) {
                Log.w(TAG, "WE video start failed", e)
                if (released || gen != mediaGen || p !== mediaPlayer) return
                val key = mediaKey ?: weKey
                releasePlayer()
                if (key != null) handleVideoFailureOnWorker(key)
            }
        }

        private fun pauseVideoOnWorker() {
            val p = mediaPlayer ?: return
            if (!mediaPrepared) return
            try {
                if (p.isPlaying) p.pause()
            } catch (e: Exception) {
                Log.w(TAG, "WE video pause failed", e)
                releasePlayer()
            }
        }

        private fun sceneAttachmentNow(): SceneAttachment? = synchronized(surfaceLock) {
            if (released || weMode != WeMode.SCENE) return null
            if (!surfaceValid || holderRef == null || sizedGen != surfaceGen) return null
            if (surfaceWidth <= 0 || surfaceHeight <= 0) return null
            val surface = try {
                holderRef?.surface
            } catch (e: Exception) {
                Log.w(TAG, "WE scene surface unavailable", e)
                null
            } ?: return null
            if (!surface.isValid) return null
            SceneAttachment(surface, surfaceWidth, surfaceHeight)
        }

        private fun syncScenePlayback() {
            if (released || weMode != WeMode.SCENE) return
            val key = weKey ?: return
            val dir = weSceneDir ?: return
            if (!visible) {
                sceneRenderer?.let { if (sceneKey == key) it.setPlaying(false) }
                return
            }
            val attachment = sceneAttachmentNow()
            if (attachment == null) {
                sceneRenderer?.setPlaying(false)
                return
            }
            var renderer = sceneRenderer?.takeIf { sceneKey == key }
            if (renderer == null) {
                if (sceneRenderer != null) releaseSceneOnWorker()
                renderer = createSceneRenderer(key, dir, weSceneAssetsDir)
                if (renderer == null) {
                    weFailedSceneKey = key
                    rebuildAfterWeFailureOnWorker()
                    return
                }
            }
            // attach() only creates/updates EglSceneRenderer's own EGLSurface wrapper; the
            // WallpaperService's Surface is owned by the framework and is never released here.
            renderer.attach(attachment.surface, attachment.width, attachment.height)
            renderer.setPlaying(true)
        }

        private fun createSceneRenderer(key: String, dir: String, assetsDir: String?): EglSceneRenderer? {
            val gen = ++sceneGen
            val renderer = try {
                EglSceneRenderer(
                    projectDir = dir,
                    assetsDir = assetsDir,
                    onFallback = { reason ->
                        // EglSceneRenderer posts fallbacks on the main looper; move all state
                        // changes back to this engine's worker and ignore stale renderers.
                        handler.post {
                            if (!released && gen == sceneGen && weMode == WeMode.SCENE && weKey == key) {
                                handleSceneFailureOnWorker(gen, key, reason)
                            }
                        }
                    },
                    onFirstFrame = {
                        // Palette/colors come from the theme spec and are already published.
                    },
                )
            } catch (e: Exception) {
                Log.w(TAG, "WE scene renderer setup failed", e)
                null
            } catch (e: LinkageError) {
                Log.w(TAG, "WE scene renderer linkage error", e)
                null
            }
            if (renderer == null) return null
            sceneRenderer = renderer
            sceneKey = key
            return renderer
        }

        private fun handleSceneFailureOnWorker(gen: Long, key: String, reason: String) {
            if (released || gen != sceneGen) return
            if (weMode != WeMode.SCENE || weKey != key) return
            Log.w(TAG, "WE scene failed, falling back to preview: $reason")
            releaseSceneOnWorker()
            weFailedSceneKey = key
            rebuildAfterWeFailureOnWorker()
        }

        /**
         * Stops the native scene renderer, removes its EGL surface wrapper and destroys its EGL
         * context/thread. Never touches the service's Surface and never runs under [surfaceLock]:
         * the renderer has its own thread, and the detach message is queued ahead of the blocking
         * release so cleanup (including EGL surface destruction) completes before returning.
         */
        private fun releaseSceneOnWorker() {
            sceneGen++
            val r = sceneRenderer
            sceneRenderer = null
            sceneKey = null
            if (r == null) return
            try {
                r.detach(null, block = false)
            } catch (_: Exception) {
            }
            try {
                r.release(block = true)
            } catch (_: Exception) {
            }
        }

        private fun handleVideoFailureOnWorker(key: String) {
            if (released) return
            if (weMode != WeMode.VIDEO) return
            if (weKey != key) return
            releasePlayer()
            weFailedVideoKey = key
            rebuildAfterWeFailureOnWorker()
        }

        private fun rebuildAfterWeFailureOnWorker() {
            if (released) return
            stopFrames()
            val mode = refreshSource(notifyPalette = false)
            if (released) return
            val ready = surfaceWidth > 0 && surfaceHeight > 0 && revalidateSurfaceIfAttached()
            if (mode == WeMode.PREVIEW) {
                if (ready && visible) drawPreviewNow()
                return
            }
            if (mode == WeMode.VIDEO || mode == WeMode.SCENE) return
            // Built-in fallback when no preview is available (or it could not be decoded).
            if (!ready || !visible) return
            replaceRendererIfDensityChanged()
            val fresh = spec ?: return
            renderer.setSpec(fresh, surfaceWidth, surfaceHeight)
            val animate = shouldAnimateNow()
            val time = phaseClock.advance(SystemClock.uptimeMillis(), animate)
            if (!drawFrame(time)) {
                stopFrames()
                return
            }
            if (animate && shouldAnimateNow()) {
                animating = true
                scheduleNextFrame()
            } else {
                stopFrames()
            }
        }

        private fun releasePlayer() {
            mediaGen++
            val p = mediaPlayer
            mediaPlayer = null
            mediaPrepared = false
            mediaSurfaceGen = -1
            mediaKey = null
            if (p == null) return
            try {
                p.setOnPreparedListener(null)
            } catch (_: Exception) {
            }
            try {
                p.setOnErrorListener(null)
            } catch (_: Exception) {
            }
            try {
                p.setOnCompletionListener(null)
            } catch (_: Exception) {
            }
            try {
                p.setSurface(null)
            } catch (_: Exception) {
            }
            try {
                p.release()
            } catch (_: Exception) {
            }
        }

        private fun drawPreviewNow() {
            if (released || weMode != WeMode.PREVIEW) return
            if (surfaceWidth > 0 && surfaceHeight > 0) {
                ensurePreviewBitmap(wePreviewFile, surfaceWidth, surfaceHeight)
            }
            if (released) return
            val bmp = wePreview?.takeIf { !it.isRecycled }
            val fallbackColor = currentPalette?.bg ?: Color.BLACK
            drawPreviewFrame { canvas, w, h ->
                if (bmp != null) {
                    canvas.drawColor(Color.BLACK)
                    WePreviewBitmap.drawCover(canvas, bmp, w, h)
                } else {
                    canvas.drawColor(fallbackColor)
                }
            }
        }

        private fun drawPreviewFrame(draw: (Canvas, Int, Int) -> Unit): Boolean {
            synchronized(surfaceLock) {
                if (released || weMode != WeMode.PREVIEW) return false
                if (!surfaceValid) return false
                val holder = holderRef ?: run {
                    surfaceValid = false
                    return false
                }
                val w = surfaceWidth
                val h = surfaceHeight
                if (w <= 0 || h <= 0) return false
                var canvas: Canvas? = null
                if (useHardwareCanvas) {
                    try {
                        canvas = holder.lockHardwareCanvas()
                    } catch (e: Exception) {
                        useHardwareCanvas = false
                        Log.w(TAG, "lockHardwareCanvas unavailable, using lockCanvas", e)
                    } catch (e: LinkageError) {
                        useHardwareCanvas = false
                        Log.w(TAG, "lockHardwareCanvas linkage error, using lockCanvas", e)
                    }
                }
                if (canvas == null) {
                    try {
                        canvas = holder.lockCanvas()
                    } catch (e: Exception) {
                        Log.w(TAG, "lockCanvas failed", e)
                    }
                }
                if (canvas == null) {
                    surfaceValid = false
                    return false
                }
                var ok = true
                try {
                    draw(canvas, w, h)
                } catch (e: Exception) {
                    Log.w(TAG, "WE wallpaper draw failed", e)
                    surfaceValid = false
                    ok = false
                } catch (e: LinkageError) {
                    Log.w(TAG, "WE wallpaper draw linkage error", e)
                    surfaceValid = false
                    ok = false
                } finally {
                    try {
                        holder.unlockCanvasAndPost(canvas)
                    } catch (e: Exception) {
                        Log.w(TAG, "unlockCanvasAndPost failed", e)
                        surfaceValid = false
                        ok = false
                    }
                }
                return ok && surfaceValid
            }
        }

        private fun readPalette(): WallpaperPalette =
            WallpaperPalette.of(Themes.byId(Prefs.themeName, displayOrAppContext()))

        private fun notifyColorsOnMain() {
            mainHandler.post { if (!released) notifyColorsChanged() }
        }

        private fun buildSpec(): WallpaperSpec {
            val palette = readPalette()
            currentPalette = palette
            val photoFile = Wallpaper.photo
            val photo = Prefs.wallpaper == -1 && photoFile.exists()
            val photoRevision = if (photo) {
                Prefs.wallpaperRevision xor photoFile.lastModified() xor photoFile.length()
            } else {
                0L
            }
            return WallpaperSpec(
                palette = palette,
                photo = photo,
                photoPath = if (photo) photoFile.absolutePath else null,
                photoRevision = photoRevision,
                // The optional phone live wallpaper always animates while visible; the desktop
                // Live wallpaper toggle and Reduce motion control only the desktop host.
                live = true,
                style = LiveStyle.parse(Prefs.liveStyle),
                reduceMotion = false,
            )
        }

        private fun displayOrAppContext(): Context = try {
            getDisplayContext() ?: applicationContext
        } catch (_: Exception) {
            applicationContext
        }
    }

    private companion object {
        private const val TAG = "OmadeskWallpaper"
        private const val PREFS_NAME = "omadesk"
        private val WALLPAPER_PREF_KEYS = setOf(
            "themeName",
            "wallpaper",
            "wallpaperRevision",
            "liveStyle",
            "liveWallpaper",
            "reduceMotion",
            "weWallpaper",
            "weRevision",
        )
    }
}
