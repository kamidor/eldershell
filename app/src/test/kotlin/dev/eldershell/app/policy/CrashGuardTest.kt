package dev.eldershell.app.policy

import dev.eldershell.app.awaitUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashGuardTest {
    @Test
    fun recordKeepsOnlyRecentCrashes() {
        assertEquals(listOf(1_000L), CrashLoop.record(emptyList(), 1_000))
        assertEquals(listOf(1_000L, 50_000L), CrashLoop.record(listOf(1_000), 50_000))
        // Older than two minutes: dropped.
        assertEquals(listOf(200_000L), CrashLoop.record(listOf(1_000), 200_000))
        // Never more than the threshold.
        assertEquals(listOf(2L, 3L, 4L), CrashLoop.record(listOf(1, 2, 3), 4))
        // Timestamps from the future (other boot) are dropped.
        assertEquals(listOf(5_000L), CrashLoop.record(listOf(900_000), 5_000))
    }

    @Test
    fun escapeNeedsThreeCrashesInTheWindowEndingNow() {
        val now = 600_000L
        assertFalse(CrashLoop.isEscapeDue(listOf(580_000, 590_000), now))
        assertTrue(CrashLoop.isEscapeDue(listOf(570_000, 580_000, 590_000), now))
        assertTrue(CrashLoop.isEscapeDue(listOf(480_000, 540_000, 600_000), now))
        // The first one is 120 001 ms old: out.
        assertFalse(CrashLoop.isEscapeDue(listOf(479_999, 540_000, 600_000), now))
        // Three quick crashes long ago no longer count.
        assertFalse(CrashLoop.isEscapeDue(listOf(10_000, 20_000, 30_000), now))
        // "In the future" (stale data from another boot): do not count.
        assertFalse(CrashLoop.isEscapeDue(listOf(590_000, 700_000, 800_000), now))
    }

    @Test
    fun parseIgnoresGarbage() {
        assertEquals(listOf(1L, 3L), CrashLoop.parse("1,x,3,-4"))
        assertEquals(emptyList<Long>(), CrashLoop.parse(null))
        assertEquals(emptyList<Long>(), CrashLoop.parse(""))
        assertEquals("1,2", CrashLoop.format(listOf(1, 2)))
    }

    private val store = FakeStore()

    // About 10 minutes after boot, 5th boot.
    private val clock = FakeClock(elapsed = 600_000, boot = 5)

    /** Each crash is a new process, so a new guard. */
    private fun crash() = CrashGuard(store, clock, 5).recordCrash()
    private fun guard() = CrashGuard(store, clock, 5)

    @Test
    fun threeCrashesEscapeUntilCleared() {
        crash()
        clock.elapsed += 5_000
        crash()
        assertFalse(guard().isEscapeDue())
        clock.elapsed += 5_000
        crash()
        clock.elapsed += 2_000
        assertTrue(guard().isEscapeDue())
        // Read-only: still due until the escape went through and the history was cleared.
        assertTrue(guard().isEscapeDue())
        assertTrue(guard().clear())
        assertFalse(guard().isEscapeDue())
    }

    /**
     * Crashes of version N do not count against a freshly installed N+1 (neither at its
     * start nor with its own first crash); three crashes of N+1 itself escape just as fast.
     */
    @Test
    fun theCrashWindowBelongsToOneVersion() {
        fun crashOf(version: Long) = CrashGuard(store, clock, version).recordCrash()
        crashOf(5)
        clock.elapsed += 5_000
        crashOf(5)
        clock.elapsed += 5_000
        crashOf(5)
        assertTrue(CrashGuard(store, clock, 5).isEscapeDue())
        // Version 6 is installed within the window (the escape of 5 did not go through): its start does not escape.
        assertFalse(CrashGuard(store, clock, 6).isEscapeDue())
        clock.elapsed += 5_000
        crashOf(6)
        assertFalse(CrashGuard(store, clock, 6).isEscapeDue())
        assertEquals(6L, store.values["crash_version_code"])
        clock.elapsed += 5_000
        crashOf(6)
        assertFalse(CrashGuard(store, clock, 6).isEscapeDue())
        clock.elapsed += 5_000
        crashOf(6)
        assertTrue(CrashGuard(store, clock, 6).isEscapeDue())
        // A history stored by a build without the version never counts.
        assertTrue(CrashGuard(store, clock, 6).clear())
        store.values["crash_times_elapsed"] = "${clock.elapsed - 2_000},${clock.elapsed - 1_000},${clock.elapsed}"
        store.values["crash_boot_count"] = 5L
        assertFalse(CrashGuard(store, clock, 6).isEscapeDue())
    }

    @Test
    fun oneCrashPerProcess() {
        val guard = CrashGuard(store, clock, 5)
        repeat(3) {
            guard.recordCrash()
            clock.elapsed += 1_000
        }
        assertEquals("600000", store.values["crash_times_elapsed"])
        assertFalse(guard.isEscapeDue())
    }

    @Test
    fun timesAndBootAreWrittenTogether() {
        crash()
        assertEquals(1, store.batchWrites)
        assertEquals(5L, store.values["crash_boot_count"])
        store.failWrites = true
        crash()
        // Nothing half-written.
        assertEquals("600000", store.values["crash_times_elapsed"])
        assertEquals(5L, store.values["crash_boot_count"])
    }

    @Test
    fun escapeExpiresWithTime() {
        repeat(3) {
            crash()
            clock.elapsed += 1_000
        }
        assertTrue(guard().isEscapeDue())
        clock.elapsed += 2 * 60_000
        assertFalse(guard().isEscapeDue())
    }

    @Test
    fun slowCrashesDoNotEscape() {
        repeat(5) {
            crash()
            clock.elapsed += 70_000
        }
        assertFalse(guard().isEscapeDue())
    }

    @Test
    fun rebootStartsOver() {
        crash()
        crash()
        clock.boot = 6
        clock.elapsed = 30_000
        crash()
        assertFalse(guard().isEscapeDue())
        crash()
        crash()
        assertTrue(guard().isEscapeDue())
    }

    @Test
    fun crashesBeforeRebootDoNotEscapeAfterIt() {
        repeat(3) { crash() }
        clock.boot = 6
        assertFalse(guard().isEscapeDue())
    }

    @Test
    fun unreadableBootCountFailsClosed() {
        repeat(3) { crash() }
        clock.boot = null
        assertFalse(guard().isEscapeDue())
        // Crashes recorded without a boot count are never trusted either.
        repeat(3) { crash() }
        assertFalse(guard().isEscapeDue())
        clock.boot = 5
        assertFalse(guard().isEscapeDue())
    }

    @Test
    fun neverThrowsWithBrokenStoreOrClock() {
        CrashGuard(ThrowingStore(), clock, 5).recordCrash()
        assertFalse(CrashGuard(ThrowingStore(), clock, 5).isEscapeDue())
        assertFalse(CrashGuard(ThrowingStore(), clock, 5).clear())
        CrashGuard(store, ThrowingClock(), 5).recordCrash()
        assertFalse(CrashGuard(store, ThrowingClock(), 5).isEscapeDue())
    }

    /** One process per call: a new CrashGuard on the same store, like a restart. */
    private class Crashes {
        val store = FakeStore()
        val clock = FakeClock(elapsed = 600_000, boot = 4)
        fun process() = CrashGuard(store, clock, 5)
    }

    @Test
    fun thirdCrashEscapesInTheHandler() {
        val c = Crashes()
        var escapes = 0
        repeat(2) {
            onUncaughtCrash(c.process()) { escapes++; true }
            c.clock.elapsed += 10_000
        }
        assertEquals(0, escapes)
        val third = c.process()
        onUncaughtCrash(third) { escapes++; true }
        assertEquals(1, escapes)
        // Escaped: the history is cleared, so the start after the crash does not escape again.
        assertFalse(c.process().isEscapeDue())
    }

    @Test
    fun theCrashIsRecordedBeforeTheOtherRecordsAndTheyCannotStopTheEscape() {
        val c = Crashes()
        repeat(2) {
            onUncaughtCrash(c.process()) { true }
            c.clock.elapsed += 10_000
        }
        val third = c.process()
        var dueInRecord: Boolean? = null
        var escaped = false
        onUncaughtCrash(third, record = {
            dueInRecord = third.isEscapeDue()
            throw IllegalStateException("event log broken")
        }) {
            escaped = true
            true
        }
        assertEquals(true, dueInRecord)
        assertTrue(escaped)
    }

    @Test
    fun theSecondThreadWaitsLongerThanTheEscapingCrashCanTake() {
        // A shorter wait could kill the process in the middle of an escape that waited for
        // every lock.
        assertTrue(ESCAPE_LOCK_TIMEOUT_MILLIS < CRASH_HANDLING_MAX_WAIT_MILLIS)
        assertEquals(6_200L, CRASH_HANDLING_MAX_WAIT_MILLIS)
        assertTrue(CRASH_HANDLER_WAIT_MILLIS > CRASH_HANDLING_MAX_WAIT_MILLIS)
    }

    @Test(timeout = 30_000)
    fun withTheDefaultWaitTheSecondThreadOutlastsTheLongestEscape() {
        // The handler as installed (no waitMillis given): B must still wait when A's escape has taken the longest
        // the handling may take, and chain once A is done.
        val c = twoCrashesBefore()
        val chained = java.util.Collections.synchronizedList(mutableListOf<String>())
        val escapeStarted = java.util.concurrent.CountDownLatch(1)
        val releaseEscape = java.util.concurrent.CountDownLatch(1)
        val handler = crashHandler(
            c.process(),
            {
                escapeStarted.countDown()
                releaseEscape.await()
                true
            },
            { t, _ -> chained += t.name },
        ) {}
        val a = Thread({ handler.uncaughtException(Thread.currentThread(), RuntimeException("a")) }, "A")
        val b = Thread({ handler.uncaughtException(Thread.currentThread(), RuntimeException("b")) }, "B")
        a.start()
        assertTrue(escapeStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
        b.start()
        b.join(CRASH_HANDLING_MAX_WAIT_MILLIS + 200)
        assertTrue("B chained before the longest escape could finish", b.isAlive)
        assertEquals(emptyList<String>(), chained.toList())
        releaseEscape.countDown()
        a.join(5_000)
        b.join(5_000)
        assertEquals(setOf("A", "B"), chained.toSet())
    }

    @Test
    fun failedOrThrowingEscapeKeepsTheHistoryForTheNextStart() {
        val c = Crashes()
        repeat(2) {
            onUncaughtCrash(c.process()) { true }
            c.clock.elapsed += 10_000
        }
        onUncaughtCrash(c.process()) { false }
        assertTrue(c.process().isEscapeDue())
        onUncaughtCrash(c.process()) { throw SecurityException("binder gone") }
        assertTrue(c.process().isEscapeDue())
    }

    @Test
    fun handlerWithBrokenStorageNeverThrowsChainsAndDoesNotEscape() {
        // Nothing readable: no crash history, so no escape (fail closed). A throwing escape is covered by
        // throwingEscapeRunsAndTheHandlerStillChains.
        val guard = CrashGuard(ThrowingStore(), ThrowingClock(), 5)
        val chained = mutableListOf<Throwable>()
        var killed = 0
        var escapes = 0
        val previous = Thread.UncaughtExceptionHandler { _, e -> chained += e }
        val handler = crashHandler(guard, { escapes++; true }, previous) { killed++ }
        val first = RuntimeException("first")
        val second = RuntimeException("second")
        handler.uncaughtException(Thread.currentThread(), first)
        handler.uncaughtException(Thread.currentThread(), second)
        assertEquals(listOf<Throwable>(first, second), chained)
        assertEquals(0, killed)
        assertEquals(0, escapes)
    }

    @Test
    fun handlerWithoutPreviousKills() {
        var killed = 0
        val handler = crashHandler(Crashes().process(), { true }, null) { killed++ }
        handler.uncaughtException(Thread.currentThread(), RuntimeException("x"))
        assertEquals(1, killed)
    }

    @Test
    fun handlerEscapesOncePerProcess() {
        val c = Crashes()
        repeat(2) {
            onUncaughtCrash(c.process()) { true }
            c.clock.elapsed += 10_000
        }
        var escapes = 0
        val handler = crashHandler(c.process(), { escapes++; false }, { _, _ -> }) {}
        repeat(3) { handler.uncaughtException(Thread.currentThread(), RuntimeException("x")) }
        assertEquals(1, escapes)
    }

    /** Two crashes already recorded: the next handled crash makes the escape due. */
    private fun twoCrashesBefore(): Crashes {
        val c = Crashes()
        repeat(2) {
            onUncaughtCrash(c.process()) { true }
            c.clock.elapsed += 10_000
        }
        return c
    }

    @Test
    fun throwingEscapeRunsAndTheHandlerStillChains() {
        val c = twoCrashesBefore()
        var escapeCalls = 0
        val chained = mutableListOf<Throwable>()
        val handler = crashHandler(
            c.process(),
            {
                escapeCalls++
                throw IllegalStateException("escape broken")
            },
            { _, e -> chained += e },
        ) { error("must chain, not kill") }
        val crash = RuntimeException("third")
        handler.uncaughtException(Thread.currentThread(), crash)
        assertEquals(1, escapeCalls)
        assertEquals(listOf<Throwable>(crash), chained)
        // The escape failed: the history stays for the next start.
        assertTrue(c.process().isEscapeDue())
    }

    @Test(timeout = 30_000)
    fun secondCrashingThreadWaitsForTheEscapeBeforeChaining() {
        val c = twoCrashesBefore()
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val escapeStarted = java.util.concurrent.CountDownLatch(1)
        val releaseEscape = java.util.concurrent.CountDownLatch(1)
        val handler = crashHandler(
            c.process(),
            {
                escapeStarted.countDown()
                releaseEscape.await()
                events += "escaped"
                true
            },
            { t, _ -> events += "chain:${t.name}" },
            waitMillis = 10_000,
        ) {}
        val a = Thread({ handler.uncaughtException(Thread.currentThread(), RuntimeException("a")) }, "A")
        val b = Thread({ handler.uncaughtException(Thread.currentThread(), RuntimeException("b")) }, "B")
        a.start()
        assertTrue(escapeStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
        b.start()
        // B is parked in its wait for the escape (not finished, not chained).
        awaitUntil(message = "B waiting for the escape") { b.state == Thread.State.TIMED_WAITING }
        // B crashed while A is escaping: it must not chain (kill the process) yet.
        assertEquals(emptyList<String>(), events.toList())
        releaseEscape.countDown()
        a.join(5_000)
        b.join(5_000)
        assertEquals("escaped", events.first())
        assertEquals(setOf("escaped", "chain:A", "chain:B"), events.toSet())
    }

    @Test(timeout = 30_000)
    fun secondThreadChainsAfterTheWaitEvenIfTheEscapeHangs() {
        val c = twoCrashesBefore()
        val chained = java.util.Collections.synchronizedList(mutableListOf<String>())
        val escapeStarted = java.util.concurrent.CountDownLatch(1)
        val never = java.util.concurrent.CountDownLatch(1)
        val handler = crashHandler(
            c.process(),
            {
                escapeStarted.countDown()
                never.await()
                true
            },
            { t, _ -> chained += t.name },
            waitMillis = 200,
        ) {}
        val a = Thread({ handler.uncaughtException(Thread.currentThread(), RuntimeException("a")) }, "A")
        a.isDaemon = true
        a.start()
        assertTrue(escapeStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val b = Thread({ handler.uncaughtException(Thread.currentThread(), RuntimeException("b")) }, "B")
        b.start()
        b.join(5_000)
        assertEquals(listOf("B"), chained.toList())
        never.countDown()
        a.join(5_000)
    }

    @Test
    fun crashInsideTheEscapeOnTheSameThreadDoesNotDeadlock() {
        val c = twoCrashesBefore()
        val chained = mutableListOf<String>()
        lateinit var handler: Thread.UncaughtExceptionHandler
        handler = crashHandler(
            c.process(),
            {
                handler.uncaughtException(Thread.currentThread(), RuntimeException("inner"))
                true
            },
            { _, e -> chained += e.message!! },
            waitMillis = 60_000,
        ) {}
        val start = System.nanoTime()
        handler.uncaughtException(Thread.currentThread(), RuntimeException("outer"))
        assertTrue(System.nanoTime() - start < 5_000_000_000L)
        assertEquals(listOf("inner", "outer"), chained)
    }

    @Test
    fun interruptedThreadStillTakesAFreeLock() {
        val lock = java.util.concurrent.locks.ReentrantLock()
        Thread.currentThread().interrupt()
        try {
            assertTrue(lockForEscape(lock, 2_000))
            // The interrupt is not swallowed.
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
            if (lock.isHeldByCurrentThread) lock.unlock()
        }
    }

    @Test
    fun busyLockFailsAfterTheTimeout() {
        val lock = java.util.concurrent.locks.ReentrantLock()
        val held = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(1)
        val holder = Thread {
            lock.lock()
            held.countDown()
            done.await()
            lock.unlock()
        }
        holder.start()
        held.await()
        try {
            assertFalse(lockForEscape(lock, 100))
            // Interrupted and busy: no wait, no lock, flag kept.
            Thread.currentThread().interrupt()
            assertFalse(lockForEscape(lock, 2_000))
            assertTrue(Thread.interrupted())
        } finally {
            done.countDown()
            holder.join()
        }
    }

    @Test
    fun unknownDeviceOwnerStateIsAFailedEscape() {
        var escapes = 0
        assertFalse(escapeIfDeviceOwner({ throw IllegalStateException("no DevicePolicyManager") }) { escapes++; true })
        assertFalse(escapeIfDeviceOwner({ throw SecurityException("binder") }) { escapes++; true })
        assertEquals(0, escapes)
        // Through the handler: the history must survive for the next start.
        val c = twoCrashesBefore()
        onUncaughtCrash(c.process()) { escapeIfDeviceOwner({ throw IllegalStateException("lookup failed") }) { true } }
        assertTrue(c.process().isEscapeDue())
    }

    @Test
    fun definitelyNotDeviceOwnerIsNothingToEscape() {
        var escapes = 0
        assertTrue(escapeIfDeviceOwner({ false }) { escapes++; false })
        assertEquals(0, escapes)
        assertTrue(escapeIfDeviceOwner({ true }) { escapes++; true })
        assertFalse(escapeIfDeviceOwner({ true }) { escapes++; false })
        assertFalse(escapeIfDeviceOwner({ true }) { throw IllegalStateException("dpm call failed") })
        assertEquals(2, escapes)
    }
}
