package dev.omadesk.steam

/**
 * Pure lifecycle rules for the optional Steam sync foreground service (Android 15 blocks
 * background network access, so sign-in/QR polling/Steam Guard waits and downloads need a
 * `dataSync` foreground service while they run).
 */
internal object SteamSyncOperationPolicy {
    const val TIMEOUT_STATUS =
        "Steam sync stopped: Android's background time limit was reached. Open Omadesk and try again."
    const val FOREGROUND_UNAVAILABLE_STATUS =
        "Steam sync stopped: Android blocked the background service. Keep Omadesk open and try again."
    const val CANCELLED_DOWNLOAD_STATUS = "Download cancelled."
    const val CANCELLED_REFRESH_STATUS = "Subscription refresh cancelled."

    /** True while a Steam network operation is in flight (or a subscription refresh job runs). */
    fun needsForeground(closed: Boolean, phase: SteamUiState.Phase, subsActive: Boolean): Boolean {
        if (closed) return false
        if (subsActive) return true
        return when (phase) {
            SteamUiState.Phase.CONNECTING,
            SteamUiState.Phase.QR,
            SteamUiState.Phase.SIGNING_IN,
            SteamUiState.Phase.AWAIT_GUARD,
            SteamUiState.Phase.DOWNLOADING -> true
            SteamUiState.Phase.SIGNED_OUT,
            SteamUiState.Phase.READY,
            SteamUiState.Phase.ERROR -> false
        }
    }

    /** Short, non-sensitive text shown in the foreground notification. */
    fun notificationText(state: SteamUiState, subsActive: Boolean): String = when {
        state.phase == SteamUiState.Phase.DOWNLOADING -> "Downloading a Wallpaper Engine Workshop item…"
        state.phase == SteamUiState.Phase.AWAIT_GUARD -> when (state.guard?.type) {
            SteamUiState.SteamGuard.Type.DEVICE_CONFIRMATION ->
                "Switch to the Steam app and approve this sign-in. Omadesk keeps waiting…"
            SteamUiState.SteamGuard.Type.EMAIL_CODE -> "Waiting for your Steam Guard email code…"
            SteamUiState.SteamGuard.Type.DEVICE_CODE -> "Waiting for your Steam Guard code…"
            null -> "Waiting for Steam Guard…"
        }
        state.phase == SteamUiState.Phase.QR -> "Scan the QR code with Steam Mobile to sign in…"
        state.phase == SteamUiState.Phase.CONNECTING || state.phase == SteamUiState.Phase.SIGNING_IN ->
            "Signing in to Steam…"
        subsActive -> "Refreshing Steam Workshop subscriptions…"
        else -> "Keeping your Steam sync running…"
    }
}
