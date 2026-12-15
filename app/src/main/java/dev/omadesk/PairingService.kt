package dev.omadesk

import dev.omadesk.adb.Adb
import dev.omadesk.adb.isPortListening
import dev.omadesk.config.Prefs

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors

/**
 * Event-driven heads-up notification flow for Wireless debugging pairing (mirroring Shizuku-Next):
 * searches for `_adb-tls-pairing._tcp`, pops up a silent heads-up notification with inline
 * `RemoteInput` the instant the pairing dialog opens (no split screen needed), pairs, and finishes
 * setup.
 */
class PairingService : Service() {
    companion object {
        private const val CHANNEL = "adb_pairing"
        private const val ID = 41
        private const val TIMEOUT_MS = 10 * 60_000L

        const val KEY_CODE = "code"
        const val ACTION_START = "dev.omadesk.PAIR_START"
        const val ACTION_STOP = "dev.omadesk.PAIR_STOP"
        const val ACTION_REPLY = "dev.omadesk.PAIR_REPLY"
        // Kept for source compatibility only: reply intents never carry or trust these extras.
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"

        @Volatile private var runningFlag = false
        private var runningState by mutableStateOf(false)

        var running: Boolean
            get() {
                if (runningState) return true
                return runningFlag
            }
            private set(value) {
                runningFlag = value
                runningState = value
            }

        fun notificationsEnabled(ctx: Context): Boolean {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
            if (!nm.areNotificationsEnabled()) return false
            val ch = nm.getNotificationChannel(CHANNEL)
            return ch == null || ch.importance != NotificationManager.IMPORTANCE_NONE
        }

        fun start(ctx: Context) {
            val intent = Intent(ctx, PairingService::class.java).setAction(ACTION_START)
            try {
                ctx.startForegroundService(intent)
            } catch (e: Throwable) {
                if (e is ForegroundServiceStartNotAllowedException) {
                    runCatching { ctx.startService(intent) }
                }
            }
        }

        fun stop(ctx: Context) {
            runCatching {
                ctx.startService(Intent(ctx, PairingService::class.java).setAction(ACTION_STOP))
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var watching = false
    private var activeHost = "127.0.0.1"
    private var activePort = 0
    private var pairingInFlight = false
    private var shownInput: Pair<String, Int>? = null
    private val timeoutRunnable = Runnable {
        Toast.makeText(this, "Pairing timed out.", Toast.LENGTH_SHORT).show()
        stopSearch()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private val onFound: (String, Int) -> Unit = { host, port ->
        handler.post {
            if (running && watching) {
                activeHost = host
                activePort = port
                if (!Adb.working && !pairingInFlight && shownInput != (host to port)) {
                    shownInput = host to port
                    nm()?.notify(ID, buildInputNotification())
                }
            }
        }
    }

    private fun nm(): NotificationManager? = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        running = true
        nm()?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Wireless debugging pairing", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                setShowBadge(false)
                setAllowBubbles(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            null, ACTION_START -> {
                if (pairingInFlight) return START_NOT_STICKY
                startSearch()
                if (!watching) return START_NOT_STICKY
                shownInput = null
                promoteForeground(buildSearchingNotification())
                val host = Adb.pairingHost
                val port = Adb.pairingPort
                if (port > 0) confirmPairingPort(host, port)
                rescheduleTimeout()
                return START_NOT_STICKY
            }
            ACTION_REPLY -> {
                if (Adb.working || pairingInFlight) {
                    // A duplicate reply arrived while pairing/setup is already running: keep the working notification.
                    return START_NOT_STICKY
                }
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_CODE)
                    ?.toString()
                    .orEmpty()
                    .filter(Char::isDigit)
                val host = activeHost
                val port = activePort
                when {
                    port <= 0 -> {
                        startSearch()
                        shownInput = null
                        promoteForeground(buildSearchingNotification("Open “Pair device with pairing code” and keep it open."))
                        rescheduleTimeout()
                    }
                    code.length != 6 -> {
                        shownInput = host to port
                        promoteForeground(buildInputNotification("Enter all six digits from the pairing dialog."))
                        rescheduleTimeout()
                    }
                    else -> {
                        pairingInFlight = true
                        stopSearch()
                        shownInput = null
                        promoteForeground(buildWorkingNotification())
                        handler.removeCallbacks(timeoutRunnable)
                        Adb.pair(this, port, code, host) { ok, msg ->
                            handler.post { if (running) finishPairing(ok, msg) }
                        }
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                running = false
                pairingInFlight = false
                activeHost = "127.0.0.1"
                activePort = 0
                shownInput = null
                stopSearch()
                handler.removeCallbacksAndMessages(null)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    override fun onTimeout(startId: Int) {
        Toast.makeText(this, "Pairing timed out.", Toast.LENGTH_SHORT).show()
        stopSearch()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        pairingInFlight = false
        activeHost = "127.0.0.1"
        activePort = 0
        shownInput = null
        handler.removeCallbacksAndMessages(null)
        stopSearch()
        io.shutdownNow()
        super.onDestroy()
    }

    /**
     * Re-check an already discovered pairing port off the main thread before reusing it. The
     * message extras of the mutable reply PendingIntent are never trusted for host/port.
     */
    private fun confirmPairingPort(host: String, port: Int) {
        if (port !in 1..65535) return
        io.execute {
            val listening = isPortListening(port, host, 250)
            handler.post {
                if (!running || !watching || Adb.working || !listening) return@post
                if (Adb.pairingPort != port || Adb.pairingHost != host) return@post
                if (shownInput == (host to port)) return@post
                activeHost = host
                activePort = port
                shownInput = host to port
                nm()?.notify(ID, buildInputNotification())
            }
        }
    }

    private fun startSearch() {
        if (watching) return
        Adb.onPairingFound.add(onFound)
        watching = Adb.watchPairingPort(this)
        if (!watching) {
            Adb.onPairingFound.remove(onFound)
            handler.post {
                if (running) {
                    Toast.makeText(this, "Could not search for the pairing service. Check local-network permission and try again.", Toast.LENGTH_LONG).show()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun stopSearch() {
        if (!watching) return
        watching = false
        Adb.onPairingFound.remove(onFound)
        Adb.stopWatching(this)
    }

    private fun rescheduleTimeout() {
        handler.removeCallbacks(timeoutRunnable)
        handler.postDelayed(timeoutRunnable, TIMEOUT_MS)
    }

    private fun promoteForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ID, notification)
            }
        } catch (e: Throwable) {
            if (e is ForegroundServiceStartNotAllowedException) {
                nm()?.notify(ID, notification)
            }
        }
    }

    private fun finishPairing(ok: Boolean, msg: String) {
        running = false
        pairingInFlight = false
        activeHost = "127.0.0.1"
        activePort = 0
        shownInput = null
        stopSearch()
        handler.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_DETACH)

        val openGuide = !ok || !Prefs.onboarded
        val guideReady = ok && !Prefs.onboarded
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .putExtra("guide", openGuide)
                .putExtra("guide_ready", guideReady)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(if (ok) "Omadesk is ready" else "Pairing failed")
            .setContentText(msg)
            .setStyle(Notification.BigTextStyle().bigText(msg))
            .setContentIntent(open)
        if (ok) {
            b.setAutoCancel(true)
        } else {
            val retry = PendingIntent.getForegroundService(
                this,
                3,
                Intent(this, PairingService::class.java).setAction(ACTION_START),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            b.addAction(Notification.Action.Builder(null, "Try again", retry).build())
            b.setAutoCancel(true)
        }
        nm()?.notify(ID, b.build())
        stopSelf()
    }

    private fun stopAction(): Notification.Action {
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, PairingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(null, "Stop", stop).build()
    }

    private fun buildSearchingNotification(
        text: String = "Tap “Pair device with pairing code” in Wireless debugging.",
    ): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher)
        .setContentTitle("Searching for pairing service")
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .addAction(stopAction())
        .build()

    // No setOnlyAlertOnce(true) here so it pops up as a silent heads-up banner over the system dialog.
    private fun buildInputNotification(
        text: String = "Tap Enter pairing code and type the six digits.",
    ): Notification {
        val replyIntent = Intent(this, PairingService::class.java)
            .setAction(ACTION_REPLY)
        val reply = PendingIntent.getForegroundService(
            this,
            1,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val input = RemoteInput.Builder(KEY_CODE).setLabel("Six-digit pairing code").build()
        val replyAction = Notification.Action.Builder(null, "Enter pairing code", reply)
            .addRemoteInput(input)
            .build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Pairing service found")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .addAction(replyAction)
            .addAction(stopAction())
            .build()
    }

    private fun buildWorkingNotification(): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher)
        .setContentTitle("Pairing & setting up Omadesk…")
        .setContentText("This takes a few seconds.")
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()
}
