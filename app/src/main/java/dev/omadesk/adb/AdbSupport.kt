package dev.omadesk.adb

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import io.github.muntashirakon.adb.AdbPairingRequiredException
import java.io.EOFException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.IdentityHashMap
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

enum class DebugSwitchState { ON, OFF, UNKNOWN }

enum class AdbTransport(val label: String) {
    NONE(""),
    SHIZUKU("Shizuku"),
    TCP("TCP"),
    WIRELESS("Wireless"),
    EXTERNAL("External"),
}

enum class AdbErrorKind { PAIRING_REQUIRED, TRANSIENT, FATAL }

val REDACTED_DEBUG_KEYS = setOf(
    "adb_enabled",
    "development_settings_enabled",
    "adb_wifi_enabled",
)

/**
 * Normalizes a developer/ADB global setting value, returning [DebugSwitchState.UNKNOWN] when the
 * platform redacts the key (such as Android 17 / API 37+) or reading failed.
 */
fun platformDebugSwitchState(key: String, rawOn: Boolean?, sdkInt: Int): DebugSwitchState = when {
    rawOn == true -> DebugSwitchState.ON
    rawOn == null -> DebugSwitchState.UNKNOWN
    sdkInt >= 37 && key in REDACTED_DEBUG_KEYS -> DebugSwitchState.UNKNOWN
    else -> DebugSwitchState.OFF
}

const val RESTRICTED_SETTINGS_APPOP = "ACCESS_RESTRICTED_SETTINGS"

/**
 * Shell command that lifts Android 13+ restricted settings for [packageName]. Run via the
 * on-device ADB/Shizuku shell before enabling a sideloaded accessibility service; callers should
 * treat unknown-op failures on older/OEM shells as best-effort.
 */
fun allowRestrictedSettingsCommand(packageName: String): String =
    "cmd appops set $packageName $RESTRICTED_SETTINGS_APPOP allow 2>&1"

/**
 * Parses `dumpsys accessibility` output and returns whether its `Enabled services:` list(s)
 * contain a component for [packageName]. Tolerates nested/duplicated braces as printed by
 * Android 15 (`Enabled services:{{pkg/pkg.Class}}`), comma or newline separated lists, and
 * both `pkg/pkg.Class` and `pkg/.Class` component names. Returns `null` when the dump has no
 * `Enabled services:` block (unexpected format), so callers do not mistake a parse failure for
 * a restricted service.
 */
fun accessibilityDumpHasEnabledService(dump: String, packageName: String): Boolean? {
    val marker = "Enabled services:"
    val prefix = "$packageName/"
    var found = false
    var from = 0
    while (true) {
        val at = dump.indexOf(marker, from)
        if (at < 0) break
        found = true
        var pos = at + marker.length
        while (pos < dump.length && (dump[pos] == ' ' || dump[pos] == '\t')) pos++
        val start = pos
        if (pos < dump.length && dump[pos] == '{') {
            // Scan to the matching outer brace so doubled braces (Android 15) and multi-line
            // component lists are captured intact.
            var depth = 0
            var closed = false
            while (pos < dump.length) {
                when (dump[pos]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            pos++
                            closed = true
                            break
                        }
                    }
                }
                pos++
            }
            if (!closed) {
                // Unbalanced braces: only inspect the marker's own line.
                val lineEnd = dump.indexOf('\n', start).let { if (it < 0) dump.length else it }
                pos = lineEnd
            }
        } else {
            while (pos < dump.length && dump[pos] != '\n' && dump[pos] != '\r') pos++
        }
        val components = dump.substring(start, pos)
            .replace('{', '\n')
            .replace('}', '\n')
            .split(',', '\n', '\r')
        if (components.any { it.trim().startsWith(prefix) }) return true
        from = if (pos > at) pos else at + marker.length
    }
    return if (found) false else null
}

/**
 * Returns true when AccessibilityManagerService logged that it skipped Omadesk's service because
 * Android's restricted-settings/device-admin policy disallowed it.
 */
fun accessibilityRestrictedSettingsSkipped(logcat: String, packageName: String): Boolean =
    logcat.lineSequence().any { line ->
        line.contains("Skipping enabling service disallowed", ignoreCase = true) &&
            line.contains(packageName, ignoreCase = true)
    }

/**
 * Classifies a failed accessibility enable attempt: the service was stripped from the secure
 * setting, the accessibility dump no longer lists it as enabled, or the dump could not be parsed
 * and the system logged that it skipped the service by policy. When the dump explicitly lists the
 * service as enabled, a stale log line does not count as blocked. [dumpListsService] is `null`
 * when the dump could not be parsed.
 */
fun restrictedSettingsBlocked(
    serviceListed: Boolean,
    dumpListsService: Boolean?,
    skipLogged: Boolean,
): Boolean = !serviceListed || dumpListsService == false || (dumpListsService == null && skipLogged)

/**
 * Returns the runtime permission required for NSD local-network ADB discovery on [sdkInt], or
 * `null` when none is required.
 */
fun localNetworkPermission(sdkInt: Int = Build.VERSION.SDK_INT): String? = when {
    sdkInt >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
    sdkInt >= 36 -> Manifest.permission.NEARBY_WIFI_DEVICES
    else -> null
}

/**
 * Builds an ordered, deduplicated list of candidate ADB ports in `1..65535`:
 * live `service.adb.tls.port`, boot-matched [savedPort], then [tcpPropPort].
 */
fun planPortCandidates(
    bootCount: Int,
    savedPort: Int,
    savedPortBoot: Int,
    tlsPropPort: Int,
    tcpPropPort: Int,
): List<Int> {
    val ordered = LinkedHashSet<Int>()
    fun addValid(port: Int) {
        if (port in 1..65535) ordered.add(port)
    }

    addValid(tlsPropPort)
    if (bootCount > 0 && savedPortBoot == bootCount) addValid(savedPort)
    addValid(tcpPropPort)

    return ordered.toList()
}

/**
 * Classifies an ADB connection failure across its entire cause chain, preferring
 * [AdbErrorKind.PAIRING_REQUIRED] over [AdbErrorKind.TRANSIENT] over [AdbErrorKind.FATAL].
 */
fun classifyAdbError(t: Throwable): AdbErrorKind {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var current: Throwable? = t
    var best = AdbErrorKind.FATAL
    var depth = 0
    while (current != null && depth < 64 && visited.add(current)) {
        when (classifySingleThrowable(current)) {
            AdbErrorKind.PAIRING_REQUIRED -> return AdbErrorKind.PAIRING_REQUIRED
            AdbErrorKind.TRANSIENT -> best = AdbErrorKind.TRANSIENT
            AdbErrorKind.FATAL -> Unit
        }
        current = current.cause
        depth++
    }
    return best
}

private fun classifySingleThrowable(t: Throwable): AdbErrorKind = when (t) {
    is AdbPairingRequiredException -> AdbErrorKind.PAIRING_REQUIRED
    is SSLException -> {
        val msg = t.message.orEmpty()
        val certRejected = msg.contains("CERTIFICATE_UNKNOWN", ignoreCase = true) ||
            msg.contains("BAD_CERTIFICATE", ignoreCase = true) ||
            msg.contains("SSLV3_ALERT", ignoreCase = true) ||
            msg.contains("UNRECOGNIZED", ignoreCase = true)
        val transientReset = msg.contains("Connection reset", ignoreCase = true) ||
            msg.contains("Broken pipe", ignoreCase = true) ||
            msg.contains("EOF", ignoreCase = true)
        when {
            certRejected -> AdbErrorKind.PAIRING_REQUIRED
            t is SSLHandshakeException && !transientReset -> AdbErrorKind.PAIRING_REQUIRED
            else -> AdbErrorKind.TRANSIENT
        }
    }
    is ConnectException,
    is SocketTimeoutException,
    is SocketException,
    is EOFException -> AdbErrorKind.TRANSIENT
    else -> AdbErrorKind.FATAL
}

object AdbBackoff {
    /** Returns the exponential retry backoff in milliseconds for [failures] consecutive errors. */
    fun delayMs(failures: Int): Long = when {
        failures <= 0 -> 0L
        failures == 1 -> 15_000L
        failures == 2 -> 30_000L
        failures == 3 -> 60_000L
        else -> 120_000L
    }
}

// ---- Android platform adapters -------------------------------------------------------------------

/** Reads an integer Android system property via reflection, returning [default] on failure. */
@SuppressLint("PrivateApi")
fun readSystemPropInt(name: String, default: Int = -1): Int = runCatching {
    val cls = Class.forName("android.os.SystemProperties")
    val method = cls.getMethod("getInt", String::class.java, Int::class.javaPrimitiveType)
    method.invoke(null, name, default) as? Int ?: default
}.getOrDefault(default)

/** Reads the device's monotonic boot count from global settings, or `-1` if unavailable. */
fun getBootCount(ctx: Context): Int = runCatching {
    Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, -1)
}.getOrDefault(-1)

/** Returns true if a TCP socket connects to [host]:[port] within [timeoutMs]. */
fun isPortListening(port: Int, host: String = "127.0.0.1", timeoutMs: Int = 250): Boolean {
    if (port !in 1..65535) return false
    return runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        true
    }.getOrDefault(false)
}

/** Reads a global debug switch and maps Android 17+ redacted keys to [DebugSwitchState.UNKNOWN]. */
fun debugSwitchState(ctx: Context, key: String): DebugSwitchState {
    val rawOn = runCatching { Settings.Global.getInt(ctx.contentResolver, key, 0) != 0 }.getOrNull()
    return platformDebugSwitchState(key, rawOn, Build.VERSION.SDK_INT)
}
