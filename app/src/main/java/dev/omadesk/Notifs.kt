package dev.omadesk

import dev.omadesk.wm.*

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class Notif(
    val key: String, val pkg: String, val title: String, val text: String, val time: Long, val intent: PendingIntent?,
    val actions: List<Action> = emptyList(),
) {
    class Action(val title: String, val intent: PendingIntent)
}

/** The phone's notifications, mirrored for the monitor: a toast when one arrives and a list in quick settings. */
object Notifs {
    var list by mutableStateOf(listOf<Notif>())
        private set

    fun allowed(ctx: Context): Boolean = (Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: "")
        .split(':')
        .any { it.substringBefore('/') == ctx.packageName }

    internal fun put(n: Notif) { list = (listOf(n) + list.filter { it.key != n.key }).take(30) }
    internal fun drop(key: String) { list = list.filter { it.key != key } }
    internal fun replace(all: List<Notif>) { list = all.sortedByDescending { it.time }.take(30) }

    fun dismiss(n: Notif) {
        try { NotifService.instance?.cancelNotification(n.key) } catch (_: Exception) {}
        drop(n.key)
    }

    fun clear() {
        try { NotifService.instance?.cancelAllNotifications() } catch (_: Exception) {}
        list = emptyList()
    }

    /** Runs a notification's own PendingIntent on the given display. Returns false if it could not. */
    fun send(ctx: Context, pi: PendingIntent?, displayId: Int): Boolean {
        if (pi == null) return false
        return try {
            val opts = ActivityOptions.makeBasic()
            opts.launchDisplayId = displayId
            if (Build.VERSION.SDK_INT >= 34) {
                opts.pendingIntentBackgroundActivityStartMode = ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            val bundle = opts.toBundle()
            // On an external desktop display MIUI otherwise creates the task in freeform mode and tracks it.
            if (displayId != android.view.Display.DEFAULT_DISPLAY) {
                for ((key, value) in dev.omadesk.wm.LaunchPolicy.windowExtras()) bundle.putInt(key, value)
            }
            pi.send(ctx, 0, null, null, null, null, bundle)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Opens what the notification points at, on the given display. Returns false if it could not. */
    fun open(ctx: Context, n: Notif, displayId: Int): Boolean = send(ctx, n.intent, displayId)
}

class NotifService : NotificationListenerService() {
    companion object {
        @Volatile var instance: NotifService? = null
    }

    /**
     * A call notification: the telecom app's ringing or active call, which stays ongoing for the whole call.
     * The category is the reliable signal; some dialers leave it out, so ongoing dialer notifications count too.
     */
    private fun isCall(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification ?: return false
        if (n.category == Notification.CATEGORY_CALL) return true
        if (n.category == Notification.CATEGORY_MISSED_CALL) return false
        val p = sbn.packageName
        val dialer = p.contains("dialer") || p.contains("incall") || p.contains("telecom")
        return dialer && (sbn.isOngoing || n.fullScreenIntent != null)
    }

    private fun convert(sbn: StatusBarNotification, call: Boolean = false): Notif? {
        val n = sbn.notification ?: return null
        if (sbn.packageName == packageName) return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        // A ringing call is ongoing: the call banner takes it even though the notification list leaves it out.
        if (sbn.isOngoing && !call) return null
        val extras: android.os.Bundle? = n.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return null
        val actions = if (call) {
            n.actions?.mapNotNull { a ->
                val label = a.title?.toString()?.trim().orEmpty()
                val pi = a.actionIntent
                if (label.isEmpty() || pi == null) null else Notif.Action(label, pi)
            }.orEmpty()
        } else {
            emptyList()
        }
        return Notif(sbn.key, sbn.packageName, title, text, sbn.postTime, n.contentIntent, actions)
    }

    override fun onListenerConnected() {
        instance = this
        try {
            val active = activeNotifications
            Notifs.replace(active.mapNotNull { convert(it) })
            val desk = DeskService.instance?.desk
            val newest = active.filter { isCall(it) }.maxByOrNull { it.postTime }
            if (newest != null) convert(newest, call = true)?.let { desk?.showCall(it) } else desk?.hideCall()
        } catch (_: Exception) {}
    }

    override fun onListenerDisconnected() { instance = null }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            val desk = DeskService.instance?.desk
            // Calls first: they may be ongoing, which the notification list below leaves out.
            if (isCall(sbn)) convert(sbn, call = true)?.let { desk?.showCall(it) } else desk?.hideCall(sbn.key)
            val n = convert(sbn) ?: return
            val known = Notifs.list.any { it.key == n.key && it.title == n.title && it.text == n.text }
            Notifs.put(n)
            if (!known) desk?.showNotification(n)
        } catch (_: Throwable) {
            // A malformed platform notification must never crash the listener process.
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        try {
            Notifs.drop(sbn.key)
            DeskService.instance?.desk?.hideCall(sbn.key)
        } catch (_: Throwable) {
        }
    }
}
