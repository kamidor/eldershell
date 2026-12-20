package dev.eldershell.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Pale tint of [Accent] for switch tracks and selected containers. */
private val AccentContainer = Color(0xFFD6E4F7)
private val Outline = Color(0xFF79747E)
private val OutlineVariant = Color(0xFFD5CFC4)

private val adminColors = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = AccentContainer,
    onPrimaryContainer = Accent,
    secondaryContainer = AccentContainer,
    onSecondaryContainer = Ink,
    background = Background,
    onBackground = Ink,
    surface = Background,
    onSurface = Ink,
    surfaceVariant = DisabledFill,
    onSurfaceVariant = NeutralText,
    surfaceContainer = Background,
    surfaceContainerLow = Background,
    surfaceContainerHigh = DisabledFill,
    surfaceContainerHighest = DisabledFill,
    error = BadRed,
    onError = Color.White,
    errorContainer = WarnFill,
    onErrorContainer = BadRed,
    outline = Outline,
    outlineVariant = OutlineVariant,
)

/**
 * Compact look of the admin area (for the caregiver, not the senior): the standard Material 3 type scale and
 * the colours of [Design.kt][Accent]. Only the admin and "Manage apps" screens use it.
 */
@Composable
fun AdminTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = adminColors, typography = Typography(), content = content)
}
