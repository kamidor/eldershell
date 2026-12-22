package dev.eldershell.app.update

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.net.PinnedRoute
import dev.eldershell.app.net.TransportPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.URL
import java.net.URLConnection
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UpdateHttpTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: HttpServer
    private val requests: MutableList<HttpExchange> = Collections.synchronizedList(mutableListOf())
    private val headers: MutableList<Map<String, String?>> = Collections.synchronizedList(mutableListOf())
    private var handler: (HttpExchange) -> Unit = { reply(it, 404, "") }
    private val base get() = "http://127.0.0.1:${server.address.port}"
    private val apk = ByteArray(200_000) { (it * 31).toByte() }
    private val apkSha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requests += ex
            headers += listOf("User-Agent", "If-None-Match", "Cookie", "Authorization", "Accept")
                .associateWith { ex.requestHeaders.getFirst(it) }
            try {
                handler(ex)
            } finally {
                ex.close()
            }
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private fun reply(ex: HttpExchange, code: Int, body: String, extra: Map<String, String> = emptyMap()) =
        reply(ex, code, body.toByteArray(), extra)

    private fun reply(
        ex: HttpExchange,
        code: Int,
        body: ByteArray,
        extra: Map<String, String> = emptyMap(),
        length: Long? = null,
    ) {
        extra.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        val len = length ?: if (body.isEmpty()) -1 else body.size.toLong()
        ex.sendResponseHeaders(code, len)
        if (body.isNotEmpty()) ex.responseBody.use { it.write(body) }
    }

    private fun client(policy: TransportPolicy? = null, readTimeout: Int = 5_000): UpdateHttp {
        val endpoint = UpdateEndpoint(base, "owner/repo")
        return if (policy == null) {
            UpdateHttp(endpoint, readTimeoutMillis = readTimeout)
        } else {
            UpdateHttp(endpoint, policy, readTimeoutMillis = readTimeout)
        }
    }

    @Test
    fun listWithEtagThenNotModified() {
        handler = { ex ->
            assertEquals("/repos/owner/repo/releases", ex.requestURI.path)
            assertEquals("per_page=10", ex.requestURI.query)
            if (ex.requestHeaders.getFirst("If-None-Match") == "\"abc\"") {
                reply(ex, 304, "")
            } else {
                reply(ex, 200, "[]", mapOf("ETag" to "\"abc\""))
            }
        }
        val first = client().fetchReleases(null) as UpdateHttp.ListResult.Ok
        assertEquals("[]", first.body)
        assertEquals("\"abc\"", first.etag)
        // The JDK server always sends its own Date (the current time), as a real server does.
        assertTrue(kotlin.math.abs(first.dateMillis!! - System.currentTimeMillis()) < 10_000)
        val second = client().fetchReleases("\"abc\"") as UpdateHttp.ListResult.NotModified
        assertTrue(kotlin.math.abs(second.dateMillis!! - System.currentTimeMillis()) < 10_000)
        for (h in headers) {
            assertEquals(UpdateHttp.USER_AGENT, h["User-Agent"])
            assertNull(h["Cookie"])
            assertNull(h["Authorization"])
        }
        assertEquals("\"abc\"", headers[1]["If-None-Match"])
    }

    @Test
    fun oddEtagIsNeitherStoredNorSent() {
        handler = { ex -> reply(ex, 200, "[]", mapOf("ETag" to "abc\" x")) }
        assertNull((client().fetchReleases("bad etag") as UpdateHttp.ListResult.Ok).etag)
        assertNull(headers.single()["If-None-Match"])
    }

    @Test
    fun rateLimits() {
        handler = { ex -> reply(ex, 429, "", mapOf("Retry-After" to "120")) }
        assertEquals(UpdateHttp.ListResult.RateLimited(120_000), client().fetchReleases(null))
        handler = { ex ->
            reply(
                ex,
                403,
                "{}",
                mapOf(
                    "X-RateLimit-Remaining" to "0",
                    "X-RateLimit-Reset" to (System.currentTimeMillis() / 1000 + 1800).toString(),
                ),
            )
        }
        val limited = client().fetchReleases(null) as UpdateHttp.ListResult.RateLimited
        assertTrue(limited.retryAfterMillis!! in 1_780_000..1_801_000)
        handler = { ex -> reply(ex, 403, "{}") }
        assertEquals(UpdateHttp.ListResult.Failed(RequestFailure.Http(403)), client().fetchReleases(null))
        handler = { ex -> reply(ex, 500, "oops") }
        assertEquals(UpdateHttp.ListResult.Failed(RequestFailure.Http(500)), client().fetchReleases(null))
    }

    @Test
    fun oversizeListIsRefused() {
        handler = { ex -> reply(ex, 200, ByteArray((UpdateHttp.MAX_LIST_BYTES + 1).toInt()) { ' '.code.toByte() }) }
        assertEquals(UpdateHttp.ListResult.Failed(RequestFailure.TooLarge), client().fetchReleases(null))
        handler = { ex -> reply(ex, 200, ByteArray((UpdateHttp.MAX_LIST_BYTES + 1).toInt()), length = 0) }
        assertEquals(UpdateHttp.ListResult.Failed(RequestFailure.TooLarge), client().fetchReleases(null))
    }

    @Test
    fun timeoutIsAFailure() {
        handler = { ex ->
            Thread.sleep(1_500)
            reply(ex, 200, "[]")
        }
        val r = client(readTimeout = 300).fetchReleases(null) as UpdateHttp.ListResult.Failed
        assertEquals(RequestFailure.Threw("SocketTimeoutException"), r.failure)
    }

    @Test
    fun releasePolicyRefusesPlainHttpWithoutConnecting() {
        assertEquals(
            UpdateHttp.ListResult.Failed(RequestFailure.RefusedUrl),
            client(TransportPolicy.RELEASE).fetchReleases(null),
        )
        val target = tmp.newFile()
        assertEquals(
            UpdateHttp.DownloadResult.Failed(RequestFailure.RefusedRedirect),
            client(TransportPolicy.RELEASE).download(7, apk.size.toLong(), target),
        )
        assertEquals(
            UpdateHttp.SmallResult.Failed(RequestFailure.RefusedRedirect),
            client(TransportPolicy.RELEASE).fetchSmall(8),
        )
        assertTrue(requests.isEmpty())
        assertFalse(target.exists())
    }

    private fun assetServer(cdn: (HttpExchange) -> Unit) {
        handler = { ex ->
            when (ex.requestURI.path) {
                "/repos/owner/repo/releases/assets/7" -> reply(ex, 302, "", mapOf("Location" to "$base/cdn/apk"))
                "/cdn/apk" -> cdn(ex)
                else -> reply(ex, 404, "")
            }
        }
    }

    @Test
    fun downloadFollowsAnAllowedRedirectAndHashes() {
        assetServer { reply(it, 200, apk) }
        val target = tmp.newFile()
        val r = client().download(7, apk.size.toLong(), target)
        assertEquals(UpdateHttp.DownloadResult.Ok(apkSha), r)
        assertTrue(apk.contentEquals(target.readBytes()))
        assertEquals("application/octet-stream", headers.first()["Accept"])
    }

    @Test
    fun downloadRefusesWrongSizes() {
        val target = tmp.newFile()
        // A length header other than the API's size: the asset's fault.
        assetServer { reply(it, 200, apk) }
        assertEquals(
            UpdateHttp.DownloadResult.Failed(RequestFailure.SizeMismatch),
            client().download(7, apk.size + 1L, target),
        )
        assertFalse(target.exists())
        // Streamed without a length: longer than announced by the API is the asset's fault; a stream that ends
        // early may be the network's and has its own reason.
        assetServer { reply(it, 200, apk, length = 0) }
        assertEquals(
            UpdateHttp.DownloadResult.Failed(RequestFailure.TooLarge),
            client().download(7, apk.size - 1L, target),
        )
        assertEquals(
            UpdateHttp.DownloadResult.Failed(RequestFailure.Truncated),
            client().download(7, apk.size + 1L, target),
        )
        assertFalse(target.exists())
        assertEquals(UpdateHttp.DownloadResult.Failed(RequestFailure.Size), client().download(7, 0, target))
    }

    @Test
    fun downloadRefusesForeignAndInsecureRedirects() {
        val target = tmp.newFile()
        for (location in listOf(
            "https://evil.example/apk",
            "http://objects.githubusercontent.com/apk",
            "ftp://127.0.0.1/x",
        )) {
            handler = { ex -> reply(ex, 302, "", mapOf("Location" to location)) }
            assertEquals(
                location,
                UpdateHttp.DownloadResult.Failed(RequestFailure.RefusedRedirect),
                client().download(7, 10, target),
            )
        }
        handler = { ex -> reply(ex, 302, "") }
        assertEquals(UpdateHttp.DownloadResult.Failed(RequestFailure.RefusedRedirect), client().download(7, 10, target))
        // A redirect loop ends after three hops.
        requests.clear()
        handler = { ex -> reply(ex, 302, "", mapOf("Location" to "$base/again")) }
        assertEquals(UpdateHttp.DownloadResult.Failed(RequestFailure.RefusedRedirect), client().download(7, 10, target))
        assertEquals(4, requests.size)
    }

    @Test
    fun downloadCanBeCancelled() {
        assetServer { reply(it, 200, apk) }
        val target = tmp.newFile()
        assertEquals(
            UpdateHttp.DownloadResult.Failed(RequestFailure.Cancelled),
            client().download(7, apk.size.toLong(), target) { true },
        )
        assertFalse(target.exists())
    }

    @Test
    fun smallAssetIsBoundedAndSaysWhyNot() {
        handler = { ex -> reply(ex, 200, "a".repeat(2000)) }
        assertEquals(UpdateHttp.SmallResult.Failed(RequestFailure.TooLarge), client().fetchSmall(8))
        handler = { ex -> reply(ex, 200, "abc") }
        assertEquals(UpdateHttp.SmallResult.Ok("abc"), client().fetchSmall(8))
        for (code in listOf(404, 410, 503)) {
            handler = { ex -> reply(ex, code, "abc") }
            assertEquals(UpdateHttp.SmallResult.Failed(RequestFailure.Http(code)), client().fetchSmall(8))
        }
    }

    @Test
    fun theReleaseListFollowsNoRedirect() {
        var followed = false
        handler = { ex ->
            if (ex.requestURI.path == "/elsewhere") {
                followed = true
                reply(ex, 200, "[]")
            } else {
                reply(ex, 302, "", mapOf("Location" to "$base/elsewhere"))
            }
        }
        assertEquals(UpdateHttp.ListResult.Failed(RequestFailure.Http(302)), client().fetchReleases(null))
        assertFalse(followed)
    }

    @Test
    fun theChecksumRefusesForeignRedirectsAndLoops() {
        handler = { ex -> reply(ex, 302, "", mapOf("Location" to "https://evil.example/x")) }
        assertEquals(
            UpdateHttp.SmallResult.Failed(RequestFailure.RefusedRedirect),
            client(TransportPolicy.forBase(base)).fetchSmall(8),
        )
        handler = { ex -> reply(ex, 302, "", mapOf("Location" to "$base/again")) }
        assertEquals(UpdateHttp.SmallResult.Failed(RequestFailure.RefusedRedirect), client().fetchSmall(8))
    }

    /** Sends [chunks] bytes, one every [gapMillis] (each read well within the read timeout). */
    private fun drip(chunks: Int, gapMillis: Long) = { ex: HttpExchange ->
        ex.sendResponseHeaders(200, 0)
        try {
            ex.responseBody.use { out ->
                repeat(chunks) {
                    out.write('['.code)
                    out.flush()
                    Thread.sleep(gapMillis)
                }
            }
        } catch (e: java.io.IOException) {
            // The client gave up.
        }
    }

    @Test
    fun aTricklingBodyHitsTheOverallDeadline() {
        // Every read within the read timeout, but the whole body never ends.
        handler = drip(chunks = 40, gapMillis = 50)
        val slow = UpdateHttp(
            UpdateEndpoint(base, "owner/repo"),
            readTimeoutMillis = 1_000,
            listDeadlineMillis = 300,
            smallDeadlineMillis = 300,
        )
        val started = System.nanoTime()
        assertEquals(UpdateHttp.ListResult.Failed(RequestFailure.Threw("TimeoutException")), slow.fetchReleases(null))
        assertEquals(
            UpdateHttp.SmallResult.Failed(RequestFailure.Threw("TimeoutException")),
            slow.fetchSmall(8, maxBytes = 1_000),
        )
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_500)
    }

    /** Opens on the default network and records every connection; its rule says no from the [stopAtAsk]-th ask. */
    private class FakeRoute(private val stopAtAsk: Int = Int.MAX_VALUE) : NetworkRoute {
        val opened: MutableList<String> = Collections.synchronizedList(mutableListOf())
        var asks = 0

        override fun open(url: URL): URLConnection {
            opened += url.path
            return url.openConnection()
        }

        override fun problem(): String? {
            asks++
            return if (asks >= stopAtAsk) NetworkUse.WAITS_FOR_UNMETERED else null
        }
    }

    private val stopped = RequestFailure.NetworkStopped(NetworkUse.WAITS_FOR_UNMETERED)

    @Test
    fun everyRequestAndEveryRedirectHopGoesOverTheRoute() {
        assetServer { reply(it, 200, apk) }
        val route = FakeRoute()
        val target = tmp.newFile()
        assertEquals(
            UpdateHttp.DownloadResult.Ok(apkSha),
            client().download(7, apk.size.toLong(), target, route = route),
        )
        assertEquals(listOf("/repos/owner/repo/releases/assets/7", "/cdn/apk"), route.opened)
        route.opened.clear()
        client().fetchSmall(7, maxBytes = apk.size.toLong(), route = route)
        assertEquals(listOf("/repos/owner/repo/releases/assets/7", "/cdn/apk"), route.opened)
        route.opened.clear()
        client().fetchReleases(null, route)
        assertEquals(listOf("/repos/owner/repo/releases"), route.opened)
    }

    @Test
    fun aHeldRouteSendsNothing() {
        assetServer { reply(it, 200, apk) }
        val target = tmp.newFile()
        assertEquals(UpdateHttp.ListResult.Failed(stopped), client().fetchReleases(null, FakeRoute(stopAtAsk = 1)))
        assertEquals(UpdateHttp.SmallResult.Failed(stopped), client().fetchSmall(7, route = FakeRoute(stopAtAsk = 1)))
        assertEquals(
            UpdateHttp.DownloadResult.Failed(stopped),
            client().download(7, apk.size.toLong(), target, route = FakeRoute(stopAtAsk = 1)),
        )
        assertFalse(target.exists())
        assertEquals(0, requests.size)
    }

    @Test
    fun theRuleIsAskedAgainBeforeEveryRedirectHop() {
        // Allowed for the API request; the network is metered by the time its redirect to the CDN comes back.
        assetServer { reply(it, 200, apk) }
        val target = tmp.newFile()
        val route = FakeRoute(stopAtAsk = 2)
        assertEquals(
            UpdateHttp.DownloadResult.Failed(stopped),
            client().download(7, apk.size.toLong(), target, route = route),
        )
        assertEquals(listOf("/repos/owner/repo/releases/assets/7"), route.opened)
        assertEquals(listOf("/repos/owner/repo/releases/assets/7"), requests.map { it.requestURI.path })
        assertFalse(target.exists())
        assertEquals(UpdateHttp.SmallResult.Failed(stopped), client().fetchSmall(7, route = FakeRoute(stopAtAsk = 2)))
    }

    @Test
    fun theRuleIsAskedBetweenTheBlocksOfEveryBody() {
        // Two connections (two asks), then one ask per block: the fourth comes after the first block of the APK.
        assetServer { reply(it, 200, apk) }
        val target = tmp.newFile()
        val route = FakeRoute(stopAtAsk = 4)
        assertEquals(
            UpdateHttp.DownloadResult.Failed(stopped),
            client().download(7, apk.size.toLong(), target, route = route),
        )
        assertEquals(4, route.asks)
        assertFalse(target.exists())
        // The release list: one ask for the connection, then one per block.
        handler = { ex -> reply(ex, 200, "[" + " ".repeat(200_000) + "]") }
        assertEquals(UpdateHttp.ListResult.Failed(stopped), client().fetchReleases(null, FakeRoute(stopAtAsk = 2)))
    }

    @Test
    fun aRouteStoppedMeanwhileNamesEveryUnsuccessfulAnswer() {
        // The route stops with the answer (two connections for an asset, one for the list): whatever the answer
        // looks like, the request was the network's.
        val target = tmp.newFile()
        assetServer { reply(it, 500, "") }
        assertEquals(
            UpdateHttp.DownloadResult.Failed(stopped),
            client().download(7, apk.size.toLong(), target, route = FakeRoute(stopAtAsk = 3)),
        )
        assertEquals(UpdateHttp.SmallResult.Failed(stopped), client().fetchSmall(7, route = FakeRoute(stopAtAsk = 3)))
        assetServer { reply(it, 200, apk) }
        assertEquals(
            UpdateHttp.DownloadResult.Failed(stopped),
            client().download(7, apk.size + 1L, target, route = FakeRoute(stopAtAsk = 3)),
        )
        handler = { ex -> reply(ex, 502, "") }
        assertEquals(UpdateHttp.ListResult.Failed(stopped), client().fetchReleases(null, FakeRoute(stopAtAsk = 2)))
        // A short body: the end of the stream is asked about as well.
        handler = { ex -> reply(ex, 200, "[{") }
        assertEquals(UpdateHttp.ListResult.Failed(stopped), client().fetchReleases(null, FakeRoute(stopAtAsk = 4)))
        // Without a stop the same answers are what they are.
        assertEquals("[{", (client().fetchReleases(null, FakeRoute()) as UpdateHttp.ListResult.Ok).body)
        handler = { ex -> reply(ex, 502, "") }
        assertEquals(UpdateHttp.ListResult.Failed(RequestFailure.Http(502)), client().fetchReleases(null, FakeRoute()))
    }

    @Test
    fun aStopThatComesWithTheTimeLimitIsTheNetworks() {
        assetServer { reply(it, 200, apk) }
        val target = tmp.newFile()
        assertEquals(
            UpdateHttp.DownloadResult.Failed(stopped),
            client().download(7, apk.size.toLong(), target, FakeRoute(stopAtAsk = 3)) { true },
        )
        assertEquals(
            UpdateHttp.DownloadResult.Failed(RequestFailure.Cancelled),
            client().download(7, apk.size.toLong(), target, FakeRoute()) { true },
        )
    }

    /**
     * A stand-in for a connection whose body read waits until the connection is disconnected, at most
     * [maxWaitMillis]; then the read fails like a closed socket. Whether Android's own connection ends a waiting read
     * this way is assumed here, not tested (the JDK's connection does not: its close waits for the read).
     */
    private class StalledConnection(url: URL, private val maxWaitMillis: Long) : HttpURLConnection(url) {
        private val gate = CountDownLatch(1)

        override fun connect() = Unit

        override fun disconnect() = gate.countDown()

        override fun usingProxy() = false

        override fun getResponseCode() = HTTP_OK

        override fun getContentLengthLong() = -1L

        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int = read(ByteArray(1), 0, 1)

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                gate.await(maxWaitMillis, TimeUnit.MILLISECONDS)
                throw SocketException("Socket closed")
            }
        }
    }

    @Test(timeout = 10_000)
    fun aStopBreaksOffAReadThatIsWaitingForTheNetwork() {
        // The download waits for the next bytes; the network is lost meanwhile: the route disconnects the connection,
        // and with a connection that ends a waiting read on disconnect (the stand-in) the download stops at once (not
        // at the next byte or the read timeout) and the run waits.
        val route = PinnedRoute(opener = { StalledConnection(it, maxWaitMillis = 5_000) }, look = { null })
        val stopper = Thread {
            Thread.sleep(300)
            route.stop(NetworkUse.NO_NETWORK)
        }
        val target = tmp.newFile()
        val started = System.nanoTime()
        stopper.start()
        val result = client().download(7, apk.size.toLong(), target, route)
        stopper.join()
        assertEquals(UpdateHttp.DownloadResult.Failed(RequestFailure.NetworkStopped(NetworkUse.NO_NETWORK)), result)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_500)
        assertFalse(target.exists())
    }

    /** A connection whose body is [body] and then ends cleanly, as one cut short by a network change may. */
    private class EndingConnection(url: URL, private val body: ByteArray) : HttpURLConnection(url) {
        override fun connect() = Unit

        override fun disconnect() = Unit

        override fun usingProxy() = false

        override fun getResponseCode() = HTTP_OK

        override fun getContentLengthLong() = -1L

        override fun getHeaderField(name: String?): String? = null

        override fun getInputStream(): InputStream = body.inputStream()
    }

    /**
     * A list or checksum body that ends while the pinned network changed (within the
     * route's one-second look, before Android reports it) is the network's, not a failure: the end of the body takes
     * a fresh look, as the download does.
     */
    @Test
    fun theEndOfABodyLooksAtTheNetworkAfresh() {
        for (request in listOf("list", "checksum")) {
            var looks = 0
            val route = PinnedRoute(
                opener = { EndingConnection(it, "[{\"tag_name\":".toByteArray()) },
                // Allowed at the request's start, gone by its end; the clock stands still (within the throttle).
                look = { if (looks++ == 0) null else NetworkUse.WAITS_FOR_UNMETERED },
                nowMillis = { 0L },
            )
            val stopped = RequestFailure.NetworkStopped(NetworkUse.WAITS_FOR_UNMETERED)
            if (request == "list") {
                assertEquals(request, UpdateHttp.ListResult.Failed(stopped), client().fetchReleases(null, route))
            } else {
                assertEquals(request, UpdateHttp.SmallResult.Failed(stopped), client().fetchSmall(8, route = route))
            }
            assertTrue(request, looks >= 2)
        }
    }
}
