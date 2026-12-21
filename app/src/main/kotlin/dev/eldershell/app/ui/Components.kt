package dev.eldershell.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import dev.eldershell.app.ui.theme.Accent
import dev.eldershell.app.ui.theme.CallGreen
import dev.eldershell.app.ui.theme.DisabledFill
import dev.eldershell.app.ui.theme.DisabledText
import dev.eldershell.app.ui.theme.Ink
import dev.eldershell.app.ui.theme.MarkerFill
import dev.eldershell.app.ui.theme.MarkerOutline
import dev.eldershell.app.ui.theme.MarkerText
import dev.eldershell.app.ui.theme.NeutralFill
import dev.eldershell.app.ui.theme.NeutralOutline
import dev.eldershell.app.ui.theme.Radius
import dev.eldershell.app.ui.theme.Space
import dev.eldershell.app.ui.theme.TileBorder
import dev.eldershell.app.ui.theme.TileFill

/** [Key] is the lighter, tinted look of the dial pad digits. */
enum class ButtonKind { Primary, Call, Neutral, Key }

/**
 * Large button: at least 72dp high, grows with wrapped text. [icon] is decorative and sits left of the text.
 * [fontSize] overrides the label size (dial pad digits).
 *
 * [markerText] shows the button in the marker style with that label instead of [text]. The button keeps exactly the
 * size it has with [text] (an invisible copy of it reserves the room) and the marker label shrinks to fit. The marker
 * look also wins over the disabled look: a marker only exists while its app is installed.
 */
@Composable
fun BigButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary,
    enabled: Boolean = true,
    shrinkToFit: Boolean = false,
    icon: ImageVector? = null,
    fontSize: TextUnit = TextUnit.Unspecified,
    markerText: String? = null,
) {
    val marked = markerText != null
    val fill: Color
    val content: Color
    val outline: BorderStroke?
    if (marked) {
        fill = MarkerFill; content = MarkerText; outline = markerBorder()
    } else {
        when (kind) {
            ButtonKind.Primary -> { fill = Accent; content = Color.White; outline = null }
            ButtonKind.Call -> { fill = CallGreen; content = Color.White; outline = null }
            ButtonKind.Neutral -> {
                fill = NeutralFill; content = Ink; outline = BorderStroke(Space.Outline, NeutralOutline)
            }
            ButtonKind.Key -> {
                fill = TileFill; content = Ink; outline = BorderStroke(Space.Outline, TileBorder)
            }
        }
    }
    val textColor = if (enabled || marked) content else DisabledText
    val label = MaterialTheme.typography.labelLarge
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 72.dp),
        shape = Radius.Button,
        // Disabled: flat pale fill, grey text, no outline.
        border = if (enabled || marked) outline else null,
        elevation = null,
        contentPadding = PaddingValues(horizontal = Space.Small, vertical = Space.Medium),
        colors = ButtonDefaults.buttonColors(
            containerColor = fill,
            contentColor = content,
            disabledContainerColor = if (marked) fill else DisabledFill,
            disabledContentColor = textColor,
        ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(28.dp), tint = textColor)
                Spacer(Modifier.width(Space.Medium))
            }
            val plain = @Composable { mod: Modifier ->
                if (shrinkToFit) {
                    // One line, never broken mid-word: the font shrinks instead; what does not fit even then (a long
                    // app name) ends in an ellipsis.
                    BasicText(
                        text = text,
                        style = label.copy(color = textColor, textAlign = TextAlign.Center),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 24.sp),
                        modifier = mod,
                    )
                } else {
                    Text(
                        text = text,
                        style =
                        if (fontSize.isSpecified) {
                            label.copy(fontSize = fontSize, lineHeight = fontSize * 1.2f)
                        } else {
                            label
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = mod,
                    )
                }
            }
            if (markerText == null) {
                plain(Modifier)
            } else {
                MarkerLabelOver(
                    text = markerText,
                    style = label.copy(color = textColor),
                    // One line: a marker label never breaks, it shrinks.
                    maxLines = 1,
                    reserve = plain,
                )
            }
        }
    }
}

/** The strong orange frame of every marked element. */
fun markerBorder() = BorderStroke(Space.MarkerBorder, MarkerOutline)

/**
 * Shows [text] in exactly the room that [reserve] (the unmarked content) takes: [reserve] is laid out invisibly and
 * without semantics, [text] is drawn over it as wide as allowed and shrinks until it fits. TalkBack reads [text]
 * ([semanticsText] if given).
 */
@Composable
fun MarkerLabelOver(
    text: String,
    style: TextStyle,
    maxLines: Int,
    modifier: Modifier = Modifier,
    semanticsText: String = text,
    textAlign: TextAlign = TextAlign.Center,
    ignoreFontScale: Boolean = false,
    reserve: @Composable (Modifier) -> Unit,
) {
    val alignment = if (textAlign == TextAlign.Center) Alignment.Center else Alignment.CenterStart
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = alignment) {
        reserve(Modifier.alpha(0f).clearAndSetSemantics {})
        FittedText(
            text = text,
            style = style.copy(textAlign = textAlign),
            maxLines = maxLines,
            maxFontSize = if (style.fontSize.isSpecified) style.fontSize else 24.sp,
            semanticsText = semanticsText,
            ignoreFontScale = ignoreFontScale,
            alignment = alignment,
            modifier = Modifier
                .matchParentSize()
                // Centred labels keep clear of the thick marker frame.
                .padding(horizontal = if (textAlign == TextAlign.Center) Space.Tiny else 0.dp),
        )
    }
}

/**
 * [text] in the room [modifier] gives it, shrunk (down to 8sp) until it fits. TalkBack reads [semanticsText]; the
 * layout of the drawn text is exposed as `GetTextLayoutResult`. [ignoreFontScale]: the room is fixed, so a large
 * system font would only make the text overflow; sizes are then taken as if the font scale were 1.
 */
@Composable
fun FittedText(
    text: String,
    style: TextStyle,
    maxLines: Int,
    maxFontSize: TextUnit,
    semanticsText: String,
    modifier: Modifier = Modifier,
    ignoreFontScale: Boolean = false,
    alignment: Alignment = Alignment.Center,
) {
    // A holder, not state: storing the layout must not recompose.
    val lastLayout = remember { arrayOfNulls<TextLayoutResult>(1) }
    Box(
        modifier = modifier.clearAndSetSemantics {
            this.text = AnnotatedString(semanticsText)
            getTextLayoutResult { results ->
                val layout = lastLayout[0] ?: return@getTextLayoutResult false
                results.add(layout)
                true
            }
        },
        contentAlignment = alignment,
    ) {
        val density = LocalDensity.current
        val scaled = if (ignoreFontScale) Density(density.density, 1f) else density
        CompositionLocalProvider(LocalDensity provides scaled) {
            BasicText(
                text = text,
                // The line height follows the shrinking text.
                style = style.copy(lineHeight = 1.15.em),
                maxLines = maxLines,
                onTextLayout = { lastLayout[0] = it },
                autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = maxFontSize),
            )
        }
    }
}
