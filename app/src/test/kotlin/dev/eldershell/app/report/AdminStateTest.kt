package dev.eldershell.app.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** [adminState]: the admin area never takes a failed load's defaults for the stored state. */
class AdminStateTest {
    private val stopped = ReportState(setupNeeded = "http_401", stopIdentity = 7, setupNeededAt = 1000)

    /** A runner that, like `ReportRunner.state`, gives defaults while its load fails and keeps what it loaded. */
    private class Runner(var stored: ReportState?, var failLoads: Int) {
        private var cached: ReportState? = null

        fun state(): ReportState =
            cached ?: if (failLoads-- > 0) ReportState() else stored.also { cached = it } ?: ReportState()
    }

    @Test
    fun aFailedFirstLoadDoesNotHideAStoredStop() {
        val runner = Runner(stopped, failLoads = 1)
        assertEquals(stopped, adminState(runner::state) { runner.stored })
    }

    @Test
    fun theRunnerStillFailingShowsWhatTheStoreHolds() {
        val runner = Runner(stopped, failLoads = 2)
        assertEquals(stopped, adminState(runner::state) { runner.stored })
    }

    @Test
    fun anUnreadableStoreIsNull() {
        val runner = Runner(null, failLoads = 5)
        assertNull(adminState(runner::state) { null })
    }

    @Test
    fun anEmptyStoreIsTheDefaults() {
        val runner = Runner(ReportState(), failLoads = 0)
        assertEquals(ReportState(), adminState(runner::state) { ReportState() })
    }

    @Test
    fun aKnownStateIsTakenAsItIs() {
        val runner = Runner(stopped, failLoads = 0)
        var loads = 0
        assertSame(stopped, adminState(runner::state) { loads++; null })
        assertEquals(0, loads)
    }
}
