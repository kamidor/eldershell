package dev.eldershell.app.net

import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The network one run's connections go over. The caller asks [problem] before every connection (every redirect hop)
 * and between the blocks of a body, opens each connection with [open], and closes the route when the run's traffic is
 * done. Implementations: [DefaultRoute] (the default network, as Android chooses it) and the pinned route of
 * [SystemNetwork.route] (only the unmetered network the run was allowed on).
 */
interface NetworkRoute : Closeable {
    /** One connection to [url] over this route. */
    fun open(url: URL): URLConnection

    /** Null while traffic may go on over this route, else the reason id ([NetworkUse]'s ids). */
    fun problem(): String?

    /** [problem], looked at afresh where the route throttles its looks: for a request that ended unexpectedly. */
    fun problemNow(): String? = problem()

    /** Ends whatever the route watches. Never throws. */
    override fun close() {}
}

/** The default network, without a rule: "Only over Wi-Fi" is off, or the admin allowed this one run over mobile data. */
object DefaultRoute : NetworkRoute {
    override fun open(url: URL): URLConnection = url.openConnection()

    override fun problem(): String? = null
}

/** A route on which no traffic may start ([reason]: [NetworkUse]'s id); [open] refuses. */
class HeldRoute(private val reason: String) : NetworkRoute {
    override fun open(url: URL): URLConnection = throw IOException(reason)

    override fun problem(): String = reason
}

/**
 * The route of a run that must stay on one unmetered network: every connection is opened by [opener] (bound to that
 * network, so neither DNS nor TCP can fall over to another one), and [stop] (the system's network callback: the
 * network was lost or became metered) ends the run's traffic at once: [problem] says so from then on, and every
 * connection opened on the route is disconnected, which breaks off a read in progress. [look] is the backstop: the
 * rule for the pinned network now, asked at most every [lookEveryMillis] from [problem] and every time from
 * [problemNow]. [onClose] ends the watch; [offThread] runs the disconnects (the system's callback thread must not wait
 * for them), and only if there is a connection to disconnect. After [close] a stop does nothing. Pure (no Android
 * classes); never throws out of [stop], [problem], [problemNow] or [close].
 */
class PinnedRoute(
    private val opener: (URL) -> URLConnection,
    private val look: () -> String?,
    private val onClose: () -> Unit = {},
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val lookEveryMillis: Long = 1_000L,
    private val offThread: (() -> Unit) -> Unit = { it() },
) : NetworkRoute {
    private val stopped = AtomicReference<String?>(null)
    private val closed = AtomicBoolean(false)
    private val connections = ConcurrentLinkedQueue<URLConnection>()
    private var lookedAt: Long? = null

    /** True once the system watches the pinned network for this route ([SystemNetwork]); without it only [look]. */
    @Volatile
    var watching: Boolean = false
        internal set

    override fun open(url: URL): URLConnection {
        stopped.get()?.let { throw IOException(it) }
        val conn = opener(url)
        connections.add(conn)
        // Stopped while it was being opened: the stop may have missed it.
        stopped.get()?.let {
            disconnect(conn)
            throw IOException(it)
        }
        return conn
    }

    override fun problem(): String? = problem(fresh = false)

    override fun problemNow(): String? = problem(fresh = true)

    private fun problem(fresh: Boolean): String? {
        stopped.get()?.let { return it }
        val now = nowMillis()
        val last = lookedAt
        if (fresh || last == null || now - last !in 0 until lookEveryMillis) {
            lookedAt = now
            val reason = try {
                look()
            } catch (t: Throwable) {
                NetworkUse.NO_NETWORK
            }
            if (reason != null) stop(reason)
        }
        return stopped.get()
    }

    /** The pinned network is gone or no longer allowed ([reason]); the first reason stays. */
    fun stop(reason: String) {
        if (closed.get() || !stopped.compareAndSet(null, reason)) return
        if (connections.isEmpty()) return
        try {
            offThread { connections.forEach { disconnect(it) } }
        } catch (t: Throwable) {
            connections.forEach { disconnect(it) }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        connections.clear()
        try {
            onClose()
        } catch (t: Throwable) {
            // Nothing to do: the watch ends with the process at the latest.
        }
    }

    private fun disconnect(conn: URLConnection) {
        try {
            (conn as? HttpURLConnection)?.disconnect()
        } catch (t: Throwable) {
            // Already broken off.
        }
    }
}
