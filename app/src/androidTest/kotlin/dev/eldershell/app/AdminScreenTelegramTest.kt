package dev.eldershell.app

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.Diagnostics
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.admin.TelegramView
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.report.ReportState
import dev.eldershell.app.report.SendResult
import dev.eldershell.app.report.telegram.CredentialsStatus
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.SettingsCodec
import dev.eldershell.app.ui.AdminScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** The "Reports" section of the admin screen against a fake backend: rows, the credentials dialog, the test message. */
@RunWith(AndroidJUnit4::class)
class AdminScreenTelegramTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val token = "123456789:AAbbCCddEEffGGhhIIjjKKllMMnnOOppQQr"
    private val configured = CredentialsStatus.Configured("••••QQr0", "••••5678")

    private open class Backend : AdminBackend {
        @Volatile var settings = DeviceSettings.DEFAULTS

        @Volatile var telegram = TelegramView()

        @Volatile var waitsForWifi = false

        @Volatile var result: SendResult = SendResult.Ok

        /** Set: the test send waits until it is cancelled. */
        @Volatile var blockUntilCancelled = false
        val cancelled = AtomicBoolean(false)
        val saves = CopyOnWriteArrayList<Pair<String, String>>()
        val clears = CopyOnWriteArrayList<Unit>()
        val tests = CopyOnWriteArrayList<Boolean>()

        override fun snapshot() = AdminSnapshot(
            deviceOwner = true,
            policy = emptyList(),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
            settings = settings,
            diagnostics = Diagnostics(emptyList(), "1.3", 13, true, false, "15", 35, "abc1234"),
            updateWaitsForWifi = waitsForWifi,
            networkState = if (waitsForWifi) NetworkState.METERED_OTHER else NetworkState.UNMETERED,
            telegram = telegram,
        )
        override fun startMaintenance() = true
        override fun endMaintenance() = true
        override fun endEscape() = true
        override fun release() = ReleaseResult(false, emptyList())
        override fun restartGuard() = Unit
        override fun updateSettings(change: (DeviceSettings) -> DeviceSettings): Boolean {
            settings = SettingsCodec.sanitize(change(settings))
            return true
        }
        override fun saveTelegramCredentials(token: String, chatId: String): Boolean {
            saves += token to chatId
            telegram = telegram.copy(credentials = CredentialsStatus.Configured("••••QQr0", "••••5678"))
            return true
        }
        override fun clearTelegramCredentials(): Boolean {
            clears += Unit
            telegram = telegram.copy(credentials = CredentialsStatus.NotConfigured)
            return true
        }
        override suspend fun sendTelegramTest(meteredAllowed: Boolean): SendResult {
            tests += meteredAllowed
            if (blockUntilCancelled) {
                try {
                    delay(30_000)
                } catch (e: CancellationException) {
                    cancelled.set(true)
                    throw e
                }
            }
            return result
        }
    }

    private fun str(id: Int, vararg args: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    // The backend shown; a new one builds a new screen (content is set once per test).
    private var current by mutableStateOf<Backend?>(null)
    private var contentSet = false

    private fun show(backend: Backend) {
        current = backend
        if (!contentSet) {
            contentSet = true
            rule.setContent {
                current?.let { b ->
                    key(b) {
                        AdminScreen(
                            backend = b,
                            pinChecker = PinChecker("4711", clock = { 0L }),
                            onOpen = { true },
                            onManageApps = {},
                            onBack = {},
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("telegram:switch").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun press(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun editable(tag: String): String =
        rule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun absent(tag: String) = assertTrue(rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())

    private fun statusShows(text: String) {
        rule.onNodeWithTag("telegram:status").performScrollTo().assertTextContains(text, substring = true)
    }

    @Test
    fun theSectionIsThereSwitchedOffAndNotSetUp() {
        val backend = Backend()
        show(backend)
        rule.onNodeWithTag("telegram:switch").performScrollTo().assertIsOff()
        rule.onNodeWithTag("telegram:bot").assertTextContains(str(R.string.admin_telegram_bot_not_set_up))
        // Off and nothing stored: no status row; the test message needs credentials.
        absent("telegram:status")
        rule.onNodeWithTag("telegram:test").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun switchingOnShowsTheMissingSetupAsADeviation() {
        val backend = Backend()
        show(backend)
        tap("telegram:switch")
        rule.waitUntil(5_000) { backend.settings.telegramReportsEnabled }
        rule.onNodeWithTag("telegram:switch").performScrollTo().assertIsOn()
        statusShows(str(R.string.admin_telegram_status_not_set_up))
        assertTrue(rule.onAllNodesWithTag("indicator:DRIFT", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        // The status card at the top names it too.
        assertTrue(
            rule.onAllNodesWithText(str(R.string.admin_telegram_status), substring = true).fetchSemanticsNodes().size >=
                2,
        )
    }

    @Test
    fun eachCredentialsStateHasItsText() {
        val cases = listOf(
            configured to str(R.string.admin_telegram_bot_configured, "••••QQr0", "••••5678"),
            CredentialsStatus.Locked to str(R.string.admin_telegram_bot_locked),
            CredentialsStatus.Unreadable to str(R.string.admin_telegram_bot_unreadable),
            CredentialsStatus.Malformed to str(R.string.admin_telegram_bot_malformed),
        )
        for ((credentials, text) in cases) {
            val backend = Backend().apply { telegram = TelegramView(credentials, 1, ReportState()) }
            show(backend)
            rule.onNodeWithTag("telegram:bot").performScrollTo().assertTextContains(text)
            rule.onNodeWithTag("telegram:test").performScrollTo().apply {
                if (credentials is CredentialsStatus.Configured) assertIsEnabled() else assertIsNotEnabled()
            }
        }
    }

    @Test
    fun theDialogValidatesSavesAndNeverShowsTheStoredToken() {
        val backend = Backend().apply { telegram = TelegramView(configured, 1, ReportState()) }
        show(backend)
        tap("telegram:bot")
        rule.onNodeWithTag("telegram:privacy").assertExists()
        // Both fields start empty: nothing of the stored values, not even the masked tail.
        assertEquals("", editable("telegram:token"))
        assertEquals("", editable("telegram:chat"))
        rule.onNodeWithTag("telegram:save").assertIsNotEnabled()
        rule.onNodeWithTag("telegram:token").performTextInput("not a token")
        rule.onNodeWithTag("telegram:chat").performTextInput("-100123x")
        rule.onAllNodesWithText(str(R.string.admin_telegram_token_invalid)).fetchSemanticsNodes().let {
            assertEquals(1, it.size)
        }
        rule.onAllNodesWithText(str(R.string.admin_telegram_chat_invalid)).fetchSemanticsNodes().let {
            assertEquals(1, it.size)
        }
        rule.onNodeWithTag("telegram:save").assertIsNotEnabled()
        // Cancel drops what was typed; the next opening starts empty again.
        press("telegram:cancel")
        tap("telegram:bot")
        assertEquals("", editable("telegram:token"))
        rule.onNodeWithTag("telegram:token").performTextInput(token)
        rule.onNodeWithTag("telegram:chat").performTextInput("-1001234567890")
        rule.onNodeWithTag("telegram:save").assertIsEnabled()
        press("telegram:save")
        rule.waitUntil(5_000) { backend.saves.isNotEmpty() }
        assertEquals(listOf(token to "-1001234567890"), backend.saves.toList())
        absent("telegram:dialog")
        absent("telegram:changeFailed")
        // The typed token is nowhere on the screen (the field showed only dots, and the dialog is gone).
        assertTrue(
            rule.onAllNodesWithText(token, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun removeIsOfferedOnlyWithStoredCredentials() {
        val backend = Backend()
        show(backend)
        tap("telegram:bot")
        absent("telegram:remove")
        press("telegram:cancel")
        val stored = Backend().apply { telegram = TelegramView(configured, 1, ReportState()) }
        show(stored)
        tap("telegram:bot")
        press("telegram:remove")
        rule.waitUntil(5_000) { stored.clears.isNotEmpty() }
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText(str(R.string.admin_telegram_bot_not_set_up)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun theTestMessageRunsAlsoWhileSwitchedOffAndShowsItsOutcome() {
        val backend = Backend().apply { telegram = TelegramView(configured, 1, ReportState()) }
        show(backend)
        // Credentials stored, switch off: the status row says so, the test button works.
        statusShows(str(R.string.admin_telegram_status_off))
        tap("telegram:test")
        rule.waitUntil(5_000) { backend.tests.isNotEmpty() }
        assertEquals(listOf(false), backend.tests.toList())
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("telegram:testOutcome").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("telegram:testOutcome").assertTextEquals(str(R.string.admin_telegram_test_sent))
        // A 429 names the wait; a setup error its plain cause with the id.
        backend.result = SendResult.RetryLater("http_429", 30)
        tap("telegram:test")
        rule.waitUntil(5_000) { backend.tests.size >= 2 }
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText(str(R.string.admin_telegram_test_failed_wait, "http_429", 30))
                .fetchSemanticsNodes().isNotEmpty()
        }
        backend.result = SendResult.SetupNeeded("http_401")
        tap("telegram:test")
        rule.waitUntil(5_000) { backend.tests.size >= 3 }
        val cause = str(R.string.admin_telegram_cause, str(R.string.admin_telegram_cause_token_invalid), "http_401")
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText(str(R.string.admin_telegram_test_failed_setup, cause)).fetchSemanticsNodes()
                .isNotEmpty()
        }
        backend.result = SendResult.HeldBack("network:no_network")
        tap("telegram:test")
        rule.waitUntil(5_000) { backend.tests.size >= 4 }
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText(
                str(R.string.admin_telegram_test_not_now, str(R.string.admin_telegram_wait_no_network)),
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun overMobileDataTheTestMessageAsksFirst() {
        val backend = Backend().apply {
            telegram = TelegramView(configured, 1, ReportState())
            waitsForWifi = true
        }
        show(backend)
        tap("telegram:test")
        rule.onNodeWithTag("testMobileDataDialog").assertExists()
        press("cancelTestMobileData")
        assertTrue(backend.tests.isEmpty())
        tap("telegram:test")
        press("confirmTestMobileData")
        rule.waitUntil(5_000) { backend.tests.isNotEmpty() }
        assertEquals(listOf(true), backend.tests.toList())
    }

    @Test
    fun stoppingTheActivityCancelsARunningTestMessage() {
        val backend = Backend().apply {
            telegram = TelegramView(configured, 1, ReportState())
            blockUntilCancelled = true
        }
        show(backend)
        tap("telegram:test")
        rule.waitUntil(5_000) { backend.tests.isNotEmpty() }
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val deadline = System.currentTimeMillis() + 5_000
        while (!backend.cancelled.get() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(backend.cancelled.get())
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test
    fun theStatusTexts() {
        val cases = listOf(
            ReportState(setupNeeded = "chat_not_found", stopIdentity = 1) to str(
                R.string.admin_telegram_status_setup_needed,
                str(R.string.admin_telegram_cause, str(R.string.admin_telegram_cause_chat_not_found), "chat_not_found"),
            ),
            ReportState(rejectedInRow = Config.REPORT_REJECTED_WARN_COUNT, lastRejected = "http_400") to
                str(R.string.admin_telegram_status_rejected, "http_400"),
            ReportState() to str(R.string.admin_telegram_status_ready),
            ReportState(heldBack = "credentials_unreadable_x", heldBackAt = 1) to
                str(R.string.admin_telegram_status_waiting, "credentials_unreadable_x"),
        )
        for ((state, text) in cases) {
            val backend = Backend().apply {
                settings = DeviceSettings.DEFAULTS.copy(telegramReportsEnabled = true)
                telegram = TelegramView(configured, 1, state)
            }
            show(backend)
            statusShows(text)
        }
        val unreadable = Backend().apply {
            settings = DeviceSettings.DEFAULTS.copy(telegramReportsEnabled = true)
            telegram = TelegramView(configured, 1, null)
        }
        show(unreadable)
        statusShows(str(R.string.admin_telegram_status_unreadable))
        val waiting = Backend().apply {
            settings = DeviceSettings.DEFAULTS.copy(telegramReportsEnabled = true)
            telegram = TelegramView(configured, 1, ReportState())
            waitsForWifi = true
        }
        show(waiting)
        statusShows(str(R.string.admin_telegram_status_waiting, str(R.string.admin_telegram_wait_no_wifi)))
    }

    /** The token is masked while the dialog is open; the chat id stays readable (decided). */
    @Test
    fun theTokenFieldIsMaskedWhileTheDialogIsOpen() {
        val backend = Backend()
        show(backend)
        tap("telegram:bot")
        rule.onNodeWithTag("telegram:token").performTextInput(token)
        rule.onNodeWithTag("telegram:chat").performTextInput("-1001234567890")
        rule.waitForIdle()
        rule.onNodeWithTag("telegram:dialog").assertExists()
        assertTrue(SemanticsProperties.Password in rule.onNodeWithTag("telegram:token").fetchSemanticsNode().config)
        // What the field shows: one dot per character, nothing of the token.
        assertEquals("\u2022".repeat(token.length), editable("telegram:token"))
        assertEquals("-1001234567890", editable("telegram:chat"))
    }

    /**
     * The dialog's window is not important for autofill (its views are left out of an autofill
     * request); the admin screen behind it is not changed. On each field's own node (the one with
     * the text field's semantics) the autofill data type is "none" (Compose sends no value changes to the platform
     * autofill manager) and the data is sensitive; the token keeps its password mark and both still take text. Not
     * covered without a real autofill service: what such a service receives.
     */
    @Test
    fun theCredentialsDialogIsExcludedFromAutofill() {
        val backend = Backend()
        show(backend)
        val screen = (rule.onNodeWithTag("telegram:switch").fetchSemanticsNode().root as ViewRootForTest).view
        assertTrue(screen.isImportantForAutofill)
        tap("telegram:bot")
        val dialog = (rule.onNodeWithTag("telegram:token").fetchSemanticsNode().root as ViewRootForTest).view
        assertFalse(dialog.isImportantForAutofill)
        for (tag in listOf("telegram:token", "telegram:chat")) {
            val config = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config
            assertTrue(SemanticsProperties.EditableText in config)
            assertEquals(ContentDataType.None, config[SemanticsProperties.ContentDataType])
            assertTrue(config[SemanticsProperties.IsSensitiveData])
            assertEquals(tag == "telegram:token", SemanticsProperties.Password in config)
        }
        rule.onNodeWithTag("telegram:chat").performTextInput("-1001234567890")
        assertEquals("-1001234567890", editable("telegram:chat"))
        // The dialog's window is secure (no screenshots, blank in the recent apps).
        val flags = rule.runOnIdle { (dialog.rootView.layoutParams as WindowManager.LayoutParams).flags }
        assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        // The keyboard is asked not to learn: the flag is in what the focused token field hands to it.
        rule.onNodeWithTag("telegram:token").performClick()
        rule.waitForIdle()
        val info = EditorInfo()
        rule.runOnIdle { dialog.onCreateInputConnection(info) }
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
    }

    /** "Paste" takes only plain clipboard text, never what a URI would resolve to. */
    @Test
    fun pasteTakesOnlyPlainText() {
        val backend = Backend()
        show(backend)
        tap("telegram:bot")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        try {
            rule.runOnIdle {
                clipboard.setPrimaryClip(ClipData.newRawUri("x", Uri.parse("content://dev.eldershell.app.none/42")))
            }
            press("telegram:chat:paste")
            assertEquals("", editable("telegram:chat"))
            rule.runOnIdle { clipboard.setPrimaryClip(ClipData.newPlainText("x", " -1001234567890 ")) }
            press("telegram:chat:paste")
            assertEquals("-1001234567890", editable("telegram:chat"))
        } finally {
            rule.runOnIdle { clipboard.clearPrimaryClip() }
        }
    }

    /** One invalid field blocks Save although the other one is valid, either way round. */
    @Test
    fun oneInvalidFieldBlocksSave() {
        val backend = Backend()
        show(backend)
        tap("telegram:bot")
        rule.onNodeWithTag("telegram:token").performTextInput(token)
        rule.onNodeWithTag("telegram:chat").performTextInput("12x")
        rule.onNodeWithTag("telegram:save").assertIsNotEnabled()
        press("telegram:cancel")
        tap("telegram:bot")
        rule.onNodeWithTag("telegram:token").performTextInput("123:short")
        rule.onNodeWithTag("telegram:chat").performTextInput("-1001234567890")
        rule.onNodeWithTag("telegram:save").assertIsNotEnabled()
        // Typed input beyond the longest valid value is not taken.
        press("telegram:cancel")
        tap("telegram:bot")
        rule.onNodeWithTag("telegram:chat").performTextInput("1".repeat(40))
        assertEquals("", editable("telegram:chat"))
        assertTrue(backend.saves.isEmpty())
    }

    /** A second tap while a test message is still being sent starts no second one. */
    @Test
    fun aSecondTapDuringASendStartsNoSecondOne() {
        val backend = Backend().apply {
            telegram = TelegramView(configured, 1, ReportState())
            blockUntilCancelled = true
        }
        show(backend)
        tap("telegram:test")
        rule.waitUntil(5_000) { backend.tests.isNotEmpty() }
        rule.onNodeWithTag("telegram:test").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("telegram:test").performClick()
        rule.waitForIdle()
        Thread.sleep(300)
        assertEquals(1, backend.tests.size)
        // Ends the suspended send.
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val deadline = System.currentTimeMillis() + 5_000
        while (!backend.cancelled.get() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(1, backend.tests.size)
    }

    /** The mobile-data allowance is for one test message: the next one asks again. */
    @Test
    fun theMobileDataAllowanceIsAskedForAgainForTheNextTest() {
        val backend = Backend().apply {
            telegram = TelegramView(configured, 1, ReportState())
            waitsForWifi = true
        }
        show(backend)
        tap("telegram:test")
        press("confirmTestMobileData")
        rule.waitUntil(5_000) { backend.tests.isNotEmpty() }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("telegram:testOutcome").fetchSemanticsNodes().isNotEmpty() }
        tap("telegram:test")
        rule.onNodeWithTag("testMobileDataDialog").assertExists()
        press("cancelTestMobileData")
        assertEquals(listOf(true), backend.tests.toList())
    }

    /**
     * Without an update source the update section leaves "Only over Wi-Fi" out; the report section
     * shows it then, once on the screen, with the text for its position.
     */
    @Test
    fun withoutAnUpdateSourceOnlyOverWifiIsInTheReportSection() {
        val backend = Backend()
        show(backend)
        assertEquals(1, rule.onAllNodesWithTag("update:onlyWifi").fetchSemanticsNodes().size)
        rule.onNodeWithTag("update:onlyWifi").performScrollTo().assertIsOn()
            .assertTextContains(str(R.string.admin_update_only_wifi_hint), substring = true)
        tap("update:onlyWifi")
        rule.onAllNodesWithText(str(R.string.admin_update_only_wifi_off_confirm)).fetchSemanticsNodes().let {
            assertEquals(1, it.size)
        }
    }

    /** A removal that failed says so, not "could not be stored". */
    @Test
    fun aFailedRemovalSaysItCouldNotBeRemoved() {
        val backend = object : Backend() {
            override fun clearTelegramCredentials(): Boolean {
                clears += Unit
                return false
            }
        }.apply { telegram = TelegramView(configured, 1, ReportState()) }
        show(backend)
        tap("telegram:bot")
        press("telegram:remove")
        rule.waitUntil(5_000) { backend.clears.isNotEmpty() }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("telegram:changeFailed").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("telegram:changeFailed").assertTextEquals(str(R.string.admin_telegram_remove_failed))
    }
}
