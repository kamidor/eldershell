package dev.eldershell.app.guard

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import dev.eldershell.app.policy.BootClock
import dev.eldershell.app.policy.DeviceProtectedStore
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.SafeClock
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.policy.SystemBootClock
import dev.eldershell.app.settings.settingsForCaller
import java.util.concurrent.Executor

/**
 * Persistent record of the call volume guard, for the admin screen. Kept apart from [GuardRecord]: the ring check
 * after the call clears that record's failure, and a failed call volume correction must stay visible until a later
 * one works or a later call runs cleanly ([recordCleanCall]). A failure is recorded only once the guard gave up for
 * the call ([recordOutcome]); a set that is retried is not one. Never throws.
 */
class CallVolumeRecord(store: KeyValueStore, clock: BootClock) {
    private val store = SafeStore(store)
    private val clock = SafeClock(clock)

    data class Snapshot(
        /** [CallVolumeReason.id] of the last correction that worked. */
        val lastCorrection: String?,
        val lastCorrectionAgoMillis: Long?,
        /** E.g. `call_floor`, `call_floor:SecurityException`, `call:unstable`; null once a later correction worked. */
        val failedCorrection: String?,
        val failedCorrectionAgoMillis: Long?,
    )

    fun recordApplied(id: String) {
        store.putAll(mapOf(LAST to id, LAST_AT to clock.elapsedRealtime(), LAST_BOOT to currentBoot()))
        if (store.getString(FAILED) != null) store.remove(FAILED, FAILED_AT, FAILED_BOOT)
    }

    /** The outcome of one raise: applied clears a failure, only [CallVolumeOutcome.GAVE_UP] records one. */
    fun recordOutcome(outcome: CallVolumeOutcome, id: String, error: Throwable?) {
        when (outcome) {
            CallVolumeOutcome.APPLIED -> recordApplied(id)
            // Retried after RETRY_MILLIS: not a failure yet.
            CallVolumeOutcome.FAILED -> Unit
            CallVolumeOutcome.GAVE_UP -> recordFailed(id + (error?.let { ":${it.javaClass.simpleName}" } ?: ""))
        }
    }

    /** A call ended that ran cleanly ([CallVolumeTracker.endedCleanly]): an earlier failure no longer applies. */
    fun recordCleanCall() {
        if (store.getString(FAILED) != null) store.remove(FAILED, FAILED_AT, FAILED_BOOT)
    }

    fun recordFailed(what: String) {
        // The same failure again: keep its first time, unless that was in an earlier boot.
        if (store.getString(FAILED) == what && store.getLong(FAILED_BOOT) == currentBoot()) return
        dev.eldershell.app.diag.Events.callVolumeFailed(what)
        store.putAll(mapOf(FAILED to what, FAILED_AT to clock.elapsedRealtime(), FAILED_BOOT to currentBoot()))
    }

    fun snapshot(): Snapshot {
        val now = clock.elapsedRealtime()
        val boot = clock.bootCount()
        return Snapshot(
            lastCorrection = store.getString(LAST),
            lastCorrectionAgoMillis = elapsedSince(store.getLong(LAST_AT), store.getLong(LAST_BOOT), now, boot),
            failedCorrection = store.getString(FAILED),
            failedCorrectionAgoMillis = elapsedSince(store.getLong(FAILED_AT), store.getLong(FAILED_BOOT), now, boot),
        )
    }

    private fun currentBoot(): Long = clock.bootCount()?.toLong() ?: -1

    private companion object {
        const val LAST = "call_volume_last_correction"
        const val LAST_AT = "call_volume_last_correction_elapsed"
        const val LAST_BOOT = "call_volume_last_correction_boot"
        const val FAILED = "call_volume_failed_correction"
        const val FAILED_AT = "call_volume_failed_correction_elapsed"
        const val FAILED_BOOT = "call_volume_failed_correction_boot"
    }
}

fun callVolumeRecord(context: Context) = CallVolumeRecord(DeviceProtectedStore(context), SystemBootClock(context))

/**
 * Executes [CallVolumeTracker] for [VolumeGuardService]: reads `STREAM_VOICE_CALL` on whatever output device is in
 * use, raises it, reads it back and records the outcome. Runs on the main thread from every guard check (volume
 * broadcast of any stream, audio mode change, communication device change, 30 s tick). [recheck] asks the service
 * for one more check after the given delay (after a pause or a failed set, when no event may follow). Never throws.
 */
class CallVolumeGuard(context: Context, private val recheck: (Long) -> Unit) {
    private val record by lazy { callVolumeRecord(context) }

    // As given: the service constructs this before its base context is attached.
    private val context = context
    private val tracker = CallVolumeTracker(retryMillis = RETRY_MILLIS)
    private var waitLogged = false
    private var deviceListener: AudioManager.OnCommunicationDeviceChangedListener? = null

    fun check(am: AudioManager, now: Long) {
        try {
            val mode = am.mode
            // The per-device setting, from the cache on the main thread; null before the preload (nothing is done).
            val setting = settingsForCaller(context)?.let(CallVolumeSetting::of)
            val reading = if (setting?.enabled == true && AudioModes.isVoiceCall(mode)) {
                CallVolumeReading(
                    mode,
                    am.getStreamVolume(STREAM),
                    am.getStreamMinVolume(STREAM),
                    am.getStreamMaxVolume(STREAM),
                )
            } else {
                CallVolumeReading(mode, 0, 0, 0)
            }
            val wasInCall = tracker.inCall
            val step = tracker.decide(reading, now, setting)
            if (tracker.endedCleanly) record.recordCleanCall()
            if (tracker.inCall != wasInCall) {
                Log.i(
                    GUARD_TAG,
                    "call volume: call ${if (tracker.inCall) "started" else "ended"} mode=$mode volume=${reading.volume}/${reading.max}",
                )
            }
            when (step) {
                CallVolumeStep.None -> Unit
                is CallVolumeStep.Wait -> {
                    if (!step.retry) {
                        if (!waitLogged) {
                            Log.w(
                                GUARD_TAG,
                                "call volume: many corrections, pausing ${step.millis} ms at ${reading.volume}/${reading.max}",
                            )
                        }
                        waitLogged = true
                    }
                    recheck(step.millis + 100)
                }
                CallVolumeStep.GiveUp -> {
                    Log.w(
                        GUARD_TAG,
                        "call volume: corrections do not hold, giving up for this call at ${reading.volume}/${reading.max}",
                    )
                    record.recordFailed("call:unstable")
                }
                is CallVolumeStep.Raise -> raise(am, step, reading)
            }
            if (step !is CallVolumeStep.Wait || step.retry) waitLogged = false
            inCall = tracker.inCall
            gaveUpThisCall = tracker.gaveUp
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "call volume check failed", t)
        }
    }

    private fun raise(am: AudioManager, step: CallVolumeStep.Raise, reading: CallVolumeReading) {
        var error: Throwable? = null
        try {
            am.setStreamVolume(STREAM, step.to, 0)
        } catch (t: Throwable) {
            error = t
        }
        val after = try {
            am.getStreamVolume(STREAM)
        } catch (t: Throwable) {
            -1
        }
        val outcome = tracker.report(step, after)
        // Full error text kept: setStreamVolume takes only ints, so it names no contact, number, Uri or path.
        Log.i(
            GUARD_TAG,
            "call volume: ${step.reason.id} ${reading.volume} -> ${step.to}/${reading.max} read back $after: $outcome" +
                (error?.let { " error=$it" } ?: ""),
        )
        record.recordOutcome(outcome, step.reason.id, error)
        // Just after the tracker's retry deadline.
        if (outcome == CallVolumeOutcome.FAILED) recheck(RETRY_MILLIS + 100)
    }

    /**
     * A switch between earpiece, speaker, headset and Bluetooth changes which per-device volume applies, often
     * without a volume broadcast. May throw; the caller records it like its other triggers.
     */
    fun registerRouteListener(am: AudioManager, executor: Executor, onChange: () -> Unit) {
        // Always: the protection can be switched on in the admin area while the service runs.
        val listener = AudioManager.OnCommunicationDeviceChangedListener { _: AudioDeviceInfo? -> onChange() }
        am.addOnCommunicationDeviceChangedListener(executor, listener)
        deviceListener = listener
    }

    /** The service ends: drop the listener and the live state. */
    fun stop(am: AudioManager?) {
        inCall = false
        gaveUpThisCall = false
        val listener = deviceListener ?: return
        deviceListener = null
        try {
            am?.removeOnCommunicationDeviceChangedListener(listener)
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "remove communication device listener failed", t)
        }
    }

    companion object {
        private const val STREAM = AudioManager.STREAM_VOICE_CALL
        private const val RETRY_MILLIS = 1_000L

        /** Live state for the admin screen, written on the main thread. */
        @Volatile var inCall = false
            private set

        @Volatile var gaveUpThisCall = false
            private set
    }
}
