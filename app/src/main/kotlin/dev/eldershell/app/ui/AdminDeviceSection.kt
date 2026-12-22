package dev.eldershell.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.ceilMinutes
import dev.eldershell.app.admin.ownerConfirmed
import dev.eldershell.app.admin.policyRows
import dev.eldershell.app.admin.showsEscapeAutoEndNote
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.policy.EscapeAutoEndRecord
import dev.eldershell.app.policy.PolicyIds
import dev.eldershell.app.policy.PolicyResult
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.ui.theme.BadRed
import java.time.ZoneId

@Composable
internal fun DeviceSection(
    snap: AdminSnapshot,
    policyRows: List<Pair<PolicyResult, Indicator>>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    busy: Boolean,
    onEndEscape: () -> Unit,
    onToggleMaintenance: () -> Unit,
    onManagedChange: (key: String, managed: Boolean, confirmText: String) -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_device))
    if (snap.deviceOwnerUnknown) {
        // The rows below then read as failed: an owner check that fails is no "No Device Owner".
        StatusRow(
            headline = stringResource(R.string.admin_device_owner),
            indicator = Indicator.FAILED,
            detail = stringResource(R.string.admin_device_owner_unknown),
            modifier = Modifier.testTag("ownerUnknown"),
        )
    } else if (snap.deviceOwner) {
        StatusRow(
            stringResource(R.string.admin_device_owner),
            Indicator.OK,
            stringResource(R.string.admin_device_owner_yes),
        )
    } else {
        StatusRow(
            headline = stringResource(R.string.admin_device_owner),
            indicator = Indicator.NO_DEVICE_OWNER,
            detail = stringResource(R.string.admin_no_owner),
            modifier = Modifier.testTag("noOwner"),
        )
    }

    if (snap.deviceOwner && snap.escaped) {
        EscapeBanner(busy, onEndEscape)
    } else if (showsEscapeAutoEndNote(snap)) {
        // "The restrictions are on again" is true only as a confirmed Device Owner.
        snap.escapeAutoEnd?.let { EscapeAutoEndNote(it) }
    }

    if (snap.deviceOwner) {
        val maintenance = snap.maintenanceRemainingMillis > 0
        val remaining = snap.maintenanceRemainingMillis
        // During the escape the restrictions are off anyway; only "Turn restrictions back on" ends it.
        SwitchRow(
            headline = stringResource(R.string.admin_maintenance),
            checked = maintenance,
            supporting = if (snap.escaped) {
                stringResource(R.string.admin_maintenance_escaped)
            } else if (!ownerConfirmed(snap)) {
                // "The restrictions are lifted" would claim what nobody could check.
                stringResource(R.string.admin_owner_not_checked)
            } else if (maintenance) {
                stringResource(R.string.admin_maintenance_on, ceilMinutes(remaining).toInt())
            } else {
                pluralStringResource(
                    R.plurals.admin_maintenance_off,
                    Config.MAINTENANCE_MINUTES,
                    Config.MAINTENANCE_MINUTES,
                )
            },
            supportingModifier = Modifier.testTag("maintenanceState"),
            enabled = !busy && !snap.escaped,
            onToggle = onToggleMaintenance,
            modifier = Modifier.testTag("maintenanceSwitch"),
        )
    }
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
    PolicyGroupRow(
        active = policyRows.count { it.second == Indicator.OK },
        // Restrictions not managed here on purpose are not counted, also not one whose lift failed (a deviation of its
        // own): "8 of 8" stays the all-clear.
        total = policyRows.count { it.second != Indicator.NOT_MANAGED && (it.first.managed || !snap.deviceOwner) },
        expanded = expanded,
        onToggle = { onExpandedChange(!expanded) },
    )
    // Collapsed, the drifting rows stay: the list never hides what the status card reports.
    policyRows.filter { expanded || it.second == Indicator.DRIFT }.forEach { (item, indicator) ->
        PolicyRow(item, indicator, busy, onManagedChange)
    }
}

/** "Remove Device Owner", under a heading of its own at the end of the list. */
@Composable
internal fun ReleaseSection(busy: Boolean, onRelease: () -> Unit) {
    SectionHeader(stringResource(R.string.admin_section_release))
    OutlinedButton(
        onClick = onRelease,
        enabled = !busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = BadRed),
        border = BorderStroke(1.dp, if (busy) MaterialTheme.colorScheme.outlineVariant else BadRed),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.admin_release))
    }
}

/** Header of the policy list: "Restrictions", how many hold, and a chevron that expands or collapses the rows. */
@Composable
private fun PolicyGroupRow(active: Int, total: Int, expanded: Boolean, onToggle: () -> Unit) {
    val state = stringResource(if (expanded) R.string.admin_expanded else R.string.admin_collapsed)
    ListItem(
        headlineContent = { Text(stringResource(R.string.admin_policy_group)) },
        supportingContent = { Text(stringResource(R.string.admin_policy_group_count, active, total)) },
        leadingContent = {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        trailingContent = {
            Icon(
                imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
            )
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = state }
            .testTag("policyGroup"),
    )
}

/** The crash-loop escape ended by itself: when, and which versions. Shown until the next escape. */
@Composable
private fun EscapeAutoEndNote(record: EscapeAutoEndRecord) {
    val at = EventRing.formatWallLocalized(record.atMillis, ZoneId.systemDefault(), textLocale(), systemIs24Hour())
    Text(
        text = stringResource(R.string.admin_escape_auto_ended, at, record.fromVersion, record.toVersion),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("escape:autoEnded"),
    )
}

@Composable
private fun EscapeBanner(busy: Boolean, onEndEscape: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.admin_escape_banner),
                style = MaterialTheme.typography.bodyMedium,
                color = BadRed,
                fontWeight = FontWeight.Bold,
            )
            Button(
                onClick = onEndEscape,
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = BadRed),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.admin_escape_button))
            }
        }
    }
}

/** The row label. */
@Composable
internal fun policyLabel(item: PolicyResult): String =
    item.labelArg?.let { stringResource(item.labelRes, it) } ?: stringResource(item.labelRes)

/**
 * One policy item. A restriction has a "managed" switch at the end: off, the app lifts it on this phone and keeps it
 * lifted ([onManagedChange] with the confirmation text to show), on, it is enforced again.
 */
@Composable
private fun PolicyRow(
    item: PolicyResult,
    indicator: Indicator,
    busy: Boolean,
    onManagedChange: ((key: String, managed: Boolean, confirmText: String) -> Unit)? = null,
) {
    val on = R.string.admin_policy_on
    val off = R.string.admin_policy_off
    // Not managed: the app keeps it lifted, so "not active" is expected.
    val desired = if (item.managed) on else off
    val detail = when (indicator) {
        Indicator.OK, Indicator.DRIFT, Indicator.PAUSED_MAINTENANCE -> stringResource(
            R.string.admin_desired_actual,
            stringResource(desired),
            stringResource(
                when (item.state) {
                    PolicyResult.State.ACTIVE -> on
                    PolicyResult.State.FAILED -> R.string.admin_policy_unreadable
                    else -> off
                },
            ),
        )
        // Only a missing package makes a policy row not applicable.
        Indicator.NOT_APPLICABLE -> stringResource(R.string.admin_policy_app_missing)
        Indicator.NOT_MANAGED -> stringResource(R.string.admin_policy_not_managed)
        else -> null
    }
    val key = item.id.removePrefix(PolicyIds.restriction(""))
    if (onManagedChange == null || key == item.id) {
        StatusRow(policyLabel(item), indicator, detail, modifier = Modifier.testTag("policy:${item.id}"))
        return
    }
    val label = policyLabel(item)
    val confirmText = unmanageText(label, key)
    val switchLabel = stringResource(R.string.admin_policy_managed_switch, label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusRow(label, indicator, detail, modifier = Modifier.weight(1f).testTag("policy:${item.id}"))
        Switch(
            checked = item.managed,
            onCheckedChange = { onManagedChange(key, it, confirmText) },
            enabled = !busy,
            modifier = Modifier
                .padding(end = 16.dp)
                .semantics { contentDescription = switchLabel }
                .testTag("managed:${item.id}"),
        )
    }
}

/** What not managing [key] means, with an extra warning for the restrictions that guard calls and data. */
@Composable
private fun unmanageText(label: String, key: String): String {
    val base = stringResource(R.string.admin_unmanage_confirm, label)
    val extra = unmanageWarning(key)
    return if (extra == null) base else base + "\n\n" + stringResource(extra)
}

/** The extra warning for a restriction whose release is especially risky; shared with the import confirmation. */
internal fun unmanageWarning(key: String): Int? = when (key) {
    Restrictions.FACTORY_RESET -> R.string.admin_unmanage_factory_reset
    Restrictions.SAFE_BOOT -> R.string.admin_unmanage_safe_boot
    Restrictions.AIRPLANE_MODE, Restrictions.CONFIG_MOBILE_NETWORKS -> R.string.admin_unmanage_calls
    else -> null
}
