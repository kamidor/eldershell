package dev.eldershell.app

import android.text.format.DateFormat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.apps.AppLabel
import dev.eldershell.app.apps.ResolvedAppButton
import dev.eldershell.app.contacts.Contact
import dev.eldershell.app.contacts.ContactsRepository
import dev.eldershell.app.markers.AppNotificationMarker
import dev.eldershell.app.markers.CallKind
import dev.eldershell.app.markers.CallLogSource
import dev.eldershell.app.markers.CallRecord
import dev.eldershell.app.markers.NotificationMarker
import dev.eldershell.app.markers.SignalNotificationListener
import dev.eldershell.app.markers.clockPattern
import dev.eldershell.app.markers.sameNumberIn
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.ui.AppRoot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private class Contacts(private val favs: List<Contact>, private val everyone: List<Contact>) : ContactsRepository {
    var allReads = 0
    override suspend fun favourites() = favs
    override suspend fun all(): List<Contact> {
        allReads++
        return everyone
    }
}

/** Call log fake; numbers compare as on a German phone. [failure] is thrown instead of answering. */
private class FakeCallLog(var calls: List<CallRecord> = emptyList()) : CallLogSource {
    var failure: Exception? = null
    override suspend fun recentCalls(sinceMillis: Long): List<CallRecord> {
        // Unfiltered on purpose: the expiry must come from the markers' own cutoff.
        failure?.let { throw it }
        return calls
    }
    override fun numberMatcher(): (String, String) -> Boolean = { a, b -> sameNumberIn("DE", a, b) }
}

private class FakeMarker(initial: Boolean = false) : NotificationMarker {
    val flow = MutableStateFlow(initial)
    override val active: StateFlow<Boolean> = flow
}

private object NoAdmin : AdminBackend {
    override fun snapshot() = AdminSnapshot(false, emptyList(), null, 0, false)
    override fun startMaintenance() = true
    override fun endMaintenance() = true
    override fun endEscape() = true
    override fun release() = ReleaseResult(false, emptyList())
    override fun restartGuard() = Unit
}

private val anna = Contact(1, "Anna Beispiel", "+4915500000001")
private val bernd = Contact(2, "Bernd Muster", "+4915500000002", numbers = listOf("+4915500000002", "030 7654321"))
private val clara = Contact(3, "Clara Test", "+4915500000004")
private val arzt = Contact(4, "Hausarzt Praxis", "+493000000003")
private val ute = Contact(5, "Ute", "+4915500000005")

/** Missed-call markers and the Signal marker on the home screen and in "All contacts", with fakes. */
@RunWith(AndroidJUnit4::class)
class MarkerTest {
    @get:Rule
    val rule = createComposeRule()

    private var zone: ZoneId = ZoneId.systemDefault()
    private fun at(day: Int, hour: Int, minute: Int, inZone: ZoneId = zone) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(inZone).toInstant().toEpochMilli()

    private var now = at(17, 15, 0)
    private val callLog = FakeCallLog()
    private val marker = FakeMarker()
    private var appMarker: NotificationMarker = marker
    private val callLogKey = mutableIntStateOf(0)
    private val reloadKey = mutableIntStateOf(0)
    private val homeApp = mutableStateOf(ResolvedAppButton(R.string.app_signal, android.content.Intent("signal")))
    private val calls = mutableListOf<dev.eldershell.app.call.CallPlan>()
    private var repository = Contacts(listOf(anna, bernd), listOf(anna, bernd, clara, arzt))
    private var permissionLost = 0

    /** The fixed text of a marked tile. */
    private val tileText get() = str(R.string.missed_call_once)

    /** The language of the app's texts in this test; the literal labels below are German. */
    private var locale = "de"

    private fun str(id: Int, vararg args: Any) = localizedContext(locale).getString(id, *args)

    private fun show(fontScale: Float? = null) {
        val base = Density(InstrumentationRegistry.getInstrumentation().targetContext)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale ?: base.fontScale)) {
                InLocale(locale) {
                    AppRoot(
                        repository = repository,
                        permissionsGranted = true,
                        homeAppButton = homeApp.value,
                        appButtons = emptyList(),
                        reloadKey = reloadKey.intValue,
                        homeSignal = 0,
                        onRequestPermissions = {},
                        onPermissionLost = { permissionLost++ },
                        onCall = { calls += it },
                        onLaunchApp = {},
                        onOpenSystemApp = { true },
                        adminBackend = NoAdmin,
                        pinChecker = PinChecker("4711", clock = { 0L }),
                        callLog = callLog,
                        callLogKey = callLogKey.intValue,
                        appMarker = appMarker,
                        wallClock = { now },
                        zone = { zone },
                    )
                }
            }
        }
        waitFor("Anna Beispiel")
    }

    private fun waitFor(text: String, substring: Boolean = false) {
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForCount(text: String, count: Int) {
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().size == count }
    }

    private fun waitGone(text: String, substring: Boolean = false) {
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isEmpty() }
    }

    /** Stands for a clock tick (the real one is a protected system broadcast); also reads the call log again. */
    private fun tick() = rule.runOnIdle { reloadKey.intValue++ }

    private fun callLogChanged(vararg records: CallRecord) {
        callLog.calls = records.toList()
        rule.runOnIdle { callLogKey.intValue++ }
    }

    private fun missed(number: String?, time: Long) = CallRecord(number, CallKind.MISSED, time)

    private fun tile(name: String) = rule.onNode(hasText(name) and hasClickAction())
    private fun row(name: String) = rule.onNode(hasText(name) and hasClickAction())
    private fun bounds(node: SemanticsNodeInteraction): Rect = node.fetchSemanticsNode().boundsInRoot

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!
        assertTrue("no text layout", action.invoke(results))
        return results.single()
    }

    /** The name text itself, not the tile. */
    private fun name(text: String) = rule.onNode(hasText(text), useUnmergedTree = true)

    private fun homeBounds(allContacts: String, signal: String) = listOf(
        bounds(tile("Anna Beispiel")),
        bounds(tile("Bernd Muster")),
        bounds(tile("Ute")),
        bounds(name("Anna Beispiel")),
        bounds(name("Bernd Muster")),
        bounds(name("Ute")),
        bounds(rule.onNode(hasText(allContacts) and hasClickAction())),
        bounds(rule.onNode(hasText(str(R.string.dial_number)) and hasClickAction())),
        bounds(rule.onNode(hasText(signal) and hasClickAction())),
        bounds(rule.onNode(hasText(str(R.string.apps)) and hasClickAction())),
    )

    private fun assertMarkersKeepBounds(fontScale: Float?) {
        // A two-line name (Anna), a one-line name (Ute), and an unmarked tile (Bernd).
        repository = Contacts(listOf(anna, bernd, ute), listOf(anna, bernd, clara, arzt, ute))
        show(fontScale)
        val before = homeBounds(str(R.string.all_contacts), str(R.string.app_signal))
        // Anna twice, Ute yesterday, Clara (not a favourite) the day before; Signal has a message.
        callLogChanged(
            missed("015500000001", at(17, 9, 30)),
            missed("+4915500000001", at(17, 14, 10)),
            missed("+4915500000005", at(16, 22, 10)),
            missed("+4915500000004", at(15, 20, 0)),
        )
        marker.flow.value = true
        waitFor(str(R.string.all_contacts_missed, 3))
        waitFor(str(R.string.app_new, str(R.string.app_signal)))
        tile("Anna Beispiel").assert(hasText(tileText))
        tile("Ute").assert(hasText(tileText))
        val after = homeBounds(str(R.string.all_contacts_missed, 3), str(R.string.app_new, str(R.string.app_signal)))
        assertEquals(before, after)
        // Nothing marked is clipped.
        rule.onAllNodesWithTag("tileMarker", useUnmergedTree = true).fetchSemanticsNodes().forEach {
            val layout = mutableListOf<TextLayoutResult>().also { r ->
                assertTrue("no text layout", it.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(r))
            }.single()
            assertFalse(layout.hasVisualOverflow)
        }
    }

    @Test
    fun markersKeepTileAndButtonBounds() = assertMarkersKeepBounds(null)

    @Test
    fun markersKeepTileAndButtonBoundsAtLargeFontScale() = assertMarkersKeepBounds(2f)

    @Test
    fun markersKeepBoundsAtMediumFontScale() = assertMarkersKeepBounds(1.3f)

    /**
     * Another app's name, marked or not, leaves every element where Signal's leaves it: one line that shrinks (and ends
     * in an ellipsis where even that is not enough), never a larger button.
     */
    private fun assertAnyAppNameKeepsBounds(fontScale: Float?) {
        repository = Contacts(listOf(anna, bernd, ute), listOf(anna, bernd, clara, arzt, ute))
        show(fontScale)
        val reference = homeBounds(str(R.string.all_contacts), str(R.string.app_signal))
        for (label in listOf("WhatsApp", "Telegram", "Kalender und Termine", "Kalender ".repeat(5) + "Termine")) {
            rule.runOnIdle { homeApp.value = ResolvedAppButton(AppLabel.Text(label), android.content.Intent("app")) }
            waitFor(label)
            assertEquals(label, reference, homeBounds(str(R.string.all_contacts), label))
            marker.flow.value = true
            val marked = str(R.string.app_new, label)
            waitFor(marked)
            assertEquals(label, reference, homeBounds(str(R.string.all_contacts), marked))
            marker.flow.value = false
            waitGone(marked)
        }
    }

    @Test
    fun anyAppNameKeepsTheBounds() = assertAnyAppNameKeepsBounds(null)

    @Test
    fun anyAppNameKeepsTheBoundsAtMediumFontScale() = assertAnyAppNameKeepsBounds(1.3f)

    /** The marker text for Signal reads exactly as before it took the app name. */
    @Test
    fun signalMarkerTextIsUnchanged() {
        locale = "en"
        assertEquals("Signal · new", str(R.string.app_new, str(R.string.app_signal)))
        locale = "de"
        assertEquals("Signal · neu", str(R.string.app_new, str(R.string.app_signal)))
    }

    @Test
    fun markersKeepTileAndButtonBoundsInEnglish() {
        locale = "en"
        assertMarkersKeepBounds(null)
    }

    @Test
    fun markersKeepTileAndButtonBoundsInEnglishAtLargeFontScale() {
        locale = "en"
        assertMarkersKeepBounds(2f)
    }

    @Test
    fun tileMarkerIsLargeForOneAndTwoLineNames() {
        repository = Contacts(listOf(anna, ute), listOf(anna, ute))
        show(1f)
        callLogChanged(missed("+4915500000001", at(17, 14, 10)), missed("+4915500000005", at(17, 14, 20)))
        waitForCount(tileText, 2)
        val sizes = rule.onAllNodesWithTag("tileMarker", useUnmergedTree = true).fetchSemanticsNodes().map {
            val layout = mutableListOf<TextLayoutResult>().also { r ->
                assertTrue("no text layout", it.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(r))
            }.single()
            assertFalse(layout.hasVisualOverflow)
            assertEquals(tileText, layout.layoutInput.text.text)
            layout.layoutInput.style.fontSize.value
        }
        android.util.Log.i("MarkerTest", "tile marker font sizes (sp): Anna (two-line name), Ute (one line): $sizes")
        // Anna Beispiel takes two lines, Ute one; both markers get at least the app's 22sp minimum less a little.
        assertEquals(2, sizes.size)
        assertTrue("tile marker too small: $sizes", sizes.all { it >= 20f })
    }

    @Test
    fun missedCallOfFavouriteMarksTileCountsAndListsIt() {
        show()
        rule.onNodeWithText(str(R.string.all_contacts)).assertIsDisplayed()
        callLogChanged(missed("+4915500000002", at(16, 14, 10)))
        waitFor(str(R.string.all_contacts_missed, 1))
        // The tile says only that she called; TalkBack reads it together with the name.
        tile("Bernd Muster").assert(hasText(tileText))
        rule.onAllNodesWithText("gestern", substring = true).assertCountEquals(0)
        rule.onNodeWithText(str(R.string.all_contacts_missed, 1)).performClick()
        waitFor("Clara Test")
        assertTrue(bounds(row("Bernd Muster")).top < bounds(row("Anna Beispiel")).top)
        row("Bernd Muster").assert(hasText("hat angerufen, gestern 14:10"))
        // Tapping still asks first; cancelling does not clear the marker.
        row("Bernd Muster").performClick()
        rule.onNodeWithText(str(R.string.cancel)).performClick()
        assertTrue(calls.isEmpty())
        rule.onNodeWithText("hat angerufen, gestern 14:10").assertIsDisplayed()
    }

    @Test
    fun missedCallOfOtherContactMarksButtonAndPutsItFirstInTheList() {
        show()
        callLogChanged(missed("+4915500000004", at(15, 18, 30)))
        waitFor(str(R.string.all_contacts_missed, 1))
        rule.onAllNodesWithText("angerufen", substring = true).assertCountEquals(0)
        rule.onNodeWithText(str(R.string.all_contacts_missed, 1)).performClick()
        waitFor("Clara Test")
        val order = listOf("Clara Test", "Anna Beispiel", "Bernd Muster", "Hausarzt Praxis")
            .map { bounds(row(it)).top }
        assertEquals(order.sorted(), order)
        row("Clara Test").assert(hasText("hat angerufen, Dienstag 18:30"))
        rule.onAllNodesWithText("hat angerufen", substring = true).assertCountEquals(1)
    }

    @Test
    fun longestListLabelFitsTheRowAtLargeFontScale() {
        // Saturday morning; the call was on Thursday: the weekday label is the longest one in German.
        assertLongestLabelFits(
            now = at(19, 10, 0),
            call = at(17, 14, 10),
            count = 1,
            expected = "hat angerufen, Donnerstag 14:10",
        )
    }

    @Test
    fun longestEnglishListLabelFitsTheRowAtLargeFontScale() {
        // Friday morning; the calls were on Wednesday at 12:50 PM: the longest weekday and the widest time in English.
        locale = "en"
        val clock = DateTimeFormatter.ofPattern(
            clockPattern(DateFormat.is24HourFormat(localizedContext("en"))),
            Locale.ENGLISH,
        ).format(LocalDateTime.of(2026, 12, 16, 12, 50))
        assertLongestLabelFits(
            now = at(18, 10, 0),
            call = at(16, 12, 50),
            count = 3,
            expected = str(R.string.missed_call_several, 3) + ", Wednesday " + clock,
        )
    }

    private fun assertLongestLabelFits(now: Long, call: Long, count: Int, expected: String) {
        this.now = now
        show(2f)
        callLogChanged(*Array(count) { missed("+4915500000004", call - it * 60_000L) })
        waitFor(str(R.string.all_contacts_missed, 1))
        val homeRowBefore = bounds(rule.onNode(hasText(str(R.string.all_contacts_missed, 1)) and hasClickAction()))
        rule.onNodeWithText(str(R.string.all_contacts_missed, 1)).performClick()
        waitFor(expected)
        val rowBounds = bounds(row("Clara Test"))
        val label = rule.onNode(hasText(expected), useUnmergedTree = true)
        val layout = layoutOf(label)
        assertFalse(layout.hasVisualOverflow)
        assertEquals(1, layout.lineCount)
        val labelBounds = bounds(label)
        assertTrue(labelBounds.left + layout.size.width <= rowBounds.right)
        // The row keeps the height of an unmarked row (same name, the number line instead).
        assertEquals(bounds(row("Anna Beispiel")).height, rowBounds.height, 1f)
        assertTrue(homeRowBefore.height > 0)
    }

    @Test
    fun secondNumberOfAContactCounts() {
        show()
        callLogChanged(missed("030 7654321", at(17, 11, 0)))
        waitFor(tileText)
        tile("Bernd Muster").assert(hasText(tileText))
    }

    @Test
    fun newerOutgoingCallEndsTheMarker() {
        show()
        val missedCall = missed("+4915500000001", at(17, 14, 10))
        callLogChanged(missedCall)
        waitFor(tileText)
        callLogChanged(missedCall, CallRecord("015500000001", CallKind.TALKED, at(17, 14, 20)))
        waitGone(tileText)
        rule.onNodeWithText(str(R.string.all_contacts)).assertIsDisplayed()
    }

    @Test
    fun markerExpiresAfterTheConfiguredHours() {
        show()
        callLogChanged(missed("+4915500000001", at(16, 14, 10)))
        waitFor(tileText)
        // 48 hours later; the next clock tick re-evaluates the marker (the fake returns the row regardless).
        now = at(18, 14, 10)
        tick()
        waitGone(tileText)
        rule.onAllNodesWithText("angerufen", substring = true).assertCountEquals(0)
    }

    @Test
    fun labelsFollowATimeZoneChange() {
        val berlin = ZoneId.of("Europe/Berlin")
        val utc = ZoneId.of("UTC")
        zone = berlin
        // 00:30 in Berlin on the 17th; the call came at 23:30 Berlin time on the 16th = 22:30 UTC.
        now = at(17, 0, 30, berlin)
        show()
        callLogChanged(missed("+4915500000004", at(16, 23, 30, berlin)))
        waitFor(str(R.string.all_contacts_missed, 1))
        rule.onNodeWithText(str(R.string.all_contacts_missed, 1)).performClick()
        waitFor("hat angerufen, gestern 23:30")
        // Moved to UTC: it is 23:30 on the 16th there, the call was today at 22:30.
        zone = utc
        tick()
        waitFor("hat angerufen, 22:30")
    }

    @Test
    fun unknownWithheldAndUnsavedNumbersAreIgnored() {
        show()
        callLogChanged(missed(null, at(17, 14, 0)), missed("+4990012345", at(17, 14, 5)), missed("", at(17, 14, 6)))
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        rule.onAllNodesWithText("angerufen", substring = true).assertCountEquals(0)
        rule.onNodeWithText(str(R.string.all_contacts)).assertIsDisplayed()
    }

    @Test
    fun unreadableCallLogLeavesEverythingElseAlone() {
        // As without READ_CALL_LOG: the source fails; contacts, buttons and the permission state stay as they are.
        callLog.failure = SecurityException("no READ_CALL_LOG")
        show()
        callLogChanged(missed("+4915500000001", at(17, 14, 10)))
        rule.waitForIdle()
        rule.onNodeWithText("Bernd Muster").assertIsDisplayed()
        rule.onNodeWithText(str(R.string.all_contacts)).assertIsDisplayed()
        rule.onAllNodesWithText("angerufen", substring = true).assertCountEquals(0)
        assertEquals(0, permissionLost)
    }

    @Test
    fun signalMarkerFollowsTheNotifications() {
        show()
        rule.onNodeWithText(str(R.string.app_signal)).assertIsDisplayed()
        marker.flow.value = true
        waitFor(str(R.string.app_new, str(R.string.app_signal)))
        rule.onNode(hasText(str(R.string.app_new, str(R.string.app_signal))) and hasClickAction()).assertIsDisplayed()
        rule.onAllNodesWithText(str(R.string.app_signal)).assertCountEquals(0)
        // Read or dismissed.
        marker.flow.value = false
        waitFor(str(R.string.app_signal))
        rule.onAllNodesWithText(str(R.string.app_new, str(R.string.app_signal))).assertCountEquals(0)
    }

    @Test
    fun realHolderShowsNoMarkerWithoutAConnectedListener() {
        // The production holder, fed only by SignalNotificationListener.
        appMarker = AppNotificationMarker
        AppNotificationMarker.set(false)
        try {
            // Never connected (no notification access): false, the button looks as before.
            show()
            rule.onNodeWithText(str(R.string.app_signal)).assertIsDisplayed()
            rule.onAllNodesWithText(str(R.string.app_new, str(R.string.app_signal))).assertCountEquals(0)
            // Connected and Signal has a message.
            rule.runOnIdle { AppNotificationMarker.set(true) }
            waitFor(str(R.string.app_new, str(R.string.app_signal)))
            // The listener loses its connection (access revoked, process trimmed): the marker goes, a rebind is asked.
            rule.runOnIdle { SignalNotificationListener().onListenerDisconnected() }
            waitFor(str(R.string.app_signal))
            rule.onAllNodesWithText(str(R.string.app_new, str(R.string.app_signal))).assertCountEquals(0)
            assertFalse(AppNotificationMarker.active.value)
        } finally {
            AppNotificationMarker.set(false)
        }
    }

    @Test
    fun markersDoNotReloadContactsOrChangeTheTileOrder() {
        show()
        val reads = repository.allReads
        val annaBefore = bounds(tile("Anna Beispiel"))
        callLogChanged(missed("+4915500000002", at(17, 14, 10)))
        waitFor(tileText)
        assertEquals(reads, repository.allReads)
        assertEquals(annaBefore, bounds(tile("Anna Beispiel")))
        assertTrue(bounds(tile("Anna Beispiel")).left < bounds(tile("Bernd Muster")).left)
    }

    @Test
    fun germanNumberFormsAreTheSameNumber() {
        assertTrue(sameNumberIn("DE", "0307654321", "+49 30 7654321"))
        assertTrue(sameNumberIn("DE", "015500000001", "+4915500000001"))
        assertFalse(sameNumberIn("DE", "015500000001", "+4915500000002"))
    }
}
