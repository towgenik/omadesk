package dev.omadesk.adb

import android.Manifest
import io.github.muntashirakon.adb.AdbPairingRequiredException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

class AdbSupportTest {
    @Test
    fun platformDebugSwitchStateHandlesRedactionBySdk() {
        val redactedKeys = listOf("adb_wifi_enabled", "adb_enabled", "development_settings_enabled")
        for (key in redactedKeys) {
            for (sdk in listOf(35, 36)) {
                assertEquals(DebugSwitchState.ON, platformDebugSwitchState(key, true, sdk))
                assertEquals(DebugSwitchState.OFF, platformDebugSwitchState(key, false, sdk))
                assertEquals(DebugSwitchState.UNKNOWN, platformDebugSwitchState(key, null, sdk))
            }
            assertEquals(DebugSwitchState.ON, platformDebugSwitchState(key, true, 37))
            assertEquals(DebugSwitchState.UNKNOWN, platformDebugSwitchState(key, false, 37))
            assertEquals(DebugSwitchState.UNKNOWN, platformDebugSwitchState(key, null, 37))
        }

        val nonRedacted = "stay_on_while_plugged_in"
        assertEquals(DebugSwitchState.ON, platformDebugSwitchState(nonRedacted, true, 37))
        assertEquals(DebugSwitchState.OFF, platformDebugSwitchState(nonRedacted, false, 37))
        assertEquals(DebugSwitchState.UNKNOWN, platformDebugSwitchState(nonRedacted, null, 37))
        assertEquals(DebugSwitchState.OFF, platformDebugSwitchState(nonRedacted, false, 35))
    }

    @Test
    fun planPortCandidatesOrdersAndDeduplicatesValidPorts() {
        assertEquals(
            listOf(37123, 38123, 5556),
            planPortCandidates(
                bootCount = 12,
                savedPort = 38123,
                savedPortBoot = 12,
                tlsPropPort = 37123,
                tcpPropPort = 5556,
            ),
        )

        // Mismatched or non-positive boot count invalidates savedPort.
        assertEquals(
            listOf(37123, 5556),
            planPortCandidates(
                bootCount = 13,
                savedPort = 38123,
                savedPortBoot = 12,
                tlsPropPort = 37123,
                tcpPropPort = 5556,
            ),
        )
        assertEquals(
            listOf(37123),
            planPortCandidates(
                bootCount = 0,
                savedPort = 38123,
                savedPortBoot = 0,
                tlsPropPort = 37123,
                tcpPropPort = -1,
            ),
        )

        // Deduplication and invalid port filtering (0, -1, 70000).
        assertEquals(
            listOf(65535, 1),
            planPortCandidates(
                bootCount = 4,
                savedPort = 1,
                savedPortBoot = 4,
                tlsPropPort = 65535,
                tcpPropPort = 65535,
            ),
        )
        assertEquals(
            emptyList<Int>(),
            planPortCandidates(
                bootCount = 4,
                savedPort = 0,
                savedPortBoot = 4,
                tlsPropPort = -1,
                tcpPropPort = 70000,
            ),
        )
    }

    @Test
    fun classifyAdbErrorIdentifiesPairingTransientAndFatal() {
        assertEquals(AdbErrorKind.PAIRING_REQUIRED, classifyAdbError(AdbPairingRequiredException("pairing required")))
        assertEquals(AdbErrorKind.PAIRING_REQUIRED, classifyAdbError(SSLException("CERTIFICATE_UNKNOWN")))
        assertEquals(AdbErrorKind.PAIRING_REQUIRED, classifyAdbError(SSLException("sslv3_alert handshake")))
        assertEquals(AdbErrorKind.PAIRING_REQUIRED, classifyAdbError(SSLException("unrecognized_name")))
        assertEquals(
            AdbErrorKind.PAIRING_REQUIRED,
            classifyAdbError(IOException("outer", SSLException("BAD_CERTIFICATE"))),
        )
        assertEquals(AdbErrorKind.PAIRING_REQUIRED, classifyAdbError(SSLHandshakeException("Handshake failed")))

        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(SSLException("Connection reset by peer")))
        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(SSLHandshakeException("Connection reset by peer")))
        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(SSLHandshakeException("Broken pipe")))
        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(SSLHandshakeException("Unexpected EOF")))
        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(ConnectException("Connection refused")))
        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(SocketTimeoutException("timed out")))
        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(SocketException("Network unreachable")))
        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(EOFException("stream closed")))
        assertEquals(AdbErrorKind.TRANSIENT, classifyAdbError(IOException("wrapped", ConnectException("refused"))))

        assertEquals(AdbErrorKind.FATAL, classifyAdbError(IllegalStateException("bad state")))

        // Cyclic cause chains must not infinite-loop.
        val a = IllegalStateException("a")
        val b = IOException("b", a)
        a.initCause(b)
        assertEquals(AdbErrorKind.FATAL, classifyAdbError(a))
    }

    @Test
    fun adbBackoffDelayMsCapsAtTwoMinutes() {
        assertEquals(0L, AdbBackoff.delayMs(-1))
        assertEquals(0L, AdbBackoff.delayMs(0))
        assertEquals(15_000L, AdbBackoff.delayMs(1))
        assertEquals(30_000L, AdbBackoff.delayMs(2))
        assertEquals(60_000L, AdbBackoff.delayMs(3))
        assertEquals(120_000L, AdbBackoff.delayMs(4))
        assertEquals(120_000L, AdbBackoff.delayMs(10))
    }

    @Test
    fun localNetworkPermissionMatchesSdk() {
        assertNull(localNetworkPermission(33))
        assertNull(localNetworkPermission(35))
        assertEquals(Manifest.permission.NEARBY_WIFI_DEVICES, localNetworkPermission(36))
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", localNetworkPermission(37))
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", localNetworkPermission(38))
    }

    @Test
    fun allowRestrictedSettingsCommandUsesAppOps() {
        assertEquals(
            "cmd appops set dev.omadesk ACCESS_RESTRICTED_SETTINGS allow 2>&1",
            allowRestrictedSettingsCommand("dev.omadesk"),
        )
    }

    @Test
    fun accessibilityDumpHasEnabledServiceParsesEnabledBlocks() {
        val dump = """
            User state:
              Enabled services:{dev.omadesk/dev.omadesk.DeskService}
              Enabled UI target services:{}
        """.trimIndent()
        assertEquals(true, accessibilityDumpHasEnabledService(dump, "dev.omadesk"))

        val shortName = "Enabled services:{com.other/.Svc, dev.omadesk/.DeskService}\n"
        assertEquals(true, accessibilityDumpHasEnabledService(shortName, "dev.omadesk"))

        val multiline = "Enabled services:{\n  dev.omadesk/dev.omadesk.DeskService\n}\n"
        assertEquals(true, accessibilityDumpHasEnabledService(multiline, "dev.omadesk"))

        assertEquals(false, accessibilityDumpHasEnabledService("Enabled services:{}", "dev.omadesk"))
        assertEquals(
            false,
            accessibilityDumpHasEnabledService("Enabled services:{com.other/com.other.Svc}", "dev.omadesk"),
        )
        assertEquals(
            false,
            accessibilityDumpHasEnabledService("Enabled services:{dev.omadesk.other/.Svc}", "dev.omadesk"),
        )

        // Unexpected/empty formats are not treated as a restricted service.
        assertEquals(false, accessibilityDumpHasEnabledService("Enabled services:\n", "dev.omadesk"))
        assertEquals(false, accessibilityDumpHasEnabledService("Enabled services: not-a-component", "dev.omadesk"))
        assertNull(
            accessibilityDumpHasEnabledService(
                "Disabled services:{dev.omadesk/dev.omadesk.DeskService}",
                "dev.omadesk",
            ),
        )
        assertNull(accessibilityDumpHasEnabledService("no accessibility state here", "dev.omadesk"))
    }

    @Test
    fun accessibilityDumpHasEnabledServiceHandlesAndroid15DoubleBraces() {
        // Exact shape printed by dumpsys accessibility on Android 15.
        val android15 = "     Bound services:{Service[label=Omadesk desktop, ...]}\n" +
            "     Enabled services:{{dev.omadesk/dev.omadesk.DeskService}}\n"
        assertEquals(true, accessibilityDumpHasEnabledService(android15, "dev.omadesk"))

        val android15ShortName = "     Enabled services:{{dev.omadesk/.DeskService}}\n"
        assertEquals(true, accessibilityDumpHasEnabledService(android15ShortName, "dev.omadesk"))

        val multiService = "     Enabled services:{{com.other/.Svc, dev.omadesk/.DeskService, dev.aux/.Svc}}\n"
        assertEquals(true, accessibilityDumpHasEnabledService(multiService, "dev.omadesk"))

        val multiServiceAbsent = "     Enabled services:{{com.other/.Svc, dev.omadesk.other/.Svc}}\n"
        assertEquals(false, accessibilityDumpHasEnabledService(multiServiceAbsent, "dev.omadesk"))

        val newlineSeparated = """
            Enabled services:{{
              dev.omadesk/dev.omadesk.DeskService
              com.other/.Svc
            }}
        """.trimIndent()
        assertEquals(true, accessibilityDumpHasEnabledService(newlineSeparated, "dev.omadesk"))

        // First user block is empty, second block lists Omadesk.
        val multipleBlocks = "Enabled services:{}\n" +
            "Enabled services:{{com.other/.Svc, dev.omadesk/.DeskService}}\n"
        assertEquals(true, accessibilityDumpHasEnabledService(multipleBlocks, "dev.omadesk"))
    }

    @Test
    fun accessibilityRestrictedSettingsSkippedMatchesPolicyLogForPackage() {
        val skipped = "12-24 10:00:00.000  1234  1234 E AccessibilityManagerService: " +
            "Skipping enabling service disallowed by device admin policy: " +
            "ComponentInfo{dev.omadesk/dev.omadesk.DeskService}"
        assertEquals(true, accessibilityRestrictedSettingsSkipped(skipped, "dev.omadesk"))
        assertEquals(
            false,
            accessibilityRestrictedSettingsSkipped("Skipping enabling service disallowed by device admin policy", "dev.omadesk"),
        )
        assertEquals(
            false,
            accessibilityRestrictedSettingsSkipped(
                "E AccessibilityManagerService: Skipping enabling service disallowed by device admin policy: " +
                    "ComponentInfo{com.other/com.other.Svc}",
                "dev.omadesk",
            ),
        )
        assertEquals(
            false,
            accessibilityRestrictedSettingsSkipped("E AccessibilityManagerService: Enabled services updated", "dev.omadesk"),
        )
    }

    @Test
    fun restrictedSettingsBlockedIgnoresStaleLogWhenDumpListsService() {
        assertEquals(true, restrictedSettingsBlocked(serviceListed = false, dumpListsService = null, skipLogged = false))
        assertEquals(true, restrictedSettingsBlocked(serviceListed = true, dumpListsService = false, skipLogged = false))
        assertEquals(false, restrictedSettingsBlocked(serviceListed = true, dumpListsService = true, skipLogged = true))
        assertEquals(true, restrictedSettingsBlocked(serviceListed = true, dumpListsService = null, skipLogged = true))
        assertEquals(false, restrictedSettingsBlocked(serviceListed = true, dumpListsService = true, skipLogged = false))
        assertEquals(false, restrictedSettingsBlocked(serviceListed = true, dumpListsService = null, skipLogged = false))
    }
}
