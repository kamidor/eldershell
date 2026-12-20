package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyStateTest {
    private val max = 30 * 60_000L
    private val store = FakeStore()

    // 2 h 15 min after boot, 17th boot of the device.
    private val clock = FakeClock(elapsed = 8_100_000L, boot = 17)
    private val state = PolicyState(store, clock, max)

    @Test
    fun inactiveByDefault() {
        assertEquals(0, state.maintenanceRemainingMillis())
        assertFalse(state.isMaintenanceActive())
        assertFalse(state.clearIfExpired())
    }

    @Test
    fun partialProgress() {
        assertTrue(state.startMaintenance())
        assertEquals(max, state.maintenanceRemainingMillis())
        clock.elapsed += 12 * 60_000L
        assertEquals(18 * 60_000L, state.maintenanceRemainingMillis())
        assertTrue(state.isMaintenanceActive())
        assertFalse(state.clearIfExpired())
    }

    @Test
    fun exactlyAtExpiry() {
        state.startMaintenance()
        clock.elapsed += max - 1
        assertEquals(1, state.maintenanceRemainingMillis())
        clock.elapsed += 1
        assertEquals(0, state.maintenanceRemainingMillis())
        assertTrue(state.clearIfExpired())
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun rebootEndsMaintenance() {
        state.startMaintenance()
        // New boot: elapsed restarts near zero and the boot count goes up.
        clock.elapsed = 40_000L
        clock.boot = 18
        assertEquals(0, state.maintenanceRemainingMillis())
        assertTrue(state.clearIfExpired())
    }

    @Test
    fun rebootWithSmallElapsedButSameDeadlineWindowStillEnds() {
        // Even if the new boot's elapsed time would fall inside the old window, the boot count decides.
        clock.elapsed = 60_000L
        state.startMaintenance()
        clock.boot = 18
        clock.elapsed = 70_000L
        assertEquals(0, state.maintenanceRemainingMillis())
    }

    @Test
    fun unreadableBootCountFailsClosed() {
        assertFalse(PolicyState(store, FakeClock(8_100_000L, null), max).startMaintenance())
        assertTrue(store.values.isEmpty())
        state.startMaintenance()
        clock.boot = null
        assertEquals(0, state.maintenanceRemainingMillis())
    }

    @Test
    fun durationIsClampedToMaximum() {
        state.startMaintenance(10 * max)
        assertEquals(max, state.maintenanceRemainingMillis())
    }

    @Test
    fun shorterWindow() {
        state.startMaintenance(20_000)
        clock.elapsed += 19_999
        assertTrue(state.isMaintenanceActive())
        clock.elapsed += 1
        assertFalse(state.isMaintenanceActive())
    }

    @Test
    fun zeroOrNegativeDurationMeansNoMaintenance() {
        assertFalse(state.startMaintenance(0))
        assertFalse(state.startMaintenance(-5_000))
        assertEquals(0, state.maintenanceRemainingMillis())
    }

    @Test
    fun endClearsImmediately() {
        state.startMaintenance()
        assertTrue(state.endMaintenance())
        assertEquals(0, state.maintenanceRemainingMillis())
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun negativeStoredValuesAreExpiredAndReset() {
        store.values["maintenance_deadline_elapsed"] = -1L
        store.values["maintenance_boot_count"] = 17L
        assertEquals(0, state.maintenanceRemainingMillis())
        assertTrue(state.clearIfExpired())
        assertTrue(store.values.isEmpty())

        store.values["maintenance_deadline_elapsed"] = 8_200_000L
        store.values["maintenance_boot_count"] = -3L
        assertEquals(0, state.maintenanceRemainingMillis())
        assertTrue(state.clearIfExpired())
    }

    @Test
    fun implausiblyLongRemainingIsExpired() {
        store.values["maintenance_deadline_elapsed"] = clock.elapsed + max + 1
        store.values["maintenance_boot_count"] = 17L
        assertEquals(0, state.maintenanceRemainingMillis())
        assertTrue(state.clearIfExpired())
    }

    @Test
    fun wrongTypeIsTreatedAsMissingAndRemoved() {
        store.values["maintenance_deadline_elapsed"] = "garbage"
        store.values["maintenance_boot_count"] = 17L
        assertEquals(0, state.maintenanceRemainingMillis())
        assertFalse(store.values.containsKey("maintenance_deadline_elapsed"))
        assertTrue(state.clearIfExpired())
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun onlyDeadlineWrittenIsNoMaintenance() {
        store.values["maintenance_deadline_elapsed"] = clock.elapsed + 60_000L
        assertEquals(0, state.maintenanceRemainingMillis())
    }

    @Test
    fun failedWriteReportsFalse() {
        store.failWrites = true
        assertFalse(state.startMaintenance())
        assertEquals(0, state.maintenanceRemainingMillis())
    }

    @Test
    fun survivesNewInstanceInSameBoot() {
        state.startMaintenance()
        clock.elapsed += 1_000
        assertEquals(max - 1_000, PolicyState(store, clock, max).maintenanceRemainingMillis())
    }

    @Test
    fun flags() {
        assertFalse(state.isHomeApplied())
        assertFalse(state.isEscaped())
        state.setHomeApplied(true)
        state.setEscaped(true)
        assertTrue(state.isHomeApplied())
        assertTrue(state.isEscaped())
        state.setHomeApplied(false)
        state.setEscaped(false)
        assertFalse(state.isHomeApplied())
        assertFalse(state.isEscaped())
        store.values["crash_escaped"] = "x"
        assertFalse(state.isEscaped())
    }

    @Test
    fun maintenanceWindowIsOneBatchWrite() {
        assertTrue(state.startMaintenance())
        assertEquals(1, store.batchWrites)
        assertEquals(clock.elapsed + max, store.values["maintenance_deadline_elapsed"])
        assertEquals(17L, store.values["maintenance_boot_count"])
    }

    @Test
    fun homeFlagIsWrittenOnlyOnChange() {
        state.setHomeApplied(true)
        store.failWrites = true
        // Unchanged: no write needed, so no failure either.
        assertTrue(state.setHomeApplied(true))
        assertFalse(state.setHomeApplied(false))
    }

    @Test
    fun neverThrowsWithThrowingStore() {
        val broken = PolicyState(ThrowingStore(), clock, max)
        assertFalse(broken.startMaintenance())
        assertEquals(0, broken.maintenanceRemainingMillis())
        assertFalse(broken.isMaintenanceActive())
        assertFalse(broken.clearIfExpired())
        assertFalse(broken.endMaintenance())
        assertFalse(broken.isHomeApplied())
        assertFalse(broken.setHomeApplied(true))
        assertFalse(broken.isEscaped())
        assertFalse(broken.setEscaped(true))
    }

    @Test
    fun throwingClockFailsClosed() {
        val broken = PolicyState(store, ThrowingClock(), max)
        assertFalse(broken.startMaintenance())
        assertEquals(0, broken.maintenanceRemainingMillis())
        // A window stored with a working clock is not trusted with a broken one.
        assertTrue(state.startMaintenance())
        assertEquals(0, broken.maintenanceRemainingMillis())
    }
}
