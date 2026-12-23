package dev.omadesk.termux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Non-exported receiver for the one-shot result broadcast of a Termux RUN_COMMAND.
 *
 * The PendingIntent is explicit (this component) and carries a random request id. Android sends a
 * PendingIntent broadcast with the identity of the PendingIntent's creator, so the broadcast reaches
 * this non-exported receiver, and no other app can send to it. A result that arrives after the
 * Omadesk process was restarted is dropped because [TermuxBridge] no longer has the request id.
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        TermuxBridge.deliverResult(intent)
    }
}
