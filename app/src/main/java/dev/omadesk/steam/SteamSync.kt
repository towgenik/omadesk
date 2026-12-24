package dev.omadesk.steam

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.omadesk.DeskService
import dev.omadesk.config.Prefs
import dev.omadesk.we.WeImportException
import dev.omadesk.we.WeStore
import `in`.dragonbra.javasteam.depotdownloader.DepotDownloader
import `in`.dragonbra.javasteam.depotdownloader.IDownloadListener
import `in`.dragonbra.javasteam.depotdownloader.data.DownloadItem
import `in`.dragonbra.javasteam.depotdownloader.data.PubFileItem
import `in`.dragonbra.javasteam.enums.EOSType
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.networking.steam3.ProtocolTypes
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesPublishedfileSteamclient.CPublishedFile_GetUserFiles_Request
import `in`.dragonbra.javasteam.rpc.service.PublishedFile
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.steam.authentication.AuthenticationException
import `in`.dragonbra.javasteam.steam.authentication.CredentialsAuthSession
import `in`.dragonbra.javasteam.steam.authentication.IChallengeUrlChanged
import `in`.dragonbra.javasteam.steam.authentication.IAuthenticator
import `in`.dragonbra.javasteam.steam.authentication.QrAuthSession
import `in`.dragonbra.javasteam.steam.authentication.SteamAuthentication
import `in`.dragonbra.javasteam.steam.handlers.steamapps.License
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** One subscribed Wallpaper Engine Workshop item shown in the optional Steam browser. */
data class SteamWorkshopItem(
    val id: Long,
    val title: String,
    val sizeBytes: Long,
    val fileType: Int,
    val updatedAt: Long,
    val isCollection: Boolean = false,
)

/** Immutable snapshot of the optional Steam sign-in / Workshop browser. */
data class SteamUiState(
    val phase: Phase = Phase.SIGNED_OUT,
    val qrUrl: String? = null,
    val accountName: String? = null,
    val ownsWallpaperEngine: Boolean = false,
    val items: List<SteamWorkshopItem> = emptyList(),
    val savedLogin: Boolean = false,
    val downloadingId: Long? = null,
    val downloadProgress: Int? = null, // 0..100 or null
    val status: String = "",
    /** Steam Guard challenge while [Phase.AWAIT_GUARD]; never contains codes or passwords. */
    val guard: SteamGuard? = null,
) {
    enum class Phase { SIGNED_OUT, CONNECTING, QR, SIGNING_IN, AWAIT_GUARD, READY, DOWNLOADING, ERROR }

    data class SteamGuard(
        val type: Type,
        val hint: String? = null,
        val invalidCode: Boolean = false,
    ) {
        enum class Type { EMAIL_CODE, DEVICE_CODE, DEVICE_CONFIRMATION }
    }
}

/**
 * Optional, opt-in sync of the user's own Wallpaper Engine Workshop subscriptions.
 *
 * Uses MIT JavaSteam over Steam's WebSocket CM with Steam QR sign-in or an account name and
 * password (+ Steam Guard). A password and guard code are used only for the in-memory Steam
 * authentication call and are never stored, logged or written to preferences; Steam Guard machine
 * tokens (`newGuardData`) are ignored. The only persisted credential is the encrypted refresh
 * token. No uploads and no telemetry. The user's own Steam account must present an app ownership
 * ticket for Wallpaper Engine (app 431960) before any subscriptions are listed or any item is
 * downloaded. One [DepotDownloader] runs per item into private staging; the result is imported
 * through [WeStore.importDirectory] and selected as the desktop wallpaper.
 *
 * All blocking work runs off the main thread. State snapshots are delivered to [listener] on the
 * main looper. [close] is safe to call from the main thread and keeps the saved refresh token.
 */
class SteamSync(context: Context) {
    private val app: Context = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tokenStore = SteamTokenStore(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val stateLock = Any()
    private val controlLock = Any()
    private val httpLock = Any()
    private val fgsLock = Any()

    /**
     * Serializes session-generation bumps against saving the refresh token, so a login that
     * finishes concurrently with logout/cancel/close can never persist a token afterwards.
     */
    private val tokenGate = Any()

    @Volatile
    private var state = SteamUiState(savedLogin = tokenStore.hasSaved())

    /** Invoked on the main looper (immediately when already on main) after every state change. */
    @Volatile
    var listener: ((SteamUiState) -> Unit)? = null

    private val generation = AtomicLong(0L)

    // Everything below is guarded by controlLock unless marked volatile.
    @Volatile
    private var closed = false
    private var loginJob: Job? = null
    private var subsJob: Job? = null
    private var downloadJob: Job? = null
    private var downloadCancelToken: DownloadCancelToken? = null
    private var activeConn: Connection? = null
    private var guardRequest: GuardRequest? = null

    // Foreground-service bookkeeping (fgsLock guards the mirror of the service state).
    private var fgsActive = false
    private var fgsText = ""

    // Guarded by httpLock.
    private var httpClientInstance: OkHttpClient? = null

    init {
        Prefs.init(app)
        SteamFgs.register(this)
    }

    fun currentState(): SteamUiState = state

    fun hasSavedLogin(): Boolean = tokenStore.hasSaved()

    /**
     * Reconnects with the encrypted saved refresh token and reloads ownership + subscriptions.
     * Returns true when a reconnect was started (or a live signed-in session is already active),
     * false when there is no saved token or another sign-in is already running.
     */
    fun restoreSavedSession(): Boolean {
        if (closed) return false
        val phase = state.phase
        if (phase == SteamUiState.Phase.READY || phase == SteamUiState.Phase.DOWNLOADING) {
            val live = synchronized(controlLock) {
                val c = activeConn
                c != null && c.loggedOnOk && c.client.isConnected
            }
            if (live) return true
        }
        val busy = synchronized(controlLock) {
            if (closed) return false
            loginJob?.isActive == true
        }
        if (busy) return false
        if (!tokenStore.hasSaved()) return false
        startSession(
            SteamUiState(
                phase = SteamUiState.Phase.CONNECTING,
                status = "Signing in with your saved Steam login…",
            )
        ) { gen -> runRestore(gen) }
        return true
    }

    /**
     * Starts a fresh Steam connection and QR sign-in. The QR URL is published through
     * [SteamUiState.qrUrl] (and updated if Steam rotates the challenge URL).
     */
    fun beginQrLogin() {
        startSession(
            SteamUiState(
                phase = SteamUiState.Phase.CONNECTING,
                status = "Connecting to Steam…",
            )
        ) { gen -> runQrLogin(gen) }
    }

    /**
     * Starts a fresh Steam connection and signs in with an account name and password.
     *
     * [password] is consumed and zeroed before this method returns; a single immutable `String`
     * copy is handed to JavaSteam for the authentication call only. The password never enters
     * [SteamUiState], preferences, logs or saved instance state. If Steam Guard is required the
     * state moves to [SteamUiState.Phase.AWAIT_GUARD]; [submitGuardCode] supplies a one-time code
     * (or the user confirms in Steam Mobile for a device-confirmation prompt).
     */
    fun beginCredentialLogin(username: String, password: CharArray) {
        val user = username.trim()
        val secret = try {
            if (user.isEmpty() || password.isEmpty()) null else OneShotSecret(String(password))
        } finally {
            password.fill('\u0000')
        }
        if (secret == null) {
            setState { it.copy(status = "Enter your Steam account name and password.") }
            return
        }
        startSession(
            SteamUiState(
                phase = SteamUiState.Phase.CONNECTING,
                status = "Connecting to Steam…",
            )
        ) { gen -> runCredentialLogin(gen, user, secret) }
    }

    /**
     * Supplies the Steam Guard code requested by [SteamUiState.guard]. [code] is zeroed after
     * being read; it is never persisted or placed in state.
     */
    fun submitGuardCode(code: CharArray) {
        val text = try {
            SteamDownloadSupport.normalizeGuardCode(String(code))
        } finally {
            code.fill('\u0000')
        }
        if (text.isEmpty() || closed) return
        val request = synchronized(controlLock) {
            val r = guardRequest
            guardRequest = null
            r
        } ?: return
        setState {
            if (it.phase != SteamUiState.Phase.AWAIT_GUARD) it
            else it.copy(
                phase = SteamUiState.Phase.SIGNING_IN,
                guard = null,
                status = "Checking Steam Guard code…",
            )
        }
        request.code.complete(text)
    }

    /** Cancels an in-flight connect/QR/login (or download) and disconnects; saved token stays. */
    fun cancelLogin() {
        if (closed) return
        val jobs: List<Job>
        val conn: Connection?
        val guard: GuardRequest?
        synchronized(tokenGate) { generation.incrementAndGet() }
        synchronized(controlLock) {
            jobs = takeJobsLocked()
            conn = activeConn
            activeConn = null
            guard = takeGuardLocked()
        }
        guard?.code?.cancel(true)
        jobs.forEach { it.cancel() }
        conn?.let { stopConnectionInBackground(it) }
        setState {
            SteamUiState(
                phase = SteamUiState.Phase.SIGNED_OUT,
                status = "Sign-in cancelled.",
            )
        }
    }

    /** Reloads the subscribed Workshop items while signed in and owning Wallpaper Engine. */
    fun refreshSubscriptions() {
        var gen = 0L
        var conn: Connection? = null
        var staleJobs: List<Job> = emptyList()
        var staleConn: Connection? = null
        synchronized(controlLock) {
            if (closed) return
            val s = state
            if (s.phase != SteamUiState.Phase.READY || !s.ownsWallpaperEngine) return
            if (subsJob?.isActive == true) return
            val c = activeConn
            if (c == null || !c.loggedOnOk || !c.client.isConnected) {
                synchronized(tokenGate) { generation.incrementAndGet() }
                staleJobs = takeJobsLocked()
                staleConn = activeConn
                activeConn = null
            } else {
                gen = generation.get()
                conn = c
            }
        }
        val liveConn = conn
        if (liveConn == null) {
            staleJobs.forEach { it.cancel() }
            staleConn?.let { stopConnectionInBackground(it) }
            setState {
                it.copy(
                    phase = SteamUiState.Phase.ERROR,
                    qrUrl = null,
                    status = CONNECTION_LOST_STATUS,
                )
            }
            return
        }
        val job = scope.launch {
            try {
                val user = liveConn.client.getHandler(SteamUser::class.java)
                    ?: throw SteamFailure("Steam user handler unavailable.")
                val items = fetchSubscriptions(liveConn, user)
                if (isCurrent(gen) && state.phase == SteamUiState.Phase.READY) {
                    setState {
                        if (it.phase != SteamUiState.Phase.READY) it
                        else it.copy(
                            items = items,
                            status = "Signed in as ${it.accountName ?: "Steam user"}",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (isCurrent(gen) && state.phase == SteamUiState.Phase.READY) {
                    setState {
                        if (it.phase != SteamUiState.Phase.READY) it
                        else it.copy(
                            status = "Signed in as ${it.accountName ?: "Steam user"}. Couldn't refresh Workshop subscriptions: ${userMessage(t)}",
                        )
                    }
                }
            }
        }
        synchronized(controlLock) {
            if (!closed && generation.get() == gen && state.phase == SteamUiState.Phase.READY) {
                if (subsJob?.isActive == true) job.cancel() else subsJob = job
            } else {
                job.cancel()
            }
        }
        job.invokeOnCompletion { mainHandler.post { updateForeground() } }
        updateForeground()
    }

    /**
     * Downloads one subscribed Workshop wallpaper with DepotDownloader, imports it into the
     * local library and activates it as the desktop wallpaper. Collections and non-wallpaper
     * file types are rejected with a short status.
     */
    fun downloadAndImport(item: SteamWorkshopItem) {
        var conn: Connection? = null
        var gen = 0L
        var cancelToken: DownloadCancelToken? = null
        var rejectMessage: String? = null
        var lostConnection = false
        synchronized(controlLock) {
            if (closed) return
            val s = state
            val prior = downloadJob
            if ((prior != null && !prior.isCompleted) || s.phase == SteamUiState.Phase.DOWNLOADING) return
            if (s.phase != SteamUiState.Phase.READY || !s.ownsWallpaperEngine) return
            val c = activeConn
            if (c == null || !c.loggedOnOk || !c.client.isConnected) {
                lostConnection = true
            } else if (item.id <= 0L) {
                rejectMessage = "Invalid Workshop item."
            } else if (s.items.none { it.id == item.id }) {
                rejectMessage = "This Workshop item is not in your subscriptions."
            } else if (item.isCollection || !SteamDownloadSupport.isWorkshopWallpaper(item.fileType)) {
                rejectMessage = SteamDownloadSupport.UNSUPPORTED_ITEM_MESSAGE
            } else {
                conn = c
                gen = generation.get()
                cancelToken = DownloadCancelToken().also { downloadCancelToken = it }
            }
        }
        if (lostConnection) {
            val old = synchronized(controlLock) {
                val c = activeConn
                activeConn = null
                c
            }
            old?.let { stopConnectionInBackground(it) }
            setState {
                it.copy(
                    phase = SteamUiState.Phase.ERROR,
                    qrUrl = null,
                    downloadingId = null,
                    downloadProgress = null,
                    status = CONNECTION_LOST_STATUS,
                )
            }
            return
        }
        val reject = rejectMessage
        if (reject != null) {
            setState { it.copy(status = reject) }
            return
        }
        val c = conn ?: return
        val token = cancelToken ?: return
        val title = item.title.trim().ifEmpty { "Workshop item ${item.id}" }
        setState {
            it.copy(
                phase = SteamUiState.Phase.DOWNLOADING,
                qrUrl = null,
                downloadingId = item.id,
                downloadProgress = 0,
                status = "Downloading $title…",
            )
        }
        val job = scope.launch { runDownload(gen, item, c, token) }
        synchronized(controlLock) {
            if (!closed && generation.get() == gen) {
                downloadCancelToken = token
                downloadJob = job
                if (token.cancelled.get()) job.cancel()
            } else {
                job.cancel()
            }
        }
        job.invokeOnCompletion { mainHandler.post { updateForeground() } }
        updateForeground()
    }

    /** Clears the saved refresh token, cancels any job, disconnects and returns to SIGNED_OUT. */
    fun logout() {
        if (closed) return
        val jobs: List<Job>
        val conn: Connection?
        val guard: GuardRequest?
        // Bump the generation first (gated with token saves) so no in-flight login can save a
        // token after this logout clears it.
        synchronized(tokenGate) { generation.incrementAndGet() }
        synchronized(controlLock) {
            jobs = takeJobsLocked()
            conn = activeConn
            activeConn = null
            guard = takeGuardLocked()
        }
        guard?.code?.cancel(true)
        jobs.forEach { it.cancel() }
        conn?.let { stopConnectionInBackground(it) }
        tokenStore.clear()
        setState {
            SteamUiState(
                phase = SteamUiState.Phase.SIGNED_OUT,
                status = "Signed out.",
            )
        }
    }

    /** Cancels jobs, closes the downloader/Steam client/pump threads; keeps the saved token. */
    fun close() {
        if (closed) return
        val jobs: List<Job>
        val conn: Connection?
        val guard: GuardRequest?
        // close() keeps any token that a just-finished login may still be saving, so it does not
        // need to wait on tokenGate (which can be held during AndroidKeyStore I/O).
        closed = true
        generation.incrementAndGet()
        synchronized(controlLock) {
            jobs = takeJobsLocked()
            conn = activeConn
            activeConn = null
            guard = takeGuardLocked()
        }
        guard?.code?.cancel(true)
        jobs.forEach { it.cancel() }
        conn?.let { stopConnectionInBackground(it) }
        scope.cancel()
        val http = synchronized(httpLock) { httpClientInstance }
        if (http != null) {
            val t = Thread({
                try {
                    http.connectionPool.evictAll()
                } catch (_: Throwable) {
                }
            }, "omadesk-steam-http-close")
            t.isDaemon = true
            t.start()
        }
        setState {
            SteamUiState(
                phase = SteamUiState.Phase.SIGNED_OUT,
                status = if (tokenStore.hasSaved()) "Disconnected. Saved Steam login is kept." else "Disconnected.",
            )
        }
        updateForeground()
        SteamFgs.unregister(this)
    }

    // ---------------------------------------------------------------------------------------------
    // Foreground service (dataSync) for background network while an operation is active

    private fun updateForeground() {
        val need: Boolean
        val text: String
        synchronized(controlLock) {
            val s = state
            val subsBusy = subsJob?.isActive == true
            need = SteamSyncOperationPolicy.needsForeground(closed, s.phase, subsBusy)
            text = SteamSyncOperationPolicy.notificationText(s, subsBusy)
        }
        var failed = false
        synchronized(fgsLock) {
            if (need == fgsActive && (!need || text == fgsText)) return
            if (need) {
                if (SteamFgs.start(app, text)) {
                    fgsActive = true
                    fgsText = text
                } else {
                    // Android refused the foreground service (for example a background start).
                    // Never keep a network operation running without background network protection.
                    fgsActive = false
                    fgsText = ""
                    failed = true
                }
            } else {
                fgsActive = false
                fgsText = ""
                SteamFgs.stop(app)
            }
        }
        if (failed) onForegroundUnavailable()
    }

    /** Foreground service could not be started: stop active work with a clear, retryable error. */
    internal fun onForegroundUnavailable() {
        if (closed) return
        val jobs: List<Job>
        val conn: Connection?
        val guard: GuardRequest?
        synchronized(tokenGate) { generation.incrementAndGet() }
        synchronized(controlLock) {
            jobs = takeJobsLocked()
            conn = activeConn
            activeConn = null
            guard = takeGuardLocked()
        }
        guard?.code?.cancel(true)
        jobs.forEach { it.cancel() }
        conn?.let { stopConnectionInBackground(it) }
        setState {
            SteamUiState(
                phase = SteamUiState.Phase.ERROR,
                status = SteamSyncOperationPolicy.FOREGROUND_UNAVAILABLE_STATUS,
            )
        }
        updateForeground()
    }

    /**
     * Android 15 `dataSync` foreground-service time limit reached: stop the active Steam
     * operation with a clear error, disconnect cleanly and keep the saved refresh token so the
     * user can try again from Omadesk.
     */
    internal fun onForegroundTimeout() {
        if (closed) return
        val jobs: List<Job>
        val conn: Connection?
        val guard: GuardRequest?
        synchronized(tokenGate) { generation.incrementAndGet() }
        synchronized(controlLock) {
            jobs = takeJobsLocked()
            conn = activeConn
            activeConn = null
            guard = takeGuardLocked()
        }
        guard?.code?.cancel(true)
        jobs.forEach { it.cancel() }
        conn?.let { stopConnectionInBackground(it) }
        setState {
            SteamUiState(
                phase = SteamUiState.Phase.ERROR,
                status = SteamSyncOperationPolicy.TIMEOUT_STATUS,
            )
        }
        updateForeground()
    }

    /** Notification Cancel action: cancel whichever Steam network operation is active. */
    internal fun cancelActiveOperation() {
        if (closed) return
        when (state.phase) {
            SteamUiState.Phase.DOWNLOADING -> cancelDownloadFromNotification()
            SteamUiState.Phase.READY -> cancelRefreshFromNotification()
            SteamUiState.Phase.CONNECTING,
            SteamUiState.Phase.QR,
            SteamUiState.Phase.SIGNING_IN,
            SteamUiState.Phase.AWAIT_GUARD -> cancelLogin()
            else -> Unit
        }
        updateForeground()
    }

    private fun cancelDownloadFromNotification() {
        val job: Job?
        synchronized(controlLock) {
            job = downloadJob
            downloadCancelToken?.cancelled?.set(true)
        }
        job?.cancel()
        setState {
            if (it.phase != SteamUiState.Phase.DOWNLOADING) {
                it
            } else {
                it.copy(
                    phase = SteamUiState.Phase.READY,
                    ownsWallpaperEngine = true,
                    downloadingId = null,
                    downloadProgress = null,
                    status = SteamSyncOperationPolicy.CANCELLED_DOWNLOAD_STATUS,
                )
            }
        }
        updateForeground()
    }

    private fun cancelRefreshFromNotification() {
        val job = synchronized(controlLock) {
            val j = subsJob
            subsJob = null
            j
        }
        if (job == null) return
        job.cancel()
        setState {
            if (it.phase != SteamUiState.Phase.READY) {
                it
            } else {
                it.copy(status = SteamSyncOperationPolicy.CANCELLED_REFRESH_STATUS)
            }
        }
        updateForeground()
    }

    // ---------------------------------------------------------------------------------------------
    // State and job plumbing

    private fun setState(transform: (SteamUiState) -> SteamUiState) {
        var changed = false
        synchronized(stateLock) {
            val candidate = transform(state).copy(savedLogin = tokenStore.hasSaved())
            if (candidate != state) {
                state = candidate
                changed = true
            }
        }
        if (!changed) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listener?.invoke(state)
        } else {
            mainHandler.post { listener?.invoke(state) }
        }
        updateForeground()
    }

    private fun isCurrent(gen: Long): Boolean = !closed && generation.get() == gen

    private fun ensureSessionCurrent(gen: Long) {
        if (!isCurrent(gen)) throw CancellationException("Steam session superseded")
    }

    private fun takeGuardLocked(): GuardRequest? {
        val r = guardRequest
        guardRequest = null
        return r
    }

    private fun takeJobsLocked(): List<Job> {
        val jobs = ArrayList<Job>(3)
        loginJob?.let { jobs.add(it) }
        subsJob?.let { jobs.add(it) }
        downloadJob?.let { jobs.add(it) }
        loginJob = null
        subsJob = null
        downloadJob = null
        return jobs
    }

    private fun startSession(initial: SteamUiState, block: suspend (Long) -> Unit) {
        var gen = 0L
        val oldJobs: List<Job>
        val oldConn: Connection?
        val oldGuard: GuardRequest?
        synchronized(tokenGate) {
            if (closed) return
            gen = generation.incrementAndGet()
        }
        synchronized(controlLock) {
            if (closed || generation.get() != gen) return
            oldJobs = takeJobsLocked()
            oldConn = activeConn
            activeConn = null
            oldGuard = takeGuardLocked()
        }
        oldGuard?.code?.cancel(true)
        oldJobs.forEach { it.cancel() }
        oldConn?.let { stopConnectionInBackground(it) }
        setState { initial }
        val job = scope.launch { block(gen) }
        synchronized(controlLock) {
            if (!closed && generation.get() == gen) loginJob = job else job.cancel()
        }
        job.invokeOnCompletion { mainHandler.post { updateForeground() } }
        updateForeground()
    }

    /** Saves/updates the refresh token only while [gen] is still the current session. */
    private fun persistTokenIfCurrent(gen: Long, token: SteamToken): Boolean {
        return synchronized(tokenGate) {
            if (!isCurrent(gen)) return false
            tokenStore.save(token)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Connection management

    private class Connection(val gen: Long) {
        lateinit var client: SteamClient
        lateinit var manager: CallbackManager
        lateinit var pumpThread: Thread
        val connected = CompletableFuture<Unit>()
        val loggedOn = CompletableFuture<LoggedOnCallback>()
        val licenses = CompletableFuture<List<License>>()
        @Volatile
        var licenseList: List<License> = emptyList()
        @Volatile
        var loggedOnOk: Boolean = false
        @Volatile
        var pumpRunning: Boolean = true
        val pumpStopped = AtomicBoolean(false)
        val subscriptions = CopyOnWriteArrayList<Closeable>()
    }

    private fun httpClient(): OkHttpClient {
        synchronized(httpLock) {
            httpClientInstance?.let { return it }
            val client = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
            httpClientInstance = client
            return client
        }
    }

    private fun openConnection(gen: Long): Connection {
        val c = Connection(gen)
        val config = SteamConfiguration.create { builder ->
            builder.withProtocolTypes(ProtocolTypes.WEB_SOCKET)
            builder.withHttpClient(httpClient())
            builder.withConnectionTimeout(20_000L)
        }
        val client = SteamClient(config)
        val manager = CallbackManager(client)
        c.client = client
        c.manager = manager

        // Subscribe before connect() so no early callback is missed.
        c.subscriptions += manager.subscribe(ConnectedCallback::class.java) { _ ->
            c.connected.complete(Unit)
        }
        c.subscriptions += manager.subscribe(DisconnectedCallback::class.java) { cb ->
            c.pumpRunning = false
            c.connected.completeExceptionally(SteamFailure(CONNECT_FAILED_MESSAGE))
            c.loggedOn.completeExceptionally(SteamFailure(CONNECTION_LOST_STATUS))
            c.licenses.completeExceptionally(SteamFailure(CONNECTION_LOST_STATUS))
            if (!cb.isUserInitiated) onUnexpectedDisconnect(c)
        }
        c.subscriptions += manager.subscribe(LoggedOnCallback::class.java) { cb ->
            c.loggedOn.complete(cb)
        }
        c.subscriptions += manager.subscribe(LicenseListCallback::class.java) { cb ->
            if (cb.result == EResult.OK) {
                val list = try {
                    cb.licenseList.toList()
                } catch (_: Throwable) {
                    emptyList()
                }
                c.licenseList = list
                c.licenses.complete(list)
            } else if (!c.licenses.isDone) {
                c.licenses.completeExceptionally(
                    SteamFailure("Steam license list failed (${cb.result.name}).")
                )
            }
        }

        c.pumpThread = Thread({ pumpLoop(c) }, "omadesk-steam-pump").apply {
            isDaemon = true
            start()
        }
        try {
            client.connect()
        } catch (t: Throwable) {
            stopConnectionBlocking(c)
            throw t
        }
        return c
    }

    private fun pumpLoop(c: Connection) {
        try {
            while (c.pumpRunning && !Thread.currentThread().isInterrupted) {
                try {
                    c.manager.runWaitCallbacks(500)
                } catch (_: InterruptedException) {
                    break
                } catch (_: Throwable) {
                    if (!c.pumpRunning) break
                    try {
                        Thread.sleep(50)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun signalStop(c: Connection) {
        c.pumpRunning = false
        try {
            c.pumpThread.interrupt()
        } catch (_: Throwable) {
        }
    }

    private fun finishStop(c: Connection, join: Boolean) {
        if (c.pumpStopped.compareAndSet(false, true)) {
            try {
                c.client.disconnect()
            } catch (_: Throwable) {
            }
            for (s in c.subscriptions) {
                try {
                    s.close()
                } catch (_: Throwable) {
                }
            }
            c.subscriptions.clear()
        }
        if (join && Thread.currentThread() !== c.pumpThread) {
            try {
                c.pumpThread.join(2000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun stopConnectionBlocking(c: Connection) {
        signalStop(c)
        finishStop(c, join = true)
    }

    /** Non-blocking teardown for main-thread callers: only the slow disconnect/join run on a thread. */
    private fun stopConnectionInBackground(c: Connection) {
        signalStop(c)
        val t = Thread({ finishStop(c, join = true) }, "omadesk-steam-stop")
        t.isDaemon = true
        t.start()
    }

    /** Stops [c] if it is still the active connection and clears the active slot. */
    private fun releaseConnection(c: Connection?, blocking: Boolean) {
        if (c == null) return
        val mine = synchronized(controlLock) {
            if (activeConn === c) {
                activeConn = null
                true
            } else {
                false
            }
        }
        if (!mine) return
        if (blocking) stopConnectionBlocking(c) else stopConnectionInBackground(c)
    }

    private fun onUnexpectedDisconnect(c: Connection) {
        if (!isCurrent(c.gen)) return
        val wasActive = synchronized(controlLock) {
            if (activeConn === c) {
                activeConn = null
                true
            } else {
                false
            }
        }
        if (!wasActive) return
        // The connection is gone; close subscriptions and join the pump off the callback thread.
        stopConnectionInBackground(c)
        synchronized(controlLock) { takeGuardLocked() }?.code?.cancel(true)
        when (state.phase) {
            SteamUiState.Phase.READY -> setState {
                it.copy(
                    phase = SteamUiState.Phase.ERROR,
                    qrUrl = null,
                    guard = null,
                    status = CONNECTION_LOST_STATUS,
                )
            }

            SteamUiState.Phase.DOWNLOADING -> {
                val job = synchronized(controlLock) {
                    val j = downloadJob
                    downloadJob = null
                    j
                }
                setState {
                    it.copy(
                        phase = SteamUiState.Phase.ERROR,
                        qrUrl = null,
                        downloadingId = null,
                        downloadProgress = null,
                        status = CONNECTION_LOST_STATUS,
                    )
                }
                job?.cancel()
            }

            SteamUiState.Phase.QR, SteamUiState.Phase.SIGNING_IN, SteamUiState.Phase.AWAIT_GUARD -> {
                val job = synchronized(controlLock) {
                    val j = loginJob
                    loginJob = null
                    j
                }
                setState {
                    it.copy(
                        phase = SteamUiState.Phase.ERROR,
                        qrUrl = null,
                        guard = null,
                        downloadingId = null,
                        downloadProgress = null,
                        status = "Steam connection lost. Start sign-in again.",
                    )
                }
                job?.cancel()
            }

            // CONNECTING is handled by the coroutine awaiting the connected future.
            else -> Unit
        }
    }

    private suspend fun establishConnection(gen: Long): Connection {
        ensureSessionCurrent(gen)
        val c = openConnection(gen)
        val accepted = synchronized(controlLock) {
            if (closed || generation.get() != gen || activeConn != null) {
                false
            } else {
                activeConn = c
                true
            }
        }
        if (!accepted) {
            stopConnectionBlocking(c)
            throw CancellationException("Steam session superseded")
        }
        try {
            withTimeoutOrNull(CONNECT_WAIT_MS) { c.connected.await() }
                ?: throw SteamFailure(CONNECT_FAILED_MESSAGE)
        } catch (e: SteamFailure) {
            releaseConnection(c, blocking = true)
            throw e
        } catch (e: CancellationException) {
            if (isCurrent(gen)) {
                releaseConnection(c, blocking = true)
                throw SteamFailure(CONNECT_FAILED_MESSAGE)
            }
            releaseConnection(c, blocking = false)
            throw e
        } catch (t: Throwable) {
            releaseConnection(c, blocking = true)
            throw SteamFailure(CONNECT_FAILED_MESSAGE)
        }
        ensureSessionCurrent(gen)
        return c
    }

    // ---------------------------------------------------------------------------------------------
    // QR and saved-token sign-in

    private suspend fun runQrLogin(gen: Long) {
        var c: Connection? = null
        try {
            val conn = establishConnection(gen)
            c = conn
            val auth = SteamAuthentication(conn.client)
            val details = AuthSessionDetails().apply {
                persistentSession = true
                deviceFriendlyName = "Omadesk"
                clientOSType = EOSType.WinUnknown
            }
            val session = withTimeoutOrNull(BEGIN_QR_TIMEOUT_MS) {
                awaitUpstream { auth.beginAuthSessionViaQR(details).await() }
            } ?: throw SteamFailure("Steam didn't start QR sign-in. Check your connection and try again.")
            ensureSessionCurrent(gen)
            session.challengeUrlChanged = object : IChallengeUrlChanged {
                override fun onChanged(qrAuthSession: QrAuthSession?) {
                    val url = qrAuthSession?.challengeUrl?.trim().orEmpty()
                    if (url.isEmpty() || !isCurrent(gen)) return
                    setState { s ->
                        if (s.phase == SteamUiState.Phase.QR || s.phase == SteamUiState.Phase.CONNECTING) {
                            s.copy(qrUrl = url)
                        } else {
                            s
                        }
                    }
                }
            }
            val initialUrl = session.challengeUrl?.trim().orEmpty()
            if (initialUrl.isEmpty()) {
                throw SteamFailure("Steam returned an empty QR code. Try again.")
            }
            setState {
                it.copy(
                    phase = SteamUiState.Phase.QR,
                    qrUrl = initialUrl,
                    accountName = null,
                    ownsWallpaperEngine = false,
                    items = emptyList(),
                    downloadingId = null,
                    downloadProgress = null,
                    status = "Scan the QR code with the Steam mobile app",
                )
            }

            val result = withTimeoutOrNull(QR_POLL_TIMEOUT_MS) {
                awaitUpstream { session.pollingWaitForResult().await() }
            } ?: throw SteamFailure("QR sign-in expired. Start again for a new code.")
            ensureSessionCurrent(gen)
            setState {
                it.copy(
                    phase = SteamUiState.Phase.SIGNING_IN,
                    qrUrl = null,
                    status = "Signing in…",
                )
            }
            val accountName = result.accountName.trim()
            val refreshToken = result.refreshToken
            if (accountName.isEmpty() || refreshToken.isBlank()) {
                throw SteamFailure("Steam didn't return a valid login. Try again.")
            }
            val user = conn.client.getHandler(SteamUser::class.java)
                ?: throw SteamFailure("Steam user handler unavailable. Try again.")
            val loggedOn = logOn(conn, user, accountName, refreshToken)
            ensureSessionCurrent(gen)
            val steamId = resolveSteamId(user, loggedOn)
            awaitLicenses(conn, LICENSE_WAIT_MS)
            ensureSessionCurrent(gen)
            persistTokenIfCurrent(
                gen,
                SteamToken(accountName = accountName, refreshToken = refreshToken, steamId = steamId),
            )
            finishSignIn(gen, conn, user, accountName)
        } catch (e: CancellationException) {
            val active = c
            if (isCurrent(gen)) {
                // Upstream (JavaSteam) cancellation rather than our own supersede/cleanup.
                releaseConnection(active, blocking = true)
                setState {
                    if (it.phase == SteamUiState.Phase.ERROR) it
                    else it.copy(
                        phase = SteamUiState.Phase.ERROR,
                        qrUrl = null,
                        downloadingId = null,
                        downloadProgress = null,
                        status = if (it.phase == SteamUiState.Phase.CONNECTING) CONNECT_FAILED_MESSAGE else CONNECTION_LOST_STATUS,
                    )
                }
            } else {
                releaseConnection(active, blocking = false)
                throw e
            }
        } catch (t: Throwable) {
            val active = c
            if (isCurrent(gen)) {
                releaseConnection(active, blocking = true)
                setState {
                    it.copy(
                        phase = SteamUiState.Phase.ERROR,
                        qrUrl = null,
                        downloadingId = null,
                        downloadProgress = null,
                        status = userMessage(t),
                    )
                }
            } else {
                releaseConnection(active, blocking = false)
            }
        }
    }

    private suspend fun runCredentialLogin(
        gen: Long,
        username: String,
        secret: OneShotSecret,
    ) {
        var c: Connection? = null
        val authenticator = GuardAuthenticator(gen)
        try {
            val conn = establishConnection(gen)
            c = conn
            setState {
                it.copy(
                    phase = SteamUiState.Phase.SIGNING_IN,
                    qrUrl = null,
                    guard = null,
                    status = "Signing in to Steam…",
                )
            }
            val session = beginCredentialAuth(conn, username, secret, authenticator)
            ensureSessionCurrent(gen)
            val result = withTimeoutOrNull(CREDENTIAL_POLL_TIMEOUT_MS) {
                awaitUpstream { session.pollingWaitForResult().await() }
            } ?: throw SteamFailure("Steam sign-in timed out. Try again.")
            ensureSessionCurrent(gen)
            // result.newGuardData is deliberately ignored: Omadesk never stores Steam Guard
            // machine tokens, passwords or codes.
            setState {
                it.copy(
                    phase = SteamUiState.Phase.SIGNING_IN,
                    qrUrl = null,
                    guard = null,
                    status = "Signing in…",
                )
            }
            val accountName = result.accountName.trim()
            val refreshToken = result.refreshToken
            if (accountName.isEmpty() || refreshToken.isBlank()) {
                throw SteamFailure("Steam didn't return a valid login. Try again.")
            }
            val user = conn.client.getHandler(SteamUser::class.java)
                ?: throw SteamFailure("Steam user handler unavailable. Try again.")
            val loggedOn = logOn(conn, user, accountName, refreshToken)
            ensureSessionCurrent(gen)
            val steamId = resolveSteamId(user, loggedOn)
            awaitLicenses(conn, LICENSE_WAIT_MS)
            ensureSessionCurrent(gen)
            persistTokenIfCurrent(
                gen,
                SteamToken(accountName = accountName, refreshToken = refreshToken, steamId = steamId),
            )
            finishSignIn(gen, conn, user, accountName)
        } catch (e: CancellationException) {
            val active = c
            if (isCurrent(gen)) {
                releaseConnection(active, blocking = true)
                setState {
                    if (it.phase == SteamUiState.Phase.ERROR) it
                    else it.copy(
                        phase = SteamUiState.Phase.ERROR,
                        qrUrl = null,
                        guard = null,
                        downloadingId = null,
                        downloadProgress = null,
                        status = if (it.phase == SteamUiState.Phase.CONNECTING) {
                            CONNECT_FAILED_MESSAGE
                        } else {
                            CONNECTION_LOST_STATUS
                        },
                    )
                }
            } else {
                releaseConnection(active, blocking = false)
                throw e
            }
        } catch (t: Throwable) {
            val active = c
            if (isCurrent(gen)) {
                releaseConnection(active, blocking = true)
                setState {
                    it.copy(
                        phase = SteamUiState.Phase.ERROR,
                        qrUrl = null,
                        guard = null,
                        downloadingId = null,
                        downloadProgress = null,
                        status = userMessage(t),
                    )
                }
            } else {
                releaseConnection(active, blocking = false)
            }
        } finally {
            secret.clear()
            val pending = synchronized(controlLock) {
                if (generation.get() == gen) takeGuardLocked() else null
            }
            pending?.code?.cancel(true)
        }
    }

    private suspend fun beginCredentialAuth(
        c: Connection,
        username: String,
        secret: OneShotSecret,
        authenticator: IAuthenticator,
    ): CredentialsAuthSession {
        val auth = SteamAuthentication(c.client)
        val details = AuthSessionDetails().apply {
            this.username = username
            this.password = secret.take() ?: throw SteamFailure("Enter your Steam password.")
            this.authenticator = authenticator
            persistentSession = true
            deviceFriendlyName = "Omadesk"
            clientOSType = EOSType.WinUnknown
        }
        return try {
            withTimeoutOrNull(BEGIN_CRED_TIMEOUT_MS) {
                awaitUpstream { auth.beginAuthSessionViaCredentials(details).await() }
            } ?: throw SteamFailure("Steam didn't start sign-in. Check your connection and try again.")
        } finally {
            // JavaSteam no longer reads these once the begin call has completed/timed out.
            details.password = null
            details.guardData = null
        }
    }

    private inner class GuardAuthenticator(private val gen: Long) : IAuthenticator {
        override fun acceptDeviceConfirmation(): CompletableFuture<Boolean> {
            if (!isCurrent(gen)) return CompletableFuture.completedFuture(false)
            setState {
                if (it.phase != SteamUiState.Phase.SIGNING_IN && it.phase != SteamUiState.Phase.AWAIT_GUARD) {
                    it
                } else {
                    it.copy(
                        phase = SteamUiState.Phase.AWAIT_GUARD,
                        qrUrl = null,
                        guard = SteamUiState.SteamGuard(SteamUiState.SteamGuard.Type.DEVICE_CONFIRMATION),
                        status = guardStatus(SteamUiState.SteamGuard.Type.DEVICE_CONFIRMATION, null, false),
                    )
                }
            }
            return CompletableFuture.completedFuture(true)
        }

        override fun getDeviceCode(previousCodeWasIncorrect: Boolean): CompletableFuture<String> =
            awaitCode(SteamUiState.SteamGuard.Type.DEVICE_CODE, null, previousCodeWasIncorrect)

        override fun getEmailCode(email: String?, previousCodeWasIncorrect: Boolean): CompletableFuture<String> =
            awaitCode(
                SteamUiState.SteamGuard.Type.EMAIL_CODE,
                email?.trim()?.takeIf { it.isNotEmpty() }?.take(80),
                previousCodeWasIncorrect,
            )

        private fun awaitCode(
            type: SteamUiState.SteamGuard.Type,
            hint: String?,
            previousCodeWasIncorrect: Boolean,
        ): CompletableFuture<String> {
            val request = GuardRequest(type)
            val accepted = synchronized(controlLock) {
                if (closed || generation.get() != gen || guardRequest != null) {
                    false
                } else {
                    guardRequest = request
                    true
                }
            }
            if (!accepted) {
                request.code.completeExceptionally(CancellationException("Steam session superseded"))
                return request.code
            }
            setState {
                if (it.phase != SteamUiState.Phase.SIGNING_IN && it.phase != SteamUiState.Phase.AWAIT_GUARD) {
                    it
                } else {
                    it.copy(
                        phase = SteamUiState.Phase.AWAIT_GUARD,
                        qrUrl = null,
                        guard = SteamUiState.SteamGuard(type, hint, previousCodeWasIncorrect),
                        status = guardStatus(type, hint, previousCodeWasIncorrect),
                    )
                }
            }
            return request.code
        }
    }

    private fun guardStatus(
        type: SteamUiState.SteamGuard.Type,
        hint: String?,
        invalid: Boolean,
    ): String = when (type) {
        SteamUiState.SteamGuard.Type.EMAIL_CODE -> when {
            invalid -> "That Steam Guard email code wasn't accepted. Try again."
            !hint.isNullOrBlank() -> "Enter the Steam Guard code sent to $hint."
            else -> "Enter the Steam Guard code sent to your email."
        }
        SteamUiState.SteamGuard.Type.DEVICE_CODE ->
            if (invalid) "That Steam Guard code wasn't accepted. Try again."
            else "Enter the code from your Steam Mobile authenticator."
        SteamUiState.SteamGuard.Type.DEVICE_CONFIRMATION ->
            "Approve this sign-in in the Steam Mobile app."
    }

    private suspend fun runRestore(gen: Long) {
        val token = tokenStore.load()
        if (token == null) {
            if (isCurrent(gen)) {
                setState {
                    SteamUiState(
                        phase = SteamUiState.Phase.ERROR,
                        status = "Saved Steam sign-in couldn't be read. Sign in again.",
                    )
                }
            }
            return
        }
        var c: Connection? = null
        try {
            val conn = establishConnection(gen)
            c = conn
            val user = conn.client.getHandler(SteamUser::class.java)
                ?: throw SteamFailure("Steam user handler unavailable. Try again.")
            val callback = try {
                logOn(conn, user, token.accountName, token.refreshToken)
            } catch (e: LogonFailure) {
                if (!isCurrent(gen)) throw CancellationException("Steam session superseded")
                if (SteamDownloadSupport.isTransientLogonResult(e.result)) {
                    releaseConnection(conn, blocking = true)
                    setState {
                        it.copy(
                            phase = SteamUiState.Phase.ERROR,
                            qrUrl = null,
                            downloadingId = null,
                            downloadProgress = null,
                            status = SteamDownloadSupport.logonErrorMessage(e.result),
                        )
                    }
                } else {
                    // Only clear if this restore is still the current session (a newer sign-in
                    // may have started while we were connecting).
                    var clearedHere = false
                    synchronized(tokenGate) {
                        if (isCurrent(gen)) {
                            tokenStore.clear()
                            clearedHere = true
                        }
                    }
                    if (!clearedHere) throw CancellationException("Steam session superseded")
                    releaseConnection(conn, blocking = true)
                    setState {
                        SteamUiState(
                            phase = SteamUiState.Phase.ERROR,
                            status = SAVED_EXPIRED_STATUS,
                        )
                    }
                }
                return
            }
            ensureSessionCurrent(gen)
            val steamId = resolveSteamId(user, callback)
            if (steamId != token.steamId) {
                persistTokenIfCurrent(gen, token.copy(steamId = steamId))
            }
            awaitLicenses(conn, LICENSE_WAIT_MS)
            finishSignIn(gen, conn, user, token.accountName)
        } catch (e: CancellationException) {
            val active = c
            if (isCurrent(gen)) {
                releaseConnection(active, blocking = true)
                setState {
                    if (it.phase == SteamUiState.Phase.ERROR) it
                    else it.copy(
                        phase = SteamUiState.Phase.ERROR,
                        qrUrl = null,
                        downloadingId = null,
                        downloadProgress = null,
                        status = if (it.phase == SteamUiState.Phase.CONNECTING) CONNECT_FAILED_MESSAGE else CONNECTION_LOST_STATUS,
                    )
                }
            } else {
                releaseConnection(active, blocking = false)
                throw e
            }
        } catch (t: Throwable) {
            val active = c
            if (isCurrent(gen)) {
                // Network or protocol failure: keep the saved token and show a concise message.
                releaseConnection(active, blocking = true)
                setState {
                    it.copy(
                        phase = SteamUiState.Phase.ERROR,
                        qrUrl = null,
                        downloadingId = null,
                        downloadProgress = null,
                        status = userMessage(t),
                    )
                }
            } else {
                releaseConnection(active, blocking = false)
            }
        }
    }

    private suspend fun logOn(
        c: Connection,
        user: SteamUser,
        username: String,
        accessToken: String,
    ): LoggedOnCallback {
        val details = LogOnDetails().apply {
            this.username = username
            this.accessToken = accessToken
            shouldRememberPassword = false
            loginID = 149
            machineName = "Omadesk"
        }
        user.logOn(details)
        val callback = withTimeoutOrNull(LOGON_TIMEOUT_MS) { c.loggedOn.await() }
            ?: throw SteamFailure("Steam sign-in timed out. Check your connection and try again.")
        if (callback.result != EResult.OK) throw LogonFailure(callback.result)
        c.loggedOnOk = true
        return callback
    }

    private fun resolveSteamId(user: SteamUser, loggedOn: LoggedOnCallback): Long {
        val fromUser = try {
            user.steamID?.convertToUInt64() ?: 0L
        } catch (_: Throwable) {
            0L
        }
        if (fromUser != 0L) return fromUser
        val fromCallback = try {
            loggedOn.clientSteamID?.convertToUInt64() ?: 0L
        } catch (_: Throwable) {
            0L
        }
        if (fromCallback != 0L) return fromCallback
        throw SteamFailure("Steam didn't return an account id. Try again.")
    }

    private suspend fun awaitLicenses(c: Connection, timeoutMs: Long): List<License> {
        if (c.licenseList.isNotEmpty()) return c.licenseList
        return try {
            withTimeoutOrNull(timeoutMs) { c.licenses.await() } ?: emptyList()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Ownership gate, then subscriptions. Keeps the connection open only for a signed-in owner. */
    private suspend fun finishSignIn(
        gen: Long,
        c: Connection,
        user: SteamUser,
        accountName: String,
    ) {
        val owned = checkOwnership(c)
        ensureSessionCurrent(gen)
        if (!owned) {
            releaseConnection(c, blocking = true)
            setState {
                it.copy(
                    phase = SteamUiState.Phase.ERROR,
                    qrUrl = null,
                    guard = null,
                    accountName = accountName,
                    ownsWallpaperEngine = false,
                    items = emptyList(),
                    downloadingId = null,
                    downloadProgress = null,
                    status = "Signed in as $accountName, but this account does not own Wallpaper Engine (Steam app ${SteamDownloadSupport.WALLPAPER_ENGINE_APP_ID}).",
                )
            }
            return
        }
        val itemsResult = try {
            Result.success(fetchSubscriptions(c, user))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
        ensureSessionCurrent(gen)
        val items = itemsResult.getOrNull() ?: emptyList()
        val ok = itemsResult.isSuccess
        setState {
            it.copy(
                phase = SteamUiState.Phase.READY,
                qrUrl = null,
                guard = null,
                accountName = accountName,
                ownsWallpaperEngine = true,
                items = items,
                downloadingId = null,
                downloadProgress = null,
                status = if (ok) {
                    "Signed in as $accountName"
                } else {
                    "Signed in as $accountName. Couldn't load Workshop subscriptions: ${userMessage(itemsResult.exceptionOrNull())}"
                },
            )
        }
    }

    private suspend fun checkOwnership(c: Connection): Boolean {
        val apps = c.client.getHandler(SteamApps::class.java)
            ?: throw SteamFailure("Could not verify Wallpaper Engine ownership. Sign in again.")
        val ticket = withTimeoutOrNull(OWNERSHIP_TIMEOUT_MS) {
            awaitUpstream { apps.getAppOwnershipTicket(SteamDownloadSupport.WALLPAPER_ENGINE_APP_ID).await() }
        } ?: throw SteamFailure("Could not verify Wallpaper Engine ownership. Steam didn't respond.")
        if (ticket.result == EResult.OK) return true
        if (SteamDownloadSupport.isTransientResult(ticket.result)) {
            throw SteamFailure("Could not verify Wallpaper Engine ownership. Check your connection and try again.")
        }
        return false
    }

    /** Loads the signed-in user's subscribed Wallpaper Engine Workshop items, paginated. */
    private suspend fun fetchSubscriptions(c: Connection, user: SteamUser): List<SteamWorkshopItem> {
        val steamId = try {
            user.steamID?.convertToUInt64() ?: 0L
        } catch (_: Throwable) {
            0L
        }
        if (steamId == 0L) throw SteamFailure("Steam account id unavailable.")
        val unified = c.client.getHandler(SteamUnifiedMessages::class.java)
            ?: throw SteamFailure("Steam Workshop service unavailable.")
        val publishedFile = unified.createService<PublishedFile>()
        val items = ArrayList<SteamWorkshopItem>()
        val seen = HashSet<Long>()
        var page = 1
        while (page <= SteamDownloadSupport.MAX_SUBSCRIPTION_PAGES) {
            currentCoroutineContext().ensureActive()
            val request = CPublishedFile_GetUserFiles_Request.newBuilder().apply {
                steamid = steamId
                appid = SteamDownloadSupport.WALLPAPER_ENGINE_APP_ID
                this.page = page
                numperpage = SteamDownloadSupport.WORKSHOP_PAGE_SIZE
                type = "mysubscriptions"
                filetype = -1
                returnShortDescription = true
            }.build()
            val response = withTimeoutOrNull(SUBSCRIPTIONS_TIMEOUT_MS) {
                awaitUpstream { publishedFile.getUserFiles(request).await() }
            } ?: throw SteamFailure("Steam didn't respond while loading Workshop subscriptions.")
            if (response.result != EResult.OK) {
                throw SteamFailure("Steam couldn't load Workshop subscriptions (${response.result.name}).")
            }
            val body = response.body.build()
            val details = body.publishedfiledetailsList
            if (details.isEmpty()) break
            var added = 0
            for (d in details) {
                val id = d.publishedfileid
                if (id <= 0L || !seen.add(id)) continue
                items.add(
                    SteamDownloadSupport.toWorkshopItem(
                        id = id,
                        title = d.title,
                        sizeBytes = d.fileSize,
                        fileType = d.fileType,
                        updatedAt = d.timeUpdated.toLong() and 0xFFFF_FFFFL,
                    )
                )
                added++
            }
            val total = body.total
            if (added == 0 || items.size >= total || details.size < SteamDownloadSupport.WORKSHOP_PAGE_SIZE) break
            page++
        }
        return items
    }

    // ---------------------------------------------------------------------------------------------
    // Download and import

    private suspend fun runDownload(
        gen: Long,
        item: SteamWorkshopItem,
        c: Connection,
        token: DownloadCancelToken,
    ) {
        val targetId = item.id
        val title = item.title.trim().ifEmpty { "Workshop item $targetId" }
        var tempDir: File? = null
        var dd: DepotDownloader? = null
        try {
            if (!isCurrent(gen) || !c.loggedOnOk || !c.client.isConnected) throw ConnectionLostFailure()
            currentCoroutineContext().ensureActive()

            var licenses = c.licenseList
            if (licenses.isEmpty()) {
                licenses = awaitLicenses(c, DOWNLOAD_LICENSE_WAIT_MS)
            }
            if (licenses.isEmpty()) {
                throw SteamFailure("Steam license list is unavailable. Sign in again.")
            }
            if (!SteamDownloadSupport.ensureWorkshopTypePatch()) {
                throw SteamFailure("The Steam downloader is unavailable on this build.")
            }
            if (!isCurrent(gen) || !c.client.isConnected) throw ConnectionLostFailure()

            val filesRoot = Prefs.files.canonicalFile
            val root = File(Prefs.files, "steam-downloads").canonicalFile
            if (root == filesRoot || !isStrictlyInside(filesRoot, root)) {
                throw SteamFailure("Could not prepare download storage.")
            }
            if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) {
                throw SteamFailure("Could not prepare download storage.")
            }
            val dir = File(root, targetId.toString())
            // Remove leftovers (and never follow a planted symlink); then create a fresh folder.
            deletePath(dir)
            if (!dir.mkdirs() && !dir.isDirectory) {
                throw SteamFailure("Could not prepare download storage.")
            }
            if (Files.isSymbolicLink(dir.toPath()) || dir.canonicalFile.parentFile != root) {
                deletePath(dir)
                throw SteamFailure("Could not prepare download storage.")
            }
            tempDir = dir

            val usable: Long? = try {
                dir.usableSpace
            } catch (_: Throwable) {
                null
            }
            if (usable != null && !SteamDownloadSupport.hasEnoughSpace(usable, item.sizeBytes)) {
                throw SteamFailure("Not enough free storage to download this Workshop item.")
            }

            val done = CompletableFuture<Unit>()
            val lastProgressAt = AtomicLong(0L)
            val lastStatusAt = AtomicLong(0L)

            fun publishProgress(percent: Int, force: Boolean = false) {
                val now = System.nanoTime() / 1_000_000L
                if (!force && percent < 100) {
                    val last = lastProgressAt.get()
                    if (now - last < PROGRESS_THROTTLE_MS) return
                    if (!lastProgressAt.compareAndSet(last, now)) return
                } else {
                    lastProgressAt.set(now)
                }
                val clamped = percent.coerceIn(0, 100)
                if (!isDownloadCurrent(gen, targetId)) return
                setState { s ->
                    if (s.phase != SteamUiState.Phase.DOWNLOADING || s.downloadingId != targetId) s
                    else s.copy(downloadProgress = clamped)
                }
            }

            fun publishStatus(message: String) {
                val now = System.nanoTime() / 1_000_000L
                val last = lastStatusAt.get()
                if (now - last < PROGRESS_THROTTLE_MS) return
                if (!lastStatusAt.compareAndSet(last, now)) return
                if (!isDownloadCurrent(gen, targetId)) return
                setState { s ->
                    if (s.phase != SteamUiState.Phase.DOWNLOADING || s.downloadingId != targetId) s
                    else s.copy(status = message)
                }
            }

            val listener = object : IDownloadListener {
                override fun onDownloadStarted(item: DownloadItem) {}

                override fun onDownloadCompleted(item: DownloadItem) {
                    if (item is PubFileItem && item.pubFile == targetId) {
                        publishProgress(100, force = true)
                        done.complete(Unit)
                    }
                }

                override fun onDownloadFailed(item: DownloadItem, error: Throwable) {
                    if (item is PubFileItem && item.pubFile == targetId) {
                        done.completeExceptionally(
                            SteamFailure("Steam couldn't download this Workshop item. Check that you still own Wallpaper Engine and try again.")
                        )
                    }
                }

                override fun onStatusUpdate(message: String) {
                    val text = SteamDownloadSupport.downloadStatusFor(message, title) ?: return
                    publishStatus(text)
                }

                override fun onFileCompleted(depotId: Int, fileName: String, depotPercentComplete: Float) {
                    // Per-file percentages can reach 1.0 early; overall progress comes from chunks.
                }

                override fun onChunkCompleted(
                    depotId: Int,
                    depotPercentComplete: Float,
                    compressedBytes: Long,
                    uncompressedBytes: Long,
                ) {
                    publishProgress(SteamDownloadSupport.normalizeProgress(depotPercentComplete))
                }
            }

            val downloader = DepotDownloader(
                steamClient = c.client,
                licenses = licenses,
                debug = false,
                useLanCache = false,
                maxDownloads = 4,
                maxDecompress = 4,
                androidEmulation = false,
                parentJob = null,
                autoStartDownload = false,
                skipLargeFileAllocation = true,
                filesystem = ContainedFileSystem(dir),
            )
            dd = downloader
            downloader.addListener(listener)
            downloader.add(
                PubFileItem(
                    appId = SteamDownloadSupport.WALLPAPER_ENGINE_APP_ID,
                    pubFile = targetId,
                    installDirectory = dir.absolutePath,
                )
            )
            downloader.finishAdding()
            downloader.startDownloading()

            // Always bounded: JavaSteam can otherwise never complete skipped/no-content items.
            val finished = withTimeoutOrNull(SteamDownloadSupport.DOWNLOAD_TIMEOUT_MS) { done.await() }
            if (finished == null) throw SteamFailure("Download timed out.")
            if (!isCurrent(gen)) throw CancellationException("Steam session superseded")
            if (!isDownloadCurrent(gen, targetId)) throw ConnectionLostFailure()

            // Release the downloader before reading the staged files for import.
            try {
                downloader.close()
            } catch (_: Throwable) {
            }
            dd = null
            deletePath(File(dir, DEPOT_CONFIG_DIR))
            currentCoroutineContext().ensureActive()
            if (!isCurrent(gen)) throw CancellationException("Steam session superseded")
            if (!isDownloadCurrent(gen, targetId)) throw ConnectionLostFailure()
            if (Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory) {
                throw SteamFailure("Download didn't produce any files.")
            }
            if (isDownloadCurrent(gen, targetId)) {
                setState { s ->
                    if (s.phase != SteamUiState.Phase.DOWNLOADING || s.downloadingId != targetId) s
                    else s.copy(downloadProgress = 100, status = "Importing $title…")
                }
            }
            val imported = try {
                WeStore.importDirectory(
                    app,
                    dir,
                    origin = "steam",
                    workshopIdFallback = targetId.toString(),
                )
            } catch (e: WeImportException) {
                throw SteamFailure(
                    "Not imported: " + (e.message?.takeIf { it.isNotBlank() } ?: "Only video wallpapers are supported.")
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                throw SteamFailure("Couldn't import the downloaded wallpaper.")
            }
            deletePath(dir) // moved into the library on success; remove any leftovers
            tempDir = null
            if (isDownloadCurrent(gen, targetId)) {
                Prefs.weWallpaper = imported.id
                Prefs.liveWallpaper = true
                mainHandler.post {
                    try {
                        DeskService.instance?.desk?.decor?.reloadWallpaper()
                    } catch (_: Throwable) {
                    }
                }
                setState { s ->
                    if (s.phase != SteamUiState.Phase.DOWNLOADING || s.downloadingId != targetId) s
                    else s.copy(
                        phase = SteamUiState.Phase.READY,
                        ownsWallpaperEngine = true,
                        downloadingId = null,
                        downloadProgress = null,
                        status = "Imported ${imported.title.trim().ifEmpty { title }}.",
                    )
                }
            }
        } catch (e: CancellationException) {
            if (isCurrent(gen)) {
                if (token.cancelled.get()) {
                    // Cancelled from the Steam sync notification: keep the signed-in session.
                    setState {
                        if (it.phase != SteamUiState.Phase.DOWNLOADING) {
                            it
                        } else {
                            it.copy(
                                phase = SteamUiState.Phase.READY,
                                ownsWallpaperEngine = true,
                                downloadingId = null,
                                downloadProgress = null,
                                status = SteamSyncOperationPolicy.CANCELLED_DOWNLOAD_STATUS,
                            )
                        }
                    }
                    updateForeground()
                } else {
                    releaseConnection(c, blocking = true)
                    setState {
                        if (it.phase == SteamUiState.Phase.ERROR) it
                        else it.copy(
                            phase = SteamUiState.Phase.ERROR,
                            qrUrl = null,
                            downloadingId = null,
                            downloadProgress = null,
                            status = CONNECTION_LOST_STATUS,
                        )
                    }
                }
            } else {
                throw e
            }
        } catch (t: Throwable) {
            if (t is ConnectionLostFailure) {
                releaseConnection(c, blocking = true)
                if (isCurrent(gen)) {
                    setState {
                        it.copy(
                            phase = SteamUiState.Phase.ERROR,
                            qrUrl = null,
                            downloadingId = null,
                            downloadProgress = null,
                            status = CONNECTION_LOST_STATUS,
                        )
                    }
                }
            } else if (isDownloadCurrent(gen, targetId)) {
                setState {
                    it.copy(
                        phase = SteamUiState.Phase.READY,
                        ownsWallpaperEngine = true,
                        downloadingId = null,
                        downloadProgress = null,
                        status = userMessage(t).let { msg ->
                            if (msg.startsWith("Not imported:")) msg else "Download failed: $msg"
                        },
                    )
                }
            }
        } finally {
            val d = dd
            if (d != null) {
                try {
                    d.close()
                } catch (_: Throwable) {
                }
            }
            val dir = tempDir
            if (dir != null) deletePath(dir)
        }
    }

    private fun isDownloadCurrent(gen: Long, itemId: Long): Boolean {
        if (!isCurrent(gen)) return false
        val s = state
        return s.phase == SteamUiState.Phase.DOWNLOADING && s.downloadingId == itemId
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers

    private suspend fun <T> awaitUpstream(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: CancellationException) {
            // Our own timeout/cancellation must propagate; an upstream job cancellation is an error.
            currentCoroutineContext().ensureActive()
            throw SteamFailure("Steam didn't respond. Check your connection and try again.")
        }
    }

    private fun userMessage(t: Throwable?): String = when (t) {
        is SteamFailure -> t.message?.takeIf { it.isNotBlank() } ?: CONNECT_FAILED_MESSAGE
        is WeImportException -> t.message?.takeIf { it.isNotBlank() } ?: "Couldn't import the downloaded wallpaper."
        is AuthenticationException -> SteamDownloadSupport.logonErrorMessage(t.result ?: EResult.Fail)
        is LogonFailure -> SteamDownloadSupport.logonErrorMessage(t.result)
        else -> CONNECT_FAILED_MESSAGE
    }

    private fun isStrictlyInside(root: File, target: File): Boolean {
        return try {
            val r = root.canonicalFile.toPath()
            val t = target.canonicalFile.toPath()
            t != r && t.startsWith(r)
        } catch (_: Throwable) {
            false
        }
    }

    /** Deletes [file] without ever following symbolic links. Best effort; never throws. */
    private fun deletePath(file: File) {
        try {
            val path = file.toPath()
            if (Files.isSymbolicLink(path)) {
                Files.deleteIfExists(path)
                return
            }
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                val names = file.list()
                if (names != null) {
                    for (name in names) deletePath(File(file, name))
                }
            }
            Files.deleteIfExists(path)
        } catch (_: Throwable) {
        }
    }

    private class SteamFailure(message: String) : Exception(message)
    private class LogonFailure(val result: EResult) : Exception()
    private class ConnectionLostFailure : Exception()
    private class GuardRequest(val type: SteamUiState.SteamGuard.Type) {
        val code = CompletableFuture<String>()
    }
    private class DownloadCancelToken {
        val cancelled = AtomicBoolean(false)
    }
    private class OneShotSecret(private var value: String?) {
        fun take(): String? { val v = value; value = null; return v }
        fun clear() { value = null }
    }

    private companion object {
        const val CONNECT_WAIT_MS = 30_000L
        const val BEGIN_QR_TIMEOUT_MS = 30_000L
        const val QR_POLL_TIMEOUT_MS = 5L * 60L * 1000L
        const val BEGIN_CRED_TIMEOUT_MS = 30_000L
        const val CREDENTIAL_POLL_TIMEOUT_MS = 10L * 60L * 1000L
        const val LOGON_TIMEOUT_MS = 30_000L
        const val LICENSE_WAIT_MS = 10_000L
        const val OWNERSHIP_TIMEOUT_MS = 30_000L
        const val SUBSCRIPTIONS_TIMEOUT_MS = 30_000L
        const val DOWNLOAD_LICENSE_WAIT_MS = 5_000L
        const val PROGRESS_THROTTLE_MS = 250L
        const val DEPOT_CONFIG_DIR = ".DepotDownloader"

        const val CONNECT_FAILED_MESSAGE = "Couldn't reach Steam. Check your connection and try again."
        const val CONNECTION_LOST_STATUS = "Steam connection lost; sign in again."
        const val SAVED_EXPIRED_STATUS = "Saved Steam sign-in expired. Sign in again."
    }
}
