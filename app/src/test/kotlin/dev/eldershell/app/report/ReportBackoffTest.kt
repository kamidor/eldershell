package dev.eldershell.app.report

import dev.eldershell.app.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportBackoffTest {
    private val minute = 60_000L

    @Test
    fun theStepsGrowThenRepeatTheLast() {
        val steps = (1..9).map { ReportBackoff.delayMillis(it, 0.0) }
        assertEquals(listOf(2L, 5L, 15L, 30L, 60L, 180L, 360L, 360L, 360L).map { it * minute }, steps)
        assertEquals(2 * minute, ReportBackoff.delayMillis(0, 0.0))
    }

    @Test
    fun jitterAddsAtMostTenPercent() {
        assertEquals(66 * minute, ReportBackoff.delayMillis(5, 1.0))
        assertEquals(63 * minute, ReportBackoff.delayMillis(5, 0.5))
        // Out of range and NaN are clamped.
        assertEquals(66 * minute, ReportBackoff.delayMillis(5, 7.0))
        assertEquals(60 * minute, ReportBackoff.delayMillis(5, Double.NaN))
        assertEquals(60 * minute, ReportBackoff.delayMillis(5, -1.0))
    }

    @Test
    fun retryAfterWinsWhenLongerAndIsCapped() {
        assertEquals(2 * 60 * minute, ReportBackoff.delayMillis(1, 0.0, 7_200))
        assertEquals(2 * minute, ReportBackoff.delayMillis(1, 0.0, 30))
        assertEquals(Config.REPORT_RETRY_AFTER_MAX_MILLIS, ReportBackoff.delayMillis(1, 0.0, Long.MAX_VALUE))
        assertEquals(2 * minute, ReportBackoff.delayMillis(1, 0.0, -5))
    }

    @Test
    fun urgentRunsStopAfterTheLimit() {
        assertFalse(ReportBackoff.urgentStopped(Config.REPORT_MAX_URGENT_FAILURES - 1))
        assertTrue(ReportBackoff.urgentStopped(Config.REPORT_MAX_URGENT_FAILURES))
    }
}
