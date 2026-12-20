package dev.eldershell.app.report.telegram

import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.report.AutomaticSession
import dev.eldershell.app.report.Report
import dev.eldershell.app.report.ReportNotice
import dev.eldershell.app.report.SendResult
import dev.eldershell.app.report.reason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.net.URLConnection
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * The bot token travels in the URL path, and connection exceptions name the URL. Whatever fails, no result and no log
 * line may carry the token or the chat id: only fixed reason ids.
 */
class TelegramLeakTest {
    private val token = "123456789:AAEexampleSECRETtokenValue_0123"
    private val chat = "-1001234567890"
    private val creds = TelegramCredentials.of(token, chat)!!
    private val leakUrl = "https://api.telegram.org/bot$token/sendMessage?chat_id=$chat"
    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** The failure points that really threw: each one listed must have, or its case tests nothing. */
    private val thrown: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    private fun <T> fail(at: String, e: Throwable): T {
        thrown += at
        throw e
    }

    /** A connection that fails (or answers) the way a real one may, with the URL in every message. */
    private inner class FakeConnection(
        target: URL,
        private val failAt: String,
        private val code: Int = 200,
        private val answer: String = "",
    ) : HttpURLConnection(target) {
        override fun connect() = Unit
        override fun disconnect() = if (failAt == "disconnect") fail(failAt, IllegalStateException(leakUrl)) else Unit
        override fun usingProxy() = false

        // As the platform's connection does, the connect happens in getOutputStream for a POST.
        override fun getOutputStream(): OutputStream {
            if (failAt == "connect") fail<Unit>(failAt, java.net.ConnectException("failed to connect to $leakUrl"))
            if (failAt == "output") fail<Unit>(failAt, FileNotFoundException(leakUrl))
            return object : OutputStream() {
                override fun write(b: Int) =
                    if (failAt == "write") fail(failAt, IOException("write $leakUrl $chat")) else Unit
            }
        }
        override fun getResponseCode(): Int = when (failAt) {
            "code" -> fail(failAt, java.net.SocketTimeoutException("Read timed out: $leakUrl"))
            "runtime" -> fail(failAt, IllegalArgumentException("bad $leakUrl"))
            "error" -> fail(failAt, OutOfMemoryError(leakUrl))
            else -> code
        }
        override fun getInputStream(): InputStream = if (failAt ==
            "input"
        ) {
            fail(failAt, FileNotFoundException(leakUrl))
        } else {
            ByteArrayInputStream(answer.toByteArray())
        }
        override fun getErrorStream(): InputStream = ByteArrayInputStream(answer.toByteArray())
        override fun getHeaderField(name: String?): String? = if (name == "Retry-After") "$token $chat" else null
    }

    private fun route(opener: (URL) -> URLConnection, problemOf: () -> String? = { null }) = object : NetworkRoute {
        override fun open(url: URL): URLConnection = opener(url)
        override fun problem(): String? = problemOf()
    }

    private fun http() = TelegramHttp(TelegramEndpoint(TelegramEndpoint.API_BASE), log = { logs += it })

    private val leaky = "{\"ok\":false,\"description\":\"Bad Request: chat $chat token $token not found\"}"

    private fun routes(): List<Pair<String, NetworkRoute>> = listOf(
        "open" to route({ fail("open", IOException(leakUrl)) }),
        "problem" to route(
            { fail("open", IOException(leakUrl)) },
            { fail("problem", IllegalStateException(leakUrl)) },
        ),
    ) + listOf("connect", "output", "write", "code", "runtime", "error", "input", "disconnect").map { at ->
        at to route({ FakeConnection(it, at) })
    } + listOf(200, 400, 401, 404, 429, 500).map { code ->
        "answer $code" to route({ FakeConnection(it, "none", code, leaky) })
    }

    private val failurePoints = setOf("open", "problem") +
        listOf("connect", "output", "write", "code", "runtime", "error", "input", "disconnect")

    private fun assertClean(what: String, result: SendResult) {
        val reason = result.reason
        assertTrue("$what: $reason", REASON.matches(reason))
        for (text in listOf(result.toString(), reason) + logs) {
            assertFalse("$what leaks: $text", token in text || chat in text || "bot1" in text || "api.telegram" in text)
            assertFalse("$what leaks: $text", token.substringAfter(':') in text)
        }
    }

    /** Each operation on its own must reach every failure point: one cannot skip a point the other reached. */
    @Test
    fun noFailureCarriesTheTokenOrTheChat() {
        val operations = mapOf<String, (NetworkRoute) -> SendResult>(
            "message" to { r -> http().sendMessage(creds, "x", r) },
            "document" to { r -> http().sendDocument(creds, "a.txt", "c", "f".toByteArray(), r) },
        )
        for ((op, send) in operations) {
            thrown.clear()
            for ((what, r) in routes()) assertClean("$op $what", send(r))
            assertEquals("every failure point threw ($op)", failurePoints, thrown.toSet())
        }
        assertTrue("the failures were logged", logs.size > 10)
    }

    /** What the platform's own connection throws when nothing listens: the real exception, not a fake one. */
    @Test
    fun aRealRefusedConnectionCarriesNothing() {
        val port = ServerSocket(0).use { it.localPort }
        val real = TelegramHttp(TelegramEndpoint("http://127.0.0.1:$port"), log = { logs += it })
        val local = object : NetworkRoute {
            override fun open(url: URL): URLConnection = url.openConnection()
            override fun problem(): String? = null
        }
        val message = real.sendMessage(creds, "x", local)
        assertTrue("$message", message is SendResult.RetryLater && message.reason.startsWith("io:"))
        assertClean("real message", message)
        assertClean("real document", real.sendDocument(creds, "a.txt", "c", "f".toByteArray(), local))
    }

    /** Whatever builds the request throws (a random source, a log): a fixed reason id, nothing thrown out. */
    @Test
    fun nothingThrowsOutOfTheClient() {
        val ok = route({ FakeConnection(it, "none", 200, "{\"ok\":true}") })
        val broken = TelegramHttp(
            TelegramEndpoint(TelegramEndpoint.API_BASE),
            randomHex = { fail("random", IllegalStateException("random $token")) },
            log = { fail("log", IllegalStateException("log $token")) },
        )
        assertClean("random", broken.sendDocument(creds, "a.txt", "c", "f".toByteArray(), ok))
        assertClean("log", broken.sendMessage(creds, "x", route({ fail("open", IOException(leakUrl)) })))
        assertEquals(SendResult.Ok, broken.sendMessage(creds, "x", ok))
        // No request without its watchdog: nothing is sent, and it is tried again later.
        val noWatchdog = TelegramHttp(
            TelegramEndpoint(TelegramEndpoint.API_BASE),
            watchdog = { fail("watchdog", IllegalStateException("watchdog $token")) },
            log = { logs += it },
        )
        val written = AtomicInteger()
        val counting = route({
            object : HttpURLConnection(it) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getOutputStream(): OutputStream = object : OutputStream() {
                    override fun write(b: Int) {
                        written.incrementAndGet()
                    }
                }
                override fun getResponseCode() = 200
                override fun getInputStream(): InputStream = ByteArrayInputStream("{\"ok\":true}".toByteArray())
            }
        })
        val result = noWatchdog.sendMessage(creds, "x", counting)
        assertEquals(SendResult.RetryLater(TelegramHttp.NO_WATCHDOG), result)
        assertClean("watchdog", result)
        assertEquals(0, written.get())
        assertEquals(setOf("random", "log", "open", "watchdog"), thrown.toSet())
    }

    @Test
    fun theTargetCatchesWhatItsPartsThrow() = runBlocking {
        val throwingRepo = object : TelegramCredentialsRepo {
            override fun load(): StoredCredentials = throw IllegalStateException("token $token chat $chat")
            override fun save(credentials: TelegramCredentials) = false
            override fun clear() = false
        }
        val target =
            TelegramTarget(throwingRepo, { http() }, { route({ throw IOException(leakUrl) }) }, log = { logs += it })
        assertClean("target send", target.send(report(), AutomaticSession))
        assertClean("target notice", target.sendNotice(ReportNotice(ReportNotice.Kind.TEST, "x"), AutomaticSession))
        assertFalse(target.isConfigured())

        val repo = object : TelegramCredentialsRepo {
            override fun load(): StoredCredentials = StoredCredentials.Present(creds)
            override fun save(credentials: TelegramCredentials) = false
            override fun clear() = false
        }
        thrown.clear()
        for ((what, r) in routes()) {
            val t = TelegramTarget(repo, { http() }, { r }, log = { logs += it })
            assertClean("target $what", t.send(report(), AutomaticSession))
        }
        assertEquals("every failure point threw (send)", failurePoints, thrown.toSet())
        thrown.clear()
        for ((what, r) in routes()) {
            val t = TelegramTarget(repo, { http() }, { r }, log = { logs += it })
            val notice = ReportNotice(ReportNotice.Kind.TEST, "x")
            assertClean("target notice $what", t.sendNotice(notice, AutomaticSession))
        }
        assertEquals("every failure point threw (notice)", failurePoints, thrown.toSet())
        val brokenRoute =
            TelegramTarget(repo, { http() }, { throw IllegalStateException(leakUrl) }, log = { logs += it })
        assertClean("route factory", brokenRoute.send(report(), AutomaticSession))
    }

    private fun report() = Report("s", "status\n", "archive", listOf("1 e"), 0, 1)

    private companion object {
        /** A fixed id, optionally with a class name or the network rule's id. */
        val REASON = Regex("^[a-z0-9_]+(:[A-Za-z0-9_]+)?$")
    }
}
