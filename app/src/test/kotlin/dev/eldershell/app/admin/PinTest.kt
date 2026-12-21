package dev.eldershell.app.admin

import dev.eldershell.app.admin.PinChecker.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinTest {
    private var now = 1_000L
    private val pin = PinChecker("4711", clock = { now })

    @Test
    fun rightPinIsAccepted() {
        assertEquals(Result.Correct, pin.check("4711"))
    }

    @Test
    fun wrongPinCountsDown() {
        assertEquals(Result.Wrong(2), pin.check("0000"))
        assertEquals(Result.Wrong(1), pin.check("1111"))
    }

    @Test
    fun thirdWrongPinLocksForThirtySeconds() {
        pin.check("0")
        pin.check("0")
        assertEquals(Result.Locked(30_000), pin.check("0"))
        now += 10_000
        assertEquals(20_000, pin.lockedRemainingMillis())
    }

    @Test
    fun rightPinIsRefusedWhileLocked() {
        repeat(3) { pin.check("0") }
        now += 29_999
        assertEquals(Result.Locked(1), pin.check("4711"))
    }

    @Test
    fun acceptedAfterThePause_andAttemptsStartAgain() {
        repeat(3) { pin.check("0") }
        now += 30_000
        assertEquals(0, pin.lockedRemainingMillis())
        assertEquals(Result.Wrong(2), pin.check("0"))
        assertEquals(Result.Correct, pin.check("4711"))
    }

    @Test
    fun rightPinResetsTheFailureCount() {
        pin.check("0")
        pin.check("0")
        assertEquals(Result.Correct, pin.check("4711"))
        assertEquals(Result.Wrong(2), pin.check("0"))
    }

    @Test
    fun wrongEntriesDuringLockDoNotExtendIt() {
        repeat(3) { pin.check("0") }
        now += 5_000
        assertEquals(Result.Locked(25_000), pin.check("0"))
        assertEquals(25_000, pin.lockedRemainingMillis())
    }

    @Test
    fun changeAcceptsAValidPin_andBothOldAndNewWorkWithTheInMemoryCredentials() {
        assertEquals(PinChecker.ChangeResult.Changed, pin.change("2580", "2580"))
        assertEquals(Result.Correct, pin.check("2580"))
        assertEquals(Result.Correct, pin.check("4711"))
    }

    @Test
    fun changeRefusesRuleViolations_withoutCountingThemAsWrongAttempts() {
        repeat(5) {
            assertEquals(PinChecker.ChangeResult.Refused(NewPinProblem.TRIVIAL), pin.change("1234", "1234"))
            assertEquals(PinChecker.ChangeResult.Refused(NewPinProblem.MISMATCH), pin.change("2580", "2581"))
            assertEquals(PinChecker.ChangeResult.Refused(NewPinProblem.LENGTH), pin.change("258", "258"))
        }
        assertEquals(0, pin.lockedRemainingMillis())
        assertEquals(Result.Wrong(2), pin.check("2580"))
    }

    @Test
    fun changeReportsAFailedStore() {
        val failing = PinChecker(
            credentials = object : PinCredentials {
                override fun matches(pin: String) = pin == "4711"
                override fun change(pin: String) = false
            },
            clock = { now },
        )
        assertEquals(PinChecker.ChangeResult.NotStored, failing.change("2580", "2580"))
    }

    @Test
    fun thePromptIsOnByDefault_andTheCheckerSwitchesIt() {
        assertTrue(pin.pinAsked())
        assertTrue(pin.setPinAsked(false))
        assertFalse(pin.pinAsked())
        // The PIN and the throttle are untouched.
        assertEquals(Result.Correct, pin.check("4711"))
        assertTrue(pin.setPinAsked(true))
        assertTrue(pin.pinAsked())
    }

    @Test
    fun credentialsWithoutTheSwitchAlwaysAsk_andRefuseToStoreIt() {
        val plain = PinChecker(
            credentials = object : PinCredentials {
                override fun matches(pin: String) = pin == "4711"
                override fun change(pin: String) = false
            },
            clock = { now },
        )
        assertFalse(plain.setPinAsked(false))
        assertTrue(plain.pinAsked())
    }

    @Test
    fun emptyConfiguredPinNeverMatches() {
        val empty = PinChecker("", clock = { now })
        assertEquals(Result.Wrong(2), empty.check(""))
    }
}
