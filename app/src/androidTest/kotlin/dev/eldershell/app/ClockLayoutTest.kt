package dev.eldershell.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.ui.ClockHeader
import dev.eldershell.app.ui.theme.AppTheme
import dev.eldershell.app.ui.theme.Space
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.time.LocalDateTime

/**
 * The home clock on narrow phones (360 dp and 320 dp, narrower than the 411 dp test emulator), at font scale 1 and
 * at 2 (which the header caps): the English 12-hour time stays on one centred line, and the 24-hour time keeps its
 * full size, so it looks as before. The 12-hour time never makes the clock taller. On Android 14+ large text scales non-linearly, so at
 * 360 dp "12:59 PM" fits at full size; 320 dp is where it has to shrink (and where Android 13, scaling linearly, is
 * already at 360 dp).
 */
@RunWith(Parameterized::class)
class ClockLayoutTest(private val fontScale: Float, private val widthDp: Int) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "fontScale={0}, width={1}dp")
        fun cases() = listOf(arrayOf<Any>(1f, 360), arrayOf<Any>(2f, 360), arrayOf<Any>(1f, 320), arrayOf<Any>(2f, 320))

        /** Highest font scale the clock header follows (HomeScreen.ClockHeader). */
        const val CAP = 1.15f
    }

    @get:Rule
    val rule = createComposeRule()

    private var pattern by mutableStateOf("h:mm a")
    private var time by mutableStateOf(LocalDateTime.of(2026, 12, 18, 12, 59))

    private fun show() {
        val base = Density(InstrumentationRegistry.getInstrumentation().targetContext)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                InLocale("en") {
                    AppTheme {
                        Box(Modifier.width(widthDp.dp).padding(horizontal = Space.Large)) {
                            ClockHeader(
                                tick = 0,
                                onLongPress = {},
                                chargeHint = false,
                                fixedTime = time,
                                clock = pattern,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun clock(): Pair<TextLayoutResult, Rect> {
        rule.waitForIdle()
        val node = rule.onNodeWithTag("clockTime", useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue("no text layout", node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
        return layouts.single() to node.boundsInRoot
    }

    private fun assertOneCentredLine(layout: TextLayoutResult, text: String) {
        assertEquals(text, layout.layoutInput.text.text)
        assertEquals("\"$text\" at font scale $fontScale", 1, layout.lineCount)
        assertFalse(layout.multiParagraph.didExceedMaxLines)
        assertFalse("\"$text\" ellipsized", layout.isLineEllipsized(0))
        // Every glyph inside the clock's width (a clipped one would end past it).
        val last = layout.getBoundingBox(text.length - 1).right
        assertTrue("\"$text\" ends at $last of ${layout.size.width}", last <= layout.size.width + 1f)
        val left = layout.getLineLeft(0)
        val right = layout.getLineRight(0)
        assertTrue(
            "\"$text\" wider than the clock: ${right - left} > ${layout.size.width}",
            right - left <= layout.size.width + 1f,
        )
        assertEquals("\"$text\" not centred", left, layout.size.width - right, 2f)
    }

    @Test
    fun twelveHourTimeStaysOnOneCentredLineAndTwentyFourHourTimeKeepsItsSize() {
        show()
        val (twelve, twelveBounds) = clock()
        assertOneCentredLine(twelve, "12:59 PM")

        pattern = "HH:mm"
        time = LocalDateTime.of(2026, 12, 18, 23, 59)
        val (twentyFour, twentyFourBounds) = clock()
        assertOneCentredLine(twentyFour, "23:59")
        // Full size, as with the plain Text before: displayLarge, 68 sp (the font scale cap applies on top).
        assertEquals(68f, twentyFour.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(minOf(fontScale, CAP), twentyFour.layoutInput.density.fontScale, 0.001f)
        // The clock does not move or grow for the wider 12-hour time (shrunk to fit, its line is a little lower).
        assertEquals(twentyFourBounds.left, twelveBounds.left, 0.5f)
        assertEquals(twentyFourBounds.right, twelveBounds.right, 0.5f)
        assertEquals(twentyFourBounds.top, twelveBounds.top, 0.5f)
        assertTrue(
            "12-hour clock taller: $twelveBounds vs $twentyFourBounds",
            twelveBounds.bottom <= twentyFourBounds.bottom + 0.5f,
        )
        android.util.Log.i(
            "ClockLayoutTest",
            "font scale $fontScale, $widthDp dp: 12h at ${twelve.layoutInput.style.fontSize} " +
                "(${(twelve.getLineRight(0) - twelve.getLineLeft(0)) / rule.density.density} of " +
                "${twelve.size.width / rule.density.density} dp, last glyph ends at " +
                "${twelve.getBoundingBox(twelve.layoutInput.text.length - 1).right / rule.density.density} dp, " +
                "overflow ${twelve.didOverflowWidth}, line height ${twelve.size.height}), 24h at ${twentyFour.layoutInput.style.fontSize}",
        )
    }
}
