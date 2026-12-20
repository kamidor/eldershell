package dev.eldershell.app.admin

import dev.eldershell.app.policy.DeviceValue
import dev.eldershell.app.policy.DeviceValueProblem
import dev.eldershell.app.policy.DeviceValueState
import dev.eldershell.app.policy.DeviceValueStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceValueIndicatorTest {
    private fun status(state: DeviceValueState, problem: DeviceValueProblem? = null) =
        DeviceValueStatus(DeviceValue.EMERGENCY_GESTURE, state, wanted = null, problem = problem)

    private fun indicator(
        state: DeviceValueState,
        deviceOwner: Boolean = true,
        maintenance: Boolean = false,
        escaped: Boolean = false,
    ) = deviceValueIndicator(status(state), deviceOwner, maintenance, escaped)

    @Test
    fun onlyAManagedGrantedValueThatDiffersIsDrift() {
        assertEquals(Indicator.OK, indicator(DeviceValueState.SET))
        assertEquals(Indicator.DRIFT, indicator(DeviceValueState.DIFFERS))
        // A missing grant is a setup step, not a fault; not managed is never a problem.
        assertEquals(Indicator.NOT_APPLICABLE, indicator(DeviceValueState.PERMISSION_MISSING))
        assertEquals(Indicator.NOT_MANAGED, indicator(DeviceValueState.NOT_MANAGED))
        assertEquals(Indicator.NOT_MANAGED, indicator(DeviceValueState.NOT_MANAGED, deviceOwner = false))
        // A key this build cannot read: unknown, not drift.
        assertEquals(Indicator.UNKNOWN, indicator(DeviceValueState.UNREADABLE))
    }

    @Test
    fun withoutDeviceOwnerNothingIsKept() {
        for (state in listOf(DeviceValueState.SET, DeviceValueState.DIFFERS, DeviceValueState.PERMISSION_MISSING)) {
            assertEquals(Indicator.NO_DEVICE_OWNER, indicator(state, deviceOwner = false))
        }
        // Also a key this build cannot read (a release build after the release), with or without a failed write, in
        // maintenance and during the escape: the row then promises no write.
        for (problem in listOf(null, DeviceValueProblem.WRITE_FAILED)) {
            for ((maintenance, escaped) in listOf(false to false, true to false, false to true)) {
                assertEquals(
                    Indicator.NO_DEVICE_OWNER,
                    deviceValueIndicator(status(DeviceValueState.UNREADABLE, problem), false, maintenance, escaped),
                )
            }
        }
    }

    @Test
    fun maintenancePausesAndTheEscapeIsAFault() {
        assertEquals(Indicator.PAUSED_MAINTENANCE, indicator(DeviceValueState.DIFFERS, maintenance = true))
        assertEquals(Indicator.OK, indicator(DeviceValueState.SET, maintenance = true))
        assertEquals(Indicator.DRIFT, indicator(DeviceValueState.DIFFERS, escaped = true))
        assertEquals(Indicator.DRIFT, indicator(DeviceValueState.DIFFERS, maintenance = true, escaped = true))
    }

    @Test
    fun aKeyThatCannotBeReadIsADeviationOnlyOnceItsWriteFailed() {
        fun unreadable(problem: DeviceValueProblem?, maintenance: Boolean = false, escaped: Boolean = false) =
            deviceValueIndicator(status(DeviceValueState.UNREADABLE, problem), true, maintenance, escaped)
        assertEquals(Indicator.UNKNOWN, unreadable(null))
        assertEquals(Indicator.DRIFT, unreadable(DeviceValueProblem.WRITE_FAILED))
        // Paused in maintenance, with or without a failed write: it is written again afterwards.
        assertEquals(Indicator.PAUSED_MAINTENANCE, unreadable(null, maintenance = true))
        assertEquals(Indicator.PAUSED_MAINTENANCE, unreadable(DeviceValueProblem.WRITE_FAILED, maintenance = true))
        // During the escape nothing is written: unknown, and a failed write stays a deviation.
        assertEquals(Indicator.UNKNOWN, unreadable(null, escaped = true))
        assertEquals(Indicator.DRIFT, unreadable(DeviceValueProblem.WRITE_FAILED, escaped = true))
        val snap = AdminSnapshot(
            deviceOwner = true,
            policy = emptyList(),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
            deviceValues = listOf(status(DeviceValueState.UNREADABLE, DeviceValueProblem.WRITE_FAILED)),
        )
        assertEquals(
            listOf(StatusEntry(StatusArea.DEVICE_VALUE, "emergency_gesture", Indicator.DRIFT)),
            statusSummary(statusEntries(snap)).drifting,
        )
    }

    @Test
    fun theStatusCardCountsADifferingValue() {
        val snap = AdminSnapshot(
            deviceOwner = true,
            policy = emptyList(),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
            deviceValues = listOf(
                status(DeviceValueState.DIFFERS, DeviceValueProblem.NOT_KEPT),
                DeviceValueStatus(DeviceValue.FONT_SCALE, DeviceValueState.NOT_MANAGED, null),
                DeviceValueStatus(DeviceValue.AUTO_ROTATE, DeviceValueState.PERMISSION_MISSING, null),
            ),
        )
        val drifting = statusSummary(statusEntries(snap)).drifting
        assertEquals(listOf(StatusEntry(StatusArea.DEVICE_VALUE, "emergency_gesture", Indicator.DRIFT)), drifting)
        // In maintenance the same value is paused, not counted.
        val paused = statusSummary(statusEntries(snap.copy(maintenanceRemainingMillis = 60_000))).drifting
        assertEquals(emptyList<StatusEntry>(), paused.filter { it.area == StatusArea.DEVICE_VALUE })
    }
}
