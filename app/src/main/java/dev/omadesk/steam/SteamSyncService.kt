package dev.omadesk.steam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

import dev.omadesk.MainActivity
import dev.omadesk.R

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Foreground service (type `dataSync`, non-exported) that keeps an in-flight Steam sign-in
 * (including QR polling and waiting for Steam Guard approval in the Steam app) or Workshop
 * download running while Omadesk is in the background. Android 15 blocks background network
 * access for ordinary apps, so without this service the connection drops as soon as the user
 * switches to Steam Mobile or leaves Settings.
 *
 * Started only from visible Settings when [SteamSync] enters an active phase and stopped as soon
 * as the operation ends, fails, is cancelled from the notification, or times out. The notification
 * carries a Cancel action and never contains credentials, codes, tokens or ticket data.
 */
class SteamSyncService : Service() {
    companion object {
        const val ACTION_START = "dev.omadesk.steam.action.START"
        const val ACTION_CANCEL = "dev.omadesk.steam.action.CANCEL"
        const val ACTION_STOP = "dev.omadesk.steam.action.STOP"

        private const val TAG = "OmadeskSteam"
        private const val CHANNEL = "steam_sync"
        private const val NOTIFICATION_ID = 44

        @Volatile
        var active: SteamSyncService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private var promoted = false
    private var timedOut = false
    private var lastText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        active = this
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action ?: ACTION_START) {
            ACTION_START -> {
                timedOut = false
                lastText = SteamFgs.currentText()
                promoteForeground()
            }
            ACTION_CANCEL -> {
                // The user pressed Cancel in the notification: stop the active sign-in/download
                // and let SteamSync move its state back accordingly (releasing the service).
                try {
                    SteamFgs.dispatchCancel()
                } catch (_: Throwable) {
                }
                stopForegroundSafely()
                stopSelf()
            }
            ACTION_STOP -> {
                stopForegroundSafely()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 14+/15 fallback timeout callback; dataSync FGS timeout uses the typed variant. */
    override fun onTimeout(startId: Int) {
        handleTimeout()
    }

    /**
     * Android 15 enforces a 6-hour limit for `dataSync` foreground services. Stop cleanly and
     * cancel the active Steam operation with a clear error instead of letting the system throw
     * a RemoteServiceException.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (active === this) active = null
        SteamFgs.onServiceDestroyed(this)
        super.onDestroy()
    }

    // ---- called by SteamFgs (may be posted to main) ----

    fun updateText(text: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (text == lastText) return
            lastText = text
            if (promoted) {
                try {
                    val nm = getSystemService(NotificationManager::class.java) ?: return
                    if (nm.areNotificationsEnabled()) {
                        nm.notify(NOTIFICATION_ID, buildNotification(text))
                    }
                } catch (_: Throwable) {
                }
            }
        } else {
            handler.post { updateText(text) }
        }
    }

    private fun handleTimeout() {
        if (timedOut) return
        timedOut = true
        try {
            SteamFgs.dispatchTimeout()
        } catch (_: Throwable) {
        }
        stopForegroundSafely()
        stopSelf()
    }

    // ---- notification ----

    private fun createNotificationChannel() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL, "Steam sync", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Keeps Steam sign-in and Workshop downloads running in the background"
                    setShowBadge(false)
                },
            )
        } catch (_: Throwable) {
        }
    }

    private fun promoteForeground() {
        val notification = buildNotification(lastText)
        try {
            if (promoted) {
                val nm = getSystemService(NotificationManager::class.java)
                if (nm != null && nm.areNotificationsEnabled()) {
                    nm.notify(NOTIFICATION_ID, notification)
                }
                return
            }
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            promoted = true
        } catch (t: Throwable) {
            Log.w(TAG, "steam: foreground promotion failed (${t.javaClass.simpleName})")
            stopSelf()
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
        val cancel = PendingIntent.getService(
            this,
            1,
            Intent(this, SteamSyncService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Omadesk Steam sync")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
            .build()
    }

    private fun stopForegroundSafely() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        promoted = false
    }
}

/**
 * Process-wide controller for [SteamSyncService]. Tracks whether the service was requested and
 * routes notification Cancel / Android 15 timeout callbacks back to live [SteamSync] instances.
 * No credentials or user data are passed through intents or this object.
 */
internal object SteamFgs {
    private const val DEFAULT_TEXT = "Keeping your Steam sync running…"

    private val lock = Any()
    private var started = false

    @Volatile
    private var text = DEFAULT_TEXT

    private val syncs = CopyOnWriteArrayList<SteamSync>()

    fun register(sync: SteamSync) {
        if (!syncs.contains(sync)) syncs.add(sync)
    }

    fun unregister(sync: SteamSync) {
        syncs.remove(sync)
    }

    fun currentText(): String = text

    /** Start (or update) the Steam foreground service. False if Android rejected the start. */
    fun start(ctx: Context, newText: String): Boolean {
        val app = ctx.applicationContext ?: ctx
        var running: SteamSyncService? = null
        var launch = false
        synchronized(lock) {
            text = newText
            val inst = SteamSyncService.active
            if (inst != null && started) {
                running = inst
            } else {
                started = true
                launch = true
            }
        }
        running?.let {
            it.updateText(newText)
            return true
        }
        if (!launch) return true
        return try {
            app.startForegroundService(
                Intent(app, SteamSyncService::class.java).setAction(SteamSyncService.ACTION_START),
            )
            true
        } catch (t: Throwable) {
            Log.w("OmadeskSteam", "steam: could not start foreground service (${t.javaClass.simpleName})")
            synchronized(lock) { started = false }
            false
        }
    }

    /** Stop the Steam foreground service when no Steam operation needs background network. */
    fun stop(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        val wasStarted = synchronized(lock) {
            val was = started
            started = false
            was
        }
        if (!wasStarted) return
        try {
            app.stopService(Intent(app, SteamSyncService::class.java))
        } catch (_: Throwable) {
        }
    }

    fun onServiceDestroyed(service: SteamSyncService) {
        synchronized(lock) {
            val current = SteamSyncService.active
            if (current == null || current === service) started = false
        }
    }

    /** Notification Cancel action. */
    fun dispatchCancel() {
        for (sync in syncs.toList()) {
            try {
                sync.cancelActiveOperation()
            } catch (_: Throwable) {
            }
        }
    }

    /** Android 15 dataSync foreground-service timeout. */
    fun dispatchTimeout() {
        for (sync in syncs.toList()) {
            try {
                sync.onForegroundTimeout()
            } catch (_: Throwable) {
            }
        }
    }
}
