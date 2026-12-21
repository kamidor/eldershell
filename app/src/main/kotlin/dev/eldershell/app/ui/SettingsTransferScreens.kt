package dev.eldershell.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.SettingsCodec
import dev.eldershell.app.settings.SettingsTransfer
import dev.eldershell.app.ui.theme.BadRed
import dev.eldershell.app.ui.theme.GoodGreen
import dev.eldershell.app.update.UpdateChannel

/**
 * Where an export or import through the system file picker stands. Starting the picker closes the admin area; the
 * picked document waits as [Pending] and is opened (written or read) only after the PIN was entered again, or with
 * the PIN prompt off (see `AppRoot`). In memory only; leaving the PIN or the admin area, or the app, drops it.
 */
sealed interface SettingsTransferState {
    /** The picker returned a document; nothing is opened before the PIN. [request] tells two picks apart. */
    data class Pending(val export: Boolean, val request: Long) : SettingsTransferState

    /** After the PIN: the document is being written or read. The admin area is inert meanwhile. */
    data object Working : SettingsTransferState

    /** [partial]: the stored file also holds settings of a newer app version, which are not in the export. */
    data class Exported(val ok: Boolean, val partial: Boolean = false) : SettingsTransferState

    /** Not exported: the settings of this phone cannot be read, and an export of the defaults would mislead. */
    data object ExportUnreadable : SettingsTransferState

    data object ImportUnreadable : SettingsTransferState

    data class ImportRefused(val refused: SettingsTransfer.Parsed.Refused) : SettingsTransferState

    /** Parsed and waiting for the confirmation; nothing is changed before it. */
    data class ImportReady(val parsed: SettingsTransfer.Parsed.Ok) : SettingsTransferState
}

/** The outcome line of a transfer for the message area; null for the states that are no message. */
@Composable
fun transferMessage(state: SettingsTransferState): Pair<String, Boolean>? = when (state) {
    is SettingsTransferState.Exported -> when {
        !state.ok -> stringResource(R.string.admin_export_failed) to false
        state.partial -> stringResource(R.string.admin_export_partial) to false
        else -> stringResource(R.string.admin_export_done) to true
    }
    SettingsTransferState.ExportUnreadable -> stringResource(R.string.admin_export_unreadable) to false
    SettingsTransferState.ImportUnreadable -> stringResource(R.string.admin_import_unreadable) to false
    is SettingsTransferState.ImportRefused -> refusalText(state.refused) to false
    is SettingsTransferState.Pending, SettingsTransferState.Working, is SettingsTransferState.ImportReady -> null
}

@Composable
private fun refusalText(refused: SettingsTransfer.Parsed.Refused): String {
    val detail = refused.detail.orEmpty()
    return when (refused.reason) {
        SettingsTransfer.Refusal.TOO_LARGE -> stringResource(R.string.admin_import_refused_too_large)
        SettingsTransfer.Refusal.NOT_TEXT -> stringResource(R.string.admin_import_refused_not_text)
        SettingsTransfer.Refusal.NOT_SETTINGS -> stringResource(R.string.admin_import_refused_not_settings)
        SettingsTransfer.Refusal.MALFORMED_LINE -> stringResource(R.string.admin_import_refused_malformed, detail)
        SettingsTransfer.Refusal.DUPLICATE_KEY -> stringResource(R.string.admin_import_refused_duplicate, detail)
        SettingsTransfer.Refusal.NO_VERSION -> stringResource(R.string.admin_import_refused_no_version)
        SettingsTransfer.Refusal.NEWER_SCHEMA ->
            stringResource(R.string.admin_import_refused_newer, detail, SettingsCodec.SCHEMA_VERSION.toInt())
    }
}

/** The name of a setting as its row in the admin area calls it. */
@Composable
fun settingLabel(key: String): String = when {
    key.startsWith(SettingsCodec.MANAGED_PREFIX) ->
        stringResource(PolicyApplier.restrictionLabel(key.removePrefix(SettingsCodec.MANAGED_PREFIX)))
    else -> when (key) {
        SettingsCodec.KEY_MIN_RING -> stringResource(R.string.admin_config_min_ring)
        SettingsCodec.KEY_MIN_NOTIFICATION -> stringResource(R.string.admin_config_min_notification)
        SettingsCodec.KEY_CONFIRM_CALL -> stringResource(R.string.admin_config_confirm_call)
        SettingsCodec.KEY_MISSED_CALLS -> stringResource(R.string.admin_config_missed_calls)
        SettingsCodec.KEY_SIGNAL_MARKER -> stringResource(R.string.admin_config_signal_marker)
        SettingsCodec.KEY_UNINSTALL_ADD -> stringResource(R.string.admin_import_uninstall_add)
        SettingsCodec.KEY_UNINSTALL_REMOVE -> stringResource(R.string.admin_import_uninstall_remove)
        SettingsCodec.KEY_PROTECT_CALL_VOLUME -> stringResource(R.string.admin_config_call_volume)
        SettingsCodec.KEY_CALL_TARGET -> stringResource(R.string.admin_config_call_volume_target)
        SettingsCodec.KEY_CALL_FLOOR -> stringResource(R.string.admin_config_call_volume_floor)
        SettingsCodec.KEY_LOW_BATTERY -> stringResource(R.string.admin_config_low_battery)
        SettingsCodec.KEY_CONTACT_PHOTOS -> stringResource(R.string.admin_config_contact_photos)
        SettingsCodec.KEY_HIDE_SIM -> stringResource(R.string.admin_config_hide_sim)
        SettingsCodec.KEY_RETURN_HOME -> stringResource(R.string.admin_config_return_home)
        SettingsCodec.KEY_UPDATE_CHANNEL -> stringResource(R.string.admin_update_channel)
        SettingsCodec.KEY_UPDATE_DELAY -> stringResource(R.string.admin_update_delay)
        SettingsCodec.KEY_UPDATE_WINDOW_START ->
            stringResource(R.string.admin_update_window) + ", " + stringResource(R.string.admin_update_window_start)
        SettingsCodec.KEY_UPDATE_WINDOW_END ->
            stringResource(R.string.admin_update_window) + ", " + stringResource(R.string.admin_update_window_end)
        SettingsCodec.KEY_ONLY_UNMETERED -> stringResource(R.string.admin_update_only_wifi)
        SettingsCodec.KEY_KEEP_SOS_OFF -> stringResource(R.string.admin_device_value_sos)
        SettingsCodec.KEY_KEEP_POWER_ENDS_CALL -> stringResource(R.string.admin_device_value_power)
        SettingsCodec.KEY_KEEP_ROTATE_OFF -> stringResource(R.string.admin_device_value_rotate)
        SettingsCodec.KEY_FONT_SCALE -> stringResource(R.string.admin_device_value_font)
        SettingsCodec.KEY_TELEGRAM_REPORTS -> stringResource(R.string.admin_config_telegram_reports)
        SettingsCodec.KEY_HOME_APP_PACKAGE -> stringResource(R.string.admin_home_app)
        SettingsCodec.KEY_HOME_APP_NAME -> stringResource(R.string.admin_home_app_name)
        else -> key
    }
}

/** A value in the text form of [SettingsCodec.allValues] in words: on/off, managed/not managed, 70 %, packages. */
@Composable
fun settingValue(key: String, value: String): String = when {
    key.startsWith(SettingsCodec.MANAGED_PREFIX) -> when (value) {
        "true" -> stringResource(R.string.admin_import_managed)
        "false" -> stringResource(R.string.status_not_managed)
        else -> value
    }
    key == SettingsCodec.KEY_UPDATE_CHANNEL -> UpdateChannel.of(value)?.let { stringResource(channelLabel(it)) }
        ?: value
    key == SettingsCodec.KEY_UPDATE_DELAY ->
        value.toIntOrNull()?.let { pluralStringResource(R.plurals.admin_update_days, it, it) } ?: value
    key == SettingsCodec.KEY_UPDATE_WINDOW_START || key == SettingsCodec.KEY_UPDATE_WINDOW_END ->
        value.toIntOrNull()?.let { hourText(it) } ?: value
    key == SettingsCodec.KEY_FONT_SCALE -> value.toIntOrNull()?.let { fontScaleChoiceText(it) } ?: value
    // Empty is the default app; a name is shown as it is (it may contain commas).
    key == SettingsCodec.KEY_HOME_APP_PACKAGE ->
        value.ifEmpty { stringResource(R.string.admin_home_app_default, stringResource(R.string.app_signal)) }
    key == SettingsCodec.KEY_HOME_APP_NAME -> value.ifEmpty { stringResource(R.string.admin_config_none) }
    // The device values: kept by the app or left alone.
    key == SettingsCodec.KEY_KEEP_SOS_OFF || key == SettingsCodec.KEY_KEEP_POWER_ENDS_CALL ||
        key == SettingsCodec.KEY_KEEP_ROTATE_OFF -> when (value) {
        "true" -> stringResource(R.string.admin_import_managed)
        "false" -> stringResource(R.string.status_not_managed)
        else -> value
    }
    value == "true" -> stringResource(R.string.admin_config_on)
    value == "false" -> stringResource(R.string.admin_config_off)
    value.isEmpty() -> stringResource(R.string.admin_config_none)
    key.endsWith("_percent") -> value.toIntOrNull()?.let { stringResource(R.string.admin_config_percent, it) } ?: value
    else -> value.replace(",", ", ")
}

@Composable
private fun ChangeLine(change: SettingsCodec.Change, risky: Boolean) {
    ChangeText(change, risky)
    // A restriction no longer managed is lifted, not merely unchecked: say so, with the warning of the single switch.
    if (risky && change.key.startsWith(SettingsCodec.MANAGED_PREFIX)) {
        val extra = unmanageWarning(change.key.removePrefix(SettingsCodec.MANAGED_PREFIX))
        Text(
            text =
            stringResource(R.string.admin_import_unmanaged_lifted) + (extra?.let { " " + stringResource(it) } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = BadRed,
            modifier = Modifier.padding(start = 16.dp).testTag("importRiskyNote:${change.key}"),
        )
    }
}

@Composable
private fun ChangeText(change: SettingsCodec.Change, risky: Boolean) {
    Text(
        text = "• " + stringResource(
            R.string.admin_import_change,
            settingLabel(change.key),
            settingValue(change.key, change.old),
            settingValue(change.key, change.new),
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = if (risky) BadRed else MaterialTheme.colorScheme.onSurface,
        fontWeight = if (risky) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.testTag(if (risky) "importRisky:${change.key}" else "importChange:${change.key}"),
    )
}

/**
 * Lists every value the import would change (old -> new), the changes that lower the protection first and in red,
 * then what was adjusted and the keys this version does not use. Nothing happens before [onConfirm].
 */
@Composable
fun ImportConfirm(
    current: DeviceSettings,
    parsed: SettingsTransfer.Parsed.Ok,
    busy: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    unreadable: Boolean = false,
    changedMeanwhile: Boolean = false,
) {
    // Unreadable: the current settings are not known, so neither is what an import would change. Only Cancel.
    val changes = if (unreadable) emptyList() else SettingsCodec.diff(current, parsed.settings)
    val risky = SettingsCodec.lowersProtection(changes)
    Column(modifier = Modifier.fillMaxSize().testTag("importConfirm")) {
        AdminTopBar(title = stringResource(R.string.admin_import_title), backEnabled = !busy, onBack = onCancel)
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (changedMeanwhile && !unreadable) {
                Text(
                    stringResource(R.string.admin_import_changed_meanwhile),
                    style = MaterialTheme.typography.bodyLarge,
                    color = BadRed,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("importChangedMeanwhile"),
                )
            }
            if (unreadable) {
                Text(
                    stringResource(R.string.admin_import_blocked_unreadable),
                    style = MaterialTheme.typography.bodyLarge,
                    color = BadRed,
                    modifier = Modifier.testTag("importBlocked"),
                )
            } else if (changes.isEmpty()) {
                Text(stringResource(R.string.admin_import_nothing), style = MaterialTheme.typography.bodyLarge)
            } else {
                Text(stringResource(R.string.admin_import_intro), style = MaterialTheme.typography.bodyLarge)
                if (risky.isNotEmpty()) {
                    Text(
                        stringResource(R.string.admin_import_risky),
                        style = MaterialTheme.typography.titleSmall,
                        color = BadRed,
                        modifier = Modifier.padding(top = 8.dp).testTag("importRiskyTitle"),
                    )
                    risky.forEach { ChangeLine(it, risky = true) }
                    if (changes.size > risky.size) {
                        Text(
                            stringResource(R.string.admin_import_other),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
                changes.filterNot { it in risky }.forEach { ChangeLine(it, risky = false) }
            }
            if (parsed.adjusted.isNotEmpty()) {
                Text(
                    stringResource(R.string.admin_import_adjusted),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp).testTag("importAdjusted"),
                )
                parsed.adjusted.forEach {
                    Text(
                        "• " +
                            stringResource(
                                R.string.admin_import_change,
                                settingLabel(it.key),
                                it.inFile,
                                settingValue(it.key, it.used),
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (parsed.unknownKeys.isNotEmpty()) {
                Text(
                    stringResource(R.string.admin_import_unknown),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp).testTag("importUnknown"),
                )
                Text("• " + parsed.unknownKeys.joinToString("\n• "), style = MaterialTheme.typography.bodyMedium)
            }
        }
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.admin_wait), style = MaterialTheme.typography.bodyMedium)
            }
            if (changes.isNotEmpty()) {
                Button(
                    onClick = onConfirm,
                    enabled = !busy,
                    colors = if (risky.isEmpty()) {
                        ButtonDefaults.buttonColors()
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = BadRed,
                        )
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("importDo"),
                ) {
                    Text(stringResource(R.string.admin_import_do))
                }
            }
            OutlinedButton(
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("importCancel"),
            ) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

/** Read-only: the export text of this phone, for comparing two phones by screenshot. Null [text]: unreadable. */
@Composable
fun SettingsTextScreen(text: String?, onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        AdminTopBar(title = stringResource(R.string.admin_settings_text), backEnabled = true, onBack = onBack)
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.admin_settings_text_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (text == null) {
                Text(
                    stringResource(R.string.admin_settings_text_unreadable),
                    style = MaterialTheme.typography.bodyLarge,
                    color = BadRed,
                    modifier = Modifier.testTag("settingsTextUnreadable"),
                )
                return@Column
            }
            SelectionContainer {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("settingsText"),
                )
            }
        }
    }
}

/** Outcome line of an applied import. */
@Composable
fun ImportOutcomeText(ok: Boolean) {
    Text(
        text = stringResource(if (ok) R.string.admin_import_done else R.string.admin_setting_failed),
        style = MaterialTheme.typography.bodyMedium,
        color = if (ok) GoodGreen else BadRed,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.testTag("importResult"),
    )
}
