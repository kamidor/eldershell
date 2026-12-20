package dev.eldershell.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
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
import dev.eldershell.app.apps.ResolvedAppButton
import dev.eldershell.app.contacts.Contact
import dev.eldershell.app.contacts.ContactPhotoSource
import dev.eldershell.app.contacts.ContactsRepository
import dev.eldershell.app.markers.CallKind
import dev.eldershell.app.markers.CallLogSource
import dev.eldershell.app.markers.CallRecord
import dev.eldershell.app.markers.sameNumberIn
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.power.BatteryReading
import dev.eldershell.app.power.BatterySource
import dev.eldershell.app.ui.AppRoot
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private class ExtrasContacts(private val favs: List<Contact>) : ContactsRepository {
    override suspend fun favourites() = favs
    override suspend fun all() = favs
}

private class ExtrasCallLog : CallLogSource {
    var calls: List<CallRecord> = emptyList()
    override suspend fun recentCalls(sinceMillis: Long) = calls
    override fun numberMatcher(): (String, String) -> Boolean = { a, b -> sameNumberIn("DE", a, b) }
}

private object ExtrasNoAdmin : AdminBackend {
    override fun snapshot() = AdminSnapshot(false, emptyList(), null, 0, false)
    override fun startMaintenance() = true
    override fun endMaintenance() = true
    override fun endEscape() = true
    override fun release() = ReleaseResult(false, emptyList())
    override fun restartGuard() = Unit
}

/** Battery fake: [initial] stands for the sticky broadcast, [push] for a later one. */
private class FakeBattery(private val initial: BatteryReading?) : BatterySource {
    var listener: ((BatteryReading?) -> Unit)? = null
    var observers = 0
    override fun observe(onReading: (BatteryReading?) -> Unit): AutoCloseable {
        observers++
        listener = onReading
        onReading(initial)
        return AutoCloseable {
            observers--
            listener = null
        }
    }
    fun push(reading: BatteryReading?) = listener?.invoke(reading)
}

/** Photo fake: contacts in [withPhoto] get a photo once [gate] is opened; [failure] is thrown instead. */
private class FakePhotos(private val withPhoto: Set<Long>) : ContactPhotoSource {
    val gate = CompletableDeferred<Unit>()
    var failure: Exception? = null
    val sizes = mutableListOf<Pair<Int, Int>>()

    @Volatile var calls = 0
    override fun peek(contactId: Long): ImageBitmap? = null
    override suspend fun photo(contact: Contact, widthPx: Int, heightPx: Int): ImageBitmap? {
        gate.await()
        calls++
        failure?.let { throw it }
        synchronized(sizes) { sizes += widthPx to heightPx }
        return if (contact.id in withPhoto) ImageBitmap(widthPx, heightPx) else null
    }
}

private val anna = Contact(1, "Anna Beispiel", "+4915500000001")
private val bernd = Contact(2, "Bernd Muster", "+4915500000002")
private val ute = Contact(5, "Ute", "+4915500000005")

/** The charge hint ("Please charge") and the contact photos on the home screen, with fakes. Instrumented. */
@RunWith(AndroidJUnit4::class)
class HomeExtrasTest {
    @get:Rule
    val rule = createComposeRule()

    private val callLog = ExtrasCallLog()
    private val callLogKey = mutableIntStateOf(0)
    private val reloadKey = mutableIntStateOf(0)
    private val now = System.currentTimeMillis()

    // Photos are off by default until the owner decides; the feature itself is tested.
    private var homeSettings by androidx.compose.runtime.mutableStateOf(
        dev.eldershell.app.settings.DeviceSettings.DEFAULTS.copy(showContactPhotos = true),
    )

    /** The language of the app's texts in this test. */
    private var locale = "de"

    private fun str(id: Int, vararg args: Any) = localizedContext(locale).getString(id, *args)

    private val hint get() = str(R.string.charge_hint)

    private fun show(battery: BatterySource, photos: ContactPhotoSource? = null, fontScale: Float? = null) {
        val base = Density(InstrumentationRegistry.getInstrumentation().targetContext)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale ?: base.fontScale)) {
                InLocale(locale) {
                    AppRoot(
                        repository = ExtrasContacts(listOf(anna, bernd, ute)),
                        permissionsGranted = true,
                        homeAppButton = ResolvedAppButton(R.string.app_signal, android.content.Intent("signal")),
                        appButtons = emptyList(),
                        reloadKey = reloadKey.intValue,
                        homeSignal = 0,
                        onRequestPermissions = {},
                        onCall = {},
                        onLaunchApp = {},
                        onOpenSystemApp = { true },
                        adminBackend = ExtrasNoAdmin,
                        pinChecker = PinChecker("4711", clock = { 0L }),
                        callLog = callLog,
                        callLogKey = callLogKey.intValue,
                        wallClock = { now },
                        battery = battery,
                        contactPhotos = photos,
                        settings = homeSettings,
                    )
                }
            }
        }
        waitFor("Anna Beispiel")
    }

    private fun waitFor(text: String) {
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitGone(text: String) {
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }

    private fun waitForTag(tag: String, count: Int) {
        rule.waitUntil(5_000) {
            rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size == count
        }
    }

    private fun tile(name: String) = rule.onNode(hasText(name) and hasClickAction())
    private fun name(text: String) = rule.onNode(hasText(text), useUnmergedTree = true)
    private fun bounds(node: SemanticsNodeInteraction): Rect = node.fetchSemanticsNode().boundsInRoot

    private fun homeBounds() = listOf(
        bounds(tile("Anna Beispiel")),
        bounds(tile("Bernd Muster")),
        bounds(tile("Ute")),
        bounds(name("Anna Beispiel")),
        bounds(name("Bernd Muster")),
        bounds(name("Ute")),
        bounds(rule.onNode(hasText(str(R.string.dial_number)) and hasClickAction())),
        bounds(rule.onNode(hasText(str(R.string.apps)) and hasClickAction())),
    )

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        assertTrue("no text layout", node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
        return results.single()
    }

    private fun low(percent: Int) = BatteryReading(percent, charging = false)

    // Charge hint ("Please charge")

    private fun assertHintKeepsLayout(fontScale: Float?) {
        val battery = FakeBattery(low(80))
        show(battery, fontScale = fontScale)
        val before = homeBounds()
        rule.onAllNodesWithText(hint).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        rule.runOnIdle { battery.push(low(15)) }
        waitFor(hint)
        assertEquals(before, homeBounds())
        val node = rule.onNodeWithText(hint).fetchSemanticsNode()
        val layout = layoutOf(node)
        assertFalse(layout.hasVisualOverflow)
        assertEquals(1, layout.lineCount)
        android.util.Log.i(
            "HomeExtrasTest",
            "charge hint at font scale $fontScale: ${layout.layoutInput.style.fontSize}",
        )
        assertTrue(
            "hint too small: ${layout.layoutInput.style.fontSize}",
            layout.layoutInput.style.fontSize.value >= 22f,
        )
    }

    @Test
    fun chargeHintKeepsTheLayout() = assertHintKeepsLayout(null)

    @Test
    fun chargeHintKeepsTheLayoutAtLargeFontScale() = assertHintKeepsLayout(2f)

    @Test
    fun chargeHintKeepsTheLayoutInEnglish() {
        locale = "en"
        assertHintKeepsLayout(null)
    }

    @Test
    fun chargeHintKeepsTheLayoutInEnglishAtLargeFontScale() {
        locale = "en"
        assertHintKeepsLayout(2f)
    }

    @Test
    fun chargeHintFromTheStickyReadingAtOnce() {
        show(FakeBattery(low(10)))
        waitFor(hint)
    }

    @Test
    fun chargerEndsTheHintAndHysteresisKeepsIt() {
        val battery = FakeBattery(low(19))
        show(battery)
        waitFor(hint)
        rule.runOnIdle { battery.push(BatteryReading(19, charging = true)) }
        waitGone(hint)
        rule.runOnIdle { battery.push(low(19)) }
        waitFor(hint)
        // Just above the threshold: still shown, also after a sub-screen.
        rule.runOnIdle { battery.push(low(21)) }
        rule.onNodeWithText(str(R.string.apps)).performClick()
        rule.onNodeWithText(str(R.string.back)).performClick()
        waitFor("Anna Beispiel")
        rule.onNodeWithText(hint).fetchSemanticsNode()
        rule.runOnIdle { battery.push(low(25)) }
        waitGone(hint)
        // Unknown level: no hint.
        rule.runOnIdle { battery.push(BatteryReading(null, charging = false)) }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText(hint).fetchSemanticsNodes().isEmpty())
        assertEquals(1, battery.observers)
    }

    // Contact photos

    private fun missed(number: String) = CallRecord(number, CallKind.MISSED, now - 60_000)

    private fun avatar(): Rect =
        rule.onAllNodesWithTag("tilePhoto", useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot

    private fun assertAvatarFitsAboveTheName(fontScale: Float?) {
        val photos = FakePhotos(withPhoto = setOf(anna.id))
        show(FakeBattery(null), photos, fontScale)
        val before = homeBounds()
        assertTrue(rule.onAllNodesWithTag("tilePhoto", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        photos.gate.complete(Unit)
        waitForTag("tilePhoto", 1)
        rule.waitForIdle()
        // Nothing moves or changes size: tiles, names, buttons.
        assertEquals(before, homeBounds())
        assertEquals(30f, layoutOf(name("Anna Beispiel").fetchSemanticsNode()).layoutInput.style.fontSize.value, 0.01f)
        // A round avatar in the tile, above the name, centred, at least as large as the phone icon it replaces.
        val tile = bounds(tile("Anna Beispiel"))
        val nameBounds = bounds(name("Anna Beispiel"))
        val a = avatar()
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        android.util.Log.i(
            "HomeExtrasTest",
            "avatar at font scale $fontScale: ${a.width / density} dp, tile ${tile.height / density} dp",
        )
        assertEquals(a.width, a.height, 1f)
        assertTrue("avatar ${a.width / density} dp", a.width >= 28 * density - 1)
        assertTrue(a.top >= tile.top && a.left >= tile.left && a.right <= tile.right)
        assertTrue("avatar overlaps the name", a.bottom <= nameBounds.top)
        assertEquals(tile.center.x, a.center.x, 2f)
        // Loaded square, at one fixed size.
        synchronized(photos.sizes) {
            assertTrue(photos.sizes.isNotEmpty())
            photos.sizes.forEach { (w, h) -> assertEquals(w, h) }
        }
    }

    @Test
    fun photoAppearsWithoutMovingAnything() = assertAvatarFitsAboveTheName(null)

    @Test
    fun photoAppearsWithoutMovingAnythingAtLargeFontScale() = assertAvatarFitsAboveTheName(2f)

    @Test
    fun photoIsCheckedAgainOnReloadAndAFailureKeepsIt() {
        val photos = FakePhotos(withPhoto = setOf(anna.id)).apply { gate.complete(Unit) }
        show(FakeBattery(null), photos)
        waitForTag("tilePhoto", 1)
        rule.waitForIdle()
        val first = photos.calls
        // Other recompositions of the home screen (here a call log reload) do not query again.
        rule.runOnIdle { callLogKey.intValue++ }
        rule.waitForIdle()
        assertEquals(first, photos.calls)
        // A transient failure on reload keeps the photo.
        photos.failure = IllegalStateException("provider gone")
        rule.runOnIdle { reloadKey.intValue++ }
        rule.waitUntil(5_000) { photos.calls > first }
        rule.waitForIdle()
        assertEquals(1, rule.onAllNodesWithTag("tilePhoto", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun failingPhotoSourceLeavesTheNameTiles() {
        val photos = FakePhotos(withPhoto = setOf(anna.id, bernd.id)).apply { failure = SecurityException("no access") }
        show(FakeBattery(null), photos)
        val before = homeBounds()
        photos.gate.complete(Unit)
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithTag("tilePhoto", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertEquals(before, homeBounds())
    }

    @Test
    fun photosOffMeansPlainTiles() {
        show(FakeBattery(null), photos = null)
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithTag("tilePhoto", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun allContactsListHasNoPhotos() {
        val photos = FakePhotos(withPhoto = setOf(anna.id, bernd.id, ute.id)).apply { gate.complete(Unit) }
        show(FakeBattery(null), photos)
        waitForTag("tilePhoto", 3)
        rule.onNodeWithText(str(R.string.all_contacts)).performClick()
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithTag("tilePhoto", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    private fun assertMarkerOnPhotoReadable(fontScale: Float?) {
        val photos = FakePhotos(withPhoto = setOf(anna.id, ute.id))
        show(FakeBattery(null), photos, fontScale)
        val plain = homeBounds()
        photos.gate.complete(Unit)
        waitForTag("tilePhoto", 2)
        callLog.calls = listOf(missed("+4915500000001"))
        rule.runOnIdle { callLogKey.intValue++ }
        waitForTag("tileMarker", 1)
        rule.waitForIdle()
        assertEquals(plain, homeBounds())
        // Anna is marked: the marker line takes the room above the name, the avatar gives way. Ute keeps hers.
        tile("Anna Beispiel").assert(hasText(str(R.string.missed_call_once)))
        val layout =
            layoutOf(rule.onAllNodesWithTag("tileMarker", useUnmergedTree = true).fetchSemanticsNodes().single())
        assertFalse(layout.hasVisualOverflow)
        assertTrue(
            "marker too small: ${layout.layoutInput.style.fontSize}",
            layout.layoutInput.style.fontSize.value >= 20f,
        )
        assertEquals(1, rule.onAllNodesWithTag("tilePhoto", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue(avatar().top >= bounds(tile("Ute")).top)
        // Mark gone: the avatar is back.
        callLog.calls = emptyList()
        rule.runOnIdle { callLogKey.intValue++ }
        waitForTag("tilePhoto", 2)
    }

    @Test
    fun missedCallMarkerOnAPhotoTile() = assertMarkerOnPhotoReadable(null)

    @Test
    fun missedCallMarkerOnAPhotoTileAtLargeFontScale() = assertMarkerOnPhotoReadable(2f)

    @Test
    fun noChargeHintBeforeTheSettingsAreLoadedAndNoneHeldFromAnOldThreshold() {
        // Not loaded yet: no hint even at 12 %, where the default threshold 20 % would show it.
        homeSettings = dev.eldershell.app.settings.DeviceSettings.NOT_LOADED
        val battery = FakeBattery(low(12))
        show(battery)
        rule.waitForIdle()
        rule.onAllNodesWithText(hint).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        // Loaded: this phone's threshold is 10 %, 12 % is above it.
        homeSettings = homeSettings.copy(lowBatteryPercent = 10, showMissedCalls = true, showSignalMarker = true)
        rule.waitForIdle()
        rule.onAllNodesWithText(hint).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        // A hint shown against 20 % is not held (hysteresis) once the threshold is 10 %.
        homeSettings = homeSettings.copy(lowBatteryPercent = 20)
        waitFor(hint)
        homeSettings = homeSettings.copy(lowBatteryPercent = 10)
        waitGone(hint)
    }
}
