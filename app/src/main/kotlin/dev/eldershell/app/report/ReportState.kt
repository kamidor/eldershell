package dev.eldershell.app.report

import dev.eldershell.app.Config
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.diag.LoggedEvent
import dev.eldershell.app.policy.KeyValueStore

/**
 * How far the event log has been reported: the entry with running number [seq] as it was with [repeats] repeats and
 * first seen at [firstWallMillis]. [NONE]: nothing yet.
 *
 * The rule, as numbers can start again below an older maximum (the log's storage lost and the archive not readable to
 * raise the counter, see `EventLog.snapshot`): the mark is void, and every entry of the log counts as new, when
 * - the log's highest number used is below [seq], or
 * - the log holds an entry numbered [seq] that is not the marked one (another first time), or
 * - the log holds no entry numbered [seq] but one below it: ordinary rotation drops the oldest entries first, so only
 *   higher numbers can remain once the marked entry is gone; a lower one means the numbering started again and was
 *   raised above the mark (the archive's floor, `EventLog.snapshot`).
 * A void mark sends at most the log's entries once more (a duplicate, never a loss); a mark above everything present
 * can therefore never hide new entries for ever. Otherwise an entry is new if its number is above [seq], or it is the
 * marked entry with more [repeats] (the log folds a repeat into its newest entry, keeping the number).
 */
data class Watermark(val seq: Long, val repeats: Int, val firstWallMillis: Long) {
    fun isNewer(event: LoggedEvent): Boolean = event.seq > seq || (event.seq == seq && event.repeats > repeats)

    /** Void for the log ([events] with the highest number used [lastSeq]): see the class comment. */
    fun isVoid(events: List<LoggedEvent>, lastSeq: Long): Boolean = this != NONE && (
        lastSeq < seq ||
            events.any { it.seq == seq && it.firstWallMillis != firstWallMillis } ||
            (events.none { it.seq == seq } && events.any { it.seq < seq })
        )

    /** The entries of the log not covered by this mark, oldest first. */
    fun newIn(events: List<LoggedEvent>, lastSeq: Long): List<LoggedEvent> {
        val numbered = events.filter { EventRing.isSeq(it.seq) }
        return if (isVoid(numbered, lastSeq)) numbered else numbered.filter(::isNewer)
    }

    companion object {
        val NONE = Watermark(0, 0, 0)

        /** The mark that covers [event]. */
        fun of(event: LoggedEvent) = Watermark(event.seq, event.repeats, event.firstWallMillis)

        /** The mark covering the newest of [events]; [NONE] if there are none. */
        fun newest(events: List<LoggedEvent>): Watermark =
            events.filter { EventRing.isSeq(it.seq) }.maxWithOrNull(compareBy({ it.seq }, { it.repeats }))
                ?.let(::of) ?: NONE
    }
}

/**
 * What automatic reporting keeps between runs (file `report_state`, device-protected, never exported). No secrets:
 * times, running numbers, counters, fixed reason ids and the credentials identity (a random number, not a secret).
 * Times are wall clock milliseconds, 0 for never.
 *
 * @property switchOn the switch as the runner saw it last; false (also in an empty store): the next observation that
 *   finds it on is a first switch-on (see `ReportRunner`).
 * @property baselineOwed switched on, but the event log has not been readable since: the first readable log sets the
 *   alert baseline.
 * @property escapeUnresolved switched on, but whether a crash-loop escape was active then is not known yet: asked again.
 * @property setupNeeded the reason of a [SendResult.SetupNeeded] that stopped automatic sends; empty: not stopped.
 * @property stopIdentity the credentials identity that result came with; 0: unknown (then the stop does not hold).
 * @property rejectedInRow [SendResult.Rejected] results in a row across runs: an attempted send with another result
 *   class resets it, a [SendResult.HeldBack] does not.
 * @property failLevel [SendResult.RetryLater] results in a row; [nextRetryAt] the back-off's end, always the full
 *   computed deadline; [failIdentity] the credentials identity the failed send used (0: unknown, then the deadline
 *   does not hold).
 * @property alertTimes when the alerts of the last 24 h were sent, oldest first.
 * @property bypassBoot the boot in which an urgent kind last passed the cool-down; -1: none.
 * @property lastAliveAt when the last alive notice was accepted or refused (key `last_daily_at`, the name it has had
 *   since the first version, so a stored state stays readable).
 * @property documentOwed the report document is owed (after an alert, or an alive notice accepted without a readable
 *   status or log) and has not gone out yet. A changed deviation set owes nothing: it is looked at in each run.
 * @property reportedDeviations the fingerprint of the deviations of the status the last report document Telegram
 *   accepted was built from (`ReportRunner.deviationPrint`); empty: none, or no document yet (the same rule for both).
 * @property reportedIdentity the credentials identity that document was sent with; 0: unknown (never voids the
 *   fingerprint).
 * @property deviationAttemptAt when the last document sent only for changed deviations was accepted or refused.
 * @property owedAlert important events seen but not alerted yet, counted by kind ([owedAlertAt] the newest one's time,
 *   [owedMark] how far the log has been counted): kept apart from the 50-entry log, so an alert that has to wait still
 *   names them after they rotated out of it. Cleared by the alert that names them (accepted or rejected).
 */
data class ReportState(
    val switchOn: Boolean = false,
    val lastAliveAt: Long = 0,
    val lastReportAt: Long = 0,
    val reportMark: Watermark = Watermark.NONE,
    val alertMark: Watermark = Watermark.NONE,
    val lastAlertAt: Long = 0,
    val alertTimes: List<Long> = emptyList(),
    val bypassBoot: Long = -1,
    val failLevel: Int = 0,
    val nextRetryAt: Long = 0,
    val failIdentity: Long = 0,
    val lastOkAt: Long = 0,
    val lastError: String = "",
    val lastErrorAt: Long = 0,
    val heldBack: String = "",
    val heldBackAt: Long = 0,
    val rejectedInRow: Int = 0,
    val lastRejected: String = "",
    val setupNeeded: String = "",
    val stopIdentity: Long = 0,
    val setupNeededAt: Long = 0,
    val documentOwed: Boolean = false,
    val owedAlert: Map<EventKind, Int> = emptyMap(),
    val owedAlertAt: Long = 0,
    val owedMark: Watermark = Watermark.NONE,
    val baselineOwed: Boolean = false,
    val escapeUnresolved: Boolean = false,
    val reportedDeviations: String = "",
    val reportedIdentity: Long = 0,
    val deviationAttemptAt: Long = 0,
) {
    val stopped: Boolean get() = setupNeeded.isNotEmpty()

    /** Enough rejections in a row that the admin area should say so (a wrong chat id shows only as `http_400`). */
    val rejectionsInRowWarning: Boolean get() = rejectedInRow >= Config.REPORT_REJECTED_WARN_COUNT
}

/** Where [ReportState] is kept. Never throws. */
interface ReportStateStore {
    /**
     * The stored state; an empty store loads as [ReportState] with its defaults. Null: the store could not be read
     * (not the same as empty: nothing may be sent or written on such a read).
     */
    fun load(): ReportState?

    /** False: not stored. */
    fun save(state: ReportState): Boolean
}

/**
 * [ReportState] on a [KeyValueStore] (in the app: device-protected, through `SafeStore` and `RestoringStore` with
 * [STRING_KEYS] and [LONG_KEYS]). One write per [save]. Read with the throwing reads: a store that cannot be read
 * loads as null, never as defaults; a single value of another type (read, but corrupt) counts as its default and is
 * overwritten by the next save. A file Android failed to open or parse at its first load in this process loads as
 * empty (SharedPreferences keeps that empty load), which cannot be told apart from a new store here.
 */
class KeyValueReportStateStore(private val store: KeyValueStore) : ReportStateStore {
    override fun load(): ReportState? = try {
        ReportState(
            switchOn = long(SWITCH_ON) != 0L,
            lastAliveAt = long(LAST_DAILY_AT),
            lastReportAt = long(LAST_REPORT_AT),
            reportMark = Watermark(long(REPORT_SEQ), long(REPORT_REPEATS).toInt(), long(REPORT_FIRST_WALL)),
            alertMark = Watermark(long(ALERT_SEQ), long(ALERT_REPEATS).toInt(), long(ALERT_FIRST_WALL)),
            lastAlertAt = long(LAST_ALERT_AT),
            alertTimes = string(ALERT_TIMES).split(',').mapNotNull { it.trim().toLongOrNull() }
                .takeLast(Config.REPORT_MAX_ALERTS),
            bypassBoot = long(BYPASS_BOOT, -1),
            failLevel = long(FAIL_LEVEL).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            nextRetryAt = long(NEXT_RETRY_AT),
            failIdentity = long(FAIL_IDENTITY),
            lastOkAt = long(LAST_OK_AT),
            lastError = string(LAST_ERROR),
            lastErrorAt = long(LAST_ERROR_AT),
            heldBack = string(HELD_BACK),
            heldBackAt = long(HELD_BACK_AT),
            rejectedInRow = long(REJECTED_IN_ROW).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            lastRejected = string(LAST_REJECTED),
            setupNeeded = string(SETUP_NEEDED),
            stopIdentity = long(STOP_IDENTITY),
            setupNeededAt = long(SETUP_NEEDED_AT),
            documentOwed = long(DOCUMENT_OWED) != 0L,
            owedAlert = parseCounts(string(OWED_ALERT)),
            owedAlertAt = long(OWED_ALERT_AT),
            owedMark = Watermark(long(OWED_SEQ), long(OWED_REPEATS).toInt(), long(OWED_FIRST_WALL)),
            baselineOwed = long(BASELINE_OWED) != 0L,
            escapeUnresolved = long(ESCAPE_UNRESOLVED) != 0L,
            reportedDeviations = string(REPORTED_DEVIATIONS),
            reportedIdentity = long(REPORTED_IDENTITY),
            deviationAttemptAt = long(DEVIATION_ATTEMPT_AT),
        )
    } catch (t: Throwable) {
        null
    }

    override fun save(state: ReportState): Boolean = try {
        store.putAll(
            mapOf(
                SWITCH_ON to if (state.switchOn) 1L else 0L,
                LAST_DAILY_AT to state.lastAliveAt,
                LAST_REPORT_AT to state.lastReportAt,
                REPORT_SEQ to state.reportMark.seq,
                REPORT_REPEATS to state.reportMark.repeats.toLong(),
                REPORT_FIRST_WALL to state.reportMark.firstWallMillis,
                ALERT_SEQ to state.alertMark.seq,
                ALERT_REPEATS to state.alertMark.repeats.toLong(),
                ALERT_FIRST_WALL to state.alertMark.firstWallMillis,
                LAST_ALERT_AT to state.lastAlertAt,
                ALERT_TIMES to state.alertTimes.joinToString(","),
                BYPASS_BOOT to state.bypassBoot,
                FAIL_LEVEL to state.failLevel.toLong(),
                NEXT_RETRY_AT to state.nextRetryAt,
                FAIL_IDENTITY to state.failIdentity,
                LAST_OK_AT to state.lastOkAt,
                LAST_ERROR to state.lastError,
                LAST_ERROR_AT to state.lastErrorAt,
                HELD_BACK to state.heldBack,
                HELD_BACK_AT to state.heldBackAt,
                REJECTED_IN_ROW to state.rejectedInRow.toLong(),
                LAST_REJECTED to state.lastRejected,
                SETUP_NEEDED to state.setupNeeded,
                STOP_IDENTITY to state.stopIdentity,
                SETUP_NEEDED_AT to state.setupNeededAt,
                DOCUMENT_OWED to if (state.documentOwed) 1L else 0L,
                OWED_ALERT to state.owedAlert.entries.joinToString(",") { "${it.key.name}:${it.value}" },
                OWED_ALERT_AT to state.owedAlertAt,
                OWED_SEQ to state.owedMark.seq,
                OWED_REPEATS to state.owedMark.repeats.toLong(),
                OWED_FIRST_WALL to state.owedMark.firstWallMillis,
                BASELINE_OWED to if (state.baselineOwed) 1L else 0L,
                ESCAPE_UNRESOLVED to if (state.escapeUnresolved) 1L else 0L,
                REPORTED_DEVIATIONS to state.reportedDeviations,
                REPORTED_IDENTITY to state.reportedIdentity,
                DEVIATION_ATTEMPT_AT to state.deviationAttemptAt,
            ),
        )
    } catch (t: Throwable) {
        false
    }

    // The throwing reads: an unreadable store throws out of [load]; a value of another type is read and corrupt.
    private fun long(key: String, default: Long = 0): Long = try {
        store.getLongOrThrow(key) ?: default
    } catch (e: ClassCastException) {
        default
    }

    private fun string(key: String): String = try {
        store.getStringOrThrow(key) ?: ""
    } catch (e: ClassCastException) {
        ""
    }

    companion object {
        const val FILE = "report_state"
        const val SWITCH_ON = "switch_on"

        // The alive notice's time ([ReportState.lastAliveAt]); the key keeps the name it has had since the first
        // version, so a state stored by an earlier version stays readable.
        const val LAST_DAILY_AT = "last_daily_at"
        const val LAST_REPORT_AT = "last_report_at"
        const val REPORT_SEQ = "last_report_seq"
        const val REPORT_REPEATS = "last_report_repeats"
        const val REPORT_FIRST_WALL = "last_report_first_wall"
        const val ALERT_SEQ = "last_alert_seq"
        const val ALERT_REPEATS = "last_alert_repeats"
        const val ALERT_FIRST_WALL = "last_alert_first_wall"
        const val LAST_ALERT_AT = "last_alert_at"
        const val ALERT_TIMES = "alert_times"
        const val BYPASS_BOOT = "last_bypass_boot"
        const val FAIL_LEVEL = "fail_level"
        const val NEXT_RETRY_AT = "next_retry_at"
        const val FAIL_IDENTITY = "fail_identity"
        const val LAST_OK_AT = "last_ok_at"
        const val LAST_ERROR = "last_error"
        const val LAST_ERROR_AT = "last_error_at"
        const val HELD_BACK = "last_held_back"
        const val HELD_BACK_AT = "last_held_back_at"
        const val REJECTED_IN_ROW = "rejected_in_row"
        const val LAST_REJECTED = "last_rejected"
        const val SETUP_NEEDED = "setup_needed"
        const val STOP_IDENTITY = "stop_identity"
        const val SETUP_NEEDED_AT = "setup_needed_at"
        const val DOCUMENT_OWED = "document_owed"
        const val OWED_ALERT = "owed_alert"
        const val OWED_ALERT_AT = "owed_alert_at"
        const val OWED_SEQ = "owed_seq"
        const val OWED_REPEATS = "owed_repeats"
        const val OWED_FIRST_WALL = "owed_first_wall"
        const val BASELINE_OWED = "baseline_owed"
        const val ESCAPE_UNRESOLVED = "escape_unresolved"

        // Missing in a state stored by an earlier version: read as empty (no deviations reported), 0 (identity
        // unknown) and 0 (no deviation-only document yet).
        const val REPORTED_DEVIATIONS = "reported_deviations"
        const val REPORTED_IDENTITY = "reported_identity"
        const val DEVIATION_ATTEMPT_AT = "deviation_attempt_at"

        val STRING_KEYS = setOf(
            ALERT_TIMES,
            LAST_ERROR,
            HELD_BACK,
            LAST_REJECTED,
            SETUP_NEEDED,
            OWED_ALERT,
            REPORTED_DEVIATIONS,
        )
        val LONG_KEYS = setOf(
            SWITCH_ON, LAST_DAILY_AT, LAST_REPORT_AT, REPORT_SEQ, REPORT_REPEATS, REPORT_FIRST_WALL, ALERT_SEQ,
            ALERT_REPEATS, ALERT_FIRST_WALL, LAST_ALERT_AT, BYPASS_BOOT, FAIL_LEVEL, NEXT_RETRY_AT, FAIL_IDENTITY,
            LAST_OK_AT, LAST_ERROR_AT, HELD_BACK_AT, REJECTED_IN_ROW, STOP_IDENTITY, SETUP_NEEDED_AT, DOCUMENT_OWED,
            OWED_ALERT_AT, OWED_SEQ, OWED_REPEATS, OWED_FIRST_WALL, BASELINE_OWED, ESCAPE_UNRESOLVED,
            REPORTED_IDENTITY, DEVIATION_ATTEMPT_AT,
        )

        /** `KIND:count,…`; unknown kinds and broken parts are left out. */
        internal fun parseCounts(text: String): Map<EventKind, Int> = text.split(',').mapNotNull { part ->
            val (name, count) = part.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            val kind = EventKind.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
            count.toIntOrNull()?.takeIf { it > 0 }?.let { kind to it }
        }.toMap()
    }
}
