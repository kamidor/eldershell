package dev.eldershell.app.report

import dev.eldershell.app.Config
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.PolicyState
import dev.eldershell.app.report.ReportOutcome.Jobs
import dev.eldershell.app.report.ReportOutcome.Kind
import dev.eldershell.app.report.ReportSchedule.Applied
import dev.eldershell.app.work.RunControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ReportScheduleTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    /** Like JobScheduler: one pending job per id; scheduling replaces it. */
    private class FakeJobs : ReportJobs {
        var periodic: PeriodicJob? = null

        @Volatile var urgent: Pair<Long, Boolean>? = null
        var periodicSchedules = 0
        val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        var broken = false

        override fun periodic(): PeriodicJob? {
            check(!broken)
            return periodic
        }

        override fun schedulePeriodic(unmetered: Boolean) {
            check(!broken)
            periodicSchedules++
            calls += "periodic:$unmetered"
            periodic = PeriodicJob(unmetered, current = true)
        }

        override fun scheduleUrgent(delayMillis: Long, unmetered: Boolean) {
            check(!broken)
            calls += "urgent:$delayMillis"
            urgent = delayMillis to unmetered
        }

        override fun cancelUrgent() {
            check(!broken)
            calls += "cancelUrgent"
            urgent = null
        }

        override fun cancelPeriodic() {
            check(!broken)
            calls += "cancelPeriodic"
            periodic = null
        }
    }

    private val jobs = FakeJobs()
    private var onlyUnmetered: Boolean? = true
    private val schedule = ReportSchedule(jobs, { onlyUnmetered })

    private fun keep(next: Long?, kind: Kind = Kind.NOTHING_DUE) = ReportOutcome(kind, next)

    @Test
    fun keepSchedulesThePeriodicJobOnceAndTheOneShotAfterItsDelay() {
        assertEquals(Applied.APPLIED, schedule.apply(keep(60_000), schedule.revision()))
        assertEquals(PeriodicJob(true, true), jobs.periodic)
        assertEquals(60_000L to true, jobs.urgent)
        schedule.apply(keep(null), schedule.revision())
        schedule.apply(keep(120_000), schedule.revision())
        // The period is not restarted by later outcomes.
        assertEquals(1, jobs.periodicSchedules)
        assertEquals(120_000L to true, jobs.urgent)
    }

    @Test
    fun nullCancelsTheOneShotOnly() {
        schedule.apply(keep(60_000), schedule.revision())
        schedule.apply(keep(null), schedule.revision())
        assertNull(jobs.urgent)
        assertTrue(jobs.periodic != null)
    }

    @Test
    fun thePeriodicJobFollowsOnlyOverWifiAndKeepsItsNetworkWhileTheSettingIsUnreadable() {
        onlyUnmetered = false
        schedule.apply(keep(null), schedule.revision())
        assertEquals(false, jobs.periodic?.unmetered)
        onlyUnmetered = null
        schedule.apply(keep(60_000), schedule.revision())
        assertEquals(1, jobs.periodicSchedules)
        assertEquals(60_000L to false, jobs.urgent)
        onlyUnmetered = true
        schedule.apply(keep(null), schedule.revision())
        assertEquals(2, jobs.periodicSchedules)
        assertEquals(true, jobs.periodic?.unmetered)
        // An old definition (another period, say) is replaced too.
        jobs.periodic = PeriodicJob(true, current = false)
        schedule.apply(keep(null), schedule.revision())
        assertEquals(3, jobs.periodicSchedules)
    }

    @Test
    fun withoutAPendingJobAnUnreadableSettingMeansUnmetered() {
        onlyUnmetered = null
        schedule.apply(keep(null), schedule.revision())
        assertEquals(true, jobs.periodic?.unmetered)
    }

    @Test
    fun cancelCancelsBothAndLeaveTouchesNothing() {
        schedule.apply(keep(60_000), schedule.revision())
        jobs.calls.clear()
        schedule.apply(ReportOutcome(Kind.SETTINGS_UNREADABLE, null, Jobs.LEAVE), schedule.revision())
        schedule.apply(ReportOutcome(Kind.SUPERSEDED, 60_000, Jobs.LEAVE), schedule.revision())
        assertEquals(emptyList<String>(), jobs.calls)
        schedule.apply(ReportOutcome(Kind.OFF, null, Jobs.CANCEL), schedule.revision())
        assertNull(jobs.periodic)
        assertNull(jobs.urgent)
    }

    @Test
    fun aStaleCheckCannotCancelOrReplaceANewerOneShot() {
        val older = schedule.revision()
        val newer = schedule.revision()
        assertEquals(Applied.APPLIED, schedule.apply(keep(0, Kind.SENT), newer))
        assertEquals(Applied.STALE, schedule.apply(keep(null), older))
        assertEquals(Applied.STALE, schedule.apply(keep(3_600_000), older))
        assertEquals(Applied.STALE, schedule.apply(ReportOutcome(Kind.OFF, null, Jobs.CANCEL), older))
        assertEquals(0L to true, jobs.urgent)
    }

    @Test
    fun aStaleOffCannotUndoANewerOn() {
        val off = schedule.revision()
        val on = schedule.revision()
        schedule.apply(keep(null), on)
        assertEquals(Applied.STALE, schedule.apply(ReportOutcome(Kind.OFF, null, Jobs.CANCEL), off))
        assertTrue(jobs.periodic != null)
    }

    @Test
    fun aLeaveDoesNotOutrankAnOlderOutcome() {
        val older = schedule.revision()
        schedule.apply(ReportOutcome(Kind.SETTINGS_UNREADABLE, null, Jobs.LEAVE), schedule.revision())
        assertEquals(Applied.APPLIED, schedule.apply(keep(60_000), older))
        assertEquals(60_000L to true, jobs.urgent)
    }

    @Test
    fun busyDoesNotOutrankTheActiveRunsOutcome() {
        val activeRun = schedule.revision()
        val busyRun = schedule.revision()
        schedule.apply(keep(Config.REPORT_BUSY_RECHECK_MILLIS, Kind.BUSY), busyRun)
        assertEquals(Config.REPORT_BUSY_RECHECK_MILLIS to true, jobs.urgent)
        // The active run ends later with what it found: that counts, not the busy recheck.
        assertEquals(Applied.APPLIED, schedule.apply(keep(null, Kind.SENT), activeRun))
        assertNull(jobs.urgent)
    }

    @Test
    fun theOneShotIsNeverSoonerThanTheFloorExceptACheckSaysDueNow() {
        schedule.apply(keep(0, Kind.SENT), schedule.revision())
        assertEquals(0L, jobs.urgent?.first)
        schedule.apply(keep(5), schedule.revision())
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, jobs.urgent?.first)
        // A run never asks for 0; if one did, it would still wait the floor.
        val ticket = schedule.startRun(ReportSchedule.PERIODIC_JOB_ID)
        schedule.endRun(ticket)
        schedule.apply(keep(0, Kind.SENT), schedule.revision(), ticket)
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, jobs.urgent?.first)
    }

    @Test
    fun anAbandonedRunsLateOutcomeChangesNothingEvenAsTheNewest() {
        val ticket = schedule.startRun(ReportSchedule.URGENT_JOB_ID)
        val revision = schedule.revision()
        schedule.abandon(ticket)
        assertFalse(schedule.endRun(ticket))
        jobs.calls.clear()
        assertEquals(Applied.STALE, schedule.apply(keep(60_000), revision, ticket))
        assertEquals(Applied.STALE, schedule.apply(ReportOutcome(Kind.OFF, null, Jobs.CANCEL), revision, ticket))
        assertEquals(emptyList<String>(), jobs.calls)
    }

    @Test
    fun aCheckNeverTouchesTheOneShotWhileItRunsAndAsksAgainAfterwards() {
        val ticket = schedule.startRun(ReportSchedule.URGENT_JOB_ID)
        val runRevision = schedule.revision()
        jobs.calls.clear()
        assertEquals(Applied.DEFERRED, schedule.apply(keep(0, Kind.SENT), schedule.revision()))
        assertEquals(Applied.DEFERRED, schedule.apply(keep(null), schedule.revision()))
        assertTrue(jobs.calls.none { it.startsWith("urgent") || it == "cancelUrgent" })
        // The run ends: its own outcome still applies, and a check follows.
        assertTrue(schedule.endRun(ticket))
        assertEquals(Applied.APPLIED, schedule.apply(keep(60_000), runRevision, ticket))
        assertEquals(60_000L to true, jobs.urgent)
        // Switching off stops a running job on purpose.
        val other = schedule.startRun(ReportSchedule.URGENT_JOB_ID)
        assertEquals(Applied.APPLIED, schedule.apply(ReportOutcome(Kind.OFF, null, Jobs.CANCEL), schedule.revision()))
        assertNull(jobs.urgent)
        schedule.endRun(other)
    }

    @Test
    fun aRunningPeriodicJobIsNotRescheduledUnderItself() {
        schedule.apply(keep(null), schedule.revision())
        val ticket = schedule.startRun(ReportSchedule.PERIODIC_JOB_ID)
        onlyUnmetered = false
        assertEquals(Applied.DEFERRED, schedule.apply(keep(null), schedule.revision()))
        assertEquals(1, jobs.periodicSchedules)
        assertTrue(schedule.endRun(ticket))
        schedule.apply(keep(null), schedule.revision())
        assertEquals(false, jobs.periodic?.unmetered)
    }

    @Test
    fun aBrokenSchedulerNeverThrows() {
        jobs.broken = true
        schedule.apply(keep(60_000), schedule.revision())
        schedule.apply(ReportOutcome(Kind.OFF, null, Jobs.CANCEL), schedule.revision())
    }

    @Test
    fun checksAreCoalescedAndAStuckOneIsReplaced() {
        var now = 0L
        val started = mutableListOf<Long>()
        val queue = CheckQueue(start = { started += it; true }, clock = { now }, stuckMillis = 1_000)
        queue.request()
        queue.request()
        queue.request()
        assertEquals(listOf(1L), started)
        // Asked again while it ran: once more on the same worker, then done.
        assertTrue(queue.finished(1))
        assertFalse(queue.finished(1))
        queue.request()
        assertEquals(listOf(1L, 2L), started)
        now = 1_000
        queue.request()
        assertEquals(listOf(1L, 2L, 3L), started)
        // The stuck one's late end does nothing.
        assertFalse(queue.finished(2))
        assertFalse(queue.finished(3))
        queue.request()
        assertEquals(4, started.size)
    }

    @Test
    fun aRefusedCheckDoesNotBlockTheNext() {
        var accept = false
        var starts = 0
        val queue = CheckQueue(start = {
            starts++
            accept
        }, clock = { 0L })
        queue.request()
        accept = true
        queue.request()
        assertEquals(2, starts)
    }

    @Test
    fun onlyImportantKindsOutsideTheCrashPathAskForACheck() {
        for (kind in EventKind.entries) {
            assertEquals(kind.name, kind in ImportantEvents.KINDS, ReportHooks.checkAfterEvent(kind, crashing = false))
            assertFalse(ReportHooks.checkAfterEvent(kind, crashing = true))
        }
        assertFalse(ReportHooks.checkAfterEvent(EventKind.CALL_VOLUME_FAILED, crashing = false))
        assertTrue(ReportHooks.checkAfterEvent(EventKind.ESCAPE_STARTED, crashing = false))
    }

    @Test
    fun theStrictEscapeProbeTellsUnreadableFromOff() {
        val store = FakeStore()
        val state = PolicyState(store, FakeClock(0, 1), 60_000)
        assertEquals(false, state.escapedOrUnknown())
        store.values["crash_escaped"] = 1L
        assertEquals(true, state.escapedOrUnknown())
        store.unavailable = true
        assertNull(state.escapedOrUnknown())
        // The forgiving read says "not escaped" here.
        assertFalse(state.isEscaped())
        store.unavailable = false
        store.values["crash_escaped"] = "1"
        assertNull(state.escapedOrUnknown())
        // Read, not removed.
        assertEquals("1", store.values["crash_escaped"])
    }

    @Test
    fun aRunGivenUpHoldsTheOneShotBackForTheFloorEvenWhenStoppedAgain() {
        var now = 1_000_000L
        val schedule = ReportSchedule(jobs, { onlyUnmetered }, clock = { now })
        var lastStop = 0L
        fun stop() {
            val ticket = schedule.startRun(ReportSchedule.URGENT_JOB_ID)
            schedule.abandon(ticket)
            schedule.endRun(ticket)
            lastStop = now
        }

        // The one-shot as scheduled at [now], never sooner than the floor after the last stop.
        fun checkDueNow(): Long {
            schedule.apply(keep(0, Kind.SENT), schedule.revision())
            val delay = jobs.urgent!!.first
            assertTrue("one-shot $delay ms after a stop", now + delay >= lastStop + Config.REPORT_MIN_DELAY_MILLIS)
            return delay
        }
        stop()
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, checkDueNow())
        // A second check a little later does not replace it with "now".
        now += 10_000
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS - 10_000, checkDueNow())
        stop()
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, checkDueNow())
        now += 1_000
        stop()
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, checkDueNow())
        // A stop never shortens the wait of an earlier one (a clock that went back).
        val later = lastStop
        now -= 5_000
        stop()
        lastStop = later
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS + 5_000, checkDueNow())
        // Once the floor has passed, "due now" is now again.
        now = later + Config.REPORT_MIN_DELAY_MILLIS
        assertEquals(0L, checkDueNow())
    }

    @Test
    fun theMainThreadsBookkeepingNeverWaitsForAnApply() {
        val pool = Executors.newCachedThreadPool()
        try {
            for (point in listOf("setting", "periodic", "urgent")) {
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                fun gate(at: String) {
                    if (at != point) return
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                val blocking = object : ReportJobs by FakeJobs() {
                    override fun periodic(): PeriodicJob? {
                        gate("periodic")
                        return null
                    }

                    override fun scheduleUrgent(delayMillis: Long, unmetered: Boolean) = gate("urgent")
                }
                val schedule = ReportSchedule(blocking, {
                    gate("setting")
                    true
                })
                val applying = pool.submit { schedule.apply(keep(60_000), schedule.revision()) }
                try {
                    assertTrue(point, entered.await(5, TimeUnit.SECONDS))
                    // Job start, stop and timer on the main thread: done at once while the apply is blocked.
                    pool.submit {
                        val ticket = schedule.startRun(ReportSchedule.URGENT_JOB_ID)
                        schedule.abandon(ticket)
                        schedule.endRun(ticket)
                        schedule.revision()
                    }.get(1, TimeUnit.SECONDS)
                } finally {
                    release.countDown()
                }
                applying.get(5, TimeUnit.SECONDS)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private val finishes = AtomicInteger()
    private val checksAsked = AtomicInteger()
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun jobRun(
        schedule: ReportSchedule = this.schedule,
        launch: (suspend CoroutineScope.() -> Unit) -> Job = { testScope.launch(block = it) },
        run: suspend () -> ReportOutcome = { keep(60_000, Kind.SENT) },
        postMain: (Runnable) -> Boolean = {
            it.run()
            true
        },
        postTimer: (Runnable) -> Unit = {},
        barrierMillis: Long = 5_000,
    ) = ReportJobRun(
        schedule = schedule,
        jobId = ReportSchedule.URGENT_JOB_ID,
        finish = {
            finishes.incrementAndGet()
            jobs.calls += "finish"
        },
        run = run,
        launch = launch,
        postMain = postMain,
        postTimer = postTimer,
        removeTimer = {},
        requestCheck = { checksAsked.incrementAndGet() },
        info = {},
        warn = {},
        barrierMillis = barrierMillis,
    )

    private fun waitUntil(condition: () -> Boolean): Boolean {
        repeat(500) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    @Test
    fun aStoppedRunIsGivenUpBeforeItsCoroutineSeesTheCancel() {
        val schedule = ReportSchedule(jobs, { onlyUnmetered }, clock = { 0L })
        val control = RunControl()
        // Unconfined: the cancel resumes the run at once, inside the stop.
        jobRun(
            schedule = schedule,
            launch = { block -> CoroutineScope(Dispatchers.Unconfined).launch(block = block) },
            run = { awaitCancellation() },
        ).start(control)
        control.cancel()
        assertEquals(0, finishes.get())
        assertEquals(1, checksAsked.get())
        assertTrue(schedule.idle())
        // The check that follows holds the one-shot back for the floor.
        schedule.apply(keep(0, Kind.SENT), schedule.revision())
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, jobs.urgent?.first)
    }

    @Test
    fun aRunThatCannotBeLaunchedGivesItsTicketUpAndFinishesOnce() {
        jobRun(launch = { throw OutOfMemoryError("no thread") }).start(RunControl())
        assertEquals(1, finishes.get())
        assertEquals(1, checksAsked.get())
        assertTrue(schedule.idle())
        // The one-shot is not blocked by a leaked ticket.
        assertEquals(Applied.APPLIED, schedule.apply(keep(60_000), schedule.revision()))
        assertEquals(60_000L to true, jobs.urgent)
    }

    @Test
    fun aTimerThatCannotBePostedCancelsTheRunAndFinishesOnce() {
        var job: Job? = null
        val control = RunControl()
        jobRun(
            launch = { block -> testScope.launch(block = block).also { if (job == null) job = it } },
            run = { awaitCancellation() },
            postTimer = { throw IllegalStateException("looper gone") },
        ).start(control)
        assertTrue(waitUntil { job?.isCompleted == true })
        assertTrue(job!!.isCancelled)
        assertEquals(1, finishes.get())
        assertTrue(waitUntil { schedule.idle() && checksAsked.get() == 1 })
        control.cancel()
        Thread.sleep(50)
        assertEquals(1, finishes.get())
        assertEquals(emptyList<String>(), jobs.calls.filter { it != "finish" })
    }

    @Test
    fun theOutcomeWaitsUntilTheMainThreadPassedTheFinish() {
        val posted = mutableListOf<Runnable>()
        val control = RunControl()
        jobRun(postMain = { synchronized(posted) { posted.add(it) } }).start(control)
        assertTrue(waitUntil { synchronized(posted) { posted.isNotEmpty() } })
        assertEquals(1, finishes.get())
        // A stop now changes nothing: the job is finished, the outcome still to come.
        control.cancel()
        Thread.sleep(100)
        assertNull(jobs.urgent)
        assertFalse(schedule.idle())
        synchronized(posted) { posted.single() }.run()
        assertTrue(waitUntil { jobs.urgent != null })
        assertEquals(listOf("finish", "urgent:60000"), jobs.calls.filter { it == "finish" || it.startsWith("urgent") })
        assertTrue(waitUntil { schedule.idle() })
        assertEquals(1, finishes.get())
    }

    @Test
    fun aStuckMainThreadHoldsTheOutcomeBackOnlyForTheBound() {
        val started = System.nanoTime()
        jobRun(postMain = { true }, barrierMillis = 300).start(RunControl())
        // Held: the finish is called at once, the outcome waits.
        assertTrue(waitUntil { finishes.get() == 1 })
        Thread.sleep(150)
        assertNull(jobs.urgent)
        assertFalse(schedule.idle())
        // Released after the bound, not much later.
        assertTrue(waitUntil { jobs.urgent != null })
        val waited = (System.nanoTime() - started) / 1_000_000
        assertTrue("released after $waited ms", waited in 300L..2_000L)
        assertEquals(60_000L to true, jobs.urgent)
        assertEquals(1, finishes.get())
    }

    @Test
    fun theTimerGivesTheRunUpAndItsLateOutcomeChangesNothing() {
        val schedule = ReportSchedule(jobs, { onlyUnmetered }, clock = { 0L })
        val timers = mutableListOf<Runnable>()
        val posted = mutableListOf<Runnable>()
        val late = CountDownLatch(1)
        var job: Job? = null
        jobRun(
            schedule = schedule,
            launch = { block -> testScope.launch(block = block).also { if (job == null) job = it } },
            // A send that ignores the cancel and returns late.
            run = {
                late.await(5, TimeUnit.SECONDS)
                keep(60_000, Kind.SENT)
            },
            postMain = { synchronized(posted) { posted.add(it) } },
            postTimer = { timers += it },
        ).start(RunControl())
        timers.single().run()
        assertEquals(1, finishes.get())
        assertTrue(job!!.isCancelled)
        // The ticket ends and the check follows only once the main thread passed the finish.
        assertTrue(waitUntil { synchronized(posted) { posted.isNotEmpty() } })
        Thread.sleep(50)
        assertFalse(schedule.idle())
        assertEquals(0, checksAsked.get())
        synchronized(posted) { posted.removeAt(0) }.run()
        assertTrue(waitUntil { schedule.idle() && checksAsked.get() == 1 })
        late.countDown()
        assertTrue(waitUntil { job.isCompleted })
        Thread.sleep(50)
        assertEquals(1, finishes.get())
        assertEquals(1, checksAsked.get())
        assertEquals(listOf("finish"), jobs.calls)
        // The check that follows holds the one-shot back for the floor.
        schedule.apply(keep(0, Kind.SENT), schedule.revision())
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, jobs.urgent?.first)
    }

    @Test
    fun aOneShotStartingBeforeTheFloorFinishesAtOnceWithoutSending() {
        var now = 1_000_000L
        val schedule = ReportSchedule(jobs, { onlyUnmetered }, clock = { now })
        val stopped = schedule.startRun(ReportSchedule.URGENT_JOB_ID)
        schedule.abandon(stopped)
        schedule.endRun(stopped)
        now += 10_000
        val posted = mutableListOf<Runnable>()
        var ran = false
        jobRun(schedule = schedule, run = {
            ran = true
            keep(60_000, Kind.SENT)
        }, postMain = { synchronized(posted) { posted.add(it) } }).start(RunControl())
        assertEquals(1, finishes.get())
        assertTrue(waitUntil { synchronized(posted) { posted.isNotEmpty() } })
        assertEquals(0, checksAsked.get())
        synchronized(posted) { posted.single() }.run()
        assertTrue(waitUntil { schedule.idle() && checksAsked.get() == 1 })
        assertFalse(ran)
        // The check that follows schedules it for when the floor has passed.
        schedule.apply(keep(0, Kind.SENT), schedule.revision())
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS - 10_000, jobs.urgent?.first)
        // Once it has passed, the one-shot runs.
        now += Config.REPORT_MIN_DELAY_MILLIS
        jobRun(schedule = schedule, run = {
            ran = true
            keep(60_000, Kind.SENT)
        }).start(RunControl())
        assertTrue(waitUntil { ran && schedule.idle() })
    }

    @Test
    fun aDecisionTakenBeforeAStopStillHoldsTheOneShotBackForTheFloor() {
        val inner = FakeJobs()
        val paused = object : ReportJobs by inner {
            // The one-shot starts and is stopped while this check schedules the periodic job.
            override fun schedulePeriodic(unmetered: Boolean) {
                inner.schedulePeriodic(unmetered)
                val ticket = scheduleRef.startRun(ReportSchedule.URGENT_JOB_ID)
                scheduleRef.abandon(ticket)
                scheduleRef.endRun(ticket)
            }
        }
        val schedule = ReportSchedule(paused, { onlyUnmetered }, clock = { 0L }).also { scheduleRef = it }
        assertEquals(Applied.APPLIED, schedule.apply(keep(0, Kind.SENT), schedule.revision()))
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, inner.urgent?.first)
    }

    private lateinit var scheduleRef: ReportSchedule

    @Test
    fun aRefusedJobIsRetriedWithBackOffUntilItIsSetUp() {
        val retries = mutableListOf<Pair<Long, Runnable>>()
        var outcome = keep(60_000, Kind.SENT)
        var checks = 0
        lateinit var schedule: ReportSchedule
        schedule = ReportSchedule(
            jobs,
            { onlyUnmetered },
            postRetry = { delay, retry -> retries.add(delay to retry).posted() },
            // The retry's check, as ReportWork's: its outcome applied.
            requestCheck = {
                checks++
                schedule.apply(outcome, schedule.revision())
            },
        )
        val steps = Config.REPORT_SCHEDULE_RETRY_MILLIS
        jobs.broken = true
        assertEquals(Applied.FAILED, schedule.apply(outcome, schedule.revision()))
        assertEquals(listOf(steps[0]), retries.map { it.first })
        // One retry waits at a time.
        assertEquals(Applied.FAILED, schedule.apply(outcome, schedule.revision()))
        assertEquals(1, retries.size)
        // Still refused at each retry: the next step, then the last one again and again.
        for (i in 1..steps.size + 1) {
            retries.removeAt(0).second.run()
            assertEquals(steps[minOf(i, steps.size - 1)], retries.single().first)
        }
        // A check that leaves the jobs alone keeps the retry owed.
        assertEquals(
            Applied.APPLIED,
            schedule.apply(ReportOutcome(Kind.SETTINGS_UNREADABLE, null, Jobs.LEAVE), schedule.revision()),
        )
        assertEquals(1, retries.size)
        // The scheduler recovers: the next retry sets both jobs up, with no other hook, and the retries end.
        jobs.broken = false
        retries.removeAt(0).second.run()
        assertEquals(1, jobs.periodicSchedules)
        assertEquals(60_000L to true, jobs.urgent)
        // The next step was armed before that check; the success ended it: its callback does nothing.
        assertEquals(1, retries.size)
        val checksBefore = checks
        retries.removeAt(0).second.run()
        assertEquals(checksBefore, checks)
        assertTrue(retries.isEmpty())
        // A new refusal starts from the first step again.
        jobs.broken = true
        schedule.apply(outcome, schedule.revision())
        assertEquals(steps[0], retries.single().first)
        // Switched off: the retry's check cancels and the retries end.
        outcome = ReportOutcome(Kind.OFF, null, Jobs.CANCEL)
        retries.removeAt(0).second.run()
        // As above: the step armed before the check is ended by the switch-off.
        retries.removeAt(0).second.run()
        assertEquals(checksBefore + 1, checks)
        assertTrue(retries.isEmpty())
        assertEquals(
            Applied.APPLIED,
            schedule.apply(ReportOutcome(Kind.SETTINGS_UNREADABLE, null, Jobs.LEAVE), schedule.revision()),
        )
        assertTrue(retries.isEmpty())
    }

    @Test
    fun aRefusedRetryPostIsTriedAgainAtTheNextFailure() {
        var accept = false
        var posts = 0
        val schedule = ReportSchedule(jobs, { onlyUnmetered }, postRetry = { _, _ ->
            posts++
            accept.posted()
        })
        jobs.broken = true
        assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
        accept = true
        assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
        assertEquals(2, posts)
    }

    /**
     * The alarm was accepted and never comes. The same retry on the fallback acts; the alarm that
     * comes late after all does nothing (one generation, one check).
     */
    @Test
    fun aDroppedAlarmIsCoveredByTheFallbackAndOnlyOneCallbackActs() {
        val alarms = mutableListOf<Runnable>()
        val fallbacks = mutableListOf<Pair<Long, Runnable>>()
        var checks = 0
        val schedule = ReportSchedule(
            jobs,
            { onlyUnmetered },
            postRetry = { _, retry -> alarms.add(retry).posted() },
            postFallback = { delay, retry -> fallbacks.add(delay to retry).posted() },
            requestCheck = { checks++ },
        )
        jobs.broken = true
        assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
        assertEquals(1, alarms.size)
        assertEquals(Config.REPORT_SCHEDULE_RETRY_MILLIS[0], fallbacks.single().first)
        // The alarm is dropped: the fallback asks for the check.
        fallbacks.removeAt(0).second.run()
        assertEquals(1, checks)
        alarms.removeAt(0).run()
        assertEquals(1, checks)
        // Both armed again for the next step.
        assertEquals(1, alarms.size)
        assertEquals(Config.REPORT_SCHEDULE_RETRY_MILLIS[1], fallbacks.single().first)
        // Only the fallback refused: the alarm alone still carries the retry.
        val alone = ReportSchedule(
            jobs,
            { onlyUnmetered },
            postRetry = { _, retry -> alarms.add(retry).posted() },
            postFallback = { _, _ -> error("refused") },
        )
        assertEquals(Applied.FAILED, alone.apply(keep(60_000), alone.revision()))
        assertEquals(2, alarms.size)
    }

    /**
     * The retry's check ends before it reaches apply (the unlocked state unreadable, a failure).
     * The retry obligation stays: the next step is already armed, and so on, until an apply sets the jobs up.
     */
    @Test
    fun aCheckThatEndsBeforeApplyKeepsTheRetries() {
        val retries = mutableListOf<Pair<Long, Runnable>>()
        var checks = 0
        val schedule = ReportSchedule(
            jobs,
            { onlyUnmetered },
            postRetry = { delay, retry -> retries.add(delay to retry).posted() },
            requestCheck = { checks++ },
        )
        val steps = Config.REPORT_SCHEDULE_RETRY_MILLIS
        jobs.broken = true
        assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
        for (i in 1..steps.size + 1) {
            retries.removeAt(0).second.run()
            assertEquals(i, checks)
            assertEquals(steps[minOf(i, steps.size - 1)], retries.single().first)
        }
        // An apply that sets the jobs up ends them; the callback still pending does nothing.
        jobs.broken = false
        assertEquals(Applied.APPLIED, schedule.apply(keep(60_000), schedule.revision()))
        retries.removeAt(0).second.run()
        assertEquals(steps.size + 1, checks)
        assertTrue(retries.isEmpty())
    }

    /** An accepted post with a cancel that does nothing; false: refused. */
    private fun Boolean.posted(): (() -> Unit)? = if (this) ({}) else null

    /** Refuses both jobs (JobScheduler refused); cancelling works. */
    private class RefusingJobs : ReportJobs {
        val cancels = AtomicInteger()

        override fun periodic(): PeriodicJob? = null

        override fun schedulePeriodic(unmetered: Boolean) = error("refused")

        override fun scheduleUrgent(delayMillis: Long, unmetered: Boolean) = error("refused")

        override fun cancelUrgent() {
            cancels.incrementAndGet()
        }

        override fun cancelPeriodic() {
            cancels.incrementAndGet()
        }
    }

    /**
     * The retry follows the newer of two outcomes (both jobs refused), in both orders.
     *
     * Older switch-off, newer refusal: [ReportSchedule]'s `afterDecision` hook applies the newer refusal in full after
     * the older one's decision and before it is carried out. Every retry decision must hold the jobs lock
     * (`atRetryDecision` hook). The older one's posts are carried out only after that: it cancels the retry posted
     * before both and leaves the newer refusal's retry standing.
     *
     * Older refusal, newer switch-off: [ReportSchedule]'s `afterDecision` hook applies the newer outcome in full after
     * the older one's decision and before it is carried out (posting, cancelling): the older post is cancelled at once.
     */
    @Test
    fun anOlderOutcomeNeverUndoesTheRetryDecisionOfANewerOne() {
        val off = ReportOutcome(Kind.OFF, null, Jobs.CANCEL)
        run {
            val refusing = RefusingJobs()
            val posts = mutableListOf<Runnable>()
            var checks = 0
            var between: (() -> Unit)? = null
            // Whether each retry decision held the jobs lock, as the decision itself sees it.
            val decidedUnderJobsLock = mutableListOf<Boolean>()
            lateinit var schedule: ReportSchedule
            schedule = ReportSchedule(
                refusing,
                { true },
                postRetry = { _, retry ->
                    posts.add(retry)
                    ({ posts.remove(retry) })
                },
                requestCheck = { checks++ },
                afterDecision = { between?.also { between = null }?.invoke() },
                atRetryDecision = { jobsLock -> decidedUnderJobsLock += Thread.holdsLock(jobsLock) },
            )
            // A retry posted before both: the switch-off has a post to cancel.
            assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
            val first = posts.single()
            val older = schedule.revision()
            val newer = schedule.revision()
            between = { assertEquals(Applied.FAILED, schedule.apply(keep(60_000), newer)) }
            assertEquals(Applied.APPLIED, schedule.apply(off, older))
            assertNull(between)
            // Every outcome decided its retry under the jobs lock (the first refusal, the older and the newer one).
            assertEquals(listOf(true, true, true), decidedUnderJobsLock)
            // The switch-off cancelled the earlier post only; the newer refusal's retry stands and acts.
            assertEquals(1, posts.size)
            assertTrue(first !in posts)
            posts.removeAt(0).run()
            assertEquals(1, checks)
            assertEquals(2, refusing.cancels.get())
        }
        run {
            val refusing = RefusingJobs()
            val posts = mutableListOf<Runnable>()
            var checks = 0
            var between: (() -> Unit)? = null
            lateinit var schedule: ReportSchedule
            schedule = ReportSchedule(
                refusing,
                { true },
                postRetry = { _, retry ->
                    posts.add(retry)
                    ({ posts.remove(retry) })
                },
                requestCheck = { checks++ },
                afterDecision = { between?.also { between = null }?.invoke() },
            )
            val older = schedule.revision()
            val newer = schedule.revision()
            between = { assertEquals(Applied.APPLIED, schedule.apply(off, newer)) }
            assertEquals(Applied.FAILED, schedule.apply(keep(60_000), older))
            // Switched off after it: no retry is left posted, and none acts.
            assertTrue(posts.isEmpty())
            assertEquals(0, checks)
            assertEquals(2, refusing.cancels.get())
        }
    }

    /**
     * The posts of an ended generation are cancelled (set up, switched off) and so is the other
     * post once one has acted, so refusals and successes in turn leave no growing number of callbacks behind.
     */
    @Test
    fun obsoleteRetryPostsAreCancelled() {
        val alarms = mutableListOf<Runnable>()
        val handler = mutableListOf<Runnable>()
        var checks = 0
        val schedule = ReportSchedule(
            jobs,
            { onlyUnmetered },
            postRetry = { _, retry ->
                alarms.add(retry)
                ({ alarms.remove(retry) })
            },
            postFallback = { _, retry ->
                handler.add(retry)
                ({ handler.remove(retry) })
            },
            requestCheck = { checks++ },
        )
        repeat(10) {
            jobs.broken = true
            assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
            assertEquals(1 to 1, alarms.size to handler.size)
            jobs.broken = false
            val outcome = if (it % 2 == 0) keep(60_000) else ReportOutcome(Kind.OFF, null, Jobs.CANCEL)
            assertEquals(Applied.APPLIED, schedule.apply(outcome, schedule.revision()))
            assertEquals(0 to 0, alarms.size to handler.size)
        }
        jobs.broken = true
        assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
        // The handler acts: the alarm of its generation goes, the next step is posted both ways.
        handler.removeAt(0).run()
        assertEquals(1 to 1, alarms.size to handler.size)
        // The alarm acts: the same the other way round.
        alarms.removeAt(0).run()
        assertEquals(1 to 1, alarms.size to handler.size)
        assertEquals(2, checks)
    }

    /**
     * The winning callback (main thread) only hands over to a report worker; the cancel of the
     * other post (an alarm: Binder), the next post and the check happen there.
     */
    @Test
    fun aRetryCallbackHandsOverToTheWorker() {
        val alarms = mutableListOf<Runnable>()
        val handler = mutableListOf<Runnable>()
        val handed = mutableListOf<Runnable>()
        var checks = 0
        val schedule = ReportSchedule(
            jobs,
            { onlyUnmetered },
            postRetry = { _, retry ->
                alarms.add(retry)
                ({ alarms.remove(retry) })
            },
            postFallback = { _, retry ->
                handler.add(retry)
                ({ handler.remove(retry) })
            },
            requestCheck = { checks++ },
            handOff = { handed.add(it) },
        )
        jobs.broken = true
        assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
        val alarm = alarms.single()
        handler.removeAt(0).run()
        assertEquals(listOf(alarm), alarms)
        assertEquals(0, checks)
        // The late alarm of the same generation does nothing.
        alarm.run()
        assertEquals(1, handed.size)
        handed.removeAt(0).run()
        assertEquals(1 to 1, alarms.size to handler.size)
        assertTrue(alarm !in alarms)
        assertEquals(1, checks)
        // Hand-over refused (the worker pool throws, as in production): nothing escapes the callback, the check is
        // still asked for and the retry stays owed; the next step cancels the other post, which never ran.
        val refused = ReportSchedule(
            jobs,
            { onlyUnmetered },
            postRetry = { _, retry ->
                alarms.add(retry)
                ({ alarms.remove(retry) })
            },
            postFallback = { _, retry ->
                handler.add(retry)
                ({ handler.remove(retry) })
            },
            requestCheck = { checks++ },
            handOff = { throw RejectedExecutionException("full") },
        )
        alarms.clear()
        handler.clear()
        assertEquals(Applied.FAILED, refused.apply(keep(60_000), refused.revision()))
        val sibling = alarms.single()
        handler.removeAt(0).run()
        assertEquals(2, checks)
        assertEquals(listOf(sibling), alarms)
        assertEquals(
            Applied.APPLIED,
            refused.apply(ReportOutcome(Kind.SETTINGS_UNREADABLE, null, Jobs.LEAVE), refused.revision()),
        )
        assertEquals(1 to 1, alarms.size to handler.size)
        assertTrue(sibling !in alarms)
    }

    /**
     * A refused hand-over leaves its generation's other post. The next step, armed by an apply or by
     * a retry's worker, cancels it, once: no entry of the ended generation is left behind.
     */
    @Test
    fun aRefusedHandOverLeavesNoStalePostWhenTheRetryIsArmedAgain() {
        val alarms = mutableListOf<Runnable>()
        val handler = mutableListOf<Runnable>()
        val alarmCancels = mutableMapOf<Runnable, Int>()
        val handed = mutableListOf<Runnable>()
        var refuse = true
        val schedule = ReportSchedule(
            jobs,
            { onlyUnmetered },
            postRetry = { _, retry ->
                alarms.add(retry)
                (
                    {
                        alarms.remove(retry)
                        alarmCancels.merge(retry, 1, Int::plus)
                    }
                    )
            },
            postFallback = { _, retry ->
                handler.add(retry)
                ({ handler.remove(retry) })
            },
            handOff = { !refuse && handed.add(it) },
        )
        val leave = ReportOutcome(Kind.SETTINGS_UNREADABLE, null, Jobs.LEAVE)
        jobs.broken = true
        assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
        val first = alarms.single()
        handler.removeAt(0).run()
        assertEquals(listOf(first), alarms)
        // Armed again by an apply: the alarm that never ran goes.
        assertEquals(Applied.APPLIED, schedule.apply(leave, schedule.revision()))
        assertEquals(1 to 1, alarms.size to handler.size)
        assertTrue(first !in alarms)
        assertEquals(1, alarmCancels[first])
        // Handed over but not yet run; meanwhile an apply arms the next step, whose hand-over is refused.
        refuse = false
        handler.removeAt(0).run()
        assertEquals(Applied.APPLIED, schedule.apply(leave, schedule.revision()))
        val refusedOne = alarms.single()
        refuse = true
        handler.removeAt(0).run()
        assertEquals(listOf(refusedOne), alarms)
        // The worker of the earlier hand-over arms the next step: the refused generation's alarm goes.
        handed.removeAt(0).run()
        assertEquals(1 to 1, alarms.size to handler.size)
        assertTrue(refusedOne !in alarms)
        // Set up: only the waiting generation's posts go; the ended ones were cancelled once and are not kept.
        jobs.broken = false
        assertEquals(Applied.APPLIED, schedule.apply(keep(60_000), schedule.revision()))
        assertEquals(0 to 0, alarms.size to handler.size)
        assertTrue(alarmCancels.values.all { it == 1 })
        assertEquals(4, alarmCancels.size)
    }

    /**
     * Both posts refused. One line says so, the retry stays owed, and the next check of any
     * origin (here one that leaves the jobs alone) arms it again.
     */
    @Test
    fun aRetryRefusedBothWaysIsArmedByTheNextCheck() {
        var accept = false
        val posts = mutableListOf<Runnable>()
        val logs = mutableListOf<String>()
        val poster: (Long, Runnable) -> (() -> Unit)? = { _, retry ->
            if (accept) {
                posts.add(retry)
                ({ posts.remove(retry) })
            } else {
                null
            }
        }
        val schedule = ReportSchedule(
            jobs,
            { onlyUnmetered },
            log = { logs += it },
            postRetry = poster,
            postFallback = poster,
        )
        jobs.broken = true
        assertEquals(Applied.FAILED, schedule.apply(keep(60_000), schedule.revision()))
        assertTrue(posts.isEmpty())
        assertEquals(1, logs.count { it == "report: retry not posted" })
        accept = true
        assertEquals(
            Applied.APPLIED,
            schedule.apply(ReportOutcome(Kind.SETTINGS_UNREADABLE, null, Jobs.LEAVE), schedule.revision()),
        )
        assertEquals(2, posts.size)
    }
}
