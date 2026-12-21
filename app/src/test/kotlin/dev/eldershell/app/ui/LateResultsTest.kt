package dev.eldershell.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LateResultsTest {
    @Test
    fun aResultActsOnlyInTheForegroundSessionItStartedIn() {
        assertTrue(lateResultMayAct(started = true, sessionAtStart = 3, sessionNow = 3))
        // Stopped now (Home, screen off, a call).
        assertFalse(lateResultMayAct(started = false, sessionAtStart = 3, sessionNow = 3))
        // Stopped meanwhile and back in the foreground: still dropped.
        assertFalse(lateResultMayAct(started = true, sessionAtStart = 3, sessionNow = 4))
        assertFalse(lateResultMayAct(started = false, sessionAtStart = 3, sessionNow = 4))
    }

    @Test
    fun theRightPinOpensTheAdminAreaOnlyFromTheShownPinScreenInTheSameSession() {
        assertTrue(pinCheckMayOpenAdmin(Screen.Pin, started = true, sessionAtStart = 0, sessionNow = 0))
        // ON_STOP moved the screen to Home while the check was hashing.
        assertFalse(pinCheckMayOpenAdmin(Screen.Home, started = true, sessionAtStart = 0, sessionNow = 0))
        assertFalse(pinCheckMayOpenAdmin(Screen.Home, started = false, sessionAtStart = 0, sessionNow = 1))
        // Still stopped, or stopped and started again, with the PIN screen shown.
        assertFalse(pinCheckMayOpenAdmin(Screen.Pin, started = false, sessionAtStart = 0, sessionNow = 0))
        assertFalse(pinCheckMayOpenAdmin(Screen.Pin, started = true, sessionAtStart = 0, sessionNow = 1))
        // Any other screen: Back, Home or the admin area already open.
        listOf(Screen.AllContacts, Screen.Apps, Screen.DialPad, Screen.Admin, Screen.ManageApps).forEach {
            assertFalse(it.key, pinCheckMayOpenAdmin(it, started = true, sessionAtStart = 0, sessionNow = 0))
        }
    }

    @Test
    fun thePinIsNeededUnlessThePromptIsSwitchedOff_andWhenTheSwitchCannotBeRead() {
        assertTrue(pinNeeded { true })
        assertFalse(pinNeeded { false })
        assertTrue(pinNeeded { throw IllegalStateException("unreadable") })
    }
}
