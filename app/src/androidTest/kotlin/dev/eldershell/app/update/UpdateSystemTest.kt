package dev.eldershell.app.update

import android.app.job.JobScheduler
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.NetworkCapabilities
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.net.DefaultRoute
import dev.eldershell.app.net.HeldRoute
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.net.PinnedRoute
import dev.eldershell.app.net.SystemNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The updater's Android wiring on the UI test emulator (never Device Owner there). */
@RunWith(AndroidJUnit4::class)
class UpdateSystemTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val scheduler = app.getSystemService(JobScheduler::class.java)

    @Test
    fun schedulerKeepsExactlyOnePeriodicJob() {
        val pending = scheduler.getPendingJob(UpdateScheduler.JOB_ID)
        try {
            UpdateScheduler.sync(app, wanted = true, onlyUnmetered = true)
            val job = scheduler.getPendingJob(UpdateScheduler.JOB_ID)
            assertNotNull(job)
            job!!
            assertTrue(job.isPeriodic)
            assertTrue(job.isPersisted)
            assertEquals(UpdateScheduler.PERIOD_MILLIS, job.intervalMillis)
            assertEquals(UpdateJobService::class.java.name, job.service.className)
            UpdateScheduler.sync(app, wanted = true, onlyUnmetered = true)
            assertEquals(1, scheduler.allPendingJobs.count { it.id == UpdateScheduler.JOB_ID })
            UpdateScheduler.sync(app, wanted = false, onlyUnmetered = true)
            assertNull(scheduler.getPendingJob(UpdateScheduler.JOB_ID))
        } finally {
            restore(pending)
        }
    }

    @Test
    fun theJobFollowsOnlyOverWifi() {
        val pending = scheduler.getPendingJob(UpdateScheduler.JOB_ID)
        fun unmeteredOnly(): Boolean? = scheduler.getPendingJob(UpdateScheduler.JOB_ID)?.requiredNetwork
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        try {
            UpdateScheduler.sync(app, wanted = true, onlyUnmetered = false)
            assertEquals(false, unmeteredOnly())
            assertTrue(
                scheduler.getPendingJob(UpdateScheduler.JOB_ID)!!.requiredNetwork!!
                    .hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            )
            // Switched on: the scheduled job is replaced, not kept with its old requirement.
            UpdateScheduler.sync(app, wanted = true, onlyUnmetered = true)
            assertEquals(true, unmeteredOnly())
            assertEquals(1, scheduler.allPendingJobs.count { it.id == UpdateScheduler.JOB_ID })
            // Settings that cannot be read keep the scheduled job's requirement.
            UpdateScheduler.sync(app, wanted = true, onlyUnmetered = null)
            assertEquals(true, unmeteredOnly())
            UpdateScheduler.sync(app, wanted = true, onlyUnmetered = false)
            assertEquals(false, unmeteredOnly())
            UpdateScheduler.sync(app, wanted = true, onlyUnmetered = null)
            assertEquals(false, unmeteredOnly())
            // Without a scheduled job, unreadable settings mean Wi-Fi only.
            UpdateScheduler.sync(app, wanted = false, onlyUnmetered = null)
            UpdateScheduler.sync(app, wanted = true, onlyUnmetered = null)
            assertEquals(true, unmeteredOnly())
        } finally {
            restore(pending)
        }
    }

    @Test
    fun theActiveNetworkReadsAsAndroidSeesIt() {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val state = SystemNetwork.state(app)
        if (cm.activeNetwork == null) {
            assertEquals(NetworkState.NONE, state)
        } else {
            // Another reading of the same fact: Android's own "metered" answer for the active network.
            assertEquals(!cm.isActiveNetworkMetered, state == NetworkState.UNMETERED)
        }
    }

    @Test
    fun aRunWhileTheRuleHoldsIsPinnedToTheUnmeteredNetwork() {
        // Without the rule (setting off, or the admin's allowance): the default network.
        assertSame(DefaultRoute, SystemNetwork.route(app, onlyUnmetered = false, meteredAllowed = false))
        assertSame(DefaultRoute, SystemNetwork.route(app, onlyUnmetered = true, meteredAllowed = true))
        val route = SystemNetwork.route(app, onlyUnmetered = true, meteredAllowed = false)
        try {
            if (SystemNetwork.state(app) == NetworkState.UNMETERED) {
                // The test emulators' Wi-Fi is unmetered: pinned and watched, traffic may go.
                assertTrue(route is PinnedRoute)
                assertNull(route.problem())
                val conn = route.open(java.net.URL("http://127.0.0.1:9/"))
                assertTrue(conn is java.net.HttpURLConnection)
                (conn as java.net.HttpURLConnection).disconnect()
            } else {
                assertTrue(route is HeldRoute)
                assertTrue(route.problem() != null)
            }
        } finally {
            route.close()
        }
    }

    @Test
    fun aClosedRouteStopsWatchingTheNetwork() {
        // Android allows an app about 100 network callbacks: a route that did not unregister its own would run out.
        // The test emulator's Wi-Fi is unmetered: every route is pinned and watched.
        assertEquals(NetworkState.UNMETERED, SystemNetwork.state(app))
        repeat(150) {
            val route = SystemNetwork.route(app, onlyUnmetered = true, meteredAllowed = false)
            assertTrue("route $it is ${route.javaClass.simpleName}", route is PinnedRoute)
            assertTrue("route $it is not watched", (route as PinnedRoute).watching)
            route.close()
            // A second close unregisters nothing more (it would throw inside and be swallowed).
            route.close()
        }
        // A request like the route's own: it would be refused if the routes had used up the app's callbacks.
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val probe = object : android.net.ConnectivityManager.NetworkCallback() {}
        cm.registerNetworkCallback(android.net.NetworkRequest.Builder().clearCapabilities().build(), probe)
        cm.unregisterNetworkCallback(probe)
    }

    /** Puts the update job back as it was before the test: none, or the same network requirement. */
    private fun restore(pending: android.app.job.JobInfo?) {
        val unmetered = pending?.requiredNetwork?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        UpdateScheduler.sync(app, wanted = false, onlyUnmetered = null)
        if (pending != null) UpdateScheduler.sync(app, wanted = true, onlyUnmetered = unmetered ?: true)
    }

    @Test
    fun systemGateReadsThisPhone() {
        // The call state reader (Telecom and every SIM) needs it; without it the call state is unknown (null).
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(app.packageName, android.Manifest.permission.READ_PHONE_STATE)
        val inputs = SystemGate.read(app, NightWindow(2, 5))
        assertEquals(false, inputs.deviceOwner)
        assertEquals(true, inputs.userUnlocked)
        assertEquals(false, inputs.maintenance)
        assertEquals(false, inputs.callActive)
        assertTrue((inputs.freeBytes ?: -1) > 0)
        assertTrue(inputs.batteryPercent in 0..100)
        assertNotNull(inputs.charging)
        assertTrue((inputs.minutesSinceBoot ?: -1) >= 0)
        assertTrue(inputs.localMinuteOfDay in 0 until 24 * 60)
        assertEquals(NightWindow(2, 5), inputs.window)
        // Not Device Owner: the first rule refuses, also for "Update now".
        assertEquals("not_device_owner", UpdateGate.evaluate(inputs, 1, manual = true))
    }

    @Test
    fun statusReceiverNeverThrows() {
        // Outside a real broadcast (no pending result) and with an unknown session: handled, nothing thrown.
        val intent = Intent(app, UpdateStatusReceiver::class.java)
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            .putExtra(UpdateStatusReceiver.EXTRA_SESSION, -42)
        UpdateStatusReceiver().onReceive(app, intent)
        assertFalse(scheduler.allPendingJobs.any { it.id == UpdateScheduler.JOB_ID + 1 })
    }

    @Test
    fun ownSessionsAreListedAndAnOrphanIsAbandoned() {
        // An orphan as a process killed after createSession leaves it (never committed, nothing written).
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
        }
        val orphan = installer.createSession(params)
        try {
            val ops = SystemUpdateOps(app, null) { HeldRoute(NetworkUse.NO_NETWORK) }
            assertTrue(orphan in ops.ownSessions())
            val store = dev.eldershell.app.policy.DeviceProtectedStore(app, "orphan_test")
            Updater(
                store,
                dev.eldershell.app.policy.SystemBootClock(app),
                System::currentTimeMillis,
                ops,
                { UpdateConfig(configured = false, channel = UpdateChannel.OFF, delayDays = 7) },
                { _, _, _ -> "test" },
                { _, _ -> },
            ).recover(unlocked = true)
            // The system drops an abandoned session from its list on its own thread.
            val deadline = System.currentTimeMillis() + 5_000
            while (orphan in ops.ownSessions() && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertFalse(
                "${store.getString(Updater.LAST_ERROR)} ${ops.ownSessions()}",
                orphan in ops.ownSessions(),
            )
            assertNull(installer.getSessionInfo(orphan))
        } finally {
            try {
                installer.abandonSession(orphan)
            } catch (e: SecurityException) {
                // Abandoned by the test already.
            }
            app.createDeviceProtectedStorageContext().deleteSharedPreferences("orphan_test")
        }
    }

    @Test
    fun anUnreadableMaintenanceWindowBlocksAsUnknown() {
        // The install conditions read the maintenance state like the escape's end does.
        val prefs = app.createDeviceProtectedStorageContext()
            .getSharedPreferences("policy", android.content.Context.MODE_PRIVATE)
        val key = "maintenance_deadline_elapsed"
        val before = prefs.all[key]
        try {
            prefs.edit().putString(key, "garbage").commit()
            assertNull(SystemGate.read(app, NightWindow(2, 5)).maintenance)
        } finally {
            if (before is Long) prefs.edit().putLong(key, before).commit() else prefs.edit().remove(key).commit()
        }
        assertEquals(false, SystemGate.read(app, NightWindow(2, 5)).maintenance)
    }

    @Test
    fun turningTheRestrictionsBackOnOrReleasingEndsTheEscapeEndJob() {
        // The escape-end job does not wait for its next hour to notice.
        val before = scheduler.getPendingJob(EscapeEndScheduler.JOB_ID) != null
        try {
            EscapeEndScheduler.sync(app, escaped = true)
            assertNotNull(scheduler.getPendingJob(EscapeEndScheduler.JOB_ID))
            dev.eldershell.app.admin.SystemAdminBackend(app).endEscape()
            assertNull(scheduler.getPendingJob(EscapeEndScheduler.JOB_ID))
            EscapeEndScheduler.sync(app, escaped = true)
            EscapeFollowUp.afterRelease(released = true, UpdateWork.followUpEffects(app))
            assertNull(scheduler.getPendingJob(EscapeEndScheduler.JOB_ID))
        } finally {
            EscapeEndScheduler.sync(app, before)
        }
    }
}
