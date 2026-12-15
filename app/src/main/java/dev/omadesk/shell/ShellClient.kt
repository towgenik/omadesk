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
    @Volatile private var remote: IBinder? = null
    private val self = Binder()

    val connected get() = remote?.isBinderAlive == true

    /** Listeners told (on the main thread) when the helper appears. */
    val onConnected = ArrayList<() -> Unit>()

    fun attach(binder: IBinder) {
        remote = binder
        val data = Parcel.obtain()
        try {
            data.writeStrongBinder(self)
            binder.transact(ShellServer.TRANSACT_REGISTER, data, null, 0)
        } catch (_: Exception) {
        } finally {
            data.recycle()
        }
        main.post { onConnected.toList().forEach { it() } }
    }

    private fun requestSync(line: String): String? {
        val b = remote ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeString(line)
            if (!b.transact(ShellServer.TRANSACT_REQUEST, data, reply, 0)) return null
            val r = reply.readString() ?: return null
            if (r.startsWith("ok\t")) r.substring(3) else {
                android.util.Log.w("Omadesk", "helper: $line -> $r")
                null
            }
        } catch (e: Exception) {
            if (!b.isBinderAlive) remote = null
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
        val exec = if (cmd == "sh" || cmd == "shot" || cmd == "capture" || cmd == "record") slow else io
        exec.execute {
            val r = requestSync(line)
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
                    if (b.transact(ShellServer.TRANSACT_SNAPSHOT, data, reply, 0) && reply.readInt() == 1) {
                        val hb = android.hardware.HardwareBuffer.CREATOR.createFromParcel(reply)
                        bmp = android.graphics.Bitmap.wrapHardwareBuffer(hb, null)
                    }
                } catch (_: Exception) {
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
                    if (b.transact(ShellServer.TRANSACT_DISPLAY, data, reply, 0)) id = reply.readInt()
                } catch (_: Exception) {
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }
            main.post { cb(id) }
        }
    }

    /** One-way pointer event for the virtual mouse; cheap enough to send for every touch move. */
    fun pointer(kind: Int, a: Int, b: Int) {
        val r = remote ?: return
        val data = Parcel.obtain()
        try {
            data.writeInt(kind); data.writeInt(a); data.writeInt(b)
            r.transact(ShellServer.TRANSACT_POINTER, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Exception) {
        } finally {
            data.recycle()
        }
    }

    /** One-way event for the on-demand virtual USB gamepad. */
    fun gamepad(kind: Int, a: Int, b: Int, c: Int = 0) {
        val r = remote ?: return
        val data = Parcel.obtain()
        try {
            data.writeInt(kind); data.writeInt(a); data.writeInt(b); data.writeInt(c)
            r.transact(ShellServer.TRANSACT_GAMEPAD, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Exception) {
        } finally {
            data.recycle()
        }
    }

    fun startGamepad(cb: ((String?) -> Unit)? = null) = request("gamepad_start", cb = cb)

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
                o.optInt("minW"), o.optInt("minH"),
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
        if (method == "debug" && arg != null) {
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
