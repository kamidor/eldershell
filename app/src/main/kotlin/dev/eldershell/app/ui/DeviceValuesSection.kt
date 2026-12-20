package dev.eldershell.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.deviceValueIndicator
import dev.eldershell.app.admin.deviceValueOwnerNotChecked
import dev.eldershell.app.policy.DeviceValue
import dev.eldershell.app.policy.DeviceValueGrant
import dev.eldershell.app.policy.DeviceValueKeys
import dev.eldershell.app.policy.DeviceValueProblem
import dev.eldershell.app.policy.DeviceValueState
import dev.eldershell.app.policy.DeviceValueStatus
import dev.eldershell.app.policy.fontScalePercentOf
import dev.eldershell.app.settings.DeviceSettings

/** The adb command that gives the grant (`scripts/provision.sh` runs it); shown while it is missing. */
fun grantCommand(grant: DeviceValueGrant, packageName: String): String = when (grant) {
    DeviceValueGrant.WRITE_SECURE_SETTINGS ->
        "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
    DeviceValueGrant.WRITE_SETTINGS -> "adb shell appops set $packageName WRITE_SETTINGS allow"
}

/** Whether the setting keeps [value] (the font size: managed at any size). */
fun isKept(settings: DeviceSettings, value: DeviceValue): Boolean = when (value) {
    DeviceValue.EMERGENCY_GESTURE -> settings.keepEmergencyGestureOff
    DeviceValue.POWER_BUTTON_ENDS_CALL -> settings.keepPowerButtonEndsCall
    DeviceValue.AUTO_ROTATE -> settings.keepAutoRotateOff
    DeviceValue.FONT_SCALE -> settings.fontScalePercent != DeviceSettings.FONT_SCALE_NOT_MANAGED
}

/** The setting with [value] kept or left alone; not for the font size (see [FontScaleDialog]). */
fun withKept(settings: DeviceSettings, value: DeviceValue, keep: Boolean): DeviceSettings = when (value) {
    DeviceValue.EMERGENCY_GESTURE -> settings.copy(keepEmergencyGestureOff = keep)
    DeviceValue.POWER_BUTTON_ENDS_CALL -> settings.copy(keepPowerButtonEndsCall = keep)
    DeviceValue.AUTO_ROTATE -> settings.copy(keepAutoRotateOff = keep)
    DeviceValue.FONT_SCALE -> settings
}

fun deviceValueLabel(value: DeviceValue): Int = when (value) {
    DeviceValue.EMERGENCY_GESTURE -> R.string.admin_device_value_sos
    DeviceValue.POWER_BUTTON_ENDS_CALL -> R.string.admin_device_value_power
    DeviceValue.AUTO_ROTATE -> R.string.admin_device_value_rotate
    DeviceValue.FONT_SCALE -> R.string.admin_device_value_font
}

/**
 * The "Device values" section (docs/administration.md, "Device values"): per value its wanted and actual state and the
 * choice whether the app keeps it. [onKeep] gets the value and the new choice (the caller asks first where that lowers
 * protection); [onEditFontScale] opens the font size choice. Every row says honestly what the app knows: "set" for a
 * hidden key is only the stored value, never that the phone acts on it.
 */
@Composable
fun DeviceValuesSection(
    snap: AdminSnapshot,
    packageName: String,
    enabled: Boolean,
    onKeep: (DeviceValue, Boolean) -> Unit,
    onEditFontScale: () -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_device_values))
    Text(
        text = stringResource(R.string.admin_device_values_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
    )
    val settings = snap.settings
    for (status in snap.deviceValues) {
        val value = status.value
        val indicator = deviceValueIndicator(snap, status)
        StatusRow(
            headline = stringResource(deviceValueLabel(value)),
            indicator = indicator,
            detail = if (deviceValueOwnerNotChecked(snap, status)) {
                stringResource(R.string.admin_owner_not_checked)
            } else {
                deviceValueDetail(status, indicator, packageName, snap.escaped)
            },
            modifier = Modifier.testTag("deviceValue:${value.id}"),
        )
        if (value == DeviceValue.FONT_SCALE) {
            ValueRow(
                headline = stringResource(R.string.admin_device_value_font_choice),
                value = fontScaleWithDefault(settings.fontScalePercent),
                enabled = enabled,
                onClick = onEditFontScale,
                modifier = Modifier.testTag("setting:fontScale"),
            )
        } else {
            val kept = isKept(settings, value)
            SwitchRow(
                headline = stringResource(R.string.admin_device_value_keep),
                checked = kept,
                supporting = switchWithDefault(kept, isKept(DeviceSettings.DEFAULTS, value)),
                enabled = enabled,
                onToggle = { onKeep(value, !kept) },
                modifier = Modifier.testTag("setting:keep:${value.id}"),
            )
        }
    }
}

/** What the status row says after the indicator's word. */
@Composable
private fun deviceValueDetail(
    status: DeviceValueStatus,
    indicator: Indicator,
    packageName: String,
    escaped: Boolean,
): String? {
    val value = status.value
    return when (indicator) {
        Indicator.NOT_MANAGED -> stringResource(R.string.admin_device_value_not_managed)
        // Also for a key that cannot be read: without Device Owner nothing is written, so nothing is promised.
        Indicator.NO_DEVICE_OWNER -> stringResource(R.string.admin_device_value_no_owner)
        Indicator.NOT_APPLICABLE -> stringResource(
            R.string.admin_device_value_permission_missing,
            grantCommand(value.grant, packageName),
        )
        else -> if (status.state == DeviceValueState.UNREADABLE) {
            unreadableDetail(status, indicator, escaped)
        } else {
            val compared = stringResource(R.string.admin_desired_actual, wantedText(status), actualText(status))
            val note = when {
                indicator == Indicator.OK && !value.effectVisible ->
                    stringResource(R.string.admin_device_value_effect_unverified)
                indicator == Indicator.OK -> null
                else -> status.problem?.let { stringResource(problemText(it)) }
            }
            if (note == null) compared else "$compared · $note"
        }
    }
}

/**
 * A key this build cannot read: what the app did, never more. "Set" only after a write that went through; a failed
 * write says so; nothing is promised while maintenance mode or the escape holds writing back.
 */
@Composable
private fun unreadableDetail(status: DeviceValueStatus, indicator: Indicator, escaped: Boolean): String {
    val wanted = wantedText(status)
    val problem = status.problem
    return when {
        indicator == Indicator.PAUSED_MAINTENANCE -> stringResource(
            R.string.admin_device_value_unreadable_paused,
            wanted,
        )
        problem != null -> stringResource(
            R.string.admin_device_value_unreadable_failed,
            stringResource(problemText(problem)),
        )
        status.written -> stringResource(R.string.admin_device_value_unreadable_written, wanted)
        escaped -> stringResource(R.string.admin_device_value_unreadable_escaped)
        else -> stringResource(R.string.admin_device_value_unreadable, wanted)
    }
}

private fun problemText(problem: DeviceValueProblem) = when (problem) {
    DeviceValueProblem.WRITE_FAILED -> R.string.admin_device_value_write_failed
    DeviceValueProblem.NOT_KEPT -> R.string.admin_device_value_not_kept
    DeviceValueProblem.KEEPS_CHANGING -> R.string.admin_device_value_keeps_changing
}

@Composable
private fun wantedText(status: DeviceValueStatus): String {
    val wanted = status.wanted?.lastOrNull()?.value
    return when (status.value) {
        DeviceValue.EMERGENCY_GESTURE, DeviceValue.AUTO_ROTATE -> stringResource(R.string.admin_config_off)
        DeviceValue.POWER_BUTTON_ENDS_CALL -> stringResource(R.string.admin_device_value_power_hangup)
        DeviceValue.FONT_SCALE -> fontScalePercentOf(wanted)?.let { stringResource(R.string.admin_config_percent, it) }
            ?: "-"
    }
}

/** The stored value in words; a key that is not set is "not set" (the phone uses its own default then). */
@Composable
private fun actualText(status: DeviceValueStatus): String {
    val notSet = stringResource(R.string.admin_device_value_not_set)
    val on = stringResource(R.string.admin_config_on)
    val off = stringResource(R.string.admin_config_off)
    fun onOff(text: String?) = when (text?.trim()) {
        null -> notSet
        "0" -> off
        "1" -> on
        else -> text
    }
    val actual = status.actual
    return when (status.value) {
        DeviceValue.EMERGENCY_GESTURE -> onOff(actual.firstOrNull())
        DeviceValue.POWER_BUTTON_ENDS_CALL -> when (actual.firstOrNull()?.trim()) {
            null -> notSet
            DeviceValueKeys.INCALL_POWER_BUTTON_BEHAVIOR_HANGUP ->
                stringResource(R.string.admin_device_value_power_hangup)
            "1" -> stringResource(R.string.admin_device_value_power_screen_off)
            else -> actual.first().orEmpty()
        }
        // Targets: user_rotation, then accelerometer_rotation.
        DeviceValue.AUTO_ROTATE -> {
            val rotation = onOff(actual.getOrNull(1))
            val turned = actual.getOrNull(0)?.trim().let { it != null && it != "0" } // not set: 0
            if (turned) stringResource(R.string.admin_device_value_rotate_turned, rotation) else rotation
        }
        DeviceValue.FONT_SCALE -> actual.firstOrNull()?.let { text ->
            fontScalePercentOf(text)?.let { stringResource(R.string.admin_config_percent, it) } ?: text
        } ?: notSet
    }
}

/** The font size the app keeps, with "changed (default: not managed)" like the other settings. */
@Composable
private fun fontScaleWithDefault(percent: Int): String {
    val text = fontScaleChoiceText(percent)
    val default = DeviceSettings.DEFAULTS.fontScalePercent
    return if (percent == default) {
        text
    } else {
        text + " · " + stringResource(R.string.admin_setting_changed, fontScaleChoiceText(default))
    }
}

/** "Not managed" or "115 %". */
@Composable
fun fontScaleChoiceText(percent: Int): String = if (percent == DeviceSettings.FONT_SCALE_NOT_MANAGED) {
    stringResource(R.string.status_not_managed)
} else {
    stringResource(R.string.admin_config_percent, percent)
}

/** Picks the font size the app keeps, or "not managed". Changing the font size changes every screen's look. */
@Composable
fun FontScaleDialog(current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_device_value_font)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.admin_device_value_font_hint), style = MaterialTheme.typography.bodyMedium)
                for (percent in listOf(DeviceSettings.FONT_SCALE_NOT_MANAGED) + DeviceSettings.FONT_SCALE_CHOICES) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = percent == current, role = Role.RadioButton, onClick = {
                                onPick(percent)
                            })
                            .padding(vertical = 4.dp)
                            .testTag("fontScale:$percent"),
                    ) {
                        RadioButton(selected = percent == current, onClick = null)
                        Text(fontScaleChoiceText(percent), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        modifier = Modifier.testTag("fontScaleDialog"),
    )
}
