package dev.eldershell.app.report.telegram

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.eldershell.app.net.DefaultRoute
import dev.eldershell.app.net.HeldRoute
import dev.eldershell.app.net.MiniJson
import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.net.PinnedRoute
import dev.eldershell.app.report.SendResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLConnection
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Against a local JDK server on 127.0.0.1; never the real Bot API. */
class TelegramHttpTest {
    private val token = "123456789:AAEexampleSECRETtokenValue_0123"
    private val chat = "-1001234567890"
    private val creds = TelegramCredentials.of(token, chat)!!

    private lateinit var server: HttpServer
    private val paths: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val headers: MutableList<Map<String, String?>> = Collections.synchronizedList(mutableListOf())
    private val bodies: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
    private val redirectHits = AtomicInteger()
    private var handler: (HttpExchange) -> Unit = { reply(it, 200, """{"ok":true,"result":{}}""") }
    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/elsewhere") { ex ->
            redirectHits.incrementAndGet()
            reply(ex, 200, """{"ok":true}""")
            ex.close()
        }
        server.createContext("/") { ex ->
            paths += ex.requestURI.path
            headers += listOf("User-Agent", "Cookie", "Authorization", "Accept", "Content-Type")
                .associateWith { ex.requestHeaders.getFirst(it) }
            bodies += ex.requestBody.readBytes()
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

    private fun reply(ex: HttpExchange, code: Int, body: String, extra: Map<String, String> = emptyMap()) {
        extra.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        val bytes = body.toByteArray()
        ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
    }

    private fun client(readTimeout: Int = 5_000, maxUpload: Int = 1 shl 20, policyBase: String? = null) = TelegramHttp(
        TelegramEndpoint(base),
        policy = policyBase?.let { TelegramEndpoint.forBase(it) } ?: TelegramEndpoint.forBase(base),
        readTimeoutMillis = readTimeout,
        maxUploadBytes = maxUpload,
        randomHex = { "0123456789abcdef01234567" },
        log = { logs += it },
    )

    /** Counts the connections opened. */
    private class CountingRoute : NetworkRoute {
        val opened = AtomicInteger()
        override fun open(url: URL): URLConnection = url.openConnection().also { opened.incrementAndGet() }
        override fun problem(): String? = null
    }

    @Test
    fun sendMessagePostsPlainJson() {
        assertEquals(SendResult.Ok, client().sendMessage(creds, "Hallo <b>_x_</b>", DefaultRoute))
        assertEquals(listOf("/bot$token/sendMessage"), paths)
        val h = headers.single()
        assertEquals(TelegramHttp.USER_AGENT, h["User-Agent"])
        assertNull(h["Cookie"])
        assertNull(h["Authorization"])
        assertEquals("application/json", h["Accept"])
        assertEquals("application/json; charset=utf-8", h["Content-Type"])
        val json = MiniJson.parse(bodies.single().toString(Charsets.UTF_8)) as Map<*, *>
        assertEquals(chat, json["chat_id"])
        assertEquals("Hallo <b>_x_</b>", json["text"])
        assertNull(json["parse_mode"])
    }

    @Test
    fun sendDocumentPostsMultipart() {
        val file = "status\nevents\n".toByteArray()
        val result = client().sendDocument(creds, "eldershell-report-20261220-0100.txt", "status", file, DefaultRoute)
        assertEquals(SendResult.Ok, result)
        assertEquals(listOf("/bot$token/sendDocument"), paths)
        assertEquals(
            "multipart/form-data; boundary=----ElderShell0123456789abcdef01234567",
            headers.single()["Content-Type"],
        )
        val body = bodies.single().toString(Charsets.UTF_8)
        assertTrue(body.contains("name=\"chat_id\"\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n$chat\r\n"))
        assertTrue(body.contains("filename=\"eldershell-report-20261220-0100.txt\""))
        assertTrue(body.endsWith("status\nevents\n\r\n------ElderShell0123456789abcdef01234567--\r\n"))
    }

    @Test
    fun statusesThroughTheWire() {
        // No 401 here: the JDK's client hides the body of a 401 in streaming mode (authentication), Android's does
        // not; TelegramResponseParserTest covers it.
        val cases = listOf(
            Triple(
                403,
                """{"ok":false,"description":"Forbidden: bot was blocked by the user"}""",
                SendResult.SetupNeeded("http_403"),
            ),
            Triple(404, """{"ok":false,"description":"Not Found"}""", SendResult.SetupNeeded("http_404")),
            Triple(
                400,
                """{"ok":false,"description":"Bad Request: chat not found"}""",
                SendResult.SetupNeeded("chat_not_found"),
            ),
            Triple(429, """{"ok":false,"parameters":{"retry_after":17}}""", SendResult.RetryLater("http_429", 17)),
            Triple(500, "", SendResult.RetryLater("http_500")),
            Triple(503, "busy", SendResult.RetryLater("http_503")),
            Triple(200, """{"ok":false}""", SendResult.RetryLater("bad_response")),
        )
        for ((code, body, expected) in cases) {
            handler = { reply(it, code, body) }
            assertEquals("$code", expected, client().sendMessage(creds, "x", DefaultRoute))
        }
        handler = { reply(it, 429, "", mapOf("Retry-After" to "42")) }
        assertEquals(SendResult.RetryLater("http_429", 42), client().sendMessage(creds, "x", DefaultRoute))
    }

    @Test
    fun redirectsAreNeverFollowed() {
        for (code in listOf(301, 302, 307, 308)) {
            handler = { reply(it, code, "", mapOf("Location" to "$base/elsewhere")) }
            assertEquals(SendResult.RetryLater("http_$code"), client().sendMessage(creds, "x", DefaultRoute))
        }
        assertEquals(0, redirectHits.get())
    }

    @Test
    fun aRefusedHostOpensNoConnection() {
        val route = CountingRoute()
        val result = client(policyBase = TelegramEndpoint.API_BASE).sendMessage(creds, "x", route)
        assertEquals(SendResult.Rejected(TelegramHttp.REFUSED_URL), result)
        assertEquals(0, route.opened.get())
        assertTrue(paths.isEmpty())
    }

    @Test
    fun anOversizedUploadOpensNoConnection() {
        val route = CountingRoute()
        val limit = 10_000
        val result =
            client(maxUpload = limit).sendDocument(
                creds,
                "a.txt",
                null,
                ByteArray(limit + 1) { 'a'.code.toByte() },
                route,
            )
        assertEquals(SendResult.Rejected(TelegramHttp.TOO_LARGE), result)
        // The framing counts too: a file that fits alone but not with its framing is refused as well.
        val framed =
            client(maxUpload = limit).sendDocument(
                creds,
                "a.txt",
                null,
                ByteArray(limit - 10) { 'a'.code.toByte() },
                route,
            )
        assertEquals(SendResult.Rejected(TelegramHttp.TOO_LARGE), framed)
        val text = client(maxUpload = 100).sendMessage(creds, "x".repeat(200), route)
        assertEquals(SendResult.Rejected(TelegramHttp.TOO_LARGE), text)
        assertEquals(0, route.opened.get())
    }

    @Test
    fun anOversizedAnswerIsNoAnswer() {
        handler = { reply(it, 200, " ".repeat(70_000) + """{"ok":true}""") }
        assertEquals(SendResult.RetryLater("bad_response"), client().sendMessage(creds, "x", DefaultRoute))
        handler = { reply(it, 200, " ".repeat(60_000) + """{"ok":true}""") }
        assertEquals(SendResult.Ok, client().sendMessage(creds, "x", DefaultRoute))
    }

    /** A connection that answers 200 with an endless body, counting what is read; it records its settings. */
    private class EndlessConnection(target: URL) : HttpURLConnection(target) {
        val read = AtomicInteger()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getResponseCode() = 200
        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int = ' '.code.also { this@EndlessConnection.read.incrementAndGet() }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(' '.code.toByte(), off, off + len)
                this@EndlessConnection.read.addAndGet(len)
                return len
            }
        }
    }

    private fun endlessRoute(opened: MutableList<EndlessConnection>) = object : NetworkRoute {
        override fun open(url: URL): URLConnection = EndlessConnection(url).also { opened += it }
        override fun problem(): String? = null
    }

    /** The answer limit itself, not only the parser's: an endless answer is read up to 64 KiB and a block. */
    @Test
    fun anEndlessAnswerIsReadOnlyToTheLimit() {
        val opened = mutableListOf<EndlessConnection>()
        val http = TelegramHttp(TelegramEndpoint(TelegramEndpoint.API_BASE), maxResponseBytes = 64 * 1024L)
        assertEquals(SendResult.RetryLater("bad_response"), http.sendMessage(creds, "x", endlessRoute(opened)))
        assertTrue(opened.single().read.get() <= 2 * 64 * 1024)
    }

    /** The connection never follows a redirect itself (on Android's stack too), never caches, and only posts. */
    @Test
    fun connectionSettings() {
        val opened = mutableListOf<EndlessConnection>()
        TelegramHttp(TelegramEndpoint(TelegramEndpoint.API_BASE)).sendMessage(creds, "x", endlessRoute(opened))
        val conn = opened.single()
        assertFalse(conn.instanceFollowRedirects)
        assertFalse(conn.useCaches)
        assertEquals("POST", conn.requestMethod)
    }

    /** Credentials that bypassed the format check (only possible by reflection) never reach a URL. */
    @Test
    fun aMalformedTokenNeverReachesTheUrl() {
        val make = TelegramCredentials::class.java.getDeclaredConstructor(String::class.java, String::class.java)
        make.isAccessible = true
        val bad = make.newInstance("1/../../evil?x=", "42") as TelegramCredentials
        val route = CountingRoute()
        val result = client(policyBase = base).sendMessage(bad, "x", route)
        assertEquals(SendResult.RetryLater("io:IllegalArgumentException"), result)
        assertEquals(0, route.opened.get())
    }

    /** Records what is uploaded; answers 200 with [answer], each read of it first running [onRead]. */
    private class RecordingConnection(
        target: URL,
        private val answer: String = """{"ok":true}""",
        private val onRead: () -> Unit = {},
    ) : HttpURLConnection(target) {
        val written = AtomicInteger()
        val codeAsked = AtomicInteger()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = object : OutputStream() {
            override fun write(b: Int) {
                written.incrementAndGet()
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                written.addAndGet(len)
            }
        }
        override fun getResponseCode(): Int = 200.also { codeAsked.incrementAndGet() }
        override fun getInputStream(): InputStream = object : InputStream() {
            private val bytes = answer.toByteArray()
            private var at = 0
            override fun read(): Int {
                onRead()
                return if (at < bytes.size) bytes[at++].toInt() else -1
            }

            // One byte per read, as a socket that trickles: the deadline is checked between reads.
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val c = read()
                if (c < 0) return -1
                b[off] = c.toByte()
                return 1
            }
        }
    }

    private fun recordingRoute(conn: (URL) -> RecordingConnection, problem: () -> String?) = object : NetworkRoute {
        override fun open(url: URL): URLConnection = conn(url)
        override fun problem(): String? = problem()
    }

    @Test
    fun aRouteStoppedDuringTheUploadEndsIt() {
        var asked = 0
        var conn: RecordingConnection? = null
        val route = recordingRoute({ RecordingConnection(it).also { c -> conn = c } }) {
            if (++asked >= 4) NetworkUse.WAITS_FOR_UNMETERED else null
        }
        val result = client().sendMessage(creds, "x".repeat(100_000), route)
        // Part of the body went out: delivery unknown, never "held back".
        assertEquals(SendResult.RetryLater("network:" + NetworkUse.WAITS_FOR_UNMETERED), result)
        assertTrue(conn!!.written.get() in 1 until 100_000)
        assertEquals(0, conn.codeAsked.get())
    }

    @Test
    fun aCancelDuringTheUploadEndsIt() {
        var asked = 0
        var conn: RecordingConnection? = null
        val route = recordingRoute({ RecordingConnection(it).also { c -> conn = c } }) { null }
        val result = client().sendMessage(creds, "x".repeat(100_000), route) { ++asked >= 4 }
        assertEquals(SendResult.RetryLater(TelegramHttp.CANCELLED), result)
        assertTrue(conn!!.written.get() in 1 until 100_000)
        assertEquals(0, conn.codeAsked.get())
    }

    @Test
    fun aRouteStoppedWhileReadingAnOkIsNoOk() {
        var held: String? = null
        val route = recordingRoute({ RecordingConnection(it) { held = NetworkUse.NO_NETWORK } }) { held }
        assertEquals(SendResult.RetryLater("network:" + NetworkUse.NO_NETWORK), client().sendMessage(creds, "x", route))
    }

    @Test
    fun aTricklingAnswerHitsTheDeadline() {
        val route = recordingRoute({ RecordingConnection(it, " ".repeat(2_000)) { Thread.sleep(20) } }) { null }
        val http = TelegramHttp(TelegramEndpoint(TelegramEndpoint.API_BASE), messageDeadlineMillis = 300)
        val started = System.nanoTime()
        assertEquals(SendResult.RetryLater("io:TimeoutException"), http.sendMessage(creds, "x", route))
        assertTrue(System.nanoTime() - started < 5_000_000_000L)
    }

    @Test
    fun aSlowServerTimesOut() {
        handler = {
            Thread.sleep(1_500)
            reply(it, 200, """{"ok":true}""")
        }
        assertEquals(
            SendResult.RetryLater("io:SocketTimeoutException"),
            client(readTimeout = 300).sendMessage(creds, "x", DefaultRoute),
        )
    }

    @Test
    fun aHeldRouteSendsNothing() {
        val result = client().sendMessage(creds, "x", HeldRoute(NetworkUse.WAITS_FOR_UNMETERED))
        assertEquals(SendResult.HeldBack("network:" + NetworkUse.WAITS_FOR_UNMETERED), result)
        assertTrue(paths.isEmpty())
    }

    @Test
    fun aRouteStoppedDuringTheRequestIsTheNetworksReason() {
        var held: String? = null
        val route = object : NetworkRoute {
            override fun open(url: URL): URLConnection = url.openConnection()
            override fun problem(): String? = held
        }
        handler = {
            held = NetworkUse.NO_NETWORK
            reply(it, 500, "")
        }
        assertEquals(SendResult.RetryLater("network:" + NetworkUse.NO_NETWORK), client().sendMessage(creds, "x", route))
    }

    @Test
    fun cancelledBeforeTheUploadSendsNothing() {
        assertEquals(
            SendResult.HeldBack(TelegramHttp.CANCELLED),
            client().sendMessage(creds, "x", DefaultRoute) { true },
        )
        assertTrue(paths.isEmpty())
    }

    /**
     * A connection that blocks where [stallAt] says (`write`, `code`) until it is disconnected, as a socket whose
     * peer stopped reading or answering does; then it fails as a closed socket does. [released] bounds the wait.
     */
    private class StallingConnection(target: URL, private val stallAt: String, private val deafDisconnects: Int = 0) :
        HttpURLConnection(target) {
        val disconnected = CountDownLatch(1)
        val disconnects = AtomicInteger()

        private fun waitForDisconnect() {
            if (!disconnected.await(STALL_SECONDS, TimeUnit.SECONDS)) throw java.io.IOException("still stalled")
        }

        private fun stall(): Nothing {
            waitForDisconnect()
            throw java.net.SocketException("Socket closed")
        }

        override fun connect() = Unit

        // The first [deafDisconnects] come too early to reach a socket, as before the connect.
        override fun disconnect() {
            if (disconnects.incrementAndGet() > deafDisconnects) disconnected.countDown()
        }
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream {
            if (stallAt == "connect") stall()
            return object : OutputStream() {
                override fun write(b: Int) = if (stallAt == "write") stall() else Unit
            }
        }
        override fun getResponseCode(): Int {
            if (stallAt == "code") stall()
            return 200
        }
        override fun getInputStream(): InputStream = object : InputStream() {
            private var sent = false
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!sent) {
                    sent = true
                    b[off] = '{'.code.toByte()
                    return 1
                }
                when (stallAt) {
                    "read" -> stall()
                    // A disconnected stream may also just end: the answer then looks cut short.
                    "readEnd" -> waitForDisconnect().let { return -1 }
                    else -> return -1
                }
            }
        }
    }

    private val stallPoints = listOf("connect", "write", "code", "read", "readEnd")

    private fun stallingRoute(stallAt: String, opened: MutableList<StallingConnection>, deaf: Int = 0) = object :
        NetworkRoute {
        override fun open(url: URL): URLConnection = StallingConnection(url, stallAt, deaf).also { opened += it }
        override fun problem(): String? = null
    }

    private fun watched(deadline: Long = 60_000) = TelegramHttp(
        TelegramEndpoint(TelegramEndpoint.API_BASE),
        messageDeadlineMillis = deadline,
        documentDeadlineMillis = deadline,
        watchEveryMillis = 20,
        log = { logs += it },
    )

    /** A write the peer never takes (a zero window): the deadline breaks the connection off from outside. */
    @Test(timeout = 60_000)
    fun aStalledUploadEndsAtTheDeadline() {
        for (stallAt in stallPoints) {
            val opened = mutableListOf<StallingConnection>()
            val started = System.nanoTime()
            val route = stallingRoute(stallAt, opened)
            val result = watched(deadline = 300).sendDocument(creds, "a.txt", "c", "f".toByteArray(), route)
            assertEquals(stallAt, SendResult.RetryLater(TelegramHttp.TIMEOUT), result)
            assertTrue(stallAt, System.nanoTime() - started < 5_000_000_000L)
            assertTrue(stallAt, opened.single().disconnects.get() >= 1)
        }
    }

    /** A cancel (a job stop, the admin left the screen) ends a blocked upload or answer wait at once. */
    @Test(timeout = 60_000)
    fun aCancelEndsABlockedConnection() {
        for (stallAt in stallPoints) {
            val opened = mutableListOf<StallingConnection>()
            val cancel = AtomicBoolean(false)
            val timer = Thread {
                Thread.sleep(200)
                cancel.set(true)
            }.apply { start() }
            val started = System.nanoTime()
            val result = watched().sendMessage(creds, "x", stallingRoute(stallAt, opened)) { cancel.get() }
            timer.join()
            // Only a connect that never got to the body is provably unsent.
            val expected = if (stallAt == "connect") {
                SendResult.HeldBack(TelegramHttp.CANCELLED)
            } else {
                SendResult.RetryLater(TelegramHttp.CANCELLED)
            }
            assertEquals(stallAt, expected, result)
            assertTrue(stallAt, System.nanoTime() - started < 5_000_000_000L)
        }
    }

    /** A disconnect that came too early (before the socket) is repeated until the request has ended. */
    @Test(timeout = 30_000)
    fun theWatchdogDisconnectsAgainUntilTheRequestEnds() {
        val opened = mutableListOf<StallingConnection>()
        val started = System.nanoTime()
        val result = watched(deadline = 200).sendMessage(creds, "x", stallingRoute("write", opened, deaf = 2))
        assertEquals(SendResult.RetryLater(TelegramHttp.TIMEOUT), result)
        assertTrue(System.nanoTime() - started < 5_000_000_000L)
        assertTrue(opened.single().disconnects.get() >= 3)
    }

    /** A real server that takes the request and never answers: the wait for the status ends at the deadline. */
    @Test(timeout = 30_000)
    fun theWaitForTheAnswerIsBoundedByTheDeadline() {
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { silent ->
            val accepted = Collections.synchronizedList(mutableListOf<java.net.Socket>())
            val acceptor = Thread {
                try {
                    while (true) accepted += silent.accept()
                } catch (e: java.io.IOException) {
                    // Closed at the end of the test.
                }
            }.apply {
                isDaemon = true
                start()
            }
            val base = "http://127.0.0.1:${silent.localPort}"
            val http = TelegramHttp(
                TelegramEndpoint(base),
                readTimeoutMillis = 20_000,
                messageDeadlineMillis = 500,
                watchEveryMillis = 20,
            )
            val started = System.nanoTime()
            assertEquals(SendResult.RetryLater(TelegramHttp.TIMEOUT), http.sendMessage(creds, "x", DefaultRoute))
            assertTrue(System.nanoTime() - started < 10_000_000_000L)
            accepted.forEach { it.close() }
            silent.close()
            acceptor.join(5_000)
        }
    }

    /** The cancel is asked between the reads of the answer too. */
    @Test
    fun aCancelWhileReadingTheAnswerEndsIt() {
        var cancel = false
        val route = recordingRoute({ RecordingConnection(it, " ".repeat(200)) { cancel = true } }) { null }
        val http = TelegramHttp(TelegramEndpoint(TelegramEndpoint.API_BASE), watchEveryMillis = 60_000)
        assertEquals(SendResult.RetryLater(TelegramHttp.CANCELLED), http.sendMessage(creds, "x", route) { cancel })
    }

    /** A boundary found in the content is replaced by another one; if every try collides, nothing is sent. */
    @Test
    fun aCollidingBoundaryIsReplaced() {
        val file = "a ----ElderShellc0111de0c0111de0c0111de0 b".toByteArray()
        val tries = ArrayDeque(listOf("c0111de0c0111de0c0111de0", "0123456789abcdef01234567"))
        val http = TelegramHttp(TelegramEndpoint(base), randomHex = { tries.removeFirst() })
        assertEquals(SendResult.Ok, http.sendDocument(creds, "a.txt", null, file, DefaultRoute))
        assertTrue(headers.single()["Content-Type"]!!.endsWith("boundary=----ElderShell0123456789abcdef01234567"))
        val route = CountingRoute()
        val always = TelegramHttp(TelegramEndpoint(base), randomHex = { "c0111de0c0111de0c0111de0" })
        assertEquals(
            SendResult.Rejected(TelegramHttp.BAD_REQUEST_BODY),
            always.sendDocument(creds, "a.txt", null, file, route),
        )
        assertEquals(0, route.opened.get())
    }

    /** Every way a request ends disconnects its connection. */
    @Test(timeout = 30_000)
    fun everyExitDisconnects() {
        val ends = mapOf<String, (URL) -> HttpURLConnection>(
            "ok" to { RecordingConnection(it) },
            "401" to { AnsweringConnection(it, 401, UNAUTHORIZED) },
            "bad answer" to { RecordingConnection(it, "<html>") },
            "cancel" to { RecordingConnection(it, " ".repeat(50)) },
        )
        for ((what, make) in ends) {
            val made = mutableListOf<HttpURLConnection>()
            val disconnects = AtomicInteger()
            val route = object : NetworkRoute {
                override fun open(url: URL): URLConnection = object : HttpURLConnection(url) {
                    val inner = make(url).also { made += it }
                    override fun connect() = Unit
                    override fun disconnect() {
                        disconnects.incrementAndGet()
                    }
                    override fun usingProxy() = false
                    override fun getOutputStream(): OutputStream = inner.outputStream
                    override fun getResponseCode(): Int = inner.responseCode
                    override fun getInputStream(): InputStream = inner.inputStream
                    override fun getErrorStream(): InputStream? = inner.errorStream
                    override fun getHeaderField(name: String?): String? = inner.getHeaderField(name)
                }
                override fun problem(): String? = null
            }
            var reads = 0
            client().sendMessage(creds, "x", route) { what == "cancel" && ++reads > 3 }
            assertEquals(what, 1, made.size)
            assertEquals(what, 1, disconnects.get())
        }
        for (stallAt in stallPoints) {
            val opened = mutableListOf<StallingConnection>()
            watched(deadline = 200).sendMessage(creds, "x", stallingRoute(stallAt, opened))
            assertTrue(stallAt, opened.single().disconnects.get() >= 1)
        }
    }

    /** Answers [code] with [body] on the error stream, as the platform's connection does for a code from 400 on. */
    private class AnsweringConnection(target: URL, private val code: Int, private val body: String) :
        HttpURLConnection(target) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getResponseCode(): Int = code
        override fun getInputStream(): InputStream = throw java.io.FileNotFoundException("error code")
        override fun getErrorStream(): InputStream = body.byteInputStream()
    }

    /** A revoked token: the Bot API's 401 read from the error stream stops the target. */
    @Test
    fun aBotApi401FromTheErrorStreamIsPermanent() {
        val route = object : NetworkRoute {
            override fun open(url: URL): URLConnection = AnsweringConnection(url, 401, UNAUTHORIZED)
            override fun problem(): String? = null
        }
        assertEquals(SendResult.SetupNeeded("http_401"), client().sendMessage(creds, "x", route))
        val empty = object : NetworkRoute {
            override fun open(url: URL): URLConnection = AnsweringConnection(url, 401, "")
            override fun problem(): String? = null
        }
        assertEquals(SendResult.RetryLater("http_401"), client().sendMessage(creds, "x", empty))
    }

    /**
     * Answers [code] with [body] in one read; the read after it (the end of the body) first runs [atEnd]. Counts the
     * requests for the output stream and the disconnects.
     */
    private class FinalReadConnection(
        target: URL,
        private val code: Int,
        private val body: String,
        private val onOutput: () -> Unit = {},
        private val atEnd: (FinalReadConnection) -> Unit = {},
    ) : HttpURLConnection(target) {
        val outputAsked = AtomicInteger()
        val written = AtomicInteger()
        val disconnected = CountDownLatch(1)
        override fun connect() = Unit
        override fun disconnect() = disconnected.countDown()
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream {
            outputAsked.incrementAndGet()
            onOutput()
            return object : OutputStream() {
                override fun write(b: Int) {
                    written.incrementAndGet()
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    written.addAndGet(len)
                }
            }
        }
        override fun getResponseCode() = code
        override fun getInputStream(): InputStream =
            if (code in 200..299) stream() else throw java.io.FileNotFoundException("error code")
        override fun getErrorStream(): InputStream = stream()
        private fun stream() = object : InputStream() {
            private var sent = false
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!sent) {
                    sent = true
                    val bytes = body.toByteArray()
                    bytes.copyInto(b, off)
                    return bytes.size
                }
                atEnd(this@FinalReadConnection)
                return -1
            }
        }
    }

    /**
     * A complete 429 with its wait stays as it is, although the watchdog breaks the connection off (a cancel, the
     * deadline) after the answer was read: its reason applies only to an interrupted request.
     */
    @Test(timeout = 30_000)
    fun aCompleteAnswerOutlivesTheWatchdog() {
        for (why in listOf("cancel", "deadline")) {
            val cancel = AtomicBoolean(false)
            val brokeOff = AtomicBoolean(false)
            val route = object : NetworkRoute {
                override fun open(url: URL): URLConnection = FinalReadConnection(url, 429, TOO_MANY) { c ->
                    if (why == "cancel") cancel.set(true)
                    brokeOff.set(c.disconnected.await(10, TimeUnit.SECONDS))
                }
                override fun problem(): String? = null
            }
            val result = watched(deadline = if (why == "deadline") 200 else 60_000).sendMessage(creds, "x", route) {
                cancel.get()
            }
            assertTrue(why, brokeOff.get())
            assertEquals(why, SendResult.RetryLater("http_429", 3600), result)
        }
    }

    /** A complete Bot API answer stays as it is although the route's network went away after it was read. */
    @Test
    fun aCompleteAnswerOutlivesARouteStop() {
        val cases = listOf(
            Triple(401, UNAUTHORIZED, SendResult.SetupNeeded("http_401")),
            Triple(400, """{"ok":false,"description":"Bad Request: x"}""", SendResult.Rejected("http_400")),
            Triple(429, TOO_MANY, SendResult.RetryLater("http_429", 3600)),
            Triple(200, """{"ok":true}""", SendResult.Ok),
        )
        for ((code, body, expected) in cases) {
            var held: String? = null
            val route = object : NetworkRoute {
                override fun open(url: URL): URLConnection =
                    FinalReadConnection(url, code, body) { held = NetworkUse.NO_NETWORK }
                override fun problem(): String? = held
            }
            assertEquals("$code", expected, client().sendMessage(creds, "x", route))
            assertEquals(NetworkUse.NO_NETWORK, held)
        }
        // An inconclusive answer gets the route's reason; the body went out, so it may have been delivered.
        var held: String? = null
        val route = object : NetworkRoute {
            override fun open(url: URL): URLConnection =
                FinalReadConnection(url, 502, "<html>") { held = NetworkUse.NO_NETWORK }
            override fun problem(): String? = held
        }
        assertEquals(SendResult.RetryLater("network:" + NetworkUse.NO_NETWORK), client().sendMessage(creds, "x", route))
    }

    /**
     * A tick of the watchdog that is still running when the request ends (here parked inside the cancel question)
     * publishes no reason and disconnects nothing afterwards.
     */
    @Test(timeout = 30_000)
    fun aTickStillRunningAfterTheEndDoesNothing() {
        val parked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "test-watchdog") }
        try {
            val fromWatchdog = AtomicInteger()
            val route = object : NetworkRoute {
                override fun open(url: URL): URLConnection = object : HttpURLConnection(url) {
                    override fun connect() = Unit
                    override fun disconnect() {
                        if (Thread.currentThread().name == "test-watchdog") fromWatchdog.incrementAndGet()
                    }
                    override fun usingProxy() = false
                    override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

                    // The request ends only once the tick is parked.
                    override fun getResponseCode(): Int = 502.also { parked.await(10, TimeUnit.SECONDS) }
                    override fun getInputStream(): InputStream = throw java.io.FileNotFoundException("error code")
                    override fun getErrorStream(): InputStream? = null
                }
                override fun problem(): String? = null
            }
            val http = TelegramHttp(
                TelegramEndpoint(TelegramEndpoint.API_BASE),
                watchEveryMillis = 20,
                watchdog = { executor },
            )
            val cancelled = {
                if (Thread.currentThread().name == "test-watchdog") {
                    parked.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    true
                } else {
                    false
                }
            }
            val result = http.sendMessage(creds, "x", route, cancelled)
            assertEquals(0L, parked.count)
            release.countDown()
            executor.shutdown()
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
            assertEquals(SendResult.RetryLater("http_502"), result)
            assertEquals("the late tick disconnected", 0, fromWatchdog.get())
        } finally {
            executor.shutdownNow()
        }
    }

    /**
     * The deadline, the cancel and the route are asked again after the open and before the output stream: an open
     * that took too long, or a cancel or a network change during it, sends nothing; provably unsent, so a cancel or a
     * route stop is held back.
     */
    @Test
    fun nothingIsSentAfterASlowOrCancelledOpen() {
        val cases = mapOf(
            "cancel" to SendResult.HeldBack(TelegramHttp.CANCELLED),
            "route" to SendResult.HeldBack("network:" + NetworkUse.NO_NETWORK),
            "deadline" to SendResult.RetryLater(TelegramHttp.TIMEOUT),
        )
        for ((what, expected) in cases) {
            val cancel = AtomicBoolean(false)
            var held: String? = null
            val opened = mutableListOf<FinalReadConnection>()
            val route = object : NetworkRoute {
                override fun open(url: URL): URLConnection {
                    when (what) {
                        "cancel" -> cancel.set(true)
                        "route" -> held = NetworkUse.NO_NETWORK
                        else -> Thread.sleep(300)
                    }
                    return FinalReadConnection(url, 200, """{"ok":true}""").also { opened += it }
                }
                override fun problem(): String? = held
            }
            val http = TelegramHttp(
                TelegramEndpoint(TelegramEndpoint.API_BASE),
                messageDeadlineMillis = 100,
                watchEveryMillis = 60_000,
            )
            assertEquals(what, expected, http.sendMessage(creds, "x", route) { cancel.get() })
            assertEquals(what, 0, opened.single().outputAsked.get())
        }
    }

    /**
     * Answers [code] with a `Retry-After` of [retryAfter] whose body read fails after [body]; the header is gone once
     * the body has failed, as on a connection that was broken off.
     */
    private class BrokenBodyConnection(
        target: URL,
        private val code: Int,
        private val retryAfter: String?,
        private val body: String = "",
        private val stall: () -> Unit = {},
    ) : HttpURLConnection(target) {
        @Volatile private var broken = false
        val disconnected = CountDownLatch(1)
        override fun connect() = Unit
        override fun disconnect() = disconnected.countDown()
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getResponseCode(): Int = code
        override fun getHeaderField(name: String?): String? = if (!broken && name == "Retry-After") retryAfter else null
        override fun getInputStream(): InputStream = throw java.io.FileNotFoundException("error code")
        override fun getErrorStream(): InputStream = object : InputStream() {
            private var sent = false
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!sent && body.isNotEmpty()) {
                    sent = true
                    body.toByteArray().copyInto(b, off)
                    return body.length
                }
                stall()
                broken = true
                throw java.net.SocketException("reset")
            }
        }
    }

    /**
     * A wait from the `Retry-After` header is read before the body: a 429 or a 413 whose body then breaks off keeps it.
     * Without the header the failure stays a plain transport error.
     */
    @Test
    fun aWaitInTheHeaderOutlivesABrokenBody() {
        fun send(code: Int, retryAfter: String?, body: String = ""): SendResult {
            val route = object : NetworkRoute {
                override fun open(url: URL): URLConnection = BrokenBodyConnection(url, code, retryAfter, body)
                override fun problem(): String? = null
            }
            return client().sendMessage(creds, "x", route)
        }
        assertEquals(SendResult.RetryLater("http_429", 3600), send(429, "3600"))
        assertEquals(SendResult.RetryLater("http_429", 3600), send(429, "3600", TOO_MANY.dropLast(5)))
        assertEquals(SendResult.RetryLater("http_413", 60), send(413, "60"))
        assertEquals(SendResult.RetryLater("io:SocketException"), send(429, null))
        assertEquals(SendResult.RetryLater("io:SocketException"), send(413, null))
        assertEquals(SendResult.RetryLater("io:SocketException"), send(503, "60"))
    }

    /** A 429 whose body stalls until the watchdog breaks it off (a cancel, the deadline) keeps the header's wait. */
    @Test(timeout = 30_000)
    fun aWaitInTheHeaderOutlivesTheWatchdog() {
        for (why in listOf("cancel", "deadline")) {
            val cancel = AtomicBoolean(false)
            val brokeOff = AtomicBoolean(false)
            val route = object : NetworkRoute {
                override fun open(url: URL): URLConnection {
                    lateinit var c: BrokenBodyConnection
                    c = BrokenBodyConnection(url, 429, "3600") {
                        if (why == "cancel") cancel.set(true)
                        brokeOff.set(c.disconnected.await(10, TimeUnit.SECONDS))
                    }
                    return c
                }
                override fun problem(): String? = null
            }
            val result = watched(deadline = if (why == "deadline") 200 else 60_000).sendMessage(creds, "x", route) {
                cancel.get()
            }
            assertTrue(why, brokeOff.get())
            assertEquals(why, SendResult.RetryLater("http_429", 3600), result)
        }
    }

    /**
     * The check after the open asks the route afresh: a pinned network that became metered during the open stops the
     * request before its output stream, although the route's throttled look would still say "fine".
     */
    @Test
    fun theCheckAfterTheOpenAsksTheRouteAfresh() {
        var metered = false
        val opened = mutableListOf<FinalReadConnection>()
        val route = PinnedRoute(
            opener = { url ->
                metered = true
                FinalReadConnection(url, 200, """{"ok":true}""").also { opened += it }
            },
            look = { if (metered) NetworkUse.WAITS_FOR_UNMETERED else null },
            nowMillis = { 0L },
            lookEveryMillis = 60_000,
        )
        val http = TelegramHttp(TelegramEndpoint(TelegramEndpoint.API_BASE), watchEveryMillis = 60_000)
        assertEquals(
            SendResult.HeldBack("network:" + NetworkUse.WAITS_FOR_UNMETERED),
            http.sendMessage(creds, "x", route),
        )
        assertEquals(0, opened.single().outputAsked.get())
    }

    @Test
    fun theRouteIsAskedAfreshAgainBeforeTheFirstBodyByte() {
        // The route turns metered while the output stream is obtained (that connects): no body byte goes out.
        var metered = false
        val opened = mutableListOf<FinalReadConnection>()
        val route = PinnedRoute(
            opener = { url ->
                FinalReadConnection(url, 200, """{"ok":true}""", onOutput = { metered = true }).also { opened += it }
            },
            look = { if (metered) NetworkUse.WAITS_FOR_UNMETERED else null },
            nowMillis = { 0L },
            lookEveryMillis = 60_000,
        )
        val http = TelegramHttp(TelegramEndpoint(TelegramEndpoint.API_BASE), watchEveryMillis = 60_000)
        assertEquals(
            SendResult.HeldBack("network:" + NetworkUse.WAITS_FOR_UNMETERED),
            http.sendMessage(creds, "x", route),
        )
        assertEquals(1, opened.single().outputAsked.get())
        assertEquals(0, opened.single().written.get())
    }

    private companion object {
        const val STALL_SECONDS = 15L
        const val UNAUTHORIZED = """{"ok":false,"error_code":401,"description":"Unauthorized"}"""
        const val TOO_MANY = """{"ok":false,"error_code":429,"parameters":{"retry_after":3600}}"""
    }
}
