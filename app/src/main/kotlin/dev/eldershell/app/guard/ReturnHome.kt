package dev.eldershell.app.guard

/**
 * What [ReturnHomeTracker] asks the caller to do after a new reading of the call state.
 */
sealed interface ReturnHomeStep {
    /** Nothing to do (no call, a call still rings or runs, a call ended that does not count, or a doubt). */
    data object None : ReturnHomeStep

    /** A counted call ended: read the call state again after [millis] and pass it to [ReturnHomeTracker.onState]. */
    data class Wait(val millis: Long) : ReturnHomeStep

    /**
     * The call ended [ReturnHomeTracker.QUIET_MILLIS] ago and no call came back meanwhile: check the conditions
     * ([ReturnHomeDecision.skipReason]) and bring the home screen to the front. [endedAt] is when the end was seen.
     */
    data class Ready(val endedAt: Long) : ReturnHomeStep

    /** The end was seen, but the follow-up came too late (the phone slept): nothing is done any more. */
    data object Stale : ReturnHomeStep

    /**
     * Like [Stale], but the screen went off during the call or its quiet period, so the late follow-up is explained:
     * never start now; remember a deferred return ([ReturnHomeTracker.defer]) if the conditions allow it.
     */
    data class LateEnd(val endedAt: Long) : ReturnHomeStep

    /**
     * The user is present for the first time since the call ended at [endedAt] (keyguard dismissed, or the screen on
     * without a keyguard) and a deferred return was waiting: check all conditions afresh, start or drop it.
     */
    data class Present(val endedAt: Long) : ReturnHomeStep

    /** A deferred return was waiting, but the user came back more than [ReturnHomeTracker.DEFER_MILLIS] later. */
    data object Expired : ReturnHomeStep
}

/**
 * Follows the call state to find the end of a phone call. Each reading is the audio mode (`AudioManager.getMode()`,
 * as `AudioModes`) together with Telecom's "a call exists" (`TelecomManager.isInCall`); either one not known (null)
 * is a doubt, and a doubt forgets everything.
 *
 * A call rings or runs while the mode is not NORMAL or Telecom has a call: Telecom also covers what the audio mode
 * does not show, a ringing call whose ringtone is suppressed, the SIM choice and a dialling outgoing call (Telecom's
 * ongoing states; the brief NEW/CONNECTING phase before dialling is not among them). A call
 * counts once the mode IN_CALL was seen, which Telecom sets for every SIM call (incoming answered, outgoing,
 * emergency). A call that only rang (missed or declined) and VoIP (IN_COMMUNICATION) do not count. Each new call
 * session starts uncounted: when a call comes back during the quiet period, only its own IN_CALL counts.
 *
 * After a counted call everything must stay idle for [quietMillis] before [ReturnHomeStep.Ready]; a reading later
 * than [staleMillis] after the end (the phone slept) gives [ReturnHomeStep.Stale], or [ReturnHomeStep.LateEnd] if
 * the screen went off meanwhile ([onScreenOff]); the same when Telecom let go of the call only after such a sleep,
 * with the end taken as when the audio ended.
 *
 * Deferred return: when the call ended while the screen was off or the keyguard showing, the caller [defer]s the
 * return to the user's next presence ([onUserPresent]). It fires at most once, at the first presence after the end,
 * and only within [deferMillis] of the end; a presence already seen after the end, any new call session, a doubt
 * and [reset] drop it. In memory only. All times are on one clock (`SystemClock.elapsedRealtime`, which counts deep
 * sleep). Pure and single-threaded.
 */
class ReturnHomeTracker(
    private val quietMillis: Long = QUIET_MILLIS,
    private val staleMillis: Long = STALE_MILLIS,
    private val recheckMillis: Long = RECHECK_MILLIS,
    private val deferMillis: Long = DEFER_MILLIS,
) {
    /**
     * LINGER: a counted call's audio ended, Telecom still has a call; re-read until idle or [staleMillis].
     * DEFERRED: a counted call ended, the return waits for the user's presence.
     */
    private enum class State { IDLE, IN_CALL, LINGER, ENDING, DEFERRED }

    private var state = State.IDLE
    private var counted = false
    private var endedAt = 0L
    private var lingerSince = 0L

    /** The screen went off since this call session started. */
    private var screenOffSeen = false

    /** The last presence of the user ([onUserPresent]); kept across [reset], only compared with a later end. */
    private var lastPresentAt: Long? = null

    /** True while a call rings or runs, its end is not yet past the quiet period, or a deferred return waits. */
    val busy: Boolean get() = state != State.IDLE

    /** When the call ended whose return waits for the user's presence; null if none. */
    val deferredEndedAt: Long? get() = if (state == State.DEFERRED) endedAt else null

    /**
     * [mode] the audio mode, [telecomInCall] whether Telecom has a call; null for either means it could not be
     * read, which resets the tracker.
     */
    fun onState(mode: Int?, telecomInCall: Boolean?, now: Long): ReturnHomeStep {
        if (mode == null || telecomInCall == null) {
            reset()
            return ReturnHomeStep.None
        }
        if (mode != AudioModes.NORMAL) {
            // A call that comes back after the audio ended is a new session: the earlier call's count is gone, and so
            // is a deferred return (a counted new call gets its own when it ends).
            if (state == State.ENDING || state == State.LINGER || state == State.DEFERRED) newSession()
            if (mode == AudioModes.IN_CALL) counted = true
            state = State.IN_CALL
            return ReturnHomeStep.None
        }
        if (telecomInCall) {
            return when (state) {
                // A call without call audio (ringing silently, choosing a SIM): never counted.
                State.IDLE -> {
                    state = State.IN_CALL
                    ReturnHomeStep.None
                }
                State.IN_CALL -> if (counted) {
                    // The audio ended before Telecom let go of the call: read again shortly, but not for long.
                    state = State.LINGER
                    lingerSince = now
                    ReturnHomeStep.Wait(recheckMillis)
                } else {
                    ReturnHomeStep.None
                }
                State.LINGER -> {
                    val since = now - lingerSince
                    if (since < 0 || since > staleMillis) {
                        reset()
                        ReturnHomeStep.None
                    } else {
                        ReturnHomeStep.Wait(recheckMillis)
                    }
                }
                // A new call during the quiet period or while a return is deferred, still without audio: a new
                // session.
                State.ENDING, State.DEFERRED -> {
                    newSession()
                    state = State.IN_CALL
                    ReturnHomeStep.None
                }
            }
        }
        return when (state) {
            State.IDLE -> ReturnHomeStep.None
            State.IN_CALL -> if (counted) {
                state = State.ENDING
                endedAt = now
                ReturnHomeStep.Wait(quietMillis)
            } else {
                reset()
                ReturnHomeStep.None
            }
            State.LINGER -> {
                val since = now - lingerSince
                if (since < 0 || since > staleMillis) {
                    // As in ENDING: a phone that slept after the screen went off explains the late follow-up. The
                    // end is taken as when the audio ended.
                    val late = since >= 0 && screenOffSeen && since <= deferMillis
                    val ended = lingerSince
                    reset()
                    if (late) ReturnHomeStep.LateEnd(ended) else ReturnHomeStep.Stale
                } else {
                    state = State.ENDING
                    endedAt = now
                    ReturnHomeStep.Wait(quietMillis)
                }
            }
            State.ENDING -> {
                val since = now - endedAt
                val ended = endedAt
                when {
                    // Cannot happen on a monotonic clock; a doubt all the same.
                    since < 0 -> {
                        reset()
                        ReturnHomeStep.None
                    }
                    since < quietMillis -> ReturnHomeStep.Wait(quietMillis - since)
                    since > staleMillis -> {
                        val late = screenOffSeen && since <= deferMillis
                        reset()
                        if (late) ReturnHomeStep.LateEnd(ended) else ReturnHomeStep.Stale
                    }
                    else -> {
                        reset()
                        ReturnHomeStep.Ready(ended)
                    }
                }
            }
            State.DEFERRED -> {
                val since = now - endedAt
                if (since < 0 || since > deferMillis) reset()
                ReturnHomeStep.None
            }
        }
    }

    /** The screen went off: remembered for the running call session, which is no longer forgotten for it. */
    fun onScreenOff() {
        if (state == State.IN_CALL || state == State.LINGER || state == State.ENDING) screenOffSeen = true
    }

    /**
     * The screen came on. While the call still runs this takes back an earlier [onScreenOff]: the call ends with the
     * screen on, so a late follow-up is not explained by it. The same in LINGER while Telecom's follow-ups are still
     * on time. After the end (quiet period), and in a LINGER whose follow-up is already overdue (the phone slept), it
     * stays: waking to the lock screen does not undo the sleep that delays the follow-up.
     */
    fun onScreenOn(now: Long) {
        val lingerOnTime = state == State.LINGER && now - lingerSince in 0..staleMillis
        if (state == State.IN_CALL || lingerOnTime) screenOffSeen = false
    }

    /**
     * After [ReturnHomeStep.Ready] (screen off or keyguard showing) or [ReturnHomeStep.LateEnd]: wait for the user's
     * presence. False, and nothing waits, if the user was already present since the end (that presence was the one
     * chance), the end is too old, or a new call session started meanwhile.
     */
    fun defer(endedAt: Long, now: Long): Boolean {
        if (state != State.IDLE) return false
        val since = now - endedAt
        if (since < 0 || since > deferMillis) return false
        val present = lastPresentAt
        if (present != null && present >= endedAt) return false
        state = State.DEFERRED
        this.endedAt = endedAt
        return true
    }

    /**
     * The user is present (`ACTION_USER_PRESENT`: the keyguard was dismissed, or on a phone without a lock screen the
     * screen came on). Only the first presence after a call's end can act, in every state. It consumes a deferred
     * return ([ReturnHomeStep.Present] or [ReturnHomeStep.Expired]). It also stands in for a follow-up that the
     * sleeping phone delayed: the first presence after the quiet period of an end that is still waiting gives
     * [ReturnHomeStep.Present] at once. A presence within the quiet period gives nothing; the follow-up decides, and
     * no later presence can act for that end.
     */
    fun onUserPresent(now: Long): ReturnHomeStep {
        // In LINGER the end is when the audio ended.
        val end = if (state == State.LINGER) lingerSince else endedAt
        val alreadyPresent = lastPresentAt.let { it != null && it >= end }
        lastPresentAt = now
        val since = now - end
        // In ENDING a presence past the follow-up's limit only counts if the sleeping phone explains the delay. In
        // LINGER (Telecom still had the call at the last reading) only such a delayed follow-up counts; the call
        // state is read again before anything starts.
        val waiting = state == State.DEFERRED ||
            (
                state == State.ENDING && !alreadyPresent && since >= quietMillis &&
                    (since <= staleMillis || screenOffSeen)
                ) ||
            (state == State.LINGER && !alreadyPresent && since > staleMillis && screenOffSeen)
        if (!waiting) return ReturnHomeStep.None
        val ended = end
        reset()
        return if (since < 0 || since > deferMillis) ReturnHomeStep.Expired else ReturnHomeStep.Present(ended)
    }

    private fun newSession() {
        counted = false
        screenOffSeen = false
        endedAt = 0L
    }

    /** Forget the call and a deferred return: ElderShell was used, the admin area opened, or a reading failed. */
    fun reset() {
        state = State.IDLE
        counted = false
        endedAt = 0L
        lingerSince = 0L
        screenOffSeen = false
    }

    companion object {
        /** Long enough for a waiting call or a hand-over between calls, and for the "call ended" screen. */
        const val QUIET_MILLIS = 2_500L

        /** A few seconds after the quiet period: a follow-up that comes later (after deep sleep) does nothing. */
        const val STALE_MILLIS = QUIET_MILLIS + 3_000L

        /** How often Telecom is asked again while it still has a call whose audio has ended. */
        const val RECHECK_MILLIS = 500L

        /** How long after the call's end a deferred return may still fire at the user's next presence. */
        const val DEFER_MILLIS = 10 * 60_000L

        /**
         * For the admin area: whole minutes since the call whose return waits ([deferredEndedAt]) ended; null if
         * none waits ([endedAt] 0) or it can no longer fire.
         */
        fun deferredMinutes(endedAt: Long, now: Long, deferMillis: Long = DEFER_MILLIS): Long? {
            if (endedAt <= 0L) return null
            val since = now - endedAt
            return if (since < 0 || since > deferMillis) null else since / 60_000L
        }
    }
}

/** Why the home screen is not brought to the front after a call. The [id] goes to the log. */
enum class ReturnHomeSkip(val id: String) {
    SETTINGS_NOT_LOADED("settings_not_loaded"),
    SETTING_OFF("setting_off"),
    ADMIN_OPEN("admin_open"),
    ALREADY_HOME("already_home"),
    USER_ACTED("user_acted"),
    CRASH_ESCAPE("crash_escape"),
    MAINTENANCE("maintenance"),
    NOT_DEVICE_OWNER("not_device_owner"),
    NOT_HOME("not_home"),
    CALL_ACTIVE("call_active"),
    CALL_STATE_UNKNOWN("call_state_unknown"),
    SCREEN_OFF("screen_off"),
    LOCKED("locked"),
    USER_LOCKED("user_locked"),
    EMERGENCY_CALLBACK("emergency_callback"),
}

/**
 * The conditions, read only when the decision gets to them: the in-memory ones are asked first, the system queries
 * (Binder calls on the main thread) only if nothing cheaper already said no. Implementations never throw; what they
 * cannot read they answer with the value that stops the start.
 */
interface ReturnHomeConditions {
    /** The per-device setting from the cache; null while the settings are not loaded (or unreadable). */
    fun enabled(): Boolean?

    /** The PIN pad, the admin area, "Manage apps" or a file picker started from it is open. */
    fun adminOpen(): Boolean

    /** HomeActivity is resumed already. */
    fun homeInFront(): Boolean

    /** When ElderShell last started something itself (call, app, picker), on the tracker's clock; null if never. */
    fun lastOwnActionAt(): Long?

    fun crashEscape(): Boolean

    /** A maintenance window runs: the caregiver works on the phone. */
    fun maintenance(): Boolean

    /** The background activity start relies on the Device Owner exemption. */
    fun deviceOwner(): Boolean

    /** ElderShell is the resolved HOME app. */
    fun homeIsOurs(): Boolean

    /** The audio mode is not NORMAL or Telecom has a call; null if either cannot be read. */
    fun callActive(): Boolean?

    /** The screen is on. */
    fun interactive(): Boolean

    /** The keyguard is showing (also while the emergency dialer is open over it). */
    fun keyguardLocked(): Boolean

    /** The user's storage is unlocked (HomeActivity is not direct-boot aware). */
    fun userUnlocked(): Boolean

    /** Emergency callback mode; null if it cannot be read (no reason on its own). */
    fun emergencyCallback(): Boolean?
}

object ReturnHomeDecision {
    /**
     * Null if the home screen may be brought to the front after a call that ended at [endedAt], otherwise the first
     * reason against it. Every doubt is a reason against: a missed return is harmless, a home screen over a ringing
     * call, a connecting call, the emergency dialer or the caregiver's work is not. Cheap checks come first; the
     * user's presence (screen on, keyguard gone) comes last, so [SCREEN_OFF][ReturnHomeSkip.SCREEN_OFF] or
     * [LOCKED][ReturnHomeSkip.LOCKED] means every other condition allows the start ([deferrable]).
     */
    fun skipReason(c: ReturnHomeConditions, endedAt: Long): ReturnHomeSkip? {
        val enabled = c.enabled() ?: return ReturnHomeSkip.SETTINGS_NOT_LOADED
        if (!enabled) return ReturnHomeSkip.SETTING_OFF
        if (c.adminOpen()) return ReturnHomeSkip.ADMIN_OPEN
        if (c.homeInFront()) return ReturnHomeSkip.ALREADY_HOME
        val acted = c.lastOwnActionAt()
        if (acted != null && acted >= endedAt) return ReturnHomeSkip.USER_ACTED
        if (c.crashEscape()) return ReturnHomeSkip.CRASH_ESCAPE
        if (c.maintenance()) return ReturnHomeSkip.MAINTENANCE
        if (!c.deviceOwner()) return ReturnHomeSkip.NOT_DEVICE_OWNER
        if (!c.homeIsOurs()) return ReturnHomeSkip.NOT_HOME
        when (c.callActive()) {
            null -> return ReturnHomeSkip.CALL_STATE_UNKNOWN
            true -> return ReturnHomeSkip.CALL_ACTIVE
            false -> Unit
        }
        if (!c.userUnlocked()) return ReturnHomeSkip.USER_LOCKED
        if (c.emergencyCallback() == true) return ReturnHomeSkip.EMERGENCY_CALLBACK
        if (!c.interactive()) return ReturnHomeSkip.SCREEN_OFF
        if (c.keyguardLocked()) return ReturnHomeSkip.LOCKED
        return null
    }

    /**
     * The only reason against the start is that the user is not present (screen off, keyguard showing): the return
     * may wait for the next presence. Needs [skipReason]'s order, which checks presence last.
     */
    fun deferrable(skip: ReturnHomeSkip?): Boolean = skip == ReturnHomeSkip.SCREEN_OFF || skip == ReturnHomeSkip.LOCKED
}

/** Whether the feature can work on this phone right now, for the admin area's diagnostics. */
enum class ReturnHomeAvailability {
    ACTIVE,
    SETTING_OFF,
    NOT_DEVICE_OWNER,
    GUARD_NOT_RUNNING,

    /** The volume guard runs but could not register for audio mode changes: no call ends are seen. */
    NO_MODE_LISTENER,

    /** READ_PHONE_STATE is not granted: Telecom's call state cannot be read, so nothing is ever done. */
    NO_PHONE_STATE,
    ;

    companion object {
        fun of(
            enabled: Boolean,
            deviceOwner: Boolean,
            guardRunning: Boolean,
            modeListener: Boolean,
            phoneState: Boolean,
        ): ReturnHomeAvailability = when {
            !enabled -> SETTING_OFF
            !deviceOwner -> NOT_DEVICE_OWNER
            !guardRunning -> GUARD_NOT_RUNNING
            !modeListener -> NO_MODE_LISTENER
            !phoneState -> NO_PHONE_STATE
            else -> ACTIVE
        }
    }
}
