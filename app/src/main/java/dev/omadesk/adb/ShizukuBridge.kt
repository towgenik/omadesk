package dev.omadesk.adb

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import moe.shizuku.api.BinderContainer
import moe.shizuku.server.IShizukuApplication
import moe.shizuku.server.IShizukuService
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Shizuku binder IPC bridge for receiving the server binder, requesting permission, and running commands. */
object ShizukuBridge {
    private const val ATTACH_API_VERSION = 13
    private const val KEY_ATTACH_API_VERSION = "shizuku:attach-api-version"
    private const val KEY_ATTACH_PACKAGE_NAME = "shizuku:attach-package-name"
    private const val KEY_ATTACH_REPLY_UID = "shizuku:attach-reply-uid"
    private const val KEY_ATTACH_REPLY_VERSION = "shizuku:attach-reply-version"
    private const val KEY_ATTACH_REPLY_PERMISSION_GRANTED = "shizuku:attach-reply-permission-granted"
    private const val KEY_REQUEST_PERMISSION_REPLY_ALLOWED = "shizuku:request-permission-reply-allowed"
    private const val MAX_OUTPUT_BYTES = 256 * 1024

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val nextRequestCode = AtomicInteger(0)
    private val pendingPermissions = ConcurrentHashMap<Int, (Boolean) -> Unit>()

    var available by mutableStateOf(false)
        private set
    var granted by mutableStateOf(false)
        private set
    var uid by mutableStateOf(-1)
        private set
    var serverVersion by mutableStateOf(0)
        private set

    val ready: Boolean
        get() = available && granted && service?.asBinder()?.isBinderAlive == true

    /** Listeners notified on the main thread when Shizuku becomes [ready]. */
    val onReady = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var service: IShizukuService? = null
    private var deathBinder: IBinder? = null
    private var deathRecipient: IBinder.DeathRecipient? = null

    private val appCallback = object : IShizukuApplication.Stub() {
        override fun bindApplication(data: Bundle?) {
            val replyUid = data?.getInt(KEY_ATTACH_REPLY_UID, -1) ?: -1
            val replyVersion = data?.getInt(KEY_ATTACH_REPLY_VERSION, 0) ?: 0
            val replyGranted = if (data?.containsKey(KEY_ATTACH_REPLY_PERMISSION_GRANTED) == true) {
                data.getBoolean(KEY_ATTACH_REPLY_PERMISSION_GRANTED, false)
            } else {
                runCatching { service?.checkSelfPermission() == true }.getOrDefault(false)
            }

            runOnMain {
                if (service == null) return@runOnMain
                available = true
                uid = replyUid
                serverVersion = replyVersion
                granted = replyGranted
                if (replyGranted && ready) {
                    notifyReady()
                }
            }
        }

        override fun dispatchRequestPermissionResult(requestCode: Int, data: Bundle?) {
            val allowed = data?.getBoolean(KEY_REQUEST_PERMISSION_REPLY_ALLOWED, false) == true
            val cb = pendingPermissions.remove(requestCode)

            runOnMain {
                if (service != null) {
                    granted = allowed
                }
                cb?.invoke(allowed)
                if (allowed && ready) {
                    notifyReady()
                }
            }
        }

        override fun showPermissionConfirmation(
            requestUid: Int,
            requestPid: Int,
            requestPackageName: String?,
            requestCode: Int,
        ) {
            // No-op: confirmation UI is handled by the Shizuku app.
        }
    }

    /** Attaches to the Shizuku service [binder] and registers [appCallback]. */
    fun attach(ctx: Context, binder: IBinder) {
        val svc = IShizukuService.Stub.asInterface(binder) ?: return
        val recipient = IBinder.DeathRecipient { clearIfSame(binder) }

        synchronized(lock) {
            val oldBinder = deathBinder
            val oldRecipient = deathRecipient
            if (oldBinder != null && oldRecipient != null) {
                runCatching { oldBinder.unlinkToDeath(oldRecipient, 0) }
            }
            deathBinder = binder
            deathRecipient = recipient
            service = svc
        }

        try {
            binder.linkToDeath(recipient, 0)
            val args = Bundle().apply {
                putInt(KEY_ATTACH_API_VERSION, ATTACH_API_VERSION)
                putString(KEY_ATTACH_PACKAGE_NAME, ctx.applicationContext.packageName)
            }
            svc.attachApplication(appCallback, args)
        } catch (_: Throwable) {
            clearIfSame(binder)
        }
    }

    /** Requests Shizuku permission for this app and delivers the result on the main thread. */
    fun requestPermission(onResult: (Boolean) -> Unit) {
        val svc = service
        if (svc == null || !svc.asBinder().isBinderAlive) {
            runOnMain { onResult(false) }
            return
        }
        val code = nextRequestCode.incrementAndGet()
        pendingPermissions[code] = onResult
        try {
            svc.requestPermission(code)
        } catch (_: Throwable) {
            pendingPermissions.remove(code)
            runOnMain { onResult(false) }
        }
    }

    /** Runs [cmd] via `sh -c` through Shizuku and returns trimmed stdout (or stderr if stdout is empty). */
    fun exec(cmd: String, timeoutMs: Long = 10_000L): String? {
        if (!ready) return null
        val svc = service ?: return null
        val proc = try {
            svc.newProcess(arrayOf("sh", "-c", cmd), null, null)
        } catch (_: Throwable) {
            null
        } ?: return null

        return try {
            val timeoutToken = Any()
            val startedAt = android.os.SystemClock.uptimeMillis()
            main.postDelayed({ Thread { runCatching { proc.destroy() } }.start() }, timeoutToken, timeoutMs)
            try {
                runCatching { proc.outputStream?.close() }
                val stdoutPfd = runCatching { proc.inputStream }.getOrNull()
                val stderrPfd = runCatching { proc.errorStream }.getOrNull()
                val stdoutRef = AtomicReference("")
                val stderrRef = AtomicReference("")
                // Drain both pipes concurrently so a chatty stderr cannot fill the pipe and block the child.
                val stdoutReader = Thread(
                    { stdoutRef.set(readBounded(stdoutPfd)) },
                    "Omadesk-Shizuku-stdout",
                ).apply { isDaemon = true }
                val stderrReader = Thread(
                    { stderrRef.set(readBounded(stderrPfd)) },
                    "Omadesk-Shizuku-stderr",
                ).apply { isDaemon = true }
                stdoutReader.start()
                stderrReader.start()

                val readDeadline = startedAt + timeoutMs + 250L
                fun joinReader(reader: Thread) {
                    val remaining = readDeadline - android.os.SystemClock.uptimeMillis()
                    if (remaining > 0L) runCatching { reader.join(remaining) }
                }
                joinReader(stdoutReader)
                joinReader(stderrReader)
                if (stdoutReader.isAlive || stderrReader.isAlive) {
                    runCatching { proc.destroy() }
                    runCatching { stdoutPfd?.close() }
                    runCatching { stderrPfd?.close() }
                    runCatching { stdoutReader.join(500L) }
                    runCatching { stderrReader.join(500L) }
                }

                val waitResult = runCatching { proc.waitForTimeout(timeoutMs, "MILLISECONDS") }
                if (waitResult.isFailure) {
                    val err = waitResult.exceptionOrNull()
                    if (err is RemoteException || err is UnsupportedOperationException) {
                        runCatching { proc.waitFor() }
                    }
                }
                val stdout = stdoutRef.get()
                stdout.ifEmpty { stderrRef.get() }.trim()
            } finally {
                main.removeCallbacksAndMessages(timeoutToken)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { proc.destroy() }
        }
    }

    private fun readBounded(pfd: ParcelFileDescriptor?): String {
        if (pfd == null) return ""
        val out = ByteArrayOutputStream()
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    if (total < MAX_OUTPUT_BYTES) {
                        val keep = minOf(n, MAX_OUTPUT_BYTES - total)
                        out.write(buf, 0, keep)
                        total += keep
                    }
                }
            }
        } catch (_: Throwable) {
            // Keep whatever was drained before the pipe closed or timeout cleanup closed it.
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun clearIfSame(binder: IBinder) {
        val cleared = synchronized(lock) {
            if (deathBinder !== binder) return@synchronized false
            deathRecipient?.let { recipient ->
                runCatching { binder.unlinkToDeath(recipient, 0) }
            }
            deathBinder = null
            deathRecipient = null
            service = null
            true
        }
        if (!cleared) return

        val pending = pendingPermissions.values.toList()
        pendingPermissions.clear()

        runOnMain {
            if (service == null) {
                available = false
                granted = false
                uid = -1
                serverVersion = 0
            }
            pending.forEach { it(false) }
        }
    }

    private fun notifyReady() {
        onReady.forEach { it() }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            main.post(block)
        }
    }
}

/** Receives the Shizuku service binder pushed by Shizuku / Shizuku-Next. Only shell or root may call it. */
class ShizukuBridgeProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        if (callingUid != 0 && callingUid != 2000) throw SecurityException("not shell")
        if (method == "sendBinder" && extras != null) {
            extras.classLoader = BinderContainer::class.java.classLoader
            val container = extras.getParcelable(
                "moe.shizuku.privileged.api.intent.extra.BINDER",
                BinderContainer::class.java,
            )
            val ctx = context?.applicationContext
            val binder = container?.binder
            if (ctx != null && binder != null) {
                ShizukuBridge.attach(ctx, binder)
            }
            return Bundle()
        }
        return Bundle()
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
