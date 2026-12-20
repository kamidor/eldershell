package dev.eldershell.app.guard

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import dev.eldershell.app.policy.BootClock
import dev.eldershell.app.policy.DeviceProtectedStore
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.SafeClock
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.policy.SystemBootClock

/**
 * Milliseconds since [at] (an `elapsedRealtime` taken in boot [atBoot]), or null if it was in another boot, the
 * boot count is unknown, or the value is implausible.
 */
fun elapsedSince(at: Long?, atBoot: Long?, now: Long, currentBoot: Int?): Long? {
    if (at == null || atBoot == null || currentBoot == null || atBoot != currentBoot.toLong()) return null
    val ago = now - at
    return if (at >= 0 && ago >= 0) ago else null
}

/**
 * Stops a correction that does not stick (another app resetting the volume, a DND rule that comes back) from
 * turning into a busy loop: at most [maxCorrections] reactive corrections per [windowMillis] of elapsed time.
 * The periodic tick is not limited.
 */
class CorrectionLimiter(private val maxCorrections: Int, private val windowMillis: Long) {
    private val times = ArrayDeque<Long>()

    fun tryAcquire(now: Long): Boolean {
        while (times.isNotEmpty() && now - times.first() !in 0 until windowMillis) times.removeFirst()
        if (times.size >= maxCorrections) return false
        times.addLast(now)
        return true
    }
}

/**
 * Leading-edge debounce for the guard's triggers, without a wakelock: after [quietMillis] without events and checks,
 * an event is checked at once, inside its callback, so a CPU that suspends right after it cannot delay the
 * correction. Events that follow within [quietMillis] (slider drags, the echo of the guard's own changes) only
 * push one trailing check, which runs [quietMillis] after the last of them.
 *
 * Only elapsed time decides, never whether a trailing check is still queued: that check runs on uptime, which stops
 * while the CPU sleeps, so it can be overdue for hours. An event after a quiet period is always checked at once.
 * Not thread-safe: main thread only.
 */
class TriggerDebouncer(private val quietMillis: Long) {
    enum class Decision { CHECK_NOW, CHECK_LATER }

    private var lastActivity: Long? = null

    fun onEvent(now: Long): Decision {
        val last = lastActivity
        lastActivity = now
        val quiet = last == null || now - last !in 0 until quietMillis
        return if (quiet) Decision.CHECK_NOW else Decision.CHECK_LATER
    }

    /** Every check, whatever triggered it (leading, trailing, tick), counts as activity. */
    fun onCheck(now: Long) {
        lastActivity = now
    }
}

/** Persistent part of the guard state, for the admin screen. Writes only when something changed. Never throws. */
class GuardRecord(store: KeyValueStore, clock: BootClock) {
    private val store = SafeStore(store)
    private val clock = SafeClock(clock)

    data class Snapshot(
        /** Comma-separated [GuardAction.id]s of the last correction. */
        val lastCorrection: String?,
        /** Null if there was none in this boot. */
        val lastCorrectionAgoMillis: Long?,
        /**
         * Comma-separated action ids whose last attempt did not have its effect, each with `:<exception class>` if
         * it threw (e.g. `dnd:SecurityException` without policy access); null when the last check went through.
         */
        val failedCorrection: String?,
        val failedCorrectionAgoMillis: Long?,
        /** Last problem starting the service or registering its triggers; null after a clean start. */
        val setupFailure: String?,
    )

    fun recordCheck(applied: List<String>, failed: List<String>) {
        if (applied.isNotEmpty()) {
            store.putAll(
                mapOf(
                    LAST to applied.joinToString(","),
                    LAST_AT to clock.elapsedRealtime(),
                    LAST_BOOT to currentBoot(),
                ),
            )
        }
        val failure = failed.joinToString(",").ifEmpty { null }
        // The same failure again: keep its first time, unless that was in an earlier boot (its age would be lost).
        if (failure == store.getString(FAILED) &&
            (failure == null || store.getLong(FAILED_BOOT) == currentBoot())
        ) {
            return
        }
        if (failure == null) {
            store.remove(FAILED, FAILED_AT, FAILED_BOOT)
        } else {
            dev.eldershell.app.diag.Events.guardCorrectionFailed(failure)
            store.putAll(mapOf(FAILED to failure, FAILED_AT to clock.elapsedRealtime(), FAILED_BOOT to currentBoot()))
        }
    }

    fun recordSetupFailure(what: String) {
        if (store.getString(SETUP) != what) dev.eldershell.app.diag.Events.guardSetupFailed(what)
        if (store.getString(SETUP) != what) store.putString(SETUP, what)
    }

    fun clearSetupFailure() {
        if (store.getString(SETUP) != null) store.remove(SETUP)
    }

    /** `startForeground` failed with every type. Retrying at once could crash the process again; see [VolumeGuardService]. */
    fun recordForegroundFailure() = stamp(FG_FAILED_AT, FG_FAILED_BOOT)

    fun clearForegroundFailure() {
        if (store.getLong(FG_FAILED_AT) != null) store.remove(FG_FAILED_AT, FG_FAILED_BOOT)
    }

    fun foregroundFailedWithin(millis: Long): Boolean {
        val ago =
            elapsedSince(
                store.getLong(FG_FAILED_AT),
                store.getLong(FG_FAILED_BOOT),
                clock.elapsedRealtime(),
                clock.bootCount(),
            )
        return ago != null && ago < millis
    }

    fun snapshot(): Snapshot {
        val now = clock.elapsedRealtime()
        val boot = clock.bootCount()
        return Snapshot(
            lastCorrection = store.getString(LAST),
            lastCorrectionAgoMillis = elapsedSince(store.getLong(LAST_AT), store.getLong(LAST_BOOT), now, boot),
            failedCorrection = store.getString(FAILED),
            failedCorrectionAgoMillis = elapsedSince(store.getLong(FAILED_AT), store.getLong(FAILED_BOOT), now, boot),
            setupFailure = store.getString(SETUP),
        )
    }

    private fun stamp(atKey: String, bootKey: String) {
        store.putAll(mapOf(atKey to clock.elapsedRealtime(), bootKey to currentBoot()))
    }

    // -1 when unknown: elapsedSince then reports null instead of a wrong age.
    private fun currentBoot(): Long = clock.bootCount()?.toLong() ?: -1

    private companion object {
        const val LAST = "guard_last_correction"
        const val LAST_AT = "guard_last_correction_elapsed"
        const val LAST_BOOT = "guard_last_correction_boot"
        const val FAILED = "guard_failed_correction"
        const val FAILED_AT = "guard_failed_correction_elapsed"
        const val FAILED_BOOT = "guard_failed_correction_boot"
        const val SETUP = "guard_setup_failure"
        const val FG_FAILED_AT = "guard_foreground_failed_elapsed"
        const val FG_FAILED_BOOT = "guard_foreground_failed_boot"
    }
}

fun guardRecord(context: Context) = GuardRecord(DeviceProtectedStore(context), SystemBootClock(context))

/** Read-only guard state for the admin screen. */
data class GuardStatus(
    /** In this process; a service killed with the process reads false until it is started again. */
    val running: Boolean,
    /** Corrections are paused because a call is ringing or active. */
    val deferredForCall: Boolean,
    /** Notification policy access: needed to leave silent mode and to lift DND. Automatic for a Device Owner. */
    val policyAccess: Boolean?,
    /** False if POST_NOTIFICATIONS is missing: the service runs, its notification is hidden. */
    val notificationsAllowed: Boolean?,
    val record: GuardRecord.Snapshot,
)

fun guardStatus(context: Context): GuardStatus {
    val nm = try {
        context.getSystemService(NotificationManager::class.java)
    } catch (e: Exception) {
        null
    }
    fun query(what: String, block: (NotificationManager) -> Boolean): Boolean? = try {
        nm?.let(block)
    } catch (e: Exception) {
        Log.w(GUARD_TAG, "status: $what failed", e)
        null
    }
    return GuardStatus(
        running = VolumeGuardService.running,
        deferredForCall = VolumeGuardService.deferredForCall,
        policyAccess = query("policy access") { it.isNotificationPolicyAccessGranted },
        notificationsAllowed = query("notifications enabled") { it.areNotificationsEnabled() },
        record = guardRecord(context).snapshot(),
    )
}

internal const val GUARD_TAG = "ElderShellGuard"
