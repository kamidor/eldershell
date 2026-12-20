package dev.eldershell.app.ui

import dev.eldershell.app.R
import dev.eldershell.app.diag.EventKind
import org.junit.Assert.assertEquals
import org.junit.Test

class EventLabelTest {
    @Test
    fun anUpdateHeldBackAfterItsDownloadIsNoFailure() {
        for (reason in listOf("screen_on", "call_active", "cancelled")) {
            assertEquals(
                reason,
                R.string.event_update_not_started,
                eventLabel(EventKind.UPDATE_FAILED, "3 install_not_started $reason not_counted"),
            )
        }
        // Real failures, and older entries without the word, keep their label.
        for (message in listOf("3 verify_signer attempt=1/3", "3 no_result not_counted", "check:IOException", "")) {
            assertEquals(message, R.string.event_update_failed, eventLabel(EventKind.UPDATE_FAILED, message))
        }
        // Only that kind: another kind with the same words keeps its own label.
        assertEquals(
            R.string.event_update_installed,
            eventLabel(EventKind.UPDATE_INSTALLED, "3 install_not_started screen_on not_counted"),
        )
    }
}
