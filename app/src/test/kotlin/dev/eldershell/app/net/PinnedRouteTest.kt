package dev.eldershell.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class PinnedRouteTest {
    /** A connection that is never connected; records whether it was disconnected. */
    private class FakeConnection(url: URL) : HttpURLConnection(url) {
        var disconnected = false

        override fun disconnect() {
            disconnected = true
        }

        override fun usingProxy() = false

        override fun connect() = Unit
    }

    private val url = URL("https://api.github.com/x")
    private val opened = mutableListOf<FakeConnection>()
    private var look: String? = null
    private var now = 0L
    private var closed = 0

    private fun route() = PinnedRoute(
        opener = { FakeConnection(it).also(opened::add) },
        look = { look },
        onClose = { closed++ },
        nowMillis = { now },
        lookEveryMillis = 1_000L,
    )

    @Test
    fun everyConnectionGoesThroughTheOpenerOfThePinnedNetwork() {
        val route = route()
        assertNull(route.problem())
        route.open(url)
        route.open(url)
        assertEquals(2, opened.size)
        route.close()
        assertEquals(1, closed)
    }

    @Test
    fun aStopEndsTheTrafficAtOnceAndBreaksOffOpenConnections() {
        val route = route()
        route.open(url)
        route.stop(NetworkUse.NO_NETWORK)
        assertTrue(opened.single().disconnected)
        assertEquals(NetworkUse.NO_NETWORK, route.problem())
        try {
            route.open(url)
            fail("opened after the stop")
        } catch (e: IOException) {
            assertEquals(NetworkUse.NO_NETWORK, e.message)
        }
        assertEquals(1, opened.size)
        // The first reason stays.
        route.stop(NetworkUse.WAITS_FOR_UNMETERED)
        assertEquals(NetworkUse.NO_NETWORK, route.problem())
    }

    @Test
    fun theBackstopLooksAtTheNetworkAtMostOnceASecond() {
        val route = route()
        assertNull(route.problem())
        route.open(url)
        look = NetworkUse.WAITS_FOR_UNMETERED
        now += 999
        assertNull(route.problem())
        now += 1
        assertEquals(NetworkUse.WAITS_FOR_UNMETERED, route.problem())
        assertTrue(opened.single().disconnected)
        // A clock that went back looks again at once.
        val second = route()
        look = null
        assertNull(second.problem())
        now -= 10
        look = NetworkUse.NO_NETWORK
        assertEquals(NetworkUse.NO_NETWORK, second.problem())
    }

    @Test
    fun aRequestThatEndedUnexpectedlyLooksAtTheNetworkAfresh() {
        val route = route()
        assertNull(route.problem())
        look = NetworkUse.NO_NETWORK
        now += 200
        // Within the throttle the plain question does not look again; the fresh one does.
        assertNull(route.problem())
        assertEquals(NetworkUse.NO_NETWORK, route.problemNow())
        assertEquals(NetworkUse.NO_NETWORK, route.problem())
    }

    @Test
    fun aStopWithoutAConnectionStartsNoThreadAndAfterCloseNothingHappens() {
        var threads = 0
        fun counted() = PinnedRoute(
            opener = { FakeConnection(it).also(opened::add) },
            look = { look },
            onClose = { closed++ },
            offThread = { work ->
                threads++
                work()
            },
        )
        val idle = counted()
        idle.stop(NetworkUse.NO_NETWORK)
        assertEquals(0, threads)
        assertEquals(NetworkUse.NO_NETWORK, idle.problem())
        // A callback that arrives after the close: no stop, no thread, the finished connection is left alone.
        val done = counted()
        done.open(url)
        done.close()
        done.close()
        assertEquals(1, closed)
        done.stop(NetworkUse.NO_NETWORK)
        assertEquals(0, threads)
        assertFalse(opened.single().disconnected)
        assertNull(done.problem())
        // An open connection is broken off on a thread of its own.
        val busy = counted()
        busy.open(url)
        busy.stop(NetworkUse.NO_NETWORK)
        assertEquals(1, threads)
        assertTrue(opened.last().disconnected)
    }

    @Test
    fun nothingThrowsOutOfTheRoute() {
        val route = PinnedRoute(
            opener = { FakeConnection(it) },
            look = { throw IllegalStateException("binder") },
            onClose = { throw IllegalStateException("unregister") },
            offThread = { throw IllegalStateException("no thread") },
        )
        route.open(url)
        // An unreadable network counts as gone (fail-closed); the disconnects run here when no thread starts.
        assertEquals(NetworkUse.NO_NETWORK, route.problem())
        route.stop(NetworkUse.WAITS_FOR_UNMETERED)
        route.close()
    }
}
