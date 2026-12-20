package dev.eldershell.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.ui.DialPadScreen
import dev.eldershell.app.ui.PinPad
import dev.eldershell.app.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The PIN pad and the dial pad on a small screen (360 × 720 dp) at every font size the admin area offers, in German
 * and English: every key is fully on screen, its label on one line, not cut off and inside its button. The PIN pad is
 * checked with its longest title and message (repeating a new PIN after a mismatch).
 */
@RunWith(Parameterized::class)
class PadsFontScaleTest(private val fontScale: Float, private val tag: String) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "fontScale={0} {1}")
        fun cases() = listOf(1f, 1.15f, 1.3f).flatMap { scale -> listOf("de", "en").map { arrayOf<Any>(scale, it) } }
    }

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun str(id: Int) = localizedContext(tag).getString(id)

    private fun show(content: @Composable () -> Unit) {
        val base = Density(InstrumentationRegistry.getInstrumentation().targetContext)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                InLocale(tag) {
                    AppTheme {
                        Box(Modifier.size(SCREEN_WIDTH.dp, SCREEN_HEIGHT.dp)) { content() }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private val digits = (0..9).map { it.toString() }

    @Test
    fun everyKeyOfThePinPadFits() {
        show {
            PinPad(
                title = str(R.string.admin_pin_repeat),
                message = str(R.string.admin_pin_rule_mismatch),
                accepting = true,
                onSubmit = {},
                onBack = {},
            )
        }
        (digits + listOf(str(R.string.delete), str(R.string.pin_ok), str(R.string.back))).forEach(::assertKeyFits)
    }

    @Test
    fun everyKeyOfTheDialPadFits() {
        show { DialPadScreen(onCall = {}, onBack = {}) }
        (digits + listOf(str(R.string.delete), str(R.string.call), str(R.string.back))).forEach(::assertKeyFits)
    }

    private fun assertKeyFits(label: String) {
        val where = "\"$label\" ($tag, font scale $fontScale)"
        val button = rule.onNode(hasText(label) and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val screen = with(rule.density) { Rect(0f, 0f, SCREEN_WIDTH.dp.toPx(), SCREEN_HEIGHT.dp.toPx()) }
        assertTrue("$where: button $button not on the screen $screen", contains(screen, button))
        val text = rule.onAllNodes(
            hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().single()
        assertTrue("$where: label ${text.boundsInRoot} outside its button $button", contains(button, text.boundsInRoot))
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue("no text layout", text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
        layouts.forEach {
            assertEquals("$where: label wraps", 1, it.lineCount)
            assertFalse("$where: label ellipsized", it.isLineEllipsized(0))
            assertFalse("$where: label exceeds its lines", it.multiParagraph.didExceedMaxLines)
            assertFalse("$where: label cut off in height", it.didOverflowHeight)
            // The label's own layout must fit the height its node got.
            assertTrue("$where: label taller than its room", it.size.height <= text.size.height + 1)
        }
    }

    // A pixel of tolerance for rounding.
    private fun contains(outer: Rect, inner: Rect): Boolean {
        val horizontal = inner.left >= outer.left - 1 && inner.right <= outer.right + 1
        return horizontal && inner.top >= outer.top - 1 && inner.bottom <= outer.bottom + 1
    }
}

private const val SCREEN_WIDTH = 360
private const val SCREEN_HEIGHT = 720
