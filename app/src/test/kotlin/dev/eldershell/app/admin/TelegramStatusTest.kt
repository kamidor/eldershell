package dev.eldershell.app.admin

import dev.eldershell.app.Config
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.report.ReportState
import dev.eldershell.app.report.SendResult
import dev.eldershell.app.report.telegram.CredentialsStatus
import dev.eldershell.app.settings.DeviceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramStatusTest {
    private val configured = CredentialsStatus.Configured("••••abcd", "••••5678")

    private fun status(
        state: ReportState? = ReportState(),
        credentials: CredentialsStatus = configured,
        identity: Long? = 7,
        enabled: Boolean = true,
        network: String? = null,
    ) = telegramStatus(enabled, TelegramView(credentials, identity, state), network)

    private fun kind(s: TelegramStatus) = s.kind to s.indicator

    @Test
    fun offIsNoProblemWhateverElse() {
        for (c in listOf(configured, CredentialsStatus.NotConfigured, CredentialsStatus.Malformed)) {
            assertEquals(
                TelegramStatusKind.OFF to Indicator.NOT_MANAGED,
                kind(status(state = null, credentials = c, enabled = false)),
            )
        }
    }

    @Test
    fun notSetUpAndBrokenValuesAreDeviations() {
        assertEquals(
            TelegramStatusKind.NOT_SET_UP to Indicator.DRIFT,
            kind(status(credentials = CredentialsStatus.NotConfigured)),
        )
        val broken = status(credentials = CredentialsStatus.Malformed)
        assertEquals(TelegramStatusKind.SETUP_NEEDED to Indicator.DRIFT, kind(broken))
        assertEquals("credentials_malformed", broken.reason)
    }

    @Test
    fun anUnreadableStateIsADeviation() {
        assertEquals(TelegramStatusKind.STATE_UNREADABLE to Indicator.DRIFT, kind(status(state = null)))
    }

    @Test
    fun aStopHoldsOnlyForTheCredentialsItCameWith() {
        val stopped = ReportState(setupNeeded = "http_401", stopIdentity = 7, setupNeededAt = 1000)
        val shown = status(stopped)
        assertEquals(TelegramStatusKind.SETUP_NEEDED to Indicator.DRIFT, kind(shown))
        assertEquals("http_401", shown.reason)
        assertEquals(1000L, shown.at)
        // Identity unknown now: still taken as holding.
        assertEquals(TelegramStatusKind.SETUP_NEEDED, status(stopped, identity = null).kind)
        // New credentials since (another identity), or a stop of an unknown identity: the next run tries again.
        assertEquals(TelegramStatusKind.READY to Indicator.OK, kind(status(stopped, identity = 8)))
        assertEquals(TelegramStatusKind.READY, status(stopped.copy(stopIdentity = 0)).kind)
    }

    @Test
    fun rejectionsInARowAreADeviation() {
        val s = ReportState(rejectedInRow = Config.REPORT_REJECTED_WARN_COUNT, lastRejected = "http_400")
        val shown = status(s)
        assertEquals(TelegramStatusKind.REJECTIONS to Indicator.DRIFT, kind(shown))
        assertEquals("http_400", shown.reason)
        // One fewer: no warning.
        assertEquals(TelegramStatusKind.READY, status(s.copy(rejectedInRow = s.rejectedInRow - 1)).kind)
    }

    @Test
    fun anUnresolvedFailureIsADeviationUntilTheBackOffEnds() {
        val failed =
            ReportState(failLevel = 2, failIdentity = 7, lastError = "io:SocketTimeoutException", lastErrorAt = 5)
        val shown = status(failed)
        assertEquals(TelegramStatusKind.FAILED to Indicator.DRIFT, kind(shown))
        assertEquals("io:SocketTimeoutException", shown.reason)
        assertEquals(5L, shown.at)
        // A failure of an unknown identity counts too; one of replaced credentials not.
        assertEquals(TelegramStatusKind.FAILED, status(failed.copy(failIdentity = 0)).kind)
        assertEquals(TelegramStatusKind.READY, status(failed, identity = 8).kind)
        // A later success (or a manual one) resets the level; the old error id stays stored but is history.
        assertEquals(TelegramStatusKind.SENT, status(failed.copy(failLevel = 0, lastOkAt = 9)).kind)
    }

    @Test
    fun waitingIsNoDeviation() {
        val noWifi = status(network = NetworkUse.WAITS_FOR_UNMETERED)
        assertEquals(TelegramStatusKind.WAITING to Indicator.OK, kind(noWifi))
        assertEquals(TelegramWaitCause.NEEDS_UNMETERED, telegramWaitCause(noWifi.reason))
        assertEquals(TelegramWaitCause.NO_NETWORK, telegramWaitCause(status(network = NetworkUse.NO_NETWORK).reason))
        val locked = status(credentials = CredentialsStatus.Locked, identity = null)
        assertEquals(TelegramStatusKind.WAITING to Indicator.OK, kind(locked))
        assertEquals(TelegramWaitCause.LOCKED, telegramWaitCause(locked.reason))
        // A stored wait for another reason is shown; a stored network wait is stale (the jobs wait without running).
        val held = status(ReportState(heldBack = "cancelled", heldBackAt = 3))
        assertEquals(TelegramStatusKind.WAITING, held.kind)
        assertEquals("cancelled", held.reason)
        assertEquals(
            TelegramStatusKind.READY,
            status(ReportState(heldBack = "network:no_network", heldBackAt = 3)).kind,
        )
        assertEquals(
            TelegramStatusKind.SENT,
            status(ReportState(heldBack = "cancelled", heldBackAt = 3, lastOkAt = 4)).kind,
        )
    }

    @Test
    fun aProblemComesBeforeAWait() {
        val failed = ReportState(failLevel = 1, lastError = "http_500", lastErrorAt = 5)
        assertEquals(TelegramStatusKind.FAILED, status(failed, network = NetworkUse.NO_NETWORK).kind)
        assertEquals(
            TelegramStatusKind.FAILED,
            status(failed, credentials = CredentialsStatus.Locked, identity = null).kind,
        )
    }

    @Test
    fun unreadableCredentialsAreUnknownNotADeviation() {
        assertEquals(
            TelegramStatusKind.CREDENTIALS_UNREADABLE to Indicator.UNKNOWN,
            kind(status(credentials = CredentialsStatus.Unreadable, identity = null)),
        )
    }

    @Test
    fun readyOrLastSent() {
        assertEquals(TelegramStatusKind.READY to Indicator.OK, kind(status()))
        val sent = status(ReportState(lastOkAt = 1234))
        assertEquals(TelegramStatusKind.SENT to Indicator.OK, kind(sent))
        assertEquals(1234L, sent.at)
    }

    @Test
    fun setupCausesMapEveryKnownIdAndLeaveTheRest() {
        assertEquals(TelegramSetupCause.TOKEN_INVALID, telegramSetupCause("http_401"))
        assertEquals(TelegramSetupCause.BOT_BLOCKED, telegramSetupCause("http_403"))
        assertEquals(TelegramSetupCause.TOKEN_NOT_FOUND, telegramSetupCause("http_404"))
        assertEquals(TelegramSetupCause.CHAT_NOT_FOUND, telegramSetupCause("chat_not_found"))
        assertEquals(TelegramSetupCause.CHAT_MIGRATED, telegramSetupCause("chat_migrated"))
        assertEquals(TelegramSetupCause.NOT_CONFIGURED, telegramSetupCause("not_configured"))
        assertEquals(TelegramSetupCause.CREDENTIALS_MALFORMED, telegramSetupCause("credentials_malformed"))
        for (other in listOf("", "http_400", "http_4011", "HTTP_401", "something")) {
            assertEquals(TelegramSetupCause.OTHER, telegramSetupCause(other))
        }
    }

    @Test
    fun waitCausesMapTheNetworkAndLockIds() {
        assertEquals(TelegramWaitCause.NEEDS_UNMETERED, telegramWaitCause("network:no_unmetered_network"))
        assertEquals(TelegramWaitCause.NO_NETWORK, telegramWaitCause("network:no_network"))
        assertEquals(TelegramWaitCause.NO_NETWORK, telegramWaitCause("no_network"))
        assertEquals(TelegramWaitCause.LOCKED, telegramWaitCause("credentials_locked"))
        for (other in listOf("", "cancelled", "network:", "needs_person")) {
            assertEquals(TelegramWaitCause.OTHER, telegramWaitCause(other))
        }
    }

    @Test
    fun testOutcomesFollowTheResultClass() {
        assertEquals(TelegramTestOutcome.Sent, telegramTestOutcome(SendResult.Ok))
        assertEquals(
            TelegramTestOutcome.NotNow("network:no_unmetered_network"),
            telegramTestOutcome(SendResult.HeldBack("network:no_unmetered_network")),
        )
        assertEquals(
            TelegramTestOutcome.SetupNeeded("http_401"),
            telegramTestOutcome(SendResult.SetupNeeded("http_401")),
        )
        assertEquals(
            TelegramTestOutcome.Failed("http_429", 30),
            telegramTestOutcome(SendResult.RetryLater("http_429", 30)),
        )
        assertEquals(TelegramTestOutcome.Failed("timeout"), telegramTestOutcome(SendResult.RetryLater("timeout")))
        assertEquals(TelegramTestOutcome.Failed("http_400"), telegramTestOutcome(SendResult.Rejected("http_400")))
    }

    private fun snap(enabled: Boolean, view: TelegramView = TelegramView(), unreadable: Boolean = false) =
        AdminSnapshot(
            deviceOwner = true,
            policy = emptyList(),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
            settings = DeviceSettings.DEFAULTS.copy(telegramReportsEnabled = enabled),
            settingsFile = SettingsFileStatus(unreadable = unreadable),
            telegram = view,
        )

    @Test
    fun theEntryExistsOnlyWhileTheSwitchIsOnAndReadable() {
        assertNull(telegramStatusEntry(snap(enabled = false)))
        assertNull(telegramStatusEntry(snap(enabled = true, unreadable = true)))
        assertEquals(
            StatusEntry(StatusArea.REPORT, REPORT_TELEGRAM, Indicator.DRIFT),
            telegramStatusEntry(snap(enabled = true)),
        )
        assertEquals(
            StatusEntry(StatusArea.REPORT, REPORT_TELEGRAM, Indicator.OK),
            telegramStatusEntry(snap(enabled = true, view = TelegramView(configured, 7, ReportState()))),
        )
    }

    @Test
    fun theStatusRowShowsWhileOnOrWithCredentials() {
        assertFalse(showsTelegramStatus(snap(enabled = false)))
        assertTrue(showsTelegramStatus(snap(enabled = true)))
        for (c in listOf(
            configured,
            CredentialsStatus.Malformed,
            CredentialsStatus.Locked,
            CredentialsStatus.Unreadable,
        )) {
            assertTrue(showsTelegramStatus(snap(enabled = false, view = TelegramView(c))))
        }
    }

    @Test
    fun theNetworkProblemFollowsTheUpdateNetworkView() {
        val s = snap(enabled = true, view = TelegramView(configured, 7, ReportState()))
        assertNull(s.networkProblem)
        val metered = s.copy(updateWaitsForWifi = true, networkState = NetworkState.METERED_OTHER)
        assertEquals(NetworkUse.WAITS_FOR_UNMETERED, metered.networkProblem)
        assertEquals(TelegramStatusKind.WAITING, telegramStatus(metered).kind)
        val none = s.copy(updateWaitsForWifi = true, networkState = NetworkState.NONE)
        assertEquals(NetworkUse.NO_NETWORK, none.networkProblem)
    }

    /**
     * Every network state with "Only over Wi-Fi" on and off. No network at all is a wait also with
     * the setting off (both report jobs need a network); a metered network waits only with the setting on, and then
     * for an unmetered connection, Wi-Fi marked as metered included.
     */
    @Test
    fun everyNetworkStateWithBothSettingValues() {
        val base = snap(enabled = true, view = TelegramView(configured, 7, ReportState()))
        for (onlyUnmetered in listOf(true, false)) {
            for (state in NetworkState.entries) {
                val s = base.copy(
                    settings = base.settings.copy(onlyUnmeteredNetwork = onlyUnmetered),
                    // As the backend derives it: "Only over Wi-Fi" holds traffic back now.
                    updateWaitsForWifi = NetworkUse.problem(onlyUnmetered, state) != null,
                    networkState = state,
                )
                val expected = when {
                    state == NetworkState.NONE -> "network:" + NetworkUse.NO_NETWORK
                    onlyUnmetered && state != NetworkState.UNMETERED -> "network:" + NetworkUse.WAITS_FOR_UNMETERED
                    else -> null
                }
                val shown = telegramStatus(s)
                val label = "$state onlyUnmetered=$onlyUnmetered"
                if (expected == null) {
                    assertEquals(label, TelegramStatusKind.READY, shown.kind)
                } else {
                    assertEquals(label, TelegramStatusKind.WAITING to Indicator.OK, kind(shown))
                    assertEquals(label, expected, shown.reason)
                }
            }
        }
        val metered = telegramWaitCause("network:" + NetworkUse.WAITS_FOR_UNMETERED)
        assertEquals(TelegramWaitCause.NEEDS_UNMETERED, metered)
    }
}
