package dev.eldershell.app.report.telegram

import dev.eldershell.app.Config
import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.report.NetworkSendSession
import dev.eldershell.app.report.Report
import dev.eldershell.app.report.ReportNotice
import dev.eldershell.app.report.ReportTarget
import dev.eldershell.app.report.SendAttempt
import dev.eldershell.app.report.SendResult
import dev.eldershell.app.report.SendSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException

/**
 * Sends reports and short notices to the caretaker's own Telegram bot chat. Plain Kotlin; the Android parts come in
 * as [credentials] and [route] (see [TelegramWiring]). [route] gives the network route of one send: the rule "Only
 * over Wi-Fi" of the updater, or any network if a manual session allows mobile data this once
 * ([NetworkSendSession.meteredAllowed]). Main-safe: every function switches to [io] for the blocking work, and a
 * cancelled coroutine or session breaks off a request in progress. Never throws (a [CancellationException] passes
 * through); every failure is a fixed reason id.
 *
 * Credentials map to: not stored and malformed: [SendResult.SetupNeeded]; locked before the first unlock:
 * [SendResult.HeldBack]; a read that failed: [SendResult.RetryLater] (it may pass; only values read and found wrong
 * stop the target).
 */
class TelegramTarget(
    private val credentials: TelegramCredentialsRepo,
    private val http: () -> TelegramHttp,
    private val route: (meteredAllowed: Boolean) -> NetworkRoute,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val log: (String) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ReportTarget {
    override val id = ID
    override val needsNetwork = true
    override val manualOnly = false
    override val supportsNotices = true
    override val storesLocally =
        listOf("Telegram bot token and chat id (credential-protected app storage, never exported)")

    override suspend fun isConfigured(): Boolean =
        withContext(io) { guarded(false) { credentials.load() is StoredCredentials.Present } }

    override suspend fun send(report: Report, session: SendSession): SendResult = sendTracked(report, session).result

    override suspend fun sendNotice(notice: ReportNotice, session: SendSession): SendResult =
        sendNoticeTracked(notice, session).result

    override suspend fun setupIdentity(): Long? = withContext(io) { guarded(null) { credentials.identity() } }

    override suspend fun sendTracked(report: Report, session: SendSession): SendAttempt =
        sendWith(session) { creds, r, cancelled ->
            val file =
                MultipartBody.reportFile(report, Config.TELEGRAM_MAX_UPLOAD_BYTES - MultipartBody.FRAMING_RESERVE_BYTES)
                    ?: return@sendWith SendResult.Rejected(TelegramHttp.TOO_LARGE)
            val caption = MultipartBody.truncate(report.status.trimEnd(), Config.TELEGRAM_MAX_CAPTION_CHARS)
            http().sendDocument(creds, fileName(report.createdWallMillis), caption, file, r, cancelled)
        }

    /** A blank text is [SendResult.Rejected] before anything else is looked at (no identity read). */
    override suspend fun sendNoticeTracked(notice: ReportNotice, session: SendSession): SendAttempt {
        if (notice.text.isBlank()) return SendAttempt(SendResult.Rejected(TelegramHttp.EMPTY_TEXT), null)
        return sendWith(session) { creds, r, cancelled ->
            http().sendMessage(
                creds,
                MultipartBody.truncate(notice.text, Config.TELEGRAM_MAX_MESSAGE_CHARS),
                r,
                cancelled,
            )
        }
    }

    /** The result with the credentials identity read together with the credentials (null if that read failed). */
    private suspend fun sendWith(
        session: SendSession,
        block: (TelegramCredentials, NetworkRoute, () -> Boolean) -> SendResult,
    ): SendAttempt = withContext(io) {
        val context = currentCoroutineContext()
        val network = session as? NetworkSendSession
        // Polled from the request's watchdog thread too: both parts are thread-safe.
        val cancelled = { !context.isActive || network?.isCancelled?.invoke() == true }
        // Mobile data only in a manual session that allowed it (the session type also builds no other).
        val metered = network != null && network.manual && network.meteredAllowed
        var identity: Long? = null
        val result = guarded(SendResult.RetryLater(FAILED)) {
            val read = credentials.loadWithIdentity()
            identity = read.identity
            when (val stored = read.stored) {
                StoredCredentials.Absent -> SendResult.SetupNeeded(NOT_CONFIGURED)
                StoredCredentials.Malformed -> SendResult.SetupNeeded(CREDENTIALS_MALFORMED)
                StoredCredentials.Locked -> SendResult.HeldBack(CREDENTIALS_LOCKED)
                StoredCredentials.Unreadable -> SendResult.RetryLater(CREDENTIALS_UNREADABLE)
                is StoredCredentials.Present -> route(metered).use { block(stored.credentials, it, cancelled) }
            }
        }
        if (!context.isActive) throw CancellationException("cancelled")
        SendAttempt(result, identity)
    }

    /** Everything but cancellation is caught here; only the class name is logged, never the exception itself. */
    private inline fun <T> guarded(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        try {
            log("telegram: failed (${t.javaClass.simpleName})")
        } catch (ignored: Throwable) {
            // A failing log changes nothing.
        }
        fallback
    }

    private fun fileName(wallMillis: Long): String = try {
        "eldershell-report-" + FILE_TIME.format(Instant.ofEpochMilli(wallMillis).atZone(zone())) + ".txt"
    } catch (t: Throwable) {
        "eldershell-report.txt"
    }

    companion object {
        const val ID = "telegram"
        const val NOT_CONFIGURED = "not_configured"
        const val CREDENTIALS_UNREADABLE = "credentials_unreadable"
        const val CREDENTIALS_MALFORMED = "credentials_malformed"
        const val CREDENTIALS_LOCKED = "credentials_locked"
        const val FAILED = "failed"
        private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")
    }
}
