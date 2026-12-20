package dev.eldershell.app.report

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.net.NetworkCapabilities
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.Config
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.admin.SystemAdminBackend
import dev.eldershell.app.policy.DeviceProtectedStore
import dev.eldershell.app.policy.PolicyState
import dev.eldershell.app.policy.SystemBootClock
import dev.eldershell.app.report.telegram.StoredCredentials
import dev.eldershell.app.report.telegram.TelegramCredentials
import dev.eldershell.app.report.telegram.TelegramWiring
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.work.RunControl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The automatic report's Android wiring on the UI test emulator: the jobs through the real JobScheduler, the switch
 * reaching them through the hooks, the strict escape probe and the state file. Nothing is sent to a real service: the
 * Telegram endpoint points at a closed loopback port, only synthetic credentials are stored (for one test, then the
 * previous ones are put back), and the endpoint is put back to its previous value only once the automatic report is
 * idle. Everything changed is put back; files the test created are deleted.
 */
@RunWith(AndroidJUnit4::class)
class ReportJobsTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val deContext = app.createDeviceProtectedStorageContext()
    private val statePrefs = deContext.getSharedPreferences(KeyValueReportStateStore.FILE, Context.MODE_PRIVATE)
    private val probePrefs = deContext.getSharedPreferences(PROBE_FILE, Context.MODE_PRIVATE)
    private val settings = DeviceSettingsStore.get(app)
    private val backend = SystemAdminBackend(app)
    private var savedEnabled = false
    private var savedUnmetered = true
    private var savedState: Map<String, *> = emptyMap<String, Any>()
    private var savedPeriodic: JobInfo? = null
    private var stateExisted = false
    private var savedUrl: String? = null

    private fun prefsFile(name: String) = File(deContext.dataDir, "shared_prefs/$name.xml")

    @Before
    fun save() {
        val current = settings.current()
        savedEnabled = current.telegramReportsEnabled
        savedUnmetered = current.onlyUnmeteredNetwork
        savedState = statePrefs.all.toMap()
        savedPeriodic = scheduler.getPendingJob(ReportSchedule.PERIODIC_JOB_ID)
        stateExisted = prefsFile(KeyValueReportStateStore.FILE).exists()
        savedUrl = DebugHooks.telegramBaseUrl(app)
        assertTrue(DebugHooks.setTelegramBaseUrl(app, "http://127.0.0.1:9"))
    }

    @After
    fun restore() {
        var settingsRestored = false
        try {
            // The same path as the admin area: the update job follows "Only over Wi-Fi" back as well.
            settingsRestored = backend.updateSettings("test") {
                it.copy(telegramReportsEnabled = savedEnabled, onlyUnmeteredNetwork = savedUnmetered)
            } != null
        } finally {
            // Until the automatic report is idle the loopback endpoint stays: no run may reach the real service.
            val idle = settle()
            try {
                scheduler.cancel(ReportSchedule.PERIODIC_JOB_ID)
                scheduler.cancel(ReportSchedule.URGENT_JOB_ID)
                savedPeriodic?.let { scheduler.schedule(it) }
                if (stateExisted) {
                    val editor = statePrefs.edit().clear()
                    for ((key, value) in savedState) {
                        when (value) {
                            is Long -> editor.putLong(key, value)
                            is String -> editor.putString(key, value)
                        }
                    }
                    editor.commit()
                } else {
                    deContext.deleteSharedPreferences(KeyValueReportStateStore.FILE)
                }
                // The test's own file, also when an earlier run left it.
                deContext.deleteSharedPreferences(PROBE_FILE)
                // Its in-memory state is the old file's: the next check reads the restored one.
                if (idle) ReportWork.forgetRunner()
            } finally {
                if (idle) DebugHooks.setTelegramBaseUrl(app, savedUrl)
            }
            assertTrue("automatic report not idle: the loopback endpoint stays set", idle)
            assertTrue("settings not restored", settingsRestored)
        }
    }

    /** Waits until the automatic report is idle (no check, no run) for half a second, the one-shot cancelled. */
    private fun settle(): Boolean {
        var quiet = 0
        repeat(600) {
            scheduler.cancel(ReportSchedule.URGENT_JOB_ID)
            quiet = if (ReportWork.idle() && pending(ReportSchedule.URGENT_JOB_ID) == null) quiet + 1 else 0
            if (quiet >= 5) return true
            Thread.sleep(100)
        }
        return false
    }

    private fun pending(id: Int): JobInfo? = scheduler.getPendingJob(id)

    private fun unmetered(job: JobInfo?): Boolean? =
        job?.requiredNetwork?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

    /** Counts what reaches the real scheduler. */
    private class Counting(private val inner: ReportJobs) : ReportJobs by inner {
        var periodicSchedules = 0

        override fun schedulePeriodic(unmetered: Boolean) {
            periodicSchedules++
            inner.schedulePeriodic(unmetered)
        }
    }

    @Test
    fun theJobsHaveTheirConstraintsAndThePeriodicOneIsNotReset() {
        var onlyUnmetered: Boolean? = true
        val jobs = Counting(SystemReportJobs(app))
        val schedule = ReportSchedule(jobs, { onlyUnmetered })
        schedule.apply(ReportOutcome(ReportOutcome.Kind.NOTHING_DUE, 60_000), schedule.revision())
        val periodic = pending(ReportSchedule.PERIODIC_JOB_ID)
        assertNotNull(periodic)
        periodic!!
        assertTrue(periodic.isPeriodic)
        assertTrue(periodic.isPersisted)
        assertEquals(Config.REPORT_PERIOD_MILLIS, periodic.intervalMillis)
        assertEquals(Config.REPORT_FLEX_MILLIS, periodic.flexMillis)
        assertEquals(ReportJobService::class.java.name, periodic.service.className)
        assertEquals(true, unmetered(periodic))
        val urgent = pending(ReportSchedule.URGENT_JOB_ID)
        assertNotNull(urgent)
        urgent!!
        assertFalse(urgent.isPeriodic)
        assertTrue(urgent.isPersisted)
        assertEquals(60_000L, urgent.minLatencyMillis)
        // Never an override deadline: it would run without the network.
        assertEquals(0L, urgent.maxExecutionDelayMillis)
        assertEquals(true, unmetered(urgent))
        assertEquals(ReportJobService::class.java.name, urgent.service.className)

        // The same definition: the period goes on, nothing is scheduled again.
        schedule.apply(ReportOutcome(ReportOutcome.Kind.NOTHING_DUE, null), schedule.revision())
        assertEquals(1, jobs.periodicSchedules)
        assertNull(pending(ReportSchedule.URGENT_JOB_ID))

        // "Only over Wi-Fi" off: replaced with any network.
        onlyUnmetered = false
        schedule.apply(ReportOutcome(ReportOutcome.Kind.NOTHING_DUE, 120_000), schedule.revision())
        assertEquals(2, jobs.periodicSchedules)
        assertEquals(false, unmetered(pending(ReportSchedule.PERIODIC_JOB_ID)))
        assertTrue(
            pending(ReportSchedule.PERIODIC_JOB_ID)!!.requiredNetwork!!
                .hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        )
        assertEquals(false, unmetered(pending(ReportSchedule.URGENT_JOB_ID)))
        // Unreadable: the pending job's network stays.
        onlyUnmetered = null
        schedule.apply(ReportOutcome(ReportOutcome.Kind.NOTHING_DUE, null), schedule.revision())
        assertEquals(2, jobs.periodicSchedules)

        schedule.apply(
            ReportOutcome(ReportOutcome.Kind.OFF, null, ReportOutcome.Jobs.CANCEL),
            schedule.revision(),
        )
        assertNull(pending(ReportSchedule.PERIODIC_JOB_ID))
        assertNull(pending(ReportSchedule.URGENT_JOB_ID))
    }

    @Test
    fun theSwitchReachesTheJobsThroughTheSettingsHook() {
        // Off and no jobs, without the hook: only the settings path below can schedule them.
        settings.update("test") { it.copy(telegramReportsEnabled = false) }
        assertTrue(settle())
        scheduler.cancel(ReportSchedule.PERIODIC_JOB_ID)
        assertNotNull(
            backend.updateSettings("test") { it.copy(telegramReportsEnabled = true, onlyUnmeteredNetwork = true) },
        )
        assertTrue("periodic job not scheduled", waitFor { pending(ReportSchedule.PERIODIC_JOB_ID) != null })
        assertEquals(true, unmetered(pending(ReportSchedule.PERIODIC_JOB_ID)))

        assertNotNull(backend.updateSettings("test") { it.copy(telegramReportsEnabled = false) })
        assertTrue(
            "report jobs not cancelled",
            waitFor {
                pending(ReportSchedule.PERIODIC_JOB_ID) == null && pending(ReportSchedule.URGENT_JOB_ID) == null
            },
        )
        // Off stays off: another check schedules nothing.
        ReportWork.settingsChanged(app)
        Thread.sleep(1_000)
        assertNull(pending(ReportSchedule.PERIODIC_JOB_ID))
        assertNull(pending(ReportSchedule.URGENT_JOB_ID))
    }

    @Test
    fun theStrictEscapeProbeTellsUnreadableFromOff() {
        val state = PolicyState(DeviceProtectedStore(app, PROBE_FILE), SystemBootClock(app), 60_000)
        assertEquals(false, state.escapedOrUnknown())
        assertTrue(probePrefs.edit().putLong("crash_escaped", 1).commit())
        assertEquals(true, state.escapedOrUnknown())
        assertTrue(probePrefs.edit().putString("crash_escaped", "1").commit())
        assertNull(state.escapedOrUnknown())
        // Read, not removed.
        assertTrue(probePrefs.contains("crash_escaped"))
    }

    @Test
    fun theReportStateIsDeviceProtectedAndHoldsNoSecret() {
        val credentials = TelegramWiring.credentials(app)
        val before = credentials.load()
        // Only credentials this test can put back.
        assumeTrue(before is StoredCredentials.Absent || before is StoredCredentials.Present)
        try {
            // Synthetic values through the real store, the switch on and a run against the closed loopback port.
            assertTrue(credentials.save(TelegramCredentials.of(TEST_TOKEN, TEST_CHAT)!!))
            ReportWork.credentialsChanged(app)
            assertNotNull(backend.updateSettings("test") { it.copy(telegramReportsEnabled = true) })
            ReportWork.runJob(app, TEST_RUN_ID, RunControl()) {}
            assertTrue("automatic report not idle", settle())
            assertTrue(statePrefs.all.isNotEmpty())
        } finally {
            if (before is StoredCredentials.Present) credentials.save(before.credentials) else credentials.clear()
            ReportWork.credentialsChanged(app)
        }
        val file = prefsFile(KeyValueReportStateStore.FILE)
        assertTrue(file.isFile)
        assertFalse(File(app.dataDir, "shared_prefs/${KeyValueReportStateStore.FILE}.xml").exists())
        val known = KeyValueReportStateStore.STRING_KEYS + KeyValueReportStateStore.LONG_KEYS
        val secrets = listOf(TEST_TOKEN, TEST_TOKEN.substringAfter(':'), TEST_CHAT, TEST_CHAT.trimStart('-'))
        for ((key, value) in statePrefs.all) {
            assertTrue("unknown key $key", key in known)
            assertFalse("secret-like key $key", key.contains("token") || key.contains("chat"))
            for (secret in secrets) assertFalse("a credential in $key", value.toString().contains(secret))
        }
        val raw = file.readText()
        for (secret in secrets) assertFalse("a credential in the state file", raw.contains(secret))
    }

    private fun waitFor(condition: () -> Boolean): Boolean {
        repeat(100) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    private companion object {
        const val PROBE_FILE = "test_escape_probe"

        /** Synthetic credentials, never valid anywhere; only ever sent to the closed loopback port. */
        const val TEST_TOKEN = "123456789:SyntheticTestTokenNotReal_0000"
        const val TEST_CHAT = "-1009876543210"

        /** Neither report job's id, like the debug hook's run. */
        const val TEST_RUN_ID = 3798
    }
}
