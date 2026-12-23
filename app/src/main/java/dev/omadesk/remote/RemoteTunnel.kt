package dev.omadesk.remote

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Optional internet tunnel for Remote Play, backed by opentunnel.xyz.
 *
 * This is an in-process implementation of the OpenTunnel client protocol: it provisions a tunnel
 * and short-lived P-256 certificate through the HTTPS API, keeps one bridge WebSocket connected to
 * `wss://opentunnel.xyz/api/tunnel/<id>/connect`, terminates visitor TLS locally with the tunnel's
 * own certificate, and forwards plaintext only to `127.0.0.1:<localPort>`.
 *
 * - No external network call happens until [start] is explicitly called. Nothing runs at app start.
 * - The tunnel token, private key and certificate live only in app-private no-backup storage
 *   (`no_backup/opentunnel/<profile>/`, 0600 files in a 0700 directory), excluded from Android
 *   backup/device transfer; they are never logged or exposed through [url]/[status]. Legacy
 *   `files/opentunnel` data from earlier builds is migrated there and removed.
 * - [url] is the `https://<hostname>` origin and is non-null only while the bridge is attached.
 *   The caller builds the join link from it (`<url>/join#<payload>`). The tunnel URL is not
 *   authentication: Remote Play's ticket and host approval still gate every join.
 * - Callbacks ([onUrl], [onStatus]) may be invoked from a tunnel worker thread, never while an
 *   internal lock is held. They should be short and thread-safe (post to the main looper if needed).
 *
 * If the tunnel cannot be provisioned or the relay is unreachable, [start] fails safely: the LAN
 * server on [localPort] is unaffected, [url] stays `null`, and [status] explains the failure.
 */
class RemoteTunnel(
    private val context: Context,
    private val localPort: Int = 8787,
    private val onUrl: (String?) -> Unit = {},
    private val onStatus: (String) -> Unit = {},
    maxConnections: Int = RemoteTunnelPolicy.DEFAULT_MAX_CONNECTIONS,
) {
    private val appContext: Context = context.applicationContext ?: context

    /**
     * Hard bound on concurrent visitor channels. Every channel owns a TLS server socket, a feed
     * socket, an upstream socket and up to four threads, so this is the amplification bound for
     * unauthenticated visitors of the relay: excess opens are reset instead of materialized.
     */
    private val channelLimit: Int = RemoteTunnelPolicy.clampMaxConnections(maxConnections)
    private val lock = Any()
    private val storageLock = Any()
    private var generation: Int = 0
    private var active: RunContext? = null
    private var urlValue: String? = null
    private var statusValue: String = "Stopped"

    /** The current `https://<hostname>` tunnel origin while attached, else null. */
    val url: String?
        get() = synchronized(lock) { urlValue }

    /** Human-readable tunnel state for the host UI. */
    val status: String
        get() = synchronized(lock) { statusValue }

    /**
     * Enables the internet tunnel for [profile] (one persistent tunnel identity per profile).
     * Idempotent while already running with the same profile. Safe to call from any thread; all
     * network, provisioning and forwarding work happens on background threads.
     */
    fun start(profile: String = "omadesk-remote") {
        if (!PROFILE_REGEX.matches(profile)) {
            stopInternal("Tunnel unavailable — invalid profile name")
            return
        }
        var old: RunContext? = null
        var ctx: RunContext
        synchronized(lock) {
            old = active
            if (old != null && !old.cancelled.get() && old.profile == profile && old.thread?.isAlive == true) {
                return
            }
            generation++
            old?.cancelled?.set(true)
            ctx = RunContext(generation, profile)
            active = ctx
        }
        old?.cancel()
        publish(ctx, url = null, status = "Starting tunnel…")
        val thread = Thread({ runWorker(ctx) }, "OmadeskTunnel-${ctx.generation}")
        thread.isDaemon = true
        ctx.thread = thread
        synchronized(lock) {
            if (active !== ctx) return
        }
        thread.start()
    }

    /** Stops the tunnel, cancels provisioning in progress, closes all visitor connections and the bridge. */
    fun stop() {
        stopInternal("Stopped")
    }

    private fun stopInternal(newStatus: String) {
        var ctx: RunContext? = null
        var emitUrl = false
        var emitStatus: String? = null
        synchronized(lock) {
            generation++
            ctx = active
            active = null
            ctx?.cancelled?.set(true)
            if (urlValue != null) {
                urlValue = null
                emitUrl = true
            }
            if (statusValue != newStatus) {
                statusValue = newStatus
                emitStatus = newStatus
            }
        }
        ctx?.cancel()
        if (emitUrl) safeCallback { onUrl(null) }
        if (emitStatus != null) {
            val s = emitStatus!!
            safeCallback { onStatus(s) }
        }
    }

    private fun publish(ctx: RunContext, url: String?, status: String, updateUrl: Boolean = true) {
        var emitUrl = false
        var urlToEmit: String? = null
        var statusToEmit: String? = null
        synchronized(lock) {
            if (ctx.generation != generation || ctx.cancelled.get()) return
            if (updateUrl && urlValue != url) {
                urlValue = url
                emitUrl = true
                urlToEmit = url
            }
            if (statusValue != status) {
                statusValue = status
                statusToEmit = status
            }
        }
        if (emitUrl) {
            val u = urlToEmit
            safeCallback { onUrl(u) }
        }
        if (statusToEmit != null) {
            val s = statusToEmit!!
            safeCallback { onStatus(s) }
        }
    }

    private fun safeCallback(action: () -> Unit) {
        try {
            action()
        } catch (_: Throwable) {
            // A host callback must never take the tunnel worker down.
        }
    }

    private inner class RunContext(val generation: Int, val profile: String) {
        val cancelled = AtomicBoolean(false)
        val callRef = AtomicReference<Call?>(null)
        val sessionRef = AtomicReference<BridgeSession?>(null)
        @Volatile
        var thread: Thread? = null

        fun isCurrent(): Boolean =
            !cancelled.get() && synchronized(lock) { this@RemoteTunnel.generation == this.generation }

        fun cancel() {
            cancelled.set(true)
            try {
                callRef.getAndSet(null)?.cancel()
            } catch (_: Throwable) {
            }
            try {
                sessionRef.getAndSet(null)?.closeAll()
            } catch (_: Throwable) {
            }
            try {
                thread?.interrupt()
            } catch (_: Throwable) {
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Worker lifecycle: provision identity -> connect bridge -> forward until stopped
    // ---------------------------------------------------------------------------------------------

    private fun runWorker(ctx: RunContext) {
        var refreshThread: Thread? = null
        try {
            val storage = TunnelStorage(tunnelStorageRoot(), ctx.profile)
            val identity = ensureIdentity(ctx, storage) ?: return
            if (!ctx.isCurrent()) return
            val tlsMaterial = TlsMaterial(identity, buildSslContext(identity))
            val tlsRef = AtomicReference(tlsMaterial)
            val identityRef = AtomicReference(identity)
            refreshThread = startCertificateRefresh(ctx, storage, tlsRef, identityRef)

            var attempt = 0
            var everAttached = false
            while (ctx.isCurrent()) {
                if (!everAttached) publish(ctx, null, "Connecting…", updateUrl = false)
                val session = BridgeSession(ctx, tlsRef, identityRef) {
                    if (ctx.isCurrent()) {
                        everAttached = true
                        publish(ctx, "https://${identityRef.get().hostname}", "Online")
                    }
                }
                ctx.sessionRef.set(session)
                session.connect()
                val outcome = session.awaitOutcome()
                ctx.sessionRef.compareAndSet(session, null)
                session.closeAll()
                if (!ctx.isCurrent()) return
                when (outcome) {
                    is Outcome.Fatal -> {
                        publish(ctx, null, "Tunnel unavailable — ${outcome.reason}")
                        return
                    }
                    is Outcome.Retry -> {
                        if (outcome.attached) attempt = 0
                        val delay = reconnectBackoff(attempt)
                        attempt = (attempt + 1).coerceAtMost(16)
                        val nextStatus = if (everAttached) "Reconnecting…" else "Connecting…"
                        publish(ctx, null, nextStatus, updateUrl = false)
                        if (!sleepInterruptible(ctx, delay)) return
                    }
                    Outcome.Stopped -> return
                }
            }
        } catch (_: CancelledException) {
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            if (ctx.isCurrent()) {
                publish(ctx, null, "Tunnel unavailable — ${friendlyError(t)}")
            }
        } finally {
            try {
                refreshThread?.interrupt()
            } catch (_: Throwable) {
            }
            try {
                ctx.sessionRef.getAndSet(null)?.closeAll()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Tunnel credentials belong in `noBackupFilesDir`, never in `filesDir` (which is eligible for
     * cloud backup / device transfer even though the manifest/data-extraction rules also exclude it).
     * A profile written by an earlier build under `files/opentunnel` is moved once and the old copy
     * is removed so no plaintext token or key lingers in the backed-up directory.
     */
    private fun tunnelStorageRoot(): File {
        val root = File(appContext.noBackupFilesDir, "opentunnel")
        synchronized(storageLock) {
            val legacy = File(appContext.filesDir, "opentunnel")
            if (!legacy.exists()) return root
            try {
                if (!root.exists()) {
                    if (!legacy.renameTo(root) && (root.mkdirs() || root.isDirectory)) {
                        legacy.copyRecursively(root, overwrite = false)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                hardenStoragePermissions(root)
                try {
                    legacy.deleteRecursively()
                } catch (_: Throwable) {
                }
            }
        }
        return root
    }

    private fun hardenStoragePermissions(root: File) {
        if (!root.exists()) return
        try {
            root.walkTopDown().forEach { entry ->
                val spec = if (entry.isDirectory) "rwx------" else "rw-------"
                try {
                    Files.setPosixFilePermissions(entry.toPath(), PosixFilePermissions.fromString(spec))
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun ensureIdentity(ctx: RunContext, storage: TunnelStorage): TunnelIdentity? {
        val existing = storage.loadIdentity()
        if (existing != null) {
            val cert: CertResult? = try {
                apiGetCertificate(ctx, existing.token, existing.id)
            } catch (e: CancelledException) {
                throw e
            } catch (e: TunnelError) {
                if (e.transient && !isExpired(existing.expiry)) return existing
                when {
                    // The relay no longer knows this identity (deleted tunnel or stale token): start fresh.
                    e.status == 401 || e.tag == "UnauthorizedError" || e.tag == "TunnelNotFoundError" -> {
                        storage.removeProfile()
                        null
                    }
                    e.tag == "CertificateNotFoundError" -> {
                        val key = generateKeyAndCsr(existing.hostname)
                        val pending = PendingIdentity(existing.id, existing.hostname, existing.token, key.privateKeyPem, key.csrPem)
                        storage.savePending(pending)
                        return completeProvision(ctx, storage, pending)
                    }
                    else -> throw e
                }
            }
            if (cert != null) {
                return when (cert) {
                    is CertResult.Ready -> {
                        if (cert.certificate != existing.certificatePem) {
                            val updated = existing.copy(
                                certificatePem = cert.certificate,
                                chainPem = cert.chain,
                                expiry = cert.expiry,
                            )
                            storage.saveIdentity(updated)
                            updated
                        } else {
                            existing
                        }
                    }
                    is CertResult.Failed -> {
                        val key = generateKeyAndCsr(existing.hostname)
                        val pending = PendingIdentity(existing.id, existing.hostname, existing.token, key.privateKeyPem, key.csrPem)
                        storage.savePending(pending)
                        completeProvision(ctx, storage, pending)
                    }
                    CertResult.Pending -> existing
                }
            }
        }

        val pending = storage.loadPending()
        if (pending != null) {
            return completeProvision(ctx, storage, pending)
        }

        publish(ctx, null, "Setting up tunnel…", updateUrl = false)
        val created = apiCreate(ctx)
        val key = generateKeyAndCsr(created.hostname)
        val fresh = PendingIdentity(created.id, created.hostname, created.token, key.privateKeyPem, key.csrPem)
        storage.savePending(fresh)
        return completeProvision(ctx, storage, fresh)
    }

    private fun completeProvision(ctx: RunContext, storage: TunnelStorage, pending: PendingIdentity): TunnelIdentity? {
        publish(ctx, null, "Waiting for certificate…", updateUrl = false)
        try {
            apiBindCertificate(ctx, pending.token, pending.id, pending.csrPem)
        } catch (e: TunnelError) {
            if (e.tag != "CertificateInProgressError") throw e
        }
        var pollErrors = 0
        var pendingPolls = 0
        while (true) {
            if (!ctx.isCurrent()) return null
            val cert = try {
                apiGetCertificate(ctx, pending.token, pending.id)
            } catch (e: CancelledException) {
                throw e
            } catch (e: TunnelError) {
                if (!e.transient) throw e
                pollErrors++
                if (pollErrors > 30) throw TunnelError("could not check certificate status", transient = true)
                if (!sleepInterruptible(ctx, CERT_POLL_MS)) return null
                continue
            }
            pollErrors = 0
            when (cert) {
                is CertResult.Ready -> {
                    val identity = TunnelIdentity(
                        id = pending.id,
                        hostname = pending.hostname,
                        token = pending.token,
                        privateKeyPem = pending.privateKeyPem,
                        certificatePem = cert.certificate,
                        chainPem = cert.chain,
                        expiry = cert.expiry,
                    )
                    storage.saveIdentity(identity)
                    return identity
                }
                is CertResult.Failed -> {
                    val detail = cert.reason.trim().take(120)
                    throw TunnelError("certificate issuance failed" + if (detail.isEmpty()) "" else ": $detail")
                }
                CertResult.Pending -> {
                    // Bounded wait: a stuck issuance must surface as a terminal status instead
                    // of "Waiting for certificate…" forever. The pending identity is kept, so
                    // re-enabling the toggle resumes polling.
                    pendingPolls++
                    if (pendingPolls >= CERT_POLL_MAX_ATTEMPTS) {
                        throw TunnelError("certificate issuance timed out", transient = true)
                    }
                    if (!sleepInterruptible(ctx, CERT_POLL_MS)) return null
                }
            }
        }
    }

    private fun startCertificateRefresh(
        ctx: RunContext,
        storage: TunnelStorage,
        tlsRef: AtomicReference<TlsMaterial>,
        identityRef: AtomicReference<TunnelIdentity>,
    ): Thread {
        val t = Thread({
            var failures = 0
            try {
                while (ctx.isCurrent()) {
                    val current = identityRef.get()
                    val waitMs = if (renewalDue(current.expiry)) {
                        // Renewal is due: poll, but back off exponentially on failures so a relay
                        // outage does not turn into a 60-second API call forever.
                        RemoteTunnelPolicy.renewalRetryDelayMs(failures)
                    } else {
                        RENEWAL_CHECK_FRESH_MS
                    }
                    if (!sleepInterruptible(ctx, waitMs)) return@Thread
                    if (!ctx.isCurrent()) return@Thread
                    val id = identityRef.get()
                    val cert = try {
                        apiGetCertificate(ctx, id.token, id.id)
                    } catch (_: CancelledException) {
                        return@Thread
                    } catch (_: Exception) {
                        failures++
                        continue
                    }
                    failures = 0
                    if (cert !is CertResult.Ready) continue
                    if (cert.certificate == id.certificatePem) continue
                    val updated = id.copy(certificatePem = cert.certificate, chainPem = cert.chain, expiry = cert.expiry)
                    val newMaterial = try {
                        TlsMaterial(updated, buildSslContext(updated))
                    } catch (_: Exception) {
                        continue
                    }
                    tlsRef.set(newMaterial)
                    identityRef.set(updated)
                    try {
                        storage.saveIdentity(updated)
                    } catch (_: Exception) {
                    }
                }
            } catch (_: InterruptedException) {
            } catch (_: CancelledException) {
            }
        }, "OmadeskTunnel-cert-${ctx.generation}")
        t.isDaemon = true
        t.start()
        return t
    }

    // ---------------------------------------------------------------------------------------------
    // opentunnel HTTPS API with retry/backoff
    // ---------------------------------------------------------------------------------------------

    private fun apiCreate(ctx: RunContext): CreatedTunnel {
        val text = apiRequest(ctx, "POST", "/api/tunnel", null, "{}", idempotent = false)
        val obj = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: throw TunnelError("unexpected response from tunnel service")
        val tunnel = obj["tunnel"] as? JsonObject ?: throw TunnelError("unexpected response from tunnel service")
        val id = tunnel.str("id")?.takeIf { TUNNEL_ID_REGEX.matches(it) }
            ?: throw TunnelError("unexpected response from tunnel service")
        val hostname = tunnel.str("hostname")?.takeIf { HOSTNAME_REGEX.matches(it) }
            ?: throw TunnelError("unexpected response from tunnel service")
        val token = obj.str("token")?.takeIf { it.isNotBlank() }
            ?: throw TunnelError("unexpected response from tunnel service")
        return CreatedTunnel(id, hostname, token)
    }

    private fun apiBindCertificate(ctx: RunContext, token: String, id: String, csr: String) {
        val body = buildJsonObject { put("csr", csr) }.toString()
        apiRequest(ctx, "POST", "/api/tunnel/$id/certificate", token, body, idempotent = true)
    }

    private fun apiGetCertificate(ctx: RunContext, token: String, id: String): CertResult {
        val text = apiRequest(ctx, "GET", "/api/tunnel/$id/certificate", token, null, idempotent = true)
        return parseCertResult(text)
    }

    private fun parseCertResult(text: String): CertResult {
        val obj = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: throw TunnelError("unexpected response from tunnel service")
        val state = obj["state"] as? JsonObject ?: throw TunnelError("unexpected response from tunnel service")
        return when (state.str("type")) {
            "ready" -> {
                val cert = state.str("certificate")?.takeIf { it.isNotBlank() }
                    ?: throw TunnelError("unexpected response from tunnel service")
                val chain = state.str("chain") ?: ""
                val expiry = state.str("expiry") ?: ""
                CertResult.Ready(cert, chain, expiry)
            }
            "failed" -> CertResult.Failed(state.str("reason") ?: "certificate issuance failed")
            "challenge", "issuing" -> CertResult.Pending
            else -> throw TunnelError("unexpected response from tunnel service")
        }
    }

    private fun apiRequest(
        ctx: RunContext,
        method: String,
        path: String,
        token: String?,
        jsonBody: String?,
        idempotent: Boolean,
    ): String {
        var attempt = 0
        while (true) {
            if (!ctx.isCurrent()) throw CancelledException()
            val request = buildRequest(method, path, token, jsonBody)
            val call = apiClient.newCall(request)
            ctx.callRef.set(call)
            var successBody: String? = null
            var failure: TunnelError? = null
            var canRetry = false
            var retryAfterSeconds: Long? = null
            try {
                call.execute().use { resp ->
                    val code = resp.code
                    val text = resp.body?.string().orEmpty()
                    if (code in 200..299) {
                        successBody = text
                    } else {
                        val parsed = parseApiError(text)
                        val tag = parsed?.first ?: "HttpError"
                        val message = parsed?.second?.takeIf { it.isNotBlank() } ?: statusMessage(code, text)
                        canRetry = retryableStatus(code, idempotent)
                        failure = TunnelError(
                            message = message,
                            transient = retryableStatus(code, true),
                            tag = tag,
                            status = code,
                        )
                        if (canRetry) retryAfterSeconds = resp.header("Retry-After")?.trim()?.toLongOrNull()
                    }
                }
            } catch (e: IOException) {
                if (!ctx.isCurrent()) throw CancelledException()
                canRetry = idempotent || isConnectionFailure(e)
                failure = TunnelError(networkMessage(e), transient = true, status = 0)
                if (!canRetry) throw failure!!
            } finally {
                ctx.callRef.compareAndSet(call, null)
            }
            val body = successBody
            if (body != null) return body
            if (!ctx.isCurrent()) throw CancelledException()
            val err = failure ?: TunnelError("unexpected response from tunnel service")
            if (!canRetry || attempt >= API_RETRIES) throw err
            val delay = apiRetryDelayMs(attempt, retryAfterSeconds)
            attempt++
            if (!sleepInterruptible(ctx, delay)) throw CancelledException()
        }
    }

    private fun buildRequest(method: String, path: String, token: String?, jsonBody: String?): Request {
        val builder = Request.Builder()
            .url(API_BASE + path)
            .header("User-Agent", "opentunnel/$CLIENT_VERSION")
        if (token != null) builder.header("Authorization", "Bearer $token")
        return when (method) {
            "GET" -> builder.get().build()
            "POST" -> builder.post((jsonBody ?: "{}").toRequestBody(JSON_MEDIA)).build()
            "DELETE" -> builder.delete().build()
            else -> builder.method(method, null).build()
        }
    }

    private fun parseApiError(body: String): Pair<String, String>? {
        val obj = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        val tag = obj.str("_tag") ?: return null
        return tag to (obj.str("message") ?: "")
    }

    private fun retryableStatus(code: Int, idempotent: Boolean): Boolean =
        if (idempotent) {
            code == 429 || code in 500..599
        } else {
            code == 429 || code == 503 || code == 521 || code == 522 || code == 523 || code == 525
        }

    private fun statusMessage(code: Int, body: String): String {
        val cloudflare = when (code) {
            520 -> "the server returned an unknown error"
            521 -> "the server refused the connection"
            522 -> "the connection to the server timed out"
            523 -> "the server is unreachable"
            524 -> "the server did not answer in time"
            525 -> "the SSL handshake with the server failed"
            526 -> "the server's certificate is invalid"
            527 -> "the connection to the server failed"
            else -> null
        }
        if (cloudflare != null) return "Cloudflare $code: $cloudflare"
        val trimmed = body.trim()
        return if (trimmed.isEmpty()) "HTTP $code" else trimmed.take(200)
    }

    private fun apiRetryDelayMs(attempt: Int, retryAfterSeconds: Long?): Long {
        if (retryAfterSeconds != null && retryAfterSeconds >= 0) {
            val ms = if (retryAfterSeconds > API_RETRY_MAX_MS / 1000) API_RETRY_MAX_MS else retryAfterSeconds * 1000
            return ms.coerceAtMost(API_RETRY_MAX_MS)
        }
        val base = minOf(API_RETRY_BASE_MS shl attempt.coerceIn(0, 16), API_RETRY_MAX_MS)
        val half = base / 2
        return half + (random.nextDouble() * (base - half + 1)).toLong()
    }

    private fun reconnectBackoff(attempt: Int): Long {
        val base = minOf(RECONNECT_MIN_MS shl attempt.coerceIn(0, 16), RECONNECT_MAX_MS)
        val half = base / 2
        return half + (random.nextDouble() * (base - half + 1)).toLong()
    }

    private fun isConnectionFailure(e: IOException): Boolean =
        e is ConnectException ||
            e is UnknownHostException ||
            e is NoRouteToHostException ||
            e is PortUnreachableException ||
            e is SSLHandshakeException

    private fun networkMessage(e: IOException): String = when (e) {
        is UnknownHostException -> "network unavailable"
        is SocketTimeoutException -> "network timed out"
        is InterruptedIOException -> "network timed out"
        is ConnectException -> "could not reach tunnel service"
        is SSLException -> "secure connection to tunnel service failed"
        else -> "network error"
    }

    private fun sleepInterruptible(ctx: RunContext, totalMs: Long): Boolean {
        val deadline = System.nanoTime() + totalMs * 1_000_000L
        while (true) {
            if (!ctx.isCurrent()) return false
            val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0) return true
            try {
                Thread.sleep(minOf(remainingMs, 200L))
            } catch (_: InterruptedException) {
                return false
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Bridge WebSocket session
    // ---------------------------------------------------------------------------------------------

    private sealed interface Outcome {
        data class Retry(val reason: String, val attached: Boolean) : Outcome
        data class Fatal(val reason: String) : Outcome
        data object Stopped : Outcome
    }

    private inner class BridgeSession(
        private val ctx: RunContext,
        private val tlsRef: AtomicReference<TlsMaterial>,
        private val identityRef: AtomicReference<TunnelIdentity>,
        private val onAttached: () -> Unit,
    ) : WebSocketListener() {
        private val done = CountDownLatch(1)
        private val ended = AtomicBoolean(false)
        private val closed = AtomicBoolean(false)
        private val heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(daemonFactory("OmadeskTunnel-hb"))
        private val channelWorkers = Executors.newCachedThreadPool(daemonFactory("OmadeskTunnel-ch"))

        /** One permit per live channel; the cached pool can therefore never exceed [channelLimit]. */
        private val channelPermits = Semaphore(channelLimit)
        private val channels = ConcurrentHashMap<Long, Channel>()
        private val lastReceived = AtomicLong(0L)
        @Volatile
        private var fatal = false
        @Volatile
        private var endReason: String? = null
        @Volatile
        private var attached = false
        @Volatile
        private var heartbeatMs = DEFAULT_HEARTBEAT_MS
        @Volatile
        private var idleTimeoutMs = DEFAULT_IDLE_MS
        @Volatile
        private var webSocket: WebSocket? = null
        @Volatile
        private var connectTimeoutTask: ScheduledFuture<*>? = null
        @Volatile
        private var heartbeatTask: ScheduledFuture<*>? = null

        fun connect() {
            val identity = identityRef.get()
            val request = Request.Builder()
                .url("$WS_BASE/api/tunnel/${identity.id}/connect")
                .header("Sec-WebSocket-Protocol", SUBPROTOCOL)
                .header("User-Agent", "opentunnel/$CLIENT_VERSION")
                .build()
            try {
                val ws = wsClient.newWebSocket(request, this)
                if (closed.get() || ended.get() || !ctx.isCurrent()) {
                    ws.cancel()
                    return
                }
                webSocket = ws
                if (closed.get() || ended.get() || !ctx.isCurrent()) {
                    ws.cancel()
                    return
                }
                connectTimeoutTask = heartbeatScheduler.schedule({
                    if (!attached && !ended.get() && !closed.get()) {
                        end("relay connection timed out", false)
                        ws.cancel()
                    }
                }, CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                end("could not connect to relay", false)
            }
        }

        fun awaitOutcome(): Outcome {
            while (true) {
                if (!ctx.isCurrent()) return Outcome.Stopped
                try {
                    if (done.await(200, TimeUnit.MILLISECONDS)) break
                } catch (_: InterruptedException) {
                    return Outcome.Stopped
                }
            }
            if (!ctx.isCurrent()) return Outcome.Stopped
            val reason = endReason ?: "relay disconnected"
            return if (fatal) Outcome.Fatal(reason) else Outcome.Retry(reason, attached)
        }

        fun closeAll() {
            if (!closed.compareAndSet(false, true)) return
            try {
                connectTimeoutTask?.cancel(false)
            } catch (_: Throwable) {
            }
            try {
                heartbeatTask?.cancel(false)
            } catch (_: Throwable) {
            }
            heartbeatScheduler.shutdownNow()
            for (ch in channels.values.toList()) {
                try {
                    ch.abort()
                } catch (_: Throwable) {
                }
            }
            channels.clear()
            try {
                webSocket?.cancel()
            } catch (_: Throwable) {
            }
            channelWorkers.shutdownNow()
            done.countDown()
        }

        private fun end(reason: String, isFatal: Boolean) {
            if (!ended.compareAndSet(false, true)) return
            fatal = isFatal
            endReason = reason.take(160)
            done.countDown()
        }

        private fun sendText(text: String): Boolean {
            if (closed.get() || ended.get()) return false
            val ws = webSocket ?: return false
            val ok = try {
                ws.send(text)
            } catch (_: Exception) {
                false
            }
            if (!ok && !ended.get() && !closed.get()) end("relay connection closed", false)
            return ok
        }

        private fun sendBinary(frame: ByteArray): Boolean {
            if (closed.get() || ended.get()) return false
            val ws = webSocket ?: return false
            val ok = try {
                ws.send(frame.toByteString())
            } catch (_: Exception) {
                false
            }
            if (!ok && !ended.get() && !closed.get()) end("relay connection closed", false)
            return ok
        }

        private fun sendReset(conn: Long, code: String) {
            sendText(buildJsonObject {
                put("type", "reset")
                put("conn", conn)
                put("code", code)
            }.toString())
        }

        private fun startHeartbeat() {
            try {
                val task = Runnable {
                    if (closed.get() || ended.get()) return@Runnable
                    val now = System.currentTimeMillis()
                    if (now - lastReceived.get() > idleTimeoutMs) {
                        end("relay connection timed out", false)
                        webSocket?.cancel()
                        return@Runnable
                    }
                    sendText(buildJsonObject {
                        put("type", "ping")
                        put("time_sent", now)
                    }.toString())
                }
                heartbeatTask = heartbeatScheduler.scheduleAtFixedRate(task, heartbeatMs, heartbeatMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
            }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (closed.get() || ended.get() || !ctx.isCurrent()) {
                webSocket.cancel()
                return
            }
            this.webSocket = webSocket
            val selected = response.header("Sec-WebSocket-Protocol")
            if (selected == null || !selected.equals(SUBPROTOCOL, ignoreCase = true)) {
                end("relay refused the tunnel protocol", true)
                webSocket.close(1002, null)
                return
            }
            lastReceived.set(System.currentTimeMillis())
            val identity = identityRef.get()
            val attach = buildJsonObject {
                put("type", "attach")
                put("token", identity.token)
                put("transport", "ws")
                put("routes", JsonArray(listOf(JsonPrimitive(ROOT_ROUTE))))
                put("client", buildJsonObject {
                    put("version", CLIENT_VERSION)
                    put("max_conns", channelLimit)
                })
            }.toString()
            if (!sendText(attach)) {
                end("relay connection closed", false)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (closed.get() || ended.get()) return
            lastReceived.set(System.currentTimeMillis())
            val obj = try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return
            when (obj.str("type")) {
                "attached" -> {
                    if (attached) return
                    attached = true
                    heartbeatMs = (obj.long("heartbeat_ms") ?: DEFAULT_HEARTBEAT_MS).coerceAtLeast(1_000L)
                    idleTimeoutMs = (obj.long("idle_timeout_ms") ?: DEFAULT_IDLE_MS).coerceAtLeast(5_000L)
                    lastReceived.set(System.currentTimeMillis())
                    try {
                        connectTimeoutTask?.cancel(false)
                    } catch (_: Throwable) {
                    }
                    startHeartbeat()
                    onAttached()
                }
                "attach_error" -> {
                    when (val code = obj.str("code") ?: "unknown") {
                        "bad_token" -> end("relay rejected tunnel credentials", true)
                        "cert_not_ready" -> end("tunnel certificate is not ready", true)
                        "route_conflict" -> end("tunnel route is busy", false)
                        "too_many_routes" -> end("tunnel has too many routes", false)
                        else -> end("relay error: ${code.take(60)}", false)
                    }
                    webSocket.close(1000, null)
                }
                "open" -> handleOpen(obj)
                "end" -> {
                    val conn = obj.long("conn") ?: return
                    val ch = channels[conn] ?: return
                    if (!ch.deliver(Inbound.End)) {
                        if (channels[conn] === ch) channels.remove(conn)
                        ch.abort()
                        sendReset(conn, "upstream_io_error")
                    }
                }
                "reset" -> {
                    val conn = obj.long("conn") ?: return
                    channels.remove(conn)?.abort()
                }
                "ping" -> {
                    val timeSent = obj.long("time_sent") ?: 0L
                    sendText(buildJsonObject {
                        put("type", "pong")
                        put("time_sent", timeSent)
                    }.toString())
                }
                "pong" -> Unit
                "drain" -> {
                    end("relay is draining the connection", false)
                    webSocket.close(1000, null)
                }
                else -> Unit
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (closed.get() || ended.get()) return
            lastReceived.set(System.currentTimeMillis())
            if (!attached) return
            if (bytes.size < 4) return
            val b = bytes.toByteArray()
            val conn = ((b[0].toLong() and 0xffL) shl 24) or
                ((b[1].toLong() and 0xffL) shl 16) or
                ((b[2].toLong() and 0xffL) shl 8) or
                (b[3].toLong() and 0xffL)
            val ch = channels[conn] ?: return
            if (b.size == 4) return
            val payload = b.copyOfRange(4, b.size)
            if (!ch.deliver(Inbound.Data(payload))) {
                if (channels[conn] === ch) channels.remove(conn)
                ch.abort()
                sendReset(conn, "upstream_io_error")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (!ended.get()) end("relay closed the connection", false)
            try {
                webSocket.close(1000, null)
            } catch (_: Throwable) {
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (!ended.get()) end("relay connection closed", false)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (closed.get() || ended.get()) return
            val reason = when {
                response != null -> "relay rejected connection (HTTP ${response.code})"
                t is UnknownHostException -> "network unavailable"
                t is SocketTimeoutException || t is InterruptedIOException -> "relay connection timed out"
                t is SSLException -> "secure connection to relay failed"
                else -> "relay connection failed"
            }
            end(reason, false)
        }

        private fun handleOpen(obj: JsonObject) {
            val conn = obj.long("conn") ?: return
            val sni = obj.str("sni") ?: ""
            val identity = identityRef.get()
            val route = routeForSni(sni, identity.hostname)
            if (route != ROOT_ROUTE) {
                sendReset(conn, "unknown_route")
                return
            }
            if (!channelPermits.tryAcquire()) {
                sendReset(conn, "too_many_connections")
                return
            }
            val ch = Channel(conn)
            channels[conn]?.abort()
            channels[conn] = ch
            try {
                channelWorkers.execute { runChannel(ch) }
            } catch (_: RejectedExecutionException) {
                if (channels[conn] === ch) channels.remove(conn)
                ch.abort()
                channelPermits.release()
                sendReset(conn, "too_many_connections")
            }
        }

        // --- Per-connection TLS termination + local forwarding -----------------------------------

        private inner class Channel(val conn: Long) {
            private val closedFlag = AtomicBoolean(false)
            val inbound = ArrayBlockingQueue<Inbound>(INBOUND_QUEUE)
            val endSent = AtomicBoolean(false)
            @Volatile
            var feedRef: Socket? = null
            @Volatile
            var sslRef: SSLSocket? = null
            @Volatile
            var upstreamRef: Socket? = null
            @Volatile
            var feedReaderThread: Thread? = null

            fun isClosed(): Boolean = closedFlag.get() || closed.get() || ended.get()

            /**
             * Never blocks the relay's single WebSocket reader thread: a full per-channel queue
             * means this visitor is not draining, so the caller resets and aborts just that
             * channel instead of stalling every other channel for seconds.
             */
            fun deliver(item: Inbound): Boolean {
                if (closedFlag.get() || closed.get() || ended.get()) return true
                return inbound.offer(item)
            }

            fun abort() {
                if (!closedFlag.compareAndSet(false, true)) return
                closeQuietly(sslRef)
                closeQuietly(feedRef)
                closeQuietly(upstreamRef)
                inbound.clear()
                inbound.offer(Inbound.End)
            }
        }

        private fun runChannel(ch: Channel) {
            var server: SSLServerSocket? = null
            var ssl: SSLSocket? = null
            try {
                // A reset may have arrived before this task started; do not materialize sockets.
                if (ch.isClosed()) return
                val srv = tlsRef.get().context.serverSocketFactory
                    .createServerSocket(0, 1, LOOPBACK_V4) as SSLServerSocket
                server = srv
                val feed = Socket()
                feed.tcpNoDelay = true
                ch.feedRef = feed
                feed.connect(InetSocketAddress(LOOPBACK_V4, srv.localPort), 3_000)
                val sslSock = srv.accept() as SSLSocket
                ssl = sslSock
                ch.sslRef = sslSock
                try {
                    srv.close()
                } catch (_: IOException) {
                }
                server = null
                sslSock.useClientMode = false
                restrictProtocols(sslSock)
                sslSock.soTimeout = 20_000

                val inboundThread = Thread({ pumpInbound(ch, feed) }, "OmadeskTunnel-in-${ch.conn}")
                inboundThread.isDaemon = true
                inboundThread.start()

                val reader = Thread({ pumpFeedToBridge(ch, feed) }, "OmadeskTunnel-out-${ch.conn}")
                reader.isDaemon = true
                ch.feedReaderThread = reader
                reader.start()

                try {
                    sslSock.startHandshake()
                } catch (e: IOException) {
                    if (!ch.isClosed() && ctx.isCurrent()) sendReset(ch.conn, "upstream_io_error")
                    return
                }
                sslSock.soTimeout = 0
                if (ch.isClosed() || !ctx.isCurrent()) return

                val upstream = Socket()
                upstream.tcpNoDelay = true
                ch.upstreamRef = upstream
                try {
                    upstream.connect(InetSocketAddress(LOOPBACK_V4, localPort), 5_000)
                } catch (_: IOException) {
                    if (!ch.isClosed() && ctx.isCurrent()) sendReset(ch.conn, "upstream_connect_failed")
                    return
                }
                val upPump = Thread({ pumpUpstreamToTls(ch, upstream, sslSock) }, "OmadeskTunnel-up-${ch.conn}")
                upPump.isDaemon = true
                upPump.start()

                pumpTlsToUpstream(ch, sslSock, upstream)
                if (!ch.isClosed()) {
                    try {
                        upstream.shutdownOutput()
                    } catch (_: IOException) {
                    }
                }
                try {
                    upPump.join(10_000)
                } catch (_: InterruptedException) {
                }
            } catch (_: InterruptedException) {
            } catch (_: Exception) {
                if (!ch.isClosed() && ctx.isCurrent()) sendReset(ch.conn, "upstream_io_error")
            } finally {
                val reader = ch.feedReaderThread
                if (reader != null) {
                    try {
                        reader.join(1_500)
                    } catch (_: InterruptedException) {
                    }
                }
                ch.abort()
                if (channels[ch.conn] === ch) channels.remove(ch.conn)
                try {
                    server?.close()
                } catch (_: IOException) {
                }
                // Always return the capacity permit, even on a failed handshake or connect.
                channelPermits.release()
            }
        }

        private fun pumpInbound(ch: Channel, feed: Socket) {
            try {
                val output = feed.getOutputStream()
                while (true) {
                    val item = try {
                        ch.inbound.take()
                    } catch (_: InterruptedException) {
                        return
                    }
                    if (ch.isClosed()) return
                    when (item) {
                        is Inbound.Data -> {
                            if (item.bytes.isEmpty()) continue
                            output.write(item.bytes)
                            output.flush()
                        }
                        Inbound.End -> {
                            try {
                                feed.shutdownOutput()
                            } catch (_: IOException) {
                            }
                            return
                        }
                    }
                }
            } catch (_: Exception) {
                if (!ch.isClosed() && ctx.isCurrent()) {
                    sendReset(ch.conn, "upstream_io_error")
                    ch.abort()
                }
            }
        }

        private fun pumpFeedToBridge(ch: Channel, feed: Socket) {
            try {
                val input = feed.getInputStream()
                val buf = ByteArray(MAX_PAYLOAD)
                while (true) {
                    if (ch.isClosed()) return
                    val n = try {
                        input.read(buf)
                    } catch (e: IOException) {
                        if (ch.isClosed()) return
                        throw e
                    }
                    if (n < 0) {
                        if (ch.endSent.compareAndSet(false, true) && !ch.isClosed()) {
                            sendText(buildJsonObject {
                                put("type", "end")
                                put("conn", ch.conn)
                            }.toString())
                        }
                        return
                    }
                    if (n == 0) continue
                    val frame = ByteArray(4 + n)
                    frame[0] = (ch.conn ushr 24).toByte()
                    frame[1] = (ch.conn ushr 16).toByte()
                    frame[2] = (ch.conn ushr 8).toByte()
                    frame[3] = ch.conn.toByte()
                    System.arraycopy(buf, 0, frame, 4, n)
                    if (!sendBinary(frame)) return
                }
            } catch (_: Exception) {
                if (!ch.isClosed() && ctx.isCurrent()) {
                    sendReset(ch.conn, "upstream_io_error")
                    ch.abort()
                }
            }
        }

        private fun pumpUpstreamToTls(ch: Channel, upstream: Socket, ssl: SSLSocket) {
            try {
                val input = upstream.getInputStream()
                val output = ssl.getOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    if (ch.isClosed()) return
                    val n = try {
                        input.read(buf)
                    } catch (e: IOException) {
                        if (ch.isClosed()) return
                        throw e
                    }
                    if (n < 0) break
                    if (n == 0) continue
                    output.write(buf, 0, n)
                    output.flush()
                }
            } catch (_: Exception) {
                if (!ch.isClosed() && ctx.isCurrent()) {
                    sendReset(ch.conn, "upstream_io_error")
                    ch.abort()
                    return
                }
            } finally {
                if (!ch.isClosed()) {
                    try {
                        ssl.close()
                    } catch (_: IOException) {
                    }
                }
            }
        }

        private fun pumpTlsToUpstream(ch: Channel, ssl: SSLSocket, upstream: Socket) {
            try {
                val input = ssl.getInputStream()
                val output = upstream.getOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    if (ch.isClosed()) return
                    val n = try {
                        input.read(buf)
                    } catch (e: IOException) {
                        if (ch.isClosed()) return
                        throw e
                    }
                    if (n < 0) return
                    if (n == 0) continue
                    output.write(buf, 0, n)
                    output.flush()
                }
            } catch (_: Exception) {
                if (!ch.isClosed() && ctx.isCurrent()) sendReset(ch.conn, "upstream_io_error")
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Certificates, keys and PEM/DER helpers (pure JCA; no extra dependencies)
    // ---------------------------------------------------------------------------------------------

    private fun generateKeyAndCsr(hostname: String): GeneratedKey {
        try {
            val generator = KeyPairGenerator.getInstance("EC")
            try {
                generator.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            } catch (_: Exception) {
                generator.initialize(ECGenParameterSpec("prime256v1"), SecureRandom())
            }
            val keyPair = generator.generateKeyPair()
            val privateDer = keyPair.private.encoded ?: throw TunnelError("could not generate tunnel key")
            val publicSpki = keyPair.public.encoded ?: throw TunnelError("could not generate tunnel key")
            val privatePem = pemEncode("PRIVATE KEY", privateDer)
            val csrPem = buildCsrPem(hostname, keyPair, publicSpki)
            return GeneratedKey(privatePem, csrPem)
        } catch (e: TunnelError) {
            throw e
        } catch (_: GeneralSecurityException) {
            throw TunnelError("could not generate tunnel key")
        } catch (_: Exception) {
            throw TunnelError("could not generate tunnel key")
        }
    }

    private fun buildCsrPem(hostname: String, keyPair: KeyPair, publicSpki: ByteArray): String {
        try {
            val commonName = Der.seq(Der.oid("2.5.4.3"), Der.utf8(hostname))
            val subject = Der.seq(Der.set(commonName))
            val altNames = Der.seq(
                Der.oid("2.5.29.17"),
                Der.octetString(Der.seq(Der.dns(hostname), Der.dns("*.$hostname"))),
            )
            val extensionRequest = Der.seq(
                Der.oid("1.2.840.113549.1.9.14"),
                Der.set(Der.seq(altNames)),
            )
            val attributes = Der.tlv(0xA0, extensionRequest)
            val info = Der.seq(
                Der.tlv(0x02, byteArrayOf(0)),
                subject,
                publicSpki,
                attributes,
            )
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(keyPair.private)
            signer.update(info)
            val signature = signer.sign()
            val algorithm = Der.seq(Der.oid("1.2.840.10045.4.3.2"))
            val csr = Der.seq(info, algorithm, Der.bitString(signature))
            return pemEncode("CERTIFICATE REQUEST", csr)
        } catch (_: GeneralSecurityException) {
            throw TunnelError("could not create tunnel certificate request")
        }
    }

    private fun buildSslContext(identity: TunnelIdentity): SSLContext {
        try {
            val keyBlock = pemDecodeAll(identity.privateKeyPem).firstOrNull { it.first.contains("PRIVATE KEY") }
                ?.second ?: throw TunnelError("stored tunnel key is missing")
            val privateKey = try {
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyBlock))
            } catch (_: GeneralSecurityException) {
                throw TunnelError("stored tunnel key is invalid")
            }
            val certFactory = CertificateFactory.getInstance("X.509")
            val certificates = ArrayList<X509Certificate>()
            val seen = HashSet<String>()
            for ((label, der) in pemDecodeAll(identity.certificatePem) + pemDecodeAll(identity.chainPem)) {
                if (!label.contains("CERTIFICATE")) continue
                val cert = certFactory.generateCertificate(der.inputStream()) as? X509Certificate ?: continue
                val fingerprint = Base64.getEncoder().encodeToString(cert.encoded)
                if (seen.add(fingerprint)) certificates.add(cert)
            }
            if (certificates.isEmpty()) throw TunnelError("stored tunnel certificate is missing")
            val password = randomPassword()
            val keyStore = KeyStore.getInstance("PKCS12")
            keyStore.load(null, null)
            keyStore.setKeyEntry("tunnel", privateKey, password, certificates.toTypedArray())
            val kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(keyStore, password)
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(kmf.keyManagers, null, SecureRandom())
            return sslContext
        } catch (e: TunnelError) {
            throw e
        } catch (_: GeneralSecurityException) {
            throw TunnelError("stored tunnel certificate is invalid")
        } catch (_: Exception) {
            throw TunnelError("stored tunnel certificate is invalid")
        }
    }

    private fun randomPassword(): CharArray {
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return CharArray(bytes.size) { i -> alphabet[(bytes[i].toInt() and 0xff) % alphabet.length] }
    }

    private fun pemDecodeAll(text: String): List<Pair<String, ByteArray>> {
        val out = ArrayList<Pair<String, ByteArray>>()
        for (match in PEM_REGEX.findAll(text)) {
            val label = match.groupValues[1]
            val body = match.groupValues[2].filterNot { it.isWhitespace() }
            if (body.isEmpty()) continue
            val der = try {
                Base64.getDecoder().decode(body)
            } catch (_: IllegalArgumentException) {
                throw TunnelError("stored tunnel credentials are unreadable")
            }
            out.add(label to der)
        }
        return out
    }

    private fun pemEncode(label: String, der: ByteArray): String {
        val base64 = Base64.getEncoder().encodeToString(der)
        val sb = StringBuilder(base64.length + base64.length / 64 + 64)
        sb.append("-----BEGIN ").append(label).append("-----\n")
        var i = 0
        while (i < base64.length) {
            val end = minOf(i + 64, base64.length)
            sb.append(base64, i, end).append('\n')
            i = end
        }
        sb.append("-----END ").append(label).append("-----\n")
        return sb.toString()
    }

    private companion object {
        const val API_BASE = "https://opentunnel.xyz"
        const val WS_BASE = "wss://opentunnel.xyz"
        const val CLIENT_VERSION = "0.7.0"
        const val SUBPROTOCOL = "opentunnel"
        const val ROOT_ROUTE = "@"
        const val MAX_PAYLOAD = 32 * 1024
        const val INBOUND_QUEUE = RemoteTunnelPolicy.INBOUND_QUEUE
        const val API_RETRIES = 6
        const val API_RETRY_BASE_MS = 250L
        const val API_RETRY_MAX_MS = 8_000L
        const val CERT_POLL_MS = 2_000L
        const val CERT_POLL_MAX_ATTEMPTS = 150
        const val CONNECT_TIMEOUT_MS = 12_000L
        const val DEFAULT_HEARTBEAT_MS = 15_000L
        const val DEFAULT_IDLE_MS = 45_000L
        const val RECONNECT_MIN_MS = 250L
        const val RECONNECT_MAX_MS = 30_000L
        const val RENEWAL_CHECK_FRESH_MS = 12 * 60 * 60 * 1000L
        const val RENEWAL_WINDOW_SECONDS = 30L * 24 * 60 * 60
        val JSON_MEDIA = "application/json".toMediaType()
        val apiClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
        val wsClient: OkHttpClient by lazy {
            apiClient.newBuilder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(0, TimeUnit.SECONDS)
                .build()
        }
        val PROFILE_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
        val TUNNEL_ID_REGEX = Regex("^[a-z0-9-]{1,63}$")
        val HOSTNAME_REGEX = Regex("^[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?$")
        val PEM_REGEX = Regex("-----BEGIN ([A-Z0-9 ]+)-----([\\s\\S]*?)-----END \\1-----")
        val random = SecureRandom()
        val LOOPBACK_V4: InetAddress = InetAddress.getByName("127.0.0.1")

        fun daemonFactory(name: String): ThreadFactory = ThreadFactory { runnable ->
            Thread(runnable, name).apply { isDaemon = true }
        }

        fun closeQuietly(socket: Socket?) {
            try {
                socket?.close()
            } catch (_: Throwable) {
            }
        }

        fun restrictProtocols(ssl: SSLSocket) {
            val supported = try {
                ssl.supportedProtocols?.toSet() ?: emptySet()
            } catch (_: Exception) {
                emptySet()
            }
            val chosen = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }
            if (chosen.isNotEmpty()) {
                try {
                    ssl.enabledProtocols = chosen.toTypedArray()
                } catch (_: Exception) {
                }
            }
        }

        fun routeForSni(sni: String, hostname: String): String? {
            val name = sni.lowercase(Locale.ROOT)
            val host = hostname.lowercase(Locale.ROOT)
            if (name == host) return ROOT_ROUTE
            if (!name.endsWith(".$host")) return null
            val label = name.removeSuffix(".$host")
            if (label.isEmpty() || label.length > 63) return null
            if (label.first() == '-' || label.last() == '-') return null
            if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return null
            return label
        }

        fun parseExpiry(expiry: String): Instant? {
            if (expiry.isBlank()) return null
            return try {
                OffsetDateTime.parse(expiry).toInstant()
            } catch (_: Exception) {
                try {
                    Instant.parse(expiry)
                } catch (_: Exception) {
                    null
                }
            }
        }

        fun isExpired(expiry: String): Boolean {
            val instant = parseExpiry(expiry) ?: return true
            return !instant.isAfter(Instant.now())
        }

        fun renewalDue(expiry: String): Boolean {
            val instant = parseExpiry(expiry) ?: return true
            val remaining = instant.epochSecond - Instant.now().epochSecond
            return remaining < RENEWAL_WINDOW_SECONDS
        }

        fun friendlyError(t: Throwable): String {
            val msg = when (t) {
                is TunnelError -> t.message
                is UnknownHostException -> "network unavailable"
                is SocketTimeoutException -> "network timed out"
                is SSLException -> "secure connection failed"
                is IOException -> "network error"
                is GeneralSecurityException -> "certificate setup failed"
                else -> t.message
            }
            return (msg ?: "unknown error").trim().take(120).ifBlank { "unknown error" }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Small data holders, storage, DER writer
    // ---------------------------------------------------------------------------------------------

    private class TunnelError(
        message: String,
        val transient: Boolean = false,
        val tag: String? = null,
        val status: Int = 0,
    ) : Exception(message)

    private class CancelledException : Exception()

    private data class CreatedTunnel(val id: String, val hostname: String, val token: String)

    private data class GeneratedKey(val privateKeyPem: String, val csrPem: String)

    private data class PendingIdentity(
        val id: String,
        val hostname: String,
        val token: String,
        val privateKeyPem: String,
        val csrPem: String,
    )

    private data class TunnelIdentity(
        val id: String,
        val hostname: String,
        val token: String,
        val privateKeyPem: String,
        val certificatePem: String,
        val chainPem: String,
        val expiry: String,
    )

    private class TlsMaterial(val identity: TunnelIdentity, val context: SSLContext)

    private sealed interface CertResult {
        data class Ready(val certificate: String, val chain: String, val expiry: String) : CertResult
        data class Failed(val reason: String) : CertResult
        data object Pending : CertResult
    }

    private sealed interface Inbound {
        data class Data(val bytes: ByteArray) : Inbound
        data object End : Inbound
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private inner class TunnelStorage(private val root: File, profile: String) {
        private val dir = File(root, profile)

        fun removeProfile() {
            try {
                dir.deleteRecursively()
            } catch (_: Throwable) {
            }
        }

        fun loadIdentity(): TunnelIdentity? {
            val metaFile = File(dir, "tunnel.json")
            if (!metaFile.isFile) return null
            val meta = readJson(metaFile)
            val id = meta.str("id") ?: throw incomplete()
            val hostname = meta.str("hostname") ?: throw incomplete()
            val expiry = meta.str("certificateExpiry") ?: ""
            val token = readText(File(dir, "token"))?.trim()?.takeIf { it.isNotEmpty() } ?: throw incomplete()
            val key = readText(File(dir, "private-key.pem"))?.takeIf { it.isNotBlank() } ?: throw incomplete()
            val cert = readText(File(dir, "certificate.pem"))?.takeIf { it.isNotBlank() } ?: throw incomplete()
            val chain = readText(File(dir, "chain.pem")) ?: ""
            return TunnelIdentity(id, hostname, token, key, cert, chain, expiry)
        }

        fun loadPending(): PendingIdentity? {
            val metaFile = File(dir, "pending.json")
            if (!metaFile.isFile) return null
            val meta = readJson(metaFile)
            val id = meta.str("id") ?: throw incomplete()
            val hostname = meta.str("hostname") ?: throw incomplete()
            val csr = meta.str("csr") ?: throw incomplete()
            val token = readText(File(dir, "token"))?.trim()?.takeIf { it.isNotEmpty() } ?: throw incomplete()
            val key = readText(File(dir, "private-key.pem"))?.takeIf { it.isNotBlank() } ?: throw incomplete()
            return PendingIdentity(id, hostname, token, key, csr)
        }

        fun savePending(pending: PendingIdentity) {
            writeSecret("token", pending.token + "\n")
            writeSecret("private-key.pem", pending.privateKeyPem)
            val meta = buildJsonObject {
                put("id", pending.id)
                put("hostname", pending.hostname)
                put("csr", pending.csrPem)
            }.toString() + "\n"
            writeSecret("pending.json", meta)
            // The old identity, if any, no longer matches the new key; remove it so a restart resumes pending.
            for (stale in listOf("tunnel.json", "certificate.pem", "chain.pem")) {
                try {
                    File(dir, stale).delete()
                } catch (_: Throwable) {
                }
            }
        }

        fun saveIdentity(identity: TunnelIdentity) {
            writeSecret("token", identity.token + "\n")
            writeSecret("private-key.pem", identity.privateKeyPem)
            writeSecret("certificate.pem", identity.certificatePem)
            writeSecret("chain.pem", identity.chainPem)
            val meta = buildJsonObject {
                put("id", identity.id)
                put("hostname", identity.hostname)
                put("certificateExpiry", identity.expiry)
            }.toString() + "\n"
            writeSecret("tunnel.json", meta)
            try {
                File(dir, "pending.json").delete()
            } catch (_: Throwable) {
            }
        }

        private fun incomplete(): TunnelError = TunnelError("stored tunnel credentials are incomplete")

        private fun readJson(file: File): JsonObject {
            val text = readText(file) ?: throw TunnelError("stored tunnel credentials are unreadable")
            return try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: throw TunnelError("stored tunnel credentials are unreadable")
        }

        private fun readText(file: File): String? {
            if (!file.isFile) return null
            return try {
                file.readText(Charsets.UTF_8)
            } catch (_: IOException) {
                throw TunnelError("stored tunnel credentials are unreadable")
            }
        }

        private fun writeSecret(name: String, content: String) {
            ensureDir()
            val target = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.fd.sync()
                }
                try {
                    Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------"))
                } catch (_: Throwable) {
                }
                if (!tmp.renameTo(target)) {
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) throw TunnelError("could not save tunnel credentials")
                }
            } catch (e: TunnelError) {
                tmp.delete()
                throw e
            } catch (_: IOException) {
                tmp.delete()
                throw TunnelError("could not save tunnel credentials")
            }
        }

        private fun ensureDir() {
            if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) {
                throw TunnelError("could not create tunnel storage")
            }
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                throw TunnelError("could not create tunnel storage")
            }
            try {
                Files.setPosixFilePermissions(root.toPath(), PosixFilePermissions.fromString("rwx------"))
                Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
            } catch (_: Throwable) {
            }
        }
    }

    /** Minimal DER writer for the PKCS#10 certificate request (CN + SAN hostname and wildcard). */
    private object Der {
        fun tlv(tag: Int, content: ByteArray): ByteArray {
            val length = lengthBytes(content.size)
            val out = ByteArray(1 + length.size + content.size)
            out[0] = tag.toByte()
            System.arraycopy(length, 0, out, 1, length.size)
            System.arraycopy(content, 0, out, 1 + length.size, content.size)
            return out
        }

        private fun lengthBytes(size: Int): ByteArray {
            if (size < 0x80) return byteArrayOf(size.toByte())
            val bytes = ArrayList<Byte>()
            var n = size
            while (n > 0) {
                bytes.add((n and 0xff).toByte())
                n = n ushr 8
            }
            val out = ByteArray(bytes.size + 1)
            out[0] = (0x80 or bytes.size).toByte()
            for (i in bytes.indices) out[i + 1] = bytes[bytes.size - 1 - i]
            return out
        }

        fun concat(parts: List<ByteArray>): ByteArray {
            var total = 0
            for (p in parts) total += p.size
            val out = ByteArray(total)
            var offset = 0
            for (p in parts) {
                System.arraycopy(p, 0, out, offset, p.size)
                offset += p.size
            }
            return out
        }

        fun seq(vararg parts: ByteArray): ByteArray = tlv(0x30, concat(parts.toList()))

        fun set(vararg parts: ByteArray): ByteArray = tlv(0x31, concat(parts.toList()))

        fun utf8(value: String): ByteArray = tlv(0x0C, value.toByteArray(Charsets.UTF_8))

        fun dns(value: String): ByteArray = tlv(0x82, value.toByteArray(Charsets.US_ASCII))

        fun octetString(value: ByteArray): ByteArray = tlv(0x04, value)

        fun bitString(value: ByteArray): ByteArray = tlv(0x03, concat(listOf(byteArrayOf(0), value)))

        fun oid(dotted: String): ByteArray {
            val parts = dotted.split('.').map { it.toLong() }
            val bytes = ArrayList<Byte>()
            bytes.add((parts[0] * 40 + parts[1]).toByte())
            for (arc in parts.drop(2)) {
                val tmp = ArrayList<Byte>()
                var v = arc
                tmp.add((v and 0x7f).toByte())
                v = v ushr 7
                while (v > 0) {
                    tmp.add(((v and 0x7f) or 0x80).toByte())
                    v = v ushr 7
                }
                for (i in tmp.indices.reversed()) bytes.add(tmp[i])
            }
            return tlv(0x06, bytes.toByteArray())
        }
    }
}

/**
 * Pure limits and backoff policy for [RemoteTunnel], extracted so the JVM tests can pin the
 * amplification bound and the certificate-refresh backoff without opening sockets.
 */
internal object RemoteTunnelPolicy {
    /** Concurrent visitor channels a tunnel accepts by default. Each one costs sockets + threads. */
    const val DEFAULT_MAX_CONNECTIONS = 32

    /** Absolute ceiling even if a caller asks for more. */
    const val HARD_MAX_CONNECTIONS = 64

    /** Per-channel inbound frames buffered before the channel is reset (backpressure bound). */
    const val INBOUND_QUEUE = 16

    private const val RENEWAL_RETRY_BASE_MS = 60_000L
    private const val RENEWAL_RETRY_MAX_MS = 15 * 60_000L

    fun clampMaxConnections(requested: Int): Int =
        requested.coerceIn(1, HARD_MAX_CONNECTIONS)

    /**
     * Delay before the next certificate-renewal poll after [failures] consecutive failures:
     * one minute, doubling up to a 15-minute cap. Zero failures keeps the one-minute cadence.
     */
    fun renewalRetryDelayMs(failures: Int): Long {
        val shift = failures.coerceIn(0, 8)
        return minOf(RENEWAL_RETRY_BASE_MS shl shift, RENEWAL_RETRY_MAX_MS)
    }
}
