package dev.eldershell.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.DND_ACCESS
import dev.eldershell.app.admin.GUARD_CORRECTION
import dev.eldershell.app.admin.GUARD_SETUP
import dev.eldershell.app.admin.NOTIFICATION_LISTENER_ACCESS
import dev.eldershell.app.admin.SETTINGS_PROBLEMS
import dev.eldershell.app.admin.StatusArea
import dev.eldershell.app.admin.StatusEntry
import dev.eldershell.app.admin.StatusSummary
import dev.eldershell.app.admin.VOLUME_CALL
import dev.eldershell.app.admin.VOLUME_RING
import dev.eldershell.app.admin.ceilMinutes
import dev.eldershell.app.admin.showsMaintenanceNote
import dev.eldershell.app.admin.statusSummary
import dev.eldershell.app.policy.DeviceValue
import dev.eldershell.app.ui.theme.BadRed
import dev.eldershell.app.ui.theme.GoodGreen
import dev.eldershell.app.ui.theme.SubtleBorder
import dev.eldershell.app.ui.theme.SurfaceWhite
import dev.eldershell.app.ui.theme.WarnFill

/**
 * Drift over all areas at the very top. Maintenance and a missing Device Owner are information, not drift: they get
 * a neutral second line.
 */
@Composable
internal fun StatusCard(snap: AdminSnapshot, summary: StatusSummary) {
    val drift = summary.driftCount
    Card(
        colors = CardDefaults.cardColors(containerColor = if (drift > 0) WarnFill else SurfaceWhite),
        border = BorderStroke(1.dp, if (drift > 0) BadRed else SubtleBorder),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).testTag("statusCard"),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.admin_status_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = if (drift > 0) Icons.Filled.Warning else Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = if (drift > 0) BadRed else GoodGreen,
                )
                Text(
                    text = if (drift > 0) {
                        pluralStringResource(R.plurals.admin_drift_count, drift, drift)
                    } else {
                        stringResource(R.string.admin_drift_none)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (drift > 0) BadRed else GoodGreen,
                    modifier = Modifier.testTag("statusSummary"),
                )
            }
            summary.drifting.forEach { entry ->
                Text(
                    text =
                    "• " +
                        stringResource(
                            R.string.admin_status_item,
                            entryName(snap, entry),
                            stringResource(areaLabel(entry.area)),
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = BadRed,
                    modifier = Modifier.testTag("statusItem:${entry.area.name}:${entry.key}"),
                )
            }
            val notes = buildList {
                if (!snap.deviceOwner) add(stringResource(R.string.admin_status_no_owner))
                // Without a confirmed Device Owner or during a crash escape nothing is paused: the note would mislead.
                if (showsMaintenanceNote(snap)) {
                    add(
                        stringResource(
                            R.string.admin_status_maintenance,
                            ceilMinutes(snap.maintenanceRemainingMillis).toInt(),
                        ),
                    )
                }
            }
            notes.forEach {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("statusNote"),
                )
            }
        }
    }
}

private fun areaLabel(area: StatusArea) = when (area) {
    StatusArea.POLICY -> R.string.admin_area_policy
    StatusArea.PERMISSION -> R.string.admin_area_permission
    // The section the row stands in; "volume guard (volume guard)" would say nothing.
    StatusArea.GUARD -> R.string.admin_area_volume
    StatusArea.VOLUME -> R.string.admin_area_volume
    StatusArea.SETTINGS -> R.string.admin_area_settings
    StatusArea.DEVICE_VALUE -> R.string.admin_section_device_values
    StatusArea.UPDATE -> R.string.admin_section_updates
    StatusArea.REPORT -> R.string.admin_section_reports
}

/** The same name the entry's row shows further down. */
@Composable
private fun entryName(snap: AdminSnapshot, entry: StatusEntry): String = when (entry.area) {
    StatusArea.POLICY -> snap.policy.firstOrNull { it.id == entry.key }?.let { policyLabel(it) } ?: entry.key
    StatusArea.PERMISSION -> when (entry.key) {
        DND_ACCESS -> stringResource(R.string.admin_perm_dnd)
        NOTIFICATION_LISTENER_ACCESS -> stringResource(R.string.admin_perm_listener)
        else -> permissionLabel(entry.key)
    }
    StatusArea.GUARD -> stringResource(
        when (entry.key) {
            GUARD_SETUP -> R.string.admin_guard_setup
            GUARD_CORRECTION -> R.string.admin_guard_failed
            else -> R.string.admin_guard
        },
    )
    StatusArea.VOLUME -> stringResource(
        when (entry.key) {
            VOLUME_RING -> R.string.admin_volume_ring
            VOLUME_CALL -> R.string.admin_volume_call
            else -> R.string.admin_volume_notification
        },
    )
    StatusArea.SETTINGS -> stringResource(
        if (entry.key == SETTINGS_PROBLEMS) R.string.admin_diag_settings else R.string.admin_settings_unreadable,
    )
    StatusArea.DEVICE_VALUE -> DeviceValue.entries.firstOrNull { it.id == entry.key }
        ?.let { stringResource(deviceValueLabel(it)) } ?: entry.key
    StatusArea.UPDATE -> stringResource(R.string.admin_update_bad)
    StatusArea.REPORT -> stringResource(R.string.admin_telegram_status)
}

/** The sections of the admin page that the jump links lead to, in page order. */
internal enum class AdminSection(val label: Int, val tag: String) {
    DEVICE(R.string.admin_section_device, "device"),
    APPS(R.string.admin_section_apps, "apps"),
    VOLUME(R.string.admin_section_volume, "volume"),
    CONFIG(R.string.admin_section_config, "config"),
    DEVICE_VALUES(R.string.admin_section_device_values, "deviceValues"),
    UPDATES(R.string.admin_section_updates, "updates"),
    REPORTS(R.string.admin_section_reports, "reports"),
    DIAGNOSTICS(R.string.admin_section_diagnostics, "diagnostics"),
    RELEASE(R.string.admin_section_release, "release"),
}

/** An empty marker that records where its section starts in the scrolled column (for [JumpLinks]). */
@Composable
internal fun SectionAnchor(section: AdminSection, tops: MutableMap<AdminSection, Int>) {
    Spacer(
        Modifier
            .onGloballyPositioned { tops[section] = it.positionInParent().y.toInt() }
            .testTag("section:${section.tag}"),
    )
}

/** A compact, wrapping row of links under the status card that scroll to the sections below. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JumpLinks(deviceOwner: Boolean, onJump: (AdminSection) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        Text(
            text = stringResource(R.string.admin_jump_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (section in AdminSection.entries) {
                if (section == AdminSection.RELEASE && !deviceOwner) continue
                val label = stringResource(section.label)
                AssistChip(
                    onClick = { onJump(section) },
                    label = { Text(label) },
                    // The words are the section headings below: only a description is exposed, so that a search
                    // for a heading by its text finds the heading alone.
                    modifier = Modifier
                        .testTag("jump:${section.tag}")
                        .clearAndSetSemantics {
                            contentDescription = label
                            role = Role.Button
                            onClick { onJump(section); true }
                        },
                )
            }
        }
    }
}
