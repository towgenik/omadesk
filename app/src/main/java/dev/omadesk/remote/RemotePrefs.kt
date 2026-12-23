package dev.omadesk.remote

import android.content.Context

/**
 * Non-sensitive Remote Play host preferences.
 *
 * Never store the ticket, session id or crypto material here: those are ephemeral per
 * [RemoteHostService] start (only the LAN port and the optional tunnel toggle persist).
 */
object RemotePrefs {
    const val DEFAULT_PORT = 8787
    const val MIN_PORT = 1024
    const val MAX_PORT = 65535

    private const val FILE = "omadesk_remote"
    private const val KEY_PORT = "port"
    private const val KEY_TUNNEL = "tunnelEnabled"

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun port(ctx: Context): Int =
        sp(ctx).getInt(KEY_PORT, DEFAULT_PORT).coerceIn(MIN_PORT, MAX_PORT)

    fun setPort(ctx: Context, port: Int) {
        sp(ctx).edit().putInt(KEY_PORT, port.coerceIn(MIN_PORT, MAX_PORT)).apply()
    }

    fun tunnelEnabled(ctx: Context): Boolean =
        sp(ctx).getBoolean(KEY_TUNNEL, false)

    fun setTunnelEnabled(ctx: Context, enabled: Boolean) {
        sp(ctx).edit().putBoolean(KEY_TUNNEL, enabled).apply()
    }
}
