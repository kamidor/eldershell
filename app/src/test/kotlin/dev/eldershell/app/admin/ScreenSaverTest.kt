package dev.eldershell.app.admin

import androidx.compose.runtime.saveable.SaverScope
import dev.eldershell.app.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSaverTest {
    private val scope = SaverScope { true }

    private fun roundTrip(screen: Screen): Screen? = with(Screen.Saver) {
        val saved = scope.save(screen)
        restore(saved!!)
    }

    @Test
    fun pinAndAdminAreNeverRestored() {
        assertEquals(Screen.Home, roundTrip(Screen.Pin))
        assertEquals(Screen.Home, roundTrip(Screen.Admin))
        assertEquals(Screen.Home, roundTrip(Screen.ManageApps))
    }

    @Test
    fun otherScreensRoundTrip() {
        assertEquals(Screen.Home, roundTrip(Screen.Home))
        assertEquals(Screen.AllContacts, roundTrip(Screen.AllContacts))
        assertEquals(Screen.Apps, roundTrip(Screen.Apps))
        assertEquals(Screen.DialPad, roundTrip(Screen.DialPad))
    }

    // The exhaustive `when` stops compiling when a Screen is added, forcing a decision about restoring it.
    private fun all(): List<Screen> = listOf(
        Screen.Home,
        Screen.AllContacts,
        Screen.Apps,
        Screen.DialPad,
        Screen.Pin,
        Screen.Admin,
        Screen.ManageApps,
    )
        .onEach { s ->
            when (s) {
                Screen.Home, Screen.AllContacts, Screen.Apps, Screen.DialPad,
                Screen.Pin, Screen.Admin, Screen.ManageApps,
                -> Unit
            }
        }

    @Test
    fun everyScreenSavesAndRestoresToAScreenThatMayBeRestored() {
        all().forEach {
            val restored = roundTrip(it)
            assertEquals(it.toString(), if (it.isAdminArea) Screen.Home else it, restored)
        }
    }

    // Literal on purpose: a screen that joins or leaves the admin area (left on ON_STOP, reported to the activity,
    // never restored) is a decision, not a side effect.
    @Test
    fun adminAreaIsExactlyPinAdminAndManageApps() {
        all().forEach {
            when (it) {
                Screen.Pin, Screen.Admin, Screen.ManageApps -> assertTrue(it.toString(), it.isAdminArea)
                Screen.Home, Screen.AllContacts, Screen.Apps, Screen.DialPad,
                -> assertFalse(it.toString(), it.isAdminArea)
            }
        }
    }

    @Test
    fun unknownKeyFallsBackToHome() {
        assertEquals(Screen.Home, with(Screen.Saver) { restore("garbage") })
    }
}
