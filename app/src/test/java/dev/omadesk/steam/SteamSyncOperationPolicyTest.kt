package dev.omadesk.steam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamSyncOperationPolicyTest {
    @Test
    fun foregroundNeededForEveryActiveSignInAndDownloadPhase() {
        val active = listOf(
            SteamUiState.Phase.CONNECTING,
            SteamUiState.Phase.QR,
            SteamUiState.Phase.SIGNING_IN,
            SteamUiState.Phase.AWAIT_GUARD,
            SteamUiState.Phase.DOWNLOADING,
        )
        for (phase in active) {
            assertTrue("$phase should hold FGS", SteamSyncOperationPolicy.needsForeground(false, phase, false))
            assertFalse("closed $phase must release FGS", SteamSyncOperationPolicy.needsForeground(true, phase, false))
        }
    }

    @Test
    fun foregroundReleasedWhenIdleOrError() {
        for (phase in listOf(SteamUiState.Phase.SIGNED_OUT, SteamUiState.Phase.READY, SteamUiState.Phase.ERROR)) {
            assertFalse("$phase idle should not hold FGS", SteamSyncOperationPolicy.needsForeground(false, phase, false))
        }
        assertFalse(SteamSyncOperationPolicy.needsForeground(true, SteamUiState.Phase.READY, true))
    }

    @Test
    fun subscriptionRefreshHoldsForegroundEvenWhileReady() {
        assertTrue(SteamSyncOperationPolicy.needsForeground(false, SteamUiState.Phase.READY, true))
        assertFalse(SteamSyncOperationPolicy.needsForeground(false, SteamUiState.Phase.READY, false))
    }

    @Test
    fun notificationTextDescribesActiveOperationWithoutSecrets() {
        assertEquals(
            "Downloading a Wallpaper Engine Workshop item…",
            SteamSyncOperationPolicy.notificationText(SteamUiState(phase = SteamUiState.Phase.DOWNLOADING), false),
        )
        val confirm = SteamUiState(
            phase = SteamUiState.Phase.AWAIT_GUARD,
            guard = SteamUiState.SteamGuard(SteamUiState.SteamGuard.Type.DEVICE_CONFIRMATION),
        )
        assertTrue(
            SteamSyncOperationPolicy.notificationText(confirm, false).contains("Switch to the Steam app"),
        )
        val email = SteamUiState(
            phase = SteamUiState.Phase.AWAIT_GUARD,
            guard = SteamUiState.SteamGuard(SteamUiState.SteamGuard.Type.EMAIL_CODE, hint = "a@b.c"),
        )
        val emailText = SteamSyncOperationPolicy.notificationText(email, false)
        assertTrue(emailText.contains("email"))
        assertFalse(emailText.contains("a@b.c"))
        assertEquals(
            "Scan the QR code with Steam Mobile to sign in…",
            SteamSyncOperationPolicy.notificationText(SteamUiState(phase = SteamUiState.Phase.QR), false),
        )
        assertEquals(
            "Signing in to Steam…",
            SteamSyncOperationPolicy.notificationText(SteamUiState(phase = SteamUiState.Phase.SIGNING_IN), false),
        )
        assertEquals(
            "Refreshing Steam Workshop subscriptions…",
            SteamSyncOperationPolicy.notificationText(SteamUiState(phase = SteamUiState.Phase.READY), true),
        )
        assertTrue(SteamSyncOperationPolicy.TIMEOUT_STATUS.contains("background time limit"))
        assertTrue(SteamSyncOperationPolicy.TIMEOUT_STATUS.contains("try again", ignoreCase = true))
    }
}
