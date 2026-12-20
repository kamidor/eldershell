package dev.eldershell.app.report

import dev.eldershell.app.Config
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.EventLog
import dev.eldershell.app.diag.LoggedEvent
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/**
 * What one run of the [ReportRunner] came to, and what the caller (the job) does next.
 *
 * Delays: [nextRunMillis] is never below [Config.REPORT_MIN_DELAY_MILLIS], with one exception: [ReportRunner.check]
 * says [Kind.SENT] with 0 when something is due now (the first scheduling of the urgent run). A run never asks for 0.
 * While the failure limit is in effect ([Config.REPORT_MAX_URGENT_FAILURES] in a row) no outcome of a run or a check
 * asks for an urgent run, also not [Kind.HELD_BACK], [Kind.CALL_ACTIVE], [Kind.DOCUMENT_NOT_BUILT] and [Kind.BUSY]:
 * only the periodic job tries.
 *
 * Deferral: after a run that came to [Kind.CALL_ACTIVE], [Kind.HELD_BACK], [Kind.DOCUMENT_NOT_BUILT] or [Kind.BUSY]
 * with a [nextRunMillis], a [ReportRunner.check] asks for no sooner run than what is left of that wait (with that
 * kind; never 0) until it has passed. Kept in memory only (monotonic clock), only the last run's; dropped by a run
 * with another outcome (such as [Kind.SENT]), a changed credentials identity (both known), a manual success and the
 * switch found off. Only an urgent important
 * event ([ImportantEvents.URGENT_KINDS]) counted as owed since may still ask for its coalescing wait, never below
 * [Config.REPORT_MIN_DELAY_MILLIS].
 */
data class ReportOutcome(
    val kind: Kind,
    /**
     * In how many milliseconds the one-shot (urgent) run is wanted; null: none is needed (an urgent run already
     * scheduled may be cancelled, the periodic job is enough). Ignored with [Jobs.CANCEL] and [Jobs.LEAVE].
     */
    val nextRunMillis: Long?,
    val jobs: Jobs = Jobs.KEEP,
    /** A fixed technical id for logs: the result's reason or what is waited for. */
    val reason: String = "",
) {
    enum class Kind {
        /**
         * Everything that was due went out (or was dropped as rejected); from [ReportRunner.check]: due (0, or at least
         * [Config.REPORT_MIN_DELAY_MILLIS] for a new urgent event during a deferral).
         */
        SENT,

        /**
         * Nothing due now; [nextRunMillis] says when an alert waiting for coalescing, cool-down or the cap is, or the
         * re-check of an escape state still unknown ([Config.REPORT_ESCAPE_RECHECK_MILLIS]).
         */
        NOTHING_DUE,

        /**
         * The switch is off ([Jobs.CANCEL]; the active run is dropped) or the settings could not be read
         * ([Jobs.LEAVE]): nothing sent.
         */
        OFF,
        SETTINGS_UNREADABLE,

        /** The state store could not be read: nothing sent or stored; looked at again after [nextRunMillis]. */
        STATE_UNREADABLE,

        /** Stopped by [SendResult.SetupNeeded] until the credentials identity changes or a manual send works. */
        SETUP_NEEDED,

        /** A call is active: deferred by [Config.REPORT_CALL_DEFER_MILLIS] (none past the failure limit), no failure. */
        CALL_ACTIVE,

        /** In the back-off of an earlier failure; null [nextRunMillis] past the failure limit (periodic job only). */
        BACKING_OFF,

        /**
         * [SendResult.HeldBack]: looked at again after [Config.REPORT_HELD_BACK_RECHECK_MILLIS] (none past the failure
         * limit), no failure.
         */
        HELD_BACK,

        /** [SendResult.RetryLater]: backed off. */
        RETRY_LATER,

        /**
         * The report document could not be built: it stays owed, tried again after [nextRunMillis] (none past the
         * failure limit).
         */
        DOCUMENT_NOT_BUILT,

        /** The credentials changed during the send: the result was dropped; run again soon, no failure. */
        CREDENTIALS_CHANGED,

        /**
         * This run's token became invalid (taken over after the lease, switch off, a manual success): its result was
         * dropped, nothing stored ([Jobs.LEAVE]).
         */
        SUPERSEDED,

        /**
         * Another run is active: nothing sent or stored; look again after [nextRunMillis] (none past the failure
         * limit).
         */
        BUSY,

        /** Something threw; nothing more is known. The periodic job tries again. */
        ERROR,
    }

    /** What to do with the jobs: [KEEP] the periodic one (and schedule the urgent one as said), [CANCEL] both, [LEAVE]. */
    enum class Jobs { KEEP, CANCEL, LEAVE }
}

/**
 * Automatic reporting to one [ReportTarget]: decides what to send now (an alert after important events, the weekly
 * alive notice, the report document), sends it and keeps the state ([ReportState]). Plain Kotlin: settings, call
 * state, events, report and clocks come in as functions. One instance per process, the only writer of its state
 * store: the state is read once and then kept in memory, so a store that refuses writes (full disk) never makes this
 * process send the same thing again in a loop. Across processes nothing is reserved before a send: each new process
 * whose store still refuses writes may send the same items again (duplicates rather than losses, as often as such a
 * process starts). A store that cannot be read sends nothing ([ReportOutcome.Kind.STATE_UNREADABLE]) and is never
 * written over with defaults.
 *
 * Rules (see the tests named after them):
 * - Decided by the class of [SendResult], never by its reason. [SendResult.Ok] advances the mark of exactly what was
 *   sent, after the send. [SendResult.HeldBack] is no failure: looked at again after
 *   [Config.REPORT_HELD_BACK_RECHECK_MILLIS] (the first unlock sends no second signal). [SendResult.RetryLater] backs
 *   off ([ReportBackoff], the full deadline stored); after [Config.REPORT_MAX_URGENT_FAILURES] in a row no urgent run
 *   is asked for ([run] and [check]), only the periodic job tries. A [SendResult.Rejected] item is dropped (its mark
 *   advances) and counted in a row ([ReportState.rejectedInRow]; another attempted result class ends the row).
 *   [SendResult.SetupNeeded] stops automatic sends. A stop and a back-off are stored with the credentials identity
 *   the send used ([ReportTarget.setupIdentity]); they are void once the identity differs (new credentials), and an
 *   unknown identity never holds them. [manualSendSucceeded] lifts both for the identity it used (all with an unknown
 *   one). A stop is only ever set from a send's result, never from "not configured" read elsewhere.
 * - A result whose identity differs from the target's identity after the send (both known) belongs to replaced
 *   credentials: it sets no stop, no back-off and no rejection; the run is repeated once, then asked again soon. A
 *   send that timed out keeps the identity read before it.
 * - Marks: see [Watermark]; the alert mark comes from the log as read at the start of the run, the document's from
 *   the builder ([ReportDocument.mark]).
 * - Alerts: an alert waits until the newest important event is [Config.REPORT_COALESCE_MILLIS] old (at most that
 *   long; an event dated after now does not wait), comes at most every [Config.REPORT_ALERT_COOLDOWN_MILLIS] (later
 *   events wait and go together), and at most [Config.REPORT_MAX_ALERTS] per [Config.REPORT_ALERT_WINDOW_MILLIS]
 *   (then alerts pause; the alive notice goes on). [ImportantEvents.URGENT_KINDS] may pass the cool-down once per
 *   boot, never the cap. Important events seen are counted by kind in the state ([ReportState.owedAlert]) until an
 *   alert names them, so one that rotates out of the 50-entry log while the alert waits is still named.
 * - First switch-on (an empty state, or the switch seen off since), at the first observation with the switch on ([run]
 *   or [check]): owed counts start again, and an escape active now ([escapeActive]) is owed as an alert whether the
 *   log is readable or not (unknown: [ReportState.escapeUnresolved], asked again at every observation and after
 *   [Config.REPORT_ESCAPE_RECHECK_MILLIS]). The alert mark is set to everything in the log at the first observation
 *   with a readable log ([ReportState.baselineOwed] until then), without an alert; later entries alert as usual. The
 *   alive notice and the document go out as usual (the notice at once unless one went out within its period).
 * - Alive notice: every [Config.REPORT_ALIVE_PERIOD_MILLIS] (weekly), a sign of life. After an alert: the notice
 *   first, then the document.
 * - Document: it goes out in a run (a) when it is owed ([ReportState.documentOwed], kept until it goes out, also when
 *   it cannot be built): after an alert, when the log has entries since the last document, or after an alive notice
 *   Telegram accepted while the status or the log could not be read, a status not complete
 *   ([ReportStatus.deviationsComplete]) counted as not read (so at most once per notice period); or (b) when
 *   nothing is owed, at a [run] (never a [check]) at least [Config.REPORT_DEVIATION_SPACING_MILLIS] after the last
 *   document sent for (b) alone was accepted or refused ([ReportState.deviationAttemptAt]): the run builds the document
 *   and sends it if the deviations of the status it was built from ([ReportDocument.status], [deviationPrint], without
 *   the report channel's own entry) differ from those of the last document Telegram accepted
 *   ([ReportState.reportedDeviations]): a new, a changed or a cleared deviation. (b) owes nothing: a run that does not
 *   send it looks again at its next run. A status not known or not complete ([ReportStatus.deviationsComplete]) is
 *   no comparison: no document for (b), and the fingerprint stays. A new log entry alone brings none. On
 *   [SendResult.Ok] of any document the fingerprint of that document's status (if complete) is stored in the same
 *   commit, with the credentials identity it went to ([ReportState.reportedIdentity]); once the identity differs (both
 *   known), (b) compares with "nothing reported", so a new chat gets a document if there are deviations. A document
 *   refused ([SendResult.Rejected]) leaves the fingerprint; for (b) alone it is tried again past the spacing while the
 *   set still differs. A [SendResult.RetryLater] keeps the back-off as its spacing.
 * - Clock: a stored time more than [Config.REPORT_CLOCK_TOLERANCE_MILLIS] ahead of the wall clock means the clock went
 *   back: the alive notice counts as due, alert times count as now (so the cap and cool-down hold, no burst), and a
 *   back-off never reaches further than the longest wait allowed. No stored time can silence it for longer.
 * - Concurrency: one [run] at a time. A [run] takes a token; while it is valid another [run] is
 *   [ReportOutcome.Kind.BUSY] (sends nothing, stores nothing), until the token is older than
 *   [Config.REPORT_RUN_LEASE_MILLIS] ([monotonicClock]): then the new run takes over and the old token is invalid. The
 *   token is checked before every send, every commit and after every suspension, and it is what the automatic
 *   session's `isCancelled` reports, so an invalid run's transfer is broken off. [manualSendSucceeded] and the switch
 *   found off (by [run] or [check]) invalidate it too; a result that arrives afterwards is dropped. Before each
 *   request of a run the switch, the call state and the token are looked at again, the last time right before the
 *   target is called. Each send is also cancelled after [sendTimeoutMillis] ([SendResult.RetryLater] then). The event
 *   log is read under the state lock together with what it changes in the state (see [observe]), so a stale snapshot
 *   can never move a mark back.
 * - The baseline set later (the log unreadable at the switch-on) asks for the escape state again, so an escape that
 *   started meanwhile is still owed (one already alerted meanwhile alerts once more); an escape already owed stands
 *   for the active one (not counted twice).
 * - Never throws (a [CancellationException] passes through); logs only fixed ids and class names, never what was
 *   sent. Never sees the token or chat id.
 *
 * Known limits (accepted as rare double faults):
 * - A [check] paused after it read the switch on can, after an off seen meanwhile, store the switch on again; events
 *   logged while the switch is off can then alert at the next switch-on.
 * - A repeat folded into an owed entry while its alert is in flight is lost if that entry rotates out before the next
 *   snapshot: the commit settles the owed count without it.
 * - The alert mark is not tied to a log numbering: owed counts sent without a readable log across a restart of the
 *   numbering can alert the same entry once more.
 * - The event log's snapshot is taken under this runner's lock; a log recovery inside it (bounded waits and a
 *   synchronous write) holds up a send's commit, the switch-off and the lease for that time.
 * - (b) sees only the status at the runs that look at it: a deviation present only between them, or while sending was
 *   stopped, backing off or deferred (a call, held back), brings no document; the weekly notice lists what is present
 *   then. A later document for another reason (an alert) shows it if it is still present.
 * - A policy item whose state could not be read counts as a deviation, not as an incomplete status.
 * - A fingerprint stored by a version before the identity was kept (or with an unknown identity) never compares as
 *   "nothing reported"; a state from before the fingerprint reads as "nothing reported", so a deviation that a file
 *   of that version showed and that cleared since brings no document for its recovery.
 * - A read that fails inside a reader that answers with a default (a device value read as unreadable, a grant lookup
 *   as missing, a forgiving preference read) leaves the status complete, so a deviation can drop out of it and look
 *   like a recovery.
 * - A [check] that finds nothing else due cancels the one-shot run a deferred or held-back document for (b) asked
 *   for; the periodic job then sends it.
 * - Credentials replaced between the comparison for (b) and the upload can bring the new chat one document that only
 *   shows a recovery.
 */
class ReportRunner(
    private val target: ReportTarget,
    private val stateStore: ReportStateStore,
    /** The switch ([dev.eldershell.app.settings.DeviceSettings.telegramReportsEnabled]); null: settings unreadable. */
    private val enabled: () -> Boolean?,
    /** True during a call; null: unknown (proceeds). */
    private val callActive: () -> Boolean?,
    /** The event log and its highest number used (`EventLog.snapshot`); null: unreadable. */
    private val events: () -> EventLog.Snapshot?,
    private val status: () -> ReportStatus?,
    /** Builds the report document (archive and status) with the log mark it covers; null: cannot be built now. */
    private val buildReport: () -> ReportDocument?,
    /** `Settings.Global.BOOT_COUNT`; null: unknown (then no cool-down pass). */
    private val bootCount: () -> Int?,
    private val wallClock: () -> Long,
    /** True while the crash-loop escape is active now; null: unknown (see [ReportState.escapeUnresolved]). */
    private val escapeActive: () -> Boolean?,
    /** A clock that never goes back (in the app `SystemClock.elapsedRealtime`), for the run lease. */
    private val monotonicClock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val random: () -> Double = { Math.random() },
    private val sendTimeoutMillis: Long = Config.REPORT_SEND_TIMEOUT_MILLIS,
    private val log: (String) -> Unit = {},
) {
    private val lock = Any()
    private var cached: ReportState? = null

    /**
     * Manual successes ([manualSendSucceeded], by credentials identity) while the state could not be read: applied
     * at the next successful load, and then kept (the state written again at each load) until a write of the state
     * succeeds. Under [lock].
     */
    private val pendingResets = mutableListOf<Long?>()

    // The deferral of the last run, for [check] ([Deferral]). Under [lock].
    private var deferral: Deferral? = null

    // Whether the last write of the state was stored. Under [lock].
    private var lastStored = false

    // The run that may send and store now; replaced only after [Config.REPORT_RUN_LEASE_MILLIS]. Under [lock].
    private var active: RunToken? = null

    /**
     * One public [run]'s right to send and store. [valid] is read without a lock (the transport's watchdog polls it
     * as the session's `isCancelled`); it is only ever set false, under [lock], so a commit that checked it under
     * [lock] cannot interleave with an invalidation.
     */
    private class RunToken(val startedAt: Long) {
        @Volatile var valid = true
    }

    /** The state as this process knows it (for the admin status); defaults if it cannot be read. Never throws. */
    fun state(): ReportState = loaded() ?: ReportState()

    /**
     * A send a person started at the phone worked with the credentials of [identity] ([ReportTarget.setupIdentity]
     * read for that send; null: unknown): lifts a setup stop and the back-off stored for that identity (or for an
     * unknown one; an unknown [identity] lifts both whatever their identity), and drops what an automatic run still
     * has in flight (its result came before this success and must not undo it) and the deferral of [check]. While the
     * state cannot be read it is kept in memory and applied at the next successful load; it is written again until a
     * write succeeds. Not restart-safe: a process that ends before that write forgets it, and the stop holds until
     * the next manual success or new credentials. True if it was stored durably now.
     */
    fun manualSendSucceeded(identity: Long?): Boolean {
        try {
            invalidateActive()
        } catch (t: Throwable) {
            safeLog("report: invalidation failed (${t.javaClass.simpleName})")
        }
        return try {
            synchronized(lock) {
                if (loaded() == null) {
                    pendingResets += identity
                    safeLog("report: state unreadable, manual success kept for later")
                    false
                } else {
                    commit(null, wallClock()) { manualReset(it, identity) } != null && lastStored
                }
            }
        } catch (t: Throwable) {
            safeLog("report: state change failed (${t.javaClass.simpleName})")
            false
        }
    }

    /**
     * What a run would do now, without sending: for the hooks (process start, unlock, a new event, the switch) that
     * schedule the urgent run. [ReportOutcome.Kind.SENT] with [ReportOutcome.nextRunMillis] 0 means something is due
     * now (the only 0 ever handed out; never while a run's deferral lasts, see [ReportOutcome]). It takes no token,
     * but the switch found off invalidates the active run and drops that deferral. It stores what it observes
     * ([observe]: the first switch-on, the escape state, important events counted as owed).
     */
    suspend fun check(): ReportOutcome = guarded {
        when (enabled()) {
            null -> settingsUnreadable()
            false -> switchedOff()
            true -> deferred(decide(null))
        }
    }.let { if (it.kind == ReportOutcome.Kind.SENT && it.nextRunMillis == 0L) it else floored(it) }

    /**
     * One automatic run (periodic or urgent job). Only one at a time: while another is active (and younger than
     * [Config.REPORT_RUN_LEASE_MILLIS]) this one is [ReportOutcome.Kind.BUSY] and sends and stores nothing.
     */
    suspend fun run(): ReportOutcome = floored(
        guarded {
            when (enabled()) {
                null -> return@guarded settingsUnreadable()
                false -> return@guarded switchedOff()
                true -> Unit
            }
            val token = acquire() ?: return@guarded ReportOutcome(
                ReportOutcome.Kind.BUSY,
                Config.REPORT_BUSY_RECHECK_MILLIS.takeUnless { urgentStopped() },
                reason = "busy",
            )
            try {
                var outcome = decide(token)
                // Credentials replaced during a send: the result said nothing about the new ones; once more, then soon.
                if (outcome.kind == ReportOutcome.Kind.CREDENTIALS_CHANGED) outcome = decide(token)
                outcome
            } finally {
                release(token)
            }
        },
    ).also { remember(it) }

    /**
     * A deferral a run asked for ([DEFERRING]): until the monotonic time [until] a [check] asks for no sooner run
     * than it, unless the credentials identity differs from [identity] (both known) or an urgent important event was
     * counted as owed since ([urgent] were owed then).
     */
    private class Deferral(
        val kind: ReportOutcome.Kind,
        val reason: String,
        val until: Long,
        val identity: Long?,
        val urgent: Int,
    )

    /** Keeps the deferral the [outcome] of a run asks for; any other outcome drops the one kept (only the last run's). */
    private suspend fun remember(outcome: ReportOutcome) {
        try {
            val wait = outcome.nextRunMillis
            if (outcome.kind in DEFERRING && wait != null) {
                val identity = target.setupIdentity()
                synchronized(lock) {
                    deferral = Deferral(outcome.kind, outcome.reason, monotonicClock() + wait, identity, urgent(cached))
                }
            } else {
                synchronized(lock) { deferral = null }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            safeLog("report: deferral not kept (${t.javaClass.simpleName})")
        }
    }

    /** [outcome] of a [check], held to the deferral of the last run while it lasts ([ReportOutcome]). */
    private suspend fun deferred(outcome: ReportOutcome): ReportOutcome {
        val kept = synchronized(lock) { deferral } ?: return outcome
        val remaining = kept.until - monotonicClock()
        val wanted = outcome.nextRunMillis ?: return outcome
        if (remaining > 0 && wanted >= remaining) return outcome
        val identity = if (remaining > 0) target.setupIdentity() else null
        if (remaining <= 0 || (identity != null && kept.identity != null && identity != kept.identity)) {
            synchronized(lock) { if (deferral === kept) deferral = null }
            return outcome
        }
        // A new urgent event may ask for its coalescing wait, never for at once.
        if (urgent(loaded()) > kept.urgent) {
            return outcome.copy(nextRunMillis = wanted.coerceAtLeast(Config.REPORT_MIN_DELAY_MILLIS))
        }
        return ReportOutcome(kept.kind, remaining, reason = kept.reason)
    }

    private fun urgent(state: ReportState?): Int =
        state?.owedAlert?.filterKeys { it in ImportantEvents.URGENT_KINDS }?.values?.sum() ?: 0

    private suspend fun guarded(block: suspend () -> ReportOutcome): ReportOutcome = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        safeLog("report: run failed (${t.javaClass.simpleName})")
        // Only the periodic job tries again: a fault that stays must not wake the phone every few minutes.
        ReportOutcome(ReportOutcome.Kind.ERROR, null, reason = "error")
    }

    private fun acquire(): RunToken? = synchronized(lock) {
        val at = monotonicClock()
        val current = active
        if (current != null && current.valid) {
            if (at - current.startedAt < Config.REPORT_RUN_LEASE_MILLIS) return null
            current.valid = false
            safeLog("report: abandoned run taken over")
        }
        RunToken(at).also { active = it }
    }

    private fun release(token: RunToken) = synchronized(lock) {
        token.valid = false
        if (active === token) active = null
    }

    // Also drops the deferral of [check] (a manual success, the switch off).
    private fun invalidateActive() = synchronized(lock) {
        active?.valid = false
        active = null
        deferral = null
    }

    private fun settingsUnreadable() =
        ReportOutcome(ReportOutcome.Kind.SETTINGS_UNREADABLE, null, ReportOutcome.Jobs.LEAVE, "settings_unreadable")

    /** The switch is off: the active run is dropped, and the off is remembered (the next on is a first switch-on). */
    private fun switchedOff(): ReportOutcome {
        invalidateActive()
        if (loaded()?.switchOn == true) {
            try {
                commit(null, wallClock()) { it.copy(switchOn = false) }
            } catch (t: Throwable) {
                safeLog("report: state change failed (${t.javaClass.simpleName})")
            }
        }
        return ReportOutcome(ReportOutcome.Kind.OFF, null, ReportOutcome.Jobs.CANCEL, "off")
    }

    /**
     * Null if [token] may send the next request now: still valid, the switch on and no call. Checked before every
     * request of a run; marks already stored and an owed document stay.
     */
    private fun gate(token: RunToken): ReportOutcome? {
        if (!token.valid) return superseded()
        when (enabled()) {
            null -> return settingsUnreadable()
            false -> return switchedOff()
            true -> Unit
        }
        if (callActive() == true) {
            return ReportOutcome(
                ReportOutcome.Kind.CALL_ACTIVE,
                Config.REPORT_CALL_DEFER_MILLIS.takeUnless { urgentStopped() },
                reason = "call",
            )
        }
        return if (token.valid) null else superseded()
    }

    // Past the failure limit: only the periodic job tries (see [ReportOutcome]).
    private fun urgentStopped(): Boolean = ReportBackoff.urgentStopped(loaded()?.failLevel ?: 0)

    // [token] null: a dry run ([check]); it sends nothing and stores only what it observes ([observe]).
    private suspend fun decide(token: RunToken?): ReportOutcome {
        val dryRun = token == null
        var now = wallClock()
        val loaded = loaded() ?: return stateUnreadable()
        var state = normalized(loaded, now)
        // Times from a clock that went back are corrected once and stored, so they cannot hold anything up again.
        if (!dryRun && state != loaded) state = commit(token, now) { it } ?: return superseded()
        // Read before the report is built: the alert marks come from this; the document brings its own.
        val first = observe(token, now) ?: return superseded()
        state = first.state
        val snapshot = first.snapshot
        val needsIdentity = state.stopped || state.failLevel > 0 || state.nextRetryAt > 0
        val identity = if (needsIdentity) target.setupIdentity() else null
        if (token != null && !token.valid) return superseded()
        if (state.stopped) {
            // An unknown identity (0) never holds a stop for a run; an identity that cannot be read now cannot lift
            // one. A hook is not told "due now" while both are unknown (nothing would tell the run more).
            val holds = when {
                state.stopIdentity == 0L -> dryRun && identity == null
                else -> identity == null || identity == state.stopIdentity
            }
            if (holds) return ReportOutcome(ReportOutcome.Kind.SETUP_NEEDED, null, reason = state.setupNeeded)
            val lifted: (
                ReportState,
            ) -> ReportState = { it.copy(setupNeeded = "", stopIdentity = 0, setupNeededAt = 0) }
            state = if (dryRun) lifted(state) else commit(token, now, lifted) ?: return superseded()
        }
        if (identity != null && identity != state.failIdentity && (state.failIdentity != 0L || dryRun)) {
            // The back-off belongs to credentials that were replaced since. One of an unknown identity (0) holds no
            // run; a hook does not wait for it either once an identity is known.
            val cleared: (ReportState) -> ReportState = { it.copy(failLevel = 0, nextRetryAt = 0, failIdentity = 0) }
            state = if (dryRun) cleared(state) else commit(token, now, cleared) ?: return superseded()
        }
        val urgentStopped = ReportBackoff.urgentStopped(state.failLevel)
        // A back-off of an unknown identity (0) does not hold a run, but a hook still waits for its end: never a 0.
        if ((state.failIdentity != 0L || dryRun) && state.nextRetryAt > now) {
            return ReportOutcome(
                ReportOutcome.Kind.BACKING_OFF,
                (state.nextRetryAt - now).takeUnless { urgentStopped },
                reason = state.lastError,
            )
        }
        // (b) is looked at only by a real run (a hook must not ask for a run for it), past the spacing.
        val probe = !dryRun && !state.documentOwed && deviationSpacingOver(state, now)
        var plan = plan(state, snapshot, now)
        if (!plan.anythingNow && !probe) {
            // Past the failure limit only the periodic job tries: no urgent run for a waiting alert either.
            return ReportOutcome(
                ReportOutcome.Kind.NOTHING_DUE,
                escapeRecheck(state, plan.waitMillis).takeUnless { urgentStopped },
            )
        }
        if (dryRun) {
            // Past the failure limit only the periodic job tries: no urgent run, whatever is due.
            return if (urgentStopped) {
                ReportOutcome(ReportOutcome.Kind.BACKING_OFF, null, reason = state.lastError)
            } else {
                ReportOutcome(ReportOutcome.Kind.SENT, 0)
            }
        }
        val run = token
        val boot = bootCount()
        if (plan.alertNow) {
            gate(run)?.let { return it }
            val text = ImportantEvents.alertText(plan.alert, zone(), plan.earlier, escapeActive() == true)
            val named = state.owedAlert
            val namedMark = state.owedMark
            val notice = ReportNotice(ReportNotice.Kind.IMPORTANT_EVENTS, text)
            val sent = when (val s = send(run) { target.sendNoticeTracked(notice, it) }) {
                is Sending.Stopped -> return s.outcome
                is Sending.Done -> s.attempt
            }
            now = wallClock()
            dropped(run, sent)?.let { return it }
            when (val r = sent.result) {
                SendResult.Ok, is SendResult.Rejected -> {
                    val ok = r == SendResult.Ok
                    val news = snapshot != null && state.reportMark.newIn(snapshot.events, snapshot.lastSeq)
                        .isNotEmpty()
                    state = commit(run, now) { s ->
                        val owed = subtract(s.owedAlert, named)
                        // Only owed counts named (the log unreadable): the notice covered the log up to the owed mark,
                        // unless the mark stored now (a baseline set meanwhile) already covers that.
                        val mark = when {
                            plan.alert.isNotEmpty() -> Watermark.newest(plan.alert)
                            covers(s.alertMark, namedMark) -> s.alertMark
                            else -> namedMark
                        }
                        accepted(s, r, now).copy(
                            alertMark = mark,
                            lastAlertAt = if (ok) now else s.lastAlertAt,
                            alertTimes = if (ok) window(s.alertTimes, now) + now else s.alertTimes,
                            bypassBoot = if (ok && plan.bypass && boot != null) boot.toLong() else s.bypassBoot,
                            documentOwed = s.documentOwed || news,
                            owedAlert = owed,
                            owedAlertAt = if (owed.isEmpty()) 0 else s.owedAlertAt,
                        )
                    } ?: return superseded()
                }
                else -> return failed(run, sent, now)
            }
        }
        if (plan.alive) {
            gate(run)?.let { return it }
            val newEvents = snapshot?.let { state.reportMark.newIn(it.events, it.lastSeq).size }
            val status = status()
            // Asked also without a readable status: an active escape is stated either way.
            val escapeNow = status?.escapeActive ?: escapeActive()
            val text = ImportantEvents.aliveText(status, newEvents, zone(), escapeNow == true)
            val notice = ReportNotice(ReportNotice.Kind.ALIVE, text)
            val sent = when (val s = send(run) { target.sendNoticeTracked(notice, it) }) {
                is Sending.Stopped -> return s.outcome
                is Sending.Done -> s.attempt
            }
            now = wallClock()
            dropped(run, sent)?.let { return it }
            when (val r = sent.result) {
                SendResult.Ok, is SendResult.Rejected -> {
                    // (c): the status (its deviations completely) or the log could not be read, and the notice went
                    // out; once per notice period.
                    val unreadable = r == SendResult.Ok &&
                        (newEvents == null || status?.deviations == null || !status.deviationsComplete)
                    state = commit(run, now) { s ->
                        accepted(s, r, now).copy(lastAliveAt = now, documentOwed = s.documentOwed || unreadable)
                    } ?: return superseded()
                }
                else -> return failed(run, sent, now)
            }
        }
        val owed = state.documentOwed
        if (owed || probe) {
            if (owed) gate(run)?.let { return it }
            val document = buildReport()
            if (!run.valid) return superseded()
            if (document == null && owed) {
                // Stays owed; tried again later, not at once (a build that keeps failing must not loop).
                safeLog("report: document not built")
                return ReportOutcome(
                    ReportOutcome.Kind.DOCUMENT_NOT_BUILT,
                    Config.REPORT_BUILD_RETRY_MILLIS.takeUnless { urgentStopped() },
                    reason = "document_not_built",
                )
            }
            // (b) and the fingerprint stored: from the status this document was built from, if it is complete.
            val print = document?.status?.takeIf { it.deviationsComplete }?.deviations?.let(::deviationPrint)
            val byDeviation = if (owed || print == null) {
                false
            } else {
                print != (baseline(run, state) ?: return superseded())
            }
            if (document != null && (owed || byDeviation)) {
                gate(run)?.let { return it }
                val sent = when (val s = send(run) { target.sendTracked(document.report, it) }) {
                    is Sending.Stopped -> return s.outcome
                    is Sending.Done -> s.attempt
                }
                now = wallClock()
                dropped(run, sent)?.let { return it }
                when (val r = sent.result) {
                    SendResult.Ok, is SendResult.Rejected -> {
                        val known = print.takeIf { r == SendResult.Ok }
                        state = commit(run, now) { s ->
                            accepted(s, r, now).copy(
                                reportMark = document.mark.takeUnless { it == Watermark.NONE } ?: s.reportMark,
                                lastReportAt = if (r == SendResult.Ok) now else s.lastReportAt,
                                documentOwed = false,
                                reportedDeviations = known ?: s.reportedDeviations,
                                reportedIdentity = if (known != null) sent.identity ?: 0 else s.reportedIdentity,
                                deviationAttemptAt = if (byDeviation) now else s.deviationAttemptAt,
                            )
                        } ?: return superseded()
                    }
                    else -> return failed(run, sent, now)
                }
            } else if (!plan.anythingNow) {
                if (document == null) safeLog("report: document not built")
                return ReportOutcome(
                    ReportOutcome.Kind.NOTHING_DUE,
                    escapeRecheck(state, plan.waitMillis).takeUnless { urgentStopped },
                )
            }
        }
        // What came during the run is observed (and kept) like at the start before it decides the next run.
        val last = observe(run, now) ?: return superseded()
        plan = plan(last.state, last.snapshot, now)
        // Something new came during the run: the floor ([floored]) makes the next one wait a little.
        return ReportOutcome(
            ReportOutcome.Kind.SENT,
            if (plan.anythingNow) 0 else escapeRecheck(last.state, plan.waitMillis),
        )
    }

    /** [wait], or sooner the re-check of an escape state still unknown ([ReportState.escapeUnresolved]). */
    private fun escapeRecheck(state: ReportState, wait: Long?): Long? =
        if (state.escapeUnresolved) minOf(wait ?: Long.MAX_VALUE, Config.REPORT_ESCAPE_RECHECK_MILLIS) else wait

    /**
     * The fingerprint (b) compares with: [ReportState.reportedDeviations], or empty (nothing reported yet) once the
     * credentials identity differs from the one that document went to (both known). Null if [token] became invalid.
     */
    private suspend fun baseline(token: RunToken, state: ReportState): String? {
        if (state.reportedDeviations.isEmpty() || state.reportedIdentity == 0L) return state.reportedDeviations
        val identity = target.setupIdentity()
        if (!token.valid) return null
        return if (identity != null && identity != state.reportedIdentity) "" else state.reportedDeviations
    }

    /** A send's attempt, or why it was not made. */
    private sealed interface Sending {
        class Done(val attempt: SendAttempt) : Sending

        class Stopped(val outcome: ReportOutcome) : Sending
    }

    /**
     * A send bounded in time, in a session cancelled once [token] is no longer valid. The final [gate] comes after
     * the identity lookup, right before the target is called. A send that times out keeps the identity read before it.
     */
    private suspend fun send(token: RunToken, block: suspend (SendSession) -> SendAttempt): Sending {
        val before = target.setupIdentity()
        gate(token)?.let { return Sending.Stopped(it) }
        val session = NetworkSendSession.automatic(isCancelled = { !token.valid })
        val attempt = withTimeoutOrNull(sendTimeoutMillis) { block(session) }
            ?: SendAttempt(SendResult.RetryLater(SEND_TIMEOUT), before)
        if (!token.valid) safeLog("report: late result dropped (${attempt.result.reason})")
        return Sending.Done(attempt)
    }

    /**
     * Null if [attempt] counts; else the outcome of a run whose result is dropped: the run's token is no longer valid
     * (taken over, switch off, a manual success), or a result other than [SendResult.Ok] came from credentials that
     * were replaced during the send (an [SendResult.Ok] was delivered whatever the credentials are now, so it always
     * counts).
     */
    private suspend fun dropped(token: RunToken, attempt: SendAttempt): ReportOutcome? {
        if (!token.valid) return superseded()
        if (attempt.result == SendResult.Ok || attempt.identity == null) return null
        val current = target.setupIdentity()
        if (!token.valid) return superseded()
        if (current == null || current == attempt.identity) return null
        safeLog("report: credentials changed during the send (${attempt.result.reason})")
        return ReportOutcome(
            ReportOutcome.Kind.CREDENTIALS_CHANGED,
            Config.REPORT_COALESCE_MILLIS,
            reason = attempt.result.reason,
        )
    }

    /** The bookkeeping of a result that is neither [SendResult.Ok] nor [SendResult.Rejected]. */
    private fun failed(token: RunToken, attempt: SendAttempt, now: Long): ReportOutcome {
        val result = attempt.result
        return when (result) {
            is SendResult.HeldBack -> {
                val s = commit(token, now) { it.copy(heldBack = result.reason, heldBackAt = now) }
                    ?: return superseded()
                ReportOutcome(
                    ReportOutcome.Kind.HELD_BACK,
                    Config.REPORT_HELD_BACK_RECHECK_MILLIS.takeUnless { ReportBackoff.urgentStopped(s.failLevel) },
                    reason = result.reason,
                )
            }
            is SendResult.RetryLater -> {
                var wait = 0L
                val s = commit(token, now) {
                    val level = it.failLevel + 1
                    wait = ReportBackoff.delayMillis(level, random(), result.retryAfterSeconds)
                    // The full deadline always; past the limit only the periodic job tries (no urgent run).
                    it.copy(
                        failLevel = level,
                        nextRetryAt = now + wait,
                        failIdentity = attempt.identity ?: 0,
                        lastError = result.reason,
                        lastErrorAt = now,
                        rejectedInRow = 0,
                    )
                } ?: return superseded()
                ReportOutcome(
                    ReportOutcome.Kind.RETRY_LATER,
                    wait.takeUnless { ReportBackoff.urgentStopped(s.failLevel) },
                    reason = result.reason,
                )
            }
            is SendResult.SetupNeeded -> {
                commit(token, now) {
                    it.copy(
                        setupNeeded = result.reason,
                        stopIdentity = attempt.identity ?: 0,
                        setupNeededAt = now,
                        lastError = result.reason,
                        lastErrorAt = now,
                        rejectedInRow = 0,
                    )
                } ?: return superseded()
                ReportOutcome(ReportOutcome.Kind.SETUP_NEEDED, null, reason = result.reason)
            }
            // Not reached: Ok and Rejected are handled by the caller.
            SendResult.Ok, is SendResult.Rejected -> ReportOutcome(ReportOutcome.Kind.SENT, null)
        }
    }

    /** The common part of an accepted ([SendResult.Ok]) or dropped ([SendResult.Rejected]) item. */
    private fun accepted(s: ReportState, r: SendResult, now: Long): ReportState = when (r) {
        is SendResult.Rejected -> s.copy(
            rejectedInRow = s.rejectedInRow + 1,
            lastRejected = r.reason,
            lastError = r.reason,
            lastErrorAt = now,
            failLevel = 0,
            nextRetryAt = 0,
            failIdentity = 0,
            heldBack = "",
        )
        else -> s.copy(
            rejectedInRow = 0,
            failLevel = 0,
            nextRetryAt = 0,
            failIdentity = 0,
            heldBack = "",
            lastOkAt = now,
        )
    }

    private fun superseded() =
        ReportOutcome(ReportOutcome.Kind.SUPERSEDED, null, ReportOutcome.Jobs.LEAVE, "superseded")

    private fun stateUnreadable() = ReportOutcome(
        ReportOutcome.Kind.STATE_UNREADABLE,
        Config.REPORT_STATE_RECHECK_MILLIS,
        reason = "state_unreadable",
    )

    /**
     * The state, loaded once and then kept in memory; null (not kept) while the store cannot be read. A manual success
     * kept while it could not be read is applied at the first successful load and stored ([pendingResets]).
     */
    private fun loaded(): ReportState? = synchronized(lock) {
        cached?.let { known ->
            // A manual success not stored yet is written again (not applied again: a stop set since stays).
            if (pendingResets.isNotEmpty()) store(known)
            return known
        }
        try {
            stateStore.load()
        } catch (t: Throwable) {
            null
        }?.let { read ->
            cached = read
            if (pendingResets.isNotEmpty()) store(pendingResets.fold(read, ::manualReset))
            cached
        }
    }

    /** The state and the event log, observed together ([observe]). */
    private class Observed(val state: ReportState, val snapshot: EventLog.Snapshot?)

    /**
     * Reads the event log and stores what it changes in the state ([observed]: the first switch-on, the escape state,
     * the baseline, owed counts) in one step under [lock], so no other commit comes between the snapshot and its
     * changes: a stale snapshot can never move a mark back or count an alerted entry again. Lock order: [lock], then
     * the event log's own lock inside [events] (`EventLog.snapshot` never calls back into this runner). Null if [token]
     * is no longer valid or the state cannot be read.
     */
    private fun observe(token: RunToken?, now: Long): Observed? {
        // Asked before the lock: the policy store's read must not wait on this runner.
        val escape = escapeActive()
        return synchronized(lock) {
            if (token != null && !token.valid) return null
            val base = normalized(loaded() ?: return null, now)
            val snapshot = events()
            val next = observed(base, snapshot, escape)
            val state = if (next == base) base else commit(token, now) { observed(it, snapshot, escape) }
            state?.let { Observed(it, snapshot) }
        }
    }

    /**
     * Applies [change] to the state in memory and stores it; null (nothing changed) if [token] is no longer valid or
     * the state was never read. A store that refuses the write changes nothing here: memory stays ahead for this
     * process. [token] null: a change outside a run ([check], a manual success, the switch).
     */
    private fun commit(token: RunToken?, now: Long, change: (ReportState) -> ReportState): ReportState? =
        synchronized(lock) {
            if (token != null && !token.valid) return null
            val base = loaded() ?: return null
            change(normalized(base, now)).also(::store)
        }

    /** Keeps [next] in memory and writes it; false (memory stays ahead) if the store refused it. Under [lock]. */
    private fun store(next: ReportState): Boolean {
        cached = next
        lastStored = try {
            stateStore.save(next)
        } catch (t: Throwable) {
            false
        }
        if (lastStored) pendingResets.clear() else safeLog("report: state not stored")
        return lastStored
    }

    private fun safeLog(message: String) {
        try {
            log(message)
        } catch (ignored: Throwable) {
            // A failing log changes nothing.
        }
    }

    private fun floored(outcome: ReportOutcome): ReportOutcome =
        outcome.copy(nextRunMillis = outcome.nextRunMillis?.coerceAtLeast(Config.REPORT_MIN_DELAY_MILLIS))

    /** What is due now and how long the next wait is. */
    internal data class Plan(
        /** The important entries of the log the alert names now (empty if none is due, or only [earlier]). */
        val alert: List<LoggedEvent>,
        /** Owed important events no longer in the log, by kind, that the alert names too. */
        val earlier: Map<EventKind, Int>,
        val alertNow: Boolean,
        val bypass: Boolean,
        val alive: Boolean,
        val document: Boolean,
        val waitMillis: Long?,
    ) {
        val anythingNow: Boolean get() = alertNow || alive || document
    }

    private fun plan(state: ReportState, snapshot: EventLog.Snapshot?, now: Long): Plan =
        Companion.plan(state, snapshot, now, bootCount())

    internal companion object {
        const val SEND_TIMEOUT = "send_timeout"

        /**
         * The deviations of the report channel itself (`StatusArea.REPORT`, as `ReportStatus.deviations` writes it):
         * left out of [deviationPrint]. Its red states either stop the sends or end with the send that would report
         * them; counted, every failed send would bring a document and the next run one more for its recovery.
         */
        const val OWN_DEVIATION_PREFIX = "report:"

        /**
         * A short fingerprint of [deviations] (`area:key` ids) without the report channel's own
         * ([OWN_DEVIATION_PREFIX]): empty for none, else the first 16 hex digits of the SHA-256 of the distinct ids,
         * sorted and joined by line breaks. Stable across app versions while the ids are. Pure.
         */
        fun deviationPrint(deviations: List<String>): String {
            val ids = deviations.filterNot { it.startsWith(OWN_DEVIATION_PREFIX) }.distinct().sorted()
            if (ids.isEmpty()) return ""
            val bytes = ids.joinToString("\n").toByteArray(Charsets.UTF_8)
            return MessageDigest.getInstance("SHA-256").digest(bytes).take(8)
                .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        }

        /** The outcomes of a run whose wait a following [check] keeps ([Deferral]). */
        val DEFERRING = setOf(
            ReportOutcome.Kind.CALL_ACTIVE,
            ReportOutcome.Kind.HELD_BACK,
            ReportOutcome.Kind.DOCUMENT_NOT_BUILT,
            ReportOutcome.Kind.BUSY,
        )

        /**
         * [state] after an observation with the switch on, the log [snapshot] (null: unreadable) and the escape probe
         * [escape] (null: unknown). Pure. The first switch-on starts the owed counts again and asks for the escape
         * state; an escape active then is owed whether the log is readable or not. The first readable log sets the
         * alert mark to everything in it (nothing of it alerts). Then [absorb].
         */
        fun observed(state: ReportState, snapshot: EventLog.Snapshot?, escape: Boolean?): ReportState {
            var s = state
            if (!s.switchOn) {
                s = s.copy(
                    switchOn = true,
                    baselineOwed = true,
                    escapeUnresolved = true,
                    owedAlert = emptyMap(),
                    owedAlertAt = 0,
                )
            }
            if (snapshot != null && s.baselineOwed) {
                val newest = Watermark.newest(snapshot.events)
                // The baseline covers an escape that started since the switch-on: the escape state is asked again now.
                s = s.copy(baselineOwed = false, alertMark = newest, owedMark = newest, escapeUnresolved = true)
            }
            if (s.escapeUnresolved && escape != null) {
                // An escape entry the alert mark does not cover is counted from the log ([absorb]), and one already
                // owed stands for the active escape: not twice.
                val inLog = snapshot != null && s.alertMark.newIn(snapshot.events, snapshot.lastSeq)
                    .any { it.kind == EventKind.ESCAPE_STARTED }
                val owed = (s.owedAlert[EventKind.ESCAPE_STARTED] ?: 0) > 0
                s = s.copy(escapeUnresolved = false)
                if (escape && !inLog && !owed) {
                    val at = snapshot?.events?.lastOrNull { it.kind == EventKind.ESCAPE_STARTED }?.wallMillis ?: 0
                    s = s.copy(
                        owedAlert = s.owedAlert + (EventKind.ESCAPE_STARTED to 1),
                        owedAlertAt = maxOf(s.owedAlertAt, at),
                    )
                }
            }
            return if (snapshot == null) s else absorb(s, snapshot)
        }

        /** True if [a] covers everything [b] covers (same entry with at least its repeats, or a higher number). */
        fun covers(a: Watermark, b: Watermark): Boolean = a.seq > b.seq || (a.seq == b.seq && a.repeats >= b.repeats)

        /**
         * What a manual success with the credentials of [identity] (null: unknown) lifts: a setup stop and the
         * back-off of that identity or of an unknown one (0); with an unknown [identity] both whatever their identity.
         */
        fun manualReset(state: ReportState, identity: Long?): ReportState {
            fun mine(stored: Long) = identity == null || stored == 0L || stored == identity
            var s = state.copy(rejectedInRow = 0)
            if (mine(s.stopIdentity)) s = s.copy(setupNeeded = "", stopIdentity = 0, setupNeededAt = 0)
            if (mine(s.failIdentity)) s = s.copy(failLevel = 0, nextRetryAt = 0, failIdentity = 0)
            return s
        }

        /**
         * The entries of the log not counted as owed yet. A repeat folded into the counted entry is no new one while
         * that entry is still owed (the alert will name it with its repeats); once an alert covered the entry, a later
         * repeat is new and counted (the owed mark then takes its repeats).
         */
        private fun uncounted(state: ReportState, snapshot: EventLog.Snapshot): List<LoggedEvent> {
            val mark = state.owedMark
            val stillOwed = !covers(state.alertMark, mark)
            return mark.newIn(snapshot.events, snapshot.lastSeq)
                .filterNot { stillOwed && it.seq == mark.seq && it.firstWallMillis == mark.firstWallMillis }
        }

        /** [state] with the pending important events of [snapshot] not counted yet added to the owed counts. Pure. */
        fun absorb(state: ReportState, snapshot: EventLog.Snapshot): ReportState {
            val pending = state.alertMark.newIn(snapshot.events, snapshot.lastSeq).filter(ImportantEvents::isImportant)
            val seqs = uncounted(state, snapshot).map { it.seq }.toSet()
            val fresh = pending.filter { it.seq in seqs }
            if (fresh.isEmpty()) return state
            val owed = state.owedAlert.toMutableMap()
            fresh.forEach { owed[it.kind] = (owed[it.kind] ?: 0) + 1 }
            return state.copy(
                owedAlert = owed,
                owedAlertAt = maxOf(state.owedAlertAt, fresh.maxOf { it.wallMillis }),
                owedMark = Watermark.newest(snapshot.events),
            )
        }

        /** The owed counts the log no longer shows as [pending] entries: they rotated out (or the log is unreadable). */
        fun earlier(state: ReportState, snapshot: EventLog.Snapshot?, pending: List<LoggedEvent>): Map<EventKind, Int> {
            if (state.owedAlert.isEmpty()) return emptyMap()
            val seqs = snapshot?.let { s -> uncounted(state, s).map { it.seq }.toSet() }.orEmpty()
            val shown = pending.filter { it.seq !in seqs }.groupingBy { it.kind }.eachCount()
            return state.owedAlert.mapValues { (kind, n) -> n - (shown[kind] ?: 0) }.filterValues { it > 0 }
        }

        /** [owed] less what an alert named ([named]). */
        fun subtract(owed: Map<EventKind, Int>, named: Map<EventKind, Int>): Map<EventKind, Int> =
            owed.mapValues { (kind, n) -> n - (named[kind] ?: 0) }.filterValues { it > 0 }

        /** The alert times still inside the window at [now], at most the cap. */
        fun window(times: List<Long>, now: Long): List<Long> =
            times.filter { now - it < Config.REPORT_ALERT_WINDOW_MILLIS }.takeLast(Config.REPORT_MAX_ALERTS)

        /** [state] with the clock rule applied at [now] (see the class comment). Pure. */
        fun normalized(state: ReportState, now: Long): ReportState {
            val ahead = now + Config.REPORT_CLOCK_TOLERANCE_MILLIS
            val longestWait = maxOf(
                Config.REPORT_BACKOFF_MILLIS.last() +
                    (Config.REPORT_BACKOFF_MILLIS.last() * Config.REPORT_BACKOFF_JITTER)
                        .toLong(),
                Config.REPORT_RETRY_AFTER_MAX_MILLIS,
            )
            return state.copy(
                lastAliveAt = if (state.lastAliveAt > ahead) 0 else state.lastAliveAt,
                lastAlertAt = if (state.lastAlertAt > ahead) now else state.lastAlertAt,
                alertTimes = state.alertTimes.map { if (it > ahead) now else it },
                deviationAttemptAt = if (state.deviationAttemptAt > ahead) now else state.deviationAttemptAt,
                nextRetryAt = minOf(state.nextRetryAt, now + longestWait),
            )
        }

        /** True if a document sent only for changed deviations may be attempted at [now] (the spacing). Pure. */
        fun deviationSpacingOver(state: ReportState, now: Long): Boolean = state.deviationAttemptAt == 0L ||
            now - state.deviationAttemptAt >= Config.REPORT_DEVIATION_SPACING_MILLIS

        /** What is due at [now]. Pure; [state] already [normalized]. */
        fun plan(state: ReportState, snapshot: EventLog.Snapshot?, now: Long, boot: Int?): Plan {
            val pending = snapshot?.let { state.alertMark.newIn(it.events, it.lastSeq) }
                ?.filter(ImportantEvents::isImportant).orEmpty()
            val earlier = earlier(state, snapshot, pending)
            var alertNow = false
            var bypass = false
            var wait: Long? = null
            if (pending.isNotEmpty() || earlier.isNotEmpty()) {
                val times = window(state.alertTimes, now)
                val newest = maxOf(
                    pending.maxOfOrNull { it.wallMillis } ?: 0L,
                    if (earlier.isEmpty()) 0L else state.owedAlertAt,
                )
                // An event dated after now (the clock was set back since) does not wait: it could hold the alert for ever.
                val coalesce = if (newest > now) {
                    0L
                } else {
                    (newest + Config.REPORT_COALESCE_MILLIS - now).coerceIn(0, Config.REPORT_COALESCE_MILLIS)
                }
                val cooldown = if (state.lastAlertAt == 0L) {
                    0L
                } else {
                    (state.lastAlertAt + Config.REPORT_ALERT_COOLDOWN_MILLIS - now)
                        .coerceIn(0, Config.REPORT_ALERT_COOLDOWN_MILLIS)
                }
                val mayPass = boot != null && state.bypassBoot != boot.toLong() &&
                    (
                        pending.any { it.kind in ImportantEvents.URGENT_KINDS } ||
                            earlier.keys.any { it in ImportantEvents.URGENT_KINDS }
                        )
                when {
                    times.size >= Config.REPORT_MAX_ALERTS ->
                        wait = (times.min() + Config.REPORT_ALERT_WINDOW_MILLIS - now).coerceAtLeast(0)
                    coalesce > 0 -> wait = coalesce
                    cooldown > 0 && !mayPass -> wait = cooldown
                    else -> {
                        alertNow = true
                        bypass = cooldown > 0
                    }
                }
            }
            val alive = state.lastAliveAt == 0L || now - state.lastAliveAt >= Config.REPORT_ALIVE_PERIOD_MILLIS
            return Plan(
                if (alertNow) pending else emptyList(),
                if (alertNow) earlier else emptyMap(),
                alertNow,
                bypass,
                alive,
                state.documentOwed,
                wait,
            )
        }
    }
}
