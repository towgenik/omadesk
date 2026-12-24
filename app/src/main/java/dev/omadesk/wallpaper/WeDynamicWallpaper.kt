package dev.omadesk.wallpaper

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import dev.omadesk.we.WeActive
import dev.omadesk.we.WeType
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Dynamic Wallpaper Engine media surface hosted as a child of [StageWallpaperView].
 *
 * - VIDEO: [TextureView] + platform [MediaPlayer], muted, looping and centre-cropped.
 * - GIF: [ImageView] (centre-crop) hosting an [AnimatedImageDrawable] decoded off the main thread.
 * - Anything else (legacy or unsupported project types, applications, unknown types): never
 *   executed; [setSource] returns false so the host keeps drawing the static preview.
 *
 * The host stays [View.GONE] unless it is actively playing, is non-interactive/non-focusable, and
 * tears the decoder down on pause(release = true), source switches, detach and release.
 */
class WeDynamicWallpaper(context: Context) : FrameLayout(context) {

    private companion object {
        const val TAG = "Omadesk"
        const val LOADING_ALPHA = 0.01f
        const val GIF_MAX_EDGE = 2048
    }

    var onFallback: ((String) -> Unit)? = null
    var onReady: (() -> Unit)? = null
    var onNotReady: (() -> Unit)? = null

    private enum class Kind { NONE, VIDEO, GIF, UNSUPPORTED }

    private interface Engine {
        val view: View
        fun start()
        fun pause()
        fun resume()
        fun destroy()
    }

    private var kind = Kind.NONE
    private var active: WeActive? = null
    private var failed = false
    private var desiredPlaying = false
    @Volatile
    private var released = false
    private var engine: Engine? = null
    private var decoderExecutor: ExecutorService? = null

    init {
        setWillNotDraw(true)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }

    /**
     * Selects a project. Releases any previous player/decoder immediately. Returns true when the
     * type has a dynamic renderer (VIDEO/GIF); the caller shows the preview otherwise.
     */
    fun setSource(active: WeActive?): Boolean {
        if (released) return false
        destroyEngine()
        this.active = active
        failed = false
        desiredPlaying = false
        visibility = View.GONE
        kind = when (active?.item?.type) {
            null -> Kind.NONE
            WeType.VIDEO -> Kind.VIDEO
            WeType.GIF -> Kind.GIF
            else -> Kind.UNSUPPORTED
        }
        return kind == Kind.VIDEO || kind == Kind.GIF
    }

    /** Desired playback is on: create the engine if needed and show the host. Idempotent. */
    fun start() {
        if (released || failed) return
        if (kind != Kind.VIDEO && kind != Kind.GIF) return
        val src = active ?: return
        desiredPlaying = true
        if (visibility != View.VISIBLE) visibility = View.VISIBLE
        val e = engine
        if (e == null) {
            try {
                val created: Engine = when (kind) {
                    Kind.VIDEO -> VideoEngine(src)
                    Kind.GIF -> GifEngine(src)
                    else -> return
                }
                engine = created
                removeAllViews()
                addView(created.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                created.start()
            } catch (t: Throwable) {
                fail("dynamic wallpaper start failed: ${t.javaClass.simpleName}", t)
            }
        } else {
            try {
                e.resume()
            } catch (t: Throwable) {
                fail("dynamic wallpaper resume failed", t)
            }
        }
    }

    /**
     * Pauses playback and hides the host. With [release] the decoder is destroyed entirely (used
     * when live wallpaper is off or Reduce motion is on, so there is no background work); otherwise
     * it is kept idle so coverage/display-off pauses resume cheaply.
     */
    fun pause(release: Boolean = false) {
        desiredPlaying = false
        if (visibility != View.GONE) visibility = View.GONE
        if (release) {
            destroyEngine()
        } else {
            try {
                engine?.pause()
            } catch (_: Throwable) {
            }
        }
    }

    /** Permanently tears the host down: destroys the decoder, clears source and callbacks. */
    fun release() {
        if (released) return
        released = true
        desiredPlaying = false
        destroyEngine()
        decoderExecutor?.shutdownNow()
        decoderExecutor = null
        active = null
        kind = Kind.NONE
        visibility = View.GONE
        onFallback = null
        onReady = null
        onNotReady = null
    }

    private fun destroyEngine() {
        val e = engine ?: return
        engine = null
        try {
            removeView(e.view)
        } catch (_: Throwable) {
        }
        try {
            e.destroy()
        } catch (t: Throwable) {
            Log.w(TAG, "Wallpaper Engine teardown failed", t)
        }
        hostNotReady()
    }

    private fun hostReady() {
        if (released || failed) return
        onReady?.invoke()
    }

    private fun hostNotReady() {
        if (released) return
        onNotReady?.invoke()
    }

    private fun hostFail(reason: String, t: Throwable? = null) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            fail(reason, t)
        } else {
            post { fail(reason, t) }
        }
    }

    private fun fail(reason: String, t: Throwable? = null) {
        if (released || failed) return
        failed = true
        if (t != null) Log.w(TAG, "Wallpaper Engine fallback: $reason", t)
        else Log.w(TAG, "Wallpaper Engine fallback: $reason")
        desiredPlaying = false
        destroyEngine()
        visibility = View.GONE
        onFallback?.invoke(reason)
    }

    // ---- VIDEO ------------------------------------------------------------------------------------

    private inner class VideoEngine(private val src: WeActive) : Engine {
        private val texture = TextureView(context)
        private var player: MediaPlayer? = null
        private var surface: Surface? = null
        private var prepared = false
        private var ready = false
        private var destroyed = false
        private var surfaceLive = false

        private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyTransform() }

        private val surfaceListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                if (destroyed) return
                surfaceLive = true
                releasePlayer()
                applyTransform()
                createPlayer(st)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                applyTransform()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                surfaceLive = false
                releasePlayer()
                if (ready) {
                    ready = false
                    texture.alpha = LOADING_ALPHA
                    hostNotReady()
                }
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                if (destroyed || ready) return
                if (!prepared) return
                val mp = player ?: return
                applyTransform()
                if (!safeIsPlaying(mp)) return
                ready = true
                texture.alpha = 1f
                hostReady()
            }
        }

        override val view: View get() = texture

        init {
            texture.isClickable = false
            texture.isFocusable = false
            texture.isFocusableInTouchMode = false
            texture.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // Keep the TextureView VISIBLE (so its SurfaceTexture layer is created) but almost
            // fully transparent until the first video frame renders: the Canvas preview stays visible.
            texture.alpha = LOADING_ALPHA
            texture.visibility = View.VISIBLE
            texture.surfaceTextureListener = surfaceListener
            texture.addOnLayoutChangeListener(layoutListener)
        }

        override fun start() {
            if (destroyed) return
            val st = texture.surfaceTexture
            if (player == null && st != null) createPlayer(st)
        }

        override fun pause() {
            if (destroyed) return
            val mp = player ?: return
            try {
                if (mp.isPlaying) mp.pause()
            } catch (_: Throwable) {
            }
        }

        override fun resume() {
            if (destroyed) return
            val mp = player
            if (mp == null) {
                val st = texture.surfaceTexture
                if (st != null) createPlayer(st)
                return
            }
            if (!prepared) return // onPrepared starts it because desiredPlaying is true.
            try {
                if (!mp.isPlaying) mp.start()
            } catch (t: Throwable) {
                hostFail("video resume failed", t)
            }
        }

        override fun destroy() {
            if (destroyed) return
            destroyed = true
            surfaceLive = false
            try {
                texture.removeOnLayoutChangeListener(layoutListener)
            } catch (_: Throwable) {
            }
            try {
                texture.surfaceTextureListener = null
            } catch (_: Throwable) {
            }
            releasePlayer()
            texture.alpha = 0f
        }

        private fun createPlayer(st: SurfaceTexture) {
            if (destroyed || player != null) return
            val file = mediaFile(src)
            if (file == null) {
                hostFail("video file missing or outside project")
                return
            }
            try {
                val s = Surface(st)
                surface = s
                val mp = MediaPlayer()
                player = mp
                mp.setVolume(0f, 0f)
                mp.isLooping = true
                mp.setOnPreparedListener { preparedPlayer ->
                    if (destroyed || player !== preparedPlayer) return@setOnPreparedListener
                    val hasVideo = try {
                        preparedPlayer.videoWidth > 0 && preparedPlayer.videoHeight > 0
                    } catch (_: Throwable) {
                        false
                    }
                    if (!hasVideo) {
                        hostFail("video has no video track")
                        return@setOnPreparedListener
                    }
                    prepared = true
                    try {
                        applyTransform()
                        if (desiredPlaying && !released) preparedPlayer.start()
                    } catch (t: Throwable) {
                        hostFail("video start failed", t)
                    }
                }
                mp.setOnCompletionListener { donePlayer ->
                    if (destroyed || player !== donePlayer) return@setOnCompletionListener
                    if (desiredPlaying && !released) {
                        try {
                            donePlayer.seekTo(0)
                            donePlayer.start()
                        } catch (_: Throwable) {
                        }
                    }
                }
                mp.setOnErrorListener { errPlayer, what, extra ->
                    if (player === errPlayer) {
                        if (destroyed || !surfaceLive) {
                            // Surface teardown can race MediaPlayer errors; drop the player and let
                            // the next surface create a fresh one instead of latching the fallback.
                            releasePlayer()
                        } else {
                            hostFail("video error $what/$extra")
                        }
                    }
                    true
                }
                mp.setOnVideoSizeChangedListener { sizePlayer, _, _ ->
                    if (!destroyed && player === sizePlayer) applyTransform()
                }
                mp.setDataSource(file.absolutePath)
                mp.setSurface(s)
                mp.prepareAsync()
            } catch (t: Throwable) {
                releasePlayer()
                hostFail("video prepare failed", t)
            }
        }

        private fun safeIsPlaying(mp: MediaPlayer): Boolean = try {
            mp.isPlaying
        } catch (_: Throwable) {
            false
        }

        private fun releasePlayer() {
            prepared = false
            val mp = player
            player = null
            if (mp != null) {
                try {
                    mp.setOnPreparedListener(null)
                    mp.setOnCompletionListener(null)
                    mp.setOnErrorListener(null)
                    mp.setOnVideoSizeChangedListener(null)
                } catch (_: Throwable) {
                }
                try {
                    mp.reset()
                } catch (_: Throwable) {
                }
                try {
                    mp.release()
                } catch (_: Throwable) {
                }
            }
            val s = surface
            surface = null
            try {
                s?.release()
            } catch (_: Throwable) {
            }
        }

        private fun applyTransform() {
            val vw = texture.width
            val vh = texture.height
            if (vw <= 0 || vh <= 0) return
            val mp = player ?: return
            val sw = try {
                mp.videoWidth
            } catch (_: Throwable) {
                0
            }
            val sh = try {
                mp.videoHeight
            } catch (_: Throwable) {
                0
            }
            if (sw <= 0 || sh <= 0) return
            val viewAspect = vw.toFloat() / vh.toFloat()
            val videoAspect = sw.toFloat() / sh.toFloat()
            val matrix = Matrix()
            if (videoAspect > viewAspect) {
                // Video is wider than the view: fill height and crop left/right.
                matrix.setScale(videoAspect / viewAspect, 1f, vw / 2f, vh / 2f)
            } else if (videoAspect < viewAspect) {
                // Video is taller than the view: fill width and crop top/bottom.
                matrix.setScale(1f, viewAspect / videoAspect, vw / 2f, vh / 2f)
            }
            try {
                texture.setTransform(matrix)
            } catch (_: Throwable) {
            }
        }
    }

    // ---- GIF --------------------------------------------------------------------------------------

    private inner class GifEngine(private val src: WeActive) : Engine {
        private val image = ImageView(context)
        private var drawable: Drawable? = null
        @Volatile
        private var destroyed = false
        @Volatile
        private var decoding = false
        private var ready = false
        @Volatile
        private var gen = 0

        override val view: View get() = image

        init {
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            image.isClickable = false
            image.isFocusable = false
            image.isFocusableInTouchMode = false
            image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // Keep the ImageView nearly transparent until a frame exists so the Canvas preview stays.
            image.alpha = LOADING_ALPHA
        }

        override fun start() {
            if (destroyed) return
            val d = drawable
            if (d != null) {
                if (desiredPlaying && !released) {
                    startDrawable()
                    image.alpha = 1f
                    if (!ready) {
                        ready = true
                        hostReady()
                    }
                }
                return
            }
            if (decoding) return
            val file = mediaFile(src)
            if (file == null) {
                hostFail("gif file missing or outside project")
                return
            }
            decoding = true
            val g = ++gen
            try {
                decodeExecutor().execute {
                    if (released || g != gen) return@execute
                    val decoded: Drawable? = try {
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                            // Cap very large GIFs; the ImageView scales the frame back to cover.
                            val w = info.size.width
                            val h = info.size.height
                            if (w > GIF_MAX_EDGE || h > GIF_MAX_EDGE) {
                                val scale = GIF_MAX_EDGE.toFloat() / maxOf(w, h)
                                decoder.setTargetSize(
                                    (w * scale).toInt().coerceAtLeast(1),
                                    (h * scale).toInt().coerceAtLeast(1),
                                )
                            }
                        }
                    } catch (_: Throwable) {
                        null
                    }
                    post {
                        if (destroyed || g != gen || released) {
                            stopQuietly(decoded)
                            return@post
                        }
                        decoding = false
                        if (decoded == null) {
                            hostFail("gif decode failed")
                            return@post
                        }
                        try {
                            image.setImageDrawable(decoded)
                        } catch (_: Throwable) {
                        }
                        drawable = decoded
                        if (decoded is AnimatedImageDrawable) {
                            try {
                                decoded.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                            } catch (_: Throwable) {
                            }
                        }
                        if (desiredPlaying && !released) {
                            startDrawable()
                            image.alpha = 1f
                            if (!ready) {
                                ready = true
                                hostReady()
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                decoding = false
                hostFail("gif decode failed")
            }
        }

        override fun pause() {
            if (destroyed) return
            stopDrawable()
        }

        override fun resume() = start()

        override fun destroy() {
            if (destroyed) return
            destroyed = true
            gen++
            decoding = false
            val d = drawable
            drawable = null
            stopQuietly(d)
            try {
                d?.setCallback(null)
            } catch (_: Throwable) {
            }
            try {
                image.setImageDrawable(null)
            } catch (_: Throwable) {
            }
            image.alpha = LOADING_ALPHA
        }

        private fun startDrawable() {
            val d = drawable
            if (d !is AnimatedImageDrawable) return
            try {
                if (!d.isRunning) d.start()
            } catch (_: Throwable) {
            }
        }

        private fun stopDrawable() {
            val d = drawable
            if (d !is AnimatedImageDrawable) return
            try {
                d.stop()
            } catch (_: Throwable) {
            }
        }

        private fun stopQuietly(d: Drawable?) {
            if (d !is AnimatedImageDrawable) return
            try {
                d.stop()
            } catch (_: Throwable) {
            }
        }
    }

    private fun decodeExecutor(): ExecutorService =
        decoderExecutor ?: Executors.newSingleThreadExecutor { r ->
            Thread(r, "omadesk-we-gif").apply { isDaemon = true }
        }.also { decoderExecutor = it }

    /**
     * Canonical entry file when it is a regular file inside the project directory and this app's
     * private data directory; null otherwise. MediaPlayer / ImageDecoder only ever read such files.
     */
    private fun mediaFile(src: WeActive): File? {
        return try {
            val root = src.dir.canonicalFile
            val candidate = src.entryFile?.canonicalFile ?: return null
            if (!candidate.isFile) return null
            val prefix = if (root.path.endsWith(File.separator)) root.path else root.path + File.separator
            if (!candidate.path.startsWith(prefix)) return null
            val appDir = try {
                File(context.applicationInfo.dataDir).canonicalFile
            } catch (_: Throwable) {
                null
            }
            if (appDir != null) {
                val appPrefix = if (appDir.path.endsWith(File.separator)) appDir.path else appDir.path + File.separator
                if (!candidate.path.startsWith(appPrefix)) return null
            }
            candidate
        } catch (_: Throwable) {
            null
        }
    }
}
