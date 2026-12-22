package dev.eldershell.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.diag.ClearOutcome
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.diag.LoggedEvent
import dev.eldershell.app.update.Updater
import java.time.ZoneId

/**
 * The local event log for the caregiver, newest first, in the compact admin look (expects AdminTheme around it).
 * "Share events" ([onShare], shown only if given) sends status and archive through the share sheet; [shareFailed]
 * says that the last attempt did not work. "Clear all events" asks once more before [onClear]; [clearOutcome] is the
 * result of the last attempt (a failure is shown). It stays usable with an empty log: the archive may still hold
 * entries.
 */
@Composable
fun EventLogScreen(
    events: List<LoggedEvent>?,
    busy: Boolean,
    onClear: () -> Unit,
    onBack: () -> Unit,
    zone: ZoneId = ZoneId.systemDefault(),
    onShare: (() -> Unit)? = null,
    shareFailed: Boolean = false,
    clearOutcome: ClearOutcome? = null,
) {
    var confirmClear by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize()) {
        AdminTopBar(
            title = stringResource(R.string.admin_events),
            backEnabled = !busy,
            onBack = { if (!busy) onBack() },
        )
        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Column(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (onShare != null) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.admin_events_share)) },
                    supportingContent = if (shareFailed) {
                        {
                            Text(
                                stringResource(R.string.admin_events_share_failed),
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("eventsShareFailed"),
                            )
                        }
                    } else {
                        null
                    },
                    leadingContent = {
                        Icon(
                            Icons.Filled.Share,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    modifier = Modifier
                        .clickable(enabled = !busy, role = Role.Button) { onShare() }
                        .testTag("eventsShare"),
                )
                HorizontalDivider()
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.admin_events_clear)) },
                supportingContent = if (clearOutcome != null && clearOutcome != ClearOutcome.CLEARED) {
                    {
                        Text(
                            stringResource(
                                if (clearOutcome == ClearOutcome.PARTLY_DELETED) {
                                    R.string.admin_events_clear_partly
                                } else {
                                    R.string.admin_events_clear_failed
                                },
                            ),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("eventsClearFailed"),
                        )
                    }
                } else {
                    null
                },
                leadingContent = {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                modifier = Modifier
                    .clickable(enabled = !busy, role = Role.Button) { confirmClear = true }
                    .testTag("eventsClear"),
            )
            HorizontalDivider()
            when {
                events == null -> EmptyText(stringResource(R.string.admin_events_unavailable))
                events.isEmpty() -> EmptyText(stringResource(R.string.admin_events_empty))
                else -> events.asReversed().forEachIndexed { index, event ->
                    EventRow(
                        event,
                        zone,
                        Modifier.testTag("event:$index"),
                    )
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            text = { Text(stringResource(R.string.admin_events_clear_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = { confirmClear = false; onClear() },
                    modifier = Modifier.testTag("eventsClearConfirm"),
                ) {
                    Text(stringResource(R.string.admin_events_clear_do))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun EmptyText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp).testTag("eventsEmpty"),
    )
}

@Composable
private fun EventRow(event: LoggedEvent, zone: ZoneId, modifier: Modifier) {
    val locale = textLocale()
    val is24Hour = systemIs24Hour()
    val boot = if (event.bootCount >= 0) event.bootCount.toString() else "?"
    val meta = stringResource(
        R.string.admin_events_meta,
        EventRing.formatWallLocalized(event.wallMillis, zone, locale, is24Hour),
        boot,
        EventRing.formatUptime(event.elapsedMillis),
    )
    ListItem(
        headlineContent = { Text(stringResource(eventLabel(event.kind, event.message))) },
        supportingContent = {
            Column {
                Text(meta)
                if (event.repeats > 1) {
                    Text(
                        stringResource(
                            R.string.admin_events_repeats,
                            event.repeats,
                            EventRing.formatWallLocalized(event.firstWallMillis, zone, locale, is24Hour),
                        ),
                    )
                }
                if (event.message.isNotEmpty()) {
                    Text(event.message, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = modifier,
    )
}

/**
 * The headline of an entry: by its kind, except an [EventKind.UPDATE_FAILED] entry of an update that was held back
 * after its download ([Updater.INSTALL_NOT_STARTED] as the second word of [message]), which failed nothing.
 */
fun eventLabel(kind: EventKind, message: String): Int =
    if (kind == EventKind.UPDATE_FAILED && message.split(' ').getOrNull(1) == Updater.INSTALL_NOT_STARTED) {
        R.string.event_update_not_started
    } else {
        eventLabel(kind)
    }

fun eventLabel(kind: EventKind): Int = when (kind) {
    EventKind.CRASH -> R.string.event_crash
    EventKind.ESCAPE_STARTED -> R.string.event_escape_started
    EventKind.ESCAPE_ENDED -> R.string.event_escape_ended
    EventKind.ESCAPE_AUTO_ENDED -> R.string.event_escape_auto_ended
    EventKind.GUARD_CORRECTION_FAILED -> R.string.event_guard_correction_failed
    EventKind.GUARD_SETUP_FAILED -> R.string.event_guard_setup_failed
    EventKind.ENFORCE_FAILED -> R.string.event_enforce_failed
    EventKind.ENFORCE_RECOVERED -> R.string.event_enforce_recovered
    EventKind.MAINTENANCE_STARTED -> R.string.event_maintenance_started
    EventKind.MAINTENANCE_ENDED -> R.string.event_maintenance_ended
    EventKind.MAINTENANCE_EXPIRED -> R.string.event_maintenance_expired
    EventKind.RELEASE_ATTEMPT -> R.string.event_release_attempt
    EventKind.RELEASE_RESULT -> R.string.event_release_result
    EventKind.APP_UPDATED -> R.string.event_app_updated
    EventKind.BOOT -> R.string.event_boot
    EventKind.PIN_CHANGED -> R.string.event_pin_changed
    EventKind.CALL_VOLUME_FAILED -> R.string.event_call_volume_failed
    EventKind.SETTINGS_UNREADABLE -> R.string.event_settings_unreadable
    EventKind.SETTINGS_READ_AGAIN -> R.string.event_settings_read_again
    EventKind.SETTINGS_CHANGED -> R.string.event_settings_changed
    EventKind.RETURNED_HOME -> R.string.event_returned_home
    EventKind.RETURN_HOME_FAILED -> R.string.event_return_home_failed
    EventKind.UPDATE_CHECKED -> R.string.event_update_checked
    EventKind.UPDATE_DOWNLOAD_STARTED -> R.string.event_update_download_started
    EventKind.UPDATE_VERIFY_FAILED -> R.string.event_update_verify_failed
    EventKind.UPDATE_INSTALL_STARTED -> R.string.event_update_install_started
    EventKind.UPDATE_INSTALLED -> R.string.event_update_installed
    EventKind.UPDATE_FAILED -> R.string.event_update_failed
    EventKind.UPDATE_BAD_VERSION -> R.string.event_update_bad_version
    EventKind.PIN_PROMPT_OFF -> R.string.event_pin_prompt_off
    EventKind.PIN_PROMPT_ON -> R.string.event_pin_prompt_on
    EventKind.ANR -> R.string.event_anr
    EventKind.NATIVE_CRASH -> R.string.event_native_crash
}
