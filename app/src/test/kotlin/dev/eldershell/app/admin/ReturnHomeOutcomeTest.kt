package dev.eldershell.app.admin

import dev.eldershell.app.guard.ReturnHomeSkip
import org.junit.Assert.assertEquals
import org.junit.Test

class ReturnHomeOutcomeTest {
    @Test
    fun startsAndDeferralsReadAsShownOrWaiting() {
        assertEquals(ReturnHomeOutcome.SHOWN, returnHomeOutcome("started"))
        assertEquals(ReturnHomeOutcome.SHOWN_AT_UNLOCK, returnHomeOutcome("deferred_started"))
        assertEquals(ReturnHomeOutcome.WAITING_FOR_UNLOCK, returnHomeOutcome("deferred"))
        assertEquals(ReturnHomeOutcome.START_FAILED, returnHomeOutcome("start_failed"))
        assertEquals(ReturnHomeOutcome.START_FAILED, returnHomeOutcome("deferred_start_failed"))
        assertEquals(ReturnHomeOutcome.START_FAILED, returnHomeOutcome("not_arrived"))
        assertEquals(ReturnHomeOutcome.START_FAILED, returnHomeOutcome("deferred_not_arrived"))
    }

    @Test
    fun lateEndsAreTooLateAndExpiredDeferralsSaySo() {
        for (id in listOf("stale", "skipped:late")) {
            assertEquals(id, ReturnHomeOutcome.TOO_LATE, returnHomeOutcome(id))
        }
        assertEquals(ReturnHomeOutcome.EXPIRED, returnHomeOutcome("deferred_expired"))
    }

    @Test
    fun cancelledAndDroppedReturnsNameTheReason() {
        for (prefix in listOf("cancelled:", "deferred_dropped:")) {
            assertEquals(ReturnHomeOutcome.PHONE_USED, returnHomeOutcome(prefix + "own_action"))
            assertEquals(ReturnHomeOutcome.ADMIN_OPEN, returnHomeOutcome(prefix + "admin_open"))
        }
        assertEquals(ReturnHomeOutcome.ANOTHER_CALL, returnHomeOutcome("deferred_dropped:call"))
        assertEquals(ReturnHomeOutcome.NOT_SHOWN, returnHomeOutcome("deferred_dropped:call_state_unknown"))
        assertEquals(ReturnHomeOutcome.NOT_SHOWN, returnHomeOutcome("deferred_dropped:error"))
    }

    @Test
    fun everySkipReasonHasAPlainText() {
        val expected = mapOf(
            ReturnHomeSkip.SETTINGS_NOT_LOADED to ReturnHomeOutcome.NOT_POSSIBLE,
            ReturnHomeSkip.SETTING_OFF to ReturnHomeOutcome.NOT_POSSIBLE,
            ReturnHomeSkip.ADMIN_OPEN to ReturnHomeOutcome.ADMIN_OPEN,
            ReturnHomeSkip.ALREADY_HOME to ReturnHomeOutcome.ALREADY_HOME,
            ReturnHomeSkip.USER_ACTED to ReturnHomeOutcome.PHONE_USED,
            ReturnHomeSkip.CRASH_ESCAPE to ReturnHomeOutcome.NOT_POSSIBLE,
            ReturnHomeSkip.MAINTENANCE to ReturnHomeOutcome.NOT_POSSIBLE,
            ReturnHomeSkip.NOT_DEVICE_OWNER to ReturnHomeOutcome.NOT_POSSIBLE,
            ReturnHomeSkip.NOT_HOME to ReturnHomeOutcome.NOT_POSSIBLE,
            ReturnHomeSkip.CALL_ACTIVE to ReturnHomeOutcome.ANOTHER_CALL,
            ReturnHomeSkip.CALL_STATE_UNKNOWN to ReturnHomeOutcome.NOT_SHOWN,
            ReturnHomeSkip.SCREEN_OFF to ReturnHomeOutcome.LOCKED,
            ReturnHomeSkip.LOCKED to ReturnHomeOutcome.LOCKED,
            ReturnHomeSkip.USER_LOCKED to ReturnHomeOutcome.LOCKED,
            ReturnHomeSkip.EMERGENCY_CALLBACK to ReturnHomeOutcome.EMERGENCY_CALLBACK,
        )
        assertEquals(ReturnHomeSkip.entries.toSet(), expected.keys)
        for ((skip, outcome) in expected) {
            assertEquals(skip.id, outcome, returnHomeOutcome("skipped:${skip.id}"))
            assertEquals(skip.id, outcome, returnHomeOutcome("deferred_skipped:${skip.id}"))
        }
    }

    @Test
    fun unknownIdsReadAsNotShown() {
        for (id in listOf("", "something_new", "skipped:", "skipped:something_new", ":")) {
            assertEquals(id, ReturnHomeOutcome.NOT_SHOWN, returnHomeOutcome(id))
        }
    }
}
