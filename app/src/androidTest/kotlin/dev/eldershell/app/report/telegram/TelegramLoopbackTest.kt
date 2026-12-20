package dev.eldershell.app.report.telegram

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.net.DefaultRoute
import dev.eldershell.app.report.SendResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The platform's own `HttpURLConnection` against a server socket on 127.0.0.1 inside the test, through the debug
 * seam (`telegram_base_url`, loopback only; cleartext to 127.0.0.1 is allowed in debug builds only). Never the real
 * Bot API. The seam is reset afterwards, and the reset is checked.
 */
@RunWith(AndroidJUnit4::class)
class TelegramLoopbackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val creds = TelegramCredentials.of("123456789:AAEexampleSECRETtokenValue_0123", "-1001234567890")!!

    /** The accepted sockets; [sockets] and [closed] only under [lock], by the acceptor and the teardown alike. */
    private val lock = Any()
    private val sockets = mutableListOf<Socket>()
    private var closed = false
    private lateinit var server: ServerSocket

    @Volatile private var sender: Thread? = null

    @Before
    fun start() {
        server = ServerSocket().apply {
            // Small, so an upload the server never reads fills the window soon.
            receiveBufferSize = SMALL_BUFFER
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        assertTrue(DebugHooks.setTelegramBaseUrl(context, "http://127.0.0.1:${server.localPort}"))
    }

    /** The listener first (no new socket), then the accepted ones, then the sender; the seam's reset is checked. */
    @After
    fun stop() {
        try {
            closeQuietly(server)
            synchronized(lock) {
                closed = true
                sockets.forEach { closeQuietly(it) }
            }
            sender?.join(JOIN_MILLIS)
        } finally {
            assertTrue("the debug base URL was not reset", DebugHooks.setTelegramBaseUrl(context, null))
            assertNull("the debug base URL is still set", DebugHooks.telegramBaseUrl(context))
        }
    }

    private fun closeQuietly(c: java.io.Closeable) {
        try {
            c.close()
        } catch (e: java.io.IOException) {
            // Closed already.
        }
    }

    private fun accepted(): Int = synchronized(lock) { sockets.size }

    private fun serve(handle: (Socket) -> Unit) = Thread {
        try {
            while (true) {
                val s = server.accept()
                val keep = synchronized(lock) {
                    if (!closed) sockets += s
                    !closed
                }
                if (!keep) {
                    closeQuietly(s)
                    return@Thread
                }
                handle(s)
            }
        } catch (e: java.io.IOException) {
            // The server socket was closed at the end of the test.
        }
    }.apply {
        isDaemon = true
        start()
    }

    /** The request's head up to its blank line; its declared `Content-Length`. Throws on an early end. */
    private fun readHead(input: InputStream): Int {
        val head = ByteArrayOutputStream()
        while (!head.toString(Charsets.ISO_8859_1.name()).endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0) throw java.io.EOFException("head")
            head.write(b)
        }
        return head.toString(Charsets.ISO_8859_1.name()).lines()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull()
            ?: throw java.io.IOException("no Content-Length")
    }

    /** The request's head, then its whole body of the declared `Content-Length`; throws if it ends early. */
    private fun readRequest(input: InputStream): ByteArray {
        val length = readHead(input)
        val body = ByteArray(length)
        var at = 0
        while (at < length) {
            val n = input.read(body, at, length - at)
            if (n < 0) throw java.io.EOFException("body")
            at += n
        }
        return body
    }

    /**
     * (a) A POST in fixed-length streaming mode answered by a real 401 with a Bot API body: Android hands the body out
     * on the error stream, so the target stops ([SendResult.SetupNeeded]) instead of trying again.
     */
    @Test(timeout = 30_000)
    fun aBotApi401IsReadFromTheErrorStream() {
        val received = AtomicReference<ByteArray>()
        serve { s ->
            received.set(readRequest(s.getInputStream()))
            val body = """{"ok":false,"error_code":401,"description":"Unauthorized"}""".toByteArray()
            val head = "HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            s.getOutputStream().apply {
                write(head.toByteArray(Charsets.ISO_8859_1))
                write(body)
                flush()
            }
            s.close()
        }
        val http = TelegramHttp(TelegramWiring.endpoint(context))
        assertEquals(SendResult.SetupNeeded("http_401"), http.sendMessage(creds, "x", DefaultRoute))
        val body = checkNotNull(received.get()) { "no complete request body" }
        assertTrue(body.toString(Charsets.UTF_8).contains("\"chat_id\""))
    }

    /**
     * Sends a large document, on a thread of its own, to a server that reads the request's head and the first byte of
     * its body and then nothing more. Once that byte has arrived, waits until the sender is inside a write (the upload
     * stalled, the window full), then runs [stop] and waits for the end. The times from the request's start and from
     * [stop] to the end.
     */
    private fun stalledUpload(deadlineMillis: Long, cancel: AtomicBoolean, stop: () -> Unit): Stalled {
        val firstByte = CountDownLatch(1)
        serve { s ->
            val input = s.getInputStream()
            readHead(input)
            if (input.read() >= 0) firstByte.countDown()
            // Never read again.
        }
        val http = TelegramHttp(
            TelegramWiring.endpoint(context),
            documentDeadlineMillis = deadlineMillis,
            maxUploadBytes = LARGE_FILE + (1 shl 20),
            watchEveryMillis = 50,
        )
        val file = ByteArray(LARGE_FILE) { 'a'.code.toByte() }
        val result = AtomicReference<SendResult>()
        // The sender asks for a cancel before every block it writes: while the count stands still, no block goes out.
        val asks = AtomicInteger()
        lateinit var thread: Thread
        thread = Thread {
            result.set(
                http.sendDocument(creds, "a.txt", "c", file, DefaultRoute) {
                    if (Thread.currentThread() === thread) asks.incrementAndGet()
                    cancel.get()
                },
            )
        }
        sender = thread
        val started = System.nanoTime()
        thread.start()
        assertTrue("no body byte arrived: ${result.get()}", firstByte.await(WAIT_MILLIS, TimeUnit.MILLISECONDS))
        assertTrue("the upload did not stall in a write: ${result.get()}", blockedInWrite(thread, asks))
        val stopped = System.nanoTime()
        stop()
        thread.join(JOIN_MILLIS)
        val end = System.nanoTime()
        val took = (end - stopped) / 1_000_000
        assertFalse("the stalled upload did not end (${took}ms)", thread.isAlive)
        assertEquals("one connection, no second try", 1, accepted())
        return Stalled(result.get(), sinceStart = (end - started) / 1_000_000, sinceStop = took)
    }

    private data class Stalled(val result: SendResult?, val sinceStart: Long, val sinceStop: Long)

    /**
     * True once [thread] is alive and inside a write on several looks in a row while [asks] (its asks before each
     * block) stands still: the write is blocked, not making progress. False if it ends first.
     */
    private fun blockedInWrite(thread: Thread, asks: AtomicInteger): Boolean {
        val until = System.nanoTime() + WAIT_MILLIS * 1_000_000
        var inARow = 0
        var lastAsks = -1
        while (thread.isAlive && System.nanoTime() - until < 0) {
            val nowAsks = asks.get()
            val writing = thread.stackTrace.any { it.methodName.contains("write", ignoreCase = true) }
            inARow = if (writing && nowAsks == lastAsks) inARow + 1 else 0
            lastAsks = nowAsks
            if (inARow >= LOOKS_IN_A_ROW) return true
            Thread.sleep(LOOK_EVERY_MILLIS)
        }
        return false
    }

    /**
     * (b) A stalled write ends by the deadline: the watchdog's disconnect unblocks it on Android. Part of the body
     * went out, so it is "try again" (delivery unknown), never "held back".
     */
    @Test(timeout = 60_000)
    fun aStalledUploadEndsByTheDeadline() {
        val stalled = stalledUpload(deadlineMillis = 3_000, AtomicBoolean(false)) {}
        assertTrue("took ${stalled.sinceStart}ms from the start", stalled.sinceStart < 3_000 + SLACK_MILLIS)
        assertEquals(SendResult.RetryLater(TelegramHttp.TIMEOUT), stalled.result)
    }

    /** (b) A stalled write ends by a cancel as well, within a few seconds of it. */
    @Test(timeout = 60_000)
    fun aStalledUploadEndsByACancel() {
        val cancel = AtomicBoolean(false)
        val stalled = stalledUpload(deadlineMillis = 120_000, cancel) { cancel.set(true) }
        assertTrue("took ${stalled.sinceStop}ms after the cancel", stalled.sinceStop < SLACK_MILLIS)
        assertEquals(SendResult.RetryLater(TelegramHttp.CANCELLED), stalled.result)
    }

    private companion object {
        const val SMALL_BUFFER = 4 * 1024
        const val LARGE_FILE = 32 shl 20
        const val SLACK_MILLIS = 5_000L
        const val WAIT_MILLIS = 10_000L
        const val LOOK_EVERY_MILLIS = 20L
        const val LOOKS_IN_A_ROW = 3
        const val JOIN_MILLIS = 30_000L
    }
}
