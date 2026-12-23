package dev.omadesk.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

import dev.omadesk.MainActivity
import dev.omadesk.R
import dev.omadesk.shell.ShellClient

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Foreground host service for Remote Play (type specialUse, non-exported).
 *
 * Owns the single [RemoteServer] bound to the LAN port, the optional internet tunnel, the
 * ongoing notification (Stop / Panic stop), and the wake/Wi-Fi locks held only while a
 * gamepad/pointer controller is actively sending input. Stopping neutralizes and tears down
 * every remote input slot.
 */
class RemoteHostService : Service() {
    companion object {
        const val ACTION_START = "dev.omadesk.remote.action.START"
        const val ACTION_STOP = "dev.omadesk.remote.action.STOP"
        const val ACTION_PANIC = "dev.omadesk.remote.action.PANIC"
        const val ACTION_SET_TUNNEL = "dev.omadesk.remote.action.SET_TUNNEL"
        const val EXTRA_ENABLED = "enabled"

        private const val TAG = "OmadeskRemote"
        private const val CHANNEL = "remote_host"
        private const val NOTIFICATION_ID = 43

        /** Release the wake/Wi-Fi locks after this long without real controller input. */
        private const val INPUT_IDLE_LOCK_MS = 30_000L

        @Volatile
        var activeInstance: RemoteHostService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "omadesk-remote-service").apply { isDaemon = true }
    }
    private val teardownLock = Any()

    @Volatile private var tornDown = false
    @Volatile private var destroyed = false
    @Volatile private var server: RemoteServer? = null
    @Volatile private var tunnel: RemoteTunnel? = null
    @Volatile private var tunnelGen: Int = 0
    private var started = false
    private var port: Int = RemotePrefs.DEFAULT_PORT
    private var lastNotificationText: String = ""
    private var lastSnapshotSeq: Long = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val lockLock = Any()
    private var lastInputAt = 0L

    /**
     * Runs [INPUT_IDLE_LOCK_MS] after the last real gamepad/pointer frame and drops the
     * wake/Wi-Fi locks when nothing was sent in the meantime. Main thread only.
     */
    private val inputIdleCheck = Runnable {
        val last = lastInputAt
        if (last == 0L) return@Runnable
        val idle = SystemClock.elapsedRealtime() - last
        if (idle >= INPUT_IDLE_LOCK_MS) {
            releaseLocks()
        } else {
            scheduleInputIdleCheck(INPUT_IDLE_LOCK_MS - idle)
        }
    }

    private val rumbleListener: (Int, Int, Int) -> Unit = { slot, strong, weak ->
        server?.sendRumble(slot, strong, weak)
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        port = RemotePrefs.port(this)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action ?: ACTION_START) {
            ACTION_START -> {
                if (tornDown) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                promoteForeground(buildNotification(lastNotificationText.ifEmpty { "Starting Remote Play…" }))
                if (!started) {
                    started = true
                    try {
                        worker.execute { startHost() }
                    } catch (_: Throwable) {
                        teardown("Could not start Remote Play.")
                    }
                }
            }
            ACTION_STOP -> {
                try {
                    worker.execute { teardown() }
                } catch (_: Throwable) {
                }
            }
            ACTION_PANIC -> {
                try {
                    worker.execute { server?.panic() }
                } catch (_: Throwable) {
                }
            }
            ACTION_SET_TUNNEL -> {
                val enabled = intent?.getBooleanExtra(EXTRA_ENABLED, false) ?: false
                RemotePrefs.setTunnelEnabled(this, enabled)
                try {
                    worker.execute { setTunnelInternal(enabled) }
                } catch (_: Throwable) {
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        // RemoteServer.stop() closes sockets and waits for the engine; never block the main
        // thread with it. The daemon worker finishes the teardown after onDestroy returns.
        try {
            worker.execute { teardown() }
        } catch (_: Throwable) {
        }
        releaseLocks()
        if (activeInstance === this) activeInstance = null
        handler.removeCallbacksAndMessages(null)
        // Let the queued teardown/approval tasks finish (daemon executor); never interrupt
        // RemoteServer.stop() halfway through closing sockets or neutralizing pads.
        worker.shutdown()
        super.onDestroy()
    }

    // ---- calls from RemoteHost (any thread) ----

    fun requestStop() {
        try {
            worker.execute { teardown() }
        } catch (_: Throwable) {
        }
    }

    fun requestTunnel(enabled: Boolean) {
        try {
            worker.execute { setTunnelInternal(enabled) }
        } catch (_: Throwable) {
        }
    }

    // ---- host lifecycle (worker thread) ----

    private fun startHost() {
        if (tornDown) return
        val p = RemotePrefs.port(this)
        port = p
        val srv = RemoteServer(applicationContext)
        srv.onStateChanged = { snap ->
            handler.post { handleSnapshot(srv, snap) }
        }
        srv.onInputActivity = {
            // Real pad/pointer frames only (never client pings); drives the lock idle timer.
            handler.post { noteInputActivity() }
        }
        val ok = srv.start(p)
        if (!ok) {
            val err = srv.snapshot().error ?: "Could not start Remote Play on port $p"
            srv.onStateChanged = null
            runCatching { srv.stop() }
            teardown(err)
            return
        }
        if (tornDown) {
            srv.onStateChanged = null
            runCatching { srv.stop() }
            return
        }
        server = srv
        RemoteHost.attachServer(srv)
        if (!ShellClient.onSlotRumble.contains(rumbleListener)) {
            ShellClient.onSlotRumble.add(rumbleListener)
        }
        val snap = srv.snapshot()
        handler.post { handleSnapshot(srv, snap) }
        if (RemotePrefs.tunnelEnabled(this)) {
            setTunnelInternal(true)
        } else {
            srv.updateTunnel(null, "")
        }
    }

    private fun teardown(errorMessage: String? = null) {
        val srv: RemoteServer?
        synchronized(teardownLock) {
            if (tornDown) return
            tornDown = true
            srv = server
            server = null
        }
        stopTunnelInternal()
        // Any stop path (notification Stop, panic-safe stop, system destroy) turns the
        // optional internet link preference off as well.
        RemotePrefs.setTunnelEnabled(this, false)
        try {
            ShellClient.onSlotRumble.remove(rumbleListener)
        } catch (_: Throwable) {
        }
        if (srv != null) {
            srv.onStateChanged = null
            srv.onInputActivity = null
            RemoteHost.detachServer(srv)
            try {
                srv.stop()
            } catch (_: Throwable) {
            }
        }
        releaseLocks()
        handler.removeCallbacks(inputIdleCheck)
        val finalPort = RemotePrefs.port(this)
        RemoteHost.publishState(
            RemoteHostState(
                running = false,
                port = finalPort,
                status = "",
                error = errorMessage,
            ),
        )
        handler.post {
            if (destroyed) return@post
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Throwable) {
            }
            stopSelf()
        }
    }

    // ---- notification ----

    private fun createNotificationChannel() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL, "Remote Play host", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Keeps the Remote Play controller host running"
                    setShowBadge(false)
                },
            )
        } catch (_: Throwable) {
        }
    }

    private fun promoteForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "remote: foreground promotion failed (${t.javaClass.simpleName})")
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, RemoteHostService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val panic = PendingIntent.getService(
            this,
            2,
            Intent(this, RemoteHostService::class.java).setAction(ACTION_PANIC),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Omadesk Remote Play")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .addAction(Notification.Action.Builder(null, "Panic stop", panic).build())
            .build()
    }

    private fun updateNotification(text: String) {
        if (text == lastNotificationText) return
        lastNotificationText = text
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (!nm.areNotificationsEnabled()) return
            nm.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Throwable) {
        }
    }

    private fun notificationText(snap: RemoteServerSnapshot): String {
        snap.error?.let { return it }
        val clients = snap.clients.size
        val pending = snap.pending.size
        return when {
            clients > 0 && pending > 0 ->
                "$clients connected · $pending waiting for approval"
            clients > 0 -> if (clients == 1) "1 controller connected" else "$clients controllers connected"
            pending > 0 -> if (pending == 1) "1 controller waiting for approval" else "$pending controllers waiting for approval"
            snap.lanLink == null && snap.tunnelLink == null -> "Connect Wi-Fi to share the LAN link"
            else -> "Waiting for controllers on port ${snap.port}"
        }
    }

    private fun handleSnapshot(srv: RemoteServer, snap: RemoteServerSnapshot) {
        if (tornDown || server !== srv) return
        // Snapshots are posted from several threads; a slower post must not overwrite a newer one.
        if (snap.seq != 0L && snap.seq <= lastSnapshotSeq) return
        lastSnapshotSeq = snap.seq
        val text = notificationText(snap)
        updateNotification(text)
        // View-only controllers never need the wake/Wi-Fi locks; only input-capable roles do,
        // and only while they are actually sending frames (see the input idle check).
        updateLocks(snap.clients.any { it.role == "gamepad" || it.role == "pointer" })
        RemoteHost.publishState(mapState(snap))
    }

    private fun mapState(snap: RemoteServerSnapshot): RemoteHostState {
        val clients = snap.clients.size
        val pending = snap.pending.size
        val status = when {
            snap.error != null -> ""
            clients > 0 && pending > 0 -> "$clients connected · $pending waiting for approval"
            clients > 0 -> "$clients connected"
            pending > 0 -> "$pending waiting for approval"
            snap.running && snap.lanLink == null && snap.tunnelLink == null -> "Connect Wi-Fi to share the LAN link"
            snap.running -> "Waiting for controllers"
            else -> ""
        }
        return RemoteHostState(
            running = snap.running,
            port = snap.port,
            lanUrl = snap.lanLink,
            tunnelUrl = snap.tunnelLink,
            tunnelStatus = snap.tunnelStatus,
            sessionId = snap.sessionId,
            pending = snap.pending,
            clients = snap.clients,
            status = status,
            error = snap.error,
            expirySeconds = snap.expirySeconds,
        )
    }

    // ---- wake + Wi-Fi locks ----
    //
    // Held only while a gamepad/pointer controller is joined AND has sent real input in the last
    // INPUT_IDLE_LOCK_MS. View-only clients and idle controllers never keep the device awake;
    // the next input frame reacquires the locks. Client pings (every 2 s) do not count as input,
    // so a silent controller cannot pin the locks forever.

    private fun updateLocks(inputCapable: Boolean) {
        if (!inputCapable) {
            lastInputAt = 0L
            handler.removeCallbacks(inputIdleCheck)
            releaseLocks()
            return
        }
        val last = lastInputAt
        if (last == 0L) { // connected but no input yet: nothing to hold
            releaseLocks()
            return
        }
        val idle = SystemClock.elapsedRealtime() - last
        if (idle >= INPUT_IDLE_LOCK_MS) {
            releaseLocks()
            return
        }
        acquireLocks()
        scheduleInputIdleCheck(INPUT_IDLE_LOCK_MS - idle)
    }

    /** Called (main thread) when a joined gamepad/pointer frame was actually applied. */
    private fun noteInputActivity() {
        if (tornDown) return
        lastInputAt = SystemClock.elapsedRealtime()
        acquireLocks()
        scheduleInputIdleCheck(INPUT_IDLE_LOCK_MS)
    }

    private fun scheduleInputIdleCheck(delayMs: Long) {
        handler.removeCallbacks(inputIdleCheck)
        handler.postDelayed(inputIdleCheck, delayMs.coerceAtLeast(1L))
    }

    private fun acquireLocks() {
        synchronized(lockLock) {
            try {
                if (wakeLock == null) {
                    wakeLock = (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Omadesk:RemoteHost")
                        ?.apply { setReferenceCounted(false) }
                }
                if (wakeLock?.isHeld != true) wakeLock?.acquire()
            } catch (_: Throwable) {
            }
            try {
                if (wifiLock == null) {
                    wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                        ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Omadesk:RemoteHost")
                        ?.apply { setReferenceCounted(false) }
                }
                if (wifiLock?.isHeld != true) wifiLock?.acquire()
            } catch (_: Throwable) {
            }
        }
    }

    private fun releaseLocks() {
        // Same monitor as acquireLocks(): the main-thread input path and the worker teardown
        // can no longer interleave into "acquired after release" and leak a held lock.
        synchronized(lockLock) {
            try {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            } catch (_: Throwable) {
            }
            try {
                if (wifiLock?.isHeld == true) wifiLock?.release()
            } catch (_: Throwable) {
            }
        }
    }

    // ---- optional tunnel integration ----
    //
    // RemoteTunnel owns provisioning and the relay; LAN hosting never depends on it. Every
    // tunnel call is guarded so a missing relay/network or callback failure cannot take the
    // host service or LAN server down.

    private fun setTunnelInternal(enabled: Boolean) {
        if (tornDown) return
        val srv = server
        if (!enabled) {
            stopTunnelInternal()
            srv?.updateTunnel(null, "Off")
            return
        }
        if (srv == null) return
        startTunnelInternal(srv)
    }

    private fun startTunnelInternal(srv: RemoteServer) {
        if (tornDown) return
        val existing = tunnel
        if (existing != null && !isTerminalTunnelStatus(existing.status)) return
        val gen = ++tunnelGen
        if (existing != null) {
            // The tunnel worker already gave up but its terminal status callback is still
            // queued on the main thread; recycle the dead instance so the toggle starts a
            // fresh attempt right away instead of being ignored until off->on.
            tunnel = null
            try {
                existing.stop()
            } catch (_: Throwable) {
            }
        }
        srv.updateTunnel(null, "Starting internet link…")
        try {
            val onUrl: (String?) -> Unit = { url ->
                handler.post {
                    if (!tornDown && gen == tunnelGen && server === srv) srv.setTunnelUrl(url)
                }
            }
            val onStatus: (String) -> Unit = { status ->
                handler.post {
                    if (!tornDown && gen == tunnelGen && server === srv) {
                        if (isTerminalTunnelStatus(status)) {
                            // The tunnel worker has exited. Drop the dead instance and the
                            // stale URL so re-enabling the toggle starts a fresh attempt.
                            val dead = tunnel
                            tunnel = null
                            tunnelGen++
                            try {
                                dead?.stop()
                            } catch (_: Throwable) {
                            }
                            srv.updateTunnel(null, status)
                        } else {
                            srv.setTunnelStatus(status)
                        }
                    }
                }
            }
            val instance = RemoteTunnel(applicationContext, port, onUrl, onStatus)
            tunnel = instance
            instance.start("omadesk-remote")
        } catch (_: Throwable) {
            tunnel = null
            srv.updateTunnel(null, "Internet link isn't available right now.")
        }
    }

    private fun stopTunnelInternal() {
        tunnelGen++
        val t = tunnel
        tunnel = null
        if (t != null) {
            try {
                t.stop()
            } catch (_: Throwable) {
            }
        }
    }

    /** RemoteTunnel worker statuses that mean it will not continue on its own. */
    private fun isTerminalTunnelStatus(status: String): Boolean {
        val s = status.trim()
        return s == "Stopped" || s.startsWith("Tunnel unavailable")
    }
}
