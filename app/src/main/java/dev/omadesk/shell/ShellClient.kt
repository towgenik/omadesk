package dev.omadesk.shell

import dev.omadesk.wm.*

import dev.omadesk.DeskService
import dev.omadesk.config.Sys

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Rect
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import org.json.JSONArray
import java.util.concurrent.Executors

data class Task(
    val id: Int, val display: Int, val pkg: String, val visible: Boolean, val focused: Boolean,
    val bounds: Rect, val scale: Float, val mode: Int, val ffmode: Int, val resizeable: Boolean = true,
    /** The app's declared minimum window size, 0 when it declares none. */
    val minW: Int = 0, val minH: Int = 0,
    /**
     * Actual top activity component class (strictly topActivity, no base/real fallback), used to decide
     * whether a clean relaunch would discard a deep page/session. Empty when unavailable.
     */
    val topCls: String = "",
)

/** One display as the helper sees it. [state] is one of the [android.view.Display] STATE_* values. */
data class DisplayEntry(
    val id: Int, val name: String, val width: Int, val height: Int, val density: Int,
    val state: Int, val type: Int, val flags: Int, val ownContent: Boolean, val uniqueId: String,
) {
    val stateName: String get() = when (state) {
        android.view.Display.STATE_OFF -> "off"
        android.view.Display.STATE_ON -> "on"
        android.view.Display.STATE_DOZE -> "doze"
        android.view.Display.STATE_DOZE_SUSPEND -> "doze-suspend"
        android.view.Display.STATE_VR -> "vr"
        android.view.Display.STATE_ON_SUSPEND -> "on-suspend"
        else -> "unknown($state)"
    }
}

/** App-side connection to [ShellServer]. Requests run on background threads, never on the caller's. */
object ShellClient {
    private val io = Executors.newSingleThreadExecutor()
    // Slow/shell requests (sh, shot, capture, record) run off the io thread so window management never stalls.
    private val slow = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())
    private val remoteLock = Any()
    @Volatile private var remote: IBinder? = null
    private val rumbleLock = Any()
    private var pendingRumbleStrong = 0
    private var pendingRumbleWeak = 0
    private var rumblePostPending = false
    private val self = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            val uid = Binder.getCallingUid()
            if (uid != 2000 && uid != 0) return false
            if (code == ShellServer.CALLBACK_GAMEPAD_RUMBLE) {
                val packed = try { data.readInt() } catch (_: Throwable) { 0 }
                postRumble((packed ushr 16) and 0xFFFF, packed and 0xFFFF)
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    val connected get() = remote?.isBinderAlive == true

    /** Listeners told (on the main thread) when the helper appears. */
    val onConnected = ArrayList<() -> Unit>()

    /** Listeners told (on the main thread) when the helper binder goes away. */
    val onDisconnected = ArrayList<() -> Unit>()

    /** Listeners told (on the main thread) when the virtual gamepad receives force-feedback (strong, weak 0..100). */
    val onRumble = ArrayList<(Int, Int) -> Unit>()

    private fun postRumble(strong: Int, weak: Int) {
        val s = strong.coerceIn(0, 100)
        val w = weak.coerceIn(0, 100)
        synchronized(rumbleLock) {
            pendingRumbleStrong = s
            pendingRumbleWeak = w
            if (rumblePostPending) return
            rumblePostPending = true
        }
        main.post {
            while (true) {
                val next = synchronized(rumbleLock) {
                    if (!rumblePostPending) null else {
                        rumblePostPending = false
                        pendingRumbleStrong to pendingRumbleWeak
                    }
                } ?: break
                onRumble.toList().forEach { it(next.first, next.second) }
            }
        }
    }

    private fun clearPendingRumble() {
        synchronized(rumbleLock) {
            pendingRumbleStrong = 0
            pendingRumbleWeak = 0
        }
    }

    private fun clearRemoteIfSame(b: IBinder) {
        val changed = synchronized(remoteLock) {
            if (remote === b) {
                remote = null
                true
            } else {
                false
            }
        }
        if (changed) {
            postRumble(0, 0)
            main.post { onDisconnected.toList().forEach { it() } }
        }
    }

    fun attach(binder: IBinder) {
        resetPointerCache()
        resetGamepadCache()
        postRumble(0, 0)
        synchronized(remoteLock) { remote = binder }
        val data = Parcel.obtain()
        try {
            data.writeStrongBinder(self)
            if (!binder.transact(ShellServer.TRANSACT_REGISTER, data, null, 0) && !binder.isBinderAlive) {
                clearRemoteIfSame(binder)
            }
        } catch (_: Exception) {
            if (!binder.isBinderAlive) clearRemoteIfSame(binder)
        } finally {
            data.recycle()
        }
        main.post { onConnected.toList().forEach { it() } }
    }

    private fun requestSync(line: String): String? {
        val b = remote ?: return null
        if (!b.isBinderAlive) {
            clearRemoteIfSame(b)
            return null
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeString(line)
            if (!b.transact(ShellServer.TRANSACT_REQUEST, data, reply, 0)) {
                if (!b.isBinderAlive) clearRemoteIfSame(b)
                return null
            }
            val r = reply.readString() ?: return null
            if (r.startsWith("ok\t")) r.substring(3) else {
                val cmd = line.substringBefore('\t')
                android.util.Log.w("Omadesk", "helper: $cmd -> $r")
                null
            }
        } catch (e: Exception) {
            if (e is android.os.DeadObjectException || !b.isBinderAlive) clearRemoteIfSame(b)
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** Sends a request; [cb] gets the payload on the main thread, or null on failure. */
    fun request(vararg parts: Any, cb: ((String?) -> Unit)? = null) {
        val line = parts.joinToString("\t")
        val cmd = parts.firstOrNull()?.toString()
        when (cmd) {
            "pointer_stop" -> resetPointerCache()
            "gamepad_stop", "gamepad_start" -> {
                resetGamepadCache()
                postRumble(0, 0)
            }
        }
        val exec = if (cmd == "sh" || cmd == "shot" || cmd == "capture" || cmd == "record") slow else io
        exec.execute {
            val r = requestSync(line)
            when (cmd) {
                "pointer_stop" -> resetPointerCache()
                "gamepad_stop", "gamepad_start" -> resetGamepadCache()
            }
            if (cb != null) main.post { cb(r) }
        }
    }

    /** Like [request], but on its own thread: for helper calls that can block for seconds. */
    fun requestSlow(vararg parts: Any, cb: ((String?) -> Unit)? = null) {
        val line = parts.joinToString("\t")
        slow.execute {
            val r = requestSync(line)
            if (cb != null) main.post { cb(r) }
        }
    }

    /** Captures what a window currently shows, for drawing a drag preview. Null if unavailable. */
    fun snapshot(taskId: Int, cb: (android.graphics.Bitmap?) -> Unit) {
        io.execute {
            val b = remote
            var bmp: android.graphics.Bitmap? = null
            if (b != null) {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInt(taskId)
                    if (b.transact(ShellServer.TRANSACT_SNAPSHOT, data, reply, 0)) {
                        if (reply.readInt() == 1) {
                            val hb = android.hardware.HardwareBuffer.CREATOR.createFromParcel(reply)
                            try {
                                bmp = android.graphics.Bitmap.wrapHardwareBuffer(hb, null)
                            } finally {
                                try { hb.close() } catch (_: Throwable) {}
                            }
                        }
                    } else if (!b.isBinderAlive) {
                        clearRemoteIfSame(b)
                    }
                } catch (e: Exception) {
                    if (e is android.os.DeadObjectException || !b.isBinderAlive) clearRemoteIfSame(b)
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }
            main.post { cb(bmp) }
        }
    }

    /** Ask the helper for a desktop display drawing into [surface]. [cb] gets its id on the main thread, or -1. */
    fun createDisplay(surface: android.view.Surface, width: Int, height: Int, dpi: Int, cb: (Int) -> Unit) {
        io.execute {
            var id = -1
            val b = remote
            if (b != null) {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    surface.writeToParcel(data, 0)
                    data.writeInt(width); data.writeInt(height); data.writeInt(dpi)
                    if (b.transact(ShellServer.TRANSACT_DISPLAY, data, reply, 0)) {
                        id = reply.readInt()
                    } else if (!b.isBinderAlive) {
                        clearRemoteIfSame(b)
                    }
                } catch (e: Exception) {
                    if (e is android.os.DeadObjectException || !b.isBinderAlive) clearRemoteIfSame(b)
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }
            main.post { cb(id) }
        }
    }

    private val pointerLock = Any()
    private var pendingMoveX = 0
    private var pendingMoveY = 0
    private var moveFlushPending = false
    private val flushMoveRunnable = Runnable {
        var dx = 0
        var dy = 0
        synchronized(pointerLock) {
            moveFlushPending = false
            dx = pendingMoveX
            dy = pendingMoveY
            pendingMoveX = 0
            pendingMoveY = 0
        }
        if (dx != 0 || dy != 0) sendPointerNow(ShellServer.Pointer.MOVE, dx, dy)
    }

    private fun flushPendingMove() {
        var dx = 0
        var dy = 0
        synchronized(pointerLock) {
            if (moveFlushPending) {
                main.removeCallbacks(flushMoveRunnable)
                moveFlushPending = false
            }
            dx = pendingMoveX
            dy = pendingMoveY
            pendingMoveX = 0
            pendingMoveY = 0
        }
        if (dx != 0 || dy != 0) sendPointerNow(ShellServer.Pointer.MOVE, dx, dy)
    }

    private fun resetPointerCache() {
        synchronized(pointerLock) {
            if (moveFlushPending) {
                main.removeCallbacks(flushMoveRunnable)
                moveFlushPending = false
            }
            pendingMoveX = 0
            pendingMoveY = 0
        }
    }

    private fun sendPointerNow(kind: Int, a: Int, b: Int): Boolean {
        val r = remote ?: return false
        if (!r.isBinderAlive) {
            clearRemoteIfSame(r)
            return false
        }
        val data = Parcel.obtain()
        return try {
            data.writeInt(kind); data.writeInt(a); data.writeInt(b)
            val ok = r.transact(ShellServer.TRANSACT_POINTER, data, null, IBinder.FLAG_ONEWAY)
            if (!ok && !r.isBinderAlive) clearRemoteIfSame(r)
            ok
        } catch (e: Exception) {
            if (e is android.os.DeadObjectException || !r.isBinderAlive) clearRemoteIfSame(r)
            false
        } finally {
            data.recycle()
        }
    }

    /** One-way pointer event for the virtual mouse; coalesces moves to ~60Hz while flushing immediately before clicks/scrolls. */
    fun pointer(kind: Int, a: Int, b: Int) {
        if (kind == ShellServer.Pointer.MOVE || kind == ShellServer.Pointer.SCROLL) {
            if (a == 0 && b == 0) return
        }
        if (kind == ShellServer.Pointer.MOVE) {
            synchronized(pointerLock) {
                pendingMoveX += a
                pendingMoveY += b
                if (!moveFlushPending) {
                    moveFlushPending = true
                    main.postDelayed(flushMoveRunnable, 16L)
                }
            }
            return
        }
        flushPendingMove()
        sendPointerNow(kind, a, b)
    }

    // ---- virtual kernel gamepad (immediate on digital edges, 60Hz coalesced on analog-only deltas) ----

    private val gamepadLock = Any()
    private val gamepadSendLock = Any()

    private var lastGpButtons = 0
    private var lastGpHat = 0
    private var lastGpLx = GamepadHid.STICK_CENTER
    private var lastGpLy = GamepadHid.STICK_CENTER
    private var lastGpRx = GamepadHid.STICK_CENTER
    private var lastGpRy = GamepadHid.STICK_CENTER
    private var lastGpLt = 0
    private var lastGpRt = 0

    private var queuedGpButtons = 0
    private var queuedGpHat = 0
    private var queuedGpLx = GamepadHid.STICK_CENTER
    private var queuedGpLy = GamepadHid.STICK_CENTER
    private var queuedGpRx = GamepadHid.STICK_CENTER
    private var queuedGpRy = GamepadHid.STICK_CENTER
    private var queuedGpLt = 0
    private var queuedGpRt = 0
    private var gpFlushPending = false

    private fun cancelGamepadFlushLocked() {
        if (gpFlushPending) {
            main.removeCallbacks(flushGamepadRunnable)
            gpFlushPending = false
        }
    }

    private fun resetGamepadCacheLocked() {
        cancelGamepadFlushLocked()
        queuedGpButtons = 0
        queuedGpHat = 0
        queuedGpLx = GamepadHid.STICK_CENTER
        queuedGpLy = GamepadHid.STICK_CENTER
        queuedGpRx = GamepadHid.STICK_CENTER
        queuedGpRy = GamepadHid.STICK_CENTER
        queuedGpLt = 0
        queuedGpRt = 0
        lastGpButtons = 0
        lastGpHat = 0
        lastGpLx = GamepadHid.STICK_CENTER
        lastGpLy = GamepadHid.STICK_CENTER
        lastGpRx = GamepadHid.STICK_CENTER
        lastGpRy = GamepadHid.STICK_CENTER
        lastGpLt = 0
        lastGpRt = 0
    }

    private fun resetGamepadCache() {
        synchronized(gamepadSendLock) {
            synchronized(gamepadLock) { resetGamepadCacheLocked() }
        }
    }

    private val flushGamepadRunnable = Runnable {
        synchronized(gamepadSendLock) {
            var buttons = 0
            var hat = 0
            var lx = GamepadHid.STICK_CENTER
            var ly = GamepadHid.STICK_CENTER
            var rx = GamepadHid.STICK_CENTER
            var ry = GamepadHid.STICK_CENTER
            var lt = 0
            var rt = 0
            var send = false
            synchronized(gamepadLock) {
                gpFlushPending = false
                if (queuedGpButtons != lastGpButtons || queuedGpHat != lastGpHat ||
                    queuedGpLx != lastGpLx || queuedGpLy != lastGpLy ||
                    queuedGpRx != lastGpRx || queuedGpRy != lastGpRy ||
                    queuedGpLt != lastGpLt || queuedGpRt != lastGpRt
                ) {
                    buttons = queuedGpButtons
                    hat = queuedGpHat
                    lx = queuedGpLx
                    ly = queuedGpLy
                    rx = queuedGpRx
                    ry = queuedGpRy
                    lt = queuedGpLt
                    rt = queuedGpRt
                    send = true
                }
            }
            if (send) sendGamepadNow(buttons, hat, lx, ly, rx, ry, lt, rt)
        }
    }

    /** Must be called with gamepadSendLock held and gamepadLock NOT held. */
    private fun sendGamepadNow(
        buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int,
    ): Boolean {
        if (!sendGamepadWire(buttons, hat, lx, ly, rx, ry, lt, rt)) return false
        synchronized(gamepadLock) {
            lastGpButtons = buttons
            lastGpHat = hat
            lastGpLx = lx
            lastGpLy = ly
            lastGpRx = rx
            lastGpRy = ry
            lastGpLt = lt
            lastGpRt = rt
        }
        return true
    }

    private fun sendGamepadWire(
        buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int,
    ): Boolean {
        val r = remote ?: return false
        if (!r.isBinderAlive) {
            clearRemoteIfSame(r)
            return false
        }
        val data = Parcel.obtain()
        return try {
            data.writeInt(buttons)
            data.writeInt((hat and 0xFF) or ((lt and 0x7FFF) shl 8))
            data.writeInt((lx and 0xFFFF) or ((ly and 0xFFFF) shl 16))
            data.writeInt((rx and 0xFFFF) or ((ry and 0xFFFF) shl 16))
            data.writeInt(rt and 0x7FFF)
            val ok = r.transact(ShellServer.TRANSACT_GAMEPAD, data, null, IBinder.FLAG_ONEWAY)
            if (!ok && !r.isBinderAlive) clearRemoteIfSame(r)
            ok
        } catch (e: Exception) {
            if (e is android.os.DeadObjectException || !r.isBinderAlive) clearRemoteIfSame(r)
            false
        } finally {
            data.recycle()
        }
    }

    fun gamepad(buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int) {
        val cleanButtons = buttons and GamepadHid.VALID_BUTTON_MASK
        val cleanHat = hat and 0x0F
        val clx = lx.coerceIn(0, GamepadHid.STICK_MAX)
        val cly = ly.coerceIn(0, GamepadHid.STICK_MAX)
        val crx = rx.coerceIn(0, GamepadHid.STICK_MAX)
        val cry = ry.coerceIn(0, GamepadHid.STICK_MAX)
        val clt = lt.coerceIn(0, GamepadHid.TRIGGER_MAX)
        val crt = rt.coerceIn(0, GamepadHid.TRIGGER_MAX)
        synchronized(gamepadSendLock) {
            var sendNow = false
            synchronized(gamepadLock) {
                val digitalChanged = cleanButtons != lastGpButtons || cleanHat != lastGpHat
                val triggerEdge = (clt == 0) != (lastGpLt == 0) || (crt == 0) != (lastGpRt == 0)
                val leftCenter = clx == GamepadHid.STICK_CENTER && cly == GamepadHid.STICK_CENTER
                val lastLeftCenter = lastGpLx == GamepadHid.STICK_CENTER && lastGpLy == GamepadHid.STICK_CENTER
                val rightCenter = crx == GamepadHid.STICK_CENTER && cry == GamepadHid.STICK_CENTER
                val lastRightCenter = lastGpRx == GamepadHid.STICK_CENTER && lastGpRy == GamepadHid.STICK_CENTER
                val centerEdge = leftCenter != lastLeftCenter || rightCenter != lastRightCenter
                val sameAsLast = !digitalChanged &&
                    clx == lastGpLx && cly == lastGpLy &&
                    crx == lastGpRx && cry == lastGpRy &&
                    clt == lastGpLt && crt == lastGpRt
                if (sameAsLast) {
                    // A sub-16ms deflection returned to the last sent state: cancel the stale queued flush.
                    cancelGamepadFlushLocked()
                    queuedGpButtons = lastGpButtons
                    queuedGpHat = lastGpHat
                    queuedGpLx = lastGpLx
                    queuedGpLy = lastGpLy
                    queuedGpRx = lastGpRx
                    queuedGpRy = lastGpRy
                    queuedGpLt = lastGpLt
                    queuedGpRt = lastGpRt
                    return
                }
                val sameAsQueued = cleanButtons == queuedGpButtons && cleanHat == queuedGpHat &&
                    clx == queuedGpLx && cly == queuedGpLy &&
                    crx == queuedGpRx && cry == queuedGpRy &&
                    clt == queuedGpLt && crt == queuedGpRt
                if (sameAsQueued && gpFlushPending) return
                if (digitalChanged || triggerEdge || centerEdge) {
                    cancelGamepadFlushLocked()
                    sendNow = true
                } else {
                    queuedGpButtons = cleanButtons
                    queuedGpHat = cleanHat
                    queuedGpLx = clx
                    queuedGpLy = cly
                    queuedGpRx = crx
                    queuedGpRy = cry
                    queuedGpLt = clt
                    queuedGpRt = crt
                    if (!gpFlushPending) {
                        gpFlushPending = true
                        main.postDelayed(flushGamepadRunnable, 16L)
                    }
                    return
                }
                // Keep queued state in sync for an immediate send too (retry/dedup on failure).
                queuedGpButtons = cleanButtons
                queuedGpHat = cleanHat
                queuedGpLx = clx
                queuedGpLy = cly
                queuedGpRx = crx
                queuedGpRy = cry
                queuedGpLt = clt
                queuedGpRt = crt
            }
            if (sendNow) {
                sendGamepadNow(cleanButtons, cleanHat, clx, cly, crx, cry, clt, crt)
            }
        }
    }

    fun gamepadReset() {
        synchronized(gamepadSendLock) {
            synchronized(gamepadLock) { resetGamepadCacheLocked() }
            sendGamepadNow(
                0, 0,
                GamepadHid.STICK_CENTER, GamepadHid.STICK_CENTER,
                GamepadHid.STICK_CENTER, GamepadHid.STICK_CENTER,
                0, 0,
            )
        }
    }

    fun startGamepad(displayId: Int = -1, cb: ((String?) -> Unit)? = null) =
        request("gamepad_start", displayId, cb = cb)

    fun stopGamepad() = request("gamepad_stop")

    private val pending = HashMap<String, String>()

    /** Like [request], but while one is queued under [key] a newer one replaces it. For per-frame updates. */
    fun latest(key: String, vararg parts: Any) {
        val line = parts.joinToString("\t")
        synchronized(pending) { if (pending.put(key, line) != null) return }
        io.execute {
            val l = synchronized(pending) { pending.remove(key) } ?: return@execute
            requestSync(l)
        }
    }

    fun tasks(display: Int, cb: (List<Task>?) -> Unit) = request("tasks", display) { r ->
        cb(r?.let(::parseTasks))
    }

    /**
     * Resize several tasks in fast WM round-trips (used by the desktop recovery guard). Requests are
     * chunked to the helper's 64-task limit; each chunk is independent and failed ids are logged.
     */
    fun resizeBatch(commands: List<Pair<Int, Rect>>) {
        if (commands.isEmpty()) return
        var start = 0
        while (start < commands.size) {
            val end = minOf(start + MAX_RESIZE_BATCH, commands.size)
            val parts = ArrayList<Any>(1 + (end - start) * 5)
            parts.add("resize_batch")
            for (i in start until end) {
                val (id, r) = commands[i]
                parts.add(id)
                parts.add(r.left)
                parts.add(r.top)
                parts.add(r.right)
                parts.add(r.bottom)
            }
            request(*parts.toTypedArray(), cb = { reply ->
                if (!reply.isNullOrEmpty()) {
                    android.util.Log.w("Omadesk", "resize_batch failed tasks: $reply")
                }
            })
            start = end
        }
    }

    private const val MAX_RESIZE_BATCH = 64

    /** The system's display inventory, live from the helper ([null] when it is offline). */
    fun displays(cb: (List<DisplayEntry>?) -> Unit) = request("displays") { r ->
        cb(r?.let(::parseDisplays))
    }

    private fun parseDisplays(json: String): List<DisplayEntry> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            DisplayEntry(
                o.getInt("id"), o.optString("name"), o.optInt("width"), o.optInt("height"), o.optInt("density"),
                o.optInt("state"), o.optInt("type"), o.optInt("flags"), o.optBoolean("ownContent"), o.optString("uniqueId"),
            )
        }
    }

    private fun parseTasks(json: String): List<Task> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val b = o.optJSONArray("bounds")
            Task(
                o.getInt("id"), o.optInt("display"), o.optString("pkg"), o.optBoolean("visible"), o.optBoolean("focused"),
                if (b != null) Rect(b.getInt(0), b.getInt(1), b.getInt(2), b.getInt(3)) else Rect(),
                o.optDouble("scale", 1.0).toFloat(), o.optInt("mode"), o.optInt("ffmode", -1), o.optBoolean("resizeable", true),
                o.optInt("minW"), o.optInt("minH"), o.optString("topCls"),
            )
        }
    }
}

/** Receives the helper's binder. Only the shell user (or root) may deliver it. */
class HelperProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val uid = Binder.getCallingUid()
        if (uid != 2000 && uid != 0) throw SecurityException("not shell")
        if (method == "binder") {
            extras?.getBinder("binder")?.let(ShellClient::attach)
            // The helper calls us whenever our process has (re)started: make sure the taskbar service came back too.
            val ctx = context
            if (ctx != null) Handler(Looper.getMainLooper()).postDelayed({ dev.omadesk.config.Sys.ensureServiceBound(ctx) }, 3000)
        }
        // Test hook for the shell user only (checked above): drive features that need a real keyboard or mouse.
        if (dev.omadesk.BuildConfig.DEBUG && method == "debug" && arg != null) {
            Handler(Looper.getMainLooper()).post { dev.omadesk.DeskService.instance?.desk?.debug(arg) }
        }
        return Bundle()
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
