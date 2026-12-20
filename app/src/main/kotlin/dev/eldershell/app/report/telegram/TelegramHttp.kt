package dev.eldershell.app.report.telegram

import dev.eldershell.app.Config
import dev.eldershell.app.net.HttpSupport
import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.net.TransportPolicy
import dev.eldershell.app.report.SendResult
import dev.eldershell.app.report.reason
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * The Telegram target's only network code: `POST` with plain `HttpURLConnection` (HTTPS to `api.telegram.org` in
 * release builds, [policy]), no cookies, no caches, no redirects (a 3xx is a failure; its `Location` is never read),
 * a fixed User-Agent, timeouts, a deadline for the whole request, a bounded upload ([maxUploadBytes], checked before
 * any connection) and a bounded answer ([maxResponseBytes]). Blocking: background thread only.
 *
 * The deadline and the cancel ([cancelled]) also end a connection that is blocked in the connect, the upload or the
 * wait for the answer: a watchdog ([watchdog], every [watchEveryMillis]) disconnects it from another thread, as the
 * route does when its network goes away. [cancelled] is therefore called from that thread too. A request whose
 * watchdog cannot be started is not made ([NO_WATCHDOG]). The deadline is best effort, not a hard bound: before a
 * socket exists (the name lookup and the route selection inside the platform's connect) a disconnect cannot
 * interrupt anything, and no other timeout bounds the lookup; a caller must not rely on the worker coming back by the
 * deadline.
 *
 * Leak rules: the URL carries the bot token, and so may any exception of the connection. Results are fixed reason ids
 * only (`http_401`, `io:SocketTimeoutException`); no exception, message, URL or answer text is ever logged, stored or
 * returned; [log] gets fixed text and reason ids only. Never throws (a [CancellationException] passes through).
 *
 * Every connection is opened on the caller's [NetworkRoute] (the network rule "Only over Wi-Fi", as for the
 * updater), whose rule is asked before the connection and between the blocks of the upload and the answer. A request
 * it stops gets [HttpSupport.NETWORK_STOPPED] plus the route's reason id, a cancelled one [CANCELLED], one past its
 * deadline [TIMEOUT]. Their class says whether anything was sent: before the first byte of the body is written such a
 * stop is [SendResult.HeldBack] (provably nothing sent); from then on it is [SendResult.RetryLater], as the request
 * may have reached Telegram (delivery unknown).
 *
 * A complete answer of the Bot API (anything but a plain [SendResult.RetryLater]: a success, a rejection, a setup
 * problem, a 429 with its wait) is final: neither the watchdog nor the route replaces it. Their reasons apply only to
 * a request that was interrupted or whose answer was inconclusive. A 429 or 413 whose `Retry-After` header gives a
 * valid wait keeps that wait even if its body is then interrupted.
 */
class TelegramHttp(
    private val endpoint: TelegramEndpoint,
    private val policy: TransportPolicy = endpoint.policy,
    private val connectTimeoutMillis: Int = Config.TELEGRAM_CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = Config.TELEGRAM_READ_TIMEOUT_MILLIS,
    private val messageDeadlineMillis: Long = Config.TELEGRAM_MESSAGE_DEADLINE_MILLIS,
    private val documentDeadlineMillis: Long = Config.TELEGRAM_DOCUMENT_DEADLINE_MILLIS,
    private val maxUploadBytes: Int = Config.TELEGRAM_MAX_UPLOAD_BYTES,
    private val maxResponseBytes: Long = Config.TELEGRAM_MAX_RESPONSE_BYTES,
    private val randomHex: () -> String = ::secureHex,
    private val log: (String) -> Unit = {},
    private val watchEveryMillis: Long = WATCH_EVERY_MILLIS,
    private val watchdog: () -> ScheduledExecutorService = { sharedWatchdog },
) {
    /** A blank [text] is [SendResult.Rejected] without a connection (the Bot API refuses an empty message). */
    fun sendMessage(
        credentials: TelegramCredentials,
        text: String,
        route: NetworkRoute,
        cancelled: () -> Boolean = { false },
    ): SendResult = guarded {
        if (text.isBlank()) return@guarded rejected(EMPTY_TEXT)
        val body = RequestBody(listOf(MultipartBody.messageJson(credentials.chatId, text)))
        post(
            url = { endpoint.sendMessageUrl(credentials) },
            contentType = "application/json; charset=utf-8",
            body = body,
            deadlineMillis = messageDeadlineMillis,
            route = route,
            cancelled = cancelled,
        )
    }

    /** [fileBytes] must fit into the upload limit with the framing; else `too_large` without a connection. */
    fun sendDocument(
        credentials: TelegramCredentials,
        fileName: String,
        caption: String?,
        fileBytes: ByteArray,
        route: NetworkRoute,
        cancelled: () -> Boolean = { false },
    ): SendResult = guarded {
        if (fileBytes.size > maxUploadBytes) return@guarded rejected(TOO_LARGE)
        val fields = buildList {
            add("chat_id" to credentials.chatId)
            if (caption != null) add("caption" to caption)
        }
        var boundary = ""
        var body: RequestBody? = null
        repeat(BOUNDARY_TRIES) {
            if (body == null) {
                boundary = MultipartBody.boundary(randomHex())
                body = MultipartBody.multipart(
                    boundary,
                    fields,
                    "document",
                    fileName,
                    "text/plain; charset=utf-8",
                    fileBytes,
                )
            }
        }
        val built = body ?: return@guarded rejected(BAD_REQUEST_BODY)
        post(
            url = { endpoint.sendDocumentUrl(credentials) },
            contentType = "multipart/form-data; boundary=$boundary",
            body = built,
            deadlineMillis = documentDeadlineMillis,
            route = route,
            cancelled = cancelled,
        )
    }

    /** Everything but cancellation (building a body, a random source, the log) ends as a fixed reason id. */
    private inline fun guarded(block: () -> SendResult): SendResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        SendResult.RetryLater("io:${t.javaClass.simpleName}").also { logged(it) }
    }

    private fun post(
        url: () -> String,
        contentType: String,
        body: RequestBody,
        deadlineMillis: Long,
        route: NetworkRoute,
        cancelled: () -> Boolean,
    ): SendResult {
        if (body.size > maxUploadBytes) return rejected(TOO_LARGE)
        var conn: HttpURLConnection? = null
        var watch: Watch? = null
        var brokenOff = NONE
        // From the first byte of the body on, an interrupted request may have been delivered: never HeldBack then.
        var bodyStarted = false
        var conclusive = false
        // A wait the `Retry-After` header alone gives the status (a 429, a 413): kept if the body then fails.
        var waitByHeader: SendResult? = null
        val result = try {
            val target = url()
            if (!policy.allows(target)) return rejected(REFUSED_URL)
            val deadline = System.nanoTime() + deadlineMillis * 1_000_000
            route.problem()?.let { return held(HttpSupport.NETWORK_STOPPED + it) }
            if (cancelled()) return held(CANCELLED)
            val c = route.open(URL(target)) as HttpURLConnection
            conn = c
            val w = Watch(c, deadline, cancelled)
            watch = w
            if (!w.start()) return failed(NO_WATCHDOG)
            c.apply {
                instanceFollowRedirects = false
                useCaches = false
                doOutput = true
                connectTimeout = connectTimeoutMillis
                readTimeout = readTimeoutMillis
                requestMethod = "POST"
                setFixedLengthStreamingMode(body.size)
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", contentType)
            }
            // The open and the setup took time too: nothing is sent past the deadline, after a cancel or on a network
            // that changed meanwhile (the route asked afresh, not its throttled look).
            checkRun(deadline, route, cancelled, fresh = true)
            c.outputStream.use { out ->
                for (part in body.parts) {
                    var at = 0
                    while (at < part.size) {
                        // Before the first byte the route is asked afresh once more: obtaining the stream may have
                        // connected, and the network may have changed meanwhile.
                        checkRun(deadline, route, cancelled, fresh = !bodyStarted)
                        val n = minOf(CHUNK_BYTES, part.size - at)
                        bodyStarted = true
                        out.write(part, at, n)
                        at += n
                    }
                }
                out.flush()
            }
            checkRun(deadline, route, cancelled)
            val code = c.responseCode
            if (code in REDIRECTS) {
                heldNowOr(route, SendResult.RetryLater("http_$code"), sent = true)
            } else {
                val retryAfter = c.getHeaderField("Retry-After")
                waitByHeader = TelegramResponseParser.parse(code, null, retryAfter)
                    .takeIf { it is SendResult.RetryLater && it.retryAfterSeconds != null }
                val parsed = answer(c, code, retryAfter, deadline, route, cancelled)
                conclusive = isConclusive(parsed)
                // An answer cut short by a network change may look like any other failure: the route's reason first.
                if (conclusive) parsed else heldNowOr(route, parsed, sent = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // The class name only: the message of a connection's exception may name the URL, and with it the token.
            waitByHeader?.also { conclusive = true } ?: when {
                t is Cancelled -> stopped(CANCELLED, bodyStarted)
                t is TimeoutException -> heldNowOr(route, SendResult.RetryLater(TIMEOUT), bodyStarted)
                // A stop by the route's rule (NetworkStopped among them) is the route's reason, which it still gives.
                else -> heldNowOr(route, SendResult.RetryLater("io:${t.javaClass.simpleName}"), bodyStarted)
            }
        } finally {
            brokenOff = watch?.stop() ?: NONE
            try {
                conn?.disconnect()
            } catch (t: Throwable) {
                // Already broken off.
            }
        }
        // A connection the watchdog broke off ends with whatever the platform makes of it (an exception, an answer
        // cut short that reads as a bad one): the watchdog's reason counts, unless the answer was complete.
        val ended = when {
            conclusive || brokenOff == NONE -> result
            brokenOff == CANCEL -> stopped(CANCELLED, bodyStarted)
            else -> heldNowOr(route, SendResult.RetryLater(TIMEOUT), bodyStarted)
        }
        if (ended !is SendResult.Ok) logged(ended)
        return ended
    }

    /**
     * The answer, bounded; an unreadable or oversized one is read as no answer. Read to its end before the route is
     * looked at again: a body cut short does not parse as a complete one, so only an inconclusive answer gets the
     * route's reason (in [post]). [retryAfter] was read before the body ([post] keeps its wait if the body fails); a
     * complete body's own wait still wins.
     */
    private fun answer(
        conn: HttpURLConnection,
        code: Int,
        retryAfter: String?,
        deadline: Long,
        route: NetworkRoute,
        cancelled: () -> Boolean,
    ): SendResult {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val bytes = stream?.let {
            HttpSupport.readBounded(
                it,
                maxResponseBytes,
                deadline,
                beforeRead = {
                    stopIfHeld(route)
                    if (cancelled()) throw Cancelled()
                },
                atEnd = {},
            )
        }
        return TelegramResponseParser.parse(code, bytes?.toString(Charsets.UTF_8), retryAfter)
    }

    /** A complete answer of the Bot API: everything but a plain [SendResult.RetryLater] (one with a wait counts). */
    private fun isConclusive(result: SendResult): Boolean =
        result !is SendResult.RetryLater || result.retryAfterSeconds != null

    /** [fresh]: the route is asked afresh ([NetworkRoute.problemNow]), not through its throttled look. */
    private fun checkRun(deadline: Long, route: NetworkRoute, cancelled: () -> Boolean, fresh: Boolean = false) {
        if (System.nanoTime() - deadline > 0) throw TimeoutException("request")
        if (fresh) {
            if (route.problemNow() != null) throw NetworkStopped()
        } else {
            stopIfHeld(route)
        }
        if (cancelled()) throw Cancelled()
    }

    /**
     * Breaks off [conn] from the watchdog's thread once [cancelled] says so or [deadline] (`System.nanoTime`) has
     * passed: a blocked connect, write or read then ends with an exception, and [stop] says why. Its state changes
     * atomically: once [stop] has run, a look that is still running publishes no reason (at most it disconnects the
     * ended connection once more, which changes nothing). Never throws.
     */
    private inner class Watch(
        private val conn: HttpURLConnection,
        private val deadline: Long,
        private val cancelled: () -> Boolean,
    ) {
        private val state = AtomicInteger(NONE)

        @Volatile private var future: ScheduledFuture<*>? = null

        /** False if the watchdog could not be started: then the request must not be made. */
        fun start(): Boolean = try {
            future =
                watchdog().scheduleWithFixedDelay({ look() }, watchEveryMillis, watchEveryMillis, TimeUnit.MILLISECONDS)
            true
        } catch (t: Throwable) {
            safeLog("telegram: no watchdog (${t.javaClass.simpleName})")
            false
        }

        private fun look() {
            try {
                if (state.get() == NONE) {
                    val reason = when {
                        cancelled() -> CANCEL
                        System.nanoTime() - deadline > 0 -> DEADLINE
                        else -> return
                    }
                    // Fails if the request has ended meanwhile ([stop]).
                    if (!state.compareAndSet(NONE, reason)) return
                }
                // Again on every look until the request has ended ([stop]): a disconnect that came before the socket
                // existed, or that failed, does not stay the last one.
                if (state.get() != FINISHED) conn.disconnect()
            } catch (t: Throwable) {
                // Nothing may end the watchdog's thread; the next look tries again.
            }
        }

        /** Ends the watch for good; the reason it broke the connection off for ([NONE] if it did not). */
        fun stop(): Int {
            try {
                future?.cancel(false)
            } catch (t: Throwable) {
                // It ends with the request's connection anyway.
            }
            return state.getAndSet(FINISHED)
        }
    }

    private class NetworkStopped : IOException("network")

    private class Cancelled : IOException("cancelled")

    private fun stopIfHeld(route: NetworkRoute) {
        if (route.problem() != null) throw NetworkStopped()
    }

    /**
     * [result], unless the route's network is held back now (looked at afresh): then stopped for that reason, as
     * [stopped] says.
     */
    private fun heldNowOr(route: NetworkRoute, result: SendResult, sent: Boolean): SendResult = try {
        route.problemNow()?.let { stopped(HttpSupport.NETWORK_STOPPED + it, sent) } ?: result
    } catch (t: Throwable) {
        result
    }

    /** A request stopped for [reason]: held back if provably nothing was sent, else to be tried again (unknown). */
    private fun stopped(reason: String, sent: Boolean): SendResult =
        if (sent) SendResult.RetryLater(reason) else SendResult.HeldBack(reason)

    private fun held(reason: String): SendResult = SendResult.HeldBack(reason).also { logged(it) }

    private fun failed(reason: String): SendResult = SendResult.RetryLater(reason).also { logged(it) }

    private fun rejected(reason: String): SendResult = SendResult.Rejected(reason).also { logged(it) }

    private fun logged(result: SendResult) = safeLog("telegram: send failed (${result.reason})")

    private fun safeLog(line: String) {
        try {
            log(line)
        } catch (t: Throwable) {
            // A log that fails changes nothing about the send.
        }
    }

    companion object {
        const val USER_AGENT = "ElderShell-Report"
        const val TOO_LARGE = "too_large"
        const val EMPTY_TEXT = "empty_text"
        const val BAD_REQUEST_BODY = "bad_request_body"
        const val REFUSED_URL = "refused_url"
        const val CANCELLED = "cancelled"
        const val TIMEOUT = "io:TimeoutException"
        const val NO_WATCHDOG = "no_watchdog"
        private const val CHUNK_BYTES = 16 * 1024
        private const val BOUNDARY_TRIES = 4
        private const val WATCH_EVERY_MILLIS = 250L
        private const val NONE = 0
        private const val CANCEL = 1
        private const val DEADLINE = 2
        private const val FINISHED = 3
        private val REDIRECTS = 300..399

        private val random by lazy { SecureRandom() }

        /** One daemon thread for all requests' watchdogs; it ends when idle. */
        private val sharedWatchdog: ScheduledExecutorService by lazy {
            ScheduledThreadPoolExecutor(1) { r -> Thread(r, "telegram-watchdog").apply { isDaemon = true } }.apply {
                setKeepAliveTime(WATCHDOG_IDLE_SECONDS, TimeUnit.SECONDS)
                allowCoreThreadTimeOut(true)
                removeOnCancelPolicy = true
            }
        }
        private const val WATCHDOG_IDLE_SECONDS = 30L

        fun secureHex(): String = ByteArray(12).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}
