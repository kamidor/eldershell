package dev.eldershell.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.apps.AppButton
import dev.eldershell.app.apps.AppTarget
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.SettingsCodec

/** The percentage setting being edited. */
internal enum class FloorEdit { RING, NOTIFICATION, CALL_TARGET, CALL_FLOOR, LOW_BATTERY }

internal fun lowFloorText(context: android.content.Context, percent: Int, call: Boolean = false): String =
    context.getString(
        if (call) R.string.admin_setting_low_call_volume_confirm else R.string.admin_setting_low_volume_confirm,
        context.getString(R.string.admin_config_percent, DeviceSettings.VOLUME_FLOOR_CONFIRM_BELOW_PERCENT),
        context.getString(R.string.admin_config_percent, percent),
    )

internal fun percentOf(s: DeviceSettings, edit: FloorEdit): Int = when (edit) {
    FloorEdit.RING -> s.minRingPercent
    FloorEdit.NOTIFICATION -> s.minNotificationPercent
    FloorEdit.CALL_TARGET -> s.callVolumeTargetPercent
    FloorEdit.CALL_FLOOR -> s.callVolumeFloorPercent
    FloorEdit.LOW_BATTERY -> s.lowBatteryPercent
}

/** A minimum call volume above the target raises the target with it (see `SettingsCodec.sanitize`). */
internal fun withPercent(s: DeviceSettings, edit: FloorEdit, percent: Int): DeviceSettings = when (edit) {
    FloorEdit.RING -> s.copy(minRingPercent = percent)
    FloorEdit.NOTIFICATION -> s.copy(minNotificationPercent = percent)
    FloorEdit.CALL_TARGET -> s.copy(callVolumeTargetPercent = percent)
    FloorEdit.CALL_FLOOR -> s.copy(callVolumeFloorPercent = percent)
    FloorEdit.LOW_BATTERY -> s.copy(lowBatteryPercent = percent)
}

@Composable
internal fun FloorDialog(
    floor: FloorEdit,
    settings: DeviceSettings,
    onSave: (Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (title, hint) = when (floor) {
        FloorEdit.RING -> R.string.admin_config_min_ring to R.string.admin_setting_floor_hint
        FloorEdit.NOTIFICATION -> R.string.admin_config_min_notification to R.string.admin_setting_floor_hint
        FloorEdit.CALL_TARGET -> R.string.admin_config_call_volume_target to R.string.admin_setting_call_target_hint
        FloorEdit.CALL_FLOOR -> R.string.admin_config_call_volume_floor to R.string.admin_setting_call_floor_hint
        FloorEdit.LOW_BATTERY -> R.string.admin_config_low_battery to R.string.admin_setting_low_battery_hint
    }
    // The target cannot go below the minimum call volume; the charge hint has a range of its own.
    val (lowest, highest, step) = when (floor) {
        FloorEdit.CALL_TARGET -> Triple(settings.callVolumeFloorPercent, 100, 10)
        FloorEdit.LOW_BATTERY -> Triple(
            DeviceSettings.LOW_BATTERY_LOWEST_PERCENT,
            DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT,
            5,
        )
        else -> Triple(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, 100, 10)
    }
    PercentDialog(
        title = stringResource(title),
        hint = stringResource(hint),
        value = percentOf(settings, floor),
        default = percentOf(DeviceSettings.DEFAULTS, floor),
        lowest = lowest,
        highest = highest,
        step = step,
        onSave = onSave,
        onReset = onReset,
        onDismiss = onDismiss,
    )
}

/** "70 %", or "50 % · changed (default 70 %)" when the value differs from its default. */
@Composable
internal fun percentWithDefault(value: Int, default: Int): String {
    val text = stringResource(R.string.admin_config_percent, value)
    return if (value == default) {
        text
    } else {
        text + " · " +
            stringResource(R.string.admin_setting_changed, stringResource(R.string.admin_config_percent, default))
    }
}

/** "on" / "off", plus "changed (default on)" when the value differs from its default. */
@Composable
internal fun switchWithDefault(value: Boolean, default: Boolean): String {
    fun word(v: Boolean) = if (v) R.string.admin_config_on else R.string.admin_config_off
    val text = stringResource(word(value))
    return if (value == default) {
        text
    } else {
        text + " · " + stringResource(R.string.admin_setting_changed, stringResource(word(default)))
    }
}

@Composable
internal fun ConfigSection(
    settings: DeviceSettings,
    enabled: Boolean,
    onChangePin: () -> Unit,
    pinAsked: Boolean,
    onPinAsked: (Boolean) -> Unit,
    onConfirmCall: (Boolean) -> Unit,
    onMissedCalls: (Boolean) -> Unit,
    onSignalMarker: (Boolean) -> Unit,
    onEditHomeApp: () -> Unit,
    onContactPhotos: (Boolean) -> Unit,
    onHideSim: (Boolean) -> Unit,
    onReturnHome: (Boolean) -> Unit,
    onEditLowBattery: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_config))
    // Without the prompt a changed PIN would not be asked; it can be changed again once the prompt is on.
    NavigationRow(
        headline = stringResource(R.string.admin_pin_change),
        icon = Icons.Filled.Lock,
        enabled = enabled && pinAsked,
        onClick = onChangePin,
        supporting = stringResource(R.string.admin_pin_change_hint),
        modifier = Modifier.testTag("changePin"),
    )
    // Not part of the exported settings: the PIN and its prompt belong to this phone.
    SwitchRow(
        headline = stringResource(R.string.admin_pin_prompt),
        checked = pinAsked,
        supporting = stringResource(if (pinAsked) R.string.admin_pin_prompt_on else R.string.admin_pin_prompt_off),
        enabled = enabled,
        onToggle = { onPinAsked(!pinAsked) },
        modifier = Modifier.testTag("setting:askPin"),
    )
    // Settings of this phone: they stay when the app is updated (and when Device Owner is removed).
    val d = DeviceSettings.DEFAULTS
    SwitchRow(
        headline = stringResource(R.string.admin_config_confirm_call),
        checked = settings.confirmBeforeCall,
        supporting = switchWithDefault(settings.confirmBeforeCall, d.confirmBeforeCall),
        enabled = enabled,
        onToggle = { onConfirmCall(!settings.confirmBeforeCall) },
        modifier = Modifier.testTag("setting:confirmCall"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_missed_calls),
        checked = settings.showMissedCalls,
        supporting = switchWithDefault(settings.showMissedCalls, d.showMissedCalls),
        enabled = enabled,
        onToggle = { onMissedCalls(!settings.showMissedCalls) },
        modifier = Modifier.testTag("setting:missedCalls"),
    )
    ValueRow(
        headline = stringResource(R.string.admin_home_app),
        value = homeAppText(settings),
        enabled = enabled,
        onClick = onEditHomeApp,
        modifier = Modifier.testTag("setting:homeApp"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_signal_marker),
        checked = settings.showSignalMarker,
        supporting = switchWithDefault(settings.showSignalMarker, d.showSignalMarker),
        enabled = enabled,
        onToggle = { onSignalMarker(!settings.showSignalMarker) },
        modifier = Modifier.testTag("setting:signalMarker"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_contact_photos),
        checked = settings.showContactPhotos,
        supporting = switchWithDefault(settings.showContactPhotos, d.showContactPhotos),
        enabled = enabled,
        onToggle = { onContactPhotos(!settings.showContactPhotos) },
        modifier = Modifier.testTag("setting:contactPhotos"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_hide_sim),
        checked = settings.hideSimContacts,
        supporting = switchWithDefault(settings.hideSimContacts, d.hideSimContacts),
        enabled = enabled,
        onToggle = { onHideSim(!settings.hideSimContacts) },
        modifier = Modifier.testTag("setting:hideSim"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_return_home),
        checked = settings.returnHomeAfterCall,
        supporting = switchWithDefault(settings.returnHomeAfterCall, d.returnHomeAfterCall),
        enabled = enabled,
        onToggle = { onReturnHome(!settings.returnHomeAfterCall) },
        modifier = Modifier.testTag("setting:returnHome"),
    )
    ValueRow(
        headline = stringResource(R.string.admin_config_low_battery),
        value = percentWithDefault(settings.lowBatteryPercent, d.lowBatteryPercent),
        enabled = enabled,
        onClick = onEditLowBattery,
        modifier = Modifier.testTag("setting:lowBattery"),
    )
    NavigationRow(
        headline = stringResource(R.string.admin_export_settings),
        icon = Icons.Filled.Share,
        enabled = enabled,
        onClick = onExport,
        supporting = stringResource(R.string.admin_export_settings_hint),
        modifier = Modifier.testTag("exportSettings"),
    )
    NavigationRow(
        headline = stringResource(R.string.admin_import_settings),
        icon = Icons.Filled.Create,
        enabled = enabled,
        onClick = onImport,
        supporting = stringResource(R.string.admin_import_settings_hint),
        modifier = Modifier.testTag("importSettings"),
    )
    // The PIN and the switches above can be changed here; everything below is fixed in the build. A divider and a
    // heading of their own make clear that the hint belongs to the values below.
    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    Text(
        text = stringResource(R.string.admin_config_fixed_title),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp).semantics { heading() },
    )
    Text(
        text = stringResource(R.string.admin_config_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
    )
    InfoRow(
        stringResource(R.string.admin_config_maintenance),
        pluralStringResource(R.plurals.admin_config_minutes, Config.MAINTENANCE_MINUTES, Config.MAINTENANCE_MINUTES),
    )
    InfoRow(
        stringResource(R.string.admin_config_uninstall_blocked),
        settings.uninstallBlocked().joinToString(", ").ifEmpty { stringResource(R.string.admin_config_none) },
    )
    InfoRow(
        stringResource(R.string.admin_config_missed_call_hours),
        pluralStringResource(
            R.plurals.admin_config_hours,
            Config.MISSED_CALL_MARKER_HOURS,
            Config.MISSED_CALL_MARKER_HOURS,
        ),
    )
    InfoRow(
        stringResource(R.string.admin_config_app_buttons),
        Config.APP_BUTTONS
            .map { describe(it) }
            .joinToString("\n")
            .ifEmpty { stringResource(R.string.admin_config_none) },
    )
}

@Composable
internal fun describe(button: AppButton): String {
    val target = when (val t = button.target) {
        is AppTarget.Package -> t.name
        is AppTarget.Action -> listOfNotNull(t.action, t.category).joinToString(" + ")
    }
    return stringResource(button.labelRes) + " (" + target + ")"
}
