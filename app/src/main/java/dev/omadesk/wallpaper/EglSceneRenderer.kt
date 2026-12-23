package dev.omadesk.wallpaper

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Drives the bundled native Wallpaper Engine scene renderer on one dedicated thread with its own
 * OpenGL ES 3 EGL context. The host supplies a [Surface] (a TextureView's SurfaceTexture surface
 * on the desktop overlay, or the WallpaperService's SurfaceHolder surface on the phone) and asks
 * it to play or pause; this class keeps every EGL/JNI call on its worker thread, swaps frames at
 * 30 fps only while playing, and reports construction/frame failures through [onFallback] so the
 * caller can fall back to the project preview.
 *
 * Rendering is cover-fit (the scene fills the surface; edges crop) to match video/web wallpapers.
 */
class EglSceneRenderer(
    private val projectDir: String,
    private val assetsDir: String?,
    private val onFallback: (String) -> Unit,
    private val onFirstFrame: () -> Unit = {},
) {
    private val thread = HandlerThread("omadesk-scene").also { it.start() }
    private val handler = Handler(thread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var playing = false
    @Volatile private var released = false
    @Volatile private var detachRequested = false
    private val releaseLock = Any()
    private val cleanupDone = CountDownLatch(1)
    private val extraCallbacks = CopyOnWriteArrayList<() -> Unit>()
    private var releaseCallback: (() -> Unit)? = null

    // Worker-thread state.
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var attachedSurface: Surface? = null
    private var width = 0
    private var height = 0
    private var nativeHandle = 0L
    private var failed = false
    private var firstFrameSent = false
    private var timeSec = 0f
    private var lastTickMs = 0L
    private var frameScheduled = false
    private var transientFailures = 0

    private val frameRunnable = Runnable { frameOnWorker() }

    /** Attaches a new rendering surface (replacing any previous one). */
    fun attach(surface: Surface, width: Int, height: Int) {
        if (released) return
        handler.post { attachOnWorker(surface, width, height) }
    }

    fun resize(width: Int, height: Int) {
        if (released) return
        handler.post { resizeOnWorker(width, height) }
    }

    /**
     * Detaches [surface] (or whatever is attached when null). Set [block] when the owner is about
     * to release it. Returns true when the EGL surface was confirmed torn down before any timeout.
     */
    fun detach(surface: Surface? = null, block: Boolean = false): Boolean {
        if (released) return true
        // Stop any already-queued frame from swapping as soon as detach is requested, even if the
        // EGL worker is still inside a long native frame when it handles this call.
        detachRequested = true
        if (Looper.myLooper() == thread.looper) {
            detachOnWorker(surface)
            return true
        }
        val latch = if (block) CountDownLatch(1) else null
        val posted = handler.post {
            try {
                detachOnWorker(surface)
            } finally {
                latch?.countDown()
            }
        }
        if (!posted) {
            latch?.countDown()
            return false
        }
        if (latch != null) {
            return try {
                latch.await(1500, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
        return true
    }

    fun setPlaying(play: Boolean) {
        if (released) return
        playing = play
        handler.post { applyPlayingOnWorker() }
    }

    /**
     * Permanently destroys the renderer, EGL context and worker thread. [onReleased] runs on the
     * main thread after the EGL surface has been destroyed, even if [block] timed out, so callers
     * can defer releasing an Android Surface/SurfaceTexture until it is safe.
     */
    fun release(block: Boolean = true, onReleased: (() -> Unit)? = null): Boolean {
        val first = synchronized(releaseLock) {
            if (released) {
                false
            } else {
                released = true
                playing = false
                detachRequested = true
                releaseCallback = onReleased
                true
            }
        }
        if (!first) {
            val done = cleanupDone.count == 0L
            if (onReleased != null) {
                if (done) mainHandler.post(onReleased) else extraCallbacks.add(onReleased)
            }
            if (!block) return done
            return try {
                cleanupDone.await(2500, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
        if (Looper.myLooper() == thread.looper) {
            cleanupOnWorker()
            notifyReleased()
            thread.quitSafely()
            return true
        }
        val latch = if (block) CountDownLatch(1) else null
        val posted = handler.post {
            try {
                cleanupOnWorker()
            } finally {
                latch?.countDown()
                notifyReleased()
                thread.quitSafely()
            }
        }
        if (!posted) {
            latch?.countDown()
            notifyReleased()
            thread.quitSafely()
            return false
        }
        if (latch != null) {
            return try {
                latch.await(2500, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
        return true
    }

    private fun notifyReleased() {
        val cb = releaseCallback
        releaseCallback = null
        val extras = extraCallbacks.toList()
        extraCallbacks.clear()
        cleanupDone.countDown()
        if (cb != null) mainHandler.post(cb)
        for (extra in extras) mainHandler.post(extra)
    }

    // ---- worker thread ----

    private fun attachOnWorker(surface: Surface, w: Int, h: Int) {
        if (released || failed) return
        if (attachedSurface === surface && width == w && height == h && eglSurface != EGL14.EGL_NO_SURFACE) {
            detachRequested = false
            transientFailures = 0
            return
        }
        detachRequested = false
        transientFailures = 0
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
        if (!ensureEglOnWorker()) return
        if (attachedSurface !== surface || eglSurface == EGL14.EGL_NO_SURFACE) {
            destroyEglSurfaceOnWorker()
            val cfg = config ?: run { failOnWorker("no EGL config"); return }
            val made = try {
                EGL14.eglCreateWindowSurface(display, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
            } catch (t: Throwable) {
                if (surface.isValid) failOnWorker("could not create EGL window surface: ${t.message ?: t.javaClass.simpleName}")
                return
            }
            if (made == null || made == EGL14.EGL_NO_SURFACE) {
                // A dying Surface is transient (the host will attach the replacement); only a
                // failure on a still-valid surface is a real renderer problem.
                if (surface.isValid) {
                    failOnWorker("eglCreateWindowSurface failed (0x${Integer.toHexString(EGL14.eglGetError())})")
                }
                return
            }
            eglSurface = made
            attachedSurface = surface
        }
        val current = try {
            EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)
        } catch (_: Throwable) {
            false
        }
        if (!current) {
            if (surface.isValid) {
                failOnWorker("eglMakeCurrent failed (0x${Integer.toHexString(EGL14.eglGetError())})")
            } else {
                destroyEglSurfaceOnWorker()
            }
            return
        }
        lastTickMs = 0L
        if (playing) {
            if (!ensureNativeOnWorker()) return
            scheduleFrameOnWorker(0L)
        }
    }

    private fun resizeOnWorker(w: Int, h: Int) {
        if (released || failed) return
        val nw = w.coerceAtLeast(1)
        val nh = h.coerceAtLeast(1)
        if (nw == width && nh == height) return
        width = nw
        height = nh
        if (playing && nativeHandle != 0L && eglSurface != EGL14.EGL_NO_SURFACE) {
            scheduleFrameOnWorker(0L)
        }
    }

    private fun applyPlayingOnWorker() {
        if (released || failed) return
        if (!playing) {
            stopFramesOnWorker()
            return
        }
        if (eglSurface == EGL14.EGL_NO_SURFACE || width <= 0 || height <= 0) return
        if (!ensureNativeOnWorker()) return
        lastTickMs = 0L
        scheduleFrameOnWorker(0L)
    }

    private fun detachOnWorker(surface: Surface?) {
        if (surface != null && attachedSurface !== surface) return
        stopFramesOnWorker()
        destroyEglSurfaceOnWorker()
        if (!released && !failed && display != EGL14.EGL_NO_DISPLAY && context != EGL14.EGL_NO_CONTEXT) {
            try {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, context)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureEglOnWorker(): Boolean {
        if (context != EGL14.EGL_NO_CONTEXT && display != EGL14.EGL_NO_DISPLAY) return true
        try {
            val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (d == EGL14.EGL_NO_DISPLAY) {
                failOnWorker("EGL display unavailable")
                return false
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(d, version, 0, version, 1)) {
                failOnWorker("eglInitialize failed (0x${Integer.toHexString(EGL14.eglGetError())})")
                return false
            }
            display = d
            val cfg = chooseConfig(d)
            if (cfg == null) {
                failOnWorker("no OpenGL ES 3 EGL config")
                return false
            }
            config = cfg
            val ctx = EGL14.eglCreateContext(
                d,
                cfg,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE),
                0,
            )
            if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) {
                failOnWorker("eglCreateContext(GLES3) failed (0x${Integer.toHexString(EGL14.eglGetError())})")
                return false
            }
            context = ctx
            return true
        } catch (t: Throwable) {
            failOnWorker("EGL init failed: ${t.message ?: t.javaClass.simpleName}")
            return false
        }
    }

    private fun chooseConfig(d: EGLDisplay): EGLConfig? {
        val candidates = listOf(
            intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 24,
                EGL14.EGL_STENCIL_SIZE, 8,
                EGL14.EGL_NONE,
            ),
            intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_NONE,
            ),
            intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE,
            ),
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        for (attribs in candidates) {
            count[0] = 0
            configs[0] = null
            val ok = EGL14.eglChooseConfig(d, attribs, 0, configs, 0, 1, count, 0)
            if (ok && count[0] > 0 && configs[0] != null) return configs[0]
        }
        return null
    }

    private fun ensureNativeOnWorker(): Boolean {
        if (nativeHandle != 0L) return true
        if (failed || released) return false
        return try {
            val handle = ApollineNative.create(projectDir, assetsDir ?: "")
            if (handle == 0L) {
                failOnWorker("scene renderer returned no handle")
                false
            } else {
                nativeHandle = handle
                timeSec = 0f
                ApollineNative.setPointer(handle, 0f, 0f)
                true
            }
        } catch (e: IllegalStateException) {
            failOnWorker(e.message ?: "scene not supported")
            false
        } catch (t: Throwable) {
            failOnWorker("scene renderer failed: ${t.message ?: t.javaClass.simpleName}")
            false
        }
    }

    private fun scheduleFrameOnWorker(delayMs: Long) {
        if (released || failed || !playing) return
        if (frameScheduled) return
        frameScheduled = true
        handler.postDelayed(frameRunnable, delayMs)
    }

    private fun stopFramesOnWorker() {
        frameScheduled = false
        handler.removeCallbacks(frameRunnable)
        lastTickMs = 0L
    }

    private fun frameOnWorker() {
        frameScheduled = false
        if (released || failed || !playing || detachRequested || nativeHandle == 0L || eglSurface == EGL14.EGL_NO_SURFACE) return
        val current = try {
            EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)
        } catch (_: Throwable) {
            false
        }
        if (!current) {
            // A transient context/surface hiccup on a still-valid surface gets a bounded retry;
            // a dying surface waits for the owner to attach its replacement.
            retryOrFailSurfaceOnWorker()
            return
        }
        val now = SystemClock.uptimeMillis()
        val delta: Float
        if (lastTickMs == 0L) {
            delta = 0f
        } else {
            val dt = ((now - lastTickMs).coerceAtLeast(0L)) / 1000f
            delta = dt.coerceAtMost(0.25f)
            timeSec += delta
        }
        lastTickMs = now
        val result = try {
            ApollineNative.frame(nativeHandle, timeSec, delta, width, height, false)
        } catch (t: Throwable) {
            failOnWorker("scene frame failed: ${t.message ?: t.javaClass.simpleName}")
            return
        }
        if (result < 0) {
            failOnWorker("scene frame failed (code $result)")
            return
        }
        // A release/detach can arrive while the native call is running; never swap into a surface
        // that is being torn down.
        if (released || !playing || detachRequested || eglSurface == EGL14.EGL_NO_SURFACE) return
        val swapped = try {
            EGL14.eglSwapBuffers(display, eglSurface)
        } catch (_: Throwable) {
            false
        }
        if (!swapped) {
            retryOrFailSurfaceOnWorker()
            return
        }
        transientFailures = 0
        if (!firstFrameSent) {
            firstFrameSent = true
            mainHandler.post { if (!released) onFirstFrame() }
        }
        if ((result and 1) != 0) {
            scheduleFrameOnWorker(FRAME_MS)
        }
    }

    private fun retryOrFailSurfaceOnWorker() {
        val attached = attachedSurface
        if (attached == null || !attached.isValid) {
            // Surface is gone; its owner will detach/attach. Do not latch a permanent fallback.
            return
        }
        transientFailures++
        if (transientFailures > MAX_TRANSIENT_RETRIES) {
            failOnWorker("scene surface became unavailable")
        } else {
            scheduleFrameOnWorker(TRANSIENT_RETRY_MS)
        }
    }

    private fun destroyEglSurfaceOnWorker() {
        attachedSurface = null
        if (eglSurface != EGL14.EGL_NO_SURFACE) {
            try {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, context)
            } catch (_: Throwable) {
            }
            try {
                if (display != EGL14.EGL_NO_DISPLAY) EGL14.eglDestroySurface(display, eglSurface)
            } catch (_: Throwable) {
            }
            eglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    private fun destroyNativeOnWorker() {
        val h = nativeHandle
        nativeHandle = 0L
        if (h == 0L) return
        try {
            ApollineNative.destroy(h)
        } catch (_: Throwable) {
        }
    }

    private fun failOnWorker(reason: String) {
        if (failed || released) return
        failed = true
        stopFramesOnWorker()
        destroyNativeOnWorker()
        mainHandler.post { if (!released) onFallback(reason) }
    }

    private fun cleanupOnWorker() {
        detachRequested = true
        stopFramesOnWorker()
        playing = false
        destroyNativeOnWorker()
        destroyEglSurfaceOnWorker()
        try {
            if (display != EGL14.EGL_NO_DISPLAY && context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroyContext(display, context)
            }
        } catch (_: Throwable) {
        }
        context = EGL14.EGL_NO_CONTEXT
        config = null
        try {
            if (display != EGL14.EGL_NO_DISPLAY) EGL14.eglTerminate(display)
        } catch (_: Throwable) {
        }
        try {
            EGL14.eglReleaseThread()
        } catch (_: Throwable) {
        }
        display = EGL14.EGL_NO_DISPLAY
    }

    private companion object {
        const val FRAME_MS = 33L
        const val TRANSIENT_RETRY_MS = 250L
        const val MAX_TRANSIENT_RETRIES = 5
        const val EGL_OPENGL_ES3_BIT_KHR = 0x40
    }
}
