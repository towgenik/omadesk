package dev.omadesk.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTunnelPolicyTest {
    @Test
    fun maxConnectionsIsClampedToBoundedRange() {
        assertEquals(1, RemoteTunnelPolicy.clampMaxConnections(0))
        assertEquals(1, RemoteTunnelPolicy.clampMaxConnections(-5))
        assertEquals(32, RemoteTunnelPolicy.clampMaxConnections(32))
        assertEquals(
            RemoteTunnelPolicy.HARD_MAX_CONNECTIONS,
            RemoteTunnelPolicy.clampMaxConnections(10_000),
        )
        assertTrue(RemoteTunnelPolicy.DEFAULT_MAX_CONNECTIONS <= RemoteTunnelPolicy.HARD_MAX_CONNECTIONS)
    }

    @Test
    fun renewalRetryBacksOffExponentiallyAndCaps() {
        val base = RemoteTunnelPolicy.renewalRetryDelayMs(0)
        assertEquals(60_000L, base)
        assertEquals(120_000L, RemoteTunnelPolicy.renewalRetryDelayMs(1))
        assertEquals(240_000L, RemoteTunnelPolicy.renewalRetryDelayMs(2))
        assertEquals(480_000L, RemoteTunnelPolicy.renewalRetryDelayMs(3))
        // Capped at 15 minutes no matter how many failures accumulated.
        assertEquals(15 * 60_000L, RemoteTunnelPolicy.renewalRetryDelayMs(4))
        assertEquals(15 * 60_000L, RemoteTunnelPolicy.renewalRetryDelayMs(50))
        assertEquals(15 * 60_000L, RemoteTunnelPolicy.renewalRetryDelayMs(Int.MAX_VALUE))
    }

    @Test
    fun renewalRetryIsMonotonic() {
        var previous = 0L
        for (failures in 0..20) {
            val delay = RemoteTunnelPolicy.renewalRetryDelayMs(failures)
            assertTrue("delay must not shrink at $failures", delay >= previous)
            previous = delay
        }
    }

    @Test
    fun inboundQueueStaysSmall() {
        assertTrue(RemoteTunnelPolicy.INBOUND_QUEUE in 1..64)
    }
}
