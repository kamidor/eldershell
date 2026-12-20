package dev.eldershell.app.report

/**
 * What sending a report to a target came to. Reasons are fixed technical tokens (`start_failed`, `http_429`), never
 * exception messages: the trigger writes them into the event log. The kind of result, not its reason, tells a trigger
 * what to do: wait for a condition ([HeldBack]), try again with a back-off ([RetryLater]), drop this one request
 * ([Rejected]) or stop the target until someone sets it up ([SetupNeeded]).
 */
sealed interface SendResult {
    data object Ok : SendResult

    /**
     * Provably not sent (not one byte of the request's body left the phone), and nothing failed: the send waits for a
     * condition (no allowed network, the send was cancelled before it began, the stored setup is locked until the
     * first unlock, a person is needed at the phone). Try again when the condition may have changed; not a failure for
     * a back-off or a failure count.
     */
    data class HeldBack(val reason: String) : SendResult

    /**
     * Failed this time (a transport error, the server busy, could not start); the same report may be tried again
     * later, after [retryAfterSeconds] if the target was told a wait. Delivery may be unknown: a request interrupted
     * after its body began to go out (network lost, cancelled, deadline) may still have reached the recipient, so a
     * retry can deliver it twice. That includes a stop that lands after the last byte of a complete answer has been
     * read but before its end was seen: the answer is discarded, so a delivered request may be sent again.
     */
    data class RetryLater(val reason: String, val retryAfterSeconds: Long? = null) : SendResult

    /**
     * This one request was refused (too large, empty, the server rejected its content): the same request would fail
     * the same way, but the target still works for others.
     */
    data class Rejected(val reason: String) : SendResult

    /** Cannot work until someone sets the target up again in the admin area; trying again does not help. */
    data class SetupNeeded(val reason: String) : SendResult
}

/** The reason id of [this] (`ok` for [SendResult.Ok]): for logs and the event log. */
val SendResult.reason: String
    get() = when (this) {
        SendResult.Ok -> "ok"
        is SendResult.HeldBack -> reason
        is SendResult.RetryLater -> reason
        is SendResult.Rejected -> reason
        is SendResult.SetupNeeded -> reason
    }

/** What a trigger hands to a target for one send. */
interface SendSession {
    /** A person started this send at the phone (a button): only then may a target show something. */
    val manual: Boolean
}

/** A send without a person at the phone (daily, after important events). */
object AutomaticSession : SendSession {
    override val manual = false
}

/**
 * A session for a target that sends over the network. Built only through [automatic] and [manual], so mobile data
 * despite "Only over Wi-Fi" ([meteredAllowed]) exists only in a manual session: a send the caretaker started and
 * confirmed at the phone. The network rule of the update check applies otherwise.
 *
 * [isCancelled]: the send is given up (a job stop, the admin left the screen). A target polls it between the blocks
 * of a request and from a watchdog thread that breaks off a blocked connection, so it must be cheap, thread-safe and
 * must not throw; a cancelled send ends early: [SendResult.HeldBack] if nothing was sent yet, else
 * [SendResult.RetryLater] (delivery unknown).
 */
class NetworkSendSession private constructor(
    override val manual: Boolean,
    val meteredAllowed: Boolean,
    val isCancelled: () -> Boolean,
) : SendSession {
    companion object {
        /** A send without a person at the phone: never over mobile data while "Only over Wi-Fi" is on. */
        fun automatic(isCancelled: () -> Boolean = { false }) = NetworkSendSession(false, false, isCancelled)

        /** A send a person started at the phone; [meteredAllowed]: they confirmed mobile data for this one send. */
        fun manual(meteredAllowed: Boolean = false, isCancelled: () -> Boolean = { false }) =
            NetworkSendSession(true, meteredAllowed, isCancelled)
    }
}

/** A short text message for a target that can send one (a test message, later the daily "alive" note). */
data class ReportNotice(val kind: Kind, val text: String) {
    enum class Kind { ALIVE, IMPORTANT_EVENTS, TEST }
}

/**
 * One way a report leaves the phone (share sheet, later e.g. a messenger bot). Triggers (button, daily, after
 * important events) know only this interface and the list in `ReportTargets`; error handling, retries and the event
 * log entry belong to the trigger, once for all targets. Free of Android classes so triggers can be tested on the JVM.
 *
 * Threading: [isConfigured] and [send] are called off the main thread (a worker dispatcher such as
 * `Dispatchers.IO`). They may block or suspend and must honour cancellation (a cancelled job's
 * `CancellationException` passes through); a target that needs the main thread switches to it itself. Apart from
 * cancellation they never throw.
 */
interface ReportTarget {
    /** Stable technical id, for logs and settings; never rename. */
    val id: String

    /**
     * Sends over the network itself. A target that does needs its own decision (docs/updates.md, "Only over Wi-Fi").
     */
    val needsNetwork: Boolean

    /**
     * Needs a person at the phone (for example a chooser): it sends only in a [SendSession.manual] session, never
     * from an automatic trigger.
     */
    val manualOnly: Boolean

    /**
     * What it keeps on this phone, as short technical descriptions; empty: nothing. Secrets and grants bound to this
     * phone are never exported with the settings.
     */
    val storesLocally: List<String>

    /** Set up and ready to send. */
    suspend fun isConfigured(): Boolean

    suspend fun send(report: Report, session: SendSession): SendResult

    /** Can send a [ReportNotice] ([sendNotice]); the share sheet cannot. */
    val supportsNotices: Boolean get() = false

    /** Sends a short message; same threading and error rules as [send]. */
    suspend fun sendNotice(notice: ReportNotice, session: SendSession): SendResult = SendResult.Rejected("unsupported")

    /**
     * The identity of the target's setup now: a number that changes whenever someone sets the target up again (see
     * `TelegramCredentialsRepo.identity`). Null: the target keeps none, or it is unknown now. Same threading rules as
     * [send].
     */
    suspend fun setupIdentity(): Long? = null

    /** [send], with the setup identity the send used (read together with the setup it sent with). */
    suspend fun sendTracked(report: Report, session: SendSession): SendAttempt =
        SendAttempt(send(report, session), null)

    /** [sendNotice], with the setup identity the send used. */
    suspend fun sendNoticeTracked(notice: ReportNotice, session: SendSession): SendAttempt =
        SendAttempt(sendNotice(notice, session), null)
}

/**
 * What one send came to, and the setup identity ([ReportTarget.setupIdentity]) it used; null if the target keeps
 * none or it was unknown. A result from another identity than the current one says nothing about the setup now.
 */
data class SendAttempt(val result: SendResult, val identity: Long?)
