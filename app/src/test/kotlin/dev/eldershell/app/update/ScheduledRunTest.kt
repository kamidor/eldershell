package dev.eldershell.app.update

import dev.eldershell.app.Config
import dev.eldershell.app.work.RunControl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ScheduledRunTest {
    private val quiet = Config.UPDATE_CALL_QUIET_MINUTES.toLong()

    @After
    fun reset() {
        CallQuiet.resetForTest()
    }

    /**
     * A process the hourly job starts at night watches calls only from then on. Each tick is a new process (state
     * reset); every tick must still reach the install, not end blocked by the quiet time it has not yet seen pass.
     */
    @Test
    fun aProcessStartedByTheJobInstallsWithinTheSameJob() {
        var now = 0L
        repeat(3) { tick ->
            CallQuiet.resetForTest()
            now = (tick + 1) * 3_600_000L
            CallQuiet.listening(0, now)
            val outcomes = mutableListOf<UpdateOutcome>()
            var finished = 0
            val gate = open()
            ScheduledRun(
                runOnce = {
                    val minutes = CallQuiet.minutesSinceCall(now)
                    val reason = UpdateGate.evaluate(
                        gate.copy(minutesSinceCall = minutes, callSeen = CallQuiet.callSeen()),
                        1000,
                        manual = false,
                    )
                    val o = if (reason == null) {
                        UpdateOutcome(UpdateOutcome.Kind.COMMITTED, "3")
                    } else {
                        UpdateOutcome(UpdateOutcome.Kind.BLOCKED, reason)
                    }
                    outcomes += o
                    o
                },
                minutesSinceCall = { CallQuiet.minutesSinceCall(now) },
                schedule = { delay, block ->
                    now += delay
                    block()
                    val drop = { false }
                    drop
                },
                finish = { finished++ },
            ).start(RunControl())
            assertEquals(UpdateGate.CALL_UNKNOWN, outcomes.first().reason)
            assertEquals(UpdateOutcome.Kind.COMMITTED, outcomes.last().kind)
            assertEquals(2, outcomes.size)
            assertEquals(1, finished)
        }
    }

    @Test
    fun onlyTheQuietTimeIsRetriedOnceAndNeverAfterAStop() {
        val blocked = UpdateOutcome(UpdateOutcome.Kind.BLOCKED, "call_recent")
        assertEquals((quiet - 2) * 60_000 + ScheduledRun.MARGIN_MILLIS, ScheduledRun.retryDelayMillis(blocked, 2, 0))
        assertNull(ScheduledRun.retryDelayMillis(blocked, 2, ScheduledRun.MAX_RETRIES))
        assertNull(ScheduledRun.retryDelayMillis(blocked, null, 0))
        assertNull(ScheduledRun.retryDelayMillis(UpdateOutcome(UpdateOutcome.Kind.BLOCKED, "screen_on"), 2, 0))
        assertNull(ScheduledRun.retryDelayMillis(UpdateOutcome(UpdateOutcome.Kind.NOTHING), 2, 0))
        val control = RunControl()
        var runs = 0
        var scheduled = 0
        var finished = 0
        ScheduledRun(
            runOnce = {
                runs++
                control.cancel()
                blocked
            },
            minutesSinceCall = { 1 },
            schedule = { _, _ ->
                scheduled++
                val drop = { true }
                drop
            },
            finish = { finished++ },
        ).start(control)
        assertEquals(listOf(1, 0, 1), listOf(runs, scheduled, finished))
        // A failing run still finishes the job.
        finished = 0
        ScheduledRun({ error("boom") }, { 1 }, { _, _ -> { true } }, { finished++ }).start(RunControl())
        assertEquals(1, finished)
    }

    @Test
    fun aStopDuringTheWaitDropsTheRepetitionAndEndsTheJobOnce() {
        // The job stopped while the repetition waits on the timer.
        val blocked = UpdateOutcome(UpdateOutcome.Kind.BLOCKED, "call_recent")
        val control = RunControl()
        var pending: (() -> Unit)? = null
        var runs = 0
        var finished = 0
        ScheduledRun(
            runOnce = {
                runs++
                blocked
            },
            minutesSinceCall = { 1 },
            schedule = { _, block ->
                pending = block
                val drop = {
                    val had = pending != null
                    pending = null
                    had
                }
                drop
            },
            finish = { finished++ },
        ).start(control)
        assertEquals(listOf(1, 0), listOf(runs, finished))
        control.cancel()
        assertNull(pending)
        assertEquals(listOf(1, 1), listOf(runs, finished))
        // The repetition already started when the stop comes: it finishes the job itself, once.
        val second = RunControl()
        var block: (() -> Unit)? = null
        finished = 0
        ScheduledRun(
            runOnce = { c ->
                if (block != null) c.cancel()
                blocked
            },
            minutesSinceCall = { 1 },
            schedule = { _, b ->
                block = b
                val drop = { false }
                drop
            },
            finish = { finished++ },
        ).start(second)
        block!!.invoke()
        assertEquals(1, finished)
        second.cancel()
        assertEquals(1, finished)
    }

    @Test
    fun aStepThatStartsAfterTheStopRunsNothing() {
        // The start queued behind other work, or the repetition already on its way.
        var runs = 0
        var finished = 0
        val stopped = RunControl().apply { cancel() }
        ScheduledRun({ runs++; UpdateOutcome(UpdateOutcome.Kind.NOTHING) }, { 1 }, { _, _ -> { true } }, { finished++ })
            .start(stopped)
        assertEquals(listOf(0, 1), listOf(runs, finished))
        // Stopped after the repetition left the timer (it cannot be dropped any more): it runs nothing.
        val control = RunControl()
        var block: (() -> Unit)? = null
        finished = 0
        ScheduledRun(
            runOnce = {
                runs++
                UpdateOutcome(UpdateOutcome.Kind.BLOCKED, "call_recent")
            },
            minutesSinceCall = { 1 },
            schedule = { _, b ->
                block = b
                val drop = { false }
                drop
            },
            finish = { finished++ },
        ).start(control)
        control.cancel()
        block!!.invoke()
        assertEquals(listOf(1, 1), listOf(runs, finished))
    }

    @Test
    fun theJobsStepsHonourTheStop() {
        val stopped = RunControl().apply { cancel() }
        var calls = 0
        val cancelled = UpdateOutcome(UpdateOutcome.Kind.BLOCKED, Updater.CANCELLED)
        assertEquals(cancelled, ScheduledRun.escapeEndOnce(stopped) { calls++; null })
        assertEquals(cancelled, ScheduledRun.updateOnce(stopped, { calls++ }) { calls++; cancelled })
        assertEquals(0, calls)
        val open = RunControl()
        assertEquals(UpdateOutcome(UpdateOutcome.Kind.NOTHING), ScheduledRun.escapeEndOnce(open) { null })
        assertEquals(
            UpdateOutcome(UpdateOutcome.Kind.BLOCKED, "screen_on"),
            ScheduledRun.escapeEndOnce(open) { "screen_on" },
        )
        val order = mutableListOf<String>()
        val done = UpdateOutcome(UpdateOutcome.Kind.NOTHING)
        assertEquals(done, ScheduledRun.updateOnce(open, { order += "escape" }) { order += "update"; done })
        assertEquals(listOf("escape", "update"), order)
    }

    @Test(timeout = 30_000)
    fun aBlockedStepOfOneJobNeverHoldsUpTheOther() {
        // The update job's step waits for the updater (a download) on the timer; the
        // escape-end job's step must still run meanwhile. Here the first step waits until the second has run.
        val timer = ScheduledRun.timer()
        try {
            val secondRan = CountDownLatch(1)
            val bothFinished = CountDownLatch(2)
            var firstSawSecond = false
            fun run(body: () -> Unit) = ScheduledRun(
                runOnce = {
                    body()
                    UpdateOutcome(UpdateOutcome.Kind.NOTHING)
                },
                minutesSinceCall = { null },
                schedule = { delay, block ->
                    val f = timer.schedule(block, delay, TimeUnit.MILLISECONDS)
                    val drop = { f.cancel(false) }
                    drop
                },
                finish = { bothFinished.countDown() },
            )
            val first = run { firstSawSecond = secondRan.await(5, TimeUnit.SECONDS) }
            val second = run { secondRan.countDown() }
            timer.execute { first.start(RunControl()) }
            timer.execute { second.start(RunControl()) }
            assertTrue(bothFinished.await(20, TimeUnit.SECONDS))
            assertTrue(firstSawSecond)
        } finally {
            timer.shutdownNow()
        }
    }

    private fun open() = GateInputs(
        deviceOwner = true,
        escaped = false,
        maintenance = false,
        userUnlocked = true,
        callActive = false,
        minutesSinceCall = null,
        freeBytes = 1L shl 33,
        batteryPercent = 90,
        charging = true,
        minutesSinceBoot = 600,
        localMinuteOfDay = 3 * 60,
        window = NightWindow(2, 5),
        screenOn = false,
    )
}
