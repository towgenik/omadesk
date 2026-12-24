package dev.omadesk

import dev.omadesk.wm.*

import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import dev.omadesk.shell.ShellClient

/** Outcome of an in-place virtual-display resize from [Bridge.resizeToMonitor]. */
enum class BridgeResizeResult {
    /** Helper resized the virtual display to the requested monitor size. */
    OK,
    /** Helper failed or is unavailable; DeskService should rebuild the Bridge/Desk. */
    FAILED,
    /** Superseded by stop/surface/display/helper-generation change; ignore without teardown. */
    CANCELLED,
}

/**
 * Android 17 (HyperOS 4) keeps a connected monitor in mirroring mode, and a mirroring display may not show app
 * windows. Omadesk works around that without root: the helper creates a desktop display of its own (a virtual
 * display, which is allowed to host apps), and this full-screen window shows that display's picture on the monitor.
 * The desk, the mouse and the keyboard all live on the desktop display.
 *
 * The window also keeps the monitor from mirroring the phone: Android does not mirror onto a display that has
 * content of its own.
 */
class Bridge(private val svc: DeskService, val monitor: Display, private val changed: () -> Unit) {
    private val ctx = svc.createDisplayContext(monitor)
        .createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
    private val wm = ctx.getSystemService(WindowManager::class.java)

    private var root: FrameLayout? = null
    private var message: TextView? = null
    private var surface: Surface? = null
    private var surfaceView: SurfaceView? = null
    private var requesting = false
    private var generation = 0
    private var holderGeneration = 0
    private var retries = 0
    private var windowFailures = 0
    private var stopped = false
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /** The desktop display, once the helper has created it; -1 until then. */
    var displayId = -1
        private set

    private val width get() = wm.maximumWindowMetrics.bounds.width()
    private val height get() = wm.maximumWindowMetrics.bounds.height()
    private val dpi get() = ctx.resources.displayMetrics.densityDpi

    fun start() {
        stopped = false
        addWindow()
    }

    private fun addWindow() {
        val r = FrameLayout(ctx)
        r.setBackgroundColor(Color.BLACK)
        val sv = SurfaceView(ctx)
        surfaceView = sv
        // Above the window itself; while the desktop display has not drawn yet the surface is empty and the
        // message below shows through.
        sv.setZOrderOnTop(true)
        sv.holder.setFormat(PixelFormat.RGBA_8888)
        sv.holder.setFixedSize(width, height)
        val hg = ++holderGeneration
        retries = 0
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (stopped || hg != holderGeneration) return
                surface = holder.surface
                request()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (hg != holderGeneration) return
                surface = null
                generation++
                requesting = false
                releaseDisplay()
            }
        })
        val msg = TextView(ctx).apply {
            setTextColor(0xFF9AA0A6.toInt())
            textSize = 22f
            gravity = Gravity.CENTER
        }
        r.addView(msg, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        r.addView(sv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        message = msg
        showStatus()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.OPAQUE,
        )
        lp.setFitInsetsTypes(0)
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        lp.title = "Omadesk bridge"
        lp.windowAnimations = 0
        try {
            wm.addView(r, lp)
            root = r
            windowFailures = 0
        } catch (e: Exception) {
            android.util.Log.e("Omadesk", "bridge window failed", e)
            root = null
            windowFailures++
            if (e is WindowManager.BadTokenException &&
                svc.maybeRebindAccessibility(monitor.displayId, windowFailures)
            ) return
            if (!stopped) ui.postDelayed({ if (!stopped && root == null) addWindow() }, 1000L)
        }
    }

    fun stop() {
        stopped = true
        generation++
        requesting = false
        releaseDisplay()
        removeWindow()
    }

    private fun removeWindow() {
        holderGeneration++
        generation++
        requesting = false
        root?.let { try { wm.removeViewImmediate(it) } catch (_: Exception) {} }
        root = null
        surface = null
        surfaceView = null
    }

    /**
     * The monitor changed size/rotation. Resize the existing virtual desktop display in place instead
     * of releasing it (which would drop its tasks). [cb] runs on the main thread with an explicit
     * [BridgeResizeResult]; cancelled/superseded requests must not be treated as helper failures.
     */
    fun resizeToMonitor(cb: (BridgeResizeResult) -> Unit): Boolean {
        if (stopped || surface == null || displayId <= 0) return false
        val id = displayId
        val w = width
        val h = height
        val d = dpi
        if (w <= 0 || h <= 0) return false
        val gen = generation
        try { surfaceView?.holder?.setFixedSize(w, h) } catch (_: Exception) {}
        // ShellServer's display_resize wire format is width/height/dpi (DesktopDisplay owns the id).
        ShellClient.request("display_resize", w, h, d) { r ->
            val result = when {
                stopped || gen != generation || displayId != id -> BridgeResizeResult.CANCELLED
                r != null -> BridgeResizeResult.OK
                else -> BridgeResizeResult.FAILED
            }
            cb(result)
        }
        return true
    }

    /** The helper has (re)connected: create the desktop display if we have somewhere to draw it. */
    fun onHelperConnected() {
        if (stopped) return
        val old = displayId
        generation++
        requesting = false
        displayId = -1
        retries = 0
        if (old > 0) ShellClient.request("display_release", old)
        showStatus()
        request()
    }

    /**
     * The desktop display disappeared (the helper stopped). It is created again when the helper is back, on a fresh
     * surface: a new virtual display on the surface the old one used is not drawn on HyperOS.
     */
    fun displayLost() {
        val old = displayId
        generation++
        requesting = false
        displayId = -1
        removeWindow()
        if (old > 0) ShellClient.request("display_release", old)
        if (!stopped) addWindow()
    }

    private fun request() {
        if (stopped) return
        val s = surface ?: return
        if (requesting || displayId > 0 || !ShellClient.connected) return
        requesting = true
        val gen = generation
        ShellClient.createDisplay(s, width, height, dpi) { id ->
            if (stopped || gen != generation) {
                if (id > 0) ShellClient.request("display_release", id)
                return@createDisplay
            }
            if (id > 0) {
                requesting = false
                retries = 0
                displayId = id
                showStatus(null)
                changed()
            } else {
                requesting = false
                displayId = -1
                showStatus("Starting the desktop…")
                if (!stopped && ShellClient.connected && surface != null) {
                    retries++
                    ui.postDelayed({ if (!stopped && gen == generation) request() }, 1500L)
                } else {
                    showStatus("Omadesk could not create its desktop display.")
                    changed()
                }
            }
        }
    }

    private fun releaseDisplay() {
        if (displayId > 0) ShellClient.request("display_release", displayId)
        displayId = -1
        if (!stopped) changed()
    }

    private fun showStatus(error: String? = null) {
        message?.text = when {
            error != null -> error
            displayId > 0 -> ""
            !ShellClient.connected -> "Omadesk is waiting for its window helper.\nOpen Omadesk on the phone to start it."
            else -> "Starting the desktop…"
        }
    }
}
