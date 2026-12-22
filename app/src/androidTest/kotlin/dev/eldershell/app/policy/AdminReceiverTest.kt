package dev.eldershell.app.policy

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * The admin receiver's wiring on the UI test emulator, which is never Device Owner: odd or empty intents and missing
 * extras are handled without a throw, and nothing is enforced (without an owner the receiver returns before it asks
 * for an asynchronous result, which outside a real broadcast does not exist).
 */
@RunWith(AndroidJUnit4::class)
class AdminReceiverTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)

    @After
    fun noListenerLeft() {
        DeviceOwnerSignal.listener = null
    }

    private fun notOwner() = assumeFalse("this device has a Device Owner", dpm.isDeviceOwnerApp(app.packageName))

    @Test
    fun oddIntentsNeverThrowAndEnforceNothing() {
        notOwner()
        val odd = listOf(
            Intent(),
            Intent(""),
            Intent("not.an.action"),
            Intent(DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED),
            Intent(DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED).putExtra("extra", Bundle()),
            Intent(DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED).putExtra(Intent.EXTRA_USER, "not a user"),
            Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED),
            Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_DISABLED),
            Intent(Intent.ACTION_BOOT_COMPLETED),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
        )
        for (intent in odd) AdminReceiver().onReceive(app, intent)
        assertFalse(dpm.isDeviceOwnerApp(app.packageName))
    }

    @Test
    fun theApplicationContextIsOptional() {
        notOwner()
        // A context without an application context (some test or wrapper contexts): the receiver falls back to it.
        val bare = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): android.content.Context? = null
        }
        AdminReceiver().onReceive(bare, Intent(DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED))
        AdminReceiver().onReceive(bare, Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED))
    }

    @Test
    fun theOwnerSignalContainsAFailingListener() {
        var calls = 0
        DeviceOwnerSignal.listener = {
            calls++
            error("home screen listener broke")
        }
        DeviceOwnerSignal.gained()
        DeviceOwnerSignal.gained()
        assertEquals(2, calls)
        DeviceOwnerSignal.listener = null
        DeviceOwnerSignal.gained()
        assertEquals(2, calls)
    }
}
