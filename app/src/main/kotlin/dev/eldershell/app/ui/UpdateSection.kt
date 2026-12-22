package dev.eldershell.app.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.admin.Diagnostics
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.updateIndicator
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.ui.theme.BadRed
import dev.eldershell.app.update.Availability
import dev.eldershell.app.update.FailureKind
import dev.eldershell.app.update.Refusal
import dev.eldershell.app.update.Release
import dev.eldershell.app.update.UpdateChannel
import dev.eldershell.app.update.UpdateOutcome
import dev.eldershell.app.update.UpdateStatus
import dev.eldershell.app.update.UpdateView
import dev.eldershell.app.update.Updater
import java.time.ZoneId

/** The update setting being edited. */
enum class UpdateEdit { CHANNEL, DELAY, WINDOW }

/**
 * The "Updates" section: where updates come from, the per-device choices (channel, stable delay, night window, only
 * over Wi-Fi), what the updater last did and will do next, and the two actions. Without a source in this build only
 * that is said. [waitsForWifi]: "Only over Wi-Fi" holds updates back on the network the phone uses now
 * ([networkState]: which kind it is, to say why).
 */
@Composable
fun UpdateSection(
    source: String?,
    status: UpdateStatus?,
    settings: DeviceSettings,
    diagnostics: Diagnostics?,
    outcome: UpdateOutcome?,
    enabled: Boolean,
    onEdit: (UpdateEdit) -> Unit,
    onCheck: () -> Unit,
    onUpdateNow: (Release) -> Unit,
    waitsForWifi: Boolean,
    networkState: NetworkState,
    onOnlyWifi: (Boolean) -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_updates))
    InfoRow(
        stringResource(R.string.admin_update_source),
        source?.let { stringResource(R.string.admin_update_source_github, it) }
            ?: stringResource(R.string.admin_update_source_none),
        modifier = Modifier.testTag("update:source"),
    )
    if (diagnostics != null) {
        InfoRow(
            stringResource(R.string.admin_update_installed),
            stringResource(
                R.string.admin_update_installed_value,
                diagnostics.versionName,
                diagnostics.versionCode.toInt(),
                diagnostics.commit,
            ),
            modifier = Modifier.testTag("update:installed"),
        )
    }
    if (source == null) return
    val channel = settings.updateChannel
    ValueRow(
        headline = stringResource(R.string.admin_update_channel),
        value = stringResource(channelLabel(channel)),
        enabled = enabled,
        onClick = { onEdit(UpdateEdit.CHANNEL) },
        modifier = Modifier.testTag("update:channel"),
    )
    val days = pluralStringResource(R.plurals.admin_update_days, settings.updateDelayDays, settings.updateDelayDays)
    ValueRow(
        headline = stringResource(R.string.admin_update_delay),
        value = if (channel == UpdateChannel.BETA) stringResource(R.string.admin_update_delay_unused, days) else days,
        enabled = enabled,
        onClick = { onEdit(UpdateEdit.DELAY) },
        modifier = Modifier.testTag("update:delay"),
    )
    ValueRow(
        headline = stringResource(R.string.admin_update_window),
        value = stringResource(
            R.string.admin_update_window_value,
            hourText(settings.updateWindowStartHour),
            hourText(settings.updateWindowEndHour),
        ),
        enabled = enabled,
        onClick = { onEdit(UpdateEdit.WINDOW) },
        modifier = Modifier.testTag("update:window"),
    )
    OnlyWifiRow(settings, enabled, onOnlyWifi)
    if (waitsForWifi && channel != UpdateChannel.OFF) {
        InfoRow(
            stringResource(R.string.admin_update_network),
            stringResource(
                when (networkState) {
                    NetworkState.NONE -> R.string.admin_update_waits_no_network
                    NetworkState.METERED_WIFI -> R.string.admin_update_waits_metered_wifi
                    else -> R.string.admin_update_waits_for_wifi
                },
            ),
            modifier = Modifier.testTag("update:waitsForWifi"),
        )
    }
    if (status == null) return
    // Only as Device Owner for sure does anything run: otherwise one row says why, and nothing below offers a try.
    val owner = status.deviceOwner == true
    if (!owner && channel != UpdateChannel.OFF) {
        InfoRow(
            stringResource(R.string.admin_update_paused),
            stringResource(
                if (status.deviceOwner == null) {
                    R.string.admin_owner_not_checked
                } else {
                    R.string.admin_update_needs_device_owner
                },
            ),
            modifier = Modifier.testTag("update:needsDeviceOwner"),
        )
    }
    InfoRow(
        stringResource(R.string.admin_update_last_check),
        checkText(status),
        modifier = Modifier.testTag("update:lastCheck"),
    )
    val available = status.install
    // "Update now" may also try a given-up version again, while nothing else is to install.
    val target = available ?: status.retry
    val waiting = status.waiting
    InfoRow(
        stringResource(R.string.admin_update_available),
        when (UpdateView.availability(status, channel)) {
            Availability.INSTALL -> available?.let {
                stringResource(R.string.admin_update_available_value, it.tag, it.versionCode)
            }.orEmpty()
            Availability.WAITING -> waiting?.let {
                stringResource(
                    R.string.admin_update_available_waiting,
                    it.tag,
                    it.versionCode,
                    status.waitingUntil?.let { until -> wallText(until) } ?: "?",
                )
            }.orEmpty()
            Availability.OFF -> stringResource(R.string.admin_update_available_off)
            Availability.CHECK_FAILED -> stringResource(R.string.admin_update_available_check_failed)
            Availability.NOT_CHECKED -> stringResource(R.string.admin_update_available_not_checked)
            Availability.SKIPPED -> stringResource(R.string.admin_update_available_skipped)
            Availability.NEWEST -> stringResource(R.string.admin_update_available_none)
        },
        modifier = Modifier.testTag("update:available"),
    )
    InfoRow(
        stringResource(R.string.admin_update_next),
        nextText(status, settings),
        modifier = Modifier.testTag("update:next"),
    )
    status.lastResult?.let { result ->
        InfoRow(
            stringResource(R.string.admin_update_last_result),
            resultText(result, status.lastResultAt),
            modifier = Modifier.testTag("update:lastResult"),
        )
    }
    status.lastError?.let { error ->
        InfoRow(
            stringResource(R.string.admin_update_last_error),
            (status.lastErrorAt?.let { wallText(it) + ": " } ?: "") +
                stringResource(R.string.admin_update_failure_detail, failureText(error), error),
            modifier = Modifier.testTag("update:lastError"),
        )
    }
    // The installed version marked faulty is a deviation (counted in "Device status"); a replaced one is history.
    updateIndicator(status)?.let { indicator ->
        StatusRow(
            headline = stringResource(R.string.admin_update_bad),
            indicator = indicator,
            detail = stringResource(R.string.admin_update_bad_value, status.installed.toString()),
            modifier = Modifier.testTag("update:bad"),
        )
    }
    if (status.earlierFaulty.isNotEmpty()) {
        InfoRow(
            stringResource(R.string.admin_update_bad_earlier),
            stringResource(
                R.string.admin_update_bad_earlier_value,
                status.earlierFaulty.joinToString(", "),
                status.installed.toString(),
            ),
            modifier = Modifier.testTag("update:badEarlier"),
        )
    }
    if (status.givenUp.isNotEmpty()) {
        InfoRow(
            stringResource(R.string.admin_update_last_result),
            stringResource(R.string.admin_update_given_up, status.givenUp.joinToString(", ")),
            modifier = Modifier.testTag("update:givenUp"),
        )
    }
    val probation = status.probationCode
    val probationUntil = status.probationUntil
    if (probation != null && probationUntil != null) {
        InfoRow(
            stringResource(R.string.admin_update_installed),
            stringResource(R.string.admin_update_probation, probation.toString(), wallText(probationUntil)),
            modifier = Modifier.testTag("update:probation"),
        )
    }
    NavigationRow(
        headline = stringResource(R.string.admin_update_check_now),
        icon = Icons.Filled.Refresh,
        enabled = enabled && owner && channel != UpdateChannel.OFF,
        onClick = onCheck,
        modifier = Modifier.testTag("update:checkNow"),
    )
    NavigationRow(
        headline = stringResource(R.string.admin_update_now),
        icon = Icons.Filled.Build,
        enabled = enabled && owner && target != null && channel != UpdateChannel.OFF,
        onClick = { target?.let(onUpdateNow) },
        supporting = available?.let { stringResource(R.string.admin_update_now_hint, it.tag) }
            ?: status.retry?.let { stringResource(R.string.admin_update_now_retry_hint, it.tag) }
            ?: stringResource(R.string.admin_update_now_none),
        modifier = Modifier.testTag("update:now"),
    )
    if (outcome != null) {
        Text(
            text = outcomeText(outcome, status.nextCheckAt),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("update:outcome"),
        )
    }
}

fun channelLabel(channel: UpdateChannel): Int = when (channel) {
    UpdateChannel.STABLE -> R.string.admin_update_channel_stable
    UpdateChannel.BETA -> R.string.admin_update_channel_beta
    UpdateChannel.OFF -> R.string.admin_update_channel_off
}

/** "02:00": the window is whole hours at night, the same in every locale's 24-hour reading. */
fun hourText(hour: Int): String = "%02d:00".format(hour)

@Composable
private fun wallText(millis: Long): String =
    EventRing.formatWallLocalized(millis, ZoneId.systemDefault(), textLocale(), systemIs24Hour())

@Composable
private fun checkText(status: UpdateStatus): String {
    val at = status.lastCheckAt ?: return stringResource(R.string.admin_update_never)
    val result = status.lastCheckResult.orEmpty()
    return when {
        result == "rate_limited" -> stringResource(R.string.admin_update_check_rate_limited, wallText(at))
        result.startsWith("error:") ->
            stringResource(R.string.admin_update_check_error, wallText(at), result.removePrefix("error:"))
        else -> stringResource(R.string.admin_update_check_ok, wallText(at))
    }
}

@Composable
private fun nextText(status: UpdateStatus, settings: DeviceSettings): String {
    if (settings.updateChannel == UpdateChannel.OFF || status.install == null || status.deviceOwner != true) {
        return stringResource(R.string.admin_update_next_none)
    }
    val window = stringResource(
        R.string.admin_update_next_window,
        hourText(settings.updateWindowStartHour),
        hourText(settings.updateWindowEndHour),
    )
    val blocked = status.lastBlocked ?: return window
    return stringResource(R.string.admin_update_next_waited, window, blockReason(blocked))
}

@Composable
private fun resultText(result: String, at: Long?): String {
    val time = at?.let { wallText(it) } ?: "?"
    val parts = result.split(':', limit = 3)
    return when (parts.firstOrNull()) {
        "installed" -> stringResource(R.string.admin_update_result_installed, time, parts.getOrElse(1) { "?" })
        "failed" -> parts.getOrElse(2) { "?" }.let { reason ->
            stringResource(
                R.string.admin_update_result_failed,
                time,
                parts.getOrElse(1) { "?" },
                stringResource(R.string.admin_update_failure_detail, failureText(reason), reason),
            )
        }
        Updater.SUPERSEDED -> stringResource(
            R.string.admin_update_result_superseded,
            time,
            parts.getOrElse(1) { "?" },
            parts.getOrElse(2) { "?" },
        )
        else -> "$time: $result"
    }
}

/** A blocking reason id of UpdateGate in words; an unknown id as it is. */
@Composable
fun blockReason(id: String): String = blockReasonText(id)?.let { stringResource(it) } ?: id

/** The text of a blocking reason id (UpdateGate, the network rule, the updater's own holds); null if unknown. */
fun blockReasonText(id: String): Int? = when (id) {
    "not_device_owner" -> R.string.update_block_not_device_owner
    // Stored by versions that blocked updates during the crash-loop escape.
    "crash_escape" -> R.string.update_block_crash_escape
    "maintenance" -> R.string.update_block_maintenance
    "locked" -> R.string.update_block_locked
    "call_active" -> R.string.update_block_call_active
    "call_recent" -> R.string.update_block_call_recent
    "call_unknown" -> R.string.update_block_call_unknown
    "storage_low" -> R.string.update_block_storage_low
    "battery_unknown" -> R.string.update_block_battery_unknown
    "battery_low" -> R.string.update_block_battery_low
    "boot_delay" -> R.string.update_block_boot_delay
    "outside_window" -> R.string.update_block_outside_window
    // Stored by versions that installed only while charging.
    "not_charging" -> R.string.update_block_not_charging
    "screen_on" -> R.string.update_block_screen_on
    "clock_untrusted" -> R.string.update_block_clock_untrusted
    "cancelled" -> R.string.update_block_cancelled
    NetworkUse.WAITS_FOR_UNMETERED -> R.string.update_block_no_wifi
    NetworkUse.NO_NETWORK -> R.string.update_block_no_network
    else -> null
}

/** What a failed attempt was about, in words; the technical id goes with it as a detail. */
@Composable
private fun failureText(reason: String): String = stringResource(
    when (UpdateView.failureKind(reason)) {
        FailureKind.DOWNLOAD -> R.string.admin_update_failure_download
        FailureKind.VERIFY -> R.string.admin_update_failure_verify
        FailureKind.INSTALL -> R.string.admin_update_failure_install
        FailureKind.PHONE -> R.string.admin_update_failure_phone
    },
)

/** A refusal in words of its own: what happened and when to try again. */
@Composable
private fun refusalText(refusal: Refusal, nextCheckAt: Long?): String = when (refusal) {
    Refusal.NEEDS_CHECK -> stringResource(R.string.admin_update_outcome_needs_check)
    Refusal.CHANGED -> stringResource(R.string.admin_update_outcome_changed)
    Refusal.GIVEN_UP -> stringResource(R.string.admin_update_outcome_given_up)
    Refusal.TOO_SOON -> stringResource(R.string.admin_update_outcome_too_soon)
    Refusal.RATE_LIMITED -> if (nextCheckAt != null) {
        stringResource(R.string.admin_update_outcome_rate_limited, wallText(nextCheckAt))
    } else {
        stringResource(R.string.admin_update_outcome_rate_limited_later)
    }
}

@Composable
private fun outcomeText(outcome: UpdateOutcome, nextCheckAt: Long?): String = when (outcome.kind) {
    UpdateOutcome.Kind.OFF -> stringResource(R.string.admin_update_outcome_off)
    UpdateOutcome.Kind.BUSY -> stringResource(R.string.admin_update_outcome_busy)
    UpdateOutcome.Kind.CHECK_FAILED -> UpdateView.refusal(outcome.reason)?.let { refusalText(it, nextCheckAt) }
        ?: stringResource(R.string.admin_update_outcome_check_failed, outcome.reason)
    UpdateOutcome.Kind.NOTHING -> stringResource(R.string.admin_update_outcome_nothing)
    // WAITING: available_<code> (outside the conditions of the scheduled run) or delay_<code> (the waiting time).
    UpdateOutcome.Kind.WAITING -> if (outcome.reason.startsWith("available_")) {
        stringResource(R.string.admin_update_outcome_available)
    } else {
        stringResource(R.string.admin_update_outcome_waiting)
    }
    UpdateOutcome.Kind.BLOCKED -> stringResource(R.string.admin_update_outcome_blocked, blockReason(outcome.reason))
    UpdateOutcome.Kind.REFUSED -> UpdateView.refusal(outcome.reason)?.let { refusalText(it, nextCheckAt) }
        ?: stringResource(R.string.admin_update_outcome_refused, outcome.reason)
    UpdateOutcome.Kind.FAILED -> stringResource(
        R.string.admin_update_outcome_failed,
        failureText(outcome.reason),
        outcome.reason,
    )
    UpdateOutcome.Kind.COMMITTED -> stringResource(R.string.admin_update_outcome_committed)
}

/** Picks the channel; the caller asks before early (beta) versions are allowed. */
@Composable
fun UpdateChannelDialog(current: UpdateChannel, onPick: (UpdateChannel) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_update_channel)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.admin_update_channel_hint), style = MaterialTheme.typography.bodyMedium)
                for (channel in listOf(UpdateChannel.STABLE, UpdateChannel.BETA, UpdateChannel.OFF)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = channel == current,
                                role = Role.RadioButton,
                                onClick = { onPick(channel) },
                            )
                            .padding(vertical = 4.dp)
                            .testTag("channel:${channel.id}"),
                    ) {
                        RadioButton(selected = channel == current, onClick = null)
                        Text(stringResource(channelLabel(channel)), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        modifier = Modifier.testTag("updateChannelDialog"),
    )
}

/**
 * The night window as two sliders over the night (20:00 to 08:00). Saving is possible only for a valid window (see
 * [DeviceSettings.isValidUpdateWindow]); the stored pair is checked again when it is written.
 */
@Composable
fun UpdateWindowDialog(
    startHour: Int,
    endHour: Int,
    onSave: (Int, Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Position on the night: 0 is 20:00, 12 is 08:00.
    fun index(hour: Int) = (hour + 4) % 24
    fun hour(index: Int) = (index + 20) % 24
    var start by remember { mutableIntStateOf(index(startHour).coerceIn(0, 11)) }
    var end by remember { mutableIntStateOf(index(endHour).coerceIn(1, 12)) }
    val valid = DeviceSettings.isValidUpdateWindow(hour(start), hour(end))
    val defaults = DeviceSettings.DEFAULTS
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_update_window)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.admin_update_window_hint), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.admin_update_window_start) + " " + hourText(hour(start)),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("windowStart"),
                )
                Slider(
                    value = start.toFloat(),
                    onValueChange = { start = it.toInt().coerceIn(0, 11) },
                    valueRange = 0f..11f,
                    steps = 10,
                    modifier = Modifier.testTag("windowStartSlider"),
                )
                Text(
                    stringResource(R.string.admin_update_window_end) + " " + hourText(hour(end)),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("windowEnd"),
                )
                Slider(
                    value = end.toFloat(),
                    onValueChange = { end = it.toInt().coerceIn(1, 12) },
                    valueRange = 1f..12f,
                    steps = 10,
                    modifier = Modifier.testTag("windowEndSlider"),
                )
                if (!valid) {
                    Text(
                        stringResource(R.string.admin_update_window_invalid),
                        color = BadRed,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("windowInvalid"),
                    )
                }
                Text(
                    stringResource(
                        R.string.admin_setting_default,
                        stringResource(
                            R.string.admin_update_window_value,
                            hourText(defaults.updateWindowStartHour),
                            hourText(defaults.updateWindowEndHour),
                        ),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = onReset,
                    enabled = startHour != defaults.updateWindowStartHour || endHour != defaults.updateWindowEndHour,
                    modifier = Modifier.testTag("settingReset"),
                ) {
                    Text(stringResource(R.string.admin_setting_reset))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(hour(start), hour(end)) },
                enabled = valid,
                modifier = Modifier.testTag("settingSave"),
            ) {
                Text(stringResource(R.string.admin_setting_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        modifier = Modifier.testTag("updateWindowDialog"),
    )
}

/**
 * Names the version and says the app restarts; nothing is installed without this confirmation. [overMobileData]:
 * "Only over Wi-Fi" holds the download back on the network the phone uses now; the dialog then also says that the
 * download would use mobile data (with its size, if known), and confirming allows this one run over it.
 */
@Composable
fun UpdateNowDialog(release: Release, onConfirm: () -> Unit, onDismiss: () -> Unit, overMobileData: Boolean = false) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_update_now_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.admin_update_now_text, release.tag, release.versionCode),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (overMobileData) {
                    val size = release.apk.size
                    Text(
                        if (size > 0) {
                            stringResource(
                                R.string.admin_update_now_mobile_data,
                                Formatter.formatShortFileSize(context, size),
                            )
                        } else {
                            stringResource(R.string.admin_update_now_mobile_data_no_size)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = BadRed,
                        modifier = Modifier.testTag("updateNowMobileData"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("confirmUpdateNow")) {
                Text(
                    stringResource(
                        if (overMobileData) {
                            R.string.admin_update_now_confirm_mobile_data
                        } else {
                            R.string.admin_update_now_confirm
                        },
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("cancelUpdateNow")) {
                Text(stringResource(R.string.cancel))
            }
        },
        modifier = Modifier.testTag("updateNowDialog"),
    )
}

/**
 * "Check now" while "Only over Wi-Fi" holds updates back on a metered network: checking would load the list of
 * versions (a small file) over it. Confirming allows this one check over it; nothing is downloaded or installed.
 */
@Composable
fun CheckOverMobileDataDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_update_check_mobile_data_title)) },
        text = {
            Text(
                stringResource(R.string.admin_update_check_mobile_data_text),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("confirmCheckMobileData")) {
                Text(stringResource(R.string.admin_update_check_mobile_data_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("cancelCheckMobileData")) {
                Text(stringResource(R.string.cancel))
            }
        },
        modifier = Modifier.testTag("checkMobileDataDialog"),
    )
}

/**
 * The open editor of [edit], if any. Every change goes to [onChange] with the text of the question to ask if it makes
 * the phone less protected (beta, a shorter waiting time); whether it asks is decided there.
 */
@Composable
fun UpdateDialogs(
    edit: UpdateEdit?,
    settings: DeviceSettings,
    onDone: () -> Unit,
    onChange: (String?, (DeviceSettings) -> DeviceSettings) -> Unit,
) {
    val resources = LocalResources.current
    val betaText = stringResource(R.string.admin_update_beta_confirm)
    when (edit) {
        null -> Unit
        UpdateEdit.CHANNEL -> UpdateChannelDialog(
            current = settings.updateChannel,
            onPick = { channel ->
                onDone()
                val change = { s: DeviceSettings -> s.copy(updateChannel = channel) }
                if (channel != settings.updateChannel) onChange(betaText, change)
            },
            onDismiss = onDone,
        )
        UpdateEdit.DELAY -> {
            fun store(days: Int) {
                onDone()
                val change = { s: DeviceSettings -> s.copy(updateDelayDays = days) }
                if (days != settings.updateDelayDays) {
                    val text = resources.getQuantityString(R.plurals.admin_update_days, days, days)
                    onChange(resources.getString(R.string.admin_update_delay_lower_confirm, text), change)
                }
            }
            PercentDialog(
                title = stringResource(R.string.admin_update_delay),
                hint = stringResource(R.string.admin_update_delay_hint),
                value = settings.updateDelayDays,
                default = DeviceSettings.DEFAULTS.updateDelayDays,
                lowest = DeviceSettings.UPDATE_DELAY_LOWEST_DAYS,
                highest = DeviceSettings.UPDATE_DELAY_HIGHEST_DAYS,
                step = 1,
                label = { pluralStringResource(R.plurals.admin_update_days, it, it) },
                onSave = { store(it) },
                onReset = { store(DeviceSettings.DEFAULTS.updateDelayDays) },
                onDismiss = onDone,
            )
        }
        UpdateEdit.WINDOW -> UpdateWindowDialog(
            startHour = settings.updateWindowStartHour,
            endHour = settings.updateWindowEndHour,
            onSave = { start, end ->
                onDone()
                onChange(null) { s -> s.copy(updateWindowStartHour = start, updateWindowEndHour = end) }
            },
            onReset = {
                onDone()
                val d = DeviceSettings.DEFAULTS
                onChange(null) { s ->
                    s.copy(
                        updateWindowStartHour = d.updateWindowStartHour,
                        updateWindowEndHour = d.updateWindowEndHour,
                    )
                }
            },
            onDismiss = onDone,
        )
    }
}

/**
 * The switch "Only over Wi-Fi": one setting for updates and reports via Telegram. Shown once on the screen: in the
 * update section, or in the report section while there is no update source (the update section then ends early).
 */
@Composable
fun OnlyWifiRow(settings: DeviceSettings, enabled: Boolean, onOnlyWifi: (Boolean) -> Unit) {
    val on = settings.onlyUnmeteredNetwork
    SwitchRow(
        headline = stringResource(R.string.admin_update_only_wifi),
        checked = on,
        supporting = stringResource(
            if (on) R.string.admin_update_only_wifi_hint else R.string.admin_update_only_wifi_hint_off,
        ) + "\n" + switchWithDefault(on, DeviceSettings.DEFAULTS.onlyUnmeteredNetwork),
        enabled = enabled,
        onToggle = { onOnlyWifi(!on) },
        modifier = Modifier.testTag("update:onlyWifi"),
    )
}
