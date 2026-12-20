package dev.eldershell.app.policy

import android.Manifest
import android.os.Build
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** The pure lists use literal keys; check them against the platform. Needs no Device Owner. */
@RunWith(AndroidJUnit4::class)
class RestrictionsKeysTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun restrictionKeysMatchPlatformConstants() {
        assertEquals(
            listOf(
                UserManager.DISALLOW_AIRPLANE_MODE,
                UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS,
                UserManager.DISALLOW_CONFIG_WIFI,
                UserManager.DISALLOW_CHANGE_WIFI_STATE,
                UserManager.DISALLOW_FACTORY_RESET,
                UserManager.DISALLOW_SAFE_BOOT,
                UserManager.DISALLOW_ADD_USER,
                UserManager.DISALLOW_CONFIG_LOCALE,
            ),
            Restrictions.USER_RESTRICTIONS,
        )
        assertFalse(UserManager.DISALLOW_ADJUST_VOLUME in Restrictions.USER_RESTRICTIONS)
        assertFalse(UserManager.DISALLOW_INSTALL_APPS in Restrictions.USER_RESTRICTIONS)
    }

    @Test
    fun permissionNamesMatchPlatformAndExistOnThisSdk() {
        assertEquals(Manifest.permission.READ_CONTACTS, Restrictions.READ_CONTACTS)
        assertEquals(Manifest.permission.CALL_PHONE, Restrictions.CALL_PHONE)
        assertEquals(Manifest.permission.POST_NOTIFICATIONS, Restrictions.POST_NOTIFICATIONS)
        assertEquals(Manifest.permission.READ_CALL_LOG, Restrictions.READ_CALL_LOG)
        assertEquals(Manifest.permission.READ_PHONE_STATE, Restrictions.READ_PHONE_STATE)
        for (permission in Restrictions.selfGrantedPermissions(Build.VERSION.SDK_INT, Config.SHOW_MISSED_CALLS)) {
            assertNotNull(permission, context.packageManager.getPermissionInfo(permission, 0))
        }
    }

    @Test
    fun withoutDeviceOwnerEverythingReportsNotDeviceOwner() {
        val applier = PolicyApplier(context)
        assertFalse(applier.isDeviceOwner())
        assertEquals(emptySet<String>(), applier.enforce())
        val results = applier.apply()
        // 8 restrictions, HOME, 2 uninstall blocks, 2 user control, permissions, crash escape.
        val permissions = Restrictions.selfGrantedPermissions(Build.VERSION.SDK_INT, Config.SHOW_MISSED_CALLS).size
        assertEquals(14 + permissions, results.size)
        assertEquals(setOf(PolicyResult.State.NOT_DEVICE_OWNER), results.map { it.state }.toSet())
        assertEquals(results, applier.status())
        assertEquals(ReleaseResult(false, emptyList()), applier.releaseDeviceOwner())
    }
}
