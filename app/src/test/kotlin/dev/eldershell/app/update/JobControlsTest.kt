package dev.eldershell.app.update

import dev.eldershell.app.work.JobControls
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JobControlsTest {
    @Test
    fun stoppingOneJobGivesUpOnlyItsOwnRun() {
        // The escape-end job stopped while the update job downloads.
        val controls = JobControls()
        val update = controls.start(UpdateScheduler.JOB_ID)
        val escapeEnd = controls.start(EscapeEndScheduler.JOB_ID)
        controls.stop(EscapeEndScheduler.JOB_ID)
        assertTrue(escapeEnd.isCancelled())
        assertFalse(update.isCancelled())
        // A new start of a job gets a new control; the stopped one stays stopped.
        val again = controls.start(EscapeEndScheduler.JOB_ID)
        assertFalse(again.isCancelled())
        assertTrue(escapeEnd.isCancelled())
        controls.stop(UpdateScheduler.JOB_ID)
        assertTrue(update.isCancelled())
        assertFalse(again.isCancelled())
        // A stop for a job that never started is nothing.
        controls.stop(42)
    }
}
