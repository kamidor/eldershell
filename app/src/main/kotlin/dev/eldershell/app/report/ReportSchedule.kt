package dev.eldershell.app.report

import dev.eldershell.app.Config
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.work.RunControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** The pending periodic report job: its network ([unmetered]; null: unknown) and whether it has today's definition. */
data class PeriodicJob(val unmetered: Boolean?, val current: Boolean)

/**
 * The two report jobs as the scheduler sees them: the periodic one (3703) and the one-shot (3704), both waiting for a
 * network ([unmetered]: an unmetered one). Calls may throw; [ReportSchedule] catches.
 */
interface ReportJobs {
    fun periodic(): PeriodicJob?
    fun schedulePeriodic(unmetered: Boolean)
    fun scheduleUrgent(delayMillis: Long, unmetered: Boolean)
    fun cancelUrgent()
    fun cancelPeriodic()
}

/**
 * Applies the [ReportOutcome]s of the runner to the report jobs, in one place and one at a time. Plain Kotlin.
 *
 * - Revision: every `check()` and `run()` takes a [revision] when it starts. An outcome that decides the one-shot
 *   job (or cancels both) is applied only if no outcome of a later revision was applied before it; a stale one changes
 *   nothing ([Applied.STALE]: the caller asks for a fresh `check()` when it was a run's). [ReportOutcome.Kind.BUSY]
 *   and [ReportOutcome.Jobs.LEAVE] never raise the applied revision: they know nothing about the active run.
 * - Tickets: a job's run holds a [Ticket] from its start ([startRun]) to its end ([endRun]). An abandoned ticket
 *   (the job's own timer, the job stopped) applies nothing, also when its revision is the newest.
 * - A job that runs now is never touched by another outcome: Android would stop it. Such a change is left out
 *   ([Applied.DEFERRED]) and a `check()` is asked for when that run ends ([endRun] returns true). Cancelling both
 *   (switch off) stops a running job on purpose.
 * - The periodic job is scheduled only when none is pending or its definition or network differs, so its period is
 *   not restarted by every hook. "Only over Wi-Fi" unreadable keeps the pending job's network (a new one: unmetered).
 * - The one-shot waits [ReportOutcome.nextRunMillis], never less than [Config.REPORT_MIN_DELAY_MILLIS], except a
 *   `check()`'s 0 ("due now"), which is scheduled with no delay (the job runs it, never the caller); null cancels it.
 *   After a run was given up ([abandon]) the one-shot runs no sooner than [Config.REPORT_MIN_DELAY_MILLIS] after
 *   that ([clock], monotonic), "due now" included, so a job stopped again and again cannot loop faster. The floor is
 *   read again right before the one-shot is scheduled, and a one-shot that starts before it has passed does not run
 *   ([floorRemaining], [ReportJobRun]). It lives in memory only and is not carried over a process restart (decided:
 *   a new process starts with no floor).
 * - Failures: a scheduling call that throws (JobScheduler refused or failed) makes [apply] return [Applied.FAILED]
 *   and asks for a check after a back-off ([Config.REPORT_SCHEDULE_RETRY_MILLIS]; one retry waits at a time). Each
 *   retry is handed to both [postRetry] and [postFallback] (an alarm may be dropped); it carries a generation, and
 *   only the first of its callbacks acts. That callback hands over to a report worker ([handOff]), which cancels the
 *   other post and arms the next step before it asks for the check, so the retries also go on when the check ends
 *   before it reaches [apply]. They go on until an outcome's jobs were set up without a failure or the reports are
 *   off ([ReportOutcome.Jobs.CANCEL]); that ends the generation (its posts are cancelled, a callback still pending
 *   does nothing) and the back-off starts from its first step again. Whether an outcome arms, keeps or ends the
 *   retries is decided in the same [jobsLock] section that applied its jobs, so an older outcome never undoes the
 *   decision of a newer one; only posting and cancelling come after it. A retry refused both ways stays owed: the
 *   next check of any origin arms it again. A refused hand-over together with a refused check leaves the retry to the
 *   next check of any origin; in production only an out-of-memory condition refuses.
 *
 * Locks: [lock] guards the in-memory state only (revisions, tickets, the floor, the retries) and is a leaf: nothing
 * else is taken, nothing is called out under it. [jobsLock] is held by [apply] alone, on a report worker, around its
 * [ReportJobs] calls (Binder), and takes [lock] only for short decisions; the order is always [jobsLock] then [lock].
 * "Only over Wi-Fi" (storage) is read before either. So the main thread ([startRun], [abandon], [endRun] from the
 * job's start, stop and timer, a retry's callback) waits at most for such a decision, never for a file, a
 * JobScheduler or an alarm call. Its price: a
 * job can start or be given up between a decision and the [ReportJobs] call that follows it, as it could already
 * between Android starting the job and [startRun]. An outcome that passed its ticket test before its run was given
 * up is still applied; the check that follows every give-up decides again.
 *
 * Never throws.
 */
class ReportSchedule(
    private val jobs: ReportJobs,
    /** The setting "Only over Wi-Fi"; null: unreadable. */
    private val onlyUnmetered: () -> Boolean?,
    private val log: (String) -> Unit = {},
    /** Monotonic milliseconds. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Runs the [Runnable] after the given milliseconds (a retry after a failure); its cancel, null: refused. */
    private val postRetry: (Long, Runnable) -> (() -> Unit)? = { _, _ -> null },
    /** Runs the same retry a second, independent way (in case [postRetry]'s is dropped); as [postRetry]. */
    private val postFallback: (Long, Runnable) -> (() -> Unit)? = { _, _ -> null },
    /** Asks for a `check()` (the retry). */
    private val requestCheck: () -> Unit = {},
    /** Runs the [Runnable] on a report worker (a retry's callback hands over); false: refused. */
    private val handOff: (Runnable) -> Boolean = { it.run(); true },
    /**
     * Tests: runs in [apply] after [jobsLock] is released, between the retry decision and carrying it out (posting
     * and cancelling): the window in which a newer outcome may be applied and decided before an older one's posts.
     */
    private val afterDecision: () -> Unit = {},
    /** Tests: runs at the start of `decideRetry()` and receives the jobs lock that [apply] must hold. */
    private val atRetryDecision: (jobsLock: Any) -> Unit = {},
) {
    enum class Applied { APPLIED, STALE, DEFERRED, FAILED }

    /** One job's run. [abandoned] is set under the scheduler's state lock only. */
    class Ticket internal constructor(val jobId: Int) {
        @Volatile var abandoned = false
            internal set
    }

    private val lock = Any()
    private val jobsLock = Any()
    private var issued = 0L
    private var applied = 0L
    private val running = mutableMapOf<Int, Ticket>()
    private var checkAfterRun = false

    /** No one-shot before this ([clock]); null: no run was given up. */
    private var floorUntil: Long? = null

    /** Retries posted since the last success; > 0: the jobs are owed a successful apply. */
    private var retries = 0

    /** The generation of the retry that waits; null: none. Only a callback of this generation acts. */
    private var waitingRetry: Long? = null
    private var retryGeneration = 0L

    /** The cancels of the posts of a retry generation; removed when it ends or one of its callbacks acts. */
    private val retryPosts = mutableMapOf<Long, List<() -> Unit>>()

    /** A new revision, taken when a `check()` or `run()` starts. */
    fun revision(): Long = synchronized(lock) { ++issued }

    /** The job [jobId] started; its outcome is applied with the returned ticket. */
    fun startRun(jobId: Int): Ticket = synchronized(lock) { Ticket(jobId).also { running[jobId] = it } }

    /**
     * The job of [ticket] ended (finished, stopped or given up): other outcomes may change it again. True if a
     * `check()` should follow because a change was left out while it ran.
     */
    fun endRun(ticket: Ticket): Boolean = synchronized(lock) {
        if (running[ticket.jobId] === ticket) running.remove(ticket.jobId)
        if (running.isEmpty() && checkAfterRun) {
            checkAfterRun = false
            true
        } else {
            false
        }
    }

    /**
     * [ticket]'s run is given up: its outcome, whenever it comes, changes nothing, and the one-shot waits at least
     * [Config.REPORT_MIN_DELAY_MILLIS] from now (a later give-up never shortens an earlier wait).
     */
    fun abandon(ticket: Ticket) {
        val until = clock() + Config.REPORT_MIN_DELAY_MILLIS
        synchronized(lock) {
            ticket.abandoned = true
            floorUntil = floorUntil?.let { maxOf(it, until) } ?: until
        }
    }

    /** Milliseconds until the floor has passed; 0: none (no run was given up, or long enough ago). */
    fun floorRemaining(): Long = synchronized(lock) { floorLeft() }

    // Under [lock].
    private fun floorLeft(): Long = floorUntil?.let { it - clock() }?.coerceAtLeast(0L) ?: 0L

    /** No job's run holds a ticket (tests). */
    internal fun idle(): Boolean = synchronized(lock) { running.isEmpty() }

    /** Applies [outcome] of the run or check that took [revision]; [ticket]: the job's run, null for a `check()`. */
    fun apply(outcome: ReportOutcome, revision: Long, ticket: Ticket? = null): Applied {
        // Storage before any lock: the main thread may wait for the state lock, never for a file.
        val setting = try {
            Result.success(if (outcome.jobs == ReportOutcome.Jobs.KEEP) onlyUnmetered() else null)
        } catch (t: Throwable) {
            Result.failure(t)
        }
        var step: RetryStep? = null
        val result = synchronized(jobsLock) {
            val applied = try {
                applyLocked(outcome, revision, ticket, setting.getOrThrow())
            } catch (t: Throwable) {
                log("report: schedule not applied (${t.javaClass.simpleName})")
                Applied.FAILED
            }
            // Decided before the next outcome can be applied: an older outcome never undoes a newer one's retry.
            step = try {
                decideRetry(applied, outcome)
            } catch (t: Throwable) {
                log("report: retry not decided (${t.javaClass.simpleName})")
                null
            }
            applied
        }
        try {
            afterDecision()
            step?.let(::carryOut)
        } catch (t: Throwable) {
            log("report: retry not decided (${t.javaClass.simpleName})")
        }
        return result
    }

    /** What [apply] or a retry's callback decided under the locks; carried out after them ([carryOut]). */
    private class RetryStep(val cancel: List<() -> Unit>, val generation: Long?, val delay: Long)

    // Under [jobsLock].
    private fun decideRetry(result: Applied, outcome: ReportOutcome): RetryStep? {
        atRetryDecision(jobsLock)
        return synchronized(lock) {
            val touched = result != Applied.STALE && outcome.jobs != ReportOutcome.Jobs.LEAVE
            when {
                result == Applied.FAILED -> nextRetry(failed = true)
                // Set up or switched off: the retries end, a callback still pending does nothing and its posts go.
                touched -> {
                    retries = 0
                    waitingRetry = null
                    val posted = retryPosts.values.flatten()
                    retryPosts.clear()
                    RetryStep(posted, null, 0L).takeIf { posted.isNotEmpty() }
                }
                // Nothing set up (stale or left alone): a retry still owed goes on.
                else -> nextRetry(failed = false)
            }
        }
    }

    // Under [lock]. The next back-off step, unless one already waits; [failed] false: only if a retry is owed. None
    // waits, so every generation left in [retryPosts] has ended (its hand-over refused, say): its posts go.
    private fun nextRetry(failed: Boolean): RetryStep? {
        if (waitingRetry != null || (!failed && retries == 0)) return null
        val steps = Config.REPORT_SCHEDULE_RETRY_MILLIS
        val ended = retryPosts.values.flatten()
        retryPosts.clear()
        val generation = ++retryGeneration
        waitingRetry = generation
        return RetryStep(ended, generation, steps[minOf(retries, steps.size - 1)]).also { retries++ }
    }

    /**
     * Outside the locks, on a report worker: cancels the posts of ended generations, then posts the reserved one. A
     * generation that ended meanwhile gets its posts cancelled at once; refused both ways, its obligation stays
     * ([retries]) and the next check of any origin arms again.
     */
    private fun carryOut(step: RetryStep) {
        cancelAll(step.cancel)
        val generation = step.generation ?: return
        val retry = Runnable { retryDue(generation) }
        // Both, always: an accepted alarm may still never come.
        val posted = listOfNotNull(post(postRetry, step.delay, retry), post(postFallback, step.delay, retry))
        val stale = synchronized(lock) {
            when {
                posted.isEmpty() -> {
                    if (waitingRetry == generation) waitingRetry = null
                    null
                }
                waitingRetry == generation -> {
                    retryPosts[generation] = posted
                    null
                }
                else -> posted
            }
        }
        if (posted.isEmpty()) log("report: retry not posted")
        stale?.let(::cancelAll)
    }

    private fun post(poster: (Long, Runnable) -> (() -> Unit)?, delay: Long, retry: Runnable): (() -> Unit)? = try {
        poster(delay, retry)
    } catch (t: Throwable) {
        null
    }

    private fun cancelAll(cancels: List<() -> Unit>) {
        for (cancel in cancels) {
            try {
                cancel()
            } catch (t: Throwable) {
                // Its callback finds its generation ended and does nothing.
            }
        }
    }

    /**
     * A callback of the retry [generation] (main thread): only the first one of a generation still waiting acts, and
     * it only hands over to a report worker ([handOff]; no Binder call here). There the other post is cancelled and
     * the next step armed before the check is asked for, so the retries go on if that check ends before [apply] (an
     * unreadable state, a failure); an [apply] that sets the jobs up or cancels them ends them. Refused hand-over:
     * the obligation stays ([retries]), the check is still asked for, and the other post goes when the next step is
     * armed.
     */
    private fun retryDue(generation: Long) {
        synchronized(lock) {
            if (waitingRetry != generation) return
            waitingRetry = null
        }
        val handed = try {
            handOff { retryOnWorker(generation) }
        } catch (t: Throwable) {
            false
        }
        if (!handed) {
            log("report: retry not handed over")
            try {
                requestCheck()
            } catch (t: Throwable) {
                log("report: retry check failed (${t.javaClass.simpleName})")
            }
        }
    }

    private fun retryOnWorker(generation: Long) {
        try {
            val step = synchronized(lock) {
                val acted = retryPosts.remove(generation).orEmpty()
                val next = nextRetry(failed = false)
                RetryStep(acted + next?.cancel.orEmpty(), next?.generation, next?.delay ?: 0L)
            }
            carryOut(step)
        } catch (t: Throwable) {
            log("report: next retry not armed (${t.javaClass.simpleName})")
        }
        try {
            requestCheck()
        } catch (t: Throwable) {
            log("report: retry check failed (${t.javaClass.simpleName})")
        }
    }

    // Under [jobsLock]: the only writer of [applied], so a decision taken under [lock] holds until the next apply.
    private fun applyLocked(outcome: ReportOutcome, revision: Long, ticket: Ticket?, setting: Boolean?): Applied {
        val cancel = synchronized(lock) {
            if (ticket != null && ticket.abandoned) return Applied.STALE
            if (outcome.jobs == ReportOutcome.Jobs.LEAVE) return Applied.APPLIED
            if (revision < applied) return Applied.STALE
            (outcome.jobs == ReportOutcome.Jobs.CANCEL).also { if (it) applied = revision }
        }
        if (cancel) {
            safely("cancel urgent") { jobs.cancelUrgent() }
            safely("cancel periodic") { jobs.cancelPeriodic() }
            return Applied.APPLIED
        }
        val pending = safely("read periodic") { jobs.periodic() }
        val unmetered = setting ?: pending?.unmetered ?: true
        val periodicWanted = pending == null || !pending.current || pending.unmetered != unmetered
        val periodicFree: Boolean
        val urgentFree: Boolean
        synchronized(lock) {
            // The busy test and the flag in one step: an [endRun] in between would miss the flag.
            periodicFree = !busyByOther(PERIODIC_JOB_ID, ticket)
            urgentFree = !busyByOther(URGENT_JOB_ID, ticket)
            if (!urgentFree || (periodicWanted && !periodicFree)) checkAfterRun = true
            if (urgentFree && outcome.kind != ReportOutcome.Kind.BUSY) applied = revision
        }
        var failed = false
        if (periodicWanted && periodicFree) {
            failed = safely("schedule periodic") { jobs.schedulePeriodic(unmetered) } == null
        }
        if (!urgentFree) return if (failed) Applied.FAILED else Applied.DEFERRED
        val next = outcome.nextRunMillis
        if (next == null) {
            safely("cancel urgent") { jobs.cancelUrgent() }
        } else {
            val delay = if (ticket == null && next == 0L) 0L else next.coerceAtLeast(Config.REPORT_MIN_DELAY_MILLIS)
            // Decided again right before the call: the one-shot may have started or been given up meanwhile.
            val floor = synchronized(lock) {
                if (busyByOther(URGENT_JOB_ID, ticket)) {
                    checkAfterRun = true
                    null
                } else {
                    floorLeft()
                }
            } ?: return if (failed) Applied.FAILED else Applied.DEFERRED
            failed = safely("schedule urgent") { jobs.scheduleUrgent(maxOf(delay, floor), unmetered) } == null || failed
        }
        return when {
            failed -> Applied.FAILED
            periodicWanted && !periodicFree -> Applied.DEFERRED
            else -> Applied.APPLIED
        }
    }

    private fun busyByOther(jobId: Int, ticket: Ticket?): Boolean = running[jobId].let { it != null && it !== ticket }

    private inline fun <T> safely(what: String, block: () -> T): T? = try {
        block()
    } catch (t: Throwable) {
        log("report: $what failed (${t.javaClass.simpleName})")
        null
    }

    companion object {
        const val PERIODIC_JOB_ID = 3703
        const val URGENT_JOB_ID = 3704
    }
}

/**
 * One job's run ([ReportJobService]) from its start to its end. Plain Kotlin: the Android parts come in as functions.
 *
 * [run] runs in a coroutine started by [launch]; [finish] (`jobFinished`) is called exactly once, before the outcome
 * is applied (rescheduling a running job would stop it), and the outcome waits until the main thread has passed the
 * finish ([postMain], at most [barrierMillis]): `jobFinished` only posts it there. [start]'s control is cancelled when
 * the job is stopped: the coroutine is cancelled, the ticket abandoned and a check follows ([requestCheck]). The
 * timer ([postTimer]) gives the run up the same way. If anything fails after the ticket was taken, the same happens
 * at once. When the run is given up with a `jobFinished` (timer, failure after the start) the ticket ends and the check
 * follows only after the same barrier, in a coroutine of its own; a stopped job needs none (no `jobFinished`). The
 * one-shot ([ReportSchedule.URGENT_JOB_ID]) that starts before the floor has passed
 * ([ReportSchedule.floorRemaining]) does not run: it finishes at once and, after the barrier, the check that follows
 * schedules it again for when the floor has passed. Never throws.
 */
class ReportJobRun(
    private val schedule: ReportSchedule,
    private val jobId: Int,
    /** `jobFinished`; called once at most by this class. */
    private val finish: () -> Unit,
    private val run: suspend () -> ReportOutcome,
    private val launch: (suspend CoroutineScope.() -> Unit) -> Job,
    /** Posts to the main thread; false: refused. */
    private val postMain: (Runnable) -> Boolean,
    private val postTimer: (Runnable) -> Unit,
    private val removeTimer: (Runnable) -> Unit,
    private val requestCheck: () -> Unit,
    private val info: (String) -> Unit,
    private val warn: (String) -> Unit,
    private val barrierMillis: Long = Config.REPORT_FINISH_BARRIER_MILLIS,
) {
    private val done = AtomicBoolean(false)

    fun start(control: RunControl) {
        var ticket: ReportSchedule.Ticket? = null
        var job: Job? = null
        try {
            val taken = schedule.startRun(jobId).also { ticket = it }
            val held = if (jobId == ReportSchedule.URGENT_JOB_ID) schedule.floorRemaining() else 0L
            if (held > 0) {
                info("report: run $jobId held back by the floor ($held ms)")
                finishOnce(true)
                releaseAfterFinish(taken)
                return
            }
            val launched = launch { body(taken) }.also { job = it }
            val timer = Runnable {
                if (done.get()) return@Runnable
                warn("report: run $jobId given up after its time")
                // Abandoned before the cancel: a run that sees the cancel finds its ticket given up.
                giveUp(taken, call = true)
                launched.cancel()
            }
            postTimer(timer)
            launched.invokeOnCompletion {
                try {
                    removeTimer(timer)
                } catch (t: Throwable) {
                    // The timer finds the run done.
                }
            }
            control.whenCancelled {
                if (!done.get()) giveUp(taken, call = false)
                launched.cancel()
            }
        } catch (t: Throwable) {
            warn("report: run not started (${t.javaClass.simpleName})")
            // Abandoned before the cancel, so a run that sees the cancel applies nothing.
            val taken = ticket
            if (taken == null) {
                finishOnce(true)
            } else if (!done.get()) {
                giveUp(taken, call = true)
            }
            try {
                job?.cancel()
            } catch (ignored: Throwable) {
                // Its ticket is abandoned: whatever it returns changes nothing.
            }
        }
    }

    private suspend fun body(ticket: ReportSchedule.Ticket) {
        val revision = schedule.revision()
        val outcome = try {
            run()
        } catch (e: CancellationException) {
            null
        } catch (t: Throwable) {
            warn("report: run failed (${t.javaClass.simpleName})")
            null
        }
        if (ticket.abandoned) return
        finishOnce(true)
        // From here on a stop changes nothing: the job is finished, its ticket ends and its outcome is applied.
        withContext(NonCancellable) {
            passFinish()
            val recheck = schedule.endRun(ticket)
            val applied = outcome?.let { schedule.apply(it, revision, ticket) }
            info("report run $jobId: ${outcome?.kind} ${outcome?.reason} ${outcome?.nextRunMillis} $applied")
            if (outcome?.kind == ReportOutcome.Kind.STATE_UNREADABLE) warn("report: state unreadable")
            if (outcome == null || applied == ReportSchedule.Applied.STALE || recheck) requestCheck()
        }
    }

    // `jobFinished` posts the finish to the main thread; JobScheduler calls for the same job wait until it passed.
    private suspend fun passFinish() {
        val passed = CompletableDeferred<Unit>()
        val posted = try {
            postMain { passed.complete(Unit) }
        } catch (t: Throwable) {
            false
        }
        if (posted && withTimeoutOrNull(barrierMillis) { passed.await() } == null) {
            warn("report: run $jobId applied before the main thread passed its finish")
        }
    }

    private fun giveUp(ticket: ReportSchedule.Ticket, call: Boolean) {
        schedule.abandon(ticket)
        finishOnce(call)
        if (call) {
            releaseAfterFinish(ticket)
        } else {
            release(ticket)
        }
    }

    // The ticket ends and a check decides the next run (a run given up yields no outcome).
    private fun release(ticket: ReportSchedule.Ticket) {
        schedule.endRun(ticket)
        requestCheck()
    }

    // [release] once the main thread passed the `jobFinished` just called; at once if no coroutine can be started.
    private fun releaseAfterFinish(ticket: ReportSchedule.Ticket) {
        try {
            // Never cancelled: the job is not kept.
            val _ = launch {
                withContext(NonCancellable) {
                    passFinish()
                    release(ticket)
                }
            }
        } catch (t: Throwable) {
            release(ticket)
        }
    }

    private fun finishOnce(call: Boolean) {
        if (!done.compareAndSet(false, true)) return
        if (call) {
            try {
                finish()
            } catch (t: Throwable) {
                warn("report: job not finished (${t.javaClass.simpleName})")
            }
        }
    }
}

/**
 * Coalesces the hooks' requests for a `check()`: at most one runs, and one more is remembered while it runs. A check
 * that has run longer than [stuckMillis] no longer holds back a new one (its late end changes nothing here). Plain
 * Kotlin: [start] hands the check to a worker (false: refused), [clock] is monotonic.
 */
class CheckQueue(
    private val start: (generation: Long) -> Boolean,
    private val clock: () -> Long,
    private val stuckMillis: Long = Config.REPORT_CHECK_STUCK_MILLIS,
) {
    private val lock = Any()
    private var generation = 0L
    private var startedAt: Long? = null
    private var again = false

    /** Asks for a check. Never blocks beyond this monitor, never throws. */
    fun request() {
        val gen = synchronized(lock) {
            val since = startedAt
            if (since != null && clock() - since < stuckMillis) {
                again = true
                return
            }
            again = false
            startedAt = clock()
            ++generation
        }
        val started = try {
            start(gen)
        } catch (t: Throwable) {
            false
        }
        if (!started) synchronized(lock) { if (generation == gen) startedAt = null }
    }

    /** No check is running or asked for (tests). */
    internal fun idle(): Boolean = synchronized(lock) { startedAt == null }

    /**
     * The check of [gen] ended. True if the same worker should check once more now (asked for meanwhile); false when
     * done or replaced by a newer generation.
     */
    fun finished(gen: Long): Boolean = synchronized(lock) {
        if (gen != generation) return false
        if (again) {
            again = false
            startedAt = clock()
            true
        } else {
            startedAt = null
            false
        }
    }
}

/** Which recorded events ask the automatic report for a `check()`. Plain Kotlin. */
object ReportHooks {
    /**
     * True for an important kind ([ImportantEvents.KINDS]) outside the crash path: on it ([crashing]) nothing is
     * started; the next process's start check reads the log instead.
     */
    fun checkAfterEvent(kind: EventKind, crashing: Boolean): Boolean = !crashing && kind in ImportantEvents.KINDS
}
