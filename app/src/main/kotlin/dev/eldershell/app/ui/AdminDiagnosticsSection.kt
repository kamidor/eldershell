package dev.eldershell.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import dev.eldershell.app.R
import dev.eldershell.app.admin.Diagnostics
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.NOTIFICATION_LISTENER_ACCESS
import dev.eldershell.app.admin.ReturnHomeOutcome
import dev.eldershell.app.admin.SettingsFileStatus
import dev.eldershell.app.admin.permissionIndicator
import dev.eldershell.app.admin.returnHomeIndicator
import dev.eldershell.app.admin.returnHomeOutcome
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.diag.LoggedEvent
import dev.eldershell.app.guard.GuardStatus
import dev.eldershell.app.guard.ReturnHomeAvailability
import dev.eldershell.app.policy.Restrictions
import java.time.ZoneId

@Composable
internal fun DiagnosticsSection(
    diagnostics: Diagnostics?,
    guard: GuardStatus?,
    listenerAccess: Boolean?,
    signalMarker: Boolean,
    settingsFile: SettingsFileStatus,
    returnHome: ReturnHomeDiag,
) {
    SectionHeader(stringResource(R.string.admin_section_diagnostics))
    if (diagnostics == null) {
        StatusRow(stringResource(R.string.admin_diag_unavailable), Indicator.UNKNOWN, detail = null)
    } else {
        diagnostics.permissions.forEach { (permission, granted) ->
            PermissionRow(permissionLabel(permission), permission.substringAfterLast('.'), granted)
        }
    }
    // Needed to leave silent mode and to lift DND; automatic for a Device Owner.
    PermissionRow(stringResource(R.string.admin_perm_dnd), "ACCESS_NOTIFICATION_POLICY", guard?.policyAccess)
    // Granted by scripts/provision.sh (cmd notification allow_listener) or by hand; an app cannot grant it itself.
    if (signalMarker) {
        PermissionRow(stringResource(R.string.admin_perm_listener), NOTIFICATION_LISTENER_ACCESS, listenerAccess)
    }
    if (diagnostics != null) {
        InfoRow(
            stringResource(R.string.admin_diag_version),
            stringResource(R.string.admin_diag_version_value, diagnostics.versionName, diagnostics.versionCode),
        )
        val build = buildList {
            add(stringResource(if (diagnostics.debuggable) R.string.admin_diag_debug else R.string.admin_diag_release))
            if (diagnostics.testOnly) add(stringResource(R.string.admin_diag_test_only))
        }.joinToString(", ")
        InfoRow(stringResource(R.string.admin_diag_build), build)
        InfoRow(
            stringResource(R.string.admin_diag_commit),
            diagnostics.commit,
            modifier = Modifier.testTag("diagCommit"),
        )
        InfoRow(
            stringResource(R.string.admin_diag_android),
            stringResource(R.string.admin_diag_android_value, diagnostics.androidRelease, diagnostics.sdkInt),
        )
    }
    SettingsFileRow(settingsFile)
    ReturnHomeRow(returnHome)
}

/** The diagnostics of the home screen after a call; see [ReturnHomeRow]. */
internal class ReturnHomeDiag(
    val availability: ReturnHomeAvailability?,
    val deferredMinutes: Long?,
    val lastOutcome: String?,
    val screenReceiver: Boolean,
    val ownerUnknown: Boolean,
)

/**
 * Whether the home screen after a call can work: without the mode listener or the call state it does nothing. Below
 * it a return deferred to the next unlock, that nothing can be deferred (no screen receiver while the feature is
 * active), or else what the last call led to, in plain words ([returnHomeOutcome]). Opening the PIN pad drops a
 * deferred return, so here the last outcome usually reads "the admin area was open" instead.
 */
@Composable
private fun ReturnHomeRow(diag: ReturnHomeDiag) {
    val availability = diag.availability
    val state = when (availability) {
        null -> if (diag.ownerUnknown) R.string.admin_owner_not_checked else R.string.admin_diag_return_home_unknown
        ReturnHomeAvailability.ACTIVE -> R.string.admin_diag_return_home_active
        ReturnHomeAvailability.SETTING_OFF -> R.string.admin_diag_return_home_off
        ReturnHomeAvailability.NOT_DEVICE_OWNER -> R.string.admin_diag_return_home_no_owner
        ReturnHomeAvailability.GUARD_NOT_RUNNING -> R.string.admin_diag_return_home_no_guard
        ReturnHomeAvailability.NO_MODE_LISTENER -> R.string.admin_diag_return_home_no_listener
        ReturnHomeAvailability.NO_PHONE_STATE -> R.string.admin_diag_return_home_no_phone_state
    }
    val extra = when {
        diag.deferredMinutes != null ->
            stringResource(R.string.admin_diag_return_home_deferred, diag.deferredMinutes)
        availability == ReturnHomeAvailability.ACTIVE && !diag.screenReceiver ->
            stringResource(R.string.admin_diag_return_home_no_defer)
        diag.lastOutcome != null -> stringResource(
            R.string.admin_diag_return_home_last,
            stringResource(returnHomeOutcomeText(returnHomeOutcome(diag.lastOutcome))),
        )
        else -> null
    }
    StatusRow(
        stringResource(R.string.admin_diag_return_home),
        returnHomeIndicator(availability),
        detail = stringResource(state) + (extra?.let { "\n$it" } ?: ""),
        modifier = Modifier.testTag("diagReturnHome"),
    )
}

private fun returnHomeOutcomeText(outcome: ReturnHomeOutcome): Int = when (outcome) {
    ReturnHomeOutcome.SHOWN -> R.string.admin_diag_return_home_outcome_shown
    ReturnHomeOutcome.SHOWN_AT_UNLOCK -> R.string.admin_diag_return_home_outcome_shown_at_unlock
    ReturnHomeOutcome.WAITING_FOR_UNLOCK -> R.string.admin_diag_return_home_outcome_waiting
    ReturnHomeOutcome.START_FAILED -> R.string.admin_diag_return_home_outcome_failed
    ReturnHomeOutcome.TOO_LATE -> R.string.admin_diag_return_home_outcome_too_late
    ReturnHomeOutcome.EXPIRED -> R.string.admin_diag_return_home_outcome_expired
    ReturnHomeOutcome.ALREADY_HOME -> R.string.admin_diag_return_home_outcome_already_home
    ReturnHomeOutcome.PHONE_USED -> R.string.admin_diag_return_home_outcome_phone_used
    ReturnHomeOutcome.ADMIN_OPEN -> R.string.admin_diag_return_home_outcome_admin_open
    ReturnHomeOutcome.ANOTHER_CALL -> R.string.admin_diag_return_home_outcome_another_call
    ReturnHomeOutcome.LOCKED -> R.string.admin_diag_return_home_outcome_locked
    ReturnHomeOutcome.EMERGENCY_CALLBACK -> R.string.admin_diag_return_home_outcome_emergency_callback
    ReturnHomeOutcome.NOT_POSSIBLE -> R.string.admin_diag_return_home_outcome_not_possible
    ReturnHomeOutcome.NOT_SHOWN -> R.string.admin_diag_return_home_outcome_not_shown
}

/** Whether the settings file reads: saved with its schema, only defaults, partly unusable, or unreadable. */
@Composable
private fun SettingsFileRow(file: SettingsFileStatus) {
    val headline = stringResource(R.string.admin_diag_settings)
    val modifier = Modifier.testTag("diagSettings")
    when {
        file.unreadable -> StatusRow(
            headline,
            Indicator.FAILED,
            stringResource(R.string.admin_diag_settings_unreadable),
            modifier,
        )
        file.problems.isNotEmpty() -> StatusRow(
            headline,
            Indicator.FAILED,
            stringResource(R.string.admin_diag_settings_problems, file.problems.joinToString(", ")),
            modifier,
        )
        file.version == 0L -> InfoRow(headline, stringResource(R.string.admin_diag_settings_defaults), modifier)
        else -> InfoRow(headline, stringResource(R.string.admin_diag_settings_stored, file.version), modifier)
    }
}

/** Last row of "Diagnostics": count and time of the newest event; opens the list. */
@Composable
internal fun EventsRow(events: List<LoggedEvent>?, enabled: Boolean, onOpen: () -> Unit) {
    val latest = events?.lastOrNull()
    NavigationRow(
        headline = stringResource(R.string.admin_events),
        icon = Icons.AutoMirrored.Filled.List,
        enabled = enabled,
        onClick = onOpen,
        supporting = when {
            events == null -> stringResource(R.string.admin_events_unavailable)
            latest == null -> stringResource(R.string.admin_events_none)
            else -> pluralStringResource(
                R.plurals.admin_events_count,
                events.size,
                events.size,
                EventRing.formatWallLocalized(
                    latest.wallMillis,
                    ZoneId.systemDefault(),
                    textLocale(),
                    systemIs24Hour(),
                ),
            )
        },
        modifier = Modifier.testTag("eventsRow"),
    )
}

@Composable
internal fun permissionLabel(permission: String): String = when (permission) {
    Restrictions.READ_CONTACTS -> stringResource(R.string.admin_perm_contacts)
    Restrictions.CALL_PHONE -> stringResource(R.string.admin_perm_call)
    Restrictions.POST_NOTIFICATIONS -> stringResource(R.string.admin_perm_notifications)
    Restrictions.READ_PHONE_STATE -> stringResource(R.string.admin_perm_phone_state)
    Restrictions.READ_CALL_LOG -> stringResource(R.string.admin_perm_call_log)
    else -> permission.substringAfterLast('.')
}

@Composable
private fun PermissionRow(label: String, name: String, granted: Boolean?) {
    val indicator = permissionIndicator(granted)
    val actual = when (granted) {
        true -> R.string.admin_perm_granted
        false -> R.string.admin_perm_missing
        null -> R.string.status_unknown
    }
    StatusRow(
        headline = label,
        indicator = indicator,
        detail = stringResource(
            R.string.admin_desired_actual,
            stringResource(R.string.admin_perm_granted),
            stringResource(actual),
        ) + " (" + name + ")",
        modifier = Modifier.testTag("permission:$name"),
    )
}
