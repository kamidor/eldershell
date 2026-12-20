package dev.eldershell.app

import android.content.Intent
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.Diagnostics
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.diag.ClearOutcome
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.diag.LoggedEvent
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.report.Report
import dev.eldershell.app.ui.AdminScreen
import dev.eldershell.app.ui.EventLogScreen
import dev.eldershell.app.ui.theme.AdminTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId

/** Backend with an in-memory event log. */
private class EventsBackend(var events: List<LoggedEvent>?) : AdminBackend {
    var clears = 0
    override fun snapshot() = AdminSnapshot(
        deviceOwner = false,
        policy = emptyList(),
        guard = null,
        maintenanceRemainingMillis = 0,
        escaped = false,
        diagnostics = Diagnostics(
            emptyList(),
            "0.2.0",
            2,
            debuggable = true,
            testOnly = true,
            androidRelease = "15",
            sdkInt = 35,
            commit = "abc1234-dirty",
        ),
        events = events,
    )
    override fun startMaintenance() = true
    override fun endMaintenance() = true
    override fun endEscape() = true
    override fun release() = ReleaseResult(false, emptyList())
    override fun restartGuard() = Unit
    var clearResult = ClearOutcome.CLEARED
    override fun clearEvents(): ClearOutcome {
        clears++
        if (clearResult != ClearOutcome.NOTHING_DELETED) events = emptyList()
        return clearResult
    }

    var reports = 0

    /** While set, building the report waits for it (like reading a large archive). */
    @Volatile var reportGate: java.util.concurrent.CountDownLatch? = null

    @Volatile var reportsBuilt = 0
    override fun eventReport(): Report {
        reports++
        reportGate?.await(10, java.util.concurrent.TimeUnit.SECONDS)
        reportsBuilt++
        return Report(
            subject = "subject",
            status = "ElderShell report v1\nbattery: 57%\n",
            eventsSource = "archive",
            eventLines = listOf("#1 18.12.2026 10:00:00 boot=12 up=0:01:01 BOOT x1 locked"),
            createdWallMillis = 0,
            highestSeq = 1,
        )
    }
}

private val utc = ZoneId.of("UTC")

// 18.12.2026 10:00:00 UTC and later.
private const val T0 = 1_797_588_000_000L

private val sample = listOf(
    LoggedEvent(T0, 61_000, 12, EventKind.BOOT, "locked"),
    LoggedEvent(
        T0 + 60_000,
        121_000,
        12,
        EventKind.ENFORCE_FAILED,
        "restriction:no_wifi",
        repeats = 3,
        firstWallMillis = T0 + 1_000,
    ),
    LoggedEvent(T0 + 120_000, 181_000, 12, EventKind.CRASH, "java.lang.IllegalStateException @ a.B.c:1"),
)

@RunWith(AndroidJUnit4::class)
class EventLogScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    /** Date and time as the admin screens show them, in the language of the texts. */
    private fun wall(millis: Long, zone: ZoneId = utc) = EventRing.formatWallLocalized(
        millis,
        zone,
        java.util.Locale.forLanguageTag(str(R.string.locale_tag)),
        android.text.format.DateFormat.is24HourFormat(InstrumentationRegistry.getInstrumentation().targetContext),
    )

    private var cleared = 0
    private var backs = 0

    private fun showList(events: List<LoggedEvent>?) {
        rule.setContent {
            AdminTheme {
                EventLogScreen(events = events, busy = false, onClear = { cleared++ }, onBack = { backs++ }, zone = utc)
            }
        }
    }

    @Test
    fun listsNewestFirstWithTimesRepeatsAndMessage() {
        showList(sample)
        rule.onAllNodesWithTag("event:0").assertCountEquals(1)
        rule.onNode(hasText(str(R.string.event_crash)), useUnmergedTree = true).assertIsDisplayed()
        // Newest first: the crash is above the enforce failure, which is above the boot.
        fun y(text: String) = rule.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
        val crash = y(str(R.string.event_crash))
        val enforce = y(str(R.string.event_enforce_failed))
        val boot = y(str(R.string.event_boot))
        assertEquals(true, crash < enforce && enforce < boot)
        rule.onNode(
            hasText(str(R.string.admin_events_meta, wall(T0 + 120_000), "12", "0:03:01")),
            useUnmergedTree = true,
        )
            .assertExists()
        rule.onNode(
            hasText(str(R.string.admin_events_repeats, 3, wall(T0 + 1_000))),
            useUnmergedTree = true,
        ).assertExists()
        rule.onNode(hasText("restriction:no_wifi"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun clearAsksFirst() {
        showList(sample)
        rule.onNodeWithTag("eventsClear").performClick()
        rule.onNodeWithText(str(R.string.cancel)).performClick()
        assertEquals(0, cleared)
        rule.onNodeWithTag("eventsClear").performClick()
        rule.onNodeWithTag("eventsClearConfirm").performClick()
        assertEquals(1, cleared)
    }

    @Test
    fun emptyAndUnreadableLogs() {
        showList(emptyList())
        rule.onNodeWithText(str(R.string.admin_events_empty)).assertIsDisplayed()
        // The archive may still hold entries: clearing stays possible.
        rule.onNodeWithTag("eventsClear").assertIsEnabled()
    }

    @Test
    fun unreadableLogSaysSo() {
        showList(null)
        rule.onNodeWithText(str(R.string.admin_events_unavailable)).assertIsDisplayed()
    }

    @Test
    fun diagnoseShowsCommitAndOpensTheListAndBackReturns() {
        val backend = EventsBackend(sample)
        var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
        rule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            AdminScreen(
                backend = backend,
                pinChecker = PinChecker("4711", clock = { 0L }),
                onOpen = { true },
                onManageApps = {},
                onBack = { backs++ },
            )
        }
        // The snapshot loads on Dispatchers.IO, which Compose idling does not track.
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("diagCommit").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("diagCommit").performScrollTo()
        rule.onNode(hasText("abc1234-dirty"), useUnmergedTree = true).assertExists()
        val latest = wall(T0 + 120_000, ZoneId.systemDefault())
        rule.onNodeWithTag("eventsRow").performScrollTo()
        val summary = InstrumentationRegistry.getInstrumentation().targetContext.resources
            .getQuantityString(R.plurals.admin_events_count, 3, 3, latest)
        rule.onNode(hasText(summary), useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("eventsRow").performClick()
        rule.onAllNodesWithTag("event:2").assertCountEquals(1)
        // Clearing goes to the backend and the reloaded list is empty.
        rule.onNodeWithTag("eventsClear").performClick()
        rule.onNodeWithTag("eventsClearConfirm").performClick()
        rule.waitUntil(5_000) { backend.clears == 1 }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("eventsEmpty").fetchSemanticsNodes().isNotEmpty() }
        // Back leaves the list, not the admin area.
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        rule.onNodeWithTag("eventsRow").performScrollTo()
        rule.onNode(hasText(str(R.string.admin_events_none)), useUnmergedTree = true).assertExists()
        assertEquals(0, backs)
    }

    // The messages sit inside a clickable row, which merges them into its own node.
    private fun messages(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()

    private fun clearWith(result: ClearOutcome): EventsBackend {
        val backend = EventsBackend(sample)
        backend.clearResult = result
        rule.setContent {
            AdminScreen(
                backend = backend,
                pinChecker = PinChecker("4711", clock = { 0L }),
                onOpen = { true },
                onManageApps = {},
                onBack = {},
            )
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("eventsRow").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("eventsRow").performScrollTo().performClick()
        rule.onNodeWithTag("eventsClear").performClick()
        rule.onNodeWithTag("eventsClearConfirm").performClick()
        rule.waitUntil(5_000) { messages("eventsClearFailed").isNotEmpty() }
        return backend
    }

    @Test
    fun aFailedClearSaysTheEventsAreStillThere() {
        clearWith(ClearOutcome.NOTHING_DELETED)
        rule.onNode(hasText(str(R.string.admin_events_clear_failed)), useUnmergedTree = true).assertExists()
        rule.onAllNodesWithTag("event:2").assertCountEquals(1)
    }

    @Test
    fun aPartlyFailedClearSaysSoAndCanBeRepeated() {
        val backend = clearWith(ClearOutcome.PARTLY_DELETED)
        rule.onNode(hasText(str(R.string.admin_events_clear_partly)), useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("eventsClear").assertIsEnabled()
        backend.clearResult = ClearOutcome.CLEARED
        rule.onNodeWithTag("eventsClear").performClick()
        rule.onNodeWithTag("eventsClearConfirm").performClick()
        rule.waitUntil(5_000) { backend.clears == 2 && messages("eventsClearFailed").isEmpty() }
    }

    @Test
    fun shareSendsTheReportThroughTheShareSheet() {
        val backend = EventsBackend(sample)
        val opened = mutableListOf<Intent>()
        var openWorks = true
        rule.setContent {
            AdminScreen(
                backend = backend,
                pinChecker = PinChecker("4711", clock = { 0L }),
                onOpen = {
                    opened += it
                    openWorks
                },
                onManageApps = {},
                onBack = {},
            )
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("eventsRow").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("eventsRow").performScrollTo().performClick()
        rule.onNodeWithTag("eventsShare").performClick()
        rule.waitUntil(5_000) { opened.size == 1 }
        val chooser = opened.single()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        // The message carries only the status; the events are in the attached file.
        assertEquals("ElderShell report v1\nbattery: 57%\n", send.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("subject", send.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(1, backend.reports)
        val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("content", uri.scheme)
        assertEquals(context.packageName + ".report", uri.authority)
        assertEquals(uri, send.clipData!!.getItemAt(0).uri)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val file = context.contentResolver.openInputStream(uri)!!.use { String(it.readBytes(), Charsets.UTF_8) }
        assertTrue(file, file.startsWith("ElderShell report v1\n"))
        assertTrue(file, file.contains("\n#1 18.12.2026 10:00:00 boot=12 up=0:01:01 BOOT x1 locked\n"))
        assertTrue(messages("eventsShareFailed").isEmpty())
        // A share sheet that does not open is reported on the screen.
        openWorks = false
        rule.onNodeWithTag("eventsShare").performClick()
        rule.waitUntil(5_000) { messages("eventsShareFailed").isNotEmpty() }
        rule.onNodeWithText(str(R.string.admin_events_share_failed)).assertIsDisplayed()
    }

    @Test
    fun aShareStillBeingPreparedWhenTheAppStopsNeverOpensTheShareSheet() {
        // Home, the power button or a call while the report is built: the share sheet must not come up from the
        // background, neither while stopped nor once the app is back.
        val backend = EventsBackend(sample)
        val opened = java.util.concurrent.CopyOnWriteArrayList<Intent>()
        lateinit var owner: androidx.lifecycle.LifecycleOwner
        lateinit var registry: androidx.lifecycle.LifecycleRegistry
        rule.runOnUiThread {
            owner = object : androidx.lifecycle.LifecycleOwner {
                override val lifecycle get() = registry
            }
            registry = androidx.lifecycle.LifecycleRegistry(owner)
            registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
        }
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.lifecycle.compose.LocalLifecycleOwner provides owner,
            ) {
                AdminScreen(
                    backend = backend,
                    pinChecker = PinChecker("4711", clock = { 0L }),
                    onOpen = { opened += it; true },
                    onManageApps = {},
                    onBack = {},
                )
            }
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("eventsRow").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("eventsRow").performScrollTo().performClick()
        val gate = java.util.concurrent.CountDownLatch(1)
        backend.reportGate = gate
        rule.onNodeWithTag("eventsShare").performClick()
        rule.waitUntil(5_000) { backend.reports == 1 }
        rule.runOnUiThread { registry.currentState = androidx.lifecycle.Lifecycle.State.CREATED }
        gate.countDown()
        rule.waitUntil(5_000) { backend.reportsBuilt == 1 }
        Thread.sleep(1_000)
        assertEquals(emptyList<Intent>(), opened.toList())
        rule.runOnUiThread { registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        rule.waitForIdle()
        Thread.sleep(500)
        assertEquals(emptyList<Intent>(), opened.toList())
        // A share tapped in the foreground opens the share sheet again.
        backend.reportGate = null
        rule.waitUntil(5_000) {
            try {
                rule.onNodeWithTag("eventsShare").assertIsEnabled()
                true
            } catch (e: AssertionError) {
                false
            }
        }
        rule.onNodeWithTag("eventsShare").performClick()
        rule.waitUntil(5_000) { opened.size == 1 }
    }
}
