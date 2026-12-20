package dev.eldershell.app.guard

import dev.eldershell.app.settings.DeviceSettings

enum class RingerMode { NORMAL, VIBRATE, SILENT }

enum class GuardStream(val id: String) { RING("ring"), NOTIFICATION("notification") }

/** `NotificationManager.INTERRUPTION_FILTER_*`. UNKNOWN (unreadable) is not treated as DND. */
enum class InterruptionFilter { ALL, PRIORITY, NONE, ALARMS, UNKNOWN }

/** What the guard observed. Volumes are stream indices as `AudioManager` reports them. */
data class AudioSnapshot(
    val ringVolume: Int,
    val ringMax: Int,
    val notificationVolume: Int,
    val notificationMax: Int,
    val ringerMode: RingerMode,
    val interruptionFilter: InterruptionFilter,
    /** Audio mode is ringtone, in call, in communication (VoIP) or call screening. */
    val callActive: Boolean,
) {
    val dndActive: Boolean
        get() = interruptionFilter == InterruptionFilter.PRIORITY ||
            interruptionFilter == InterruptionFilter.NONE ||
            interruptionFilter == InterruptionFilter.ALARMS

    fun volume(stream: GuardStream) = when (stream) {
        GuardStream.RING -> ringVolume
        GuardStream.NOTIFICATION -> notificationVolume
    }
}

sealed interface GuardAction {
    val id: String

    /**
     * `setRingerMode(NORMAL)` plus `setInterruptionFilter(ALL)`, each tried on its own; at targetSdk 35+ only the
     * former lifts user DND, and on HyperOS neither did (see docs/device-owner.md).
     */
    data object LiftDnd : GuardAction {
        override val id = "dnd"
    }

    data object RingerNormal : GuardAction {
        override val id = "ringer"
    }

    /** Raise to [atLeast]. Skipped if the volume is already there when its turn comes; never lowers. */
    data class RaiseVolume(val stream: GuardStream, val atLeast: Int) : GuardAction {
        override val id = stream.id
    }
}

object VolumeDecision {
    /** Smallest index that is at least [percent] of [max], rounded up. 0 means "no minimum". */
    fun minimumIndex(percent: Int, max: Int): Int {
        if (max <= 0 || percent <= 0) return 0
        return (max * percent.coerceAtMost(100) + 99) / 100
    }

    /**
     * Actions in the order they must run: ringer mode and DND first, because leaving silent mode changes the
     * volumes and `setStreamVolume(RING)` can throw while DND is on. The ringer comes before DND and has its own
     * action, so its correction is recorded even when DND cannot be lifted (LiftDnd sets the ringer as well). During
     * a call nothing is done at all: the user may have silenced the ringing call on purpose (the call volume is
     * [CallVolumeTracker]'s). The guard checks
     * again when the audio mode returns to normal, so the ring stream is restored before the next call.
     */
    fun decide(state: AudioSnapshot, minRingPercent: Int, minNotificationPercent: Int): List<GuardAction> {
        if (state.callActive) return emptyList()
        val actions = mutableListOf<GuardAction>()
        // During priority DND the ringer reads SILENT; on stock Android 15 setting it to normal also lifts DND.
        if (state.ringerMode != RingerMode.NORMAL) actions += GuardAction.RingerNormal
        if (state.dndActive) actions += GuardAction.LiftDnd
        val ringMin = minimumIndex(minRingPercent, state.ringMax)
        if (state.ringVolume < ringMin) actions += GuardAction.RaiseVolume(GuardStream.RING, ringMin)
        val notificationMin = minimumIndex(minNotificationPercent, state.notificationMax)
        if (state.notificationVolume < notificationMin) {
            actions += GuardAction.RaiseVolume(GuardStream.NOTIFICATION, notificationMin)
        }
        return actions
    }

    /**
     * Whether [action] has the effect it is for, read from the state afterwards. The executor counts an action as
     * applied only if this holds, otherwise as failed. Before an action runs it is also the "already done" check
     * (leaving silent mode can restore the volumes by itself).
     */
    fun isDone(action: GuardAction, state: AudioSnapshot): Boolean = when (action) {
        GuardAction.LiftDnd -> state.interruptionFilter == InterruptionFilter.ALL
        GuardAction.RingerNormal -> state.ringerMode == RingerMode.NORMAL
        is GuardAction.RaiseVolume -> state.volume(action.stream) >= action.atLeast
    }

    private val relevantSystemKeys = listOf("volume_ring", "volume_notification", "mode_ringer")

    /**
     * For the `Settings.System` observer: react to ring/notification volume and ringer keys and to unspecific
     * notifications ([key] null: the whole table changed), not to brightness, font size and the like.
     */
    fun isRelevantSettingsKey(key: String?): Boolean =
        key == null || key == "zen_mode" || relevantSystemKeys.any { key.startsWith(it) }
}

/** Outcome of [runCorrections]: action ids that took effect, ids that did not (`id:<exception class>` if thrown). */
data class Corrections(val applied: List<String>, val failed: List<String>, val errors: List<String>)

/**
 * Runs [actions] in order, each on its own: one that throws or has no effect (e.g. DND that cannot be lifted) never
 * stops the ones after it. An action already done when its turn comes is not run again (leaving silent mode can
 * restore the volumes or lift DND); it counts as applied if an earlier action did it in this run. Every effect is
 * verified with [read], not assumed. Never throws.
 */
fun runCorrections(actions: List<GuardAction>, read: () -> AudioSnapshot, perform: (GuardAction) -> Unit): Corrections {
    fun done(action: GuardAction): Boolean = try {
        VolumeDecision.isDone(action, read())
    } catch (t: Throwable) {
        false
    }
    val before = try {
        read()
    } catch (t: Throwable) {
        null
    }
    val applied = mutableListOf<String>()
    val failed = mutableListOf<String>()
    val errors = mutableListOf<String>()
    for (action in actions) {
        if (done(action)) {
            if (before != null && !VolumeDecision.isDone(action, before)) applied += action.id
            continue
        }
        var error: Throwable? = null
        try {
            perform(action)
        } catch (t: Throwable) {
            // SecurityException without notification policy access, e.g. leaving silent mode or DND.
            error = t
            // Full text kept (logcat only): the actions are AudioManager and NotificationManager calls with ints
            // only, so the message names no contact, number, Uri or path.
            errors += "${action.id}: $t"
        }
        when {
            done(action) -> applied += action.id
            error != null -> failed += "${action.id}:${error.javaClass.simpleName}"
            else -> failed += action.id
        }
    }
    return Corrections(applied, failed, errors)
}

/**
 * The guard's actions for [snapshot] with the minimum volumes of [settings]. Before the settings are loaded (null,
 * see `settingsForCaller`) the guard still does what no setting can change: ringer back to normal, Do Not Disturb as
 * always, and the lowest minimum any setting may have ([DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT]); the loaded
 * minimums follow with the next check. Never lower than the settings' safe bounds: the codec clamps the minimums, so
 * a stored value cannot make the phone silent.
 */
fun guardActions(snapshot: AudioSnapshot, settings: DeviceSettings?): List<GuardAction> = VolumeDecision.decide(
    snapshot,
    settings?.minRingPercent ?: DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT,
    settings?.minNotificationPercent ?: DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT,
)
