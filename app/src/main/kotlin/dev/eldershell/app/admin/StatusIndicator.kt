package dev.eldershell.app.admin

import dev.eldershell.app.guard.ReturnHomeAvailability
import dev.eldershell.app.policy.DeviceValueState
import dev.eldershell.app.policy.DeviceValueStatus
import dev.eldershell.app.policy.PolicyIds
import dev.eldershell.app.policy.PolicyResult
import dev.eldershell.app.update.UpdateStatus

/** What a status row in the admin area shows. Only [DRIFT] and [FAILED] count as a problem; [NOT_MANAGED] never. */
enum class Indicator {
    /** Desired and actual state agree. */
    OK,

    /** The desired state does not hold although it should. */
    DRIFT,

    /** Not enforced right now on purpose: maintenance window. */
    PAUSED_MAINTENANCE,

    /** Not enforced right now on purpose: a call is ringing or active. */
    PAUSED_CALL,

    /** Cannot apply, e.g. the managed app is not installed. */
    NOT_APPLICABLE,

    /** Not managed on this device on purpose (a setting): the app keeps it lifted, and it is lifted. */
    NOT_MANAGED,

    /** Something could not be done or read. */
    FAILED,

    /** Policy items without Device Owner: nothing is enforced, by design of the setup. */
    NO_DEVICE_OWNER,

    /** The value could not be read. */
    UNKNOWN,
}

/**
 * [AdminSnapshot.deviceOwner] and [AdminSnapshot.deviceOwnerUnknown] from one owner check ([owner] null: it failed).
 * Unknown counts as owner, so its items (all FAILED, see `stateWithoutOwner`) are deviations, never "No Device Owner".
 */
fun ownerFlags(owner: Boolean?): Pair<Boolean, Boolean> = (owner != false) to (owner == null)

/** Device Owner as checked, not only assumed after a failed check (see [ownerFlags]). */
fun ownerConfirmed(snap: AdminSnapshot): Boolean = snap.deviceOwner && !snap.deviceOwnerUnknown

/**
 * The status card's note "maintenance mode runs, the restrictions are lifted": only as confirmed Device Owner and not
 * during a crash escape (nothing is paused then).
 */
fun showsMaintenanceNote(snap: AdminSnapshot): Boolean =
    ownerConfirmed(snap) && !snap.escaped && snap.maintenanceRemainingMillis > 0

/** "The crash escape ended by itself, the restrictions are on again": only as confirmed Device Owner. */
fun showsEscapeAutoEndNote(snap: AdminSnapshot): Boolean =
    ownerConfirmed(snap) && !snap.escaped && snap.escapeAutoEnd != null

/**
 * Whether the home screen after a call can work, for Diagnostics; null if that cannot be told: the per-device
 * settings are unreadable (then the feature does nothing, whatever the defaults say) or, with the feature on, the
 * owner check failed ([owner] null).
 */
fun returnHomeAvailabilityOf(
    settingsUnreadable: Boolean,
    enabled: Boolean,
    owner: Boolean?,
    guardRunning: Boolean,
    modeListener: Boolean,
    phoneState: Boolean,
): ReturnHomeAvailability? = when {
    settingsUnreadable -> null
    enabled && owner == null -> null
    else -> ReturnHomeAvailability.of(enabled, owner == true, guardRunning, modeListener, phoneState)
}

/** The home screen after a call: off by the setting is no problem; on but unable to work is. */
fun returnHomeIndicator(availability: ReturnHomeAvailability?): Indicator = when (availability) {
    null -> Indicator.UNKNOWN
    ReturnHomeAvailability.ACTIVE -> Indicator.OK
    ReturnHomeAvailability.SETTING_OFF -> Indicator.NOT_MANAGED
    ReturnHomeAvailability.NOT_DEVICE_OWNER -> Indicator.NO_DEVICE_OWNER
    ReturnHomeAvailability.GUARD_NOT_RUNNING,
    ReturnHomeAvailability.NO_MODE_LISTENER,
    ReturnHomeAvailability.NO_PHONE_STATE,
    -> Indicator.FAILED
}

/** What the last ended call led to, in plain words for the admin area (see [returnHomeOutcome]). */
enum class ReturnHomeOutcome {
    SHOWN,
    SHOWN_AT_UNLOCK,
    WAITING_FOR_UNLOCK,
    START_FAILED,
    TOO_LATE,
    EXPIRED,
    ALREADY_HOME,
    PHONE_USED,
    ADMIN_OPEN,
    ANOTHER_CALL,
    LOCKED,
    EMERGENCY_CALLBACK,
    NOT_POSSIBLE,
    NOT_SHOWN,
}

/**
 * Maps the technical id of `ReturnHomeSignals.lastOutcome` (`started`, `skipped:<reason>`, `cancelled:<why>`,
 * `deferred_dropped:<why>` and the like) to a [ReturnHomeOutcome]. Total: an unknown id is
 * [ReturnHomeOutcome.NOT_SHOWN].
 */
fun returnHomeOutcome(id: String): ReturnHomeOutcome {
    val plain = id.removePrefix("deferred_")
    val reason = plain.substringAfter(':', "")
    return when {
        id == "started" -> ReturnHomeOutcome.SHOWN
        id == "deferred_started" -> ReturnHomeOutcome.SHOWN_AT_UNLOCK
        id == "deferred" -> ReturnHomeOutcome.WAITING_FOR_UNLOCK
        plain == "start_failed" || plain == "not_arrived" -> ReturnHomeOutcome.START_FAILED
        id == "deferred_expired" -> ReturnHomeOutcome.EXPIRED
        plain == "stale" || id == "skipped:late" -> ReturnHomeOutcome.TOO_LATE
        reason == "already_home" -> ReturnHomeOutcome.ALREADY_HOME
        reason == "own_action" || reason == "user_acted" -> ReturnHomeOutcome.PHONE_USED
        reason == "admin_open" -> ReturnHomeOutcome.ADMIN_OPEN
        reason == "call" || reason == "call_active" -> ReturnHomeOutcome.ANOTHER_CALL
        reason == "screen_off" || reason == "locked" || reason == "user_locked" -> ReturnHomeOutcome.LOCKED
        reason == "emergency_callback" -> ReturnHomeOutcome.EMERGENCY_CALLBACK
        reason in NOT_POSSIBLE_REASONS -> ReturnHomeOutcome.NOT_POSSIBLE
        else -> ReturnHomeOutcome.NOT_SHOWN
    }
}

private val NOT_POSSIBLE_REASONS =
    setOf("setting_off", "settings_not_loaded", "not_device_owner", "not_home", "maintenance", "crash_escape")

/**
 * Maps one policy item to its indicator. Precedence: no Device Owner, not managed, ACTIVE, FAILED, a missing
 * package, maintenance, then drift. FAILED (could not be set or read) is always drift with Device Owner: neither a
 * missing package nor maintenance explains it. [pausedByMaintenance] is true only for an item that the running
 * maintenance window lifts on purpose. An item that is not [managed] is meant to be lifted: not managed while it is,
 * drift while it is still ACTIVE or cannot be read (FAILED), so a lift that did not work is never hidden.
 */
fun policyIndicator(
    state: PolicyResult.State,
    pausedByMaintenance: Boolean,
    packageMissing: Boolean,
    deviceOwner: Boolean,
    managed: Boolean = true,
): Indicator = when {
    !deviceOwner || state == PolicyResult.State.NOT_DEVICE_OWNER -> Indicator.NO_DEVICE_OWNER
    !managed -> if (state == PolicyResult.State.INACTIVE) Indicator.NOT_MANAGED else Indicator.DRIFT
    state == PolicyResult.State.ACTIVE -> Indicator.OK
    state == PolicyResult.State.FAILED -> Indicator.DRIFT
    packageMissing -> Indicator.NOT_APPLICABLE
    pausedByMaintenance -> Indicator.PAUSED_MAINTENANCE
    else -> Indicator.DRIFT
}

/**
 * One device value (docs/administration.md, "Device values"). Precedence: not managed, owner check failed
 * ([ownerUnknown]: unknown, whatever was written before), no Device Owner (nothing is written then), the grant missing
 * (a setup step, not a fault: no drift), set, then paused in maintenance (the caretaker may change it by hand; also a
 * key that cannot be read, which is written again afterwards), a key that cannot be read (a release build cannot read
 * the SOS key): drift once its write failed, otherwise no drift (the row says what was written), then a value that
 * differs: drift, also during a crash escape (a fault, as for the restrictions).
 */
fun deviceValueIndicator(
    status: DeviceValueStatus,
    deviceOwner: Boolean,
    maintenance: Boolean,
    escaped: Boolean,
    ownerUnknown: Boolean = false,
) = when {
    status.state == DeviceValueState.NOT_MANAGED -> Indicator.NOT_MANAGED
    ownerUnknown -> Indicator.UNKNOWN
    !deviceOwner -> Indicator.NO_DEVICE_OWNER
    status.state == DeviceValueState.PERMISSION_MISSING -> Indicator.NOT_APPLICABLE
    status.state == DeviceValueState.SET -> Indicator.OK
    maintenance && !escaped -> Indicator.PAUSED_MAINTENANCE
    status.state == DeviceValueState.UNREADABLE && status.problem == null -> Indicator.UNKNOWN
    else -> Indicator.DRIFT
}

fun deviceValueIndicator(snap: AdminSnapshot, status: DeviceValueStatus): Indicator = deviceValueIndicator(
    status,
    snap.deviceOwner,
    snap.maintenanceRemainingMillis > 0,
    snap.escaped,
    snap.deviceOwnerUnknown,
)

/** A device value row says "the owner could not be checked" in place of its usual detail. */
fun deviceValueOwnerNotChecked(snap: AdminSnapshot, status: DeviceValueStatus): Boolean =
    snap.deviceOwnerUnknown && deviceValueIndicator(snap, status) == Indicator.UNKNOWN

/** Desired: granted. Unknown (null) is not drift. */
fun permissionIndicator(granted: Boolean?): Indicator = when (granted) {
    true -> Indicator.OK
    false -> Indicator.DRIFT
    null -> Indicator.UNKNOWN
}

/** Desired: running. Paused for a call is expected and not drift. */
fun guardIndicator(running: Boolean, pausedForCall: Boolean): Indicator = when {
    !running -> Indicator.DRIFT
    pausedForCall -> Indicator.PAUSED_CALL
    else -> Indicator.OK
}

/** Desired: at least [minimum]. Below it during a call is expected (the guard waits) and not drift. */
fun volumeIndicator(actual: Int, minimum: Int, pausedForCall: Boolean): Indicator = when {
    actual >= minimum -> Indicator.OK
    pausedForCall -> Indicator.PAUSED_CALL
    else -> Indicator.DRIFT
}

/**
 * Desired: the call volume guard holds the floor. Off by configuration is no drift. A failure stays drift until a
 * later correction works, as does giving up in the running call. Below the floor outside a call is no drift: the
 * next call start raises it. Below the floor in a call is drift (the guard corrects it within a moment).
 */
fun callVolumeIndicator(
    enabled: Boolean,
    inCall: Boolean,
    gaveUp: Boolean,
    failed: Boolean,
    volume: Int,
    floor: Int,
): Indicator = when {
    !enabled -> Indicator.NOT_APPLICABLE
    failed || gaveUp -> Indicator.DRIFT
    inCall && volume < floor -> Indicator.DRIFT
    else -> Indicator.OK
}

fun callVolumeIndicator(c: CallVolumeStatus): Indicator =
    callVolumeIndicator(c.enabled, c.inCall, c.gaveUp, c.record.failedCorrection != null, c.volume, c.floor)

private val PACKAGE_ITEM_PREFIXES = listOf("uninstall_blocked:", "user_control_disabled:")

/** The package a policy item is about (`uninstall_blocked:<pkg>`, `user_control_disabled:<pkg>`), else null. */
fun packageOfPolicy(id: String): String? =
    if (PACKAGE_ITEM_PREFIXES.any { id.startsWith(it) }) id.substringAfter(':') else null

/** The parts of the device whose desired state the admin screen compares with the actual one. */
enum class StatusArea { POLICY, PERMISSION, GUARD, VOLUME, SETTINGS, DEVICE_VALUE, UPDATE, REPORT }

/**
 * One compared item. [key] identifies it within its [area]: the policy id, the permission name, [GUARD_KEY], or
 * [VOLUME_RING] / [VOLUME_NOTIFICATION] / [VOLUME_CALL], or the device value's id.
 */
data class StatusEntry(val area: StatusArea, val key: String, val indicator: Indicator)

/** Device status over all areas: [drifting] are the entries with [Indicator.DRIFT], in input order. */
data class StatusSummary(val drifting: List<StatusEntry>) {
    val driftCount: Int get() = drifting.size
}

const val GUARD_KEY = "guard"

/** The installed version is marked faulty (self-update). */
const val UPDATE_FAULTY = "update_faulty"

/**
 * The self-update's row that counts: the installed version itself marked faulty is a deviation (it stays until a newer
 * version replaces it); null otherwise. A faulty version that a newer one replaced is history, not a deviation.
 */
fun updateIndicator(status: UpdateStatus?): Indicator? = if (status?.installedFaulty == true) Indicator.DRIFT else null

/** The per-device settings file could not be read. */
const val SETTINGS_UNREADABLE = "settings_unreadable"

/** The per-device settings file holds single unusable values (replaced by their defaults or clamped). */
const val SETTINGS_PROBLEMS = "settings_problems"
const val GUARD_SETUP = "guard_setup"
const val GUARD_CORRECTION = "guard_correction"
const val VOLUME_RING = "ring"
const val VOLUME_NOTIFICATION = "notification"
const val VOLUME_CALL = "call"

/** Notification policy access ("Do Not Disturb"); not a runtime permission, so the guard status reports it. */
const val DND_ACCESS = "android.permission.ACCESS_NOTIFICATION_POLICY"

/** Notification access of the app button marker's listener; no runtime permission either. */
const val NOTIFICATION_LISTENER_ACCESS = "notification_listener"

/** Only [Indicator.DRIFT] counts. Paused, not applicable, not managed, no Device Owner and unknown do not. */
fun statusSummary(entries: Iterable<StatusEntry>): StatusSummary =
    StatusSummary(entries.filter { it.indicator == Indicator.DRIFT })

/**
 * The policy items shown as rows, each with its indicator. The crash escape reads ACTIVE while escaped; it has its
 * own banner and is no item to keep. Maintenance lifts only the user restrictions; every other item must hold
 * during it, and a crash escape is a fault, not a pause, also while a maintenance window runs.
 */
fun policyRows(snap: AdminSnapshot): List<Pair<PolicyResult, Indicator>> {
    val maintenance = snap.maintenanceRemainingMillis > 0
    return snap.policy.filter { it.id != PolicyIds.CRASH_ESCAPE }.map { item ->
        val missing = packageOfPolicy(item.id)?.let { it in snap.missingPackages } == true
        val paused = maintenance && !snap.escaped && item.id.startsWith(PolicyIds.restriction(""))
        item to policyIndicator(item.state, paused, missing, snap.deviceOwner, item.managed)
    }
}

/**
 * Every compared item of [snap]: an unreadable settings file or one with unusable values, policy rows, permissions
 * including DND access and (when wanted) the notification access of the app button marker, the guard, the volumes
 * including the call volume, the device values, the installed version when it is marked faulty, and the Telegram
 * report target while its switch is on ([telegramStatusEntry]).
 */
fun statusEntries(snap: AdminSnapshot): List<StatusEntry> = buildList {
    // First: while the settings cannot be read, the restrictions below are left as they are, not enforced.
    if (snap.settingsFile.unreadable) {
        add(StatusEntry(StatusArea.SETTINGS, SETTINGS_UNREADABLE, Indicator.DRIFT))
    } else if (snap.settingsFile.problems.isNotEmpty()) {
        // The red "Settings of this phone" row: values that were not as stored.
        add(StatusEntry(StatusArea.SETTINGS, SETTINGS_PROBLEMS, Indicator.DRIFT))
    }
    val rows = policyRows(snap)
    rows.forEach { (item, indicator) -> add(StatusEntry(StatusArea.POLICY, item.id, indicator)) }
    // A permission the Device Owner grants is already a policy row: one missing grant is one drift, not two.
    val enforced = rows.filter { it.second != Indicator.NO_DEVICE_OWNER }.map { it.first.id }.toSet()
    snap.diagnostics?.permissions?.forEach { (name, granted) ->
        if ("permission:$name" !in enforced) add(StatusEntry(StatusArea.PERMISSION, name, permissionIndicator(granted)))
    }
    add(StatusEntry(StatusArea.PERMISSION, DND_ACCESS, permissionIndicator(snap.guard?.policyAccess)))
    snap.notificationListenerAccess?.let {
        add(StatusEntry(StatusArea.PERMISSION, NOTIFICATION_LISTENER_ACCESS, permissionIndicator(it)))
    }
    snap.guard?.let { guard ->
        add(StatusEntry(StatusArea.GUARD, GUARD_KEY, guardIndicator(guard.running, guard.deferredForCall)))
        // Both records stand until the guard starts cleanly or a correction works again: they are current faults.
        if (guard.record.setupFailure != null) add(StatusEntry(StatusArea.GUARD, GUARD_SETUP, Indicator.DRIFT))
        if (guard.record.failedCorrection != null) add(StatusEntry(StatusArea.GUARD, GUARD_CORRECTION, Indicator.DRIFT))
    }
    snap.volumes?.let { v ->
        val pausedForCall = snap.guard?.deferredForCall == true
        add(StatusEntry(StatusArea.VOLUME, VOLUME_RING, volumeIndicator(v.ring, v.ringMinimum, pausedForCall)))
        add(
            StatusEntry(
                StatusArea.VOLUME,
                VOLUME_NOTIFICATION,
                volumeIndicator(v.notification, v.notificationMinimum, pausedForCall),
            ),
        )
    }
    snap.callVolume?.let { add(StatusEntry(StatusArea.VOLUME, VOLUME_CALL, callVolumeIndicator(it))) }
    snap.deviceValues.forEach {
        add(StatusEntry(StatusArea.DEVICE_VALUE, it.value.id, deviceValueIndicator(snap, it)))
    }
    updateIndicator(snap.update)?.let { add(StatusEntry(StatusArea.UPDATE, UPDATE_FAULTY, it)) }
    telegramStatusEntry(snap)?.let { add(it) }
}

/**
 * Whether every input of [statusEntries] whose failed read can drop a deviation was read in [snap]: the owner check,
 * the guard and its notification policy access, the ring, notification and call volumes, the permissions, the Signal
 * marker's notification access while the marker is on, the device values and the self-update's state. False: a
 * deviation missing from [statusSummary] may only be unread. An unreadable settings file counts as read (it is a
 * deviation itself), as does a policy item that could not be read (it shows as drift). A device value that cannot be
 * read for good (a release build and the SOS key) is no failed read either.
 */
fun deviationInputsRead(snap: AdminSnapshot): Boolean = !snap.deviceOwnerUnknown &&
    snap.guard?.policyAccess != null &&
    snap.volumes != null &&
    snap.callVolume != null &&
    snap.diagnostics != null &&
    snap.deviceValues.isNotEmpty() &&
    snap.update != null &&
    (!snap.settings.showSignalMarker || snap.notificationListenerAccess != null)
