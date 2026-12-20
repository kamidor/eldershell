package dev.eldershell.app.call

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallerTest {
    private val started = mutableListOf<Pair<String, String>>()

    private fun start(plan: CallPlan, emergency: Boolean = false, failing: Set<String> = emptySet()) =
        Caller.start(plan, isEmergency = { emergency }) { action, number ->
            started += action to number
            if (action in failing) throw IllegalStateException("refused")
        }

    @Test
    fun aDirectCallIsPlacedAndAnEmergencyNumberOnlyDialled() {
        start(CallPlan.Direct("0301234567"))
        start(CallPlan.Direct("0301234567"), emergency = true)
        start(CallPlan.OpenDialer("112"))
        assertEquals(
            listOf(
                Intent.ACTION_CALL to "0301234567",
                Intent.ACTION_DIAL to "0301234567",
                Intent.ACTION_DIAL to "112",
            ),
            started,
        )
    }

    @Test
    fun anyFailureOfTheCallFallsBackToTheDialerAndNothingThrows() {
        start(CallPlan.Direct("0301234567"), failing = setOf(Intent.ACTION_CALL))
        assertEquals(listOf(Intent.ACTION_CALL to "0301234567", Intent.ACTION_DIAL to "0301234567"), started)
        started.clear()
        start(CallPlan.Direct("0301234567"), failing = setOf(Intent.ACTION_CALL, Intent.ACTION_DIAL))
        start(CallPlan.OpenDialer("112"), failing = setOf(Intent.ACTION_DIAL))
        assertEquals(3, started.size)
    }

    @Test
    fun anEmergencyCheckThatThrowsDoesNotThrow() {
        Caller.start(CallPlan.Direct("0301234567"), isEmergency = { error("no telephony") }) { action, number ->
            started += action to number
        }
        assertEquals(listOf(Intent.ACTION_CALL to "0301234567"), started)
    }

    // --- DoubleCallGuard ---

    private val guard = DoubleCallGuard(1_500)

    @Test
    fun aSecondDirectCallWithinTheWindowIsIgnored() {
        assertTrue(guard.allow(CallPlan.Direct("0301234567"), 10_000))
        assertFalse(guard.allow(CallPlan.Direct("0307654321"), 11_499))
        assertTrue(guard.allow(CallPlan.Direct("0307654321"), 11_500))
    }

    @Test
    fun theSystemDialerIsNeverHeldBackAndDoesNotArmTheGuard() {
        assertTrue(guard.allow(CallPlan.Direct("0301234567"), 10_000))
        // An emergency number right after a call still reaches the dialer.
        assertTrue(guard.allow(CallPlan.OpenDialer("112"), 10_100))
        assertTrue(guard.allow(CallPlan.OpenDialer("112"), 10_200))
        // A dialer opened first does not hold back the next direct call.
        val other = DoubleCallGuard(1_500)
        assertTrue(other.allow(CallPlan.OpenDialer("112"), 10_000))
        assertTrue(other.allow(CallPlan.Direct("0301234567"), 10_100))
    }

    @Test
    fun aDirectNumberThePhoneKnowsAsEmergencyIsNeverHeldBack() {
        assertTrue(guard.allow(CallPlan.Direct("0301234567"), 10_000))
        assertTrue(guard.allow(CallPlan.Direct("115"), 10_100) { it == "115" })
        // A failing check lets it through; it did not arm the guard either.
        assertTrue(guard.allow(CallPlan.Direct("116117"), 10_200) { error("no telephony") })
        assertFalse(guard.allow(CallPlan.Direct("0307654321"), 10_300) { it == "115" })
    }
}
