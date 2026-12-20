package dev.eldershell.app.guard

import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.returnHomeIndicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReturnHomeTest {
    private val normal = AudioModes.NORMAL
    private val ringing = AudioModes.RINGTONE
    private val inCall = AudioModes.IN_CALL
    private val voip = AudioModes.IN_COMMUNICATION
    private val quiet = ReturnHomeTracker.QUIET_MILLIS
    private val stale = ReturnHomeTracker.STALE_MILLIS
    private val recheck = ReturnHomeTracker.RECHECK_MILLIS

    private fun tracker() = ReturnHomeTracker()

    /** A reading: the audio mode and whether Telecom has a call (false unless given). */
    private fun ReturnHomeTracker.on(mode: Int?, now: Long, telecom: Boolean? = false) = onState(mode, telecom, now)

    @Test
    fun anAnsweredCallIsFollowedByTheHomeScreenAfterTheQuietPeriod() {
        val t = tracker()
        assertEquals(ReturnHomeStep.None, t.on(normal, 0))
        assertEquals(ReturnHomeStep.None, t.on(ringing, 1_000, telecom = true))
        assertEquals(ReturnHomeStep.None, t.on(inCall, 5_000, telecom = true))
        assertTrue(t.busy)
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 60_000))
        // Readings during the quiet period only wait for the rest of it.
        assertEquals(ReturnHomeStep.Wait(1_500), t.on(normal, 61_000))
        assertEquals(ReturnHomeStep.Ready(60_000), t.on(normal, 60_000 + quiet))
        assertFalse(t.busy)
        // Once only.
        assertEquals(ReturnHomeStep.None, t.on(normal, 63_000))
    }

    @Test
    fun anOutgoingCallCountsFromInCall() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 10_000))
        assertEquals(ReturnHomeStep.Ready(10_000), t.on(normal, 12_600))
    }

    @Test
    fun aCallThatOnlyRangDoesNotCount() {
        val t = tracker()
        t.on(ringing, 0, telecom = true)
        assertEquals(ReturnHomeStep.None, t.on(normal, 20_000))
        assertFalse(t.busy)
    }

    @Test
    fun voipAloneDoesNotCount() {
        val t = tracker()
        t.on(voip, 0)
        assertEquals(ReturnHomeStep.None, t.on(normal, 20_000))
        // A ringing VoIP call that is answered does not count either.
        t.on(ringing, 30_000)
        t.on(voip, 31_000)
        assertEquals(ReturnHomeStep.None, t.on(normal, 40_000))
    }

    // Telecom's call state counts as "a call runs" although the audio mode is NORMAL.

    @Test
    fun aSilentlyRingingCallDuringTheQuietPeriodStopsTheReturn() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 10_000))
        // A second call rings with its ringtone suppressed (DND): the mode stays NORMAL, Telecom has a call.
        assertEquals(ReturnHomeStep.None, t.on(normal, 11_000, telecom = true))
        assertTrue(t.busy)
        // The due reading after the original quiet period still finds it.
        assertEquals(ReturnHomeStep.None, t.on(normal, 12_500, telecom = true))
        // Missed: a new session that only rang, so nothing.
        assertEquals(ReturnHomeStep.None, t.on(normal, 40_000))
        assertFalse(t.busy)
    }

    @Test
    fun aDiallingCallWithoutCallAudioYetStopsTheReturn() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        // The person redials (or picks a SIM) during the quiet period: Telecom has the call before the audio follows.
        assertEquals(ReturnHomeStep.None, t.on(normal, 11_000, telecom = true))
        // Once it is connected it is a counted call of its own.
        t.on(inCall, 13_000, telecom = true)
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 70_000))
        assertEquals(ReturnHomeStep.Ready(70_000), t.on(normal, 72_500))
    }

    @Test
    fun audioEndingBeforeTelecomIsReadAgainShortly() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        // The mode is back to NORMAL, Telecom still disconnects the call.
        assertEquals(ReturnHomeStep.Wait(recheck), t.on(normal, 10_000, telecom = true))
        assertEquals(ReturnHomeStep.Wait(recheck), t.on(normal, 10_500, telecom = true))
        // Telecom lets go: the quiet period starts from here.
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 11_000))
        assertEquals(ReturnHomeStep.Ready(11_000), t.on(normal, 11_000 + quiet))
    }

    @Test
    fun telecomHoldingOnTooLongForgetsTheCallAndNothingCarriesOver() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000, telecom = true)
        // Telecom keeps a call past the limit: forgotten.
        assertEquals(ReturnHomeStep.None, t.on(normal, 10_000 + stale + 1, telecom = true))
        assertFalse(t.busy)
        // Minutes later a call only rings: that must not bring the home screen.
        t.on(ringing, 200_000, telecom = true)
        assertEquals(ReturnHomeStep.None, t.on(normal, 210_000))
    }

    @Test
    fun telecomLettingGoTooLateIsStale() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000, telecom = true)
        assertEquals(ReturnHomeStep.Stale, t.on(normal, 10_000 + stale + 1))
        assertFalse(t.busy)
    }

    // A counted call never carries over into a later ring-only or VoIP session.

    @Test
    fun aRingOnlyCallDuringTheQuietPeriodDoesNotInheritTheCount() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 10_000))
        assertEquals(ReturnHomeStep.None, t.on(ringing, 11_000, telecom = true))
        // Declined or missed: nothing, the earlier call's count is gone.
        assertEquals(ReturnHomeStep.None, t.on(normal, 15_000))
        assertFalse(t.busy)
    }

    @Test
    fun aVoipSessionDuringTheQuietPeriodDoesNotInheritTheCount() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        t.on(voip, 11_000)
        assertEquals(ReturnHomeStep.None, t.on(normal, 300_000))
    }

    @Test
    fun aSecondAnsweredCallDuringTheQuietPeriodCountsOnItsOwn() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        // Hand-over: the next call rings 300 ms later and is answered.
        t.on(ringing, 10_300, telecom = true)
        t.on(inCall, 12_000, telecom = true)
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 50_000))
        assertEquals(ReturnHomeStep.Ready(50_000), t.on(normal, 52_500))
    }

    @Test
    fun aWaitingCallKeepsTheModeInCall() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        // The brief NORMAL between two calls: the next IN_CALL is a new counted session.
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 30_000))
        assertEquals(ReturnHomeStep.None, t.on(inCall, 30_100, telecom = true))
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 90_000))
        assertEquals(ReturnHomeStep.Ready(90_000), t.on(normal, 92_500))
    }

    @Test
    fun resetForgetsTheCall() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        t.reset()
        assertFalse(t.busy)
        assertEquals(ReturnHomeStep.None, t.on(normal, 12_500))
        // A reset during the call (own action, admin area) forgets that IN_CALL was seen.
        t.on(inCall, 20_000, telecom = true)
        t.reset()
        t.on(ringing, 21_000, telecom = true)
        assertEquals(ReturnHomeStep.None, t.on(normal, 22_000))
    }

    // A reading that fails forgets the call.

    @Test
    fun anUnreadableModeForgetsTheCall() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.None, t.on(null, 12_500))
        assertFalse(t.busy)
        // The next readable NORMAL (a later volume event, a tick) does nothing.
        assertEquals(ReturnHomeStep.None, t.on(normal, 20_000))
        // Nor does a later ring-only call.
        t.on(ringing, 30_000, telecom = true)
        assertEquals(ReturnHomeStep.None, t.on(normal, 40_000))
    }

    @Test
    fun anUnreadableTelecomStateForgetsTheCall() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        assertEquals(ReturnHomeStep.None, t.on(normal, 10_000, telecom = null))
        assertFalse(t.busy)
        assertEquals(ReturnHomeStep.None, t.on(normal, 12_500))
        // Also during the call: without it the call end is never acted on.
        t.on(inCall, 20_000, telecom = true)
        t.on(inCall, 21_000, telecom = null)
        assertEquals(ReturnHomeStep.None, t.on(normal, 30_000))
    }

    // One clock, and the end expires a few seconds after the quiet period.

    @Test
    fun aFollowUpAfterDeepSleepDoesNothing() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        // The CPU slept: the delayed reading arrives 22.5 s after the end.
        assertEquals(ReturnHomeStep.Stale, t.on(normal, 32_500))
        assertFalse(t.busy)
        assertEquals(ReturnHomeStep.None, t.on(normal, 33_000))
    }

    @Test
    fun theEndExpiresAFewSecondsAfterTheQuietPeriod() {
        assertEquals(quiet + 3_000, stale)
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.Ready(10_000), t.on(normal, 10_000 + stale))
        t.on(inCall, 20_000, telecom = true)
        t.on(normal, 30_000)
        assertEquals(ReturnHomeStep.Stale, t.on(normal, 30_000 + stale + 1))
    }

    @Test
    fun aClockGoingBackwardsForgetsTheCall() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.None, t.on(normal, 9_000))
        assertFalse(t.busy)
    }

    @Test
    fun otherCallModesNeverAct() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 1_000)
        // CALL_SCREENING (4) and the redirect modes count as "a call runs".
        for (mode in 4..6) assertEquals(ReturnHomeStep.None, t.on(mode, 2_000L + mode))
        assertTrue(t.busy)
        assertEquals(ReturnHomeStep.None, t.on(normal, 5_000))
    }

    @Test
    fun theDefaultQuietPeriodCoversAHandOver() {
        assertTrue(quiet >= 2_000)
        assertTrue(recheck < quiet)
    }

    // Deferred return: the call ended while the screen was off or the keyguard showing.

    private val defer = ReturnHomeTracker.DEFER_MILLIS

    /** A counted call that ended at 10_000 and whose quiet period passed; the caller deferred it. */
    private fun deferred(): ReturnHomeTracker {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.Ready(10_000), t.on(normal, 12_500))
        assertTrue(t.defer(10_000, 12_500))
        assertEquals(10_000L, t.deferredEndedAt)
        return t
    }

    @Test
    fun aDeferredReturnFiresAtTheFirstPresenceOnly() {
        val t = deferred()
        assertTrue(t.busy)
        assertEquals(ReturnHomeStep.Present(10_000), t.onUserPresent(70_000))
        assertNull(t.deferredEndedAt)
        assertFalse(t.busy)
        // A second wake (or USER_PRESENT after SCREEN_ON) finds nothing.
        assertEquals(ReturnHomeStep.None, t.onUserPresent(70_100))
        assertEquals(ReturnHomeStep.None, t.onUserPresent(90_000))
    }

    @Test
    fun aDeferredReturnExpiresTenMinutesAfterTheEnd() {
        assertEquals(10 * 60_000L, defer)
        assertEquals(ReturnHomeStep.Present(10_000), deferred().onUserPresent(10_000 + defer))
        val t = deferred()
        assertEquals(ReturnHomeStep.Expired, t.onUserPresent(10_000 + defer + 1))
        assertNull(t.deferredEndedAt)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(10_000 + defer + 2))
        // A reading after the expiry forgets it too.
        val u = deferred()
        assertEquals(ReturnHomeStep.None, u.on(normal, 10_000 + defer + 1))
        assertNull(u.deferredEndedAt)
        // A reading before it keeps it.
        val v = deferred()
        assertEquals(ReturnHomeStep.None, v.on(normal, 20_000))
        assertEquals(10_000L, v.deferredEndedAt)
    }

    @Test
    fun aClockGoingBackwardsExpiresTheDeferredReturn() {
        assertEquals(ReturnHomeStep.Expired, deferred().onUserPresent(9_000))
        assertFalse(tracker().defer(10_000, 9_000))
    }

    @Test
    fun aNewCountedCallReplacesTheDeferredReturn() {
        val t = deferred()
        assertEquals(ReturnHomeStep.None, t.on(ringing, 100_000, telecom = true))
        assertNull(t.deferredEndedAt)
        t.on(inCall, 101_000, telecom = true)
        assertEquals(ReturnHomeStep.Wait(quiet), t.on(normal, 200_000))
        // The old end is gone: only the new call's end counts.
        assertEquals(ReturnHomeStep.Ready(200_000), t.on(normal, 202_500))
    }

    @Test
    fun aCallThatOnlyRingsDropsTheDeferredReturn() {
        val t = deferred()
        t.on(ringing, 100_000, telecom = true)
        assertEquals(ReturnHomeStep.None, t.on(normal, 120_000))
        assertNull(t.deferredEndedAt)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(130_000))
    }

    @Test
    fun aCallWithoutCallAudioDropsTheDeferredReturn() {
        // Ringing silently or dialling: only Telecom has it.
        val t = deferred()
        assertEquals(ReturnHomeStep.None, t.on(normal, 100_000, telecom = true))
        assertNull(t.deferredEndedAt)
        assertEquals(ReturnHomeStep.None, t.on(normal, 110_000))
        assertEquals(ReturnHomeStep.None, t.onUserPresent(120_000))
    }

    @Test
    fun voipDropsTheDeferredReturn() {
        val t = deferred()
        t.on(voip, 100_000)
        assertEquals(ReturnHomeStep.None, t.on(normal, 200_000))
        assertEquals(ReturnHomeStep.None, t.onUserPresent(210_000))
    }

    @Test
    fun anUnreadableReadingDropsTheDeferredReturn() {
        val t = deferred()
        assertEquals(ReturnHomeStep.None, t.on(null, 100_000))
        assertNull(t.deferredEndedAt)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(110_000))
        val u = deferred()
        u.on(normal, 100_000, telecom = null)
        assertEquals(ReturnHomeStep.None, u.onUserPresent(110_000))
    }

    @Test
    fun resetDropsTheDeferredReturn() {
        // An own action in ElderShell or opening the admin area.
        val t = deferred()
        t.reset()
        assertNull(t.deferredEndedAt)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(70_000))
    }

    @Test
    fun aPresenceAlreadySeenAfterTheEndPreventsTheDeferral() {
        // Unlocked during the quiet period (the one chance), locked again before it ended.
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(11_000))
        assertEquals(ReturnHomeStep.Ready(10_000), t.on(normal, 12_500))
        assertFalse(t.defer(10_000, 12_500))
        assertNull(t.deferredEndedAt)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(60_000))
        // Exactly at the end counts as after it.
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.on(normal, 10_000)
        u.onUserPresent(10_000)
        u.on(normal, 12_500)
        assertFalse(u.defer(10_000, 12_500))
    }

    @Test
    fun aPresenceDuringTheCallDoesNotPreventTheDeferral() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(5_000))
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.Ready(10_000), t.on(normal, 12_500))
        assertTrue(t.defer(10_000, 12_500))
    }

    @Test
    fun deferringNeedsAnIdleTrackerAndAFreshEnd() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        // A call runs: nothing to defer.
        assertFalse(t.defer(0, 1_000))
        assertFalse(tracker().defer(10_000, 10_000 + defer + 1))
        assertTrue(tracker().defer(10_000, 10_000 + defer))
    }

    @Test
    fun theScreenGoingOffDuringTheCallExplainsALateFollowUp() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.onScreenOff()
        t.on(normal, 10_000)
        // The phone slept; the follow-up comes a minute late: no start now, but the caller may defer.
        assertEquals(ReturnHomeStep.LateEnd(10_000), t.on(normal, 70_000))
        assertFalse(t.busy)
        assertTrue(t.defer(10_000, 70_000))
        // Without the screen going off a late follow-up stays stale.
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.on(normal, 10_000)
        assertEquals(ReturnHomeStep.Stale, u.on(normal, 70_000))
    }

    @Test
    fun theScreenGoingOffInTheQuietPeriodAlsoCounts() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        t.onScreenOff()
        assertEquals(ReturnHomeStep.LateEnd(10_000), t.on(normal, 70_000))
        // Too late even for a deferred return: stale.
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.on(normal, 10_000)
        u.onScreenOff()
        assertEquals(ReturnHomeStep.Stale, u.on(normal, 10_001 + defer))
    }

    @Test
    fun aScreenOffBelongsToItsCallSession() {
        // Off while nothing is followed: no effect on a later call.
        val t = tracker()
        t.onScreenOff()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.Stale, t.on(normal, 70_000))
        // Off during an earlier call: a new session starts without it.
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.onScreenOff()
        u.on(normal, 10_000)
        u.on(inCall, 11_000, telecom = true)
        u.on(normal, 20_000)
        assertEquals(ReturnHomeStep.Stale, u.on(normal, 80_000))
    }

    @Test
    fun aWakeBeforeTheDelayedFollowUpActsAtOnce() {
        // The phone slept during the quiet period; the user wakes it before the follow-up runs.
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.onScreenOff()
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.Present(10_000), t.onUserPresent(70_000))
        assertFalse(t.busy)
        // The follow-up that arrives afterwards finds nothing.
        assertEquals(ReturnHomeStep.None, t.on(normal, 70_500))
        // Past the limit: expired.
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.onScreenOff()
        u.on(normal, 10_000)
        assertEquals(ReturnHomeStep.Expired, u.onUserPresent(10_001 + defer))
    }

    @Test
    fun onlyTheFirstPresenceAfterTheEndCanActWhileTheFollowUpIsDelayed() {
        // Unlocked during the quiet period, screen off again, the phone sleeps; the next wake beats the follow-up.
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(11_000))
        t.onScreenOff()
        assertEquals(ReturnHomeStep.None, t.onUserPresent(70_000))
        // The delayed follow-up may report the late end, but nothing can be deferred any more.
        assertEquals(ReturnHomeStep.LateEnd(10_000), t.on(normal, 70_500))
        assertFalse(t.defer(10_000, 70_500))
        assertEquals(ReturnHomeStep.None, t.onUserPresent(80_000))
    }

    @Test
    fun theScreenComingBackOnDuringTheCallTakesTheScreenOffBack() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.onScreenOff()
        t.onScreenOn(1_000)
        t.on(normal, 10_000)
        // The call ended with the screen on: a late follow-up is not explained.
        assertEquals(ReturnHomeStep.Stale, t.on(normal, 70_000))
        // In LINGER as well.
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.on(normal, 5_000, telecom = true)
        u.onScreenOff()
        u.onScreenOn(5_500)
        u.on(normal, 6_000)
        assertEquals(ReturnHomeStep.Stale, u.on(normal, 70_000))
        // After the end it stays: waking to the lock screen does not undo the sleep.
        val v = tracker()
        v.on(inCall, 0, telecom = true)
        v.on(normal, 10_000)
        v.onScreenOff()
        v.onScreenOn(11_000)
        assertEquals(ReturnHomeStep.LateEnd(10_000), v.on(normal, 70_000))
    }

    @Test
    fun aRingOrVoipDuringLingerStartsANewSession() {
        for (mode in listOf(ringing, voip)) {
            val t = tracker()
            t.on(inCall, 0, telecom = true)
            assertEquals(ReturnHomeStep.Wait(recheck), t.on(normal, 10_000, telecom = true))
            t.on(mode, 10_300, telecom = true)
            assertEquals(ReturnHomeStep.None, t.on(normal, 20_000))
            assertFalse(t.busy)
        }
    }

    @Test
    fun aScreenOffDuringLingerExplainsALateFollowUp() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000, telecom = true)
        t.onScreenOff()
        t.on(normal, 10_500)
        assertEquals(ReturnHomeStep.LateEnd(10_500), t.on(normal, 70_000))
    }

    @Test
    fun aPhoneSleepingDuringLingerStillDefersTheReturn() {
        // The screen went off in the call; the audio ended before Telecom let go, then the phone slept before the
        // next reading. On waking: screen on, then the user's presence, then the overdue reading.
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.onScreenOff()
        assertEquals(ReturnHomeStep.Wait(recheck), t.on(normal, 10_000, telecom = true))
        t.onScreenOn(70_000)
        // The presence stands in for the overdue reading; the conditions (call state included) are read afresh.
        assertEquals(ReturnHomeStep.Present(10_000), t.onUserPresent(70_100))
        assertFalse(t.busy)
        // Without the presence: the late reading is explained by the sleep and may be deferred.
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.onScreenOff()
        u.on(normal, 10_000, telecom = true)
        u.onScreenOn(70_000)
        assertEquals(ReturnHomeStep.LateEnd(10_000), u.on(normal, 70_500))
        assertTrue(u.defer(10_000, 70_500))
        assertEquals(ReturnHomeStep.Present(10_000), u.onUserPresent(71_000))
    }

    @Test
    fun aLingerWithoutScreenOffOrNotYetOverdueDoesNotActOnPresence() {
        // Screen on throughout: a late reading stays stale, a presence does nothing.
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000, telecom = true)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(70_000))
        assertEquals(ReturnHomeStep.Stale, t.on(normal, 70_500))
        // Within the follow-up's time Telecom's own readings decide: a presence acts on nothing.
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.onScreenOff()
        u.on(normal, 10_000, telecom = true)
        assertEquals(ReturnHomeStep.None, u.onUserPresent(11_000))
        assertTrue(u.busy)
        // Telecom still holding the call after a long sleep: no start, the call is forgotten.
        val v = tracker()
        v.on(inCall, 0, telecom = true)
        v.onScreenOff()
        v.on(normal, 10_000, telecom = true)
        assertEquals(ReturnHomeStep.None, v.on(normal, 70_000, telecom = true))
        assertFalse(v.busy)
    }

    @Test
    fun aClockGoingBackwardsDuringLingerForgetsTheCall() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000, telecom = true)
        assertEquals(ReturnHomeStep.None, t.on(normal, 9_000, telecom = true))
        assertFalse(t.busy)
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.on(normal, 10_000, telecom = true)
        assertEquals(ReturnHomeStep.Stale, u.on(normal, 9_000))
        assertFalse(u.busy)
    }

    @Test
    fun aPresenceWithinTheQuietPeriodLeavesItToTheFollowUp() {
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.onScreenOff()
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(11_000))
        assertEquals(ReturnHomeStep.Ready(10_000), t.on(normal, 12_500))
    }

    @Test
    fun aPresenceAfterALateFollowUpLimitWithoutScreenOffDoesNothing() {
        // No screen off explains the delay: the follow-up decides (stale).
        val t = tracker()
        t.on(inCall, 0, telecom = true)
        t.on(normal, 10_000)
        assertEquals(ReturnHomeStep.Present(10_000), t.onUserPresent(10_000 + stale))
        val u = tracker()
        u.on(inCall, 0, telecom = true)
        u.on(normal, 10_000)
        assertEquals(ReturnHomeStep.None, u.onUserPresent(10_001 + stale))
        assertEquals(ReturnHomeStep.Stale, u.on(normal, 10_002 + stale))
    }

    @Test
    fun aPresenceDuringACallOrWhenIdleDoesNothing() {
        val t = tracker()
        assertEquals(ReturnHomeStep.None, t.onUserPresent(1_000))
        t.on(inCall, 2_000, telecom = true)
        assertEquals(ReturnHomeStep.None, t.onUserPresent(3_000))
        assertTrue(t.busy)
    }

    @Test
    fun deferredMinutesForTheAdminArea() {
        assertNull(ReturnHomeTracker.deferredMinutes(0, 100_000))
        assertEquals(0L, ReturnHomeTracker.deferredMinutes(10_000, 69_999))
        assertEquals(1L, ReturnHomeTracker.deferredMinutes(10_000, 70_000))
        assertEquals(10L, ReturnHomeTracker.deferredMinutes(10_000, 10_000 + defer))
        assertNull(ReturnHomeTracker.deferredMinutes(10_000, 10_001 + defer))
        assertNull(ReturnHomeTracker.deferredMinutes(10_000, 9_000))
    }

    /** Conditions that record which ones were asked. */
    private class Fake(
        var enabled: Boolean? = true,
        var adminOpen: Boolean = false,
        var homeInFront: Boolean = false,
        var lastOwnActionAt: Long? = 1_000,
        var crashEscape: Boolean = false,
        var maintenance: Boolean = false,
        var deviceOwner: Boolean = true,
        var homeIsOurs: Boolean = true,
        var callActive: Boolean? = false,
        var interactive: Boolean = true,
        var keyguardLocked: Boolean = false,
        var userUnlocked: Boolean = true,
        var emergencyCallback: Boolean? = false,
    ) : ReturnHomeConditions {
        val asked = mutableListOf<String>()
        private fun <T> ask(name: String, value: T): T {
            asked += name
            return value
        }
        override fun enabled() = ask("enabled", enabled)
        override fun adminOpen() = ask("adminOpen", adminOpen)
        override fun homeInFront() = ask("homeInFront", homeInFront)
        override fun lastOwnActionAt() = ask("lastOwnActionAt", lastOwnActionAt)
        override fun crashEscape() = ask("crashEscape", crashEscape)
        override fun maintenance() = ask("maintenance", maintenance)
        override fun deviceOwner() = ask("deviceOwner", deviceOwner)
        override fun homeIsOurs() = ask("homeIsOurs", homeIsOurs)
        override fun callActive() = ask("callActive", callActive)
        override fun interactive() = ask("interactive", interactive)
        override fun keyguardLocked() = ask("keyguardLocked", keyguardLocked)
        override fun userUnlocked() = ask("userUnlocked", userUnlocked)
        override fun emergencyCallback() = ask("emergencyCallback", emergencyCallback)
    }

    private fun skip(c: ReturnHomeConditions, endedAt: Long = 10_000) = ReturnHomeDecision.skipReason(c, endedAt)

    @Test
    fun everythingFineBringsTheHomeScreen() {
        assertNull(skip(Fake()))
        assertNull(skip(Fake(lastOwnActionAt = null)))
        // Unknown emergency callback mode is no reason on its own: the start only follows a fully ended call.
        assertNull(skip(Fake(emergencyCallback = null)))
    }

    @Test
    fun eachGuardStopsIt() {
        assertEquals(ReturnHomeSkip.SETTINGS_NOT_LOADED, skip(Fake(enabled = null)))
        assertEquals(ReturnHomeSkip.SETTING_OFF, skip(Fake(enabled = false)))
        assertEquals(ReturnHomeSkip.ADMIN_OPEN, skip(Fake(adminOpen = true)))
        assertEquals(ReturnHomeSkip.ALREADY_HOME, skip(Fake(homeInFront = true)))
        assertEquals(ReturnHomeSkip.CRASH_ESCAPE, skip(Fake(crashEscape = true)))
        assertEquals(ReturnHomeSkip.MAINTENANCE, skip(Fake(maintenance = true)))
        assertEquals(ReturnHomeSkip.NOT_DEVICE_OWNER, skip(Fake(deviceOwner = false)))
        assertEquals(ReturnHomeSkip.NOT_HOME, skip(Fake(homeIsOurs = false)))
        assertEquals(ReturnHomeSkip.CALL_ACTIVE, skip(Fake(callActive = true)))
        assertEquals(ReturnHomeSkip.SCREEN_OFF, skip(Fake(interactive = false)))
        assertEquals(ReturnHomeSkip.USER_LOCKED, skip(Fake(userUnlocked = false)))
        assertEquals(ReturnHomeSkip.EMERGENCY_CALLBACK, skip(Fake(emergencyCallback = true)))
    }

    // Telecom's state and the keyguard at the moment of acting.

    @Test
    fun anUnreadableCallStateStopsIt() {
        assertEquals(ReturnHomeSkip.CALL_STATE_UNKNOWN, skip(Fake(callActive = null)))
    }

    @Test
    fun theLockScreenStopsIt() {
        // The emergency dialer opened from the lock screen sits over the keyguard: never cover it.
        assertEquals(ReturnHomeSkip.LOCKED, skip(Fake(keyguardLocked = true)))
    }

    @Test
    fun anOwnActionAfterTheEndWins() {
        // E.g. the person opened the dialer for an emergency number from the home screen during the quiet period.
        assertEquals(ReturnHomeSkip.USER_ACTED, skip(Fake(lastOwnActionAt = 10_000), endedAt = 10_000))
        assertEquals(ReturnHomeSkip.USER_ACTED, skip(Fake(lastOwnActionAt = 11_000), endedAt = 10_000))
        assertNull(skip(Fake(lastOwnActionAt = 9_999), endedAt = 10_000))
    }

    // Deferred return: only the user's absence (screen off, keyguard) may defer it; every other reason drops it.

    @Test
    fun onlyTheUsersAbsenceIsDeferrable() {
        assertTrue(ReturnHomeDecision.deferrable(skip(Fake(interactive = false))))
        assertTrue(ReturnHomeDecision.deferrable(skip(Fake(keyguardLocked = true))))
        assertTrue(ReturnHomeDecision.deferrable(skip(Fake(interactive = false, keyguardLocked = true))))
        assertFalse(ReturnHomeDecision.deferrable(null))
        for (other in ReturnHomeSkip.entries - setOf(ReturnHomeSkip.SCREEN_OFF, ReturnHomeSkip.LOCKED)) {
            assertFalse(other.id, ReturnHomeDecision.deferrable(other))
        }
    }

    @Test
    fun theUsersAbsenceIsCheckedLast() {
        // With the screen off or the keyguard showing, any other reason still wins: then nothing is deferred.
        val absent = listOf(Fake(interactive = false), Fake(keyguardLocked = true))
        for (make in listOf<(Fake) -> Unit>(
            { it.enabled = false },
            { it.enabled = null },
            { it.adminOpen = true },
            { it.homeInFront = true },
            { it.lastOwnActionAt = 20_000 },
            { it.crashEscape = true },
            { it.maintenance = true },
            { it.deviceOwner = false },
            { it.homeIsOurs = false },
            { it.callActive = true },
            { it.callActive = null },
            { it.userUnlocked = false },
            { it.emergencyCallback = true },
        )) {
            for (base in absent) {
                val c = Fake(interactive = base.interactive, keyguardLocked = base.keyguardLocked).also(make)
                val reason = skip(c)
                assertFalse("$reason", ReturnHomeDecision.deferrable(reason))
            }
        }
    }

    // Cheap in-memory guards first, system queries only if nothing cheaper said no.

    @Test
    fun theSettingOffAsksNothingElse() {
        val c = Fake(enabled = false, deviceOwner = false, callActive = true, interactive = false)
        assertEquals(ReturnHomeSkip.SETTING_OFF, skip(c))
        assertEquals(listOf("enabled"), c.asked)
    }

    @Test
    fun inMemoryReasonsAskNoSystemQuery() {
        val system = setOf(
            "crashEscape", "maintenance", "deviceOwner", "homeIsOurs", "callActive", "interactive",
            "keyguardLocked", "userUnlocked", "emergencyCallback",
        )
        for (c in listOf(Fake(adminOpen = true), Fake(homeInFront = true), Fake(lastOwnActionAt = 20_000))) {
            assertTrue(skip(c) != null)
            assertTrue(c.asked.toString(), c.asked.none { it in system })
        }
    }

    @Test
    fun aCallStillActiveAsksNothingAfterIt() {
        val c = Fake(callActive = true)
        assertEquals(ReturnHomeSkip.CALL_ACTIVE, skip(c))
        assertEquals("callActive", c.asked.last())
    }

    // Without the mode listener (or the call state) the feature is off, and the admin area says so.

    @Test
    fun availabilityNamesWhatIsMissing() {
        fun of(
            enabled: Boolean = true,
            owner: Boolean = true,
            guard: Boolean = true,
            listener: Boolean = true,
            phone: Boolean = true,
        ) = ReturnHomeAvailability.of(enabled, owner, guard, listener, phone)
        assertEquals(ReturnHomeAvailability.ACTIVE, of())
        assertEquals(ReturnHomeAvailability.SETTING_OFF, of(enabled = false, listener = false))
        assertEquals(ReturnHomeAvailability.NOT_DEVICE_OWNER, of(owner = false))
        assertEquals(ReturnHomeAvailability.GUARD_NOT_RUNNING, of(guard = false, listener = false))
        assertEquals(ReturnHomeAvailability.NO_MODE_LISTENER, of(listener = false))
        assertEquals(ReturnHomeAvailability.NO_PHONE_STATE, of(phone = false))
    }

    @Test
    fun onlyAnOnFeatureThatCannotWorkIsAProblem() {
        assertEquals(Indicator.OK, returnHomeIndicator(ReturnHomeAvailability.ACTIVE))
        assertEquals(Indicator.NOT_MANAGED, returnHomeIndicator(ReturnHomeAvailability.SETTING_OFF))
        assertEquals(Indicator.NO_DEVICE_OWNER, returnHomeIndicator(ReturnHomeAvailability.NOT_DEVICE_OWNER))
        assertEquals(Indicator.FAILED, returnHomeIndicator(ReturnHomeAvailability.GUARD_NOT_RUNNING))
        assertEquals(Indicator.FAILED, returnHomeIndicator(ReturnHomeAvailability.NO_MODE_LISTENER))
        assertEquals(Indicator.FAILED, returnHomeIndicator(ReturnHomeAvailability.NO_PHONE_STATE))
        assertEquals(Indicator.UNKNOWN, returnHomeIndicator(null))
    }
}
