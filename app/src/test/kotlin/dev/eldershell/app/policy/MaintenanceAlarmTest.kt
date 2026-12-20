package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MaintenanceAlarmTest {
    private val now = 8_100_000L

    @Test
    fun activeWindowSchedulesItsEnd() {
        assertEquals(AlarmAction.Schedule(now + 60_000), maintenanceAlarmAction(60_000, now, AlarmState.None))
        // After a process start nothing is known: schedule again (replaces a pending one).
        assertEquals(AlarmAction.Schedule(now + 60_000), maintenanceAlarmAction(60_000, now, AlarmState.Unknown))
    }

    @Test
    fun sameDeadlineIsKept() {
        // The guard tick calls this every 30 s: no new alarm each time.
        val at = AlarmState.At(now + 60_000)
        assertEquals(AlarmAction.Keep, maintenanceAlarmAction(30_000, now + 30_000, at))
        assertEquals(AlarmAction.Keep, maintenanceAlarmAction(30_000, now + 30_400, at))
    }

    @Test
    fun newWindowMovesTheAlarm() {
        val at = AlarmState.At(now + 5_000)
        assertEquals(AlarmAction.Schedule(now + 1_800_000), maintenanceAlarmAction(1_800_000, now, at))
    }

    @Test
    fun noWindowCancelsAPendingOrUnknownAlarm() {
        assertEquals(AlarmAction.Cancel, maintenanceAlarmAction(0, now, AlarmState.At(now + 1)))
        assertEquals(AlarmAction.Cancel, maintenanceAlarmAction(0, now, AlarmState.Unknown))
        assertEquals(AlarmAction.Keep, maintenanceAlarmAction(0, now, AlarmState.None))
    }

    @Test
    fun storedWindowIsVisibleUntilEnforceClearsIt() {
        val store = FakeStore()
        val clock = FakeClock(elapsed = now, boot = 17)
        val state = PolicyState(store, clock, 30 * 60_000L)
        assertFalse(state.hasStoredWindow())
        state.startMaintenance(5_000)
        assertTrue(state.hasStoredWindow())
        clock.elapsed += 5_000
        // Expired, but still stored: the home screen's resume uses this to run enforce().
        assertFalse(state.isMaintenanceActive())
        assertTrue(state.hasStoredWindow())
        assertTrue(state.clearIfExpired())
        assertFalse(state.hasStoredWindow())
    }

    @Test
    fun firedAlarmOfTheCurrentWindowIsGone() {
        val after = alarmStateAfterFired(AlarmState.At(now), now)
        assertEquals(AlarmState.None, after)
        assertEquals(AlarmAction.Keep, maintenanceAlarmAction(0, now, after))
    }

    @Test
    fun oldAlarmFiringDoesNotHideTheNewWindowsAlarm() {
        // Alarm 1 fired, window 2 started (alarm 2 set) before the receiver ran, then window 2 was ended early.
        val after = alarmStateAfterFired(AlarmState.At(now + 1_800_000), now)
        assertEquals(AlarmState.At(now + 1_800_000), after)
        assertEquals(AlarmAction.Cancel, maintenanceAlarmAction(0, now, after))
    }

    @Test
    fun firedAlarmWithUnknownStateIsCancelledOrRescheduled() {
        // A new process (Unknown), a None after a cancel, or an unreadable extra: trust nothing.
        for (state in listOf(AlarmState.Unknown, AlarmState.None)) {
            assertEquals(AlarmState.Unknown, alarmStateAfterFired(state, now))
        }
        assertEquals(AlarmState.Unknown, alarmStateAfterFired(AlarmState.At(now), null))
        assertEquals(AlarmAction.Cancel, maintenanceAlarmAction(0, now, AlarmState.Unknown))
    }
}
