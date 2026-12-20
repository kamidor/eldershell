package dev.eldershell.app.ui

import dev.eldershell.app.settings.DeviceSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResetChangesValueTest {
    private val default = DeviceSettings.DEFAULTS.callVolumeTargetPercent

    @Test
    fun aResetOutsideTheAllowedRangeChangesNothingAndIsNotOffered() {
        // Minimum call volume 90 %: the start value is 90 % at least, so a reset to the default 80 % stays 90 %.
        assertFalse(resetChangesValue(value = 90, default = default, lowest = 90, highest = 100))
        assertFalse(resetChangesValue(value = 100, default = default, lowest = 100, highest = 100))
        // Above that minimum a reset lowers it to the minimum.
        assertTrue(resetChangesValue(value = 100, default = default, lowest = 90, highest = 100))
    }

    @Test
    fun aDefaultInsideTheRangeIsOfferedOnlyForAChangedValue() {
        assertFalse(resetChangesValue(value = default, default = default, lowest = 60, highest = 100))
        assertTrue(resetChangesValue(value = 70, default = default, lowest = 60, highest = 100))
        assertTrue(resetChangesValue(value = 3, default = 7, lowest = 1, highest = 30))
    }
}
