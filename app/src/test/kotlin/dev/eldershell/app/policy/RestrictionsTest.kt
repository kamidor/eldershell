package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionsTest {
    @Test
    fun containsExactlyTheAgreedRestrictions() {
        assertEquals(
            setOf(
                "no_airplane_mode",
                "no_config_mobile_networks",
                "no_config_wifi",
                "no_change_wifi_state",
                "no_factory_reset",
                "no_safe_boot",
                "no_add_user",
                "no_config_locale",
            ),
            Restrictions.USER_RESTRICTIONS.toSet(),
        )
        assertEquals(8, Restrictions.USER_RESTRICTIONS.size)
    }

    @Test
    fun neverContainsForbiddenRestrictions() {
        // no_adjust_volume mutes the phone; installing apps must stay possible.
        for (forbidden in listOf("no_adjust_volume", "no_install_apps", "no_install_unknown_sources")) {
            assertFalse(forbidden, forbidden in Restrictions.USER_RESTRICTIONS)
        }
    }

    @Test
    fun uninstallBlockAlwaysIncludesOwnPackageFirst() {
        assertEquals(listOf("own", "signal"), Restrictions.uninstallBlockedPackages("own", listOf("signal")))
        assertEquals(listOf("own"), Restrictions.uninstallBlockedPackages("own", emptyList()))
        assertEquals(listOf("own", "signal"), Restrictions.uninstallBlockedPackages("own", listOf("signal", "own")))
    }

    @Test
    fun userControlDisabledIsOwnPackageThenTheConfiguredList() {
        assertEquals(
            listOf("own", "signal"),
            Restrictions.userControlDisabledPackages("own", listOf("signal", "signal")),
        )
        assertEquals(listOf("own"), Restrictions.userControlDisabledPackages("own", listOf("own")))
    }

    @Test
    fun selfGrantedPermissionsDependOnSdk() {
        val base = listOf("android.permission.READ_CONTACTS", "android.permission.CALL_PHONE")
        val notifications = "android.permission.POST_NOTIFICATIONS"
        val phoneState = "android.permission.READ_PHONE_STATE"
        val callLog = "android.permission.READ_CALL_LOG"
        assertEquals(base + phoneState + callLog, Restrictions.selfGrantedPermissions(31, missedCalls = true))
        assertEquals(base + phoneState + callLog, Restrictions.selfGrantedPermissions(32, missedCalls = true))
        assertEquals(
            base + notifications + phoneState + callLog,
            Restrictions.selfGrantedPermissions(33, missedCalls = true),
        )
        assertEquals(
            base + notifications + phoneState + callLog,
            Restrictions.selfGrantedPermissions(36, missedCalls = true),
        )
    }

    @Test
    fun callLogPermissionFollowsTheMissedCallSwitch() {
        val on = Restrictions.selfGrantedPermissions(35, missedCalls = true)
        val off = Restrictions.selfGrantedPermissions(35, missedCalls = false)
        assertTrue("android.permission.READ_CALL_LOG" in on)
        assertFalse("android.permission.READ_CALL_LOG" in off)
        // One policy item (and one release step) less when the markers are off.
        assertEquals(on.size - 1, off.size)
        assertEquals(on - "android.permission.READ_CALL_LOG", off)
        assertEquals(
            listOf(
                "android.permission.READ_CONTACTS",
                "android.permission.CALL_PHONE",
                "android.permission.READ_PHONE_STATE",
            ),
            Restrictions.selfGrantedPermissions(32, missedCalls = false),
        )
    }
}
