package dev.eldershell.app.guard

import dev.eldershell.app.guard.AudioModes.IN_CALL
import dev.eldershell.app.guard.AudioModes.IN_COMMUNICATION
import dev.eldershell.app.guard.AudioModes.NORMAL
import dev.eldershell.app.guard.AudioModes.RINGTONE
import dev.eldershell.app.guard.CallVolumeReason.FLOOR
import dev.eldershell.app.guard.CallVolumeReason.START
import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.ThrowingClock
import dev.eldershell.app.policy.ThrowingStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallVolumeDecisionTest {
    // Voice call 1..7 as on many phones: target 80 % -> 1 + ceil(4.8) = 6, floor 60 % -> 1 + ceil(3.6) = 5.
    private class Tracked(val tracker: CallVolumeTracker, var setting: CallVolumeSetting?) {
        val inCall get() = tracker.inCall
        val gaveUp get() = tracker.gaveUp
        fun decide(reading: CallVolumeReading, now: Long) = tracker.decide(reading, now, setting)
        fun report(raise: CallVolumeStep.Raise, after: Int) = tracker.report(raise, after)
    }

    private fun tracker(enabled: Boolean = true, maxFailures: Int = 3) = Tracked(
        CallVolumeTracker(maxFailures = maxFailures),
        CallVolumeSetting(enabled, targetPercent = 80, floorPercent = 60),
    )
    private fun r(mode: Int, volume: Int, min: Int = 1, max: Int = 7) = CallVolumeReading(mode, volume, min, max)
    private val t0 = 1_000_000L

    @Test
    fun indexUsesTheRangeAboveMinRoundedUp() {
        assertEquals(6, CallVolumeDecision.indexFor(80, 1, 7))
        assertEquals(5, CallVolumeDecision.indexFor(60, 1, 7))
        assertEquals(5, CallVolumeDecision.indexFor(80, 1, 5))
        assertEquals(4, CallVolumeDecision.indexFor(60, 1, 5))
        assertEquals(12, CallVolumeDecision.indexFor(80, 0, 15))
        assertEquals(9, CallVolumeDecision.indexFor(60, 0, 15))
        assertEquals(7, CallVolumeDecision.indexFor(100, 1, 7))
        assertEquals(7, CallVolumeDecision.indexFor(150, 1, 7))
        // 1 % still lands at least one step above min: never "no requirement" for a positive percent.
        assertEquals(2, CallVolumeDecision.indexFor(1, 1, 7))
    }

    @Test
    fun indexIsZeroForNoRequirementOrUnusableRange() {
        assertEquals(0, CallVolumeDecision.indexFor(0, 1, 7))
        assertEquals(0, CallVolumeDecision.indexFor(-5, 1, 7))
        assertEquals(0, CallVolumeDecision.indexFor(80, 0, 0))
        assertEquals(0, CallVolumeDecision.indexFor(80, 5, 5))
        assertEquals(0, CallVolumeDecision.indexFor(80, 7, 3))
    }

    @Test
    fun targetIsNeverBelowTheFloor() {
        assertEquals(5, CallVolumeDecision.targetIndex(targetPercent = 30, floorPercent = 60, min = 1, max = 7))
        assertEquals(6, CallVolumeDecision.targetIndex(targetPercent = 80, floorPercent = 60, min = 1, max = 7))
    }

    @Test
    fun callStartBelowTargetRaisesToTarget() {
        val t = tracker()
        assertEquals(CallVolumeStep.Raise(6, START), t.decide(r(IN_CALL, 2), t0))
        assertTrue(t.inCall)
    }

    @Test
    fun callStartAtOrAboveTargetIsLeftAlone() {
        assertEquals(CallVolumeStep.None, tracker().decide(r(IN_CALL, 6), t0))
        assertEquals(CallVolumeStep.None, tracker().decide(r(IN_CALL, 7), t0))
    }

    @Test
    fun voipCallIsACallToo() {
        assertEquals(CallVolumeStep.Raise(6, START), tracker().decide(r(IN_COMMUNICATION, 3), t0))
    }

    @Test
    fun ringingAndNormalAreNoCall() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(RINGTONE, 1), t0))
        assertEquals(CallVolumeStep.None, t.decide(r(NORMAL, 1), t0))
        assertEquals(CallVolumeStep.None, t.decide(r(4, 1), t0)) // call screening
        assertFalse(t.inCall)
    }

    @Test
    fun stageOneRunsOncePerCallThenOnlyTheFloorHolds() {
        val t = tracker()
        val raise = t.decide(r(IN_CALL, 2), t0) as CallVolumeStep.Raise
        assertEquals(CallVolumeOutcome.APPLIED, t.report(raise, 6))
        // The user turns it down to 5 (the floor): allowed.
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 5), t0 + 5_000))
        // Below the floor: back to the floor, not to the target.
        assertEquals(CallVolumeStep.Raise(5, FLOOR), t.decide(r(IN_CALL, 4), t0 + 6_000))
    }

    @Test
    fun callStartAboveTargetEndsStageOne() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 7), t0))
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 5), t0 + 1_000))
        assertEquals(CallVolumeStep.Raise(5, FLOOR), t.decide(r(IN_CALL, 1), t0 + 2_000))
    }

    @Test
    fun dropBelowFloorMidCallIsRaisedToFloor() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0))
        val raise = t.decide(r(IN_CALL, 3), t0 + 10_000)
        assertEquals(CallVolumeStep.Raise(5, FLOOR), raise)
        assertEquals(CallVolumeOutcome.APPLIED, t.report(raise as CallVolumeStep.Raise, 5))
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 5), t0 + 10_200))
    }

    @Test
    fun louderThanFloorIsNeverTouched() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0))
        for (v in 5..7) assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, v), t0 + v * 1_000L))
    }

    @Test
    fun aRaiseAlwaysGoesUp() {
        for (v in 1..7) {
            val step = tracker().decide(r(IN_CALL, v), t0)
            if (step is CallVolumeStep.Raise) assertTrue(step.to > v)
        }
    }

    @Test
    fun switchBetweenCallModesIsTheSameCall() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0))
        assertEquals(CallVolumeStep.None, t.decide(r(IN_COMMUNICATION, 5), t0 + 1_000))
    }

    @Test
    fun callEndResetsAndTheNextCallStartsAgain() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0))
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 5), t0 + 1_000))
        assertEquals(CallVolumeStep.None, t.decide(r(NORMAL, 5), t0 + 2_000))
        assertFalse(t.inCall)
        assertEquals(CallVolumeStep.Raise(6, START), t.decide(r(IN_CALL, 5), t0 + 60_000))
    }

    @Test
    fun setThatDoesNotStickGivesUpAfterThreeTries() {
        val t = tracker()
        repeat(2) {
            val raise = t.decide(r(IN_CALL, 2), t0 + it * 1_000L) as CallVolumeStep.Raise
            assertEquals(CallVolumeOutcome.FAILED, t.report(raise, 2))
        }
        val raise = t.decide(r(IN_CALL, 2), t0 + 3_000) as CallVolumeStep.Raise
        assertEquals(CallVolumeOutcome.GAVE_UP, t.report(raise, 2))
        assertTrue(t.gaveUp)
        // Nothing more for this call, also not from the tick.
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 2), t0 + 33_000))
        // The next call tries again.
        assertEquals(CallVolumeStep.None, t.decide(r(NORMAL, 2), t0 + 40_000))
        assertFalse(t.gaveUp)
        assertEquals(CallVolumeStep.Raise(6, START), t.decide(r(IN_CALL, 2), t0 + 50_000))
    }

    @Test
    fun aSuccessResetsTheFailureCount() {
        val t = tracker()
        var now = t0
        repeat(5) {
            val fail = t.decide(r(IN_CALL, 2), now) as CallVolumeStep.Raise
            assertEquals(CallVolumeOutcome.FAILED, t.report(fail, 2))
            val ok = t.decide(r(IN_CALL, 2), now + 1_000) as CallVolumeStep.Raise
            assertEquals(CallVolumeOutcome.APPLIED, t.report(ok, ok.to))
            now += 20_000
        }
        assertFalse(t.gaveUp)
    }

    @Test
    fun failedSetIsRetriedOnlyAfterTheRetryTime() {
        val t = tracker()
        val raise = t.decide(r(IN_CALL, 2), t0) as CallVolumeStep.Raise
        assertEquals(CallVolumeOutcome.FAILED, t.report(raise, 2))
        // Triggers that come right after (the failed set itself fires a volume broadcast) do not hammer the stream.
        assertEquals(CallVolumeStep.Wait(900, retry = true), t.decide(r(IN_CALL, 2), t0 + 100))
        assertEquals(CallVolumeStep.Wait(1, retry = true), t.decide(r(IN_CALL, 2), t0 + 999))
        assertEquals(raise, t.decide(r(IN_CALL, 2), t0 + 1_000))
        // A call end forgets the deadline.
        t.report(raise, 2)
        t.decide(r(NORMAL, 2), t0 + 1_100)
        assertEquals(CallVolumeStep.Raise(6, START), t.decide(r(IN_CALL, 2), t0 + 1_200))
    }

    @Test
    fun partialRaiseCountsAsFailed() {
        val t = tracker()
        val raise = t.decide(r(IN_CALL, 2), t0) as CallVolumeStep.Raise
        assertEquals(CallVolumeOutcome.FAILED, t.report(raise, 4))
    }

    /** Raises at every check (300 ms apart) as long as the volume reads [volume]; returns the steps in order. */
    private fun fight(t: Tracked, from: Long, until: Long, volume: Int = 1): List<CallVolumeStep> {
        val steps = mutableListOf<CallVolumeStep>()
        var now = from
        while (now < until) {
            val step = t.decide(r(IN_CALL, volume), now)
            steps += step
            // Reads back fine, then is undone before the next check.
            if (step is CallVolumeStep.Raise) assertEquals(CallVolumeOutcome.APPLIED, t.report(step, step.to))
            if (step == CallVolumeStep.GiveUp) break
            now += 300
        }
        return steps
    }

    @Test
    fun tooManyCorrectionsPauseForOneWindow() {
        val t = tracker()
        val steps = fight(t, t0, t0 + 2_700)
        assertEquals(8, steps.count { it is CallVolumeStep.Raise })
        assertEquals(CallVolumeStep.Wait(10_000), steps[8])
        // While paused: wait for the rest of the window, no raise.
        assertEquals(CallVolumeStep.Wait(5_000), t.decide(r(IN_CALL, 1), t0 + 2_400 + 5_000))
        assertFalse(t.gaveUp)
    }

    @Test
    fun heldKeyIsCorrectedAgainAfterThePause() {
        val t = tracker()
        // Key held for five seconds: the guard pauses.
        val held = fight(t, t0, t0 + 5_000)
        assertTrue(held.any { it is CallVolumeStep.Wait })
        assertFalse(held.contains(CallVolumeStep.GiveUp))
        // Released; at the recheck after the pause the floor comes back.
        val pausedAt = t0 + 300L * held.indexOfFirst { it is CallVolumeStep.Wait }
        val step = t.decide(r(IN_CALL, 1), pausedAt + 10_000)
        assertEquals(CallVolumeStep.Raise(5, FLOOR), step)
        assertEquals(CallVolumeOutcome.APPLIED, t.report(step as CallVolumeStep.Raise, 5))
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 5), pausedAt + 10_500))
        assertFalse(t.gaveUp)
    }

    @Test
    fun setThatSticksButIsUndoneGivesUpAfterThreePauses() {
        val t = tracker()
        var now = t0
        var pauses = 0
        while (true) {
            val step = t.decide(r(IN_CALL, 1), now)
            if (step == CallVolumeStep.GiveUp) break
            when (step) {
                is CallVolumeStep.Raise -> t.report(step, step.to)
                is CallVolumeStep.Wait -> pauses++
                else -> Unit
            }
            now += if (step is CallVolumeStep.Wait) step.millis else 300
            assertTrue("never gives up", now < t0 + 120_000)
        }
        // Two pauses, the third exhausted window gives up: about 30 s of fighting.
        assertTrue(pauses >= 2)
        assertTrue(t.gaveUp)
        assertTrue(now - t0 in 20_000L..40_000L)
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 1), now + 30_000))
    }

    @Test
    fun occasionalPressesDoNotGiveUp() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0))
        // One accidental press every two seconds for a minute.
        for (i in 1..30) {
            val step = t.decide(r(IN_CALL, 4), t0 + i * 2_000L)
            assertEquals(CallVolumeStep.Raise(5, FLOOR), step)
            t.report(step as CallVolumeStep.Raise, 5)
        }
        assertFalse(t.gaveUp)
    }

    @Test
    fun featureOffDoesNothing() {
        val t = tracker(enabled = false)
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 1), t0))
        assertEquals(CallVolumeStep.None, t.decide(r(IN_COMMUNICATION, 1), t0 + 1_000))
        assertFalse(t.inCall)
    }

    @Test
    fun minIndexIsRespected() {
        // Range 3..10: target 3 + ceil(5.6) = 9, floor 3 + ceil(4.2) = 8.
        val t = tracker()
        assertEquals(CallVolumeStep.Raise(9, START), t.decide(r(IN_CALL, 3, min = 3, max = 10), t0))
        assertEquals(CallVolumeStep.Raise(4, START), tracker().decide(r(IN_CALL, 1, min = 1, max = 4), t0))
    }

    @Test
    fun unusableRangeDoesNothing() {
        assertEquals(CallVolumeStep.None, tracker().decide(r(IN_CALL, 0, min = 0, max = 0), t0))
        assertEquals(CallVolumeStep.None, tracker().decide(r(IN_CALL, 1, min = 1, max = 1), t0))
    }

    // --- CallVolumeRecord ---

    private val clock = FakeClock(elapsed = 12_345_678, boot = 12)
    private val store = FakeStore()
    private val record = CallVolumeRecord(store, clock)

    @Test
    fun recordKeepsFailureUntilACorrectionWorks() {
        record.recordFailed("call_floor")
        clock.elapsed += 60_000
        assertEquals("call_floor", record.snapshot().failedCorrection)
        assertEquals(60_000L, record.snapshot().failedCorrectionAgoMillis)
        record.recordApplied("call_start")
        val s = record.snapshot()
        assertNull(s.failedCorrection)
        assertNull(s.failedCorrectionAgoMillis)
        assertEquals("call_start", s.lastCorrection)
        assertEquals(0L, s.lastCorrectionAgoMillis)
    }

    @Test
    fun sameFailureKeepsItsFirstTimeInTheSameBoot() {
        record.recordFailed("call:unstable")
        clock.elapsed += 30_000
        record.recordFailed("call:unstable")
        assertEquals(30_000L, record.snapshot().failedCorrectionAgoMillis)
        record.recordFailed("call_floor:SecurityException")
        assertEquals(0L, record.snapshot().failedCorrectionAgoMillis)
        assertEquals("call_floor:SecurityException", record.snapshot().failedCorrection)
    }

    @Test
    fun recordFromAnEarlierBootHasNoAge() {
        record.recordFailed("call_floor")
        clock.boot = 13
        clock.elapsed = 5_000
        assertEquals("call_floor", record.snapshot().failedCorrection)
        assertNull(record.snapshot().failedCorrectionAgoMillis)
    }

    @Test
    fun aRetriedSetIsNoFailureOnlyGivingUpIs() {
        record.recordOutcome(CallVolumeOutcome.FAILED, "call_start", IllegalStateException())
        assertNull(record.snapshot().failedCorrection)
        record.recordOutcome(CallVolumeOutcome.GAVE_UP, "call_start", IllegalStateException())
        assertEquals("call_start:IllegalStateException", record.snapshot().failedCorrection)
        record.recordOutcome(CallVolumeOutcome.APPLIED, "call_floor", null)
        assertNull(record.snapshot().failedCorrection)
    }

    @Test
    fun aCleanCallClearsAnEarlierFailure() {
        record.recordFailed("call:unstable")
        record.recordCleanCall()
        assertNull(record.snapshot().failedCorrection)
        assertNull(record.snapshot().failedCorrectionAgoMillis)
    }

    @Test
    fun aCallAtTheTargetEndsCleanly() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0))
        assertFalse(t.tracker.endedCleanly)
        t.decide(r(NORMAL, 0), t0 + 60_000)
        assertTrue(t.tracker.endedCleanly)
        // Only for the reading that ended it.
        t.decide(r(NORMAL, 0), t0 + 61_000)
        assertFalse(t.tracker.endedCleanly)
    }

    @Test
    fun aCallRaisedOnceToTheTargetEndsCleanly() {
        val t = tracker()
        val raise = t.decide(r(IN_CALL, 2), t0) as CallVolumeStep.Raise
        assertEquals(CallVolumeOutcome.APPLIED, t.report(raise, 6))
        t.decide(r(NORMAL, 0), t0 + 60_000)
        assertTrue(t.tracker.endedCleanly)
    }

    @Test
    fun aSetThatReadsBackLateIsResolvedByTheNextReading() {
        val t = tracker()
        val raise = t.decide(r(IN_CALL, 2), t0) as CallVolumeStep.Raise
        assertEquals(CallVolumeOutcome.FAILED, t.report(raise, 2))
        // The volume arrives a moment later (asynchronous route change): nothing to do, and no failure open.
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0 + 1_100))
        // Two more late read-backs in the same call do not add up to giving up.
        for (i in 1..2) {
            val floor = t.decide(r(IN_CALL, 2), t0 + i * 2_000L) as CallVolumeStep.Raise
            assertEquals(CallVolumeOutcome.FAILED, t.report(floor, 2))
            assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0 + i * 2_000L + 1_100))
        }
        assertFalse(t.gaveUp)
        t.decide(r(NORMAL, 0), t0 + 60_000)
        assertTrue(t.tracker.endedCleanly)
    }

    @Test
    fun aCallWithAFailedSetOrGivenUpDoesNotEndCleanly() {
        // A retry still outstanding when the call ends.
        val failed = tracker()
        val raise = failed.decide(r(IN_CALL, 2), t0) as CallVolumeStep.Raise
        assertEquals(CallVolumeOutcome.FAILED, failed.report(raise, 2))
        failed.decide(r(NORMAL, 0), t0 + 500)
        assertFalse(failed.tracker.endedCleanly)
        // Given up after reaching the target once.
        val gaveUp = tracker(maxFailures = 1)
        gaveUp.decide(r(IN_CALL, 6), t0)
        val floor = gaveUp.decide(r(IN_CALL, 2), t0 + 1_000) as CallVolumeStep.Raise
        assertEquals(CallVolumeOutcome.GAVE_UP, gaveUp.report(floor, 2))
        gaveUp.decide(r(NORMAL, 0), t0 + 2_000)
        assertFalse(gaveUp.tracker.endedCleanly)
        // Never at the target: the start raise never worked, and the call ended before it was tried again.
        val never = tracker()
        never.decide(r(IN_CALL, 5), t0)
        never.decide(r(NORMAL, 0), t0 + 100)
        assertFalse(never.tracker.endedCleanly)
    }

    @Test
    fun aCallWithAnUnusableRangeNeverEndsCleanly() {
        // The stream reports no usable range (max 0, or max not above min): target 0, nothing was verified.
        for (range in listOf(0 to 0, 3 to 3, 5 to 2)) {
            val t = tracker()
            assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 0, min = range.first, max = range.second), t0))
            t.decide(r(NORMAL, 0), t0 + 60_000)
            assertFalse("range $range", t.tracker.endedCleanly)
        }
    }

    @Test
    fun switchingTheProtectionOffIsNoCleanEnd() {
        val t = tracker()
        t.decide(r(IN_CALL, 6), t0)
        t.setting = CallVolumeSetting(false, targetPercent = 80, floorPercent = 60)
        t.decide(r(IN_CALL, 6), t0 + 1_000)
        assertFalse(t.tracker.endedCleanly)
        val u = tracker()
        u.decide(r(IN_CALL, 6), t0)
        u.setting = null
        u.decide(r(NORMAL, 0), t0 + 1_000)
        assertFalse(u.tracker.endedCleanly)
    }

    @Test
    fun recordNeverThrows() {
        val broken = CallVolumeRecord(ThrowingStore(), ThrowingClock())
        broken.recordFailed("call_floor")
        broken.recordApplied("call_start")
        assertNull(broken.snapshot().failedCorrection)
    }

    @Test
    fun aChangedSettingAppliesToTheRunningCall() {
        val t = tracker()
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 6), t0))
        // Floor raised to 100 % in the admin area during the call: raised at the next check.
        t.setting = CallVolumeSetting(true, targetPercent = 100, floorPercent = 100)
        assertEquals(CallVolumeStep.Raise(7, FLOOR), t.decide(r(IN_CALL, 6), t0 + 1_000))
    }

    @Test
    fun unknownSettingsDoNothingAndKeepTheCall() {
        val t = tracker()
        t.setting = null
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 1), t0))
        assertFalse(t.inCall)
        t.setting = CallVolumeSetting(true, 80, 60)
        assertEquals(CallVolumeStep.Raise(6, START), t.decide(r(IN_CALL, 1), t0 + 1_000))
        t.setting = null
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 1), t0 + 2_000))
        assertTrue(t.inCall)
    }

    @Test
    fun switchedOffEndsTheCallState() {
        val t = tracker()
        assertEquals(CallVolumeStep.Raise(6, START), t.decide(r(IN_CALL, 1), t0))
        t.setting = CallVolumeSetting(false, 80, 60)
        assertEquals(CallVolumeStep.None, t.decide(r(IN_CALL, 1), t0 + 1_000))
        assertFalse(t.inCall)
    }
}
