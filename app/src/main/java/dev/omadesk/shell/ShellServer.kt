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

    private val associated = HashSet<String>()

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.firstOrNull() == "--call") {
            println(call(args.drop(1).joinToString("\t")))
            return
        }
        val allowedUid = args.firstOrNull()?.toIntOrNull() ?: -1
        if (Looper.myLooper() == null) Looper.prepareMainLooper()
        val server = try {
            LocalServerSocket(SOCKET)
        } catch (e: Exception) {
            System.err.println("already running? $e")
            return
        }
        println("omadesk shell server v$VERSION up, serving uid $allowedUid")
        appUid = allowedUid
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
            val uid = try { s.peerCredentials.uid } catch (e: Exception) { -1 }
            if (uid != allowedUid && uid != 0 && uid != 2000) {
                s.close()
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
    private var appUid = -1
    @Volatile private var appLinked = false
    private val linkLock = Object()

    private val service = object : android.os.Binder() {
        override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
            val uid = getCallingUid()
            if (uid != appUid && uid != 0 && uid != 2000) return false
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
                    if (buffer == null) reply?.writeInt(0) else {
                        reply?.writeInt(1)
                        buffer.writeToParcel(reply!!, 0)
                    }
                    return true
                }
                TRANSACT_POINTER -> {
                    Pointer.event(data.readInt(), data.readInt(), data.readInt())
                    return true
                }
                TRANSACT_GAMEPAD -> {
                    Gamepad.event(data.readInt(), data.readInt(), data.readInt(), data.readInt())
                    return true
                }
                TRANSACT_DISPLAY -> {
                    val id = try {
                        val surface = android.view.Surface.CREATOR.createFromParcel(data)
                        DesktopDisplay.create(surface, data.readInt(), data.readInt(), data.readInt())
                    } catch (t: Throwable) {
                        val c = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
                        System.err.println("desktop display: $c")
                        -1
                    }
                    reply?.writeInt(id)
                    return true
                }
                TRANSACT_REGISTER -> {
                    val client = data.readStrongBinder()
                    appLinked = true
                    client?.linkToDeath({
                        appLinked = false
                        synchronized(linkLock) { linkLock.notifyAll() }
                    }, 0)
                    return true
                }
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    /** Hands our binder to the app by calling its content provider (which also starts the app if needed). */
    private fun sendBinder() {
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val token = android.os.Binder()
        val get = am.javaClass.methods.first { it.name == "getContentProviderExternal" && it.parameterTypes.size == 4 }
        val holder = get.invoke(am, AUTHORITY, 0, token, "omadesk") ?: return
        try {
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
        s.connect(LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.ABSTRACT))
        val out = PrintWriter(s.outputStream, true)
        out.println(line)
        val r = BufferedReader(InputStreamReader(s.inputStream)).readLine()
        s.close()
        return r ?: "err\tno reply"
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
        "close" -> atmCall("removeTask", a[1].toInt()).toString()
        "focus" -> { focus(a[1].toInt()); "" }
        "reorder" -> { focus(a[1].toInt(), a11yStyle = false); "" }
        "move" -> { move(a[1].toInt(), a[2].toInt()); "" }
        "place" -> { place(a[1].toInt(), Rect(a[2].toInt(), a[3].toInt(), a[4].toInt(), a[5].toInt()), a[6].toFloat()); "" }
        "wmode" -> { wmode(a[1].toInt(), a[2].toInt(), Rect(a[3].toInt(), a[4].toInt(), a[5].toInt(), a[6].toInt()), a.getOrNull(7)?.toIntOrNull() ?: 0); "" }
        "taskdpi" -> { taskDpi(a[1].toInt(), a[2].toInt()); "" }
        "hide" -> { hide(a[1].toInt(), a[2] == "1"); "" }
        "mouse" -> mouse(a[1].toInt())
        "panel" -> { panel(a[1].toInt()); "" }
        "fixnav" -> fixNav()
        "displays" -> displays()
        "display_release" -> { DesktopDisplay.release(); "" }
        "display_resize" -> { DesktopDisplay.resize(a[1].toInt(), a[2].toInt(), a[3].toInt()); "" }
        "density" -> density(a[1].toInt(), a.getOrNull(2)?.toIntOrNull())
        "imepolicy" -> imePolicy(a[1].toInt(), a.getOrNull(2)?.toIntOrNull())
        "pointer_start" -> Pointer.start(a[1].toInt())
        "pointer_stop" -> { Pointer.stop(); "" }
        "pointer" -> { Pointer.event(a[1].toInt(), a[2].toInt(), a[3].toInt()); "" }
        "gamepad_start" -> Gamepad.start()
        "gamepad_stop" -> { Gamepad.stop(); "" }
        "text" -> typeText(a[1].toInt(), a.drop(2).joinToString("\t"))
        "key" -> { key(a[1].toInt(), a[2].toInt(), a.getOrNull(3)?.toIntOrNull() ?: 0); "" }
        "clip" -> clip(a.getOrNull(1) ?: "get")
        "shot" -> shot(a[1].toInt())
        "capture" -> capture(a[1].toInt(), a[2])
        "record" -> Recorder.command(a.drop(1))
        "sh" -> sh(a.drop(1).joinToString(" "))
        else -> throw IllegalArgumentException("unknown command ${a[0]}")
    }

    // ---- activity task manager ----

    private val atm: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    private fun atmCall(name: String, vararg args: Any?): Any? {
        val m = atm.javaClass.methods.first { it.name == name && it.parameterTypes.size == args.size }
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
            try {
                wctClass.getMethod("setAlwaysOnTop", tokenClass, Boolean::class.javaPrimitiveType).invoke(wct, token, false)
            } catch (_: Throwable) {
            }
            if (displayId == android.view.Display.DEFAULT_DISPLAY) {
                wctClass.getMethod("setWindowingMode", tokenClass, Int::class.javaPrimitiveType).invoke(wct, token, 1)
                wctClass.getMethod("setBounds", tokenClass, Rect::class.java).invoke(wct, token, Rect())
                try {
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

    /** Resolve the SurfaceFlinger display ID for screencap/screenrecord, supporting both physical and virtual displays. */
    private fun sfDisplayId(displayId: Int): String {
        val unique = displayUniqueId(displayId) ?: throw IllegalStateException("no display")
        if (unique.startsWith("local:")) return unique.substringAfter("local:")
        val dump = sh("dumpsys SurfaceFlinger --display-id")
        val rx = Regex("""Display\s+(\d+)\s+\(Virtual display\)""")
        val virtuals = rx.findAll(dump).map { it.groupValues[1] }.toList()
        return virtuals.lastOrNull() ?: throw IllegalStateException("no surfaceflinger id for display $displayId")
    }

    /** Saves a PNG of one display to the phone's Pictures/Screenshots folder and returns its path. */
    private fun shot(displayId: Int): String {
        val physical = sfDisplayId(displayId)
        val name = "Omadesk_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".png"
        val path = "/sdcard/Pictures/Screenshots/$name"
        sh("mkdir -p /sdcard/Pictures/Screenshots; screencap -d $physical -p $path; am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$path >/dev/null 2>&1")
        return path
    }

    /**
     * Saves a PNG of one display to [path], which the app passes as a file in its own external files dir so it
     * can read the capture back (scoped storage hides the helper's Pictures file from it). The app crops and
     * publishes the result itself.
     */
    private fun capture(displayId: Int, path: String): String {
        if (path.contains('\'') || path.contains('\n')) throw IllegalArgumentException("bad path")
        val physical = sfDisplayId(displayId)
        val out = sh("screencap -d $physical -p '$path' && test -s '$path' || echo failed")
        if (out.contains("failed")) throw IllegalStateException("screencap failed")
        return path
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
        private var proc: Process? = null
        private var path: String? = null
        private var pid = -1
        private var endsAt = 0L
        private var lastSaved: String? = null
        private var displayIdSupported: Boolean? = null

        @Synchronized
        fun command(args: List<String>): String = when (args.firstOrNull()) {
            "start" -> start(args.getOrNull(1)?.toIntOrNull() ?: throw IllegalArgumentException("no display"), args.getOrNull(2)?.toIntOrNull())
            "stop" -> stop()
            else -> status()
        }

        private fun secondsLeft() = ((endsAt - android.os.SystemClock.uptimeMillis()) / 1000).coerceAtLeast(0)

        @Synchronized
        private fun status(): String {
            val p = proc
            if (p != null && p.isAlive) return "recording\t$path\t${secondsLeft()}"
            val saved = lastSaved
            lastSaved = null
            return if (saved != null) "saved\t$saved" else "idle"
        }

        @Synchronized
        private fun start(displayId: Int, seconds: Int?): String {
            val p = proc
            if (p != null && p.isAlive) return "recording\t$path\t${secondsLeft()}"
            proc = null
            path = null
            pid = -1
            lastSaved = null
            val limit = (seconds ?: DEFAULT_LIMIT).coerceIn(5, DEFAULT_LIMIT)
            val physical = sfDisplayId(displayId)
            sh("mkdir -p $DIR")
            val file = "$DIR/Omadesk_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".mp4"
            // Without --display-id screenrecord falls back to the phone's screen: record anyway, and say which.
            val onMonitor = supportsDisplayId()
            val display = if (onMonitor) "--display-id $physical " else ""
            // sh prints its pid and execs screenrecord, so that pid is the recorder's own (no pidof guessing).
            val child = ProcessBuilder("sh", "-c", "echo \$\$; exec screenrecord $display--time-limit $limit '$file'")
                .redirectErrorStream(true).start()
            val out = child.inputStream.bufferedReader()
            pid = out.readLine()?.trim()?.toIntOrNull() ?: -1
            proc = child
            path = file
            endsAt = android.os.SystemClock.uptimeMillis() + limit * 1000L
            thread(isDaemon = true) { try { val buf = CharArray(4096); while (out.read(buf) >= 0) {} } catch (_: Throwable) {} }
            thread(isDaemon = true) { finish(child, file) }
            return "started\t$file\t$limit\t${if (onMonitor) "monitor" else "phone"}"
        }

        /**
         * Stops the current recording and waits for the file to be finalized. Runs on the request's own
         * thread: the caller must not be the UI thread (the app sends it on a second executor).
         */
        @Synchronized
        private fun stop(): String {
            val p = proc ?: return "idle"
            val file = path ?: return "idle"
            val childPid = pid
            proc = null
            path = null
            pid = -1
            lastSaved = null
            if (p.isAlive) {
                try {
                    if (childPid > 0) android.system.Os.kill(childPid, android.system.OsConstants.SIGINT) else p.destroy()
                } catch (_: Throwable) {
                    p.destroy()
                }
            }
            try {
                if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroy()
                    p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                }
            } catch (_: Throwable) {}
            return if (scan(file)) "saved\t$file" else "failed\t$file"
        }

        /** A recording that ended on its own (time limit): publish it and hand the path to the next status call. */
        private fun finish(p: Process, file: String) {
            try { p.waitFor() } catch (_: Throwable) {}
            synchronized(this) {
                if (proc !== p) return
                proc = null
                path = null
                pid = -1
                if (scan(file)) lastSaved = file
            }
        }

        /** Publishes [file] to MediaStore with the same broadcast shot() uses; false if there is no usable file. */
        private fun scan(file: String): Boolean {
            if (java.io.File(file).length() <= 0) return false
            sh("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$file >/dev/null 2>&1")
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
            val top = field(t, "baseActivity") ?: field(t, "realActivity") ?: field(t, "topActivity")
            val cn = top as? android.content.ComponentName
            o.put("pkg", cn?.packageName ?: "")
            o.put("cls", cn?.className ?: "")
            o.put("visible", field(t, "isVisible") ?: false)
            o.put("focused", field(t, "isFocused") ?: false)
            val wc = field(field(t, "configuration"), "windowConfiguration")
            val b = wc?.javaClass?.getMethod("getBounds")?.invoke(wc) as? Rect
            o.put("mode", wc?.javaClass?.getMethod("getWindowingMode")?.invoke(wc) ?: 0)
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

    private fun panel(mode: Int) {
        val unique = displayUniqueId(0) ?: throw IllegalStateException("no default display")
        val physicalId = unique.substringAfter("local:").toLong()
        val factory = Class.forName("com.android.internal.os.ClassLoaderFactory")
        val cl = factory.getDeclaredMethod(
            "createClassLoader", String::class.java, String::class.java, String::class.java,
            ClassLoader::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java
        ).invoke(null, "/system/framework/services.jar", null, null, ClassLoader.getSystemClassLoader(), 0, true, null) as ClassLoader
        val dc = cl.loadClass("com.android.server.display.DisplayControl")
        val load = Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java)
        load.isAccessible = true
        try { load.invoke(Runtime.getRuntime(), dc, "android_servers") } catch (_: Throwable) {}
        val token = dc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType).invoke(null, physicalId) as IBinder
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
        fun release() {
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
        private var proc: Process? = null
        private var out: java.io.Writer? = null

        @Synchronized
        fun start(displayId: Int): String {
            if (proc?.isAlive != true) {
                val p = ProcessBuilder("uinput", "-").redirectErrorStream(true).start()
                proc = p
                out = p.outputStream.writer()
                thread(isDaemon = true) { try { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } catch (_: Throwable) {} }
                // EV_KEY + EV_REL; left/right/middle buttons; X, Y, horizontal wheel, wheel.
                write("""{"id":1,"command":"register","name":"Omadesk Touchpad","vid":6353,"pid":20107,"bus":"usb","configuration":[{"type":100,"data":[1,2]},{"type":101,"data":[272,273,274]},{"type":102,"data":[0,1,6,8]}]}""")
                Thread.sleep(900)
            }
            return mouse(displayId)
        }

        @Synchronized
        fun stop() {
            try { out?.close() } catch (_: Throwable) {}
            try { proc?.destroy() } catch (_: Throwable) {}
            proc = null
            out = null
        }

        @Synchronized
        private fun write(line: String) {
            val o = out ?: return
            try {
                o.write(line)
                o.write("\n")
                o.flush()
            } catch (t: Throwable) {
                stop()
            }
        }

        fun event(kind: Int, a: Int, b: Int) {
            val ev = when (kind) {
                MOVE -> "2,0,$a,2,1,$b,0,0,0"
                SCROLL -> buildString {
                    if (a != 0) append("2,8,$a,")
                    if (b != 0) append("2,6,$b,")
                    append("0,0,0")
                }
                BUTTON -> "1,$a,$b,0,0,0"
                else -> return
            }
            write("""{"id":1,"command":"inject","events":[$ev]}""")
        }
    }

    /**
     * On-demand virtual USB gamepad registered through `uinput` only while the phone is in Game mode
     * (and automatically torn down if a physical controller connects or Game mode closes).
     */
    object Gamepad {
        const val KEY = 0
        const val STICK = 1
        const val HAT = 2
        const val TRIGGER = 3
        private var proc: Process? = null
        private var out: java.io.Writer? = null

        @Synchronized
        fun start(): String {
            if (proc?.isAlive == true) return "ok"
            val p = ProcessBuilder("uinput", "-").redirectErrorStream(true).start()
            proc = p
            out = p.outputStream.writer()
            thread(isDaemon = true) { try { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } catch (_: Throwable) {} }
            // EV_KEY + EV_ABS; Xbox/HID buttons + dual analog sticks + L2/R2 triggers + D-pad hat.
            write(
                """{"id":2,"command":"register","name":"Omadesk Gamepad","vid":6353,"pid":20200,"bus":"usb",""" +
                    """"configuration":[{"type":100,"data":[1,3]},{"type":101,"data":[304,305,307,308,310,311,312,313,314,315,316,317,318]},{"type":103,"data":[0,1,2,5,9,10,16,17]}],""" +
                    """"abs_info":[""" +
                    """{"code":0,"info":{"value":0,"minimum":-32768,"maximum":32767,"fuzz":16,"flat":128,"resolution":0}},""" +
                    """{"code":1,"info":{"value":0,"minimum":-32768,"maximum":32767,"fuzz":16,"flat":128,"resolution":0}},""" +
                    """{"code":2,"info":{"value":0,"minimum":-32768,"maximum":32767,"fuzz":16,"flat":128,"resolution":0}},""" +
                    """{"code":5,"info":{"value":0,"minimum":-32768,"maximum":32767,"fuzz":16,"flat":128,"resolution":0}},""" +
                    """{"code":9,"info":{"value":0,"minimum":0,"maximum":255,"fuzz":0,"flat":0,"resolution":0}},""" +
                    """{"code":10,"info":{"value":0,"minimum":0,"maximum":255,"fuzz":0,"flat":0,"resolution":0}},""" +
                    """{"code":16,"info":{"value":0,"minimum":-1,"maximum":1,"fuzz":0,"flat":0,"resolution":0}},""" +
                    """{"code":17,"info":{"value":0,"minimum":-1,"maximum":1,"fuzz":0,"flat":0,"resolution":0}}]}""",
            )
            Thread.sleep(600)
            return if (proc?.isAlive == true) "ok" else "err"
        }

        @Synchronized
        fun stop() {
            try { out?.close() } catch (_: Throwable) {}
            try { proc?.destroy() } catch (_: Throwable) {}
            proc = null
            out = null
        }

        @Synchronized
        private fun write(line: String) {
            val o = out ?: return
            try {
                o.write(line)
                o.write("\n")
                o.flush()
            } catch (_: Throwable) {
                stop()
            }
        }

        fun event(kind: Int, a: Int, b: Int, c: Int) {
            val ev = when (kind) {
                KEY -> "1,$a,$b,0,0,0"
                STICK -> {
                    val ax = if (a == 0) 0 else 2
                    val ay = if (a == 0) 1 else 5
                    "3,$ax,$b,3,$ay,$c,0,0,0"
                }
                HAT -> "3,16,$a,3,17,$b,0,0,0"
                TRIGGER -> {
                    val axis = if (a == 0) 10 else 9
                    val key = if (a == 0) 312 else 313
                    "3,$axis,$b,1,$key,${if (b > 0) 1 else 0},0,0,0"
                }
                else -> return
            }
            write("""{"id":2,"command":"inject","events":[$ev]}""")
        }
    }

    // ---- keys and text for a specific display ----

    private val injector by lazy { im.javaClass.methods.first { it.name == "injectInputEvent" && it.parameterTypes.size == 2 } }

    private fun inject(ev: android.view.KeyEvent, displayId: Int) {
        try { ev.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(ev, displayId) } catch (_: Throwable) {}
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
        val map = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
        val events = map.getEvents(text.toCharArray()) ?: return "partial"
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

    private fun sh(cmd: String): String {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out.trimEnd()
    }
}
