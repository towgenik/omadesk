package dev.omadesk.shell

import dev.omadesk.wm.*

import android.graphics.Rect
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.IBinder
import android.os.Looper
import android.view.InputDevice
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import kotlin.concurrent.thread

/**
 * Runs as the shell user (uid 2000), started over adb with app_process. It gives the app the
 * window-management and input calls that only shell or system may make.
 *
 * Protocol: one request per line, fields separated by tabs; one reply line, "ok\t<payload>" or "err\t<message>".
 */
object ShellServer {
    const val SOCKET = "omadesk_shell"
    const val VERSION = 1

    /** Exception whose toString() is just the message, so helper err replies stay user-readable. */
    private class HelperError(message: String) : Exception(message) {
        override fun toString(): String = message ?: ""
    }

    private val associated = HashSet<String>()
    @Volatile private var appUid = -1

    private fun isAllowedUid(uid: Int): Boolean =
        uid >= 0 && (uid == 0 || uid == 2000 || (appUid > 0 && uid == appUid))

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.firstOrNull() == "--call") {
            println(call(args.drop(1).joinToString("\t")))
            return
        }
        val allowedUid = args.firstOrNull()?.toIntOrNull() ?: -1
        if (allowedUid <= 0) {
            System.err.println("invalid allowed uid: $allowedUid")
            return
        }
        if (Looper.myLooper() == null) Looper.prepareMainLooper()
        appUid = allowedUid
        val server = try {
            LocalServerSocket(SOCKET)
        } catch (e: Throwable) {
            System.err.println("already running? $e")
            return
        }
        println("omadesk shell server v$VERSION up, serving uid $allowedUid")
        try {
            Runtime.getRuntime().addShutdownHook(Thread({
                try { stopAllGamepadsForLinkLoss() } catch (_: Throwable) {}
            }, "omadesk-gamepad-cleanup"))
        } catch (_: Throwable) {}
        thread(isDaemon = true) {
            while (true) {
                synchronized(linkLock) {
                    while (appLinked) {
                        try { linkLock.wait() } catch (_: InterruptedException) {}
                    }
                }
                try { if (!appLinked) sendBinder() } catch (t: Throwable) { System.err.println("sendBinder: $t") }
                synchronized(linkLock) {
                    if (!appLinked) try { linkLock.wait(3000) } catch (_: InterruptedException) {}
                }
            }
        }
        while (true) {
            val s = server.accept()
            val uid = try { s.peerCredentials.uid } catch (_: Throwable) { -1 }
            if (!isAllowedUid(uid)) {
                try { s.close() } catch (_: Throwable) {}
                continue
            }
            thread(isDaemon = true) { serve(s) }
        }
    }

    // ---- binder channel to the app (SELinux forbids apps from connecting to a shell socket) ----

    const val AUTHORITY = "dev.omadesk.helper"
    const val TRANSACT_REQUEST = 1
    const val TRANSACT_REGISTER = 2
    const val TRANSACT_SNAPSHOT = 3
    const val TRANSACT_POINTER = 4
    const val TRANSACT_DISPLAY = 5
    const val TRANSACT_GAMEPAD = 6
    /** Slot-aware gamepad input: int slot (0..7) followed by the same packed ints as [TRANSACT_GAMEPAD]. */
    const val TRANSACT_GAMEPAD_SLOT = 7
    /** One-way server->app callback on the app's binder: packed (strong shl 16) or weak rumble (0..100 each). */
    const val CALLBACK_GAMEPAD_RUMBLE = 1
    /** One-way server->app remote-slot rumble callback: int slot (1..7), then packed strong/weak (0..100 each). */
    const val CALLBACK_GAMEPAD_SLOT_RUMBLE = 2
    @Volatile private var appLinked = false
    private val linkLock = Object()
    private var appClient: IBinder? = null
    private var appDeath: IBinder.DeathRecipient? = null

    /** Send a game-driven rumble update to the app (never call while holding linkLock). */
    internal fun sendGamepadRumble(strong: Int, weak: Int) {
        val client = synchronized(linkLock) { appClient } ?: return
        if (!client.isBinderAlive) return
        val data = android.os.Parcel.obtain()
        try {
            val s = strong.coerceIn(0, 100)
            val w = weak.coerceIn(0, 100)
            data.writeInt((s shl 16) or w)
            client.transact(CALLBACK_GAMEPAD_RUMBLE, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Throwable) {
        } finally {
            data.recycle()
        }
    }

    /** Send a remote slot's (1..7) force-feedback update to the app (never call while holding linkLock). */
    internal fun sendSlotGamepadRumble(slot: Int, strong: Int, weak: Int) {
        if (!GamepadHub.isRemoteSlot(slot)) return
        val client = synchronized(linkLock) { appClient } ?: return
        if (!client.isBinderAlive) return
        val data = android.os.Parcel.obtain()
        try {
            val s = strong.coerceIn(0, 100)
            val w = weak.coerceIn(0, 100)
            data.writeInt(slot)
            data.writeInt((s shl 16) or w)
            client.transact(CALLBACK_GAMEPAD_SLOT_RUMBLE, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Throwable) {
        } finally {
            data.recycle()
        }
    }

    private val service = object : android.os.Binder() {
        override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
            val uid = getCallingUid()
            if (!isAllowedUid(uid)) return false
            when (code) {
                TRANSACT_REQUEST -> {
                    val line = data.readString() ?: ""
                    val r = try {
                        "ok\t" + handle(line.split('\t'))
                    } catch (t: Throwable) {
                        val c = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
                        "err\t$c"
                    }
                    reply?.writeString(r)
                    return true
                }
                TRANSACT_SNAPSHOT -> {
                    val buffer = try {
                        val snap = atmCall("takeTaskSnapshot", data.readInt(), false)
                        snap?.javaClass?.getMethod("getHardwareBuffer")?.invoke(snap) as? android.hardware.HardwareBuffer
                    } catch (t: Throwable) { null }
                    if (buffer == null) {
                        reply?.writeInt(0)
                    } else {
                        try {
                            if (reply != null) {
                                reply.writeInt(1)
                                buffer.writeToParcel(reply, 0)
                            }
                        } finally {
                            try { buffer.close() } catch (_: Throwable) {}
                        }
                    }
                    return true
                }
                TRANSACT_POINTER -> {
                    Pointer.event(data.readInt(), data.readInt(), data.readInt())
                    return true
                }
                TRANSACT_GAMEPAD -> {
                    val buttons = data.readInt()
                    val hatAndLt = data.readInt()
                    val lxy = data.readInt()
                    val rxy = data.readInt()
                    val rt = data.readInt()
                    Gamepad.report(
                        buttons = buttons,
                        hat = hatAndLt and 0xFF,
                        lx = lxy and 0xFFFF,
                        ly = (lxy ushr 16) and 0xFFFF,
                        rx = rxy and 0xFFFF,
                        ry = (rxy ushr 16) and 0xFFFF,
                        lt = (hatAndLt ushr 8) and 0x7FFF,
                        rt = rt and 0x7FFF,
                    )
                    return true
                }
                TRANSACT_GAMEPAD_SLOT -> {
                    val slot = data.readInt()
                    val buttons = data.readInt()
                    val hatAndLt = data.readInt()
                    val lxy = data.readInt()
                    val rxy = data.readInt()
                    val rt = data.readInt()
                    reportGamepadSlot(
                        slot = slot,
                        buttons = buttons,
                        hat = hatAndLt and 0xFF,
                        lx = lxy and 0xFFFF,
                        ly = (lxy ushr 16) and 0xFFFF,
                        rx = rxy and 0xFFFF,
                        ry = (rxy ushr 16) and 0xFFFF,
                        lt = (hatAndLt ushr 8) and 0x7FFF,
                        rt = rt and 0x7FFF,
                    )
                    return true
                }
                TRANSACT_DISPLAY -> {
                    var surface: android.view.Surface? = null
                    val id = try {
                        val s = android.view.Surface.CREATOR.createFromParcel(data)
                        surface = s
                        DesktopDisplay.create(s, data.readInt(), data.readInt(), data.readInt())
                    } catch (t: Throwable) {
                        val c = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
                        System.err.println("desktop display: $c")
                        -1
                    } finally {
                        try { surface?.release() } catch (_: Throwable) {}
                    }
                    reply?.writeInt(id)
                    return true
                }
                TRANSACT_REGISTER -> {
                    val client = try { data.readStrongBinder() } catch (_: Throwable) { null }
                    if (client == null) {
                        synchronized(linkLock) {
                            appLinked = false
                            linkLock.notifyAll()
                        }
                        try { stopAllGamepadsForLinkLoss() } catch (_: Throwable) {}
                        return true
                    }
                    val recipient = IBinder.DeathRecipient {
                        var cleared = false
                        synchronized(linkLock) {
                            if (appClient === client) {
                                appClient = null
                                appDeath = null
                                appLinked = false
                                linkLock.notifyAll()
                                cleared = true
                            }
                        }
                        // App process died: release every uinput pad (local + remote) so none linger.
                        if (cleared) {
                            try { stopAllGamepadsForLinkLoss() } catch (_: Throwable) {}
                        }
                    }
                    var linked = false
                    try {
                        client.linkToDeath(recipient, 0)
                        linked = true
                    } catch (_: android.os.RemoteException) {
                    } catch (_: Throwable) {
                    }
                    var oldClient: IBinder? = null
                    var oldDeath: IBinder.DeathRecipient? = null
                    synchronized(linkLock) {
                        if (linked) {
                            oldClient = appClient
                            oldDeath = appDeath
                            appClient = client
                            appDeath = recipient
                            appLinked = true
                        } else {
                            appLinked = false
                            linkLock.notifyAll()
                        }
                    }
                    val oc = oldClient
                    val od = oldDeath
                    if (oc != null && od != null && oc !== client) {
                        try { oc.unlinkToDeath(od, 0) } catch (_: Throwable) {}
                    }
                    return true
                }
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    /** Hands our binder to the app by calling its content provider (which also starts the app if needed). */
    private fun sendBinder() {
        if (appUid <= 0) return
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val token = android.os.Binder()
        val get = am.javaClass.methods.first { it.name == "getContentProviderExternal" && it.parameterTypes.size == 4 }
        val holder = get.invoke(am, AUTHORITY, 0, token, "omadesk") ?: return
        try {
            val info = field(holder, "info")
            val appInfo = field(info, "applicationInfo")
            if ((field(appInfo, "uid") as? Int) != appUid) return
            val provider = field(holder, "provider") ?: return
            val extras = android.os.Bundle()
            extras.putBinder("binder", service)
            val source = android.content.AttributionSource.Builder(android.os.Process.myUid()).setPackageName("com.android.shell").build()
            val call = provider.javaClass.methods.first { it.name == "call" && it.parameterTypes.size == 5 }
            call.invoke(provider, source, AUTHORITY, "binder", null, extras)
        } finally {
            try {
                am.javaClass.methods.first { it.name == "removeContentProviderExternalAsUser" }.invoke(am, AUTHORITY, token, 0)
            } catch (_: Throwable) {}
        }
    }

    private fun call(line: String): String {
        val s = LocalSocket()
        try {
            s.connect(LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.ABSTRACT))
            val peerUid = try { s.peerCredentials.uid } catch (_: Throwable) { -1 }
            if (peerUid != 0 && peerUid != 2000) throw SecurityException("untrusted helper uid $peerUid")
            val out = PrintWriter(s.outputStream, true)
            out.println(line)
            val r = BufferedReader(InputStreamReader(s.inputStream)).readLine()
            return r ?: "err\tno reply"
        } finally {
            try { s.close() } catch (_: Throwable) {}
        }
    }

    private fun serve(s: LocalSocket) {
        try {
            val reader = BufferedReader(InputStreamReader(s.inputStream))
            val out = PrintWriter(s.outputStream, true)
            while (true) {
                val line = reader.readLine() ?: break
                val reply = try {
                    "ok\t" + handle(line.split('\t'))
                } catch (t: Throwable) {
                    val c = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
                    "err\t" + c.toString().replace('\n', ' ').replace('\t', ' ')
                }
                out.println(reply.replace('\n', '\u0001'))
            }
        } catch (_: Throwable) {
        } finally {
            try { s.close() } catch (_: Throwable) {}
        }
    }

    private fun handle(a: List<String>): String = when (a[0]) {
        "ping" -> "$VERSION"
        "tasks" -> tasks(a.getOrNull(1)?.toIntOrNull() ?: -1)
        "resize" -> { atmCall("resizeTask", a[1].toInt(), Rect(a[2].toInt(), a[3].toInt(), a[4].toInt(), a[5].toInt()), 0); "" }
        "resize_batch" -> resizeBatch(a.drop(1))
        "close" -> atmCall("removeTask", a[1].toInt()).toString()
        "focus" -> { focus(a[1].toInt()); "" }
        "reorder" -> { focus(a[1].toInt(), a11yStyle = false); "" }
        "move" -> { move(a[1].toInt(), a[2].toInt()); "" }
        "place" -> { place(a[1].toInt(), Rect(a[2].toInt(), a[3].toInt(), a[4].toInt(), a[5].toInt()), a[6].toFloat()); "" }
        "wmode" -> { wmode(a[1].toInt(), a[2].toInt(), Rect(a[3].toInt(), a[4].toInt(), a[5].toInt(), a[6].toInt()), a.getOrNull(7)?.toIntOrNull() ?: 0); "" }
        // Bounded in-place migration of a task MIUI may have tracked as freeform: mode 1 lets WMShell's
        // task-info listener run its cleanup branch, then mode 6 + bounds reassert a managed desktop window.
        "sanitize" -> sanitize(a[1].toInt(), Rect(a[2].toInt(), a[3].toInt(), a[4].toInt(), a[5].toInt()))
        "taskdpi" -> { taskDpi(a[1].toInt(), a[2].toInt()); "" }
        "hide" -> { hide(a[1].toInt(), a[2] == "1"); "" }
        "mouse" -> mouse(a[1].toInt())
        "panel" -> { panel(a[1].toInt()); "" }
        "fixnav" -> fixNav()
        "displays" -> displays()
        "display_release" -> { DesktopDisplay.release(a.getOrNull(1)?.toIntOrNull() ?: -1); "" }
        "display_resize" -> { DesktopDisplay.resize(a[1].toInt(), a[2].toInt(), a[3].toInt()); "" }
        "density" -> density(a[1].toInt(), a.getOrNull(2)?.toIntOrNull())
        "imepolicy" -> imePolicy(a[1].toInt(), a.getOrNull(2)?.toIntOrNull())
        "pointer_start" -> Pointer.start(a[1].toInt())
        "pointer_stop" -> { Pointer.stop(); "" }
        "pointer" -> { Pointer.event(a[1].toInt(), a[2].toInt(), a[3].toInt()); "" }
        "gamepad_start" -> Gamepad.start(a.getOrNull(1)?.toIntOrNull() ?: -1)
        "gamepad_stop" -> { Gamepad.stop(); "" }
        "gamepad_disassociate" -> { Gamepad.disassociate(); "" }
        "gamepad_status" -> Gamepad.status()
        "gamepad_slot_start" -> {
            val slot = a.getOrNull(1)?.toIntOrNull() ?: throw IllegalArgumentException("no gamepad slot")
            startGamepadSlot(slot, a.getOrNull(2)?.toIntOrNull() ?: -1)
        }
        "gamepad_slot_stop" -> {
            val slot = a.getOrNull(1)?.toIntOrNull() ?: throw IllegalArgumentException("no gamepad slot")
            stopGamepadSlot(slot)
            ""
        }
        "gamepad_slot_stop_all" -> { stopAllRemoteGamepads(); "" }
        "gamepad_slot_status" -> gamepadSlotStatus(a)
        "text" -> typeText(a[1].toInt(), a.drop(2).joinToString("\t"))
        "key" -> { key(a[1].toInt(), a[2].toInt(), a.getOrNull(3)?.toIntOrNull() ?: 0); "" }
        "clip" -> clip(a.getOrNull(1) ?: "get")
        "shot" -> shot(a[1].toInt())
        "capture" -> capture(a[1].toInt(), a[2])
        "record" -> Recorder.command(a.drop(1))
        "sh" -> sh(a.drop(1).joinToString("\t"))
        else -> throw IllegalArgumentException("unknown command ${a[0]}")
    }

    // ---- activity task manager ----

    private val atm: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    private val atmMethodCache = java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method>()

    private fun atmCall(name: String, vararg args: Any?): Any? {
        val key = "$name#${args.size}"
        val m = atmMethodCache.getOrPut(key) {
            atm.javaClass.methods.first { it.name == name && it.parameterTypes.size == args.size }
        }
        return m.invoke(atm, *args)
    }

    /**
     * Bring a task to the front and give it focus. setFocusedTask only reorders; startActivityFromRecents
     * re-applies launch defaults, which on this display means Xiaomi's floating-window mode, so it is the fallback
     * only and is told to keep multi-window mode.
     */
    private fun focus(taskId: Int) = focus(taskId, a11yStyle = true)

    /**
     * Bring a task to the front. setFocusedTask is what the system itself calls when a window is clicked: it
     * reorders *and* runs the transition that restacks the surfaces. A bare WindowContainerTransaction reorder
     * changes the order on paper only, leaving the old window's pixels on top, so it is used only on request.
     */
    private fun focus(taskId: Int, a11yStyle: Boolean) {
        if (!a11yStyle) {
            val token = taskToken(taskId)
            val wctClass = Class.forName("android.window.WindowContainerTransaction")
            val tokenClass = Class.forName("android.window.WindowContainerToken")
            val wct = wctClass.getConstructor().newInstance()
            wctClass.getMethod("reorder", tokenClass, Boolean::class.javaPrimitiveType).invoke(wct, token, true)
            val org = Class.forName("android.window.WindowOrganizer")
            org.getMethod("applyTransaction", wctClass).invoke(org.getConstructor().newInstance(), wct)
            return
        }
        try {
            atmCall("setFocusedTask", taskId)
        } catch (t: Throwable) {
            val opts = android.os.Bundle().apply { putInt("android.activity.windowingMode", 6) }
            atmCall("startActivityFromRecents", taskId, opts)
        }
    }

    /** Task ids on a display in true stacking order, top-most first. */
    private fun stacking(displayId: Int): List<Int> = try {
        (atmCall("getAllRootTaskInfosOnDisplay", displayId) as List<*>).mapNotNull { field(it, "taskId") as? Int }
    } catch (t: Throwable) { emptyList() }

    // ---- window container transactions (bounds + Xiaomi floating-window scale / hidden state) ----

    private fun taskToken(taskId: Int): Any {
        val list = atmCall("getTasks", 200, false, false, -1) as List<*>
        val t = list.firstOrNull { field(it, "taskId") == taskId } ?: throw IllegalStateException("no task $taskId")
        return field(t, "token") ?: throw IllegalStateException("no token")
    }

    private fun applyChange(taskId: Int, bounds: Rect?, build: (Any) -> Unit) {
        val token = taskToken(taskId)
        val wctClass = Class.forName("android.window.WindowContainerTransaction")
        val tokenClass = Class.forName("android.window.WindowContainerToken")
        val wct = wctClass.getConstructor().newInstance()
        if (bounds != null) wctClass.getMethod("setBounds", tokenClass, Rect::class.java).invoke(wct, token, bounds)
        val changeClass = Class.forName("miui.app.MiuiFreeFormManager\$MiuiFreeFormInfoChange")
        val change = changeClass.getConstructor().newInstance()
        build(change)
        wctClass.getMethod("setMiuiFreeformInfoChange", tokenClass, changeClass).invoke(wct, token, change)
        val org = Class.forName("android.window.WindowOrganizer")
        org.getMethod("applyTransaction", wctClass).invoke(org.getConstructor().newInstance(), wct)
    }

    /**
     * Resize several tasks in one helper round-trip, as `id left top right bottom` groups.
     * Each task is attempted independently so one vanished task cannot block the rest.
     */
    private fun resizeBatch(args: List<String>): String {
        require(args.size % 5 == 0) { "resize_batch expects id/l/t/r/b groups" }
        require(args.size / 5 <= 64) { "too many tasks in resize_batch" }
        val failed = ArrayList<String>()
        var i = 0
        while (i < args.size) {
            val id = args[i].toIntOrNull()
            val l = args[i + 1].toIntOrNull()
            val t = args[i + 2].toIntOrNull()
            val r = args[i + 3].toIntOrNull()
            val b = args[i + 4].toIntOrNull()
            if (id == null || l == null || t == null || r == null || b == null) {
                throw IllegalArgumentException("bad resize_batch argument")
            }
            try {
                atmCall("resizeTask", id, Rect(l, t, r, b), 0)
            } catch (_: Throwable) {
                failed.add(id.toString())
            }
            i += 5
        }
        return failed.joinToString(",")
    }

    /** Scale goes through a window transaction (only when it differs); bounds go through resizeTask, which Xiaomi's frame follows cleanly. */
    private fun place(taskId: Int, bounds: Rect, scale: Float) {
        val cur = try { field(freeformInfo?.invoke(null, taskId), "freeFormScale") as? Float } catch (t: Throwable) { null }
        if (cur == null || kotlin.math.abs(cur - scale) > 0.01f) {
            applyChange(taskId, null) { c ->
                c.javaClass.getMethod("setMiuiFreeformScale", Float::class.javaPrimitiveType).invoke(c, scale)
            }
        }
        atmCall("resizeTask", taskId, bounds, 0)
    }

    /**
     * Move [taskId] to [displayId]. Clears Omadesk's desktop always-on-top flag before moving, resets
     * windowing mode/bounds to fullscreen when returning to Display 0 (phone), falls back to `am display
     * move-stack` / `startActivityFromRecents` if `moveRootTaskToDisplay` fails, and focuses the moved task.
     */
    private fun move(taskId: Int, displayId: Int) {
        try {
            val token = taskToken(taskId)
            val wctClass = Class.forName("android.window.WindowContainerTransaction")
            val tokenClass = Class.forName("android.window.WindowContainerToken")
            val wct = wctClass.getConstructor().newInstance()
            val toPhone = displayId == android.view.Display.DEFAULT_DISPLAY
            try {
                wctClass.getMethod("setAlwaysOnTop", tokenClass, Boolean::class.javaPrimitiveType).invoke(wct, token, !toPhone)
            } catch (_: Throwable) {
            }
            if (toPhone) {
                wctClass.getMethod("setWindowingMode", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, 1)
                wctClass.getMethod("setBounds", tokenClass, Rect::class.java).invoke(wct, token, Rect())
                try {
                    wctClass.getMethod("setDensityDpi", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, 0)
                } catch (_: Throwable) {
                }
            } else {
                // Entering an external desktop starts managed multi-window mode instead of MIUI freeform.
                // Applied before moveRootTaskToDisplay so the task never enters that display's default
                // freeform stack; Desk adopts the final bounds immediately afterwards.
                try {
                    wctClass.getMethod("setWindowingMode", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, 6)
                    wctClass.getMethod("setDensityDpi", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, 0)
                } catch (_: Throwable) {
                }
            }
            val org = Class.forName("android.window.WindowOrganizer")
            org.getMethod("applyTransaction", wctClass).invoke(org.getConstructor().newInstance(), wct)
        } catch (_: Throwable) {
        }
        var moved = try {
            atmCall("moveRootTaskToDisplay", taskId, displayId)
            true
        } catch (_: Throwable) {
            false
        }
        if (!moved) {
            val out = sh("am display move-stack $taskId $displayId 2>&1")
            moved = !out.contains("Error", ignoreCase = true) && !out.contains("Exception", ignoreCase = true)
        }
        if (!moved) {
            val opts = android.os.Bundle().apply {
                putInt("android.activity.launchDisplayId", displayId)
                if (displayId != android.view.Display.DEFAULT_DISPLAY) putInt("android.activity.windowingMode", 6)
            }
            atmCall("startActivityFromRecents", taskId, opts)
        }
        try { focus(taskId) } catch (_: Throwable) {}
    }

    /** Put a task in the given windowing mode with the given bounds, in one transaction. */
    private fun wmode(taskId: Int, mode: Int, bounds: Rect, dpi: Int = 0) {
        val token = taskToken(taskId)
        val wctClass = Class.forName("android.window.WindowContainerTransaction")
        val tokenClass = Class.forName("android.window.WindowContainerToken")
        val wct = wctClass.getConstructor().newInstance()
        wctClass.getMethod("setWindowingMode", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, mode)
        wctClass.getMethod("setBounds", tokenClass, Rect::class.java).invoke(wct, token, bounds)
        if (dpi != 0) {
            val targetDpi = if (dpi < 0) defaultDisplayDensity() else dpi
            try {
                wctClass.getMethod("setDensityDpi", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, targetDpi)
            } catch (_: Throwable) {
            }
        }
        // Keep our windows above the display's home screen, so clicking the desktop does not bury them.
        try {
            wctClass.getMethod("setAlwaysOnTop", tokenClass, Boolean::class.javaPrimitiveType).invoke(wct, token, true)
        } catch (_: Throwable) {
        }
        val org = Class.forName("android.window.WindowOrganizer")
        org.getMethod("applyTransaction", wctClass).invoke(org.getConstructor().newInstance(), wct)
    }

    private sealed class TaskModeResult {
        data class Mode(val mode: Int) : TaskModeResult()
        object Gone : TaskModeResult()
        object Error : TaskModeResult()
    }

    /**
     * Current windowing mode for [taskId]. Query/reflection failures are [TaskModeResult.Error], distinct
     * from a successful query that did not find the task ([TaskModeResult.Gone]).
     */
    private fun taskMode(taskId: Int): TaskModeResult {
        return try {
            @Suppress("UNCHECKED_CAST")
            val list = atmCall("getTasks", 200, false, false, -1) as? List<*> ?: return TaskModeResult.Error
            val t = list.firstOrNull { field(it, "taskId") == taskId } ?: return TaskModeResult.Gone
            val wc = field(field(t, "configuration"), "windowConfiguration") ?: return TaskModeResult.Error
            val mode = wcMethod(wc, "getWindowingMode").invoke(wc) as? Int ?: return TaskModeResult.Error
            TaskModeResult.Mode(mode)
        } catch (_: Throwable) {
            TaskModeResult.Error
        }
    }

    private fun taskDisplayId(taskId: Int): Int? = try {
        @Suppress("UNCHECKED_CAST")
        val list = atmCall("getTasks", 200, false, false, -1) as? List<*> ?: return null
        val t = list.firstOrNull { field(it, "taskId") == taskId } ?: return null
        field(t, "displayId") as? Int
    } catch (_: Throwable) {
        null
    }

    /** Current logical size of [displayId], for making the mode-1 cleanup transition genuinely fullscreen. */
    private fun displayBounds(displayId: Int): Rect? = try {
        val g = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)
        val info = g.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(g, displayId)
        val w = field(info, "logicalWidth") as? Int ?: 0
        val h = field(info, "logicalHeight") as? Int ?: 0
        if (w > 0 && h > 0) Rect(0, 0, w, h) else null
    } catch (_: Throwable) {
        null
    }

    private fun applyTaskMode(taskId: Int, mode: Int, bounds: Rect?, alwaysOnTop: Boolean?, clearFreeformScale: Boolean = false) {
        val token = taskToken(taskId)
        val wctClass = Class.forName("android.window.WindowContainerTransaction")
        val tokenClass = Class.forName("android.window.WindowContainerToken")
        val wct = wctClass.getConstructor().newInstance()
        wctClass.getMethod("setWindowingMode", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, mode)
        if (bounds != null) wctClass.getMethod("setBounds", tokenClass, Rect::class.java).invoke(wct, token, bounds)
        if (alwaysOnTop != null) {
            try {
                wctClass.getMethod("setAlwaysOnTop", tokenClass, Boolean::class.javaPrimitiveType).invoke(wct, token, alwaysOnTop)
            } catch (_: Throwable) {
            }
        }
        if (clearFreeformScale) {
            try {
                val changeClass = Class.forName("miui.app.MiuiFreeFormManager\$MiuiFreeFormInfoChange")
                val change = changeClass.getConstructor().newInstance()
                changeClass.getMethod("setMiuiFreeformScale", Float::class.javaPrimitiveType).invoke(change, 1.0f)
                wctClass.getMethod("setMiuiFreeformInfoChange", tokenClass, changeClass).invoke(wct, token, change)
            } catch (_: Throwable) {
            }
        }
        val org = Class.forName("android.window.WindowOrganizer")
        org.getMethod("applyTransaction", wctClass).invoke(org.getConstructor().newInstance(), wct)
    }

    private val sanitizeLock = java.util.concurrent.locks.ReentrantLock()

    /**
     * Attempt to clear stale MIUI freeform bookkeeping for [taskId] without removing the task.
     * WMShell's task-info listener skips mode 6 before running its cleanup branch, but its mode-1
     * branch still removes the tracked id; passing through fullscreen once (with the task display's
     * full bounds, which live testing showed reliably triggers the cleanup) then restoring mode 6 with
     * [bounds] gives it that transition. Serialized with tryLock so a second request returns "busy"
     * immediately instead of stacking fullscreen transitions. Bounded (~1s worst case) and best-effort.
     * Side effect: Android's LaunchParamsPersister may remember windowing mode 1 for that component's
     * future bare launches; Desk launches carry explicit mode 6 options and are unaffected.
     */
    private fun sanitize(taskId: Int, bounds: Rect): String {
        if (!sanitizeLock.tryLock()) return "busy"
        try {
            when (val start = taskMode(taskId)) {
                TaskModeResult.Gone -> return "gone"
                TaskModeResult.Error -> return "error"
                is TaskModeResult.Mode -> {}
            }
            val displayId = taskDisplayId(taskId)
            val fullBounds = displayId?.let(::displayBounds)
            try {
                applyTaskMode(taskId, 1, fullBounds, null)
            } catch (_: Throwable) {
                // Mode-1 transition failed: don't poll; Desk will refresh/adopt and restore normally.
                return "error"
            }
            // Poll tightly because Desk's own refresh/adopt may race the task back to mode 6 within a few
            // milliseconds; the mode-1 transaction was submitted first, so WMShell still observes mode 1.
            val fsDeadline = android.os.SystemClock.uptimeMillis() + 400
            while (android.os.SystemClock.uptimeMillis() < fsDeadline) {
                when (val r = taskMode(taskId)) {
                    is TaskModeResult.Mode -> if (r.mode == 1) break
                    TaskModeResult.Gone -> return "gone"
                    TaskModeResult.Error -> break
                }
                try { Thread.sleep(10) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
            }
            // Give SystemUI/WMShell's main thread a moment to process the mode-1 task info and drop the id,
            // even if Desk already raced the task back to mode 6 before our poll observed mode 1.
            try { Thread.sleep(140) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            // Always try to restore mode 6 + bounds after a successful mode-1 submission. Retry once
            // without the optional MIUI scale extra, then resizeTask, so we never intentionally leave
            // the task fullscreen on failure.
            var restored = false
            try {
                applyTaskMode(taskId, 6, bounds, true, clearFreeformScale = true)
                restored = true
            } catch (_: Throwable) {
                try {
                    applyTaskMode(taskId, 6, bounds, true, clearFreeformScale = false)
                    restored = true
                } catch (_: Throwable) {
                }
                try { atmCall("resizeTask", taskId, bounds, 0) } catch (_: Throwable) {}
            }
            if (!restored) return "error"
            val settleDeadline = android.os.SystemClock.uptimeMillis() + 450
            var settled = false
            while (android.os.SystemClock.uptimeMillis() < settleDeadline) {
                when (val r = taskMode(taskId)) {
                    is TaskModeResult.Mode -> if (r.mode == 6) {
                        settled = true
                        break
                    }
                    TaskModeResult.Gone -> return "gone"
                    TaskModeResult.Error -> break
                }
                try { Thread.sleep(10) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
            }
            if (!settled) return "timeout"
            try { atmCall("resizeTask", taskId, bounds, 0) } catch (_: Throwable) {}
            return "ok"
        } finally {
            sanitizeLock.unlock()
        }
    }

    /** Override one task's density DPI (-1 = match phone Display 0, 0 = inherit monitor DPI). */
    private fun taskDpi(taskId: Int, dpi: Int) {
        val targetDpi = if (dpi < 0) defaultDisplayDensity() else dpi
        val token = taskToken(taskId)
        val wctClass = Class.forName("android.window.WindowContainerTransaction")
        val tokenClass = Class.forName("android.window.WindowContainerToken")
        val wct = wctClass.getConstructor().newInstance()
        wctClass.getMethod("setDensityDpi", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, targetDpi)
        val org = Class.forName("android.window.WindowOrganizer")
        org.getMethod("applyTransaction", wctClass).invoke(org.getConstructor().newInstance(), wct)
    }

    private fun defaultDisplayDensity(): Int = try {
        val g = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)
        val info = g.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(g, android.view.Display.DEFAULT_DISPLAY)
        (field(info, "logicalDensityDpi") as? Int)?.takeIf { it > 0 } ?: 480
    } catch (_: Throwable) {
        480
    }

    /** Resolve the SurfaceFlinger display ID for screencap, supporting both physical and virtual displays. */
    private fun sfDisplayId(displayId: Int): String {
        val unique = displayUniqueId(displayId) ?: throw IllegalStateException("no display")
        return DisplayCaptureIds.resolve(
            uniqueId = unique,
            displayName = displayName(displayId),
            displayIdDump = { sh("dumpsys SurfaceFlinger --display-id") },
            displaysDump = { sh("dumpsys SurfaceFlinger --displays") },
        )
    }

    /** Saves a PNG of one display to the phone's Pictures/Screenshots folder and returns its path. */
    private fun shot(displayId: Int): String {
        val physical = sfDisplayId(displayId)
        val name = "Omadesk_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".png"
        val dir = "/sdcard/Pictures/Screenshots"
        val path = "$dir/$name"
        try { java.io.File(dir).mkdirs() } catch (_: Throwable) {}
        val r = runProcess(15_000L, 64 * 1024, "screencap", "-d", physical, "-p", path)
        if (r.timedOut || r.exit != 0 || java.io.File(path).length() <= 0) {
            throw IllegalStateException("screencap failed")
        }
        try {
            runProcess(10_000L, 16 * 1024, "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://$path")
        } catch (_: Throwable) {}
        return path
    }

    /**
     * Saves a PNG of one display to [path], which the app passes as a file in its own external files dir so it
     * can read the capture back (scoped storage hides the helper's Pictures file from it). The app crops and
     * publishes the result itself.
     */
    private fun capture(displayId: Int, path: String): String {
        val canonical = validateCapturePath(path)
        val physical = sfDisplayId(displayId)
        try { java.io.File(canonical).parentFile?.mkdirs() } catch (_: Throwable) {}
        val r = runProcess(15_000L, 64 * 1024, "screencap", "-d", physical, "-p", canonical)
        if (r.timedOut || r.exit != 0 || java.io.File(canonical).length() <= 0) {
            throw IllegalStateException("screencap failed")
        }
        return path
    }

    private fun validateCapturePath(path: String): String {
        if (path.isEmpty() || path.indexOf('\u0000') >= 0) throw IllegalArgumentException("bad path")
        val target = try {
            java.io.File(path).canonicalFile
        } catch (_: Throwable) {
            throw IllegalArgumentException("bad path")
        }
        val base = try {
            java.io.File(android.os.Environment.getExternalStorageDirectory(), "Android/data/dev.omadesk/files").canonicalFile
        } catch (_: Throwable) {
            throw IllegalStateException("no external storage")
        }
        if (target.path != base.path && !target.path.startsWith(base.path + java.io.File.separator)) {
            throw SecurityException("capture path outside app files")
        }
        return target.path
    }

    /**
     * Records one display with screenrecord: "record start <displayId> [seconds]", "record stop", or
     * "record" for the state. The helper keeps the process, so a recording outlives the app and can be
     * stopped later; stopping sends SIGINT, which makes screenrecord finish the MP4 instead of leaving
     * a truncated file. The process's time limit ends it on its own, and the state falls back to idle.
     */
    object Recorder {
        private const val DIR = "/sdcard/Movies/Omadesk"
        private const val DEFAULT_LIMIT = 180

        private class Session(
            val p: Process,
            val pid: Int,
            val file: String,
            val endsAt: Long,
        ) {
            @Volatile var running = true
            @Volatile var stopRequested = false
            var result: String? = null
            val done = java.util.concurrent.CountDownLatch(1)
        }

        private var session: Session? = null
        private var lastSaved: String? = null
        private var displayIdSupported: Boolean? = null

        fun command(args: List<String>): String = when (args.firstOrNull()) {
            "start" -> start(args.getOrNull(1)?.toIntOrNull() ?: throw IllegalArgumentException("no display"), args.getOrNull(2)?.toIntOrNull())
            "stop" -> stop()
            else -> status()
        }

        private fun secondsLeft(s: Session) = ((s.endsAt - android.os.SystemClock.uptimeMillis()) / 1000).coerceAtLeast(0)

        @Synchronized
        private fun status(): String {
            val s = session
            if (s != null && s.running) return "recording\t${s.file}\t${secondsLeft(s)}"
            val saved = lastSaved
            lastSaved = null
            return if (saved != null) "saved\t$saved" else "idle"
        }

        @Synchronized
        private fun start(displayId: Int, seconds: Int?): String {
            val cur = session
            if (cur != null && cur.running) return "recording\t${cur.file}\t${secondsLeft(cur)}"
            session = null
            lastSaved = null
            val limit = (seconds ?: DEFAULT_LIMIT).coerceIn(5, DEFAULT_LIMIT)
            val unique = displayUniqueId(displayId) ?: throw IllegalStateException("no display")
            if (DisplayCaptureIds.recordingUnsupportedOnVirtual(unique, android.os.Build.VERSION.SDK_INT)) {
                // API 35 screenrecord only accepts physical display ids; never fall back to recording the phone.
                throw HelperError(DisplayCaptureIds.RECORD_VIRTUAL_UNSUPPORTED_A15)
            }
            val physical = sfDisplayId(displayId)
            try { java.io.File(DIR).mkdirs() } catch (_: Throwable) {}
            val file = "$DIR/Omadesk_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".mp4"
            // Without --display-id screenrecord falls back to the phone's screen: record anyway, and say which.
            val onMonitor = supportsDisplayId()
            // sh prints its pid and execs screenrecord, so that pid is the recorder's own (no pidof guessing).
            // All arguments after "_" are passed positionally; nothing is interpolated into the shell script.
            val argv = ArrayList<String>()
            argv += "sh"
            argv += "-c"
            argv += "echo \$\$; exec \"\$@\""
            argv += "_"
            argv += "screenrecord"
            if (onMonitor) {
                argv += "--display-id"
                argv += physical
            }
            argv += "--time-limit"
            argv += limit.toString()
            argv += file
            val child = ProcessBuilder(argv).redirectErrorStream(true).start()
            val reader = child.inputStream.bufferedReader()
            val childPid = try { reader.readLine()?.trim()?.toIntOrNull() ?: -1 } catch (_: Throwable) { -1 }
            val s = Session(child, childPid, file, android.os.SystemClock.uptimeMillis() + limit * 1000L)
            session = s
            thread(isDaemon = true, name = "screenrecord-drain") {
                try {
                    reader.use { r ->
                        val buf = CharArray(4096)
                        while (r.read(buf) >= 0) {}
                    }
                } catch (_: Throwable) {}
            }
            thread(isDaemon = true, name = "screenrecord-finish") { runSession(s) }
            return "started\t$file\t$limit\t${if (onMonitor) "monitor" else "phone"}"
        }

        /**
         * Owns every waitFor()/signal for one recording, so a PID is never signalled after it can have been
         * reaped and reused. stop() only sets stopRequested and waits on the session latch.
         */
        private fun runSession(s: Session) {
            var stopped = false
            try {
                while (true) {
                    val exited = try {
                        s.p.waitFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                    } catch (_: Throwable) {
                        true
                    }
                    if (exited) break
                    val requested = synchronized(this) { s.stopRequested }
                    if (requested) {
                        stopped = true
                        val signaled = if (s.pid > 0) {
                            try {
                                android.system.Os.kill(s.pid, android.system.OsConstants.SIGINT)
                                true
                            } catch (_: Throwable) { false }
                        } else false
                        if (!signaled) {
                            try { s.p.destroy() } catch (_: Throwable) {}
                        }
                        try {
                            if (!s.p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                                try { s.p.destroy() } catch (_: Throwable) {}
                                if (!s.p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                                    try { s.p.destroyForcibly() } catch (_: Throwable) {}
                                    try { s.p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Throwable) {}
                                }
                            }
                        } catch (_: Throwable) {
                            try { s.p.destroyForcibly() } catch (_: Throwable) {}
                        }
                        break
                    }
                }
            } catch (_: Throwable) {
                try { s.p.destroyForcibly() } catch (_: Throwable) {}
            } finally {
                s.running = false
                val savedOk = try { scan(s.file) } catch (_: Throwable) { false }
                synchronized(this) {
                    val wasCurrent = session === s
                    if (wasCurrent) session = null
                    if (stopped || s.stopRequested) {
                        s.result = if (savedOk) "saved\t${s.file}" else "failed\t${s.file}"
                    } else if (wasCurrent && savedOk) {
                        lastSaved = s.file
                    }
                    s.done.countDown()
                }
            }
        }

        /**
         * Stops the current recording and waits for the file to be finalized. Runs on the request's own
         * thread: the caller must not be the UI thread (the app sends it on a second executor).
         */
        private fun stop(): String {
            val s: Session = synchronized(this) {
                val cur = session ?: return "idle"
                cur.stopRequested = true
                cur
            }
            try {
                if (!s.done.await(15, java.util.concurrent.TimeUnit.SECONDS)) {
                    try { s.p.destroyForcibly() } catch (_: Throwable) {}
                    if (!s.done.await(3, java.util.concurrent.TimeUnit.SECONDS)) {
                        synchronized(this) { if (session === s) session = null }
                        return if (try { scan(s.file) } catch (_: Throwable) { false }) "saved\t${s.file}" else "failed\t${s.file}"
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val result: String? = synchronized(this) {
                if (session === s) session = null
                val r = s.result
                s.result = null
                r
            }
            if (result != null) return result
            return if (try { scan(s.file) } catch (_: Throwable) { false }) "saved\t${s.file}" else "failed\t${s.file}"
        }

        /** Publishes [file] to MediaStore with the same broadcast shot() uses; false if there is no usable file. */
        private fun scan(file: String): Boolean {
            if (java.io.File(file).length() <= 0) return false
            try {
                runProcess(10_000L, 16 * 1024, "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://$file")
            } catch (_: Throwable) {}
            return true
        }

        private fun supportsDisplayId(): Boolean {
            displayIdSupported?.let { return it }
            val yes = sh("screenrecord --help 2>&1").contains("--display-id")
            displayIdSupported = yes
            return yes
        }
    }

    /** Minimize = send the task behind the display's home screen; restore = bring it back to the top. */
    private fun hide(taskId: Int, hidden: Boolean) {
        val token = taskToken(taskId)
        val wctClass = Class.forName("android.window.WindowContainerTransaction")
        val tokenClass = Class.forName("android.window.WindowContainerToken")
        val wct = wctClass.getConstructor().newInstance()
        wctClass.getMethod("reorder", tokenClass, Boolean::class.javaPrimitiveType).invoke(wct, token, !hidden)
        val org = Class.forName("android.window.WindowOrganizer")
        org.getMethod("applyTransaction", wctClass).invoke(org.getConstructor().newInstance(), wct)
    }

    private val noFieldMarker: java.lang.reflect.Field = ShellServer::class.java.getDeclaredField("SOCKET")
    private val fieldCache = java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Field>()

    private fun field(o: Any?, name: String): Any? {
        if (o == null) return null
        val cls = o.javaClass
        val key = "${cls.name}#$name"
        var cached = fieldCache[key]
        if (cached == null) {
            var c: Class<*>? = cls
            var found: java.lang.reflect.Field? = null
            while (c != null) {
                try {
                    val f = c.getDeclaredField(name)
                    f.isAccessible = true
                    found = f
                    break
                } catch (_: NoSuchFieldException) {
                    c = c.superclass
                }
            }
            cached = found ?: noFieldMarker
            fieldCache.putIfAbsent(key, cached)
        }
        return if (cached === noFieldMarker) null else cached.get(o)
    }

    private val freeformInfo by lazy {
        try {
            Class.forName("miui.app.MiuiFreeFormManager").getMethod("getFreeFormStackInfoByStackId", Int::class.javaPrimitiveType)
        } catch (t: Throwable) { null }
    }

    private val wcMethodCache = java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method>()

    private fun wcMethod(wc: Any, name: String): java.lang.reflect.Method =
        wcMethodCache.getOrPut("${wc.javaClass.name}#$name") { wc.javaClass.getMethod(name) }

    private fun tasks(displayId: Int): String {
        val raw = atmCall("getTasks", 200, false, false, displayId) as List<*>
        // getTasks is in most-recently-used order; what is drawn on top is the stacking order.
        val z = if (displayId >= 0) stacking(displayId) else emptyList()
        val list = if (z.isEmpty()) raw else raw.sortedBy { t -> z.indexOf(field(t, "taskId") as Int).let { i -> if (i < 0) Int.MAX_VALUE else i } }
        val arr = JSONArray()
        for (t in list) {
            val o = JSONObject()
            val id = field(t, "taskId") as Int
            o.put("id", id)
            o.put("display", field(t, "displayId") ?: 0)
            // Task identity stays the base/real activity package as before; the top activity is reported
            // separately (strictly, without fallback) so migration safety checks don't misclassify deep pages.
            val base = field(t, "baseActivity") ?: field(t, "realActivity") ?: field(t, "topActivity")
            val cn = base as? android.content.ComponentName
            o.put("pkg", cn?.packageName ?: "")
            o.put("cls", cn?.className ?: "")
            val top = field(t, "topActivity") as? android.content.ComponentName
            o.put("topCls", top?.className ?: "")
            o.put("visible", field(t, "isVisible") ?: false)
            o.put("focused", field(t, "isFocused") ?: false)
            val wc = field(field(t, "configuration"), "windowConfiguration")
            val b = wc?.let { wcMethod(it, "getBounds").invoke(it) } as? Rect
            o.put("mode", wc?.let { wcMethod(it, "getWindowingMode").invoke(it) } ?: 0)
            o.put("resizeable", field(t, "isResizeable") ?: true)
            // The app's own minimum: TaskInfo computes it; the top activity's WindowLayout is the public fallback.
            val wl = field(field(t, "topActivityInfo"), "windowLayout")
            o.put("minW", (field(t, "minWidth") ?: field(wl, "minWidth")) as? Int ?: 0)
            o.put("minH", (field(t, "minHeight") ?: field(wl, "minHeight")) as? Int ?: 0)
            if (b != null) o.put("bounds", JSONArray(listOf(b.left, b.top, b.right, b.bottom)))
            try {
                val info = freeformInfo?.invoke(null, id)
                if (info != null) {
                    o.put("scale", (field(info, "freeFormScale") as? Float)?.toDouble() ?: 1.0)
                    o.put("ffmode", field(info, "windowState") ?: -1)
                }
            } catch (_: Throwable) {
            }
            arr.put(o)
        }
        return arr.toString()
    }

    // ---- input: keep mice and touchpads on the external display ----

    private val im: Any by lazy {
        val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "input") as IBinder
        Class.forName("android.hardware.input.IInputManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, b)!!
    }

    private fun displayUniqueId(displayId: Int): String? {
        val g = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)
        val info = g.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(g, displayId)
        return field(info, "uniqueId") as? String
    }

    private fun displayName(displayId: Int): String? {
        val g = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)
        val info = g.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(g, displayId)
        return field(info, "name") as? String
    }

    /**
     * Every display the system knows, as JSON: id, name, size, density, state, type, flags, unique id and
     * whether it shows its own content instead of mirroring the phone. Nothing is cached: the app asks again
     * before it acts, so a display unplugged in between is simply gone from the list.
     */
    private fun displays(): String {
        val g = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)
        // getDisplayIds() has no arguments on most builds; some add a boolean. Call whatever is there.
        val idsMethod = g.javaClass.methods.first { it.name == "getDisplayIds" && it.parameterTypes.all { p -> p == Boolean::class.javaPrimitiveType } }
        val ids = idsMethod.invoke(g, *Array(idsMethod.parameterCount) { false }) as IntArray
        // Hidden constant, so read it from the runtime class when it is there.
        val ownContentFlag = try {
            android.view.Display::class.java.getField("FLAG_OWN_CONTENT_ONLY").getInt(null)
        } catch (_: Throwable) {
            1 shl 8
        }
        val arr = JSONArray()
        for (id in ids.sorted()) {
            val info = try {
                g.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(g, id)
            } catch (_: Throwable) {
                null
            } ?: continue
            val flags = field(info, "flags") as? Int ?: 0
            val o = JSONObject()
            o.put("id", id)
            o.put("name", field(info, "name") as? String ?: "")
            o.put("width", field(info, "logicalWidth") as? Int ?: 0)
            o.put("height", field(info, "logicalHeight") as? Int ?: 0)
            o.put("density", field(info, "logicalDensityDpi") as? Int ?: 0)
            o.put("state", field(info, "state") as? Int ?: 0)
            o.put("type", field(info, "type") as? Int ?: 0)
            o.put("flags", flags)
            o.put("ownContent", flags and ownContentFlag != 0)
            o.put("uniqueId", field(info, "uniqueId") as? String ?: "")
            arr.put(o)
        }
        return arr.toString()
    }

    /** displayId < 0 removes all associations made by this server. Returns the number of pointer devices bound. */
    private fun mouse(displayId: Int): String {
        val remove = im.javaClass.getMethod("removeUniqueIdAssociationByDescriptor", String::class.java)
        synchronized(associated) {
            if (displayId < 0) {
                for (d in associated) try { remove.invoke(im, d) } catch (_: Throwable) {}
                val n = associated.size
                associated.clear()
                return n.toString()
            }
            val unique = displayUniqueId(displayId) ?: throw IllegalStateException("no display $displayId")
            val add = im.javaClass.getMethod("addUniqueIdAssociationByDescriptor", String::class.java, String::class.java)
            val ids = im.javaClass.getMethod("getInputDeviceIds").invoke(im) as IntArray
            var n = 0
            for (id in ids) {
                val dev = im.javaClass.getMethod("getInputDevice", Int::class.javaPrimitiveType).invoke(im, id) as? InputDevice ?: continue
                if (!dev.isExternal) continue
                val pointer = dev.supportsSource(InputDevice.SOURCE_MOUSE) || dev.supportsSource(InputDevice.SOURCE_TOUCHPAD)
                if (!pointer) continue
                try {
                    add.invoke(im, dev.descriptor, unique)
                    associated.add(dev.descriptor)
                    n++
                } catch (_: Throwable) {
                }
            }
            return n.toString()
        }
    }

    // ---- phone panel power (the monitor keeps running) ----

    private val panelDisplayControl: Class<*> by lazy {
        val factory = Class.forName("com.android.internal.os.ClassLoaderFactory")
        val cl = factory.getDeclaredMethod(
            "createClassLoader", String::class.java, String::class.java, String::class.java,
            ClassLoader::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java
        ).invoke(null, "/system/framework/services.jar", null, null, ClassLoader.getSystemClassLoader(), 0, true, null) as ClassLoader
        val dc = cl.loadClass("com.android.server.display.DisplayControl")
        val load = Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java)
        load.isAccessible = true
        try { load.invoke(Runtime.getRuntime(), dc, "android_servers") } catch (_: Throwable) {}
        dc
    }
    private val panelTokenMethod by lazy {
        panelDisplayControl.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
    }

    private val miuiPowerSupported by lazy {
        try {
            val sp = Class.forName("android.os.SystemProperties")
            val get = sp.getMethod("get", String::class.java, String::class.java)
            val os = get.invoke(null, "ro.mi.os.version.name", "") as String
            val ui = get.invoke(null, "ro.miui.ui.version.name", "") as String
            os.isNotEmpty() || ui.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun panel(mode: Int) {
        // SurfaceControl power mode bypasses DisplayManager; only HyperOS keeps the two in sync.
        // On stock Android 15 this left display 0 blank until a power-button/reboot cycle.
        if (!miuiPowerSupported) throw IllegalStateException("phone screen power is only supported on HyperOS")
        val unique = displayUniqueId(0) ?: throw IllegalStateException("no default display")
        val local = unique.substringAfter("local:", missingDelimiterValue = "")
        val physicalId = local.toLongOrNull() ?: throw IllegalStateException("bad default display id")
        val token = panelTokenMethod.invoke(null, physicalId) as IBinder
        Class.forName("android.view.SurfaceControl")
            .getMethod("setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType).invoke(null, token, mode)
    }

    /**
     * HyperOS sometimes gives the phone the external display's navigation bar (no recents button).
     * Flipping the gesture-navigation setting and restoring it makes SystemUI rebuild the bar.
     */
    private fun fixNav(): String {
        val out = sh("dumpsys window windows | grep -A3 -E 'Window\\{.* NavigationBar' | grep -E 'Window #|mDisplayId'")
        var name = ""
        var broken = false
        for (line in out.lines()) {
            Regex("NavigationBar(\\d+)").find(line)?.let { name = it.groupValues[1] }
            Regex("mDisplayId=(\\d+)").find(line)?.let { if (it.groupValues[1] == "0" && name != "0") broken = true }
        }
        if (!broken) return "ok"
        val cur = sh("settings get global force_fsg_nav_bar").trim().let { if (it == "1") "1" else "0" }
        sh("settings put global force_fsg_nav_bar ${if (cur == "1") "0" else "1"}")
        Thread.sleep(1500)
        sh("settings put global force_fsg_nav_bar $cur")
        return "fixed"
    }

    // ---- desktop display (Android 17 / HyperOS 4) ----

    /**
     * On Android 17 a connected monitor is kept in mirroring mode, and a mirroring display may not show app windows.
     * A virtual display that holds its own content may, so the desktop runs on one of those instead, created here
     * with the shell's rights and drawn into a surface the app shows full-screen on the monitor.
     */
    object DesktopDisplay {
        // PUBLIC | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | SHOULD_SHOW_SYSTEM_DECORATIONS | TRUSTED
        private const val FLAGS = 1 or 8 or 64 or 512 or 1024
        private var callback: Any? = null
        var id = -1
            private set

        private val dms: Any by lazy {
            val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "display") as IBinder
            Class.forName("android.hardware.display.IDisplayManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, b)!!
        }

        private fun call(name: String, vararg args: Any?): Any? =
            dms.javaClass.methods.first { it.name == name && it.parameterTypes.size == args.size }.invoke(dms, *args)

        @Synchronized
        fun create(surface: android.view.Surface, width: Int, height: Int, dpi: Int): Int {
            release()
            val b = android.hardware.display.VirtualDisplayConfig.Builder("Omadesk", width, height, dpi)
                .setFlags(FLAGS)
                .setSurface(surface)
            // No requested refresh rate: HyperOS's compositor gates virtual displays that ask for one and can stop
            // drawing them altogether. Without it the display simply follows the phone's own rate.
            // Optional extras, not present on every build: let every app resize freely, and allow a home screen.
            for ((name, value) in listOf("setIgnoreActivitySizeRestrictions" to true, "setHomeSupported" to true)) {
                try { b.javaClass.getMethod(name, Boolean::class.javaPrimitiveType).invoke(b, value) } catch (_: Throwable) {}
            }
            // The callback is also the display's token: the display goes away if this process dies.
            val cb = Class.forName("android.hardware.display.IVirtualDisplayCallback\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, android.os.Binder())
            val newId = call("createVirtualDisplay", b.build(), cb, null, "com.android.shell") as Int
            if (newId < 0) throw IllegalStateException("createVirtualDisplay returned $newId")
            callback = cb
            id = newId
            return newId
        }

        @Synchronized
        fun release(expectedId: Int = -1) {
            if (expectedId > 0 && expectedId != id) return
            val cb = callback ?: return
            callback = null
            id = -1
            try { call("releaseVirtualDisplay", cb) } catch (_: Throwable) {}
        }

        @Synchronized
        fun resize(width: Int, height: Int, dpi: Int) {
            call("resizeVirtualDisplay", callback ?: throw IllegalStateException("no desktop display"), width, height, dpi)
        }
    }

    // ---- phone as touchpad: a virtual mouse the system treats like a real one ----

    /**
     * Injected motion events do not move the on-screen pointer, so we register a genuine input device through
     * the platform's `uinput` tool (the shell user may do this) and feed it relative motion.
     */
    object Pointer {
        const val MOVE = 0; const val SCROLL = 1; const val BUTTON = 2
        private val lifecycleLock = Any()
        private val ioLock = Any()
        private var proc: Process? = null
        private var out: java.io.BufferedOutputStream? = null
        private val prefix = """{"id":1,"command":"inject","events":[""".toByteArray(Charsets.US_ASCII)
        private val suffix = """]}""".plus("\n").toByteArray(Charsets.US_ASCII)
        private val buf = ByteArray(128)

        fun start(displayId: Int): String {
            synchronized(lifecycleLock) {
                var alive = false
                var oldP: Process? = null
                var oldO: java.io.BufferedOutputStream? = null
                synchronized(ioLock) {
                    alive = proc?.isAlive == true && out != null
                    if (!alive) {
                        oldP = proc
                        oldO = out
                        proc = null
                        out = null
                    }
                }
                if (!alive) {
                    try { oldO?.close() } catch (_: Throwable) {}
                    try { oldP?.destroy() } catch (_: Throwable) {}
                    val p = ProcessBuilder("uinput", "-").redirectErrorStream(true).start()
                    val newOut = java.io.BufferedOutputStream(p.outputStream, 512)
                    try {
                        thread(isDaemon = true, name = "uinput-drain") {
                            try { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } catch (_: Throwable) {}
                        }
                        // EV_KEY + EV_REL; left/right/middle buttons; X, Y, horizontal wheel, wheel.
                        val register = """{"id":1,"command":"register","name":"Omadesk Touchpad","vid":6353,"pid":20107,"bus":"usb","configuration":[{"type":100,"data":[1,2]},{"type":101,"data":[272,273,274]},{"type":102,"data":[0,1,6,8]}]}"""
                        newOut.write(register.toByteArray(Charsets.US_ASCII))
                        newOut.write('\n'.code)
                        newOut.flush()
                        Thread.sleep(900)
                        if (!p.isAlive) throw IllegalStateException("uinput exited during start")
                        synchronized(ioLock) {
                            proc = p
                            out = newOut
                        }
                    } catch (t: Throwable) {
                        if (t is InterruptedException) Thread.currentThread().interrupt()
                        try { newOut.close() } catch (_: Throwable) {}
                        try { p.destroy() } catch (_: Throwable) {}
                        throw t
                    }
                }
                return mouse(displayId)
            }
        }

        fun stop() {
            synchronized(lifecycleLock) {
                var p: Process? = null
                var o: java.io.BufferedOutputStream? = null
                synchronized(ioLock) {
                    p = proc
                    o = out
                    proc = null
                    out = null
                }
                try { o?.close() } catch (_: Throwable) {}
                try { p?.destroy() } catch (_: Throwable) {}
            }
        }

        private fun putAsciiInt(arr: ByteArray, pos: Int, value: Int): Int {
            var p = pos
            var v = value
            if (v == 0) {
                arr[p++] = '0'.code.toByte()
                return p
            }
            if (v < 0) {
                arr[p++] = '-'.code.toByte()
                if (v == Int.MIN_VALUE) {
                    val minBytes = "2147483648".toByteArray(Charsets.US_ASCII)
                    minBytes.copyInto(arr, p)
                    return p + minBytes.size
                }
                v = -v
            }
            var start = p
            while (v > 0) {
                arr[p++] = ('0'.code + (v % 10)).toByte()
                v /= 10
            }
            var l = start
            var r = p - 1
            while (l < r) {
                val tmp = arr[l]
                arr[l] = arr[r]
                arr[r] = tmp
                l++
                r--
            }
            return p
        }

        private fun putTriplet(arr: ByteArray, pos: Int, type: Int, code: Int, value: Int, comma: Boolean): Int {
            var p = pos
            if (comma) arr[p++] = ','.code.toByte()
            p = putAsciiInt(arr, p, type)
            arr[p++] = ','.code.toByte()
            p = putAsciiInt(arr, p, code)
            arr[p++] = ','.code.toByte()
            p = putAsciiInt(arr, p, value)
            return p
        }

        fun event(kind: Int, a: Int, b: Int) {
            if (kind == MOVE && a == 0 && b == 0) return
            if (kind == SCROLL && a == 0 && b == 0) return
            var failedOut: java.io.BufferedOutputStream? = null
            synchronized(ioLock) {
                val o = out ?: return
                var p = 0
                prefix.copyInto(buf, 0)
                p += prefix.size
                when (kind) {
                    MOVE -> {
                        var has = false
                        if (a != 0) {
                            p = putTriplet(buf, p, 2, 0, a, false)
                            has = true
                        }
                        if (b != 0) {
                            p = putTriplet(buf, p, 2, 1, b, has)
                            has = true
                        }
                        p = putTriplet(buf, p, 0, 0, 0, has)
                    }
                    SCROLL -> {
                        var has = false
                        if (a != 0) {
                            p = putTriplet(buf, p, 2, 8, a, false)
                            has = true
                        }
                        if (b != 0) {
                            p = putTriplet(buf, p, 2, 6, b, has)
                            has = true
                        }
                        p = putTriplet(buf, p, 0, 0, 0, has)
                    }
                    BUTTON -> {
                        p = putTriplet(buf, p, 1, a, b, false)
                        p = putTriplet(buf, p, 0, 0, 0, true)
                    }
                    else -> return
                }
                suffix.copyInto(buf, p)
                p += suffix.size
                try {
                    o.write(buf, 0, p)
                    o.flush()
                } catch (_: Throwable) {
                    failedOut = o
                }
            }
            failedOut?.let { stopIfSame(it) }
        }

        private fun stopIfSame(o: java.io.BufferedOutputStream) {
            synchronized(lifecycleLock) {
                var p: Process? = null
                val same = synchronized(ioLock) {
                    if (out !== o) {
                        false
                    } else {
                        p = proc
                        proc = null
                        out = null
                        true
                    }
                }
                if (!same) return
                try { o.close() } catch (_: Throwable) {}
                try { p?.destroy() } catch (_: Throwable) {}
            }
        }
    }

    // ---- virtual USB gamepads via stock uinput JSON tool + FF_RUMBLE (Xbox 360 identity, zero JNI) ----

    /**
     * One slot's uinput gamepad process. Slot 0 is the legacy local pad (exact [GamepadHid] identity);
     * remote slots 1..7 get distinct uinput ids/names via [GamepadHub]. Each slot owns its process,
     * stdout FF reader, device descriptor/display association, last injected state and rumble gate.
     */
    private class GamepadSlot(val slot: Int) {
        private val padName = GamepadHub.nameForSlot(slot)
        private val lifecycleLock = Any()
        private val ioLock = Any()
        private var proc: Process? = null
        private var out: java.io.BufferedOutputStream? = null
        @Volatile private var readerRunning = false
        private var createdId = -1
        private var createdDescriptor: String? = null
        @Volatile private var associatedUnique: String? = null
        private var associatedDescriptor: String? = null
        private val rumbleLock = Any()
        private var lastRumbleOn: Boolean? = null

        private var lastButtons = 0
        private var lastHat = 0
        private var lastLx = GamepadHid.STICK_CENTER
        private var lastLy = GamepadHid.STICK_CENTER
        private var lastRx = GamepadHid.STICK_CENTER
        private var lastRy = GamepadHid.STICK_CENTER
        private var lastLt = 0
        private var lastRt = 0

        fun isRunning(): Boolean = synchronized(lifecycleLock) { proc?.isAlive == true && out != null }

        private fun publishRumble(on: Boolean, force: Boolean = false) {
            val changed = synchronized(rumbleLock) {
                if (!force && lastRumbleOn == on) false else {
                    lastRumbleOn = on
                    true
                }
            }
            if (changed) {
                val mag = if (on) RUMBLE_LEVEL else 0
                if (slot == GamepadHub.LOCAL_SLOT) ShellServer.sendGamepadRumble(mag, mag)
                else ShellServer.sendSlotGamepadRumble(slot, mag, mag)
            }
        }

        private fun publishRumbleIfCurrent(owner: Process, on: Boolean) {
            val current = synchronized(lifecycleLock) { proc === owner }
            if (current) publishRumble(on)
        }

        private fun onVibrating(on: Boolean) = publishRumble(on)

        private fun currentInputIds(): Set<Int>? = try {
            (im.javaClass.getMethod("getInputDeviceIds").invoke(im) as IntArray).toSet()
        } catch (_: Throwable) { null }

        private fun findNewDevice(before: Set<Int>?): InputDevice? {
            val actualBefore = before ?: return null
            return try {
                val ids = im.javaClass.getMethod("getInputDeviceIds").invoke(im) as? IntArray ?: return null
                val getDev = im.javaClass.getMethod("getInputDevice", Int::class.javaPrimitiveType)
                for (id in ids) {
                    if (id in actualBefore) continue
                    val dev = getDev.invoke(im, id) as? InputDevice ?: continue
                    if (dev.name == padName && dev.vendorId == GamepadHid.VID && dev.productId == GamepadHid.PID) {
                        return dev
                    }
                }
                null
            } catch (_: Throwable) { null }
        }

        private fun writeLineLocked(line: String): Boolean {
            val o = out ?: return false
            return try {
                o.write(line.toByteArray(Charsets.US_ASCII))
                o.write('\n'.code)
                o.flush()
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun start(displayId: Int): String {
            synchronized(lifecycleLock) {
                if (proc?.isAlive == true && out != null) {
                    associateDisplay(displayId)
                    return status()
                }
                stopInternalLocked()
                clearAssociation()
                val idsBefore = currentInputIds()
                val p = ProcessBuilder("uinput", "-").redirectErrorStream(false).start()
                val newOut = java.io.BufferedOutputStream(p.outputStream, 512)
                proc = p
                out = newOut
                readerRunning = true
                thread(isDaemon = true, name = "uinput-gamepad-$slot-out") {
                    try {
                        val reader = p.inputStream.bufferedReader(Charsets.UTF_8)
                        val sb = StringBuilder()
                        val buf = CharArray(1024)
                        var depth = 0
                        var inStr = false
                        var esc = false
                        while (readerRunning) {
                            val n = reader.read(buf)
                            if (n < 0) break
                            for (i in 0 until n) {
                                val ch = buf[i]
                                if (depth == 0) {
                                    if (ch == '{') {
                                        sb.setLength(0)
                                        sb.append(ch)
                                        depth = 1
                                        inStr = false
                                        esc = false
                                    }
                                } else {
                                    sb.append(ch)
                                    if (inStr) {
                                        if (esc) esc = false
                                        else if (ch == '\\') esc = true
                                        else if (ch == '"') inStr = false
                                    } else {
                                        when (ch) {
                                            '"' -> inStr = true
                                            '{' -> depth++
                                            '}' -> {
                                                depth--
                                                if (depth == 0) {
                                                    GamepadHid.parseUinputVibrating(sb.toString())?.let(::onVibrating)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        // Ignore a stale reader from a stopped/restarted process so it cannot clear new rumble.
                        publishRumbleIfCurrent(p, false)
                    }
                }
                thread(isDaemon = true, name = "uinput-gamepad-$slot-err") {
                    try { p.errorStream.copyTo(java.io.OutputStream.nullOutputStream()) } catch (_: Throwable) {}
                }
                try {
                    if (!writeLineLocked(GamepadHub.buildUinputRegisterJson(slot))) {
                        throw IllegalStateException("uinput register write failed")
                    }
                    var dev: InputDevice? = null
                    val deadline = System.nanoTime() + 2_000_000_000L
                    while (System.nanoTime() < deadline && p.isAlive) {
                        dev = findNewDevice(idsBefore)
                        if (dev != null) break
                        try { Thread.sleep(40) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw IllegalStateException("gamepad start interrupted")
                        }
                    }
                    if (!p.isAlive) throw IllegalStateException("uinput exited during start")
                    val found = dev ?: throw IllegalStateException("uinput gamepad device did not appear")
                    synchronized(ioLock) {
                        createdId = found.id
                        createdDescriptor = found.descriptor
                        lastButtons = 0
                        lastHat = 0
                        lastLx = GamepadHid.STICK_CENTER
                        lastLy = GamepadHid.STICK_CENTER
                        lastRx = GamepadHid.STICK_CENTER
                        lastRy = GamepadHid.STICK_CENTER
                        lastLt = 0
                        lastRt = 0
                    }
                    synchronized(rumbleLock) { lastRumbleOn = null }
                    publishRumble(false)
                    associateDisplay(displayId)
                    return status()
                } catch (t: Throwable) {
                    if (t is InterruptedException) Thread.currentThread().interrupt()
                    stopInternalLocked()
                    throw t
                }
            }
        }

        fun status(): String {
            val alive = proc?.isAlive == true && out != null
            return if (!alive) "stopped" else "ok:${associatedUnique ?: "default"}"
        }

        fun report(buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int) {
            val clean = GamepadHub.sanitize(buttons, hat, lx, ly, rx, ry, lt, rt)
            val cleanButtons = clean.buttons
            val cleanHat = clean.hat
            val clx = clean.lx
            val cly = clean.ly
            val crx = clean.rx
            val cry = clean.ry
            val clt = clean.lt
            val crt = clean.rt
            var failed = false
            synchronized(ioLock) {
                val events = ArrayList<Int>(33)
                val changedButtons = cleanButtons xor lastButtons
                if (changedButtons != 0) {
                    for (bit in 0..10) {
                        val mask = 1 shl bit
                        if ((changedButtons and mask) != 0) {
                            events += GamepadHid.EV_KEY
                            events += GamepadHid.BUTTON_LINUX_CODES[bit]
                            events += if ((cleanButtons and mask) != 0) 1 else 0
                        }
                    }
                }
                if (cleanHat != lastHat) {
                    val (hx, hy) = GamepadHid.hatAxes(cleanHat)
                    events += GamepadHid.EV_ABS; events += GamepadHid.ABS_HAT0X; events += hx
                    events += GamepadHid.EV_ABS; events += GamepadHid.ABS_HAT0Y; events += hy
                }
                if (clx != lastLx) { events += GamepadHid.EV_ABS; events += GamepadHid.ABS_X; events += clx }
                if (cly != lastLy) { events += GamepadHid.EV_ABS; events += GamepadHid.ABS_Y; events += cly }
                if (crx != lastRx) { events += GamepadHid.EV_ABS; events += GamepadHid.ABS_RX; events += crx }
                if (cry != lastRy) { events += GamepadHid.EV_ABS; events += GamepadHid.ABS_RY; events += cry }
                if (clt != lastLt) { events += GamepadHid.EV_ABS; events += GamepadHid.ABS_Z; events += clt }
                if (crt != lastRt) { events += GamepadHid.EV_ABS; events += GamepadHid.ABS_RZ; events += crt }
                if (events.isNotEmpty()) {
                    events += GamepadHid.EV_SYN; events += 0; events += 0
                    val line = GamepadHub.buildInjectJson(slot, events)
                    if (!writeLineLocked(line)) {
                        failed = true
                    } else {
                        lastButtons = cleanButtons
                        lastHat = cleanHat
                        lastLx = clx; lastLy = cly; lastRx = crx; lastRy = cry
                        lastLt = clt; lastRt = crt
                    }
                }
            }
            if (failed) stop()
        }

        fun stop() {
            synchronized(lifecycleLock) {
                stopInternalLocked()
            }
        }

        /** Clears only the display association while a pad is running; no-op when stopped. */
        fun disassociate() {
            synchronized(lifecycleLock) {
                if (proc?.isAlive == true) clearAssociation()
            }
        }

        private fun stopInternalLocked() {
            val p = proc
            val o = out
            proc = null
            out = null
            readerRunning = false
            synchronized(ioLock) {
                synchronized(rumbleLock) { lastRumbleOn = null }
            }
            try { o?.close() } catch (_: Throwable) {}
            try { p?.destroy() } catch (_: Throwable) {}
            createdId = -1
            createdDescriptor = null
            clearAssociation()
            publishRumble(false, force = true)
        }

        private fun clearAssociation() {
            associatedDescriptor?.let { desc ->
                try {
                    im.javaClass.getMethod("removeUniqueIdAssociationByDescriptor", String::class.java).invoke(im, desc)
                } catch (_: Throwable) {}
                associatedDescriptor = null
            }
            associatedUnique = null
        }

        private fun associateDisplay(displayId: Int) {
            if (displayId <= 0) {
                clearAssociation()
                return
            }
            val unique = try { displayUniqueId(displayId) } catch (_: Throwable) { null }
            if (unique.isNullOrEmpty()) {
                clearAssociation()
                return
            }
            if (unique == associatedUnique) return
            clearAssociation()
            val desc = synchronized(ioLock) { createdDescriptor } ?: return
            try {
                im.javaClass.getMethod("addUniqueIdAssociationByDescriptor", String::class.java, String::class.java)
                    .invoke(im, desc, unique)
                associatedDescriptor = desc
                associatedUnique = unique
            } catch (_: Throwable) {}
        }

        private companion object {
            const val RUMBLE_LEVEL = 80
        }
    }

    private val remoteSlotsLock = Any()
    private val remoteSlots = HashMap<Int, GamepadSlot>()

    private fun startGamepadSlot(slot: Int, displayId: Int): String {
        require(GamepadHub.isValidSlot(slot)) { "bad gamepad slot $slot" }
        if (slot == GamepadHub.LOCAL_SLOT) return Gamepad.start(displayId)
        val pad = synchronized(remoteSlotsLock) {
            remoteSlots.getOrPut(slot) { GamepadSlot(slot) }
        }
        return pad.start(displayId)
    }

    private fun stopGamepadSlot(slot: Int) {
        if (slot == GamepadHub.LOCAL_SLOT) {
            Gamepad.stop()
            return
        }
        if (!GamepadHub.isRemoteSlot(slot)) return
        val pad = synchronized(remoteSlotsLock) { remoteSlots[slot] } ?: return
        pad.stop()
    }

    /** Stops remote slots 1..7 only; the local phone pad (slot 0) is untouched. */
    private fun stopAllRemoteGamepads() {
        val pads = synchronized(remoteSlotsLock) { remoteSlots.values.toList() }
        for (pad in pads) {
            try { pad.stop() } catch (_: Throwable) {}
        }
    }

    /** Link loss / helper shutdown: release every uinput pad, local and remote. */
    private fun stopAllGamepadsForLinkLoss() {
        try { Gamepad.stop() } catch (_: Throwable) {}
        stopAllRemoteGamepads()
    }

    private fun reportGamepadSlot(
        slot: Int, buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int,
    ) {
        when {
            slot == GamepadHub.LOCAL_SLOT -> Gamepad.report(buttons, hat, lx, ly, rx, ry, lt, rt)
            GamepadHub.isRemoteSlot(slot) -> {
                val pad = synchronized(remoteSlotsLock) { remoteSlots[slot] } ?: return
                if (!pad.isRunning()) return
                pad.report(buttons, hat, lx, ly, rx, ry, lt, rt)
            }
            else -> return
        }
    }

    /**
     * `gamepad_slot_status` -> JSON map of all slots ("0".."7") to their status ("stopped" or "ok:<unique|default>").
     * `gamepad_slot_status <slot>` -> that slot's raw status string.
     */
    private fun gamepadSlotStatus(args: List<String>): String {
        val raw = args.getOrNull(1)
        if (raw == null) {
            val arr = JSONObject()
            for (slot in 0..GamepadHub.MAX_SLOT) {
                val status = if (slot == GamepadHub.LOCAL_SLOT) Gamepad.status()
                else synchronized(remoteSlotsLock) { remoteSlots[slot] }?.status() ?: "stopped"
                arr.put(slot.toString(), status)
            }
            return arr.toString()
        }
        val slot = raw.toIntOrNull() ?: throw IllegalArgumentException("bad gamepad slot")
        require(GamepadHub.isValidSlot(slot)) { "bad gamepad slot $slot" }
        return if (slot == GamepadHub.LOCAL_SLOT) Gamepad.status()
        else synchronized(remoteSlotsLock) { remoteSlots[slot] }?.status() ?: "stopped"
    }

    /** Legacy local slot 0 API wrapper (TouchpadActivity/ShellClient local gamepad path unchanged). */
    object Gamepad {
        private val local = GamepadSlot(GamepadHub.LOCAL_SLOT)

        fun start(displayId: Int): String = local.start(displayId)

        fun status(): String = local.status()

        fun report(buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int) =
            local.report(buttons, hat, lx, ly, rx, ry, lt, rt)

        fun stop() = local.stop()

        fun disassociate() = local.disassociate()
    }

    // ---- keys and text for a specific display ----

    private val injector by lazy { im.javaClass.methods.first { it.name == "injectInputEvent" && it.parameterTypes.size == 2 } }
    private val setDisplayIdMethod by lazy {
        try { android.view.KeyEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) } catch (_: Throwable) { null }
    }
    private val virtualKcm by lazy { android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) }

    private fun inject(ev: android.view.KeyEvent, displayId: Int) {
        try { setDisplayIdMethod?.invoke(ev, displayId) } catch (_: Throwable) {}
        // WAIT_FOR_FINISH (2): prevents modifier+key sequences and rapid text from coalescing/reordering.
        injector.invoke(im, ev, 2)
    }

    private fun key(displayId: Int, code: Int, meta: Int) {
        val KE = android.view.KeyEvent::class.java
        val mods = ArrayList<Pair<Int, Int>>()
        if ((meta and android.view.KeyEvent.META_CTRL_ON) != 0 && code != android.view.KeyEvent.KEYCODE_CTRL_LEFT) {
            mods += android.view.KeyEvent.KEYCODE_CTRL_LEFT to (android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_CTRL_LEFT_ON)
        }
        if ((meta and android.view.KeyEvent.META_ALT_ON) != 0 && code != android.view.KeyEvent.KEYCODE_ALT_LEFT) {
            mods += android.view.KeyEvent.KEYCODE_ALT_LEFT to (android.view.KeyEvent.META_ALT_ON or android.view.KeyEvent.META_ALT_LEFT_ON)
        }
        if ((meta and android.view.KeyEvent.META_SHIFT_ON) != 0 && code != android.view.KeyEvent.KEYCODE_SHIFT_LEFT) {
            mods += android.view.KeyEvent.KEYCODE_SHIFT_LEFT to (android.view.KeyEvent.META_SHIFT_ON or android.view.KeyEvent.META_SHIFT_LEFT_ON)
        }
        if ((meta and android.view.KeyEvent.META_META_ON) != 0 && code != android.view.KeyEvent.KEYCODE_META_LEFT) {
            mods += android.view.KeyEvent.KEYCODE_META_LEFT to (android.view.KeyEvent.META_META_ON or android.view.KeyEvent.META_META_LEFT_ON)
        }

        var t = android.os.SystemClock.uptimeMillis()
        val downTimes = LongArray(mods.size)
        var curMeta = 0
        for (i in mods.indices) {
            val (modCode, modBits) = mods[i]
            curMeta = curMeta or modBits
            downTimes[i] = t
            inject(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, modCode, 0, curMeta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), displayId)
            t += 2L
        }
        val effectiveMeta = curMeta or meta
        val mainDown = t
        inject(android.view.KeyEvent(mainDown, mainDown, android.view.KeyEvent.ACTION_DOWN, code, 0, effectiveMeta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), displayId)
        t = mainDown + 4L
        inject(android.view.KeyEvent(mainDown, t, android.view.KeyEvent.ACTION_UP, code, 0, effectiveMeta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), displayId)
        for (i in mods.indices.reversed()) {
            t += 2L
            val (modCode, modBits) = mods[i]
            curMeta = curMeta and modBits.inv()
            inject(android.view.KeyEvent(downTimes[i], t, android.view.KeyEvent.ACTION_UP, modCode, 0, curMeta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), displayId)
        }
        @Suppress("UNUSED_VARIABLE") val _ignore = KE
    }

    /** Types text as key presses. Returns "partial" if some characters have no key (other scripts); the app then pastes instead. */
    private fun typeText(displayId: Int, text: String): String {
        val events = virtualKcm.getEvents(text.toCharArray()) ?: return "partial"
        var t = android.os.SystemClock.uptimeMillis()
        for (e in events) {
            t += 2L
            inject(android.view.KeyEvent(t, t, e.action, e.keyCode, e.repeatCount, e.metaState, e.deviceId, e.scanCode, e.flags, e.source), displayId)
        }
        return "ok"
    }

    // ---- clipboard ----

    /**
     * Reads the clipboard as the shell user: the clipboard service exempts the shell UID from the
     * focused-app rule that hides it from apps (the route privileged tools use). IClipboard is hidden
     * API, so everything is reflective and any failure reads as an empty clipboard. It never writes.
     */
    private fun clip(action: String): String {
        if (action != "get") throw IllegalArgumentException("clip get")
        return try {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "clipboard") as? IBinder
                ?: return ""
            val iclip = Class.forName("android.content.IClipboard\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: return ""
            // The signature differs between Android versions (userId, attribution tag, device id): build
            // the arguments from the parameter types the running build actually has.
            val method = iclip.javaClass.methods.firstOrNull { m ->
                m.name == "getPrimaryClip" && m.parameterTypes.all {
                    it == String::class.java || it == Int::class.javaPrimitiveType
                }
            } ?: return ""
            var strings = 0
            val args = method.parameterTypes.map { t ->
                if (t == String::class.java) {
                    // The calling package first, then the attribution tag (null is what most callers pass).
                    if (strings++ == 0) "com.android.shell" else null
                } else 0
            }.toTypedArray()
            val data = method.invoke(iclip, *args) as? android.content.ClipData ?: return ""
            (0 until data.itemCount).mapNotNull { data.getItemAt(it).text?.toString() }.joinToString("\n")
        } catch (t: Throwable) {
            System.err.println("clip: $t")
            ""
        }
    }

    /**
     * Where the on-screen keyboard appears for text fields on a display:
     * 0 = on that display, 1 = on the phone's screen instead, 2 = nowhere. Returns the policy now in force.
     */
    private fun imePolicy(displayId: Int, set: Int?): String {
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
        if (set != null) {
            wm.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(wm, displayId, set)
        }
        return wm.javaClass.getMethod("getDisplayImePolicy", Int::class.javaPrimitiveType).invoke(wm, displayId).toString()
    }

    /**
     * Reads, and optionally sets, one display's density through the window manager itself (no shell parsing, so it
     * can never act on a different display). [set] = 0 clears the override. Returns "<native> <current>".
     */
    private fun density(displayId: Int, set: Int?): String {
        if (displayId <= 0) throw IllegalArgumentException("not an external display")
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
        val int = Int::class.javaPrimitiveType
        val native = wm.javaClass.getMethod("getInitialDisplayDensity", int).invoke(wm, displayId) as Int
        if (native <= 0) throw IllegalStateException("display $displayId has no density")
        if (set != null) {
            // "Clearing" the override on an external display leaves it at the phone's density on HyperOS, not the
            // monitor's own, so native size is set explicitly instead.
            val value = if (set == 0) native else set.coerceIn(96, 640)
            wm.javaClass.getMethod("setForcedDisplayDensityForUser", int, int, int).invoke(wm, displayId, value, -2)
        }
        val current = wm.javaClass.getMethod("getBaseDisplayDensity", int).invoke(wm, displayId) as Int
        return "$native $current"
    }

    private data class ProcResult(val exit: Int, val output: String, val timedOut: Boolean)

    private fun runProcess(timeoutMs: Long, maxBytes: Int, vararg argv: String): ProcResult {
        val p = ProcessBuilder(*argv).redirectErrorStream(true).start()
        val buf = java.io.ByteArrayOutputStream()
        val drain = thread(isDaemon = true, name = "helper-proc-drain") {
            try {
                p.inputStream.use { input ->
                    val tmp = ByteArray(8192)
                    while (true) {
                        val n = input.read(tmp)
                        if (n < 0) break
                        if (n == 0) continue
                        synchronized(buf) {
                            val room = maxBytes - buf.size()
                            if (room > 0) buf.write(tmp, 0, minOf(n, room))
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        var timedOut = false
        var exit = -1
        try {
            if (p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                exit = p.exitValue()
            } else {
                timedOut = true
                try { p.destroy() } catch (_: Throwable) {}
                if (!p.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    try { p.destroyForcibly() } catch (_: Throwable) {}
                    try { p.waitFor(1000, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Throwable) {}
                }
                try { exit = p.exitValue() } catch (_: Throwable) {}
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            timedOut = true
            try { p.destroyForcibly() } catch (_: Throwable) {}
        } catch (_: Throwable) {
            try { p.destroyForcibly() } catch (_: Throwable) {}
        } finally {
            try { drain.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            try { p.inputStream.close() } catch (_: Throwable) {}
            try { p.errorStream.close() } catch (_: Throwable) {}
            try { p.outputStream.close() } catch (_: Throwable) {}
            try { if (p.isAlive) p.destroyForcibly() } catch (_: Throwable) {}
        }
        val out = synchronized(buf) { String(buf.toByteArray(), Charsets.UTF_8) }
        return ProcResult(exit, out, timedOut)
    }

    private fun sh(cmd: String): String {
        val r = runProcess(15_000L, 256 * 1024, "sh", "-c", cmd)
        if (r.timedOut) throw IllegalStateException("command timed out")
        return r.output.trimEnd()
    }
}
