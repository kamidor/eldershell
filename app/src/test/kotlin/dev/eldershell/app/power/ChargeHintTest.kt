package dev.eldershell.app.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargeHintTest {
    private fun on(percent: Int?) = BatteryReading(percent, charging = false)
    private fun plugged(percent: Int?) = BatteryReading(percent, charging = true)
    private fun show(reading: BatteryReading?, wasShown: Boolean = false, threshold: Int = 20) =
        showChargeHint(reading, wasShown, threshold)

    @Test
    fun showsBelowTheThresholdOnly() {
        assertTrue(show(on(19)))
        assertTrue(show(on(0)))
        assertFalse(show(on(20)))
        assertFalse(show(on(80)))
    }

    @Test
    fun chargingHidesAtOnce() {
        assertFalse(show(plugged(5)))
        assertFalse(show(plugged(5), wasShown = true))
    }

    @Test
    fun hysteresisKeepsTheHintUntilClearlyAbove() {
        // Shown at 19: a jitter to 20, 21 or 22 keeps it; 23 ends it.
        assertTrue(show(on(20), wasShown = true))
        assertTrue(show(on(22), wasShown = true))
        assertFalse(show(on(20 + CHARGE_HINT_HYSTERESIS_PERCENT), wasShown = true))
        // Not shown yet: 20 to 22 do not start it.
        assertFalse(show(on(22)))
    }

    @Test
    fun sequenceDoesNotFlicker() {
        var shown = false
        val seen = listOf(21, 20, 19, 20, 19, 20, 21, 22, 23, 22, 19).map {
            shown = showChargeHint(on(it), shown, 20)
            shown
        }
        assertEquals(listOf(false, false, true, true, true, true, true, true, false, false, true), seen)
    }

    @Test
    fun thresholdZeroOrLessSwitchesItOff() {
        assertFalse(show(on(1), threshold = 0))
        assertFalse(show(on(1), wasShown = true, threshold = 0))
        assertFalse(show(on(1), threshold = -5))
    }

    @Test
    fun unknownLevelOrNoBatteryHides() {
        assertFalse(show(on(null)))
        assertFalse(show(on(null), wasShown = true))
        assertFalse(show(null, wasShown = true))
    }

    @Test
    fun readingFromBroadcastExtras() {
        assertEquals(BatteryReading(19, false), batteryReading(present = true, level = 19, scale = 100, plugged = 0))
        assertEquals(BatteryReading(50, false), batteryReading(present = true, level = 5, scale = 10, plugged = 0))
        // Any plugged-in source (AC 1, USB 2, wireless 4, dock 8) is charging.
        assertEquals(BatteryReading(10, true), batteryReading(present = true, level = 10, scale = 100, plugged = 2))
        assertEquals(BatteryReading(10, true), batteryReading(present = true, level = 10, scale = 100, plugged = 4))
    }

    @Test
    fun brokenExtrasGiveAnUnknownLevel() {
        assertEquals(BatteryReading(null, false), batteryReading(present = true, level = -1, scale = 100, plugged = 0))
        assertEquals(BatteryReading(null, false), batteryReading(present = true, level = 10, scale = 0, plugged = 0))
        assertEquals(BatteryReading(null, false), batteryReading(present = true, level = 10, scale = -1, plugged = 0))
        assertEquals(100, batteryReading(present = true, level = 150, scale = 100, plugged = 0)!!.percent)
        assertNull(batteryReading(present = false, level = 10, scale = 100, plugged = 0))
    }
}
