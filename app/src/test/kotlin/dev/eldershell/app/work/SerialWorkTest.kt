package dev.eldershell.app.work

import dev.eldershell.app.awaitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SerialWorkTest {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } }
    private val work = SerialWork(executor)

    @After
    fun stop() {
        executor.shutdownNow()
    }

    @Test(timeout = 120_000)
    fun anAdminRunIsBusyInsteadOfQueuedBehindOtherWork() {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        work.submit {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        started.await()
        var ran = false
        try {
            assertEquals("busy", work.runNow(1_000, "busy") { ran = true; "ran" })
        } finally {
            release.countDown()
        }
        assertFalse(ran)
        // Also while work is only queued, not yet running.
        val gate = CountDownLatch(1)
        work.submit { gate.await(5, TimeUnit.SECONDS) }
        work.submit { }
        try {
            assertEquals("busy", work.runNow(1_000, "busy") { "ran" })
        } finally {
            gate.countDown()
        }
        waitIdle()
        assertEquals("ran", work.runNow(BOUND, "busy") { "ran" })
    }

    @Test(timeout = 120_000)
    fun leavingTheWaitCancelsTheRun() {
        // The admin left: the waiting thread is interrupted; the run sees its control cancelled.
        val sawCancel = CountDownLatch(1)
        val inBlock = CountDownLatch(1)
        val outcome = AtomicInteger(0)
        val waiter = Thread {
            try {
                work.runNow(BOUND, "busy") { control ->
                    inBlock.countDown()
                    awaitUntil(BOUND, "the run's control cancelled") { control.isCancelled() }
                    sawCancel.countDown()
                    "stopped"
                }
                outcome.set(1)
            } catch (e: InterruptedException) {
                // Reported once, by the exception; no flag left for the next task.
                outcome.set(if (Thread.currentThread().isInterrupted) 3 else 2)
            }
        }.apply { start() }
        inBlock.await()
        waiter.interrupt()
        waiter.join(BOUND)
        assertTrue(sawCancel.await(BOUND, TimeUnit.MILLISECONDS))
        assertEquals(2, outcome.get())
        // A timeout as well.
        waitIdle()
        val cancelled = AtomicBoolean(false)
        try {
            work.runNow(100, "busy") { control ->
                awaitUntil(BOUND, "the timed-out run's control cancelled") { control.isCancelled() }
                cancelled.set(true)
                "late"
            }
            fail("no timeout")
        } catch (e: TimeoutException) {
            // expected
        }
        waitIdle()
        assertTrue(cancelled.get())
        // Nothing stays counted: the next admin run is not busy.
        assertEquals("ran", work.runNow(BOUND, "busy") { "ran" })
    }

    @Test(timeout = 300_000)
    fun neverTwoAtOnce() {
        val running = AtomicInteger(0)
        val overlaps = AtomicInteger(0)
        fun body() {
            if (running.incrementAndGet() > 1) overlaps.incrementAndGet()
            Thread.yield()
            running.decrementAndGet()
        }
        val threads = (0 until 8).map { i ->
            Thread {
                repeat(300) {
                    if (i % 2 == 0) work.submit { body() } else work.runNow(BOUND, Unit) { body() }
                }
            }.apply { start() }
        }
        threads.forEach { it.join(4 * BOUND) }
        waitIdle()
        assertEquals(0, overlaps.get())
        assertEquals("ran", work.runNow(BOUND, "busy") { "ran" })
    }

    @Test
    fun aCancelledControlRunsNothingGuarded() {
        val control = RunControl()
        assertEquals(1, control.proceed { 1 })
        control.cancel()
        var ran = false
        assertEquals(null, control.proceed { ran = true })
        assertFalse(ran)
        assertTrue(RunControl { true }.isCancelled())
    }

    @Test
    fun aCancelDuringARunningBlockReturnsWithoutWaitingForIt() {
        // A job stop (main thread) must not wait for the install event and the session commit to finish.
        val control = RunControl()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelReturned = CountDownLatch(1)
        val result = AtomicReference<Int?>()
        val runner = Thread {
            result.set(
                control.proceed {
                    started.countDown()
                    // Far longer than the wait for the cancel below: only the release ends it in time.
                    release.await(4 * BOUND, TimeUnit.MILLISECONDS)
                    7
                },
            )
        }.apply {
            isDaemon = true
            start()
        }
        try {
            assertTrue(started.await(BOUND, TimeUnit.MILLISECONDS))
            Thread {
                control.cancel()
                cancelReturned.countDown()
            }.apply {
                isDaemon = true
                start()
            }
            assertTrue("cancel waited for the block", cancelReturned.await(CANCEL_BOUND, TimeUnit.MILLISECONDS))
            assertTrue(control.isCancelled())
        } finally {
            release.countDown()
        }
        runner.join(BOUND)
        // The block that started before the cancel ran to its end; nothing guarded starts after it.
        assertEquals(7, result.get())
        assertEquals(null, control.proceed { 8 })
    }

    @Test
    fun anExternalStopBeforeProceedSkipsTheBlock() {
        var stop = false
        val control = RunControl { stop }
        stop = true
        var ran = false
        assertEquals(null, control.proceed { ran = true })
        assertFalse(ran)
    }

    /** Until nothing is queued or running: a run is counted until just after its block returned. */
    private fun waitIdle() {
        repeat(1_000) {
            if (work.runNow(BOUND, false) { true }) return
            Thread.sleep(5)
        }
        fail("never idle")
    }

    @Test
    fun actionsRunOnceWhenTheRunIsGivenUp() {
        val control = RunControl()
        var runs = 0
        control.whenCancelled { runs++ }
        control.whenCancelled { error("one failing action does not stop the others") }
        control.whenCancelled { runs += 10 }
        assertEquals(0, runs)
        control.cancel()
        assertEquals(11, runs)
        control.cancel()
        assertEquals(11, runs)
        // Registered after the stop: at once.
        control.whenCancelled { runs += 100 }
        assertEquals(111, runs)
    }

    private companion object {
        /** A wait that only a broken run reaches, also on a loaded machine (other builds, emulators). */
        const val BOUND = 20_000L

        /** The wait for a cancel that must not wait for anything; a broken one waits for the block ([BOUND] and more). */
        const val CANCEL_BOUND = 5_000L
    }
}
