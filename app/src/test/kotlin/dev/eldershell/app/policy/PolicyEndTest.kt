package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ends of maintenance mode and the crash-loop escape, and what is forgotten without Device Owner. */
class PolicyEndTest {
    private val max = 30 * 60_000L
    private val clock = FakeClock(elapsed = 8_100_000L, boot = 17)
    private val store = CommitFailingStore()
    private val state = PolicyState(store, clock, max)
    private var enforced = 0
    private val enforce: () -> Unit = { enforced++ }

    @Test
    fun theMaintenanceSwitchNeverEndsTheEscape() {
        // Maintenance on, then the escape fires; the switch turned off.
        assertTrue(state.startMaintenance())
        assertTrue(state.setEscaped(true, 41))
        assertTrue(endMaintenanceByHand(state, enforce))
        assertFalse(state.isMaintenanceActive())
        assertTrue(state.isEscaped())
        assertEquals(41L, state.escapeVersion())
        assertEquals(1, enforced)
    }

    @Test
    fun turningTheRestrictionsBackOnEndsBoth() {
        assertTrue(state.startMaintenance())
        assertTrue(state.setEscaped(true, 41))
        assertTrue(endEscapeByHand(state, enforce))
        assertFalse(state.isMaintenanceActive())
        assertFalse(state.isEscaped())
        assertEquals(1, enforced)
        assertTrue(store.disk.isEmpty())
    }

    @Test
    fun anExpiredWindowEndsOnlyMaintenance() {
        // The alarm, the guard tick and the home screen end an expired window: never the escape.
        assertTrue(state.startMaintenance())
        assertTrue(state.setEscaped(true, 41))
        clock.elapsed += max
        assertTrue(endExpiredMaintenance(state, settingsKnown = true))
        assertFalse(state.hasStoredWindow())
        assertTrue(state.isEscaped())
    }

    @Test
    fun aRebootEndsOnlyMaintenance() {
        assertTrue(state.startMaintenance())
        assertTrue(state.setEscaped(true, 41))
        clock.boot = 18
        clock.elapsed = 30_000
        assertTrue(endExpiredMaintenance(state, settingsKnown = true))
        assertTrue(state.isEscaped())
    }

    @Test
    fun theAutomaticEndEndsOnlyTheEscape() {
        assertTrue(state.setEscaped(true, 41))
        val ops = object : AutoEndOps {
            override fun isDeviceOwner() = true
            override fun settingsReadable() = true
            override fun enforce() {
                enforced++
            }
        }
        assertTrue(autoEndEscape(state, ops, 41, 42, 100))
        assertFalse(state.isEscaped())
        assertEquals(EscapeAutoEndRecord(100, 41, 42), state.autoEnd())
    }

    @Test
    fun anEndOfTheEscapeThatIsNotStoredKeepsEverythingAndReappliesNothing() {
        // SharedPreferences drops the keys in memory although the commit failed.
        assertTrue(state.startMaintenance())
        assertTrue(state.setEscaped(true, 41))
        assertTrue(state.setAutoEnd(EscapeAutoEndRecord(5, 40, 41)))
        store.failWrites = true
        assertFalse(endEscapeByHand(state, enforce))
        assertEquals(0, enforced)
        assertTrue(state.isEscaped())
        assertEquals(41L, state.escapeVersion())
        assertTrue(state.isMaintenanceActive())
        assertEquals(EscapeAutoEndRecord(5, 40, 41), state.autoEnd())
        // What this process reads is what the next one reads.
        assertEquals(store.disk, store.values)
    }

    @Test
    fun anEndOfMaintenanceThatIsNotStoredKeepsTheWindow() {
        assertTrue(state.startMaintenance())
        val remaining = state.maintenanceRemainingMillis()
        store.failWrites = true
        assertFalse(endMaintenanceByHand(state, enforce))
        assertEquals(0, enforced)
        assertEquals(remaining, state.maintenanceRemainingMillis())
        assertEquals(store.disk, store.values)
    }

    @Test
    fun anExpiredWindowStaysWhileTheSettingsAreUnknown() {
        // The stored window makes the home screen's resume try again.
        assertTrue(state.startMaintenance())
        clock.elapsed += max
        assertFalse(endExpiredMaintenance(state, settingsKnown = false))
        assertTrue(state.hasStoredWindow())
        assertFalse(state.isMaintenanceActive())
        assertTrue(endExpiredMaintenance(state, settingsKnown = true))
        assertFalse(state.hasStoredWindow())
    }

    @Test
    fun withoutDeviceOwnerWhatAnEarlierOwnerLeftIsForgotten() {
        // A release whose last step failed left the escape behind.
        assertTrue(state.startMaintenance())
        assertTrue(state.setHomeApplied(true))
        assertTrue(state.setEscaped(true, 41))
        assertTrue(state.setAutoEnd(EscapeAutoEndRecord(5, 40, 41)))
        assertFalse(forgetOwnerStateWithoutOwner(owner = null, state))
        assertFalse(forgetOwnerStateWithoutOwner(owner = true, state))
        assertTrue(state.isEscaped())
        assertTrue(forgetOwnerStateWithoutOwner(owner = false, state))
        assertFalse(state.isEscaped())
        assertFalse(state.isHomeApplied())
        assertFalse(state.hasStoredWindow())
        assertNull(state.autoEnd())
        assertNull(state.lastAutoEndTo())
        assertTrue(store.disk.isEmpty())
    }

    @Test
    fun withoutDeviceOwnerNothingIsWrittenWhenNothingIsStored() {
        assertFalse(forgetOwnerStateWithoutOwner(owner = false, state))
        assertFalse(state.hasOwnerState())
        // Each enforce without Device Owner asks: on a phone that never was one, nothing is written.
        assertEquals(0, store.writes)
    }

    @Test
    fun anExpiredWindowWhoseEndIsNotStoredIsNotReportedAsEnded() {
        // Kept by the failed write: not "expired and forgotten" on every enforce.
        assertTrue(state.startMaintenance())
        clock.elapsed += max
        store.failWrites = true
        assertFalse(endExpiredMaintenance(state, settingsKnown = true))
        assertTrue(state.hasStoredWindow())
    }

    @Test
    fun theReleaseClearsTheLocalStateInOneWriteOrKeepsIt() {
        assertTrue(state.setEscaped(true, 41))
        assertTrue(state.setHomeApplied(true))
        store.failWrites = true
        assertFalse(state.clearOwnerState())
        assertTrue(state.isEscaped())
        assertTrue(state.isHomeApplied())
        store.failWrites = false
        assertTrue(state.clearOwnerState())
        assertFalse(state.hasOwnerState())
    }

    @Test
    fun anUnreadableOwnerCheckIsAFailureNotNoDeviceOwner() {
        assertEquals(PolicyResult.State.FAILED, stateWithoutOwner(null))
        assertEquals(PolicyResult.State.NOT_DEVICE_OWNER, stateWithoutOwner(false))
        assertNull(stateWithoutOwner(true))
    }

    @Test
    fun theFirstGainOfAnOwnerPeriodForgetsWhatAnEarlierOwnerLeft() {
        // Escape and window of an earlier owner, never forgotten without Device Owner
        // (process killed by `adb install -r`, then `dpm set-device-owner`): the new process's first gain forgets them.
        assertTrue(state.startMaintenance())
        assertTrue(state.setEscaped(true, 41))
        val period = OwnerPeriod()
        assertTrue(startOwnerPeriod(state, period))
        assertFalse(state.isEscaped())
        assertFalse(state.hasStoredWindow())
        assertTrue(store.disk.isEmpty())
    }

    @Test
    fun aLaterGainOfTheSameOwnerPeriodKeepsTheLiveState() {
        // An escape or window of the current owner (set after the period started) stays
        // when the same gain is seen again (the home screen after the receiver, a repeated broadcast in this process).
        val period = OwnerPeriod()
        assertFalse(startOwnerPeriod(state, period))
        assertTrue(state.startMaintenance())
        assertTrue(state.setEscaped(true, 41))
        assertFalse(startOwnerPeriod(state, period))
        assertTrue(state.isEscaped())
        assertTrue(state.isMaintenanceActive())
        // Once the app was seen without Device Owner, the next gain is a new period: the state is stale now.
        period.ended()
        assertTrue(startOwnerPeriod(state, period))
        assertFalse(state.isEscaped())
        assertFalse(state.hasStoredWindow())
    }

    @Test
    fun onlyAChangeFromCheckedNoOwnerToOwnerIsAGain() {
        // A failed check (null) followed by a successful one is no gain: it would forget a live escape or window.
        assertTrue(ownerGained(known = false, now = true))
        assertFalse(ownerGained(known = null, now = true))
        assertFalse(ownerGained(known = true, now = true))
        assertFalse(ownerGained(known = false, now = false))
        assertFalse(ownerGained(known = true, now = false))
        assertFalse(ownerGained(known = false, now = null))
        assertFalse(ownerGained(known = true, now = null))
        assertFalse(ownerGained(known = null, now = null))
    }

    @Test
    fun aGainWithNothingStoredWritesNothing() {
        assertFalse(startOwnerPeriod(state, OwnerPeriod()))
        assertEquals(0, store.writes)
    }

    @Test
    fun aMaintenanceStartThatIsNotStoredLeavesNoWindowInMemory() {
        // Android keeps a failed commit in memory; memory must equal the disk.
        store.failWrites = true
        assertFalse(state.startMaintenance())
        assertFalse(state.isMaintenanceActive())
        assertEquals(store.disk, store.values)
    }

    @Test
    fun aMaintenanceRestartThatIsNotStoredKeepsTheRunningWindow() {
        assertTrue(state.startMaintenance(10 * 60_000L))
        val remaining = state.maintenanceRemainingMillis()
        store.failWrites = true
        assertFalse(state.startMaintenance())
        assertEquals(remaining, state.maintenanceRemainingMillis())
        assertEquals(store.disk, store.values)
    }
}
