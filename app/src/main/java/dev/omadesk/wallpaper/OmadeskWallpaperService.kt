package dev.omadesk.wallpaper

import android.content.Context
import android.content.SharedPreferences
import android.app.WallpaperColors
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import dev.omadesk.config.Prefs
import dev.omadesk.ui.Themes
import dev.omadesk.wm.Wallpaper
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
 */
class OmadeskWallpaperService : WallpaperService() {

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
            handler.post {
                if (released) return@post
                stopFrames()
                phaseClock.advance(SystemClock.uptimeMillis(), false)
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
            // Invalidate the surface synchronously and wait for any in-flight draw to finish.
            synchronized(surfaceLock) {
                surfaceValid = false
                holderRef = null
                surfaceGen = ++nextSurfaceGen
            }
            if (::handler.isInitialized) {
                val cleanup = Runnable {
                    handler.removeCallbacks(frameRunnable)
                    handler.removeCallbacks(reloadRunnable)
                    if (::renderer.isInitialized) {
                        renderer.onPhotoReady = null
                        renderer.release()
                    }
                    if (::workerThread.isInitialized) {
                        workerThread.quitSafely()
                    }
                }
                if (!handler.post(cleanup)) {
                    cleanupOnCallerThread()
                }
            } else {
                cleanupOnCallerThread()
            }
        }

        private fun cleanupOnCallerThread() {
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
                return
            }

            surfaceWidth = width
            surfaceHeight = height
            useHardwareCanvas = true
            val oldPalette = spec?.palette
            val fresh = buildSpec()
            spec = fresh
            if (oldPalette != fresh.palette) notifyColorsOnMain()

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
                phaseClock.advance(SystemClock.uptimeMillis(), false)
                return
            }

            stopFrames()
            val oldPalette = spec?.palette
            val fresh = buildSpec()
            spec = fresh
            if (oldPalette != fresh.palette) notifyColorsOnMain()

            val ready = revalidateSurfaceIfAttached()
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
            val oldPalette = spec?.palette
            val fresh = buildSpec()
            spec = fresh
            if (oldPalette != fresh.palette) notifyColorsOnMain()
            if (surfaceWidth <= 0 || surfaceHeight <= 0) {
                stopFrames()
                return
            }

            val ready = revalidateSurfaceIfAttached()
            stopFrames()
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
                val fresh = buildSpec()
                spec = fresh
                renderer.setSpec(fresh, surfaceWidth, surfaceHeight)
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
            if (released || !visible || surfaceWidth <= 0 || surfaceHeight <= 0) return false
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
        )
    }
}
