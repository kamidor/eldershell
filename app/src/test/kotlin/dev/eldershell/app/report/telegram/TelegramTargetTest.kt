package dev.eldershell.app.report.telegram

import com.sun.net.httpserver.HttpServer
import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.report.AutomaticSession
import dev.eldershell.app.report.NetworkSendSession
import dev.eldershell.app.report.Report
import dev.eldershell.app.report.ReportNotice
import dev.eldershell.app.report.SendAttempt
import dev.eldershell.app.report.SendResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URL
import java.net.URLConnection
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.Executors

class TelegramTargetTest {
    private val token = "123456789:AAEexampleSECRETtokenValue_0123"
    private val creds = TelegramCredentials.of(token, "42")!!
    private lateinit var server: HttpServer
    private val requests: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requests += ex.requestURI.path to ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val body = """{"ok":true}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
            ex.close()
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private inner class Repo(var stored: StoredCredentials) : TelegramCredentialsRepo {
        var identity: Long? = 3
        override fun load() = stored.also { loads++ }
        override fun save(credentials: TelegramCredentials) = true
        override fun clear() = true
        override fun identity() = identity
    }

    private val meteredAsked = mutableListOf<Boolean>()
    private var closed = 0

    private var loads = 0

    private fun target(
        stored: StoredCredentials = StoredCredentials.Present(creds),
        io: CoroutineDispatcher = Dispatchers.IO,
    ) = TelegramTarget(
        Repo(stored).also { repo = it },
        { TelegramHttp(TelegramEndpoint("http://127.0.0.1:${server.address.port}")) },
        { metered ->
            meteredAsked += metered
            object : NetworkRoute {
                override fun open(url: URL): URLConnection = url.openConnection()
                override fun problem(): String? = null
                override fun close() {
                    closed++
                }
            }
        },
        zone = { ZoneOffset.UTC },
        io = io,
    )

    private var repo: Repo? = null

    private val notice = ReportNotice(ReportNotice.Kind.TEST, "x")

    private val report =
        Report("s", "ElderShell report\nstatus: ok\n", "archive", listOf("1 boot"), 1_766_192_400_000, 1)

    @Test
    fun describesItself() {
        val t = target()
        assertEquals("telegram", t.id)
        assertTrue(t.needsNetwork)
        assertFalse(t.manualOnly)
        assertTrue(t.supportsNotices)
        assertTrue(t.storesLocally.single().contains("never exported"))
    }

    @Test
    fun aSendTellsTheIdentityItUsed() = runBlocking {
        val t = target(StoredCredentials.Absent)
        assertEquals(3L, t.setupIdentity())
        assertEquals(
            SendAttempt(SendResult.SetupNeeded("not_configured"), 3),
            t.sendTracked(report, AutomaticSession),
        )
        repo!!.identity = 4
        repo!!.stored = StoredCredentials.Present(creds)
        assertEquals(
            SendAttempt(SendResult.Ok, 4),
            t.sendNoticeTracked(notice, AutomaticSession),
        )
        // A blank notice is rejected before anything is read.
        assertEquals(
            SendAttempt(SendResult.Rejected("empty_text"), null),
            t.sendNoticeTracked(ReportNotice(ReportNotice.Kind.TEST, " "), AutomaticSession),
        )
        repo!!.identity = null
        assertNull(t.setupIdentity())
    }

    @Test
    fun notSetUpIsPermanentAndSendsNothing() = runBlocking {
        assertEquals(
            SendResult.SetupNeeded("not_configured"),
            target(StoredCredentials.Absent).send(report, AutomaticSession),
        )
        assertEquals(
            SendResult.SetupNeeded("credentials_malformed"),
            target(StoredCredentials.Malformed).sendNotice(notice, AutomaticSession),
        )
        assertFalse(target(StoredCredentials.Absent).isConfigured())
        assertTrue(target().isConfigured())
        assertTrue(requests.isEmpty())
        assertTrue(meteredAsked.isEmpty())
    }

    @Test
    fun sendsTheReportAsAFileAndNoticesAsMessages() = runBlocking {
        assertEquals(SendResult.Ok, target().send(report, AutomaticSession))
        val (path, body) = requests.single()
        assertEquals("/bot$token/sendDocument", path)
        assertTrue(body, body.contains("filename=\"eldershell-report-20251220-0100.txt\""))
        assertTrue(
            body.contains(
                "name=\"caption\"\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nElderShell report\nstatus: ok\r\n",
            ),
        )
        assertTrue(body.contains(report.text()))
        assertEquals(
            SendResult.Ok,
            target().sendNotice(
                ReportNotice(ReportNotice.Kind.TEST, "hi"),
                NetworkSendSession.manual(meteredAllowed = true),
            ),
        )
        assertEquals("/bot$token/sendMessage", requests[1].first)
        assertEquals(listOf(false, true), meteredAsked)
        assertEquals(2, closed)
    }

    @Test
    fun aCancelledSessionStopsBeforeTheUpload() = runBlocking {
        val session = NetworkSendSession.automatic(isCancelled = { true })
        assertEquals(SendResult.HeldBack("cancelled"), target().send(report, session))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun aCancelledCoroutineThrowsCancellation() = runBlocking {
        val job = async {
            currentCoroutineContext().cancel()
            target().send(report, AutomaticSession)
        }
        try {
            job.await()
            fail("not cancelled")
        } catch (e: CancellationException) {
            // Expected: a cancelled caller's exception passes through.
        }
        assertTrue(requests.isEmpty())
    }

    /** Before the first unlock the credentials are only locked: wait, never "set up again". */
    @Test
    fun lockedCredentialsWaitAndAReadErrorIsNotPermanent() = runBlocking {
        assertEquals(
            SendResult.HeldBack("credentials_locked"),
            target(StoredCredentials.Locked).send(report, AutomaticSession),
        )
        assertEquals(
            SendResult.HeldBack("credentials_locked"),
            target(StoredCredentials.Locked).sendNotice(notice, AutomaticSession),
        )
        assertEquals(
            SendResult.RetryLater("credentials_unreadable"),
            target(StoredCredentials.Unreadable).send(report, AutomaticSession),
        )
        assertTrue(requests.isEmpty())
        assertTrue(meteredAsked.isEmpty())
    }

    @Test
    fun aBlankNoticeIsRejectedWithoutSending() = runBlocking {
        for (text in listOf("", "   ", "\n\t")) {
            val t = target()
            val blank = ReportNotice(ReportNotice.Kind.TEST, text)
            assertEquals(SendResult.Rejected("empty_text"), t.sendNotice(blank, AutomaticSession))
        }
        assertEquals(0, loads)
        assertTrue(requests.isEmpty())
    }

    /** Mobile data only in a manual session: an automatic one never asks for it. */
    @Test
    fun onlyAManualSessionMayUseMobileData() = runBlocking {
        target().sendNotice(notice, NetworkSendSession.automatic())
        target().sendNotice(notice, NetworkSendSession.manual())
        target().sendNotice(notice, NetworkSendSession.manual(meteredAllowed = true))
        target().sendNotice(notice, AutomaticSession)
        assertEquals(listOf(false, false, true, false), meteredAsked)
        assertFalse(NetworkSendSession.automatic().meteredAllowed)
        assertFalse(NetworkSendSession.automatic().manual)
        // No public way to build an automatic session that allows mobile data.
        assertTrue(NetworkSendSession::class.java.constructors.none { !it.isSynthetic })
        // And if one were built anyway, the target still keeps to the rule.
        val forged = NetworkSendSession::class.java.declaredConstructors.single { !it.isSynthetic }.run {
            isAccessible = true
            newInstance(false, true, { false }) as NetworkSendSession
        }
        target().sendNotice(notice, forged)
        assertEquals(false, meteredAsked.last())
    }

    /**
     * The blocking work runs on the injected dispatcher, never on the caller's thread (a UI coroutine): the credential
     * load, the HTTP client, the connection's open and the route's close, with credentials present.
     */
    @Test
    fun theWorkRunsOnTheIoDispatcher() {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "telegram-io-test") }
        try {
            val io = executor.asCoroutineDispatcher()
            val threads = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
            fun record(what: String) {
                threads += what to Thread.currentThread().name
            }
            val t = TelegramTarget(
                object : TelegramCredentialsRepo {
                    override fun load(): StoredCredentials = StoredCredentials.Present(creds).also { record("load") }
                    override fun save(credentials: TelegramCredentials) = true
                    override fun clear() = true
                },
                {
                    record("http")
                    TelegramHttp(TelegramEndpoint("http://127.0.0.1:${server.address.port}"))
                },
                {
                    object : NetworkRoute {
                        override fun open(url: URL): URLConnection = url.openConnection().also { record("open") }
                        override fun problem(): String? = null
                        override fun close() = record("close")
                    }
                },
                io = io,
            )
            runBlocking {
                assertTrue(t.isConfigured())
                assertEquals(SendResult.Ok, t.send(report, AutomaticSession))
                assertEquals(SendResult.Ok, t.sendNotice(notice, AutomaticSession))
            }
            assertEquals(2, requests.size)
            assertEquals(
                threads.toString(),
                mapOf("load" to 3, "http" to 2, "open" to 2, "close" to 2),
                threads.groupingBy { it.first }.eachCount(),
            )
            assertTrue(threads.toString(), threads.all { it.second.startsWith("telegram-io-test") })
        } finally {
            executor.shutdownNow()
        }
    }
}
