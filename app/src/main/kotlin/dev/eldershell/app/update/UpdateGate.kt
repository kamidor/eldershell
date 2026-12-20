package dev.eldershell.app.update

import dev.eldershell.app.Config

/** The per-device night window in local hours; [contains] wraps midnight when [endHour] is before [startHour]. */
data class NightWindow(val startHour: Int, val endHour: Int) {
    fun contains(minuteOfDay: Int): Boolean {
        val start = startHour * 60
        val end = endHour * 60
        return if (start < end) minuteOfDay in start until end else minuteOfDay >= start || minuteOfDay < end
    }
}

/** What the install conditions are read from; null where it could not be read (which blocks). */
data class GateInputs(
    val deviceOwner: Boolean?,
    /** The crash-loop escape is active: not a blocker (see [UpdateGate]), read so the rule is explicit. */
    val escaped: Boolean?,
    val maintenance: Boolean?,
    val userUnlocked: Boolean?,
    val callActive: Boolean?,
    /** Minutes without a call seen, as far as this process can tell (see [CallQuiet]); null: unknown. */
    val minutesSinceCall: Long?,
    /** A call was seen since this process watches calls; false: none, the quiet time counts from the start. */
    val callSeen: Boolean = true,
    val freeBytes: Long?,
    val batteryPercent: Int?,
    val charging: Boolean?,
    val minutesSinceBoot: Long?,
    val localMinuteOfDay: Int?,
    val window: NightWindow,
    val screenOn: Boolean?,
    /** "Remove Device Owner" is under way (`policy.DeviceOwnerRelease`): blocks like a missing Device Owner. */
    val releasingDeviceOwner: Boolean? = false,
)

/**
 * Whether an install may start now. Pure; returns null if it may, else the first blocking reason id (shown in the
 * admin area). Always: Device Owner, no maintenance mode, the user unlocked since boot, no call
 * and none ended within [Config.UPDATE_CALL_QUIET_MINUTES], free space for three times the APK plus a reserve (two
 * times once the downloaded candidate takes its own share, [downloaded]), battery at
 * least [Config.UPDATE_BATTERY_MIN_PERCENT] (or [Config.UPDATE_BATTERY_MIN_UNPLUGGED_PERCENT] without charger).
 * Automatic installs also need: [Config.UPDATE_BOOT_DELAY_MINUTES] since boot, the night window, the charger and the
 * screen off. "Update now" ([manual]) skips only these last four: a person is holding the phone. While "Remove Device
 * Owner" is under way the app counts as no Device Owner. [staged]: the APK is staged in the install session, right
 * before the commit: the storage rule is left out (the staged copy took its own share), everything else holds.
 *
 * The crash-loop escape does not block: an update is the way out of a crashing version. What may be installed is
 * decided by the selection (strictly higher than the installed version, never a version marked bad, which the escape
 * does to a version on probation, and never one given up) and the verifier, not here.
 */
object UpdateGate {
    const val RESERVE_BYTES = 50L * 1024 * 1024

    /** No call seen, but calls have been watched for less than the quiet time (the process started recently). */
    const val CALL_UNKNOWN = "call_unknown"

    /**
     * The call rule alone (also the escape's automatic end and the last look before a commit): a call going on
     * (`call_active`), one ended within the quiet time (`call_recent`), or calls watched for less than the quiet time
     * without one seen ([CALL_UNKNOWN]); null if quiet.
     */
    fun callProblem(i: GateInputs): String? = when {
        i.callActive != false -> "call_active"
        (i.minutesSinceCall ?: -1) < Config.UPDATE_CALL_QUIET_MINUTES ->
            if (i.minutesSinceCall != null && !i.callSeen) CALL_UNKNOWN else "call_recent"
        else -> null
    }

    fun evaluate(
        i: GateInputs,
        apkSize: Long,
        manual: Boolean,
        downloaded: Boolean = false,
        staged: Boolean = false,
    ): String? = when {
        i.deviceOwner != true || i.releasingDeviceOwner != false -> "not_device_owner"
        i.maintenance != false -> "maintenance"
        i.userUnlocked != true -> "locked"
        callProblem(i) != null -> callProblem(i)
        !staged && (i.freeBytes ?: -1) < (if (downloaded) 2 else 3) * apkSize + RESERVE_BYTES -> "storage_low"
        i.batteryPercent == null || i.charging == null -> "battery_unknown"
        i.batteryPercent <
            if (i.charging) Config.UPDATE_BATTERY_MIN_PERCENT else Config.UPDATE_BATTERY_MIN_UNPLUGGED_PERCENT ->
            "battery_low"
        manual -> null
        (i.minutesSinceBoot ?: -1) < Config.UPDATE_BOOT_DELAY_MINUTES -> "boot_delay"
        i.localMinuteOfDay == null || !i.window.contains(i.localMinuteOfDay) -> "outside_window"
        i.charging != true -> "not_charging"
        i.screenOn != false -> "screen_on"
        else -> null
    }
}

/**
 * When this process last saw a call end, fed by the process-wide mode listener ([CallQuietObserver], registered at
 * process start; audio mode not normal: a phone or VoIP call); the updater's quiet period after a call. While the mode is not normal a call is going on (0 minutes);
 * the quiet time counts from its end, whatever the call's length. Only known while the listener is registered:
 * without it [minutesSinceCall] is null. In memory: a new process knows nothing about calls before it started, so the
 * quiet time counts from the listener's registration at the earliest.
 */
object CallQuiet {
    private const val NORMAL = 0 // AudioManager.MODE_NORMAL

    private val lock = Any()
    private var listeningSince = 0L
    private var inCall = false
    private var lastCall = 0L
    private var reports = 0L

    /** How many mode changes the listener reported so far; see [listening]. */
    fun reports(): Long = synchronized(lock) { reports }

    /**
     * The mode listener was registered; [mode] is the mode read right after that (null if unreadable). [reportsBefore]
     * is [reports] from before the registration: if the listener reported a change since, that report is at least as
     * new as [mode] (a call that started or ended between the read and now), so [mode] is not applied over it.
     */
    fun listening(mode: Int?, now: Long, reportsBefore: Long? = null) = synchronized(lock) {
        listeningSince = now.coerceAtLeast(1)
        if (reportsBefore == null || reports == reportsBefore) {
            inCall = false
            noteModeLocked(mode, now)
        }
    }

    fun stopped() = synchronized(lock) {
        listeningSince = 0
        inCall = false
    }

    /** The audio mode changed to [mode]; null (unreadable) counts as a call. */
    fun noteMode(mode: Int?, now: Long) = synchronized(lock) {
        reports++
        noteModeLocked(mode, now)
    }

    private fun noteModeLocked(mode: Int?, now: Long) {
        if (mode != NORMAL) {
            inCall = true
            lastCall = now
        } else if (inCall) {
            // The call ended now: the quiet time starts here.
            inCall = false
            lastCall = now
        }
    }

    /** The updater saw a call itself (Telecom or a SIM not idle): it lasts at least until now. */
    fun noteCall(now: Long) = synchronized(lock) {
        lastCall = maxOf(lastCall, now)
    }

    /** Whether a call was seen since the listener was registered (a call going on at that moment counts). */
    fun callSeen(): Boolean = synchronized(lock) { listeningSince > 0 && (inCall || lastCall >= listeningSince) }

    fun minutesSinceCall(now: Long): Long? = synchronized(lock) {
        val since = listeningSince.takeIf { it > 0 } ?: return null
        if (inCall) return 0L
        (now - maxOf(since, lastCall)).coerceAtLeast(0) / 60_000
    }

    internal fun resetForTest() = synchronized(lock) {
        listeningSince = 0
        inCall = false
        lastCall = 0
        reports = 0
    }
}
