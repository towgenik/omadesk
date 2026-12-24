package dev.omadesk.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.omadesk.DeskService
import dev.omadesk.NotifService
import dev.omadesk.PairingService
import dev.omadesk.config.Prefs
import dev.omadesk.config.Sys
import dev.omadesk.shell.ShellClient
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import java.io.File
import java.net.ConnectException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val ADB_KEY_FILE = "adb_key.pk8"
private const val ADB_CERT_FILE = "adb_cert.der"
private val adbKeyMigrationLock = Any()

private fun adbKeyDir(ctx: Context): File {
    val dir = ctx.noBackupFilesDir
    if (!dir.exists()) dir.mkdirs()
    return dir
}

private fun adbKeyFile(ctx: Context): File = File(adbKeyDir(ctx), ADB_KEY_FILE)
private fun adbCertFile(ctx: Context): File = File(adbKeyDir(ctx), ADB_CERT_FILE)

private fun restrictToOwner(file: File) {
    runCatching {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }
}

private fun moveLegacyFile(src: File, dst: File) {
    if (dst.exists() || !src.exists()) return
    var moved = runCatching { src.renameTo(dst) }.getOrDefault(false)
    if (!moved) {
        moved = runCatching {
            dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val tmp = File(dst.parentFile, dst.name + ".tmp")
            src.copyTo(tmp, overwrite = true)
            restrictToOwner(tmp)
            if (!tmp.renameTo(dst)) {
                dst.writeBytes(tmp.readBytes())
                tmp.delete()
            }
            if (dst.exists()) {
                src.delete()
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }
    if (moved) restrictToOwner(dst)
}

private fun migrateLegacyKeyFiles(ctx: Context, keyFile: File, certFile: File) {
    synchronized(adbKeyMigrationLock) {
        val legacyKey = File(ctx.filesDir, ADB_KEY_FILE)
        val legacyCert = File(ctx.filesDir, ADB_CERT_FILE)
        moveLegacyFile(legacyKey, keyFile)
        moveLegacyFile(legacyCert, certFile)
        // Once the new copy exists, remove any legacy files so backup/D2D cannot pick them up.
        if (keyFile.exists() && legacyKey.exists()) runCatching { legacyKey.delete() }
        if (certFile.exists() && legacyCert.exists()) runCatching { legacyCert.delete() }
    }
}

private fun hasAdbKey(ctx: Context): Boolean {
    val key = adbKeyFile(ctx)
    val cert = adbCertFile(ctx)
    migrateLegacyKeyFiles(ctx, key, cert)
    return key.exists()
}

/**
 * Starts the shell helper from the phone itself, with no computer: uses Shizuku when available and
 * authorized, or talks to the phone's own Wireless debugging as an ADB client and runs the
 * helper's start command.
 *
 * One-time: pair with a pairing code from Developer options → Wireless debugging (or authorize
 * Shizuku). After that Omadesk reuses cached/live ports and reconnects quickly with backoff.
 */
object Adb {
    var status by mutableStateOf("")
        private set
    var working by mutableStateOf(false)
        private set
    var pairingPort by mutableStateOf(0)
        private set
    var pairingHost by mutableStateOf("127.0.0.1")
        private set
    var transport by mutableStateOf(AdbTransport.NONE)
        private set

    /** Listeners invoked immediately (on the NSD callback thread) when a local pairing service resolves. */
    val onPairingFound = CopyOnWriteArrayList<(String, Int) -> Unit>()

    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var lastAttempt = 0L
    @Volatile private var quietFailures = 0

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun updateStatus(text: String) = runOnMain { status = text }
    private fun updateTransport(value: AdbTransport) = runOnMain { transport = value }
    private fun updateSteps(value: List<Step>) = runOnMain { steps = value }
    private fun updateNeedsSecurityToggle(value: Boolean) = runOnMain { needsSecurityToggle = value }
    private fun updateNeedsRestrictedSettings(value: Boolean) = runOnMain { needsRestrictedSettings = value }

    private fun clearPairing() {
        runOnMain {
            pairingPort = 0
            pairingHost = "127.0.0.1"
        }
    }

    private fun beginOperation(): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        runOnMain { working = true }
        return true
    }

    private fun endOperation() {
        runOnMain {
            working = false
            busy.set(false)
        }
    }

    fun resetBackoff() {
        quietFailures = 0
        lastAttempt = 0L
    }

    fun markExternalHelper() {
        runOnMain { if (transport == AdbTransport.NONE) transport = AdbTransport.EXTERNAL }
    }

    private class Manager(ctx: Context) : AbsAdbConnectionManager() {
        private val key: PrivateKey
        private val cert: Certificate

        init {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(6, TimeUnit.SECONDS)
            val keyFile = adbKeyFile(ctx)
            val certFile = adbCertFile(ctx)
            migrateLegacyKeyFiles(ctx, keyFile, certFile)
            if (keyFile.exists() && certFile.exists()) {
                key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                cert = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            } else {
                val gen = KeyPairGenerator.getInstance("RSA")
                gen.initialize(2048, SecureRandom())
                val pair = gen.generateKeyPair()
                val name = X500Name("CN=Omadesk")
                val from = Date()
                val to = Date(from.time + 20L * 365 * 24 * 3600 * 1000)
                val ext = CertificateExtensions()
                ext.set("SubjectKeyIdentifier", SubjectKeyIdentifierExtension(KeyIdentifier(pair.public).identifier))
                val info = X509CertInfo()
                info.set("version", CertificateVersion(2))
                info.set("serialNumber", CertificateSerialNumber(Random().nextInt() and Int.MAX_VALUE))
                info.set("algorithmID", CertificateAlgorithmId(AlgorithmId.get("SHA512withRSA")))
                info.set("subject", CertificateSubjectName(name))
                info.set("key", CertificateX509Key(pair.public))
                info.set("validity", CertificateValidity(from, to))
                info.set("issuer", CertificateIssuerName(name))
                info.set("extensions", ext)
                val impl = X509CertImpl(info)
                impl.sign(pair.private, "SHA512withRSA")
                key = pair.private
                cert = impl
                keyFile.writeBytes(pair.private.encoded)
                certFile.writeBytes(impl.encoded)
            }
            restrictToOwner(keyFile)
            restrictToOwner(certFile)
        }

        override fun getPrivateKey(): PrivateKey = key
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "Omadesk"
    }

    @Volatile private var manager: Manager? = null
    @Synchronized private fun manager(ctx: Context) = manager ?: Manager(ctx.applicationContext).also { manager = it }

    /**
     * The command that launches the helper. It must outlive the debugging connection that runs it: setsid puts it
     * in a session of its own, so it is not taken down with the shell when that connection closes.
     */
    private fun startCommand(ctx: Context): String {
        val apk = ctx.applicationContext.packageCodePath
        return "killall omadesk_shell 2>/dev/null; sleep 0.3; " +
            "CLASSPATH=$apk setsid nohup app_process /system/bin --nice-name=omadesk_shell " +
            "dev.omadesk.shell.ShellServer ${Process.myUid()} </dev/null >/data/local/tmp/omadesk.log 2>&1 & sleep 0.5; echo started"
    }

    fun wirelessState(ctx: Context): DebugSwitchState = debugSwitchState(ctx, "adb_wifi_enabled")

    fun wirelessOn(ctx: Context): Boolean = wirelessState(ctx) != DebugSwitchState.OFF

    /** One line of the "finishing up" checklist. state: 0 waiting, 1 working, 2 done, 3 failed. */
    class Step(val label: String, val state: Int)

    var steps by mutableStateOf(listOf<Step>())
        private set

    /** Set when granting the permission was refused, which on Xiaomi means "USB debugging (Security settings)" is off. */
    var needsSecurityToggle by mutableStateOf(false)
        private set

    /** Set when Android's restricted-settings policy blocked the sideloaded accessibility service. */
    var needsRestrictedSettings by mutableStateOf(false)
        private set

    private class Link(
        val m: Manager,
        val turnedOn: Boolean,
        val viaTcp: Boolean = false,
    )

    private fun pairingRejectedMessage(wasPaired: Boolean): String =
        if (wasPaired) "Not paired any more: the phone has forgotten Omadesk's pairing, which happens after a system update. Pair again."
        else "Not paired yet. Pair with Wireless debugging first."

    private fun readTcpPropPort(): Int {
        val svc = readSystemPropInt("service.adb.tcp.port", -1)
        if (svc in 1..65535) return svc
        val persist = readSystemPropInt("persist.adb.tcp.port", -1)
        return if (persist in 1..65535) persist else -1
    }

    private fun connectPort(m: Manager, port: Int): Boolean {
        try {
            if (m.isConnected) m.disconnect()
        } catch (_: Throwable) {
        }
        return m.connect("127.0.0.1", port)
    }

    private fun recordConnectedPort(app: Context, port: Int) {
        if (port in 1..65535) {
            Prefs.lastAdbPort = port
            Prefs.lastAdbPortBoot = getBootCount(app)
        }
        Prefs.paired = true
    }

    private fun tryConnectWithFinder(
        app: Context,
        m: Manager,
        finder: WirelessPortFinder,
        failedPorts: MutableSet<Int>,
        turnedOn: Boolean,
        tcpPropPort: Int,
    ): Link? {
        for (round in 0 until 2) {
            val port = finder.findPort(failedPorts, 6_000L) ?: break
            try {
                if (connectPort(m, port)) {
                    recordConnectedPort(app, port)
                    return Link(m, turnedOn, viaTcp = (port == tcpPropPort))
                }
                failedPorts += port
            } catch (t: Throwable) {
                if (classifyAdbError(t) == AdbErrorKind.PAIRING_REQUIRED) {
                    val wasPaired = Prefs.paired
                    Prefs.paired = false
                    throw IllegalStateException(pairingRejectedMessage(wasPaired), t)
                }
                failedPorts += port
            }
        }
        return null
    }

    /**
     * Connect to the phone's own Wireless (or already-open local TCP) debugging:
     * 1. Probe live/cached loopback ports (`service.adb.tls.port`, boot-matched saved port, TCP prop).
     * 2. Ensure `adb_wifi_enabled` is on (Android 17 redaction-safe) and resolve via [WirelessPortFinder].
     */
    private fun connect(app: Context): Link {
        val m = manager(app)
        val tcpPropPort = readTcpPropPort()
        val tlsPropPort = readSystemPropInt("service.adb.tls.port", -1)
        val bootCount = getBootCount(app)
        val candidates = planPortCandidates(
            bootCount = bootCount,
            savedPort = Prefs.lastAdbPort,
            savedPortBoot = Prefs.lastAdbPortBoot,
            tlsPropPort = tlsPropPort,
            tcpPropPort = tcpPropPort,
        )
        val failedPorts = HashSet<Int>()

        for (port in candidates) {
            if (!isPortListening(port, timeoutMs = 250)) continue
            try {
                if (connectPort(m, port)) {
                    recordConnectedPort(app, port)
                    return Link(m, turnedOn = false, viaTcp = (port == tcpPropPort))
                }
                failedPorts += port
            } catch (t: Throwable) {
                if (classifyAdbError(t) == AdbErrorKind.PAIRING_REQUIRED) {
                    val wasPaired = Prefs.paired
                    Prefs.paired = false
                    throw IllegalStateException(pairingRejectedMessage(wasPaired), t)
                }
                failedPorts += port
            }
        }

        val wifiConnected = Sys.wifiConnected(app)
        var turnedOn = false
        val initialState = wirelessState(app)
        if (initialState == DebugSwitchState.OFF) {
            if (!Sys.canWrite(app)) throw IllegalStateException("Turn on Wireless debugging in Developer options first.")
            Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 1)
            turnedOn = true
            Thread.sleep(1200)
            if (wirelessState(app) == DebugSwitchState.OFF) {
                try { Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0) } catch (_: Throwable) {}
                throw IllegalStateException("Wireless debugging needs Wi-Fi to be connected.")
            }
        } else if (initialState == DebugSwitchState.UNKNOWN && Sys.canWrite(app)) {
            // Android 17 redacts adb_wifi_enabled to 0: ensure it is switched on before discovery,
            // without setting turnedOn = true because we cannot observe whether it was already on.
            try {
                Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 1)
                Thread.sleep(400)
            } catch (_: Throwable) {
            }
        }

        var pairingError: Throwable? = null
        val discovered = try {
            WirelessPortFinder(app).use { finder ->
                tryConnectWithFinder(app, m, finder, failedPorts, turnedOn, tcpPropPort)
            }
        } catch (t: Throwable) {
            if (turnedOn) try { Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0) } catch (_: Throwable) {}
            throw t
        }
        if (discovered != null) return discovered

        val fallbackOk = try {
            m.isConnected || m.connectTls(app, 5000)
        } catch (t: Throwable) {
            pairingError = t
            false
        }
        if (fallbackOk) {
            Prefs.paired = true
            return Link(m, turnedOn, viaTcp = false)
        }

        if (turnedOn) try { Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0) } catch (_: Throwable) {}

        val err = pairingError
        if (err != null) {
            when (classifyAdbError(err)) {
                AdbErrorKind.PAIRING_REQUIRED -> {
                    val wasPaired = Prefs.paired
                    Prefs.paired = false
                    throw IllegalStateException(pairingRejectedMessage(wasPaired), err)
                }
                AdbErrorKind.TRANSIENT -> {
                    if (!wifiConnected) {
                        throw IllegalStateException("Wireless debugging needs Wi-Fi to be connected.", err)
                    }
                    throw err
                }
                AdbErrorKind.FATAL -> throw err
            }
        }

        if (!wifiConnected) {
            throw IllegalStateException("Wireless debugging needs Wi-Fi to be connected.")
        }
        if (!Prefs.paired) throw IllegalStateException(pairingRejectedMessage(false))
        throw IllegalStateException("Could not find an active Wireless debugging port. Make sure Wireless debugging is on.")
    }

    private fun release(app: Context, link: Link?) {
        try { manager?.disconnect() } catch (_: Throwable) {}
        if (link?.turnedOn == true) try { Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0) } catch (_: Throwable) {}
    }

    /** Run one command as the shell user and return what it printed. */
    private fun shell(m: Manager, cmd: String): String {
        val sb = StringBuilder()
        m.openStream("shell:$cmd").use { stream ->
            val input = stream.openInputStream()
            val buf = ByteArray(4096)
            val deadline = android.os.SystemClock.uptimeMillis() + 10_000
            while (android.os.SystemClock.uptimeMillis() < deadline) {
                val n = try { input.read(buf) } catch (_: java.io.IOException) { -1 }
                if (n < 0) break
                if (n > 0) sb.append(String(buf, 0, n))
            }
        }
        return sb.toString().trim()
    }

    private fun waitForHelper(): Boolean {
        var waited = 0
        while (!ShellClient.connected && waited < 7000) {
            Thread.sleep(250)
            waited += 250
        }
        return ShellClient.connected
    }

    /**
     * Try to start the helper. [quiet] is for automatic attempts (exponential backoff, no status noise).
     */
    fun start(ctx: Context, quiet: Boolean = false) {
        val now = android.os.SystemClock.uptimeMillis()
        if (busy.get() || ShellClient.connected) return
        if (quiet && PairingService.running) return
        val app = ctx.applicationContext
        if (quiet && !Prefs.paired && !ShizukuBridge.ready && !hasAdbKey(app)) return
        if (!quiet) {
            resetBackoff()
        } else if (lastAttempt != 0L) {
            val wait = AdbBackoff.delayMs(quietFailures).coerceAtLeast(15_000L)
            if (now - lastAttempt < wait) return
        }
        if (!beginOperation()) return
        if (ShellClient.connected || (quiet && PairingService.running)) {
            endOperation()
            return
        }
        lastAttempt = now
        if (!quiet) updateStatus(if (ShizukuBridge.ready) "Starting helper via Shizuku…" else "Connecting to Wireless debugging…")
        io.execute {
            var link: Link? = null
            var succeeded = false
            try {
                if (ShizukuBridge.ready) {
                    val out = ShizukuBridge.exec(startCommand(app))
                    if (out != null && waitForHelper()) {
                        updateTransport(AdbTransport.SHIZUKU)
                        quietFailures = 0
                        succeeded = true
                        updateStatus("Helper started via Shizuku.")
                        return@execute
                    }
                }
                link = connect(app)
                shell(link.m, startCommand(app))
                val up = waitForHelper()
                if (up) {
                    updateTransport(if (link.viaTcp) AdbTransport.TCP else AdbTransport.WIRELESS)
                    quietFailures = 0
                    succeeded = true
                    updateStatus(if (link.viaTcp) "Helper started over TCP." else "Helper started.")
                } else {
                    if (quiet) quietFailures++
                    if (!quiet) updateStatus("Sent the start command, but the helper has not connected yet.")
                }
            } catch (t: Throwable) {
                if (quiet) quietFailures++
                if (classifyAdbError(t) == AdbErrorKind.PAIRING_REQUIRED) Prefs.paired = false
                if (!quiet) updateStatus((t.message ?: t.toString()).take(200))
            } finally {
                if (link != null) release(app, link)
                if (!succeeded && quiet) lastAttempt = android.os.SystemClock.uptimeMillis()
                endOperation()
            }
        }
    }

    /**
     * Everything setup needs after pairing (or via Shizuku), with no computer: grant ourselves the
     * settings permission, switch on desktop mode and the taskbar service, allow notifications,
     * ask the system not to put us to sleep, and start the helper.
     */
    fun provision(ctx: Context) {
        if (!beginOperation()) return
        resetBackoff()
        val app = ctx.applicationContext
        io.execute {
            try {
                provisionOnIo(app)
            } finally {
                endOperation()
            }
        }
    }

    private fun provisionOnIo(app: Context): Pair<Boolean, String> {
        var message = ""
        fun publishStatus(value: String) {
            message = value
            updateStatus(value)
        }
        updateNeedsSecurityToggle(false)
        updateNeedsRestrictedSettings(false)
        publishStatus("")
        val labels = listOf(
            "Permission to change settings",
            "Desktop mode",
            "Taskbar service",
            "Notifications on the monitor",
            "Keep running in the background",
            "Window helper",
        )
        val state = IntArray(labels.size)
        fun publish() {
            val snapshot = labels.mapIndexed { i, l -> Step(l, state[i]) }
            updateSteps(snapshot)
        }
        publish()
        var link: Link? = null
        var provisionOk = false
        var at = 0
        fun step(i: Int, block: () -> Boolean) {
            at = i
            state[i] = 1; publish()
            val ok = block()
            state[i] = if (ok) 2 else 3; publish()
            if (!ok) throw IllegalStateException(message.ifEmpty { labels[i] + " could not be set up." })
        }
        try {
            val useShizuku = ShizukuBridge.ready
            val m = if (useShizuku) null else {
                link = connect(app)
                link!!.m
            }
            fun runPrivileged(cmd: String): String =
                if (useShizuku) (ShizukuBridge.exec(cmd) ?: "") else shell(m!!, cmd)

            val pkg = app.packageName
            step(0) {
                if (Sys.canWrite(app)) return@step true
                val out = runPrivileged("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS 2>&1")
                Thread.sleep(400)
                if (Sys.canWrite(app)) return@step true
                val needsToggle = out.contains("Security", ignoreCase = true) || out.contains("GRANT_RUNTIME_PERMISSIONS")
                updateNeedsSecurityToggle(needsToggle)
                publishStatus(
                    if (needsToggle) "The phone refused the permission. Turn on “USB debugging (Security settings)” in Developer options, then try again."
                    else "The permission was not granted: " + out.take(140),
                )
                false
            }
            step(1) { Sys.enableFlags(app); Sys.flagsOn(app) }
            step(2) {
                // Android 13+ restricted settings can silently strip a sideloaded accessibility
                // service. Ask the shell to allow it first; older/OEM shells may reject the op, so
                // ignore its output and verify the result below instead.
                runCatching { runPrivileged(allowRestrictedSettingsCommand(pkg)) }
                if (Sys.serviceOn(app)) Sys.ensureServiceBound(app) else Sys.enableService(app)
                var waited = 0
                while (DeskService.instance == null && waited < 5000) {
                    Thread.sleep(250)
                    waited += 250
                }
                if (DeskService.instance != null) return@step true
                val registered = Sys.serviceOn(app)
                val skipLogged = runCatching {
                    val logs = runPrivileged(
                        "logcat -d -s AccessibilityManagerService 2>&1 | tail -n 80",
                    )
                    accessibilityRestrictedSettingsSkipped(logs, pkg)
                }.getOrDefault(false)
                val dumpListsService = runCatching {
                    accessibilityDumpHasEnabledService(runPrivileged("dumpsys accessibility 2>&1"), pkg)
                }.getOrNull()
                if (restrictedSettingsBlocked(registered, dumpListsService, skipLogged)) {
                    updateNeedsRestrictedSettings(true)
                    publishStatus(
                        "Android blocked the accessibility service (restricted settings). " +
                            "Open App info → ⋮ → Allow restricted settings, then try again.",
                    )
                } else {
                    publishStatus(
                        "The taskbar service did not start. Try again; if Android keeps turning " +
                            "accessibility off, allow restricted settings in App info → ⋮.",
                    )
                }
                false
            }
            step(3) { runPrivileged("cmd notification allow_listener $pkg/${NotifService::class.java.name} 2>&1"); true }
            step(4) {
                runPrivileged(
                    "dumpsys deviceidle whitelist +$pkg 2>&1; " +
                        "cmd appops set $pkg RUN_IN_BACKGROUND allow 2>&1; " +
                        "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>&1",
                )
                true
            }
            step(5) {
                if (ShellClient.connected) return@step true
                runPrivileged(startCommand(app))
                waitForHelper().also { ok ->
                    if (ok) {
                        updateTransport(when {
                            useShizuku -> AdbTransport.SHIZUKU
                            link?.viaTcp == true -> AdbTransport.TCP
                            else -> AdbTransport.WIRELESS
                        })
                    } else {
                        publishStatus("The helper was started but has not connected yet. Try again in a moment.")
                    }
                }
            }
            provisionOk = true
            publishStatus("Setup finished.")
        } catch (t: Throwable) {
            if (state.none { it == 3 } && at < state.size) { state[at] = 3; publish() }
            if (message.isEmpty()) publishStatus((t.message ?: t.toString()).take(200))
        } finally {
            if (link != null) release(app, link)
            if (provisionOk && Prefs.hideDevOptions && Sys.canWrite(app)) Sys.applyHideDevOptions(app, true)
        }
        return provisionOk to message
    }

    /** Quietly check whether we are already paired (records the answer in [Prefs.paired]); shares the operation gate with start/pair. */
    fun probe(ctx: Context) {
        val app = ctx.applicationContext
        if (PairingService.running || busy.get()) return
        val tlsUp = wirelessState(app) == DebugSwitchState.ON || readSystemPropInt("service.adb.tls.port", -1) > 0
        if (!tlsUp || !hasAdbKey(app)) return
        if (!beginOperation()) return
        io.execute {
            if (PairingService.running) {
                endOperation()
                return@execute
            }
            var link: Link? = null
            try { link = connect(app) } catch (_: Throwable) {} finally {
                if (link != null) release(app, link)
                endOperation()
            }
        }
    }

    /** Show a message from outside. */
    fun note(text: String) { updateStatus(text) }

    /** Pair with the code shown under Wireless debugging → "Pair device with pairing code", then finish setup. */
    fun pair(
        ctx: Context,
        port: Int,
        code: String,
        host: String = "127.0.0.1",
        onComplete: ((Boolean, String) -> Unit)? = null,
    ) {
        if (!isLocalHost(host)) {
            val msg = "Pairing host must be on this device."
            updateStatus(msg)
            onComplete?.invoke(false, msg)
            return
        }
        if (!beginOperation()) {
            onComplete?.invoke(false, "Already working…")
            return
        }
        resetBackoff()
        updateStatus("Pairing…")
        val app = ctx.applicationContext
        io.execute {
            var ok = false
            var message = ""
            try {
                val paired = manager(app).pair(host, port, code.trim())
                if (!paired) throw IllegalStateException("Pairing was refused. Check the six-digit code and try again.")
                Prefs.paired = true
                updateStatus("Paired. Finishing setup…")
                val result = provisionOnIo(app)
                ok = result.first
                message = result.second
            } catch (t: Throwable) {
                message = friendlyPairingError(t)
                updateStatus(message)
            } finally {
                clearPairing()
                endOperation()
                onComplete?.invoke(ok, message)
            }
        }
    }

    private fun friendlyPairingError(t: Throwable): String {
        val raw = t.message.orEmpty()
        return when {
            t is ConnectException || t.cause is ConnectException ->
                "Could not connect to the pairing dialog. Keep “Pair device with pairing code” open and try again."
            raw.contains("Pairing", ignoreCase = true) || raw.contains("bad", ignoreCase = true) ->
                "Pairing failed: check the six-digit code and try again."
            else -> "Pairing failed: " + (raw.ifEmpty { t.toString() }).take(160)
        }
    }

    // ---- find the pairing port, which Android picks at random each time the pairing dialog opens ----

    private val watchLock = Any()
    private var watchCount = 0
    private var discovery: NsdManager.DiscoveryListener? = null
    private var resolving = false
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var pairingServiceName: String? = null

    private fun localAddresses(): Set<String> = try {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .flatMap { ni -> runCatching { ni.inetAddresses.toList() }.getOrDefault(emptyList()) }
            .mapNotNull { it.hostAddress?.substringBefore('%') }
            .toSet()
    } catch (_: Throwable) {
        emptySet()
    }

    private fun isLocalHost(host: String): Boolean {
        val normalized = host.trim().removePrefix("[").removeSuffix("]").substringBefore('%')
        return normalized == "127.0.0.1" || normalized == "::1" || normalized in localAddresses()
    }

    fun watchPairingPort(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val nsd = app.getSystemService(NsdManager::class.java)
        if (nsd == null) {
            clearPairing()
            return false
        }
        var startFailed = false
        synchronized(watchLock) {
            if (discovery != null) {
                watchCount++
                return true
            }

            lateinit var session: NsdManager.DiscoveryListener
            fun resolveNext() {
                val next = synchronized(watchLock) {
                    if (discovery !== session || resolveQueue.isEmpty()) {
                        if (discovery === session) resolving = false
                        null
                    } else {
                        resolveQueue.removeFirst()
                    }
                } ?: return
                try {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(next, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                            resolveNext()
                        }

                        override fun onServiceResolved(i: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = i.host?.hostAddress
                            val port = i.port
                            if (host != null && port > 0 && isLocalHost(host) && isPortListening(port, host, 250)) {
                                var matched = false
                                synchronized(watchLock) {
                                    if (discovery === session) {
                                        pairingServiceName = i.serviceName
                                        matched = true
                                    }
                                }
                                if (matched) {
                                    runOnMain {
                                        val current = synchronized(watchLock) { discovery === session }
                                        if (current) {
                                            pairingHost = host
                                            pairingPort = port
                                        }
                                    }
                                    onPairingFound.forEach { it(host, port) }
                                }
                            }
                            resolveNext()
                        }
                    })
                } catch (_: Throwable) {
                    resolveNext()
                }
            }

            session = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) {}
                override fun onDiscoveryStopped(type: String) {}
                override fun onStartDiscoveryFailed(type: String, code: Int) {
                    var reset = false
                    synchronized(watchLock) {
                        if (discovery === this) {
                            discovery = null
                            watchCount = 0
                            resolving = false
                            resolveQueue.clear()
                            pairingServiceName = null
                            reset = true
                        }
                    }
                    if (reset) clearPairing()
                }
                override fun onStopDiscoveryFailed(type: String, code: Int) {}
                override fun onServiceLost(info: NsdServiceInfo) {
                    var reset = false
                    synchronized(watchLock) {
                        if (discovery === this && (pairingServiceName == null || info.serviceName == pairingServiceName)) {
                            pairingServiceName = null
                            reset = true
                        }
                    }
                    if (reset) {
                        runOnMain {
                            val current = synchronized(watchLock) { discovery === this && pairingServiceName == null }
                            if (current) {
                                pairingPort = 0
                                pairingHost = "127.0.0.1"
                            }
                        }
                    }
                }
                override fun onServiceFound(info: NsdServiceInfo) {
                    val startNow = synchronized(watchLock) {
                        if (discovery !== this) return
                        resolveQueue.addLast(info)
                        if (resolving) false else {
                            resolving = true
                            true
                        }
                    }
                    if (startNow) resolveNext()
                }
            }
            try {
                nsd.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, session)
                discovery = session
                watchCount = 1
            } catch (_: Throwable) {
                discovery = null
                watchCount = 0
                resolving = false
                resolveQueue.clear()
                pairingServiceName = null
                startFailed = true
            }
        }
        if (startFailed) {
            clearPairing()
            return false
        }
        return true
    }

    fun stopWatching(ctx: Context) {
        var l: NsdManager.DiscoveryListener? = null
        var clear = false
        synchronized(watchLock) {
            if (watchCount > 0) watchCount--
            if (watchCount > 0) return
            l = discovery
            discovery = null
            resolving = false
            resolveQueue.clear()
            pairingServiceName = null
            clear = true
        }
        if (clear) clearPairing()
        val toStop = l
        if (toStop != null) {
            try {
                ctx.applicationContext.getSystemService(NsdManager::class.java)?.stopServiceDiscovery(toStop)
            } catch (_: Throwable) {
            }
        }
    }
}
