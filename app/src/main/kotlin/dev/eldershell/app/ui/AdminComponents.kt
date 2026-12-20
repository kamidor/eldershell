package dev.eldershell.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.ui.theme.Accent
import dev.eldershell.app.ui.theme.BadRed
import dev.eldershell.app.ui.theme.GoodGreen
import dev.eldershell.app.ui.theme.NeutralText
import dev.eldershell.app.ui.theme.WarnFill

// Building blocks of the compact admin screens. They expect AdminTheme around them.

/** Top bar with a back arrow; the arrow is disabled while [backEnabled] is false. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminTopBar(title: String, backEnabled: Boolean, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = onBack, enabled = backEnabled, modifier = Modifier.testTag("adminBack")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
        },
        // AppRoot already pads for the system bars.
        windowInsets = WindowInsets(0),
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

private data class IndicatorLook(val icon: ImageVector, val color: Color, val label: Int)

private fun look(indicator: Indicator) = when (indicator) {
    Indicator.OK -> IndicatorLook(Icons.Filled.CheckCircle, GoodGreen, R.string.status_ok)
    Indicator.DRIFT -> IndicatorLook(Icons.Filled.Warning, BadRed, R.string.status_drift)
    Indicator.PAUSED_MAINTENANCE -> IndicatorLook(Icons.Filled.Build, Accent, R.string.status_paused_maintenance)
    Indicator.PAUSED_CALL -> IndicatorLook(Icons.Filled.Call, Accent, R.string.status_paused_call)
    Indicator.NOT_APPLICABLE -> IndicatorLook(Icons.Filled.Info, NeutralText, R.string.status_not_applicable)
    Indicator.NOT_MANAGED -> IndicatorLook(Icons.Filled.Info, NeutralText, R.string.status_not_managed)
    Indicator.FAILED -> IndicatorLook(Icons.Filled.Close, BadRed, R.string.status_failed)
    Indicator.NO_DEVICE_OWNER -> IndicatorLook(Icons.Filled.Info, NeutralText, R.string.status_no_owner)
    Indicator.UNKNOWN -> IndicatorLook(Icons.Filled.Info, NeutralText, R.string.status_unknown)
}

private fun Indicator.isProblem() = this == Indicator.DRIFT || this == Indicator.FAILED

/**
 * A status row: coloured icon, [headline], and below it the indicator's word (bold, coloured) plus [detail].
 * Problem rows get a red tint. The supporting text carries the test tag `indicator:<NAME>`.
 */
@Composable
fun StatusRow(headline: String, indicator: Indicator, detail: String?, modifier: Modifier = Modifier) {
    val look = look(indicator)
    val label = stringResource(look.label)
    val problem = indicator.isProblem()
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = look.color, fontWeight = FontWeight.Bold)) { append(label) }
                    if (detail != null) append(" · $detail")
                },
                color = if (problem) BadRed else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("indicator:${indicator.name}"),
            )
        },
        leadingContent = { Icon(look.icon, contentDescription = null, tint = look.color) },
        colors = ListItemDefaults.colors(
            containerColor = if (problem) WarnFill else MaterialTheme.colorScheme.background,
        ),
        modifier = modifier,
    )
}

/** A read-only fact: [headline] and its [value]. */
@Composable
fun InfoRow(headline: String, value: String, modifier: Modifier = Modifier) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = { Text(value) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = modifier,
    )
}

/** Opens something: a tappable row with a chevron. */
@Composable
fun NavigationRow(
    headline: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = supporting?.let { { Text(it) } },
        leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    )
}

/**
 * A row with a switch. With [onToggle] the whole row toggles; without it the switch is shown disabled (a fixed
 * value). [checked] always comes from loaded state; the row never flips on its own.
 */
@Composable
fun SwitchRow(
    headline: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    supportingModifier: Modifier = Modifier,
    enabled: Boolean = true,
    onToggle: (() -> Unit)? = null,
    maxHeadlineLines: Int = Int.MAX_VALUE,
    leading: (@Composable () -> Unit)? = null,
) {
    val interactive = onToggle != null
    val rowModifier = if (onToggle != null) {
        modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = { onToggle() })
    } else {
        modifier
    }
    ListItem(
        headlineContent = { Text(headline, maxLines = maxHeadlineLines, overflow = TextOverflow.Ellipsis) },
        supportingContent = supporting?.let { { Text(it, modifier = supportingModifier) } },
        leadingContent = leading,
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = interactive && enabled,
                // A fixed "on" must still read as on: the default disabled track is almost the "off" grey.
                colors = SwitchDefaults.colors(
                    disabledCheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                    disabledCheckedThumbColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = rowModifier,
    )
}

/** A value that can be changed: [headline], the [value] below it, tapping opens an editor. */
@Composable
fun ValueRow(headline: String, value: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = { Text(value) },
        trailingContent = {
            Icon(Icons.Filled.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    )
}
