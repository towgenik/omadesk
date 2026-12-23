package dev.omadesk.wallpaper

import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.omadesk.we.WeActive
import dev.omadesk.we.WeType
import java.io.File
import java.util.UUID

/**
 * Dynamic Wallpaper Engine surface hosted as a child of [StageWallpaperView].
 *
 * - VIDEO: [TextureView] + platform [MediaPlayer], muted, looping and centre-cropped.
 * - WEB: sandboxed [WebView] served exclusively by [WeWebSession] from the project folder.
 * - SCENE: [TextureView] + [EglSceneRenderer] (native clean-room scene engine); missing native
 *   support or missing shared assets flow through [onFallback] so the host shows the preview.
 * - APPLICATION / UNKNOWN: never executed; [setSource] returns false so the host keeps preview.
 *
 * The host itself stays [View.GONE] unless it is actively playing, is non-interactive/non-focusable,
 * and tears down the decoder / WebView / scene renderer on pause(release = true), source switches,
 * detach and release.
 */
class WeDynamicWallpaper(context: Context) : FrameLayout(context) {

    private companion object {
        const val TAG = "Omadesk"
        const val WEB_LOAD_TIMEOUT_MS = 20_000L
        const val LOADING_ALPHA = 0.01f
    }

    var onFallback: ((String) -> Unit)? = null
    var onReady: (() -> Unit)? = null
    var onNotReady: (() -> Unit)? = null

    private enum class Kind { NONE, VIDEO, WEB, SCENE, UNSUPPORTED }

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
    private var released = false
    private var engine: Engine? = null

    init {
        setWillNotDraw(true)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
        try {
            WebView.setWebContentsDebuggingEnabled(false)
        } catch (_: Throwable) {
        }
    }

    /**
     * Selects a project. Releases any previous player/WebView/scene renderer immediately. Returns
     * true when the type has a dynamic renderer (VIDEO/WEB/SCENE); the caller shows preview otherwise.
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
            WeType.WEB -> Kind.WEB
            WeType.SCENE -> Kind.SCENE
            else -> Kind.UNSUPPORTED
        }
        return kind == Kind.VIDEO || kind == Kind.WEB || kind == Kind.SCENE
    }

    /** Desired playback is on: create the engine if needed and show the host. Idempotent. */
    fun start() {
        if (released || failed) return
        if (kind != Kind.VIDEO && kind != Kind.WEB && kind != Kind.SCENE) return
        val src = active ?: return
        desiredPlaying = true
        if (visibility != View.VISIBLE) visibility = View.VISIBLE
        val e = engine
        if (e == null) {
            try {
                if (kind == Kind.SCENE) {
                    if (src.item.type != WeType.SCENE || (src.scenePkgFile == null && src.entryFile == null)) {
                        fail("scene project files missing")
                        return
                    }
                }
                val created: Engine = when (kind) {
                    Kind.VIDEO -> VideoEngine(src)
                    Kind.WEB -> WebEngine(src)
                    Kind.SCENE -> SceneEngine(src)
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
     * Pauses playback and hides the host. With [release] the decoder/WebView is destroyed entirely
     * (used when live wallpaper is off or Reduce motion is on, so there is no background work);
     * otherwise it is kept idle so coverage/display-off pauses resume cheaply.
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

    /** Permanently tears the host down: destroys decoder/WebView, clears source and callbacks. */
    fun release() {
        if (released) return
        released = true
        desiredPlaying = false
        destroyEngine()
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

        private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyTransform() }

        private val surfaceListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                if (destroyed) return
                releasePlayer()
                applyTransform()
                createPlayer(st)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                applyTransform()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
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
            val file = videoFile(src)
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
                    if (player === errPlayer) hostFail("video error $what/$extra")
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

    private fun videoFile(src: WeActive): File? {
        return try {
            val root = src.dir.canonicalFile
            val candidate = src.entryFile?.canonicalFile ?: return null
            if (!candidate.isFile) return null
            val prefix = if (root.path.endsWith(File.separator)) root.path else root.path + File.separator
            if (!candidate.path.startsWith(prefix)) return null
            // MediaPlayer only ever reads a file inside this app's private data directory.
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

    // ---- WEB --------------------------------------------------------------------------------------

    private inner class WebEngine(private val src: WeActive) : Engine {
        private val handler = Handler(Looper.getMainLooper())
        private val session: WeWebSession
        private val web: WebView
        private val userProps: String
        private var guardHandler: ScriptHandler? = null
        private var destroyed = false
        private var started = false
        private var pageFinished = false
        private var ready = false
        private var paused = false

        private val watchdog = Runnable {
            if (!destroyed && !pageFinished) hostFail("web page load timed out")
        }

        private val client = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                if (destroyed) return WeWebSession.blockedResponse()
                return try {
                    session.intercept(request)
                } catch (_: Throwable) {
                    WeWebSession.blockedResponse()
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return !session.isEntryUrl(request?.url?.toString())
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return !session.isEntryUrl(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (destroyed || pageFinished) return
                if (url != null && !session.isEntryUrl(url)) return
                pageFinished = true
                handler.removeCallbacks(watchdog)
                try {
                    web.alpha = 1f
                } catch (_: Throwable) {
                }
                pushProperties()
                pushPaused(paused)
                if (!ready) {
                    ready = true
                    hostReady()
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (destroyed) return
                if (request != null && !request.isForMainFrame) return
                hostFail("web load error: ${error?.errorCode ?: 0} ${error?.description ?: ""}")
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                if (destroyed) return
                if (request != null && !request.isForMainFrame) return
                hostFail("web http error ${errorResponse?.statusCode ?: 0}")
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                if (!destroyed) hostFail("web renderer gone")
                return true
            }
        }

        private val chrome = object : WebChromeClient() {
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                try {
                    result?.confirm()
                } catch (_: Throwable) {
                }
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                try {
                    result?.cancel()
                } catch (_: Throwable) {
                }
                return true
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?,
            ): Boolean {
                try {
                    result?.cancel()
                } catch (_: Throwable) {
                }
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                try {
                    request?.deny()
                } catch (_: Throwable) {
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?,
            ) {
                try {
                    callback?.invoke(origin, false, false)
                } catch (_: Throwable) {
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?,
            ): Boolean = false

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
        }

        override val view: View get() = web

        init {
            val rel = entryRelOf(src)
            session = WeWebSession(src.dir, rel, UUID.randomUUID().toString().replace("-", ""))
            userProps = WeWebProject.userPropertiesJson(src.dir)
            val themed = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault)
            val wv = WebView(themed)
            web = wv
            wv.isClickable = false
            wv.isFocusable = false
            wv.isFocusableInTouchMode = false
            wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            wv.setBackgroundColor(Color.BLACK)
            wv.alpha = 0f
            wv.visibility = View.VISIBLE
            wv.overScrollMode = View.OVER_SCROLL_NEVER
            wv.isVerticalScrollBarEnabled = false
            wv.isHorizontalScrollBarEnabled = false
            val s = wv.settings
            s.javaScriptEnabled = true
            s.domStorageEnabled = true
            // Hard network block: even if a script escaped the CSP/interceptor, Chromium may not
            // use the network stack. The interceptor still serves the local virtual origin.
            s.blockNetworkLoads = true
            s.allowFileAccess = false
            s.allowContentAccess = false
            @Suppress("DEPRECATION")
            s.allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            s.allowUniversalAccessFromFileURLs = false
            s.javaScriptCanOpenWindowsAutomatically = false
            s.setSupportMultipleWindows(false)
            s.setGeolocationEnabled(false)
            // Web wallpaper visuals need no autoplay audio; require a gesture so an unguarded
            // child realm can never start noisy playback automatically.
            s.mediaPlaybackRequiresUserGesture = true
            s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            s.builtInZoomControls = false
            s.displayZoomControls = false
            s.setSupportZoom(false)
            s.cacheMode = WebSettings.LOAD_NO_CACHE
            s.loadsImagesAutomatically = true
            try {
                s.setSafeBrowsingEnabled(false)
            } catch (_: Throwable) {
            }
            wv.webViewClient = client
            wv.webChromeClient = chrome
            try {
                val cookies = CookieManager.getInstance()
                cookies.setAcceptThirdPartyCookies(wv, false)
                cookies.setAcceptCookie(false)
            } catch (_: Throwable) {
            }
            // Run the muting/WebRTC/property guard before author scripts in every frame realm
            // (including top-level, about:blank children and srcdoc), not just in the entry HTML.
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    guardHandler = WebViewCompat.addDocumentStartJavaScript(
                        wv, WeWebSession.guardScript(), setOf("*"),
                    )
                }
            } catch (_: Throwable) {
                guardHandler = null
            }
        }

        override fun start() {
            if (destroyed || started) return
            started = true
            handler.postDelayed(watchdog, WEB_LOAD_TIMEOUT_MS)
            try {
                web.loadUrl(session.entryUrl)
            } catch (t: Throwable) {
                hostFail("web load failed", t)
            }
        }

        override fun pause() {
            if (destroyed) return
            paused = true
            // Do not let a temporary coverage/display-off pause trip the load watchdog.
            if (!pageFinished) handler.removeCallbacks(watchdog)
            if (pageFinished) pushPaused(true)
            try {
                web.onPause()
            } catch (_: Throwable) {
            }
        }

        override fun resume() {
            if (destroyed) return
            paused = false
            try {
                web.onResume()
            } catch (_: Throwable) {
            }
            if (!pageFinished && started) {
                handler.removeCallbacks(watchdog)
                handler.postDelayed(watchdog, WEB_LOAD_TIMEOUT_MS)
            }
            if (pageFinished) pushPaused(false)
        }

        override fun destroy() {
            if (destroyed) return
            destroyed = true
            handler.removeCallbacksAndMessages(null)
            try {
                web.stopLoading()
            } catch (_: Throwable) {
            }
            try {
                web.onPause()
            } catch (_: Throwable) {
            }
            try {
                web.webChromeClient = null
            } catch (_: Throwable) {
            }
            try {
                web.webViewClient = WebViewClient()
            } catch (_: Throwable) {
            }
            try {
                if (web.parent != null) (web.parent as? ViewGroup)?.removeView(web)
            } catch (_: Throwable) {
            }
            try {
                web.removeAllViews()
            } catch (_: Throwable) {
            }
            try {
                guardHandler?.remove()
            } catch (_: Throwable) {
            }
            guardHandler = null
            try {
                web.destroy()
            } catch (_: Throwable) {
            }
            try {
                WebStorage.getInstance().deleteOrigin(session.origin)
            } catch (_: Throwable) {
            }
        }

        private fun pushProperties() {
            if (destroyed) return
            val p = userProps
            eval(
                "(function(){try{var p=$p;if(window.__omadeskUser){window.__omadeskUser(p);}" +
                    "else{var l=window.wallpaperPropertyListener;" +
                    "if(l&&typeof l.applyUserProperties==='function'){l.applyUserProperties(p);}}}" +
                    "catch(e){}})();void 0;",
            )
            eval(
                "(function(){try{var g={\"fps\":30,\"language\":\"en-us\"};" +
                    "if(window.__omadeskGeneral){window.__omadeskGeneral(g);}" +
                    "else{var l=window.wallpaperPropertyListener;" +
                    "if(l&&typeof l.applyGeneralProperties==='function'){l.applyGeneralProperties(g);}}}" +
                    "catch(e){}})();void 0;",
            )
        }

        private fun pushPaused(isPaused: Boolean) {
            if (destroyed || !pageFinished) return
            val b = if (isPaused) "true" else "false"
            eval(
                "(function(){try{var b=$b;if(window.__omadeskPaused){window.__omadeskPaused(b);}" +
                    "else{var l=window.wallpaperPropertyListener;" +
                    "if(l&&typeof l.setPaused==='function'){l.setPaused(b);}}}" +
                    "catch(e){}})();void 0;",
            )
        }

        private fun eval(script: String) {
            try {
                web.evaluateJavascript(script, null)
            } catch (_: Throwable) {
            }
        }
    }

    // ---- SCENE ------------------------------------------------------------------------------------

    private inner class SceneEngine(private val src: WeActive) : Engine {
        private val texture = TextureView(context)
        private var surface: Surface? = null
        private var renderer: EglSceneRenderer? = null
        private var destroyed = false
        private var ready = false
        private var playing = false

        private val surfaceListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                if (destroyed) return
                // If a previous surface is still tearing down, create the new renderer after it has
                // let go of its EGL surface; normally renderer is already null here.
                if (renderer != null) releaseSceneAsync(null)
                attachRenderer(st, width, height)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                if (destroyed) return
                try {
                    renderer?.resize(width, height)
                } catch (_: Throwable) {
                }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (destroyed) return true
                if (renderer == null) {
                    surface?.release()
                    surface = null
                    return true
                }
                // EGL teardown runs on the renderer thread. Return false so we own the
                // SurfaceTexture and release it only after eglDestroySurface has completed.
                val owned = st
                releaseSceneAsync(owned)
                if (ready) {
                    ready = false
                    texture.alpha = LOADING_ALPHA
                    hostNotReady()
                }
                return false
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
            }
        }

        override val view: View get() = texture

        init {
            texture.isClickable = false
            texture.isFocusable = false
            texture.isFocusableInTouchMode = false
            texture.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            texture.alpha = LOADING_ALPHA
            texture.visibility = View.VISIBLE
            texture.surfaceTextureListener = surfaceListener
        }

        override fun start() {
            if (destroyed) return
            playing = true
            val st = texture.surfaceTexture
            if (renderer == null && st != null) attachRenderer(st, texture.width, texture.height)
            try {
                renderer?.setPlaying(true)
            } catch (t: Throwable) {
                hostFail("scene start failed", t)
            }
        }

        override fun pause() {
            if (destroyed) return
            playing = false
            try {
                renderer?.setPlaying(false)
            } catch (_: Throwable) {
            }
        }

        override fun resume() {
            if (destroyed) return
            playing = true
            val st = texture.surfaceTexture
            if (renderer == null && st != null) attachRenderer(st, texture.width, texture.height)
            try {
                renderer?.setPlaying(true)
            } catch (t: Throwable) {
                hostFail("scene resume failed", t)
            }
        }

        override fun destroy() {
            if (destroyed) return
            destroyed = true
            playing = false
            try {
                texture.surfaceTextureListener = null
            } catch (_: Throwable) {
            }
            // Never block the main thread on EGL teardown; the Surface is released in the callback
            // once EglSceneRenderer confirms the EGL surface is gone.
            releaseSceneAsync(null)
            texture.alpha = LOADING_ALPHA
        }

        private fun attachRenderer(st: SurfaceTexture, width: Int, height: Int) {
            if (destroyed || renderer != null) return
            val dirs = sceneDirs(src)
            if (dirs == null) {
                hostFail("scene project directory unavailable")
                return
            }
            try {
                if (ready) {
                    ready = false
                    hostNotReady()
                }
                texture.alpha = LOADING_ALPHA
                val s = Surface(st)
                surface = s
                var created: EglSceneRenderer? = null
                val r = EglSceneRenderer(
                    projectDir = dirs.first.absolutePath,
                    assetsDir = dirs.second?.absolutePath,
                    onFallback = { reason ->
                        if (!destroyed && renderer === created) hostFail("scene: $reason")
                    },
                    onFirstFrame = {
                        if (!destroyed && renderer === created) {
                            ready = true
                            texture.alpha = 1f
                            hostReady()
                        }
                    },
                )
                created = r
                renderer = r
                val w = width.coerceAtLeast(1)
                val h = height.coerceAtLeast(1)
                r.attach(s, w, h)
                r.setPlaying(playing)
            } catch (t: Throwable) {
                releaseSceneAsync(null)
                hostFail("scene start failed: ${t.message ?: t.javaClass.simpleName}", t)
            }
        }

        /**
         * Hands the renderer to its worker for teardown without blocking main. The Android Surface
         * (and [st], when the TextureView returned false and transferred ownership) is released only
         * after EglSceneRenderer reports its EGL surface destroyed.
         */
        private fun releaseSceneAsync(st: SurfaceTexture?) {
            val r = renderer
            val s = surface
            renderer = null
            surface = null
            if (r == null) {
                try {
                    s?.release()
                } catch (_: Throwable) {
                }
                try {
                    st?.release()
                } catch (_: Throwable) {
                }
                return
            }
            try {
                r.release(block = false) {
                    try {
                        s?.release()
                    } catch (_: Throwable) {
                    }
                    try {
                        st?.release()
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
                try {
                    s?.release()
                } catch (_: Throwable) {
                }
                try {
                    st?.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun sceneDirs(src: WeActive): Pair<File, File?>? {
        return try {
            val appDir = try {
                File(context.applicationInfo.dataDir).canonicalFile
            } catch (_: Throwable) {
                null
            }
            val project = src.dir.canonicalFile
            if (!project.isDirectory) return null
            if (appDir != null && !isInsideDir(appDir, project)) return null
            val assets = src.assetsDir?.let { dir ->
                val canon = dir.canonicalFile
                if (canon.isDirectory && (appDir == null || isInsideDir(appDir, canon))) canon else null
            }
            project to assets
        } catch (_: Throwable) {
            null
        }
    }

    private fun isInsideDir(root: File, file: File): Boolean {
        if (file == root) return true
        val prefix = if (root.path.endsWith(File.separator)) root.path else root.path + File.separator
        return file.path.startsWith(prefix)
    }

    private fun entryRelOf(src: WeActive): String {
        src.entryFile?.let { f ->
            WeWebSession.relOf(src.dir, f)?.let { return it }
        }
        val normalized = src.item.entry.replace('\\', '/')
        return WeWebSession.normalizeRel(normalized) ?: normalized
    }
}
