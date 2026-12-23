package dev.omadesk.remote

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** A controller waiting for the host's explicit approval (SAS = short authentication string). */
data class RemotePendingRequest(
    val id: String,
    val name: String,
    val role: String,
    val sas: String,
    val transport: String,
)

/** A controller that has been approved and joined the session. */
data class RemoteClientInfo(
    val clientId: Int,
    val name: String,
    val role: String,
    val slot: Int?,
    val player: Int?,
    val rttMs: Int?,
    val transport: String,
)

/** UI-facing snapshot of Remote Play host state. Listener callbacks run on the main looper. */
data class RemoteHostState(
    val running: Boolean = false,
    val port: Int = RemotePrefs.DEFAULT_PORT,
    val lanUrl: String? = null,      // full LAN join link; null when no shareable Wi-Fi/LAN IP
    val tunnelUrl: String? = null,   // full internet-tunnel join link; null while unavailable
    val tunnelStatus: String = "",
    val sessionId: String? = null,
    val pending: List<RemotePendingRequest> = emptyList(),
    val clients: List<RemoteClientInfo> = emptyList(),
    val status: String = "",
    val error: String? = null,
    /** Join-link expiry (unix seconds); 0 while stopped. Additive for UI "expired" hints. */
    val expirySeconds: Long = 0L,
)

/**
 * Process-wide Remote Play host controller. [RemoteHostService] is the single owner of the
 * listening [RemoteServer]; UI code talks to it through this object from any thread.
 *
 * Link secrets live only inside the running server's link URL / QR; they are never persisted.
 */
object RemoteHost {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(RemoteHostState) -> Unit>()

    @Volatile private var current: RemoteHostState = RemoteHostState()

    @Volatile private var active: RemoteServer? = null

    @Volatile private var appContext: Context? = null

    fun state(): RemoteHostState = current

    fun addListener(l: (RemoteHostState) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (RemoteHostState) -> Unit) {
        listeners.remove(l)
    }

    /** Start the foreground host service. No-op while a server is already running. */
    fun startService(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (active != null) return
        val intent = Intent(app, RemoteHostService::class.java).setAction(RemoteHostService.ACTION_START)
        try {
            app.startForegroundService(intent)
        } catch (t: Throwable) {
            val port = RemotePrefs.port(app)
            publishState(
                RemoteHostState(
                    running = false,
                    port = port,
                    status = "",
                    error = "Could not start Remote Play.",
                ),
            )
        }
    }

    /** Stop the foreground host service (releases remote inputs and listeners). */
    fun stopService(context: Context) {
        val app = context.applicationContext
        appContext = app
        // Stopping Remote Play always turns the optional tunnel preference off, so a later
        // Start never surprises the user with an internet link they did not re-enable.
        RemotePrefs.setTunnelEnabled(app, false)
        val inst = RemoteHostService.activeInstance
        if (inst != null) {
            inst.requestStop()
        } else {
            val port = RemotePrefs.port(app)
            publishState(RemoteHostState(running = false, port = port))
        }
    }

    /** Approve the pending request with [requestId] (host UI must have confirmed its SAS). */
    fun approve(requestId: String) {
        active?.approve(requestId)
    }

    fun deny(requestId: String) {
        active?.deny(requestId)
    }

    /** Disconnect and neutralize the joined controller with [clientId]. */
    fun kick(clientId: Int) {
        active?.kick(clientId)
    }

    /** Rotate the session id and ticket; pending joins are dropped, joined players stay. */
    fun rotateLink() {
        active?.rotateTicket()
    }

    /** Disconnect everyone, neutralize all remote input and rotate the link; host keeps listening. */
    fun panic() {
        val server = active
        if (server != null) {
            server.panic()
        } else {
            RemoteInputRouter.stopAll()
        }
    }

    /**
     * Enable/disable the optional internet tunnel. The LAN server always runs while the host
     * service is active; tunnel changes are applied live or persisted for the next start.
     */
    fun setTunnelEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        appContext = app
        RemotePrefs.setTunnelEnabled(app, enabled)
        val inst = RemoteHostService.activeInstance
        if (inst != null) inst.requestTunnel(enabled)
    }

    /** Tunnel integration hook: publish/clear the public https origin and a short status line. */
    fun updateTunnelUrl(url: String?, status: String) {
        val server = active
        if (server != null) {
            server.updateTunnel(url, status)
        } else {
            publishState(current.copy(tunnelStatus = status.take(240)))
        }
    }

    // ---- internal bridge used by RemoteHostService ----

    internal fun attachServer(server: RemoteServer) {
        active = server
    }

    internal fun detachServer(server: RemoteServer) {
        if (active === server) active = null
    }

    internal fun publishState(newState: RemoteHostState) {
        val apply = Runnable {
            if (current == newState) return@Runnable
            current = newState
            for (l in listeners.toList()) {
                try {
                    l(newState)
                } catch (_: Throwable) {
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run() else main.post(apply)
    }
}
