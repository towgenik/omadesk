package dev.omadesk.wm

/**
 * Decides when a failed overlay-window creation should trigger one accessibility-service rebind to
 * recreate the per-display accessibility overlay tokens. A secondary display hot-plugged after the
 * service bound can lack that token, so `addView(TYPE_ACCESSIBILITY_OVERLAY)` fails with
 * BadTokenException until the service reconnects once.
 */
internal object DeskHotplugPolicy {
    const val REBIND_AFTER_FAILURES = 3
    const val REBIND_COOLDOWN_MS = 15_000L

    fun shouldRebind(
        displayId: Int,
        isDefaultDisplay: Boolean,
        deskRunning: Boolean,
        failures: Int,
        alreadyRebound: Boolean,
        canWriteSecureSettings: Boolean,
        msSinceLastRebind: Long,
    ): Boolean = displayId != 0 &&
        !isDefaultDisplay &&
        !deskRunning &&
        failures >= REBIND_AFTER_FAILURES &&
        !alreadyRebound &&
        canWriteSecureSettings &&
        msSinceLastRebind >= REBIND_COOLDOWN_MS
}
