package dev.eldershell.app.guard

import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.ThrowingClock
import dev.eldershell.app.policy.ThrowingStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardStateTest {
    // About 3 h 25 min after boot, 12th boot.
    private val clock = FakeClock(elapsed = 12_345_678, boot = 12)
    private val store = FakeStore()
    private val record = GuardRecord(store, clock)

    @Test
    fun elapsedSinceSameBootOnly() {
        assertEquals(90_000L, elapsedSince(12_255_678, 12, 12_345_678, 12))
        assertNull(elapsedSince(12_255_678, 11, 12_345_678, 12))
        assertNull(elapsedSince(12_255_678, 12, 12_345_678, null))
        assertNull(elapsedSince(null, 12, 12_345_678, 12))
        assertNull(elapsedSince(12_400_000, 12, 12_345_678, 12)) // in the future
        assertNull(elapsedSince(-1, 12, 12_345_678, 12))
    }

    @Test
    fun limiterAllowsBurstThenWaits() {
        val limiter = CorrectionLimiter(maxCorrections = 5, windowMillis = 30_000)
        val t = 12_345_678L
        repeat(5) { assertTrue(limiter.tryAcquire(t + it * 200L)) }
        assertFalse(limiter.tryAcquire(t + 1_000))
        assertFalse(limiter.tryAcquire(t + 29_999))
        // The first correction left the window.
        assertTrue(limiter.tryAcquire(t + 30_000))
        assertFalse(limiter.tryAcquire(t + 30_100))
    }

    @Test
    fun limiterForgetsTimesFromTheFuture() {
        val limiter = CorrectionLimiter(maxCorrections = 1, windowMillis = 30_000)
        assertTrue(limiter.tryAcquire(50_000))
        // Not possible with elapsedRealtime, but must not block forever.
        assertTrue(limiter.tryAcquire(10_000))
    }

    @Test
    fun correctionIsRecordedWithAge() {
        record.recordCheck(listOf("ringer", "ring"), emptyList())
        clock.elapsed += 120_000
        val s = record.snapshot()
        assertEquals("ringer,ring", s.lastCorrection)
        assertEquals(120_000L, s.lastCorrectionAgoMillis)
        assertNull(s.failedCorrection)
    }

    @Test
    fun correctionFromEarlierBootHasNoAge() {
        record.recordCheck(listOf("ring"), emptyList())
        clock.boot = 13
        clock.elapsed = 40_000
        val s = record.snapshot()
        assertEquals("ring", s.lastCorrection)
        assertNull(s.lastCorrectionAgoMillis)
    }

    @Test
    fun failureStaysUntilACleanCheck() {
        record.recordCheck(listOf("ring"), listOf("dnd"))
        clock.elapsed += 30_000
        record.recordCheck(emptyList(), listOf("dnd"))
        // Same failure again: the first time is kept, nothing is rewritten.
        assertEquals(30_000L, record.snapshot().failedCorrectionAgoMillis)
        assertEquals("dnd", record.snapshot().failedCorrection)
        record.recordCheck(emptyList(), emptyList())
        assertNull(record.snapshot().failedCorrection)
        assertNull(record.snapshot().failedCorrectionAgoMillis)
        assertEquals("ring", record.snapshot().lastCorrection)
    }

    @Test
    fun foregroundFailureBacksOffWithinTheSameBoot() {
        assertFalse(record.foregroundFailedWithin(600_000))
        record.recordForegroundFailure()
        clock.elapsed += 599_999
        assertTrue(record.foregroundFailedWithin(600_000))
        clock.elapsed += 1
        assertFalse(record.foregroundFailedWithin(600_000))
        clock.elapsed -= 1
        clock.boot = 13
        assertFalse(record.foregroundFailedWithin(600_000))
        clock.boot = 12
        record.clearForegroundFailure()
        assertFalse(record.foregroundFailedWithin(600_000))
    }

    @Test
    fun setupFailureIsClearedByACleanStart() {
        record.recordSetupFailure("start:ForegroundServiceStartNotAllowedException")
        assertEquals("start:ForegroundServiceStartNotAllowedException", record.snapshot().setupFailure)
        record.clearSetupFailure()
        assertNull(record.snapshot().setupFailure)
    }

    @Test
    fun brokenStoreDoesNotThrow() {
        store.failWrites = true
        record.recordCheck(listOf("ring"), listOf("dnd"))
        record.recordForegroundFailure()
        assertNull(record.snapshot().lastCorrection)
        assertFalse(record.foregroundFailedWithin(600_000))
    }

    @Test
    fun sameFailureInANewBootIsRestamped() {
        record.recordCheck(emptyList(), listOf("dnd"))
        clock.boot = 13
        clock.elapsed = 45_000
        assertNull(record.snapshot().failedCorrectionAgoMillis)
        record.recordCheck(emptyList(), listOf("dnd"))
        clock.elapsed += 30_000
        assertEquals(30_000L, record.snapshot().failedCorrectionAgoMillis)
        // In the same boot it is not rewritten.
        record.recordCheck(emptyList(), listOf("dnd"))
        assertEquals(30_000L, record.snapshot().failedCorrectionAgoMillis)
    }

    @Test
    fun repeatedFailureWritesNothing() {
        record.recordCheck(emptyList(), listOf("dnd"))
        val writes = store.batchWrites
        repeat(10) {
            clock.elapsed += 30_000
            record.recordCheck(emptyList(), listOf("dnd"))
        }
        assertEquals(writes, store.batchWrites)
    }

    @Test
    fun neverThrowsWithThrowingStoreOrClock() {
        for (r in listOf(GuardRecord(ThrowingStore(), clock), GuardRecord(store, ThrowingClock()))) {
            r.recordCheck(listOf("ring"), listOf("dnd"))
            r.recordSetupFailure("x")
            r.clearSetupFailure()
            r.recordForegroundFailure()
            r.clearForegroundFailure()
            assertFalse(r.foregroundFailedWithin(600_000))
            r.snapshot()
        }
        assertNull(GuardRecord(ThrowingStore(), clock).snapshot().lastCorrection)
    }

    /** Feeds events at [times]; runs the trailing check when it is due. Returns when checks ran. */
    private fun simulate(times: List<Long>, quiet: Long = 150): List<Long> {
        val debouncer = TriggerDebouncer(quiet)
        val checks = mutableListOf<Long>()
        var trailingAt: Long? = null
        fun runTrailingUpTo(t: Long) {
            val due = trailingAt ?: return
            if (due <= t) {
                debouncer.onCheck(due)
                checks += due
                trailingAt = null
            }
        }
        for (t in times) {
            runTrailingUpTo(t - 1)
            when (debouncer.onEvent(t)) {
                TriggerDebouncer.Decision.CHECK_NOW -> {
                    checks += t
                    debouncer.onCheck(t)
                }
                // Like removeCallbacks + postDelayed: the trailing check moves to quiet ms after this event.
                TriggerDebouncer.Decision.CHECK_LATER -> trailingAt = t + quiet
            }
        }
        runTrailingUpTo(Long.MAX_VALUE)
        return checks
    }

    @Test
    fun singleEventIsCheckedAtOnce() {
        assertEquals(listOf(1_000L), simulate(listOf(1_000)))
    }

    @Test
    fun separateEventsAreEachCheckedAtOnce() {
        assertEquals(listOf(1_000L, 2_000L, 2_150L), simulate(listOf(1_000, 2_000, 2_150)))
    }

    @Test
    fun burstGivesOneLeadingAndOneTrailingCheck() {
        // A one-second slider drag with an event every 50 ms.
        val drag = (0..20).map { 10_000L + it * 50 }
        assertEquals(listOf(10_000L, 11_150L), simulate(drag))
    }

    @Test
    fun echoOfOwnCorrectionGivesOneTrailingCheck() {
        // Volume broadcasts caused by the check itself arrive a few ms after it.
        assertEquals(listOf(5_000L, 5_160L), simulate(listOf(5_000, 5_005, 5_010)))
    }

    @Test
    fun checkFromTheTickCountsAsActivity() {
        val debouncer = TriggerDebouncer(150)
        debouncer.onCheck(1_000)
        assertEquals(TriggerDebouncer.Decision.CHECK_LATER, debouncer.onEvent(1_100))
        debouncer.onCheck(1_250)
        assertEquals(TriggerDebouncer.Decision.CHECK_NOW, debouncer.onEvent(1_400))
    }

    @Test
    fun clockGoingBackDoesNotBlockLeadingChecks() {
        val debouncer = TriggerDebouncer(150)
        assertEquals(TriggerDebouncer.Decision.CHECK_NOW, debouncer.onEvent(5_000))
        debouncer.onCheck(5_000)
        assertEquals(TriggerDebouncer.Decision.CHECK_NOW, debouncer.onEvent(4_000))
    }

    @Test
    fun overdueTrailingCheckDoesNotBlockTheNextLeadingCheck() {
        // The echo of a correction queued a trailing check, then the CPU slept before it ran (it runs on uptime).
        val debouncer = TriggerDebouncer(150)
        assertEquals(TriggerDebouncer.Decision.CHECK_NOW, debouncer.onEvent(5_000))
        debouncer.onCheck(5_000)
        assertEquals(TriggerDebouncer.Decision.CHECK_LATER, debouncer.onEvent(5_005))
        // Hours later in elapsed time, the trailing check still has not run: the next event is checked at once.
        assertEquals(TriggerDebouncer.Decision.CHECK_NOW, debouncer.onEvent(3_605_005))
    }

    @Test
    fun clockGoingBackWithATrailingCheckQueuedStillChecksAtOnce() {
        val debouncer = TriggerDebouncer(150)
        debouncer.onEvent(5_000)
        debouncer.onCheck(5_000)
        assertEquals(TriggerDebouncer.Decision.CHECK_LATER, debouncer.onEvent(5_050))
        assertEquals(TriggerDebouncer.Decision.CHECK_NOW, debouncer.onEvent(4_000))
    }
}
