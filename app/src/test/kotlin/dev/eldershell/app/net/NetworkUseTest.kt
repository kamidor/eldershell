package dev.eldershell.app.net

import dev.eldershell.app.net.NetworkState.METERED_OTHER
import dev.eldershell.app.net.NetworkState.METERED_WIFI
import dev.eldershell.app.net.NetworkState.NONE
import dev.eldershell.app.net.NetworkState.UNMETERED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkUseTest {
    private val waits = NetworkUse.WAITS_FOR_UNMETERED
    private val none = NetworkUse.NO_NETWORK

    @Test
    fun onlyAnUnmeteredNetworkWhileTheSettingIsOn() {
        assertNull(NetworkUse.problem(onlyUnmetered = true, state = UNMETERED))
        assertEquals(waits, NetworkUse.problem(onlyUnmetered = true, state = METERED_WIFI))
        assertEquals(waits, NetworkUse.problem(onlyUnmetered = true, state = METERED_OTHER))
        // No active network, or one that cannot be read: held back as well, and said so.
        assertEquals(none, NetworkUse.problem(onlyUnmetered = true, state = NONE))
    }

    @Test
    fun settingsThatCannotBeReadCountAsOn() {
        assertEquals(waits, NetworkUse.problem(onlyUnmetered = null, state = METERED_OTHER))
        assertEquals(none, NetworkUse.problem(onlyUnmetered = null, state = NONE))
        assertNull(NetworkUse.problem(onlyUnmetered = null, state = UNMETERED))
    }

    @Test
    fun withTheSettingOffEveryNetworkMayBeUsed() {
        for (state in NetworkState.entries) {
            assertNull(NetworkUse.problem(onlyUnmetered = false, state = state))
            assertNull(NetworkUse.problem(onlyUnmetered = false, state = state, meteredAllowed = true))
        }
    }

    @Test
    fun theAdminsAllowanceLetsThisOneRunUseAMeteredNetworkButNotNoNetwork() {
        for (setting in listOf(true, null)) {
            for (state in listOf(METERED_WIFI, METERED_OTHER)) {
                assertNull(NetworkUse.problem(setting, state, meteredAllowed = true))
                assertEquals(waits, NetworkUse.problem(setting, state, meteredAllowed = false))
            }
            assertEquals(none, NetworkUse.problem(setting, NONE, meteredAllowed = true))
        }
    }

    @Test
    fun trafficIsPinnedToTheUnmeteredNetworkExactlyWhileTheRuleHolds() {
        assertTrue(NetworkUse.pinsToUnmetered(onlyUnmetered = true, meteredAllowed = false))
        assertTrue(NetworkUse.pinsToUnmetered(onlyUnmetered = null, meteredAllowed = false))
        assertFalse(NetworkUse.pinsToUnmetered(onlyUnmetered = true, meteredAllowed = true))
        assertFalse(NetworkUse.pinsToUnmetered(onlyUnmetered = false, meteredAllowed = false))
    }

    @Test
    fun theReasonsAreFixedIdsWithoutANetworkName() {
        // Stored under the updater's last_blocked and mapped to words in the admin area: never renamed.
        assertEquals("no_unmetered_network", NetworkUse.WAITS_FOR_UNMETERED)
        assertEquals("no_network", NetworkUse.NO_NETWORK)
    }
}
