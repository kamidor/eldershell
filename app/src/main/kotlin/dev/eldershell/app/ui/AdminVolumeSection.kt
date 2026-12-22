package dev.eldershell.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.CallVolumeStatus
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.agoMinutes
import dev.eldershell.app.admin.callVolumeIndicator
import dev.eldershell.app.admin.guardIndicator
import dev.eldershell.app.admin.volumeIndicator
import dev.eldershell.app.guard.GuardAction
import dev.eldershell.app.guard.GuardStatus
import dev.eldershell.app.guard.GuardStream
import dev.eldershell.app.settings.DeviceSettings

@Composable
internal fun VolumeSection(
    snap: AdminSnapshot,
    busy: Boolean,
    onEditFloor: (FloorEdit) -> Unit,
    onProtectCallVolume: (Boolean) -> Unit,
    onRestart: () -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_volume))
    val guard = snap.guard
    if (guard == null) {
        StatusRow(
            stringResource(R.string.admin_guard),
            Indicator.UNKNOWN,
            stringResource(R.string.admin_guard_unavailable),
        )
    } else {
        GuardRows(guard)
    }
    snap.volumes?.let { v ->
        val pausedForCall = guard?.deferredForCall == true
        StatusRow(
            headline = stringResource(R.string.admin_volume_ring),
            indicator = volumeIndicator(v.ring, v.ringMinimum, pausedForCall),
            detail = stringResource(R.string.admin_volume_value, v.ringMinimum, v.ringMax, v.ring, v.ringMax),
        )
        StatusRow(
            headline = stringResource(R.string.admin_volume_notification),
            indicator = volumeIndicator(v.notification, v.notificationMinimum, pausedForCall),
            detail = stringResource(
                R.string.admin_volume_value,
                v.notificationMinimum,
                v.notificationMax,
                v.notification,
                v.notificationMax,
            ),
        )
    }
    // The minimums themselves, editable; the rows above compare them with the actual volume.
    val d = DeviceSettings.DEFAULTS
    ValueRow(
        headline = stringResource(R.string.admin_config_min_ring),
        value = percentWithDefault(snap.settings.minRingPercent, d.minRingPercent),
        enabled = !busy,
        onClick = { onEditFloor(FloorEdit.RING) },
        modifier = Modifier.testTag("setting:minRing"),
    )
    ValueRow(
        headline = stringResource(R.string.admin_config_min_notification),
        value = percentWithDefault(snap.settings.minNotificationPercent, d.minNotificationPercent),
        enabled = !busy,
        onClick = { onEditFloor(FloorEdit.NOTIFICATION) },
        modifier = Modifier.testTag("setting:minNotification"),
    )
    snap.callVolume?.let { CallVolumeRows(it) }
    val s = snap.settings
    SwitchRow(
        headline = stringResource(R.string.admin_config_call_volume),
        checked = s.protectCallVolume,
        supporting = switchWithDefault(s.protectCallVolume, d.protectCallVolume),
        enabled = !busy,
        onToggle = { onProtectCallVolume(!s.protectCallVolume) },
        modifier = Modifier.testTag("setting:protectCallVolume"),
    )
    if (s.protectCallVolume) {
        ValueRow(
            headline = stringResource(R.string.admin_config_call_volume_target),
            value = percentWithDefault(s.callVolumeTargetPercent, d.callVolumeTargetPercent),
            enabled = !busy,
            onClick = { onEditFloor(FloorEdit.CALL_TARGET) },
            modifier = Modifier.testTag("setting:callTarget"),
        )
        ValueRow(
            headline = stringResource(R.string.admin_config_call_volume_floor),
            value = percentWithDefault(s.callVolumeFloorPercent, d.callVolumeFloorPercent),
            enabled = !busy,
            onClick = { onEditFloor(FloorEdit.CALL_FLOOR) },
            modifier = Modifier.testTag("setting:callFloor"),
        )
    }
    ListItem(
        headlineContent = { Text(stringResource(R.string.admin_guard_restart)) },
        leadingContent = {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier.clickable(enabled = !busy, role = Role.Button, onClick = onRestart),
    )
}

@Composable
private fun GuardRows(guard: GuardStatus) {
    val indicator = guardIndicator(guard.running, guard.deferredForCall)
    StatusRow(
        headline = stringResource(R.string.admin_guard),
        indicator = indicator,
        detail = when (indicator) {
            Indicator.PAUSED_CALL -> stringResource(R.string.admin_guard_paused)
            else -> stringResource(
                R.string.admin_desired_actual,
                stringResource(R.string.admin_guard_running),
                stringResource(if (guard.running) R.string.admin_guard_running else R.string.admin_guard_stopped),
            )
        },
        modifier = Modifier.testTag("guardState"),
    )
    val rec = guard.record
    InfoRow(
        headline = stringResource(R.string.admin_guard_last),
        value = rec.lastCorrection?.let { guardCorrectionNames(it) }?.let { c ->
            rec.lastCorrectionAgoMillis?.let {
                stringResource(R.string.admin_guard_last_ago, c, agoMinutes(it).toInt())
            }
                ?: c
        } ?: stringResource(R.string.admin_guard_last_none),
    )
    val failed = rec.failedCorrection
    StatusRow(
        headline = stringResource(R.string.admin_guard_failed),
        indicator = if (failed == null) Indicator.OK else Indicator.FAILED,
        detail = failed?.let { guardCorrectionNames(it) }?.let { c ->
            rec.failedCorrectionAgoMillis?.let {
                stringResource(
                    R.string.admin_guard_last_ago,
                    c,
                    agoMinutes(it).toInt(),
                )
            }
                ?: c
        } ?: stringResource(R.string.admin_guard_failed_none),
    )
    rec.setupFailure?.let { StatusRow(stringResource(R.string.admin_guard_setup), Indicator.FAILED, it) }
}

/**
 * Comma-separated guard action ids (`ring`, `notification`, `ringer`, `dnd`, each with `:<exception class>` if it
 * threw) in words; the exception class stays as it is, an unknown id too.
 */
@Composable
private fun guardCorrectionNames(ids: String): String = ids.split(',').filter { it.isNotBlank() }.map { id ->
    val kind = id.substringBefore(':')
    val res = when (kind) {
        GuardStream.RING.id -> R.string.admin_volume_ring
        GuardStream.NOTIFICATION.id -> R.string.admin_volume_notification
        GuardAction.RingerNormal.id -> R.string.admin_guard_action_ringer
        GuardAction.LiftDnd.id -> R.string.admin_guard_action_dnd
        else -> null
    }
    val name = res?.let { stringResource(it) } ?: kind
    if (':' in id) "$name (${id.substringAfter(':')})" else name
}.joinToString(", ")

@Composable
private fun CallVolumeRows(c: CallVolumeStatus) {
    val indicator = callVolumeIndicator(c)
    StatusRow(
        headline = stringResource(R.string.admin_volume_call),
        indicator = indicator,
        detail = when {
            !c.enabled -> stringResource(R.string.admin_volume_call_off)
            c.gaveUp -> stringResource(R.string.admin_volume_call_gave_up, c.volume, c.max)
            else -> stringResource(R.string.admin_volume_call_value, c.target, c.floor, c.max, c.volume)
        },
        modifier = Modifier.testTag("callVolume"),
    )
    if (!c.enabled) return
    val rec = c.record
    InfoRow(
        headline = stringResource(R.string.admin_volume_call_last),
        value = rec.lastCorrection?.let { id ->
            val name = callCorrectionName(id)
            rec.lastCorrectionAgoMillis?.let {
                stringResource(
                    R.string.admin_guard_last_ago,
                    name,
                    agoMinutes(it).toInt(),
                )
            }
                ?: name
        } ?: stringResource(R.string.admin_guard_last_none),
    )
    rec.failedCorrection?.let { failed ->
        val name = callCorrectionName(failed)
        StatusRow(
            headline = stringResource(R.string.admin_volume_call_failed),
            indicator = Indicator.FAILED,
            detail =
            rec.failedCorrectionAgoMillis?.let {
                stringResource(
                    R.string.admin_guard_last_ago,
                    name,
                    agoMinutes(it).toInt(),
                )
            }
                ?: name,
        )
    }
}

/** `call_start`, `call_floor[:Exception]`, `call:unstable` in words; the exception class stays as it is. */
@Composable
private fun callCorrectionName(id: String): String {
    val kind = id.substringBefore(':')
    val res = when {
        id == "call:unstable" -> R.string.admin_volume_call_unstable
        kind == "call_start" -> R.string.admin_volume_call_start
        kind == "call_floor" -> R.string.admin_volume_call_floor
        else -> null
    }
    val name = res?.let { stringResource(it) } ?: kind
    val error = if (id != "call:unstable" && ':' in id) id.substringAfter(':') else null
    return error?.let { "$name ($it)" } ?: name
}
