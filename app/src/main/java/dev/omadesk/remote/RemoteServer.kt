package dev.omadesk.remote

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.util.Log

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.*
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText

import dev.omadesk.config.Prefs
import dev.omadesk.shell.ShellClient
import dev.omadesk.ui.Themes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

import org.json.JSONObject

import java.net.NetworkInterface
import java.net.URI
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Remote Play host server: HTTP static client + encrypted WebSocket control endpoint.
 *
 * The device is bound to `0.0.0.0:<port>` (LAN) behind an optional tunnel; every controller
 * completes the P-256/AES-GCM handshake in [RemoteCrypto], is placed in a host-approved pending
 * queue, and only then receives input-forwarding permission. No ticket, key or plaintext frame is
 * ever logged. Input is forwarded only through [RemoteInputRouter] (remote gamepad slots 1..7
 * and the existing virtual mouse).
 */
class RemoteServer(private val context: Context) {
    private val appContext: Context = context.applicationContext
    private val lock = Any()
    private val random = SecureRandom()
    private val cryptoLock = Any()

    @Volatile private var running: Boolean = false
    @Volatile private var port: Int = RemotePrefs.DEFAULT_PORT
    @Volatile private var lanIp: String? = null
    @Volatile private var lanEndpoint: String = ""
    @Volatile private var tunnelOrigin: String? = null
    @Volatile private var tunnelHost: String? = null
    @Volatile private var tunnelPort: Int? = null
    @Volatile private var tunnelStatus: String = ""
    @Volatile private var error: String? = null
    @Volatile private var assets: Map<String, ByteArray> = emptyMap()

    private var sessionId: String = ""
    private var ticket: String = ""
    private var expirySeconds: Long = 0L

    private var ktorServer: EmbeddedServer<*, *>? = null
    private var worker: ExecutorService? = null
    private var scheduler: ScheduledExecutorService? = null
    private var watchdog: ScheduledFuture<*>? = null

    private var nextConnId: Long = 1L
    private val conns = HashMap<Long, Conn>()
    private val pending = LinkedHashMap<String, PendingEntry>()
    private val clients = LinkedHashMap<Int, Conn>()
    private val connectionAttempts = ArrayDeque<Long>()
    private val ipConnectionAttempts = HashMap<String, ArrayDeque<Long>>()
    private var preAuthInflight: Int = 0
    private var lastLanCheckMs: Long = 0L
    private var lastRttPublishAt: Long = 0L
    private var rttPublishPending: Boolean = false
    private var snapshotSeq: Long = 0L

    /** Called after every observable host-state change; may run on any thread. */
    @Volatile
    var onStateChanged: ((RemoteServerSnapshot) -> Unit)? = null

    /**
     * Called (throttled to at most once per second) when a joined gamepad/pointer frame is
     * actually applied. Lets [RemoteHostService] keep wake/Wi-Fi locks only during real input;
     * client pings and view-only controllers never trigger it. May run on any thread.
     */
    @Volatile
    var onInputActivity: (() -> Unit)? = null

    private var lastInputNotifyAt: Long = 0L

    // Helper link recovery: a helper restart cancels every remote slot sender, so joined
    // players must be restarted once the new helper process is up (see reconcileHelperInputs).
    private val helperLinkUp: () -> Unit = { onHelperLinkUp() }
    private val helperLinkDown: () -> Unit = { onHelperLinkDown() }

    // ---- lifecycle ----

    /**
     * Start listening on `0.0.0.0:[port]`. Returns true when Ktor bound successfully; on failure
     * [RemoteServerSnapshot.error] explains why and the server stays stopped.
     */
    fun start(port: Int = RemotePrefs.DEFAULT_PORT): Boolean {
        var started = false
        synchronized(lock) {
            if (running) return true
            if (port !in RemotePrefs.MIN_PORT..RemotePrefs.MAX_PORT) {
                error = "Invalid port $port"
                running = false
                return false
            }
            this.port = port
            sessionId = RemoteCrypto.newTicketB64u()
            ticket = RemoteCrypto.newTicketB64u()
            expirySeconds = nowSec() + TICKET_TTL_SECONDS
            val detected = detectLanIp()
            lanIp = detected
            lanEndpoint = if (detected != null) "$detected:$port" else ""
            tunnelOrigin = null
            tunnelHost = null
            tunnelPort = null
            tunnelStatus = ""
            error = null
            pending.clear()
            clients.clear()
            conns.clear()
            connectionAttempts.clear()
            ipConnectionAttempts.clear()
            preAuthInflight = 0
            lastLanCheckMs = System.currentTimeMillis()
            lastRttPublishAt = 0L
            rttPublishPending = false
            lastInputNotifyAt = 0L
            assets = loadAssets()
            ensureExecutorsLocked()
            var srv: EmbeddedServer<*, *>? = null
            try {
                srv = createServer(port)
            } catch (t: Throwable) {
                error = startErrorMessage(t, port)
                clearLinkSecretsLocked()
                shutdownExecutorsLocked()
                Log.w(TAG, "remote: server create failed (${t.javaClass.simpleName})")
                return false
            }
            try {
                srv.start(wait = false)
            } catch (t: Throwable) {
                error = startErrorMessage(t, port)
                runCatching { srv?.stop(0L, 0L) }
                clearLinkSecretsLocked()
                shutdownExecutorsLocked()
                Log.w(TAG, "remote: server bind failed (${t.javaClass.simpleName})")
                return false
            }
            ktorServer = srv
            running = true
            watchdog = try {
                scheduler?.scheduleWithFixedDelay(::watchdogTick, 1000L, 1000L, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
                null
            }
            started = true
        }
        if (started) {
            ShellClient.onConnected.add(helperLinkUp)
            ShellClient.onDisconnected.add(helperLinkDown)
            publish()
        }
        return started
    }

    /** Stop listening, disconnect every controller, release remote inputs and stop executors. */
    fun stop() {
        ShellClient.onConnected.remove(helperLinkUp)
        ShellClient.onDisconnected.remove(helperLinkDown)
        var server: EmbeddedServer<*, *>? = null
        val targets = ArrayList<Conn>()
        var wasActive = false
        synchronized(lock) {
            wasActive = running || ktorServer != null
            running = false
            watchdog?.cancel(false)
            watchdog = null
            server = ktorServer
            ktorServer = null
            for (c in conns.values) targets.add(c)
            for (c in targets) detachConnLocked(c)
            pending.clear()
            clients.clear()
            conns.clear()
            connectionAttempts.clear()
            ipConnectionAttempts.clear()
            preAuthInflight = 0
            clearStateForStopLocked()
            if (!wasActive && targets.isEmpty()) {
                shutdownExecutorsLocked()
            }
        }
        if (!wasActive && targets.isEmpty()) {
            publish()
            return
        }
        RemoteInputRouter.stopAll()
        for (c in targets) {
            val json = JSONObject().put("type", "ended").put("message", "Host stopped Remote Play.").toString()
            enqueueControl(c, json, "Host stopped Remote Play.")
            enqueueClose(c, CloseReason(CLOSE_GOING_AWAY, "host stopped"))
        }
        if (targets.isNotEmpty()) runCatching { Thread.sleep(60L) }
        try {
            server?.stop(250L, 700L)
        } catch (_: Throwable) {
        }
        synchronized(lock) {
            shutdownExecutorsLocked()
        }
        publish()
    }

    // ---- helper link recovery ----

    private fun onHelperLinkDown() {
        try {
            RemoteInputRouter.onLinkLost()
        } catch (_: Throwable) {
        }
    }

    private fun onHelperLinkUp() {
        val exec = synchronized(lock) { if (running) worker else null } ?: return
        try {
            exec.execute { reconcileHelperInputs() }
        } catch (_: RejectedExecutionException) {
        }
    }

    /**
     * Restart every joined player's pad/pointer after the helper reattached. The helper's
     * per-slot start is idempotent; a client whose pad cannot be restored on a reachable
     * helper is disconnected with a clear error instead of silently staying dead.
     */
    private fun reconcileHelperInputs() {
        RemoteInputRouter.onLinkUp()
        val pads = ArrayList<Pair<Conn, RemoteInputRouter.SlotLease>>()
        var pointerClients = 0
        synchronized(lock) {
            if (!running) return
            for (c in clients.values) {
                if (c.state != ConnState.JOINED) continue
                when (c.role) {
                    "gamepad" -> c.slotLease?.let { pads.add(c to it) }
                    "pointer" -> pointerClients++
                }
            }
        }
        for ((c, lease) in pads) {
            if (c.detached) continue
            when (val outcome = RemoteInputRouter.restartSlot(lease)) {
                RemoteInputRouter.StartOutcome.Started,
                RemoteInputRouter.StartOutcome.Deferred,
                RemoteInputRouter.StartOutcome.Reassigned,
                -> {
                }
                is RemoteInputRouter.StartOutcome.Failed -> {
                    val stillJoined = synchronized(lock) {
                        c.state == ConnState.JOINED && c.slotLease === lease
                    }
                    // Only surface a real failure: if the helper flapped again, the next
                    // reconnect retries; if the slot moved on, its new owner handles it.
                    if (stillJoined && ShellClient.connected) {
                        disconnectWith(
                            c, "error",
                            "Remote input could not be restored after the window helper reconnected " +
                                "(${outcome.message}). Rejoin to continue.",
                            CLOSE_POLICY,
                        )
                    }
                }
            }
        }
        if (pointerClients > 0) RemoteInputRouter.ensurePointer()
    }

    /** Must be called while holding [lock]. Removes link/key material and tunnel state. */
    private fun clearLinkSecretsLocked() {
        sessionId = ""
        ticket = ""
        expirySeconds = 0L
    }

    /** Must be called while holding [lock]. */
    private fun clearStateForStopLocked() {
        clearLinkSecretsLocked()
        tunnelOrigin = null
        tunnelHost = null
        tunnelPort = null
        tunnelStatus = ""
        lanIp = null
        lanEndpoint = ""
        error = null
    }

    private fun ensureExecutorsLocked() {
        if (worker == null || worker?.isShutdown == true) {
            worker = Executors.newSingleThreadExecutor { r ->
                Thread(r, "omadesk-remote-approve").apply { isDaemon = true }
            }
        }
        if (scheduler == null || scheduler?.isShutdown == true) {
            scheduler = Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "omadesk-remote-watchdog").apply { isDaemon = true }
            }
        }
    }

    private fun shutdownExecutorsLocked() {
        watchdog?.cancel(false)
        watchdog = null
        scheduler?.shutdownNow()
        scheduler = null
        worker?.shutdownNow()
        worker = null
    }

    private fun createServer(bindPort: Int): EmbeddedServer<*, *> =
        embeddedServer(CIO, port = bindPort, host = "0.0.0.0") {
            install(WebSockets) {
                maxFrameSize = RemoteCrypto.MAX_FRAME_BYTES.toLong()
                masking = false
                pingPeriodMillis = 15_000L
                timeoutMillis = 30_000L
            }
            configureRoutes()
        }

    private fun Application.configureRoutes() {
        routing {
            guardedGet("/") { call -> serveAsset(call, "index.html", "text/html") }
            guardedGet("/join") { call -> serveAsset(call, "index.html", "text/html") }
            guardedGet("/app.js") { call -> serveAsset(call, "app.js", "application/javascript") }
            guardedGet("/vendor.js") { call -> serveAsset(call, "vendor.js", "application/javascript") }
            guardedGet("/style.css") { call -> serveAsset(call, "style.css", "text/css") }
            guardedGet("/theme.css") { call ->
                // Follow the app's active Omadesk theme (including Dynamic/light themes). Colours
                // only; no ticket/session data. no-store means theme changes apply on the next poll.
                val theme = try {
                    Themes.byId(Prefs.themeName, appContext)
                } catch (_: Throwable) {
                    Themes.byId(Themes.FALLBACK, appContext)
                }
                call.respondText(RemoteThemeCss.build(theme), ContentType.parse("text/css"), HttpStatusCode.OK)
            }
            guardedGet("/icon.svg") { call -> serveAsset(call, "icon.svg", "image/svg+xml") }
            guardedGet("/health") { call ->
                val health = JSONObject()
                health.put("name", "Omadesk Remote")
                health.put("version", 1)
                synchronized(lock) {
                    health.put("players", clients.size)
                    health.put("sessionOpen", running && ticket.isNotEmpty() && nowSec() <= expirySeconds)
                }
                call.respondText(health.toString(), ContentType.parse("application/json"), HttpStatusCode.OK)
            }
            guardedHead("/health") { call ->
                call.respond(HttpStatusCode.OK)
            }
            // Ktor's WebSocket route rejects a plain non-upgrade GET /ws itself.
            webSocket("/ws") {
                handleWebSocket(this)
            }
            // Anything outside the whitelist (including traversal-looking paths) is a plain 404.
            route("/{path...}") {
                handle {
                    applySecurityHeaders(call)
                    val head = call.request.httpMethod == HttpMethod.Head
                    if (!checkHttpAccess(call)) {
                        if (head) call.respond(HttpStatusCode.Forbidden)
                        else call.respondText("Forbidden", ContentType.parse("text/plain"), HttpStatusCode.Forbidden)
                    } else if (call.request.httpMethod == HttpMethod.Get) {
                        call.respondText("Not found", ContentType.parse("text/plain"), HttpStatusCode.NotFound)
                    } else if (head) {
                        // Never send a response body to HEAD (HTTP parsers reject stray bytes).
                        call.respond(HttpStatusCode.MethodNotAllowed)
                    } else {
                        call.respondText("Method Not Allowed", ContentType.parse("text/plain"), HttpStatusCode.MethodNotAllowed)
                    }
                }
            }
        }
    }

    private fun Route.guardedGet(path: String, handler: suspend (ApplicationCall) -> Unit) {
        get(path) {
            applySecurityHeaders(call)
            if (!checkHttpAccess(call)) {
                call.respondText("Forbidden", ContentType.parse("text/plain"), HttpStatusCode.Forbidden)
                return@get
            }
            handler(call)
        }
    }

    private fun Route.guardedHead(path: String, handler: suspend (ApplicationCall) -> Unit) {
        head(path) {
            applySecurityHeaders(call)
            if (!checkHttpAccess(call)) {
                call.respond(HttpStatusCode.Forbidden)
                return@head
            }
            handler(call)
        }
    }

    private fun applySecurityHeaders(call: ApplicationCall) {
        val h = call.response.headers
        h.append(HttpHeaders.CacheControl, "no-store")
        h.append("X-Content-Type-Options", "nosniff")
        h.append("Referrer-Policy", "no-referrer")
        h.append("X-Frame-Options", "DENY")
        h.append("Content-Security-Policy", CSP_VALUE)
    }

    private fun checkHttpAccess(call: ApplicationCall): Boolean {
        val headers = call.request.headers
        val parsed = parseHostHeader(headers[HttpHeaders.Host]) ?: return false
        val th = tunnelHost
        val tp = tunnelPort
        if (!isAllowedHost(parsed.host, th)) return false
        return isAllowedOrigin(headers[HttpHeaders.Origin], parsed, th, tp)
    }

    private suspend fun serveAsset(call: ApplicationCall, name: String, contentType: String) {
        val bytes = assets[name]
        if (bytes == null) {
            call.respondText("Not found", ContentType.parse("text/plain"), HttpStatusCode.NotFound)
            return
        }
        call.respondBytes(bytes, ContentType.parse(contentType), HttpStatusCode.OK)
    }

    private fun loadAssets(): Map<String, ByteArray> {
        val map = HashMap<String, ByteArray>()
        for (name in ASSET_FILES) {
            try {
                val bytes = appContext.assets.open("remote/$name").use { it.readBytes() }
                if (bytes.size <= MAX_ASSET_BYTES) map[name] = bytes
            } catch (_: Throwable) {
                // Missing optional assets are simply 404; no path is ever constructed from a request.
            }
        }
        return map
    }

    // ---- snapshot / host controls ----

    fun snapshot(): RemoteServerSnapshot {
        synchronized(lock) {
            val seq = ++snapshotSeq
            val pendingList = pending.values.map {
                RemotePendingRequest(
                    id = it.requestId, name = it.name, role = it.role, sas = it.sas, transport = it.transport,
                )
            }
            val clientList = clients.values.sortedBy { it.clientId }.map { c ->
                RemoteClientInfo(
                    clientId = c.clientId,
                    name = c.name,
                    role = c.role,
                    slot = if (c.role == "gamepad") c.slot else null,
                    player = if (c.role == "gamepad") c.slot + 1 else null,
                    rttMs = c.rttMs,
                    transport = c.transport,
                )
            }
            val active = running
            val endpoint = if (active && isShareableLanIp(lanIp) && lanEndpoint.isNotBlank()) lanEndpoint else null
            val info = if (active && sessionId.isNotEmpty() && ticket.isNotEmpty()) {
                RemoteJoinInfo(
                    version = RemoteLink.VERSION,
                    sessionId = sessionId,
                    ticket = ticket,
                    expirySeconds = expirySeconds,
                    lan = endpoint,
                    tunnel = tunnelOrigin,
                )
            } else {
                null
            }
            val lanLink = if (info != null && endpoint != null) RemoteLink.buildLanLink(endpoint, info) else null
            val tunnelLink = if (info != null && tunnelOrigin != null) RemoteLink.buildTunnelLink(tunnelOrigin, info) else null
            return RemoteServerSnapshot(
                running = active,
                port = port,
                lanEndpoint = endpoint ?: "",
                joinInfo = info,
                lanLink = lanLink,
                tunnelOrigin = tunnelOrigin,
                tunnelLink = tunnelLink,
                tunnelStatus = tunnelStatus,
                sessionId = if (active) sessionId else null,
                expirySeconds = if (active) expirySeconds else 0L,
                pending = pendingList,
                clients = clientList,
                error = error,
                seq = seq,
            )
        }
    }

    /**
     * Approve a pending join request. Gamepad joins start their helper uinput slot on a worker
     * thread (this method returns immediately after reserving the request).
     */
    fun approve(requestId: String): Boolean {
        var target: Conn? = null
        var clientId = 0
        var slot = 0
        var role = ""
        var lease: RemoteInputRouter.SlotLease? = null
        var rejectConn: Conn? = null
        var rejectMessage = ""
        synchronized(lock) {
            val entry = pending[requestId] ?: return false
            if (entry.conn.state != ConnState.PENDING) return false
            pending.remove(requestId)
            entry.conn.pendingId = null
            val now = System.currentTimeMillis()
            if (now - entry.createdAt > PENDING_TIMEOUT_MS) {
                rejectConn = entry.conn
                rejectMessage = "Host did not respond in time."
            } else {
                val usedIds = HashSet<Int>()
                usedIds.addAll(clients.keys)
                for (c in conns.values) {
                    if (c.state == ConnState.APPROVING && c.reservedClientId > 0) usedIds.add(c.reservedClientId)
                }
                val freeId = (1..MAX_CLIENTS).firstOrNull { it !in usedIds }
                var freeSlot = 0
                if (entry.role == "gamepad") {
                    val usedSlots = HashSet<Int>()
                    for (c in conns.values) {
                        if (c.state == ConnState.JOINED && c.role == "gamepad") usedSlots.add(c.slot)
                        if (c.state == ConnState.APPROVING && c.reservedSlot > 0) usedSlots.add(c.reservedSlot)
                    }
                    freeSlot = (1..MAX_GAMEPAD_SLOTS).firstOrNull { it !in usedSlots } ?: 0
                }
                if (freeId == null) {
                    rejectConn = entry.conn
                    rejectMessage = "The host is full."
                } else if (entry.role == "gamepad" && freeSlot == 0) {
                    rejectConn = entry.conn
                    rejectMessage = "No free player slot."
                } else {
                    entry.conn.state = ConnState.APPROVING
                    entry.conn.reservedClientId = freeId
                    entry.conn.reservedSlot = freeSlot
                    if (entry.role == "gamepad") {
                        // Ownership token: stale teardown from this request can never stop a
                        // pad that a later client is assigned to the same slot.
                        lease = RemoteInputRouter.newLease(freeSlot)
                        entry.conn.slotLease = lease
                    }
                    target = entry.conn
                    clientId = freeId
                    slot = freeSlot
                    role = entry.role
                }
            }
        }
        rejectConn?.let { c ->
            disconnectWith(c, "error", rejectMessage, CLOSE_POLICY)
            return false
        }
        val c = target ?: return false
        publish()
        val exec = try {
            synchronized(lock) { worker }
        } catch (_: Throwable) {
            null
        }
        if (exec == null) {
            disconnectWith(c, "error", "Host is stopping.", CLOSE_POLICY)
            return false
        }
        try {
            exec.execute {
                runApproval(c, clientId, slot, role, lease)
            }
        } catch (_: RejectedExecutionException) {
            disconnectWith(c, "error", "Host is stopping.", CLOSE_POLICY)
            return false
        }
        return true
    }

    private fun runApproval(
        c: Conn, clientId: Int, slot: Int, role: String, lease: RemoteInputRouter.SlotLease?,
    ) {
        try {
            if (role == "gamepad") {
                if (lease == null) {
                    disconnectWith(c, "error", "Could not start the remote gamepad.", CLOSE_POLICY)
                    return
                }
                when (val outcome = RemoteInputRouter.startSlot(lease)) {
                    RemoteInputRouter.StartOutcome.Started -> {
                    }
                    RemoteInputRouter.StartOutcome.Deferred ->
                        disconnectWith(c, "error", "The window helper connection changed. Try again.", CLOSE_POLICY)
                    RemoteInputRouter.StartOutcome.Reassigned ->
                        disconnectWith(
                            c, "error",
                            if (RemoteInputRouter.isLeaseCurrent(lease)) {
                                "The window helper connection changed. Try again."
                            } else {
                                "That player slot was reassigned."
                            },
                            CLOSE_POLICY,
                        )
                    is RemoteInputRouter.StartOutcome.Failed ->
                        disconnectWith(c, "error", outcome.message, CLOSE_POLICY)
                }
                if (c.detached || synchronized(lock) { c.state != ConnState.APPROVING }) return
            } else if (role == "pointer") {
                RemoteInputRouter.ensurePointer()
            }
            var attached = false
            var token = ""
            synchronized(lock) {
                if (c.state == ConnState.APPROVING && !c.detached && conns[c.id] === c) {
                    token = randomToken(16)
                    c.clientId = clientId
                    c.slot = if (role == "gamepad") slot else -1
                    c.reservedClientId = 0
                    c.reservedSlot = 0
                    c.role = role
                    c.joinedAt = System.currentTimeMillis()
                    c.lastMsgAt = c.joinedAt
                    c.neutralized = false
                    c.lastSeq = -1
                    c.resumeToken = token
                    c.rttMs = null
                    c.state = ConnState.JOINED
                    clients[clientId] = c
                    c.pendingId = null
                    attached = true
                }
            }
            if (!attached) {
                // The connection was kicked/rotated/stopped while the helper slot was starting;
                // the lease stop is ownership-checked, so it cannot hit a newer client's pad.
                lease?.let { RemoteInputRouter.stopSlot(it) }
                publish()
                return
            }
            val joined = JSONObject()
                .put("type", "joined")
                .put("clientId", clientId)
                .put("slot", if (role == "gamepad") slot else 0xFF)
                .put("player", if (role == "gamepad") slot + 1 else 0)
                .put("role", role)
                .put("resumeToken", token)
                .put("tickHz", 30)
                .put("hostName", HOST_NAME)
                .toString()
            if (!enqueueEncrypted(c, joined)) {
                disconnectWith(c, "error", "Connection lost.", CLOSE_POLICY)
                return
            }
            publish()
        } catch (_: Throwable) {
            disconnectWith(c, "error", "Host could not approve the join.", CLOSE_POLICY)
        }
    }

    /** Deny a pending join request; the client receives an encrypted error and close 4003. */
    fun deny(requestId: String): Boolean {
        var conn: Conn? = null
        synchronized(lock) {
            val entry = pending.remove(requestId) ?: return false
            entry.conn.pendingId = null
            conn = entry.conn
        }
        val target = conn ?: return false
        disconnectWith(target, "error", "Host denied the join.", CLOSE_POLICY)
        return true
    }

    /** Disconnect a connected controller by its [clientId]. */
    fun kick(clientId: Int): Boolean {
        val conn = synchronized(lock) {
            val c = clients[clientId]
            if (c != null && c.state == ConnState.JOINED) c else null
        } ?: return false
        disconnectWith(conn, "kicked", "You were removed by the host.", CLOSE_POLICY)
        return true
    }

    /**
     * Rotate to a fresh session id + ticket (12 h). Pending/handshaking connections are closed;
     * controllers that already joined keep their derived session keys and connection.
     */
    fun rotateTicket() {
        val preJoin = ArrayList<Conn>()
        val released = ArrayList<DetachResult>()
        synchronized(lock) {
            if (!running) return
            sessionId = RemoteCrypto.newTicketB64u()
            ticket = RemoteCrypto.newTicketB64u()
            expirySeconds = nowSec() + TICKET_TTL_SECONDS
            error = null
            for (c in conns.values) {
                if (c.state != ConnState.JOINED) preJoin.add(c)
            }
            for (c in preJoin) released.add(detachConnLocked(c))
        }
        for (r in released) r.slotLease?.let { RemoteInputRouter.stopSlot(it) }
        for (c in preJoin) {
            val json = JSONObject().put("type", "error").put("message", "Host refreshed the link.").toString()
            if (c.crypto.isReady()) enqueueEncrypted(c, json) else enqueueRaw(c, json)
            enqueueClose(c, CloseReason(CLOSE_POLICY, "link rotated"))
        }
        publish()
    }

    /**
     * Panic: disconnect every controller (encrypted `ended`), neutralize/stop all remote inputs,
     * rotate the link and keep listening with the new link.
     */
    fun panic() {
        val targets = ArrayList<Pair<Conn, Boolean>>()
        synchronized(lock) {
            if (!running) {
                // Even a half-started host must not leave a pad or pointer held.
            } else {
                for (c in conns.values) targets.add(c to (c.state == ConnState.JOINED))
                for ((c, _) in targets) detachConnLocked(c)
                sessionId = RemoteCrypto.newTicketB64u()
                ticket = RemoteCrypto.newTicketB64u()
                expirySeconds = nowSec() + TICKET_TTL_SECONDS
                error = null
            }
        }
        RemoteInputRouter.stopAll()
        for ((c, wasJoined) in targets) {
            val json = JSONObject()
                .put("type", if (wasJoined) "ended" else "error")
                .put("message", "The host ended the session.")
                .toString()
            if (c.crypto.isReady()) enqueueEncrypted(c, json) else enqueueRaw(c, json)
            enqueueClose(c, CloseReason(CLOSE_POLICY, "ended"))
        }
        publish()
    }

    // ---- tunnel endpoint ----

    /** Update the optional tunnel origin and/or status; null/blank clears the tunnel link. */
    fun updateTunnel(url: String?, status: String) {
        val normalized = normalizeTunnelOrigin(url)
        var changed = false
        synchronized(lock) {
            val st = status.trim().take(MAX_STATUS_CHARS)
            val origin = normalized?.origin
            val host = normalized?.host
            val port = normalized?.port
            if (origin != tunnelOrigin || host != tunnelHost || port != tunnelPort) {
                tunnelOrigin = origin
                tunnelHost = host
                tunnelPort = port
                changed = true
            }
            if (st != tunnelStatus) {
                tunnelStatus = st
                changed = true
            }
        }
        if (changed) publish()
    }

    fun setTunnelUrl(url: String?) {
        val st = synchronized(lock) { tunnelStatus }
        updateTunnel(url, st)
    }

    fun setTunnelStatus(status: String) {
        val current = synchronized(lock) { tunnelOrigin }
        updateTunnel(current, status)
    }

    private data class TunnelEndpoint(val origin: String, val host: String, val port: Int)

    private fun normalizeTunnelOrigin(raw: String?): TunnelEndpoint? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val candidate = trimmed.trimEnd('/')
        if (candidate.length !in 9..255 || !candidate.startsWith("https://")) return null
        return try {
            val uri = URI(candidate)
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            val path = uri.rawPath
            if (!path.isNullOrEmpty()) return null
            val host = uri.host?.lowercase()?.removeSurrounding("[", "]") ?: return null
            if (host.isEmpty() || host.length > 253) return null
            val p = uri.port
            if (p == 0 || p > 65535) return null
            // Reject anything outside the strict authority charset accepted by RemoteLink.
            val authority = candidate.substring(8)
            if (authority.any { !(it.isLetterOrDigit() || it == '.' || it == '-' || it == ':' || it == '[' || it == ']') }) {
                return null
            }
            TunnelEndpoint(candidate, host, if (p < 0) 443 else p)
        } catch (_: Throwable) {
            null
        }
    }

    // ---- rumble ----

    /** Forward helper force-feedback (0..100) for remote pad [slot] to its controller (<=20 Hz). */
    fun sendRumble(slot: Int, strong: Int, weak: Int) {
        if (slot !in 1..MAX_GAMEPAD_SLOTS) return
        val s = strong.coerceIn(0, 100) / 100.0
        val w = weak.coerceIn(0, 100) / 100.0
        val now = System.currentTimeMillis()
        val targets = ArrayList<Conn>()
        synchronized(lock) {
            for (c in clients.values) {
                if (c.state != ConnState.JOINED || c.role != "gamepad" || c.slot != slot) continue
                if (now - c.lastRumbleSentAt < RUMBLE_MIN_INTERVAL_MS) continue
                c.lastRumbleSentAt = now
                targets.add(c)
            }
        }
        if (targets.isEmpty()) return
        val json = JSONObject().put("type", "rumble").put("strong", s).put("weak", w).toString()
        for (c in targets) enqueueEncrypted(c, json, dropIfFull = true)
    }

    // ---- websocket ----

    private suspend fun handleWebSocket(session: DefaultWebSocketServerSession) {
        val headers = session.call.request.headers
        val hostHeader = headers[HttpHeaders.Host]
        val originHeader = headers[HttpHeaders.Origin]
        val parsedHost = parseHostHeader(hostHeader)
        val tunnelH = tunnelHost
        val tunnelP = tunnelPort
        val transport = if (parsedHost != null && tunnelH != null && parsedHost.host == tunnelH) "tunnel" else "lan"
        if (parsedHost == null || !isAllowedHost(parsedHost.host, tunnelH) ||
            !isAllowedOrigin(originHeader, parsedHost, tunnelH, tunnelP)
        ) {
            runCatching { withTimeoutOrNull(600L) { session.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "forbidden")) } }
            return
        }
        // Admission (global + per-source-IP rate limits + concurrency caps) happens before
        // any P-256 key generation so rejected peers cannot spend host CPU on crypto.
        val remoteIp = remoteAddressOf(session)
        val loopbackSource = isLoopbackSource(remoteIp)
        val loopbackHost = parsedHost.host == "localhost" || parsedHost.host == "127.0.0.1"
        // Tunnel traffic also arrives from 127.0.0.1, so only a genuine loopback Host
        // (adb forward / local testing) may skip the per-source bucket. Tunnel visitors
        // share one tunnel-host bucket instead of bypassing admission entirely.
        val admissionBucket: String? = when {
            loopbackSource && loopbackHost -> null
            loopbackSource && transport == "tunnel" -> TUNNEL_ADMISSION_BUCKET
            else -> remoteIp
        }
        val bucketLimit = if (admissionBucket == TUNNEL_ADMISSION_BUCKET) {
            TUNNEL_MAX_NEW_CONNECTIONS_PER_MINUTE
        } else {
            IP_MAX_NEW_CONNECTIONS_PER_MINUTE
        }
        var connId = -1L
        synchronized(lock) {
            val now = System.currentTimeMillis()
            while (connectionAttempts.isNotEmpty() && now - connectionAttempts.first() > RATE_WINDOW_MS) {
                connectionAttempts.removeFirst()
            }
            if (ipConnectionAttempts.size > MAX_TRACKED_SOURCE_IPS) {
                val it = ipConnectionAttempts.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    val q = e.value
                    while (q.isNotEmpty() && now - q.first() > RATE_WINDOW_MS) q.removeFirst()
                    if (q.isEmpty()) it.remove()
                }
            }
            var ipAllowed = true
            if (admissionBucket != null) {
                val q = ipConnectionAttempts.getOrPut(admissionBucket) { ArrayDeque() }
                while (q.isNotEmpty() && now - q.first() > RATE_WINDOW_MS) q.removeFirst()
                if (q.isEmpty()) ipConnectionAttempts.remove(admissionBucket)
                ipAllowed = (ipConnectionAttempts[admissionBucket]?.size ?: 0) < bucketLimit
            }
            val preAuth = conns.values.count {
                it.state == ConnState.HANDSHAKE || it.state == ConnState.CHALLENGE
            } + preAuthInflight
            if (running && conns.size + preAuthInflight < MAX_OPEN_SOCKETS &&
                connectionAttempts.size < MAX_NEW_CONNECTIONS_PER_MINUTE &&
                preAuth < MAX_PREAUTH && ipAllowed
            ) {
                connectionAttempts.addLast(now)
                if (admissionBucket != null) {
                    ipConnectionAttempts.getOrPut(admissionBucket) { ArrayDeque() }.addLast(now)
                }
                preAuthInflight++
                connId = nextConnId++
            }
        }
        if (connId < 0L) {
            runCatching { withTimeoutOrNull(300L) { session.close(CloseReason(1013.toShort(), "busy")) } }
            return
        }
        val crypto = try {
            RemoteCrypto.newSession()
        } catch (_: Throwable) {
            synchronized(lock) {
                if (preAuthInflight > 0) preAuthInflight--
            }
            runCatching { withTimeoutOrNull(300L) { session.close(CloseReason(CloseReason.Codes.INTERNAL_ERROR, "crypto")) } }
            return
        }
        val conn = Conn(connId, session, crypto, transport)
        synchronized(lock) {
            if (preAuthInflight > 0) preAuthInflight--
            conns[connId] = conn
        }
        coroutineScope {
            val writer = launch { writerLoop(session, conn) }
            try {
                awaitHandshake(conn)
                if (conn.state == ConnState.PENDING || conn.state == ConnState.APPROVING || conn.state == ConnState.JOINED) {
                    readLoop(conn)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            } finally {
                if (!conn.detached) detachConn(conn, notify = true)
                // A pointer frame can re-register this client's held buttons after a
                // concurrent detach; the read loop is finished now, so release them for good.
                RemoteInputRouter.releasePointer(conn.id)
                conn.outbox.close()
                runCatching { withTimeoutOrNull(400L) { writer.join() } }
                runCatching { withTimeoutOrNull(300L) { session.close() } }
            }
        }
    }

    private suspend fun writerLoop(session: DefaultWebSocketServerSession, conn: Conn) {
        try {
            for (msg in conn.outbox) {
                when (msg) {
                    is OutMsg.Close -> {
                        runCatching { withTimeoutOrNull(800L) { session.close(msg.reason) } }
                        return
                    }
                    is OutMsg.RawText -> {
                        try {
                            withTimeoutOrNull(SEND_TIMEOUT_MS) { session.send(Frame.Text(msg.text)) } ?: return
                        } catch (_: Throwable) {
                            return
                        }
                    }
                    is OutMsg.EncJson -> {
                        val encrypted = try {
                            synchronized(conn.cryptoLock) { conn.crypto.encryptJson(msg.json) }
                        } catch (_: Throwable) {
                            null
                        } ?: continue
                        try {
                            withTimeoutOrNull(SEND_TIMEOUT_MS) { session.send(Frame.Binary(true, encrypted)) } ?: return
                        } catch (_: Throwable) {
                            return
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
        } catch (_: Throwable) {
        } finally {
            if (!conn.detached) {
                detachConn(conn, notify = true)
                runCatching { session.close() }
            }
        }
    }

    private suspend fun awaitHandshake(conn: Conn) {
        val first = withTimeoutOrNull(HELLO_TIMEOUT_MS) { readMessage(conn.session) }
        if (first == null) {
            rejectRaw(conn, "Timed out waiting for hello.")
            return
        }
        if (first !is Incoming.Text) {
            rejectRaw(conn, "Expected hello.")
            return
        }
        if (first.text.length > 2048) {
            rejectRaw(conn, "Expected hello.")
            return
        }
        val hello = try {
            JSONObject(first.text)
        } catch (_: Throwable) {
            rejectRaw(conn, "Expected hello.")
            return
        }
        if (hello.opt("type") != "hello") {
            rejectRaw(conn, "Expected hello.")
            return
        }
        val version = numberToLong(hello.opt("v"))
        if (version != 1L) {
            rejectRaw(conn, "Unsupported protocol version.")
            return
        }
        val helloSession = hello.opt("session") as? String
        val helloPub = hello.opt("pub") as? String
        if (helloSession == null || helloPub == null || helloPub.length !in 16..1024) {
            rejectRaw(conn, "Invalid hello.")
            return
        }
        val sessionAndTicket = synchronized(lock) {
            if (!running || ticket.isEmpty() || nowSec() > expirySeconds || sessionId != helloSession) {
                null
            } else {
                sessionId to ticket
            }
        }
        if (sessionAndTicket == null) {
            rejectRaw(conn, "This link is no longer valid.")
            return
        }
        val accepted = try {
            conn.crypto.acceptPeer(helloPub, sessionAndTicket.second, sessionAndTicket.first)
        } catch (_: Throwable) {
            false
        }
        if (!accepted) {
            rejectRaw(conn, "Could not establish encryption.")
            return
        }
        val stillCurrent = synchronized(lock) {
            if (conn.state != ConnState.HANDSHAKE || conn.detached || !running || sessionId != sessionAndTicket.first) {
                false
            } else {
                conn.sessionIdUsed = sessionAndTicket.first
                conn.state = ConnState.CHALLENGE
                true
            }
        }
        if (!stillCurrent) {
            rejectRaw(conn, "This link is no longer valid.")
            return
        }
        val challenge = JSONObject()
            .put("type", "challenge")
            .put("v", 1)
            .put("session", sessionAndTicket.first)
            .put("pub", conn.crypto.publicKeyB64u)
            .put("name", HOST_NAME)
            .toString()
        enqueueRaw(conn, challenge)

        val joinFrame = withTimeoutOrNull(JOIN_TIMEOUT_MS) { readMessage(conn.session) }
        if (joinFrame == null) {
            if (conn.crypto.isReady()) disconnectWith(conn, "error", "Timed out waiting for join.", CLOSE_POLICY)
            else rejectRaw(conn, "Timed out waiting for join.")
            return
        }
        if (joinFrame !is Incoming.Binary) {
            disconnectWith(conn, "error", "Expected an encrypted join request.", CLOSE_POLICY)
            return
        }
        handleJoin(conn, joinFrame.bytes)
    }

    private fun handleJoin(conn: Conn, frame: ByteArray) {
        val plain = decryptFrame(conn, frame)
        if (plain == null) {
            closeAuthFailure(conn)
            return
        }
        val obj = try {
            JSONObject(plain)
        } catch (_: Throwable) {
            disconnectWith(conn, "error", "Expected a join request.", CLOSE_POLICY)
            return
        }
        if (obj.opt("type") != "join") {
            disconnectWith(conn, "error", "Expected a join request.", CLOSE_POLICY)
            return
        }
        val rawName = obj.opt("name")
        if (rawName != null && rawName !is String) {
            disconnectWith(conn, "error", "Invalid name.", CLOSE_POLICY)
            return
        }
        val name = RemoteLink.sanitizeDisplayName(rawName as? String)
        val roleRaw = obj.opt("role") as? String
        val role = roleRaw?.lowercase()
        if (role == null || role !in ALLOWED_ROLES) {
            disconnectWith(conn, "error", "That controller role is not supported.", CLOSE_POLICY)
            return
        }
        val resumeRaw = obj.opt("resumeToken")
        if (resumeRaw != null && (resumeRaw !is String || resumeRaw.length > 64)) {
            disconnectWith(conn, "error", "Invalid join request.", CLOSE_POLICY)
            return
        }
        // Resume tokens still require a fresh host approval in this MVP; a new one is issued on join.
        val requestId = randomToken(12)
        val sas = conn.crypto.sas ?: ""
        var rejectReason: String? = null
        synchronized(lock) {
            if (conn.state != ConnState.CHALLENGE || conn.detached || !running ||
                conn.sessionIdUsed.isEmpty() || sessionId != conn.sessionIdUsed
            ) {
                rejectReason = "This link is no longer valid."
            } else if (pending.size >= MAX_PENDING) {
                rejectReason = "Too many pending requests."
            } else if (clients.size >= MAX_CLIENTS) {
                rejectReason = "The host is full."
            } else {
                val now = System.currentTimeMillis()
                val entry = PendingEntry(requestId, conn, name, role, sas, conn.transport, now)
                conn.state = ConnState.PENDING
                conn.pendingId = requestId
                conn.name = name
                conn.role = role
                conn.lastMsgAt = now
                pending[requestId] = entry
            }
        }
        val rejected = rejectReason
        if (rejected != null) {
            disconnectWith(conn, "error", rejected, CLOSE_POLICY)
            return
        }
        val pendingJson = JSONObject()
            .put("type", "pending")
            .put("sas", sas)
            .put("hostName", HOST_NAME)
            .toString()
        if (!enqueueEncrypted(conn, pendingJson)) {
            detachConn(conn, notify = true)
            return
        }
        publish()
    }

    private suspend fun readLoop(conn: Conn) {
        while (!conn.detached) {
            val msg = readMessage(conn.session) ?: break
            if (msg is Incoming.Binary) {
                handleEncryptedFrame(conn, msg.bytes)
            }
            // Text frames after the challenge are not part of the encrypted protocol: drop them.
        }
    }

    private suspend fun readMessage(session: DefaultWebSocketServerSession): Incoming? {
        while (true) {
            val frame = try {
                session.incoming.receiveCatching().getOrNull()
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (_: Throwable) {
                null
            } ?: return null
            when (frame) {
                is Frame.Close -> return null
                is Frame.Text -> {
                    val text = try {
                        frame.readText()
                    } catch (_: Throwable) {
                        return null
                    }
                    if (text.length > RemoteCrypto.MAX_FRAME_BYTES) return null
                    return Incoming.Text(text)
                }
                is Frame.Binary -> {
                    val bytes = try {
                        frame.readBytes()
                    } catch (_: Throwable) {
                        return null
                    }
                    if (bytes.size > RemoteCrypto.MAX_FRAME_BYTES) return null
                    return Incoming.Binary(bytes)
                }
                else -> {
                    // Ping/Pong frames are handled by the engine; ignore anything else.
                }
            }
        }
    }

    private fun handleEncryptedFrame(conn: Conn, frame: ByteArray) {
        val now = System.currentTimeMillis()
        // All encrypted frame types share one per-connection token bucket; excess frames
        // are dropped before AES-GCM decryption so floods stay cheap on the host.
        if (!allowAnyEncryptedFrame(conn, now)) return
        val plain = decryptFrame(conn, frame)
        if (plain == null) {
            closeAuthFailure(conn)
            return
        }
        val obj = try {
            JSONObject(plain)
        } catch (_: Throwable) {
            return
        }
        val type = obj.opt("type") as? String ?: return
        when (type) {
            "ping" -> handlePing(conn, obj, now)
            "pad" -> handlePad(conn, obj, now)
            "pointer" -> handlePointer(conn, obj, now)
            else -> {
                // Unknown, duplicate join, or reserved host-to-client types are ignored.
            }
        }
    }

    /** Per-connection token bucket for every encrypted frame (burst 100, refill 300/s). */
    private fun allowAnyEncryptedFrame(conn: Conn, now: Long): Boolean = synchronized(lock) {
        if (conn.frameTokenAtMs == 0L) {
            conn.frameTokenAtMs = now
        } else if (now > conn.frameTokenAtMs) {
            val elapsed = now - conn.frameTokenAtMs
            val refill = elapsed * (FRAME_REFILL_PER_SECOND / 1000.0)
            conn.frameTokens = (conn.frameTokens + refill).coerceAtMost(FRAME_BURST.toDouble())
            conn.frameTokenAtMs = now
        }
        if (conn.frameTokens < 1.0) return false
        conn.frameTokens -= 1.0
        return true
    }

    private fun decryptFrame(conn: Conn, frame: ByteArray): String? {
        if (frame.size < ENCRYPTED_MIN_FRAME || frame.size > ENCRYPTED_MAX_FRAME) return null
        return try {
            synchronized(conn.cryptoLock) { conn.crypto.decryptJson(frame) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun handlePing(conn: Conn, obj: JSONObject, now: Long) {
        val locked = isDeviceLocked()
        var publishRtt = false
        synchronized(lock) {
            if (conn.state == ConnState.JOINED) {
                conn.lastMsgAt = now
                if (!locked) conn.neutralized = false
                val rtt = obj.opt("rttMs") as? Number
                if (rtt != null) {
                    val d = rtt.toDouble()
                    if (d.isFinite()) {
                        val value = d.toInt().coerceIn(0, 10_000)
                        if (value != conn.rttMs) {
                            conn.rttMs = value
                            rttPublishPending = true
                        }
                    }
                }
                // Throttle roster publishes (the browser pings every 2 s) but never lose a
                // pending value: a throttled update is flushed by a later ping or the watchdog.
                if (rttPublishPending && now - lastRttPublishAt >= RTT_PUBLISH_INTERVAL_MS) {
                    lastRttPublishAt = now
                    rttPublishPending = false
                    publishRtt = true
                }
            }
        }
        if (publishRtt) publish()
        val seqRaw = obj.opt("seq") as? Number
        val seq: Any = if (seqRaw != null && seqRaw.toDouble().isFinite()) {
            val d = seqRaw.toDouble()
            if (d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) seqRaw else 0
        } else {
            0
        }
        val pong = JSONObject()
            .put("type", "pong")
            .put("seq", seq)
            .put("t", System.currentTimeMillis())
            .toString()
        enqueueEncrypted(conn, pong, dropIfFull = true)
    }

    private fun handlePad(conn: Conn, obj: JSONObject, now: Long) {
        val locked = isDeviceLocked()
        var slot = -1
        var lease: RemoteInputRouter.SlotLease? = null
        synchronized(lock) {
            if (conn.state != ConnState.JOINED) return
            conn.lastMsgAt = now
            if (conn.role != "gamepad") return
            if (!locked) {
                slot = conn.slot
                lease = conn.slotLease
            }
        }
        if (locked) {
            neutralizeConn(conn)
            return
        }
        if (slot !in 1..MAX_GAMEPAD_SLOTS) return
        val slotLease = lease ?: return
        if (!allowPadRate(conn, now)) return
        val state = RemotePad.fromFields(
            seq = obj.opt("seq") as? Number,
            lx = obj.opt("lx") as? Number,
            ly = obj.opt("ly") as? Number,
            rx = obj.opt("rx") as? Number,
            ry = obj.opt("ry") as? Number,
            lt = obj.opt("lt") as? Number,
            rt = obj.opt("rt") as? Number,
            buttons = obj.opt("buttons") as? Number,
            hat = obj.opt("hat") as? Number,
        ) ?: return
        var apply = false
        synchronized(lock) {
            if (conn.state == ConnState.JOINED && conn.role == "gamepad" && conn.slot == slot) {
                if (conn.lastSeq < 0 || state.seq > conn.lastSeq) {
                    conn.lastSeq = state.seq
                    conn.neutralized = false
                    apply = true
                }
            }
        }
        if (!apply) return
        val wire = RemotePad.toGamepadInts(state)
        if (RemoteInputRouter.gamepad(
                slotLease, wire.buttons, wire.hat, wire.lx, wire.ly, wire.rx, wire.ry, wire.lt, wire.rt,
            )
        ) {
            notifyInputActivity()
        }
    }

    private fun handlePointer(conn: Conn, obj: JSONObject, now: Long) {
        val locked = isDeviceLocked()
        val seq = numberToLong(obj.opt("seq"))?.takeIf { it >= 0L }
        synchronized(lock) {
            if (conn.state != ConnState.JOINED) return
            conn.lastMsgAt = now
            if (conn.role != "pointer") return
            // Strictly increasing pointer sequence per client; stale/duplicate/invalid frames drop.
            if (seq == null) return
            if (conn.lastPointerSeq >= 0L && seq <= conn.lastPointerSeq) return
            conn.lastPointerSeq = seq
            if (!locked) conn.neutralized = false
        }
        if (locked) {
            neutralizeConn(conn)
            return
        }
        if (!allowPointerRate(conn, now)) return
        val dx = clampInt(obj.opt("dx"), -512, 512)
        val dy = clampInt(obj.opt("dy"), -512, 512)
        val wheel = clampInt(obj.opt("wheel"), -10, 10)
        val buttons = clampInt(obj.opt("buttons"), 0, 7) and 0x7
        RemoteInputRouter.pointer(conn.id, dx, dy, wheel, buttons)
        notifyInputActivity()
    }

    /** Throttled bridge to [onInputActivity]; never lets a host callback break input handling. */
    private fun notifyInputActivity() {
        val callback: (() -> Unit)?
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (now - lastInputNotifyAt < INPUT_NOTIFY_INTERVAL_MS) return
            lastInputNotifyAt = now
            callback = onInputActivity
        }
        try {
            callback?.invoke()
        } catch (_: Throwable) {
        }
    }

    private fun allowPadRate(conn: Conn, now: Long): Boolean = synchronized(lock) {
        if (now - conn.padWindowStart >= 1000L) {
            conn.padWindowStart = now
            conn.padWindowCount = 0
        }
        if (conn.padWindowCount >= PAD_MAX_PER_SECOND) return false
        conn.padWindowCount++
        return true
    }

    private fun allowPointerRate(conn: Conn, now: Long): Boolean = synchronized(lock) {
        if (now - conn.pointerWindowStart >= 1000L) {
            conn.pointerWindowStart = now
            conn.pointerWindowCount = 0
        }
        if (conn.pointerWindowCount >= POINTER_MAX_PER_SECOND) return false
        conn.pointerWindowCount++
        return true
    }

    private fun neutralizeConn(conn: Conn) {
        var role: String? = null
        var lease: RemoteInputRouter.SlotLease? = null
        synchronized(lock) {
            if (conn.state != ConnState.JOINED || conn.neutralized) return
            conn.neutralized = true
            role = conn.role
            lease = conn.slotLease
        }
        when (role) {
            "gamepad" -> lease?.let { RemoteInputRouter.resetSlot(it) }
            "pointer" -> RemoteInputRouter.releasePointer(conn.id)
        }
    }

    /** Fail-closed input gate: any missing service/exception counts as locked (inputs gated). */
    private fun isDeviceLocked(): Boolean {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (pm == null || km == null) {
                true
            } else {
                !pm.isInteractive || km.isKeyguardLocked
            }
        } catch (_: Throwable) {
            true
        }
    }

    // ---- disconnect helpers ----

    private fun rejectRaw(conn: Conn, message: String) {
        val json = JSONObject().put("type", "error").put("message", message).toString()
        enqueueRaw(conn, json)
        enqueueClose(conn, CloseReason(CLOSE_POLICY, "rejected"))
    }

    private fun closeAuthFailure(conn: Conn) {
        val first = detachConn(conn, notify = true).first
        if (first) enqueueClose(conn, CloseReason(CLOSE_AUTH_FAILED, "auth_failed"))
    }

    /** Detach, neutralize/stop input, send an encrypted message of [type] (if any) and close 4003. */
    private fun disconnectWith(
        conn: Conn,
        type: String,
        message: String,
        closeCode: Short,
    ) {
        val first = detachConn(conn, notify = true).first
        if (!first) return
        val json = JSONObject().put("type", type).put("message", message).toString()
        if (conn.crypto.isReady()) enqueueEncrypted(conn, json) else enqueueRaw(conn, json)
        enqueueClose(conn, CloseReason(closeCode, "closed"))
    }

    /** Used when stopping the whole server for many connections at once. */
    private fun enqueueControl(conn: Conn, json: String, fallbackRaw: String) {
        if (conn.crypto.isReady()) enqueueEncrypted(conn, json) else enqueueRaw(conn, fallbackRaw)
    }

    private fun enqueueEncrypted(conn: Conn, json: String, dropIfFull: Boolean = false): Boolean {
        if (json.toByteArray(Charsets.UTF_8).size > RemoteCrypto.MAX_PLAINTEXT_BYTES) return false
        val ok = conn.outbox.trySend(OutMsg.EncJson(json)).isSuccess
        if (!ok && !dropIfFull) {
            // The writer is gone or hopelessly backed up; clean the connection up.
            detachConn(conn, notify = true)
        }
        return ok
    }

    private fun enqueueRaw(conn: Conn, text: String): Boolean {
        return conn.outbox.trySend(OutMsg.RawText(text)).isSuccess
    }

    private fun enqueueClose(conn: Conn, reason: CloseReason): Boolean {
        return conn.outbox.trySend(OutMsg.Close(reason)).isSuccess
    }

    private data class DetachResult(
        val first: Boolean,
        val slotLease: RemoteInputRouter.SlotLease?,
        val wasPointer: Boolean,
    )

    private fun detachConn(conn: Conn, notify: Boolean = true): DetachResult {
        val result = synchronized(lock) { detachConnLocked(conn) }
        if (result.first) {
            result.slotLease?.let { RemoteInputRouter.stopSlot(it) }
            if (result.wasPointer) RemoteInputRouter.releasePointer(conn.id)
            if (notify) publish()
        }
        return result
    }

    /** Must be called while holding [lock]; does not touch input or publish. */
    private fun detachConnLocked(conn: Conn): DetachResult {
        if (conn.detached) return DetachResult(false, null, false)
        conn.detached = true
        val pendingId = conn.pendingId
        if (pendingId != null && pending[pendingId]?.conn === conn) pending.remove(pendingId)
        conn.pendingId = null
        val wasJoined = conn.state == ConnState.JOINED
        if (wasJoined && clients[conn.clientId] === conn) clients.remove(conn.clientId)
        val lease = conn.slotLease
        conn.slotLease = null
        val result = DetachResult(
            first = true,
            slotLease = lease,
            wasPointer = wasJoined && conn.role == "pointer",
        )
        conn.state = ConnState.CLOSED
        conns.remove(conn.id)
        return result
    }

    // ---- watchdog ----

    private fun watchdogTick() {
        try {
            if (!running) return
            val now = System.currentTimeMillis()
            val publishRtt = synchronized(lock) {
                if (rttPublishPending && now - lastRttPublishAt >= RTT_PUBLISH_INTERVAL_MS) {
                    lastRttPublishAt = now
                    rttPublishPending = false
                    true
                } else {
                    false
                }
            }
            if (publishRtt) publish()
            if (now - lastLanCheckMs >= 5000L) {
                lastLanCheckMs = now
                val detected = detectLanIp()
                var changed = false
                synchronized(lock) {
                    if (running && detected != lanIp) {
                        lanIp = detected
                        lanEndpoint = if (detected != null) "$detected:$port" else ""
                        changed = true
                    }
                }
                if (changed) publish()
            }
            val expired = ArrayList<String>()
            synchronized(lock) {
                if (!running) return
                for ((id, entry) in pending) {
                    if (now - entry.createdAt > PENDING_TIMEOUT_MS) expired.add(id)
                }
            }
            for (id in expired) expirePending(id)
            val joined = synchronized(lock) {
                if (!running) return
                conns.values.filter { it.state == ConnState.JOINED }.map { c ->
                    WatchTarget(c, c.lastMsgAt, c.neutralized)
                }
            }
            if (joined.isEmpty()) return
            val locked = isDeviceLocked()
            for (t in joined) {
                val c = t.conn
                if (c.detached) continue
                val latest = synchronized(lock) { if (c.state == ConnState.JOINED) c.lastMsgAt else -1L }
                if (latest < 0L) continue
                val idle = now - latest
                if (idle > HARD_IDLE_TIMEOUT_MS) {
                    disconnectWith(c, "error", "Connection timed out.", CLOSE_POLICY)
                } else if ((locked || idle > NEUTRAL_IDLE_TIMEOUT_MS) && !t.neutralized) {
                    neutralizeConn(c)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun expirePending(requestId: String) {
        var conn: Conn? = null
        synchronized(lock) {
            val entry = pending[requestId] ?: return
            if (System.currentTimeMillis() - entry.createdAt <= PENDING_TIMEOUT_MS) return
            pending.remove(requestId)
            entry.conn.pendingId = null
            conn = entry.conn
        }
        val target = conn ?: return
        disconnectWith(target, "error", "Host did not respond in time.", CLOSE_POLICY)
    }

    // ---- link / host / origin validation ----

    private data class HostPort(val host: String, val port: Int?)

    private fun parseHostHeader(raw: String?): HostPort? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.length > 255) return null
        if (value.any { it.code <= 0x20 || it.code == 0x7F }) return null
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close < 0) return null
            val inner = value.substring(1, close).lowercase()
            if (!isIpv6Literal(inner)) return null
            val rest = value.substring(close + 1)
            val port = if (rest.isEmpty()) {
                null
            } else {
                if (!rest.startsWith(":")) return null
                parsePort(rest.substring(1)) ?: return null
            }
            return HostPort(inner, port)
        }
        val colon = value.indexOf(':')
        val host: String
        val port: Int?
        if (colon >= 0) {
            if (value.indexOf(':', colon + 1) >= 0) return null
            host = value.substring(0, colon)
            port = parsePort(value.substring(colon + 1)) ?: return null
        } else {
            host = value
            port = null
        }
        val lower = host.lowercase()
        if (!isValidHostnameOrIpv4(lower)) return null
        return HostPort(lower, port)
    }

    private fun parsePort(port: String): Int? {
        if (port.length !in 1..5 || port.any { it !in '0'..'9' }) return null
        if (port.length > 1 && port[0] == '0') return null
        val n = port.toIntOrNull() ?: return null
        return if (n in 1..65535) n else null
    }

    private fun isValidHostnameOrIpv4(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (host.all { it in '0'..'9' || it == '.' }) {
            val parts = host.split('.')
            if (parts.size != 4) return false
            return parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } &&
                    (p.length == 1 || p[0] != '0') && (p.toIntOrNull() ?: return false) in 0..255
            }
        }
        if (!host.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' }) return false
        val labels = host.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) return false
        return labels.all { it.first() != '-' && it.last() != '-' }
    }

    private fun isIpv6Literal(inner: String): Boolean {
        if (inner.length !in 2..45 || !inner.contains(':')) return false
        if (!inner.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) return false
        if (inner.contains(":::")) return false
        return true
    }

    private fun isAllowedHost(host: String, tunnelHost: String?): Boolean {
        if (host == "localhost" || host == "127.0.0.1") return true
        if (host.contains(':') && isIpv6Literal(host)) return true
        if (host.all { it in '0'..'9' || it == '.' }) {
            return isValidHostnameOrIpv4(host)
        }
        return tunnelHost != null && host == tunnelHost
    }

    private fun isAllowedOrigin(origin: String?, request: HostPort, tunnelHost: String?, tunnelPort: Int?): Boolean {
        if (origin == null) return true
        val trimmed = origin.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.equals("null", ignoreCase = true)) return true
        if (trimmed.length > 512) return false
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return false
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return false
            val path = uri.rawPath
            if (!path.isNullOrEmpty() && path != "/") return false
            val originHost = uri.host?.lowercase()?.removeSurrounding("[", "]") ?: return false
            val originPort = if (uri.port < 0) {
                if (scheme == "https") 443 else 80
            } else {
                uri.port
            }
            val sameHostHttp = scheme == "http" && originHost == request.host &&
                originPort == (request.port ?: 80)
            val tunnelHttps = scheme == "https" && tunnelHost != null && originHost == tunnelHost &&
                originPort == (tunnelPort ?: 443)
            sameHostHttp || tunnelHttps
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Non-loopback site-local IPv4 suitable for a shareable LAN link, or null when offline.
     * Wi-Fi/ethernet/hotspot interfaces are preferred; cellular and virtual tunnel interfaces
     * are never used, and carrier-grade NAT addresses are rejected.
     */
    private fun detectLanIp(): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            val candidates = ArrayList<Pair<String, String>>()
            for (ni in Collections.list(ifaces)) {
                val up = try { ni.isUp } catch (_: Throwable) { false }
                if (!up) continue
                val loopback = try { ni.isLoopback } catch (_: Throwable) { false }
                if (loopback) continue
                val name = ni.name.orEmpty().lowercase()
                if (!isShareableInterfaceName(name)) continue
                for (addr in Collections.list(ni.inetAddresses)) {
                    if (addr.isLoopbackAddress) continue
                    val bytes = addr.address
                    if (bytes.size != 4) continue
                    if (!addr.isSiteLocalAddress) continue
                    val ip = addr.hostAddress ?: continue
                    if (!isShareableLanIp(ip)) continue
                    candidates.add(name to ip)
                }
            }
            if (candidates.isEmpty()) return null
            val preferred = candidates.firstOrNull { isPreferredLanInterface(it.first) }
            (preferred ?: candidates.first()).second
        } catch (_: Throwable) {
            null
        }
    }

    /** Cellular data and virtual tunnel interfaces never provide a link a friend can reach. */
    private fun isShareableInterfaceName(name: String): Boolean {
        if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("wwan")) return false
        if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("wg") ||
            name.startsWith("tailscale") || name.startsWith("docker") || name.startsWith("veth") ||
            name.startsWith("ppp")
        ) {
            return false
        }
        return true
    }

    private fun isPreferredLanInterface(name: String): Boolean =
        name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("swifi") ||
            name.startsWith("swlan") || name.startsWith("ap") || name.startsWith("wifi")

    private fun isShareableLanIp(ip: String?): Boolean {
        val v = ip?.trim()?.lowercase().orEmpty()
        if (v.isEmpty() || v == "localhost" || v == "::1" || v == "0.0.0.0") return false
        if (v.startsWith("127.") || v.startsWith("169.254.")) return false
        if (isCgnatIpv4(v)) return false
        return true
    }

    /** 100.64.0.0/10 carrier-grade NAT: not reachable from a friend's LAN. */
    private fun isCgnatIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val first = parts[0].toIntOrNull() ?: return false
        val second = parts[1].toIntOrNull() ?: return false
        return first == 100 && second in 64..127
    }

    private fun remoteAddressOf(session: DefaultWebSocketServerSession): String {
        return try {
            normalizeRemoteAddress(session.call.request.local.remoteAddress)
        } catch (_: Throwable) {
            "unknown"
        }
    }

    private fun normalizeRemoteAddress(raw: String?): String {
        var s = raw?.trim()?.lowercase().orEmpty()
        if (s.isEmpty()) return "unknown"
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length - 1)
        val zone = s.indexOf('%')
        if (zone >= 0) s = s.substring(0, zone)
        if (s.startsWith("::ffff:") && s.length > 7) s = s.substring(7)
        return s.ifEmpty { "unknown" }
    }

    private fun isLoopbackSource(ip: String): Boolean {
        if (ip == "unknown") return false
        if (ip == "localhost" || ip == "::1" || ip == "0:0:0:0:0:0:0:1") return true
        return ip.startsWith("127.")
    }

    // ---- misc ----

    private fun publish() {
        val snap = snapshot()
        try {
            onStateChanged?.invoke(snap)
        } catch (_: Throwable) {
        }
    }

    private fun nowSec(): Long = System.currentTimeMillis() / 1000L

    private fun randomToken(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return RemoteCrypto.b64u(b)
    }

    private fun numberToLong(v: Any?): Long? {
        val n = v as? Number ?: return null
        val d = n.toDouble()
        if (!d.isFinite() || d != Math.floor(d)) return null
        if (d < Long.MIN_VALUE || d > Long.MAX_VALUE) return null
        return d.toLong()
    }

    private fun clampInt(v: Any?, min: Int, max: Int): Int {
        val n = v as? Number ?: return 0
        val d = n.toDouble()
        if (!d.isFinite()) return 0
        val i = when {
            d <= min.toDouble() -> min
            d >= max.toDouble() -> max
            else -> d.toInt()
        }
        return i.coerceIn(min, max)
    }

    private fun startErrorMessage(t: Throwable, port: Int): String {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 8) {
            val name = cur.javaClass.simpleName.lowercase()
            val msg = cur.message.orEmpty().lowercase()
            if (name.contains("bind") || msg.contains("address already in use") || msg.contains("bind")) {
                return "Port $port is in use"
            }
            cur = cur.cause
            depth++
        }
        return "Could not start Remote Play on port $port"
    }

    // ---- types ----

    private enum class ConnState { HANDSHAKE, CHALLENGE, PENDING, APPROVING, JOINED, CLOSED }

    private sealed interface OutMsg {
        data class RawText(val text: String) : OutMsg
        data class EncJson(val json: String) : OutMsg
        data class Close(val reason: CloseReason) : OutMsg
    }

    private sealed interface Incoming {
        data class Text(val text: String) : Incoming
        data class Binary(val bytes: ByteArray) : Incoming
    }

    private data class WatchTarget(val conn: Conn, val lastMsgAt: Long, val neutralized: Boolean)

    private class PendingEntry(
        val requestId: String,
        val conn: Conn,
        val name: String,
        val role: String,
        val sas: String,
        val transport: String,
        val createdAt: Long,
    )

    private class Conn(
        val id: Long,
        val session: DefaultWebSocketServerSession,
        val crypto: RemoteCryptoSession,
        val transport: String,
    ) {
        val outbox = Channel<OutMsg>(128)
        val cryptoLock = Any()
        @Volatile var detached: Boolean = false
        @Volatile var state: ConnState = ConnState.HANDSHAKE
        var sessionIdUsed: String = ""
        var pendingId: String? = null
        var name: String = "Player"
        var role: String = ""
        var clientId: Int = 0
        var slot: Int = -1
        var reservedClientId: Int = 0
        var reservedSlot: Int = 0
        var slotLease: RemoteInputRouter.SlotLease? = null
        var resumeToken: String = ""
        var joinedAt: Long = 0L
        var lastMsgAt: Long = 0L
        var neutralized: Boolean = false
        var lastSeq: Long = -1L
        var lastPointerSeq: Long = -1L
        var frameTokens: Double = FRAME_BURST.toDouble()
        var frameTokenAtMs: Long = 0L
        var padWindowStart: Long = 0L
        var padWindowCount: Int = 0
        var pointerWindowStart: Long = 0L
        var pointerWindowCount: Int = 0
        var rttMs: Int? = null
        var lastRumbleSentAt: Long = 0L
    }

    companion object {
        private const val TAG = "OmadeskRemote"
        private const val HOST_NAME = "Omadesk phone"

        private const val MAX_CLIENTS = 16
        private const val MAX_PENDING = 8
        private const val MAX_GAMEPAD_SLOTS = 7
        private const val MAX_OPEN_SOCKETS = 32
        private const val MAX_PREAUTH = 12
        private const val MAX_NEW_CONNECTIONS_PER_MINUTE = 60
        private const val IP_MAX_NEW_CONNECTIONS_PER_MINUTE = 30
        private const val MAX_TRACKED_SOURCE_IPS = 256
        private const val TUNNEL_ADMISSION_BUCKET = "tunnel"
        private const val TUNNEL_MAX_NEW_CONNECTIONS_PER_MINUTE = 30
        private const val RATE_WINDOW_MS = 60_000L
        private const val FRAME_BURST = 100
        private const val FRAME_REFILL_PER_SECOND = 300.0

        private const val HELLO_TIMEOUT_MS = 10_000L
        private const val JOIN_TIMEOUT_MS = 10_000L
        private const val PENDING_TIMEOUT_MS = 60_000L
        private const val NEUTRAL_IDLE_TIMEOUT_MS = 5_000L
        private const val HARD_IDLE_TIMEOUT_MS = 15_000L
        private const val RUMBLE_MIN_INTERVAL_MS = 50L
        private const val RTT_PUBLISH_INTERVAL_MS = 2_000L
        private const val INPUT_NOTIFY_INTERVAL_MS = 1_000L
        private const val SEND_TIMEOUT_MS = 5_000L
        private const val PAD_MAX_PER_SECOND = 125
        private const val POINTER_MAX_PER_SECOND = 240
        private const val TICKET_TTL_SECONDS = 12L * 3600L
        private const val MAX_STATUS_CHARS = 240
        private const val MAX_ASSET_BYTES = 4 * 1024 * 1024

        private const val ENCRYPTED_MIN_FRAME = 12 + 16
        private const val ENCRYPTED_MAX_FRAME = 12 + RemoteCrypto.MAX_PLAINTEXT_BYTES + 16

        private const val CLOSE_AUTH_FAILED: Short = 4001
        private const val CLOSE_POLICY: Short = 4003
        private const val CLOSE_GOING_AWAY: Short = 1001

        private val ALLOWED_ROLES = setOf("gamepad", "view", "pointer")
        private val ASSET_FILES = listOf("index.html", "app.js", "vendor.js", "style.css", "icon.svg")

        }
}

/** Snapshot of the running server for [RemoteHostService]; contains no secrets in logs/UI fields. */
data class RemoteServerSnapshot(
    val running: Boolean = false,
    val port: Int = RemotePrefs.DEFAULT_PORT,
    val lanEndpoint: String = "",
    val joinInfo: RemoteJoinInfo? = null,
    val lanLink: String? = null,
    val tunnelOrigin: String? = null,
    val tunnelLink: String? = null,
    val tunnelStatus: String = "",
    val sessionId: String? = null,
    val expirySeconds: Long = 0L,
    val pending: List<RemotePendingRequest> = emptyList(),
    val clients: List<RemoteClientInfo> = emptyList(),
    val error: String? = null,
    /** Monotonic per-server sequence: lets the service drop snapshots posted out of order. */
    val seq: Long = 0L,
)

private const val CSP_VALUE =
    "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
        "img-src 'self' data:; connect-src 'self' ws: wss:; frame-ancestors 'none'; " +
        "base-uri 'none'; form-action 'none'"
