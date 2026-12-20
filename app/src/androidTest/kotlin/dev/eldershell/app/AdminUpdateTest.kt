package dev.eldershell.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.Diagnostics
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.SettingsCodec
import dev.eldershell.app.ui.AdminScreen
import dev.eldershell.app.update.Release
import dev.eldershell.app.update.ReleaseAsset
import dev.eldershell.app.update.UpdateChannel
import dev.eldershell.app.update.UpdateOutcome
import dev.eldershell.app.update.UpdateStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** The "Updates" section of the admin screen against a fake backend: rows, confirmations, actions. */
@RunWith(AndroidJUnit4::class)
class AdminUpdateTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val release = Release(
        tag = "v1.4",
        prerelease = false,
        publishedAtMillis = 0L,
        versionCode = 14,
        apk = ReleaseAsset(id = 1, name = "eldershell-14.apk", size = 1000, sha256 = null),
    )

    private open class Backend(@Volatile var source: String?, @Volatile var install: Release?) : AdminBackend {
        @Volatile var settings = DeviceSettings.DEFAULTS

        @Volatile var autoEnd: dev.eldershell.app.policy.EscapeAutoEndRecord? = null

        @Volatile var deviceOwner = true

        /** Changes the update status the snapshot reports (by default: checked, nothing faulty). */
        @Volatile var status: (UpdateStatus) -> UpdateStatus = { it }
        val updates = CopyOnWriteArrayList<DeviceSettings>()
        val updateNowCalls = CopyOnWriteArrayList<Long>()

        /** The metered allowance of each "Update now", in order. */
        val updateNowMetered = CopyOnWriteArrayList<Boolean>()

        /** What the snapshot says: "Only over Wi-Fi" holds updates back on this network ([network]: its kind). */
        @Volatile var waitsForWifi = false

        @Volatile var network = NetworkState.METERED_OTHER

        /** The metered allowance of each "Check now", in order; [onCheck] runs after it was recorded. */
        val checkMetered = CopyOnWriteArrayList<Boolean>()

        @Volatile var onCheck: () -> Unit = {}

        /** How many snapshots were taken (the first load, each action, each refresh). */
        val snapshots = java.util.concurrent.atomic.AtomicInteger(0)

        /** Run by each "Update now" after it was recorded. */
        @Volatile var onUpdateNow: () -> Unit = {}
        val checks = CopyOnWriteArrayList<Unit>()

        /** While set, a snapshot (the screen's refresh, holding the screen's mutex) waits until it is released. */
        @Volatile var snapshotGate: java.util.concurrent.CountDownLatch? = null
        val snapshotsWaiting = java.util.concurrent.atomic.AtomicInteger(0)

        override fun snapshot(): AdminSnapshot {
            snapshotGate?.let {
                snapshotsWaiting.incrementAndGet()
                it.await(30, java.util.concurrent.TimeUnit.SECONDS)
            }
            return currentSnapshot().also { snapshots.incrementAndGet() }
        }

        private fun currentSnapshot() = AdminSnapshot(
            deviceOwner = deviceOwner,
            policy = emptyList(),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
            escapeAutoEnd = autoEnd,
            settings = settings,
            diagnostics = Diagnostics(emptyList(), "1.3", 13, true, false, "15", 35, "abc1234"),
            updateSource = source,
            updateWaitsForWifi = waitsForWifi,
            networkState = if (waitsForWifi) network else NetworkState.UNMETERED,
            update = status(
                UpdateStatus(
                    configured = source != null,
                    channel = settings.updateChannel,
                    delayDays = settings.updateDelayDays,
                    lastCheckAt = 1_700_000_000_000,
                    lastCheckResult = "ok",
                    nextCheckAt = null,
                    install = install,
                    waiting = null,
                    waitingUntil = null,
                    phase = "idle",
                    phaseCode = null,
                    lastResult = null,
                    lastResultAt = null,
                    lastError = null,
                    lastErrorAt = null,
                    lastBlocked = "screen_on",
                    badVersions = emptyList(),
                    givenUp = emptyList(),
                    probationCode = null,
                    probationUntil = null,
                    installed = 13,
                    releasesKnown = true,
                    deviceOwner = true,
                ),
            ),
        )
        override fun startMaintenance() = true
        override fun endMaintenance() = true
        override fun endEscape() = true
        override fun release() = ReleaseResult(false, emptyList())
        override fun restartGuard() = Unit
        override fun updateSettings(change: (DeviceSettings) -> DeviceSettings): Boolean {
            settings = SettingsCodec.sanitize(change(settings))
            updates += settings
            return true
        }
        override fun checkUpdates(meteredAllowed: Boolean): UpdateOutcome {
            checks += Unit
            checkMetered += meteredAllowed
            onCheck()
            return UpdateOutcome(UpdateOutcome.Kind.NOTHING)
        }

        /** Set: "Update now" blocks like a long download until its thread is interrupted. */
        @Volatile var blockUntilInterrupted = false

        @Volatile var interrupted = false

        override fun updateNow(versionCode: Long, meteredAllowed: Boolean): UpdateOutcome {
            updateNowCalls += versionCode
            updateNowMetered += meteredAllowed
            onUpdateNow()
            if (blockUntilInterrupted) {
                try {
                    Thread.sleep(30_000)
                } catch (e: InterruptedException) {
                    interrupted = true
                    return UpdateOutcome(UpdateOutcome.Kind.FAILED, "error:InterruptedException")
                }
            }
            return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, "call_recent")
        }
    }

    private fun str(id: Int, vararg args: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun show(backend: Backend) {
        rule.setContent {
            AdminScreen(
                backend = backend,
                pinChecker = PinChecker("4711", clock = { 0L }),
                onOpen = { true },
                onManageApps = {},
                onBack = {},
            )
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:source").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** In a dialog: nothing to scroll. */
    private fun press(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun shows(text: String) {
        rule.onNodeWithText(text, substring = true).assertExists()
    }

    @Test
    fun withoutASourceOnlyThatIsShown() {
        show(Backend(source = null, install = null))
        rule.onNodeWithTag("update:source").performScrollTo()
            .assertTextContains(str(R.string.admin_update_source_none), substring = true)
        rule.onNodeWithTag("update:installed").assertTextContains("abc1234", substring = true)
        assertTrue(rule.onAllNodesWithTag("update:channel").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithTag("update:now").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithTag("escape:autoEnded").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun updateNowNamesTheVersionAndRunsOnlyAfterTheConfirmation() {
        val backend = Backend(source = "owner/repo", install = release)
        show(backend)
        rule.onNodeWithTag("update:available").performScrollTo().assertTextContains("v1.4 (14)")
        rule.onNodeWithTag("update:next")
            .assertTextContains(str(R.string.update_block_screen_on), substring = true)
        tap("update:now")
        shows(str(R.string.admin_update_now_text, "v1.4", 14))
        press("cancelUpdateNow")
        assertEquals(emptyList<Long>(), backend.updateNowCalls.toList())
        tap("update:now")
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { backend.updateNowCalls.isNotEmpty() }
        assertEquals(listOf(14L), backend.updateNowCalls.toList())
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:outcome").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("update:outcome").assertTextContains(
            str(R.string.update_block_call_recent),
            substring = true,
        )
    }

    @Test
    fun updateNowOverMobileDataAsksWithTheSizeAndAllowsOnlyThatRun() {
        val backend = Backend(source = "owner/repo", install = release).apply { waitsForWifi = true }
        show(backend)
        rule.onNodeWithTag("update:waitsForWifi").performScrollTo()
            .assertTextContains(str(R.string.admin_update_waits_for_wifi))
        tap("update:now")
        val size = android.text.format.Formatter.formatShortFileSize(
            InstrumentationRegistry.getInstrumentation().targetContext,
            release.apk.size,
        )
        rule.onNodeWithTag("updateNowMobileData").assertTextContains(str(R.string.admin_update_now_mobile_data, size))
        rule.onNodeWithTag("confirmUpdateNow").assertTextContains(str(R.string.admin_update_now_confirm_mobile_data))
        // Declining does nothing.
        press("cancelUpdateNow")
        assertEquals(emptyList<Long>(), backend.updateNowCalls.toList())
        // The run finds Wi-Fi again: the screen shows that after it.
        backend.onUpdateNow = { backend.waitsForWifi = false }
        tap("update:now")
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { backend.updateNowCalls.isNotEmpty() }
        assertEquals(listOf(true), backend.updateNowMetered.toList())
        // On Wi-Fi again: no question about mobile data, and the run gets no allowance.
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:waitsForWifi").fetchSemanticsNodes().isEmpty() }
        tap("update:now")
        assertTrue(rule.onAllNodesWithTag("updateNowMobileData").fetchSemanticsNodes().isEmpty())
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { backend.updateNowCalls.size >= 2 }
        assertEquals(listOf(true, false), backend.updateNowMetered.toList())
    }

    /** Waits for the screen's own refresh (every 15 s) after the state behind it changed. */
    private fun refreshed(backend: Backend) {
        val seen = backend.snapshots.get()
        rule.waitUntil(30_000) { backend.snapshots.get() > seen }
        rule.waitForIdle()
    }

    @Test
    fun theUpdateNowDialogKeepsWhatItSaidWhenItOpened() {
        // Opened on Wi-Fi; the phone falls back to mobile data while the admin reads it, and a refresh shows that:
        // the dialog still offers the plain install, and confirming it gives no allowance for mobile data.
        val backend = Backend(source = "owner/repo", install = release)
        show(backend)
        tap("update:now")
        assertTrue(rule.onAllNodesWithTag("updateNowMobileData").fetchSemanticsNodes().isEmpty())
        backend.waitsForWifi = true
        refreshed(backend)
        assertTrue(rule.onAllNodesWithTag("update:waitsForWifi").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithTag("updateNowMobileData").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("confirmUpdateNow").assertTextContains(str(R.string.admin_update_now_confirm))
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { backend.updateNowCalls.isNotEmpty() }
        assertEquals(listOf(false), backend.updateNowMetered.toList())
        // Opened over mobile data; Wi-Fi is back before the confirmation: the allowance is only narrowed.
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:now").fetchSemanticsNodes().isNotEmpty() }
        tap("update:now")
        rule.onNodeWithTag("updateNowMobileData").assertExists()
        backend.waitsForWifi = false
        refreshed(backend)
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { backend.updateNowCalls.size >= 2 }
        assertEquals(listOf(false, false), backend.updateNowMetered.toList())
    }

    @Test
    fun checkNowOverMobileDataAsksAndAllowsOnlyThatCheck() {
        val backend = Backend(source = "owner/repo", install = release).apply {
            waitsForWifi = true
            network = NetworkState.METERED_WIFI
        }
        show(backend)
        // A Wi-Fi marked as metered: said as such, with the way out.
        rule.onNodeWithTag("update:waitsForWifi").performScrollTo()
            .assertTextContains(str(R.string.admin_update_waits_metered_wifi))
        tap("update:checkNow")
        shows(str(R.string.admin_update_check_mobile_data_text))
        press("cancelCheckMobileData")
        assertTrue(backend.checks.isEmpty())
        backend.onCheck = { backend.waitsForWifi = false }
        tap("update:checkNow")
        press("confirmCheckMobileData")
        rule.waitUntil(5_000) { backend.checks.isNotEmpty() }
        assertEquals(listOf(true), backend.checkMetered.toList())
        // On Wi-Fi again: no question, no allowance.
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:waitsForWifi").fetchSemanticsNodes().isEmpty() }
        tap("update:checkNow")
        assertTrue(rule.onAllNodesWithTag("checkMobileDataDialog").fetchSemanticsNodes().isEmpty())
        rule.waitUntil(5_000) { backend.checks.size >= 2 }
        assertEquals(listOf(true, false), backend.checkMetered.toList())
    }

    @Test
    fun withoutANetworkNothingOffersMobileData() {
        val backend = Backend(source = "owner/repo", install = release).apply {
            waitsForWifi = true
            network = NetworkState.NONE
        }
        show(backend)
        rule.onNodeWithTag("update:waitsForWifi").performScrollTo()
            .assertTextContains(str(R.string.admin_update_waits_no_network))
        tap("update:checkNow")
        assertTrue(rule.onAllNodesWithTag("checkMobileDataDialog").fetchSemanticsNodes().isEmpty())
        rule.waitUntil(5_000) { backend.checks.isNotEmpty() }
        assertEquals(listOf(false), backend.checkMetered.toList())
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:now").fetchSemanticsNodes().isNotEmpty() }
        tap("update:now")
        assertTrue(rule.onAllNodesWithTag("updateNowMobileData").fetchSemanticsNodes().isEmpty())
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { backend.updateNowCalls.isNotEmpty() }
        assertEquals(listOf(false), backend.updateNowMetered.toList())
    }

    @Test
    fun aRunHeldBackForWifiSaysSo() {
        val backend = object : Backend("owner/repo", release) {
            override fun updateNow(versionCode: Long, meteredAllowed: Boolean): UpdateOutcome {
                updateNowCalls += versionCode
                return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, NetworkUse.WAITS_FOR_UNMETERED)
            }
        }
        show(backend)
        tap("update:now")
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:outcome").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("update:outcome").assertTextContains(str(R.string.update_block_no_wifi), substring = true)
    }

    @Test
    fun onlyOverWifiOffAsksFirstOnDoesNot() {
        val backend = Backend(source = "owner/repo", install = null)
        show(backend)
        rule.onNodeWithTag("update:onlyWifi").performScrollTo().assertIsOn()
        tap("update:onlyWifi")
        shows(str(R.string.admin_update_only_wifi_off_confirm))
        press("cancelChange")
        assertEquals(0, backend.updates.size)
        assertTrue(backend.settings.onlyUnmeteredNetwork)
        tap("update:onlyWifi")
        press("confirmChange")
        rule.waitUntil(5_000) { backend.updates.isNotEmpty() }
        assertFalse(backend.settings.onlyUnmeteredNetwork)
        rule.waitForIdle()
        rule.onNodeWithTag("update:onlyWifi").performScrollTo().assertIsOff()
        // On again: stored at once, no question.
        tap("update:onlyWifi")
        rule.waitUntil(5_000) { backend.updates.size >= 2 }
        assertTrue(backend.settings.onlyUnmeteredNetwork)
        assertTrue(rule.onAllNodesWithTag("confirmChange").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun anAutomaticEndOfTheEscapeIsShownWithTimeAndVersions() {
        val backend = Backend(source = "owner/repo", install = null)
        backend.autoEnd = dev.eldershell.app.policy.EscapeAutoEndRecord(1_700_000_000_000, 13, 14)
        show(backend)
        rule.onNodeWithTag("escape:autoEnded").assertTextContains("13", substring = true)
            .assertTextContains("14", substring = true)
    }

    @Test
    fun theAutomaticEndIsNotShownWithoutDeviceOwner() {
        // "the restrictions are on again" would be wrong without Device Owner.
        val backend = Backend(source = "owner/repo", install = null)
        backend.autoEnd = dev.eldershell.app.policy.EscapeAutoEndRecord(1_700_000_000_000, 13, 14)
        backend.deviceOwner = false
        show(backend)
        rule.onNodeWithTag("noOwner").assertExists()
        assertTrue(rule.onAllNodesWithTag("escape:autoEnded").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun withoutDeviceOwnerTheSectionSaysOneThing() {
        // An installable release is known, but without Device Owner nothing is planned
        // and nothing offers a try.
        val backend = Backend(source = "owner/repo", install = release)
        backend.status = { it.copy(deviceOwner = false) }
        show(backend)
        rule.onNodeWithTag("update:needsDeviceOwner").performScrollTo()
            .assertTextContains(str(R.string.admin_update_needs_device_owner), substring = true)
        rule.onNodeWithTag("update:next").performScrollTo()
            .assertTextContains(str(R.string.admin_update_next_none), substring = true)
        rule.onNodeWithTag("update:checkNow").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("update:now").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun anUnknownOwnerStateIsShownAsUnknown() {
        // A failed owner check is not "not Device Owner".
        val backend = Backend(source = "owner/repo", install = release)
        backend.status = { it.copy(deviceOwner = null) }
        show(backend)
        rule.onNodeWithTag("update:needsDeviceOwner").performScrollTo()
            .assertTextContains(str(R.string.admin_owner_not_checked), substring = true)
        rule.onNodeWithTag("update:checkNow").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("update:now").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun stoppingTheActivityGivesUpARunningUpdateNow() {
        // Home, the power button or a call stop the activity: the run is interrupted while it is still stopped
        // (a stopped activity does not recompose, so this must not wait for the admin screen to be disposed).
        val backend = Backend(source = "owner/repo", install = release).apply { blockUntilInterrupted = true }
        show(backend)
        tap("update:now")
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { backend.updateNowCalls.isNotEmpty() }
        assertFalse(backend.interrupted)
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val deadline = System.currentTimeMillis() + 5_000
        while (!backend.interrupted && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(backend.interrupted)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test
    fun aStopWhileUpdateNowWaitsForARefreshNeverStartsIt() {
        // The refresh holds the screen's mutex, "Update now" is confirmed and waits for it,
        // the activity stops meanwhile; when the refresh ends, the run must not start.
        val backend = Backend(source = "owner/repo", install = release)
        show(backend)
        val gate = java.util.concurrent.CountDownLatch(1)
        backend.snapshotGate = gate
        try {
            // The next periodic refresh (every 15 s) takes the mutex and waits in the snapshot.
            rule.waitUntil(25_000) { backend.snapshotsWaiting.get() > 0 }
            tap("update:now")
            press("confirmUpdateNow")
            rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        } finally {
            backend.snapshotGate = null
            gate.countDown()
        }
        Thread.sleep(1_500)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        Thread.sleep(500)
        assertEquals(emptyList<Long>(), backend.updateNowCalls.toList())
    }

    @Test
    fun leavingTheScreenGivesUpARunningUpdateNow() {
        // Leaving the admin screen by Back or a state change: the screen's scope is cancelled.
        val backend = Backend(source = "owner/repo", install = release).apply { blockUntilInterrupted = true }
        var shown by mutableStateOf(true)
        rule.setContent {
            if (shown) {
                AdminScreen(
                    backend = backend,
                    pinChecker = PinChecker("4711", clock = { 0L }),
                    onOpen = { true },
                    onManageApps = {},
                    onBack = {},
                )
            }
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:source").fetchSemanticsNodes().isNotEmpty() }
        tap("update:now")
        press("confirmUpdateNow")
        rule.waitUntil(5_000) { backend.updateNowCalls.isNotEmpty() }
        assertFalse(backend.interrupted)
        shown = false
        rule.waitForIdle()
        rule.waitUntil(5_000) { backend.interrupted }
    }

    @Test
    fun withoutANewerVersionUpdateNowIsOff() {
        val backend = Backend(source = "owner/repo", install = null)
        show(backend)
        rule.onNodeWithTag("update:now").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("update:checkNow").assertIsEnabled()
        tap("update:checkNow")
        rule.waitUntil(5_000) { backend.checks.isNotEmpty() }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("update:outcome").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("update:outcome").assertTextContains(str(R.string.admin_update_outcome_nothing))
    }

    @Test
    fun earlyVersionsAskFirstOffDoesNot() {
        val backend = Backend(source = "owner/repo", install = null)
        show(backend)
        tap("update:channel")
        press("channel:beta")
        shows(str(R.string.admin_update_beta_confirm))
        press("cancelChange")
        assertEquals(0, backend.updates.size)
        tap("update:channel")
        press("channel:beta")
        press("confirmChange")
        rule.waitUntil(5_000) { backend.updates.isNotEmpty() }
        assertEquals(UpdateChannel.BETA, backend.settings.updateChannel)
        tap("update:channel")
        press("channel:off")
        rule.waitUntil(5_000) { backend.updates.size >= 2 }
        assertEquals(UpdateChannel.OFF, backend.settings.updateChannel)
        rule.waitForIdle()
        rule.onNodeWithTag("update:checkNow").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun aShorterWaitingTimeAsksFirst() {
        val backend = Backend(source = "owner/repo", install = null)
        show(backend)
        tap("update:delay")
        // The reset stores the default (7) at once; the delay is 7 already, so the slider is the way down.
        shows(str(R.string.admin_update_delay_hint))
        rule.onNodeWithTag("settingSlider").performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue(it(2f))
        }
        press("settingSave")
        shows(
            str(
                R.string.admin_update_delay_lower_confirm,
                InstrumentationRegistry.getInstrumentation().targetContext.resources.getQuantityString(
                    R.plurals.admin_update_days,
                    2,
                    2,
                ),
            ),
        )
        press("confirmChange")
        rule.waitUntil(5_000) { backend.updates.isNotEmpty() }
        assertEquals(2, backend.settings.updateDelayDays)
    }

    /** The installed faulty version is red and counted in "Device status". */
    @Test
    fun anInstalledFaultyVersionIsADeviation() {
        val backend = Backend(source = "owner/repo", install = null)
        backend.status = { it.copy(badVersions = listOf(13L)) }
        show(backend)
        rule.onNodeWithTag("update:bad").performScrollTo()
            .assertTextContains(str(R.string.admin_update_bad_value, "13"), substring = true)
        assertTrue(rule.onAllNodesWithTag("update:badEarlier").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithTag("statusItem:UPDATE:update_faulty").fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("update:available").performScrollTo()
            .assertTextContains(str(R.string.admin_update_available_none))
    }

    /**
     * A replaced faulty version is history (no red row, not counted); without a check
     * of this version the available version is unknown, never "the newest".
     */
    @Test
    fun aReplacedFaultyVersionIsHistoryAndAnUncheckedVersionIsUnknown() {
        val backend = Backend(source = "owner/repo", install = null)
        backend.status = {
            it.copy(badVersions = listOf(12L), lastCheckAt = null, lastCheckResult = null, releasesKnown = false)
        }
        show(backend)
        rule.onNodeWithTag("update:badEarlier").performScrollTo()
            .assertTextContains(str(R.string.admin_update_bad_earlier_value, "12", "13"), substring = true)
        assertTrue(rule.onAllNodesWithTag("update:bad").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithTag("statusItem:UPDATE:update_faulty").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("update:available").performScrollTo()
            .assertTextContains(str(R.string.admin_update_available_not_checked))
    }
}
