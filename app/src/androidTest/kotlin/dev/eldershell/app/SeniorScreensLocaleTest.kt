package dev.eldershell.app

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.apps.ResolvedAppButton
import dev.eldershell.app.call.CallPlan
import dev.eldershell.app.contacts.Contact
import dev.eldershell.app.contacts.ContactsRepository
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.ui.AppRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.Locale

private class LocaleContacts(private val everyone: List<Contact>) : ContactsRepository {
    override suspend fun favourites() = everyone.take(2)
    override suspend fun all() = everyone
}

private object LocaleNoAdmin : AdminBackend {
    override fun snapshot() = AdminSnapshot(false, emptyList(), null, 0, false)
    override fun startMaintenance() = true
    override fun endMaintenance() = true
    override fun endEscape() = true
    override fun release() = ReleaseResult(false, emptyList())
    override fun restartGuard() = Unit
}

/**
 * The screens the elderly user sees, in German and in English at the given font scale: on every screen the
 * buttons and tiles keep exactly the same bounds in both languages, and no text is cut off in either.
 */
@RunWith(Parameterized::class)
class SeniorScreensLocaleTest(private val fontScale: Float) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "fontScale={0}")
        fun scales() = listOf(1f, 2f)
    }

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var locale by mutableStateOf("de")
    private val calls = mutableListOf<CallPlan>()
    private var pinTime = 0L

    private fun str(id: Int, vararg args: Any) = localizedContext(locale).getString(id, *args)

    private fun show() {
        val base = Density(InstrumentationRegistry.getInstrumentation().targetContext)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                InLocale(locale) {
                    AppRoot(
                        repository = LocaleContacts(
                            listOf(
                                Contact(1, "Anna Beispiel", "030 1234567"),
                                Contact(2, "Bernd Muster", "+49 30 7654321"),
                                Contact(3, "Clara Test", "0301111111"),
                            ),
                        ),
                        permissionsGranted = true,
                        homeAppButton = ResolvedAppButton(R.string.app_signal, android.content.Intent("signal")),
                        appButtons = listOf(
                            ResolvedAppButton(R.string.app_camera, android.content.Intent("camera")),
                            ResolvedAppButton(R.string.app_gallery, android.content.Intent("gallery")),
                        ),
                        reloadKey = 0,
                        homeSignal = 0,
                        onRequestPermissions = {},
                        onCall = { calls += it },
                        onLaunchApp = {},
                        onOpenSystemApp = { true },
                        adminBackend = LocaleNoAdmin,
                        pinChecker = PinChecker("4711", clock = { pinTime }),
                    )
                }
            }
        }
        waitFor("Anna Beispiel")
    }

    private fun waitFor(text: String) {
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun clickableBounds(): List<Rect> =
        rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().map { it.boundsInRoot }

    private fun assertNoTextCutOff(where: String) {
        val nodes =
            rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        nodes.forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue("no text layout", node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
            layouts.forEach {
                // Cut off means lines or characters are lost; glyphs reaching into the line padding of a large
                // display font (the clock) are not.
                // didOverflowWidth compares the paragraph's constraint width, so a centred text that is narrower
                // than its constraint counts as overflowing; the widths of the lines themselves are what matters.
                val cut = it.multiParagraph.didExceedMaxLines ||
                    (0 until it.lineCount).any { line ->
                        it.isLineEllipsized(line) || it.getLineRight(line) - it.getLineLeft(line) > it.size.width + 1f
                    }
                assertFalse("$where ($locale, font scale $fontScale): \"${it.layoutInput.text}\" is cut off", cut)
            }
        }
    }

    /** Checks the current screen in German and English; ends in German. [probe] is a text that only English has. */
    private fun assertSameInBothLanguages(where: String, probe: Int) {
        rule.waitForIdle()
        assertNoTextCutOff(where)
        val german = clickableBounds()
        rule.runOnIdle { locale = "en" }
        rule.waitForIdle()
        // Guards against a wrapper that does not reach the texts: the English text must really be on screen.
        waitFor(str(probe))
        assertNoTextCutOff(where)
        assertEquals("$where: bounds differ between German and English", german, clickableBounds())
        rule.runOnIdle { locale = "de" }
        rule.waitForIdle()
    }

    /**
     * A dialog has a composition of its own, which takes the activity's resources rather than [InLocale]'s: for the
     * dialog the activity's resources switch language too.
     */
    @Suppress("DEPRECATION")
    private fun switchAllTo(tag: String) {
        rule.runOnUiThread {
            val res = rule.activity.resources
            res.updateConfiguration(
                Configuration(res.configuration).apply { setLocale(Locale.forLanguageTag(tag)) },
                res.displayMetrics,
            )
        }
        rule.runOnIdle { locale = tag }
        rule.waitForIdle()
    }

    private fun tap(id: Int) = rule.onNode(hasText(str(id)) and hasClickAction()).performClick()

    @Test
    fun seniorScreensKeepTheirLayoutInGermanAndEnglish() {
        show()
        assertSameInBothLanguages("home", R.string.all_contacts)

        tap(R.string.all_contacts)
        waitFor("Clara Test")
        assertSameInBothLanguages("all contacts", R.string.back)
        tap(R.string.back)

        tap(R.string.dial_number)
        "0301234567".forEach { rule.onNode(hasText(it.toString()) and hasClickAction()).performClick() }
        assertSameInBothLanguages("dial pad", R.string.call)

        // The dialog is opened once per language (see [switchAllTo]); it is only ever cancelled.
        tap(R.string.call)
        waitFor(str(R.string.cancel))
        assertNoTextCutOff("confirm dialog")
        val germanDialog = clickableBounds()
        tap(R.string.cancel)
        switchAllTo("en")
        tap(R.string.call)
        waitFor(str(R.string.cancel))
        assertNoTextCutOff("confirm dialog")
        assertEquals("confirm dialog: bounds differ between German and English", germanDialog, clickableBounds())
        tap(R.string.cancel)
        switchAllTo("de")
        assertTrue(calls.isEmpty())
        tap(R.string.back)

        tap(R.string.apps)
        waitFor(str(R.string.app_camera))
        assertSameInBothLanguages("apps page", R.string.app_camera)
        tap(R.string.back)

        // The PIN pad with its longest message: locked after three wrong PINs.
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(":", substring = true)[0].performTouchInput {
            down(center)
            advanceEventTime(3_200)
            up()
        }
        waitFor(str(R.string.pin_title))
        repeat(3) {
            "0000".forEach { d -> rule.onNode(hasText(d.toString()) and hasClickAction()).performClick() }
            rule.onNodeWithText(str(R.string.pin_ok)).performClick()
        }
        val locked = localizedContext("en").resources.getQuantityString(R.plurals.pin_locked, 30, 30)
        rule.runOnIdle { locale = "en" }
        waitFor(locked)
        rule.runOnIdle { locale = "de" }
        assertSameInBothLanguages("PIN pad", R.string.pin_ok)
    }
}
