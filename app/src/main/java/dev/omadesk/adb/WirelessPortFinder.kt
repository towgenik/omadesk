package dev.omadesk.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.io.Closeable
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Discovers the active Wireless debugging (`_adb-tls-connect._tcp`) port using serialized NSD
 * mDNS resolution and periodic `service.adb.tls.port` polling.
 */
class WirelessPortFinder(ctx: Context) : Closeable {
    private val app = ctx.applicationContext
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val lock = ReentrantLock()
    private val portChanged = lock.newCondition()

    private var closed = false
    private var started = false
    private var resolving = false
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private val candidatePorts = LinkedHashSet<Int>()
    private var propThread: Thread? = null
    private var cachedLocalAddrs: Set<String> = emptySet()
    private var cachedLocalAddrsAtNs: Long = 0L

    private fun isClosed(): Boolean = lock.withLock { closed }

    private fun localAddresses(): Set<String> {
        val now = System.nanoTime()
        lock.withLock {
            if (cachedLocalAddrs.isNotEmpty() && now - cachedLocalAddrsAtNs < TimeUnit.SECONDS.toNanos(2L)) {
                return cachedLocalAddrs
            }
        }
        val fresh = runCatching {
            NetworkInterface.getNetworkInterfaces()
                ?.toList()
                .orEmpty()
                .flatMap { ni -> runCatching { ni.inetAddresses.toList() }.getOrDefault(emptyList()) }
                .mapNotNull { it.hostAddress?.substringBefore('%') }
                .toSet()
        }.getOrDefault(emptySet())
        lock.withLock {
            if (fresh.isNotEmpty()) {
                cachedLocalAddrs = fresh
                cachedLocalAddrsAtNs = now
            }
            return fresh
        }
    }

    private fun recordPort(port: Int) {
        if (port !in 1..65535) return
        lock.withLock {
            if (closed) return
            if (candidatePorts.lastOrNull() != port) {
                candidatePorts.remove(port)
                candidatePorts.add(port)
                portChanged.signalAll()
            }
        }
    }

    private fun enqueueResolve(info: NsdServiceInfo) {
        val next: NsdServiceInfo? = lock.withLock {
            if (closed) return
            resolveQueue.addLast(info)
            if (resolving) {
                null
            } else {
                resolving = true
                resolveQueue.removeFirst()
            }
        }
        if (next != null) startResolve(next)
    }

    private fun resolveNext() {
        val next: NsdServiceInfo? = lock.withLock {
            if (closed || resolveQueue.isEmpty()) {
                resolving = false
                null
            } else {
                resolveQueue.removeFirst()
            }
        }
        if (next != null) startResolve(next)
    }

    private fun startResolve(info: NsdServiceInfo) {
        val manager = nsd ?: run {
            resolveNext()
            return
        }
        try {
            @Suppress("DEPRECATION")
            manager.resolveService(
                info,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        resolveNext()
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = serviceInfo.host?.hostAddress
                        val port = serviceInfo.port
                        if (port > 0 && host != null && host.substringBefore('%') in localAddresses()) {
                            recordPort(port)
                        }
                        resolveNext()
                    }
                },
            )
        } catch (_: Throwable) {
            resolveNext()
        }
    }

    private fun startIfNeeded() {
        val shouldStart = lock.withLock {
            if (closed || started) {
                false
            } else {
                started = true
                true
            }
        }
        if (!shouldStart) return

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                lock.withLock { if (discoveryListener === this) discoveryListener = null }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                enqueueResolve(serviceInfo)
            }
        }

        try {
            nsd?.let { manager ->
                manager.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
                lock.withLock {
                    if (!closed) {
                        discoveryListener = listener
                    } else {
                        runCatching { manager.stopServiceDiscovery(listener) }
                    }
                }
            }
        } catch (_: Throwable) {
        }

        val t = Thread(
            {
                while (!isClosed()) {
                    val p = readSystemPropInt("service.adb.tls.port", -1)
                    if (p in 1..65535) recordPort(p)
                    try {
                        Thread.sleep(400L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            },
            "Omadesk-TlsPortPoll",
        ).apply { isDaemon = true }

        lock.withLock {
            if (!closed) {
                propThread = t
                t.start()
            }
        }
    }

    /**
     * Starts discovery and property polling if not already active, then waits up to [timeoutMs] for
     * a port not in [exclude] that accepts TCP connections.
     */
    fun findPort(exclude: Set<Int> = emptySet(), timeoutMs: Long): Int? {
        startIfNeeded()
        val initialProp = readSystemPropInt("service.adb.tls.port", -1)
        if (initialProp in 1..65535) recordPort(initialProp)

        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0L))
        while (true) {
            val snapshot = lock.withLock {
                if (closed) return null
                candidatePorts.toList().asReversed()
            }
            for (candidate in snapshot) {
                if (candidate !in exclude && isPortListening(candidate)) {
                    return candidate
                }
            }
            val remainingNs = deadlineNs - System.nanoTime()
            if (remainingNs <= 0L) return null
            val waitNs = minOf(remainingNs, TimeUnit.MILLISECONDS.toNanos(250L))
            lock.withLock {
                if (closed) return null
                if (candidatePorts.toList().asReversed() == snapshot) {
                    runCatching { portChanged.awaitNanos(waitNs) }
                }
            }
        }
    }

    override fun close() {
        val listener: NsdManager.DiscoveryListener?
        val thread: Thread?
        lock.withLock {
            if (closed) return
            closed = true
            listener = discoveryListener
            discoveryListener = null
            thread = propThread
            propThread = null
            resolveQueue.clear()
            candidatePorts.clear()
            resolving = false
            portChanged.signalAll()
        }
        if (listener != null) {
            runCatching { nsd?.stopServiceDiscovery(listener) }
        }
        thread?.interrupt()
    }
}
