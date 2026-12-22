package dev.eldershell.app.guard

import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.ThrowingClock
import dev.eldershell.app.policy.ThrowingStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The record behind the admin screen's call volume line: what it keeps, what clears it, that it never throws. */
class CallVolumeRecordTest {
    private val clock = FakeClock(elapsed = 1_000, boot = 5)
    private val store = FakeStore()
    private fun record() = CallVolumeRecord(store, clock)

    @Test
    fun aFreshRecordSaysNothing() {
        val s = record().snapshot()
        assertNull(s.lastCorrection)
        assertNull(s.lastCorrectionAgoMillis)
        assertNull(s.failedCorrection)
        assertNull(s.failedCorrectionAgoMillis)
    }

    @Test
    fun anAppliedCorrectionIsKeptWithItsAge() {
        val r = record()
        r.recordApplied("call_floor")
        clock.elapsed = 4_000
        val s = r.snapshot()
        assertEquals("call_floor", s.lastCorrection)
        assertEquals(3_000L, s.lastCorrectionAgoMillis)
        assertNull(s.failedCorrection)
    }

    @Test
    fun onlyGivingUpIsAFailureAndALaterCorrectionClearsIt() {
        val r = record()
        // Retried after a moment: not a failure yet.
        r.recordOutcome(CallVolumeOutcome.FAILED, "call_floor", SecurityException("x"))
        assertNull(r.snapshot().failedCorrection)
        r.recordOutcome(CallVolumeOutcome.GAVE_UP, "call_floor", SecurityException("x"))
        assertEquals("call_floor:SecurityException", r.snapshot().failedCorrection)
        r.recordOutcome(CallVolumeOutcome.GAVE_UP, "call_start", null)
        assertEquals("call_start", r.snapshot().failedCorrection)
        r.recordOutcome(CallVolumeOutcome.APPLIED, "call_floor", null)
        val s = r.snapshot()
        assertNull(s.failedCorrection)
        assertNull(s.failedCorrectionAgoMillis)
        assertEquals("call_floor", s.lastCorrection)
    }

    @Test
    fun theSameFailureAgainKeepsItsFirstTimeUnlessItWasAnEarlierBoot() {
        val r = record()
        r.recordFailed("call:unstable")
        clock.elapsed = 9_000
        r.recordFailed("call:unstable")
        assertEquals(8_000L, r.snapshot().failedCorrectionAgoMillis)
        // A new boot: the failure is recorded afresh.
        clock.boot = 6
        clock.elapsed = 500
        r.recordFailed("call:unstable")
        clock.elapsed = 700
        assertEquals(200L, r.snapshot().failedCorrectionAgoMillis)
    }

    @Test
    fun aCleanCallClearsAFailureButNotTheLastCorrection() {
        val r = record()
        r.recordApplied("call_floor")
        r.recordFailed("call:unstable")
        r.recordCleanCall()
        val s = r.snapshot()
        assertNull(s.failedCorrection)
        assertEquals("call_floor", s.lastCorrection)
    }

    @Test
    fun anAgeFromAnEarlierBootIsUnknown() {
        val r = record()
        r.recordApplied("call_floor")
        r.recordFailed("call_start")
        clock.boot = 6
        val s = r.snapshot()
        assertEquals("call_floor", s.lastCorrection)
        assertNull(s.lastCorrectionAgoMillis)
        assertNull(s.failedCorrectionAgoMillis)
    }

    @Test
    fun aBrokenStoreOrClockNeverThrows() {
        for (r in listOf(CallVolumeRecord(ThrowingStore(), clock), CallVolumeRecord(store, ThrowingClock()))) {
            r.recordApplied("call_floor")
            r.recordOutcome(CallVolumeOutcome.GAVE_UP, "call_floor", IllegalStateException())
            r.recordFailed("call:unstable")
            r.recordCleanCall()
            r.snapshot()
        }
    }
}
