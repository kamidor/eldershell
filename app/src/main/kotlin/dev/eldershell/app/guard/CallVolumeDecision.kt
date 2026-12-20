package dev.eldershell.app.guard

/** Audio modes as `AudioManager.MODE_*`; only the values the call volume guard looks at. */
object AudioModes {
    const val NORMAL = 0
    const val RINGTONE = 1
    const val IN_CALL = 2
    const val IN_COMMUNICATION = 3

    /** A call with a voice path: a phone call (IN_CALL) or VoIP such as Signal (IN_COMMUNICATION). */
    fun isVoiceCall(mode: Int) = mode == IN_CALL || mode == IN_COMMUNICATION
}

/** `STREAM_VOICE_CALL` as read on the output device in use. Indices as `AudioManager` reports them. */
data class CallVolumeReading(val mode: Int, val volume: Int, val min: Int, val max: Int)

enum class CallVolumeReason(val id: String) {
    /** Stage 1: once per call, raise to the target. */
    START("call_start"),

    /** Stage 2: during the call, raise back to the floor. */
    FLOOR("call_floor"),
}

sealed interface CallVolumeStep {
    data object None : CallVolumeStep

    /** Set `STREAM_VOICE_CALL` to [to], which is above the current volume. */
    data class Raise(val to: Int, val reason: CallVolumeReason) : CallVolumeStep

    /**
     * Nothing now, check again in [millis]: too many corrections in a short time (a held key, or another app
     * resetting the volume), or [retry] after a set that did not stick.
     */
    data class Wait(val millis: Long, val retry: Boolean = false) : CallVolumeStep

    /** Corrections keep coming back (another app resets the volume): stop for the rest of this call. */
    data object GiveUp : CallVolumeStep
}

enum class CallVolumeOutcome { APPLIED, FAILED, GAVE_UP }

/** The per-device call volume settings the guard follows. */
data class CallVolumeSetting(val enabled: Boolean, val targetPercent: Int, val floorPercent: Int) {
    companion object {
        fun of(settings: dev.eldershell.app.settings.DeviceSettings) = CallVolumeSetting(
            settings.protectCallVolume,
            settings.callVolumeTargetPercent,
            settings.callVolumeFloorPercent,
        )
    }
}

object CallVolumeDecision {
    /**
     * Index for [percent] of the range [min]..[max], rounded up with the same helper as the ring volume
     * ([VolumeDecision.minimumIndex]). 0 means "no requirement" (percent 0 or an unusable range).
     */
    fun indexFor(percent: Int, min: Int, max: Int): Int {
        if (percent <= 0 || max <= 0 || max <= min) return 0
        val low = min.coerceAtLeast(0)
        return (low + VolumeDecision.minimumIndex(percent, max - low)).coerceIn(low, max)
    }

    /** Target index, never below the floor: a target below the floor would undo stage 2 at the next call start. */
    fun targetIndex(targetPercent: Int, floorPercent: Int, min: Int, max: Int): Int =
        maxOf(indexFor(targetPercent, min, max), indexFor(floorPercent, min, max))
}

/**
 * Per-call state of the call volume guard. Never lowers a volume: every [CallVolumeStep.Raise] goes above the
 * current reading. Stage 1 raises to the target once per call (until the volume has reached it once); stage 2 keeps
 * the floor for the rest of the call. A call is mode IN_CALL or IN_COMMUNICATION; a switch between the two is the
 * same call, any other mode ends it and resets everything.
 *
 * Two kinds of fight are stopped for the rest of the call: a set that does not stick on re-read ([maxFailures] in
 * a row; a later reading that meets the requirement shows that the set took effect after all and ends the row),
 * and a set that sticks but is undone shortly after. For the latter, more than [maxCorrections] corrections
 * within [windowMillis] first only pause the guard for one window ([CallVolumeStep.Wait]): a held volume-down key
 * can cause that, and the floor must come back once the key is released. Only the [maxPauses]th pause in one call
 * gives up. After a set that did not stick, the next try waits [retryMillis], however often the triggers come.
 */
class CallVolumeTracker(
    private val maxFailures: Int = 3,
    private val maxCorrections: Int = 8,
    private val windowMillis: Long = 10_000,
    private val maxPauses: Int = 3,
    private val retryMillis: Long = 1_000,
) {
    var inCall = false
        private set
    var gaveUp = false
        private set

    /**
     * True right after the [decide] that ended a call which ran cleanly: the protection was on throughout, the volume
     * was at the target at least once, no correction failed at the end and the guard did not give up. Not for a call
     * whose state ended because the protection was switched off.
     */
    var endedCleanly = false
        private set
    private var reachedTarget = false
    private var startPending = false
    private var failures = 0
    private var pauses = 0
    private var pausedUntil: Long? = null
    private var retryAfter: Long? = null
    private var lastNow = 0L
    private var limiter = CorrectionLimiter(maxCorrections, windowMillis)

    /**
     * [setting] is read fresh for every check, so a change in the admin area applies to the running call. Null (the
     * settings are not loaded yet) does nothing and keeps the call's state; switched off ends the call's state.
     */
    fun decide(reading: CallVolumeReading, now: Long, setting: CallVolumeSetting?): CallVolumeStep {
        lastNow = now
        endedCleanly = false
        if (setting == null) return CallVolumeStep.None
        if (!setting.enabled || !AudioModes.isVoiceCall(reading.mode)) {
            endedCleanly = inCall && setting.enabled && reachedTarget && !gaveUp && failures == 0
            reset()
            return CallVolumeStep.None
        }
        val targetPercent = setting.targetPercent
        val floorPercent = setting.floorPercent
        if (!inCall) {
            inCall = true
            startPending = true
        }
        if (gaveUp) return CallVolumeStep.None
        val target = CallVolumeDecision.targetIndex(targetPercent, floorPercent, reading.min, reading.max)
        val floor = CallVolumeDecision.indexFor(floorPercent, reading.min, reading.max)
        // Target 0 is an unusable range (the floor is never 0 %): no level was verified there.
        if (target > 0 && reading.volume >= target) reachedTarget = true
        val step = when {
            startPending && reading.volume < target -> CallVolumeStep.Raise(target, CallVolumeReason.START)
            reading.volume < floor -> CallVolumeStep.Raise(floor, CallVolumeReason.FLOOR)
            else -> null
        }
        if (step == null) {
            startPending = false
            // The volume meets the requirement: a set that read back too early took effect after all.
            failures = 0
            retryAfter = null
            return CallVolumeStep.None
        }
        retryAfter?.let { until ->
            if (now in 0 until until) return CallVolumeStep.Wait(until - now, retry = true)
            retryAfter = null
        }
        pausedUntil?.let { until ->
            if (now in 0 until until) return CallVolumeStep.Wait(until - now)
            pausedUntil = null
            limiter = CorrectionLimiter(maxCorrections, windowMillis)
        }
        if (!limiter.tryAcquire(now)) {
            pauses++
            if (pauses >= maxPauses) {
                gaveUp = true
                return CallVolumeStep.GiveUp
            }
            pausedUntil = now + windowMillis
            return CallVolumeStep.Wait(windowMillis)
        }
        return step
    }

    /** [after]: the volume read back right after the set, which followed the last [decide]. */
    fun report(raise: CallVolumeStep.Raise, after: Int): CallVolumeOutcome {
        if (after >= raise.to) {
            failures = 0
            retryAfter = null
            if (raise.reason == CallVolumeReason.START) {
                startPending = false
                reachedTarget = true
            }
            return CallVolumeOutcome.APPLIED
        }
        failures++
        if (failures >= maxFailures) {
            gaveUp = true
            return CallVolumeOutcome.GAVE_UP
        }
        retryAfter = lastNow + retryMillis
        return CallVolumeOutcome.FAILED
    }

    private fun reset() {
        inCall = false
        gaveUp = false
        reachedTarget = false
        startPending = false
        failures = 0
        pauses = 0
        pausedUntil = null
        retryAfter = null
        limiter = CorrectionLimiter(maxCorrections, windowMillis)
    }
}
