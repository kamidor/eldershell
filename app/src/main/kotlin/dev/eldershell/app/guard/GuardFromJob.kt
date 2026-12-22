package dev.eldershell.app.guard

import android.content.Context
import android.util.Log
import dev.eldershell.app.policy.DeviceOwnerRelease
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.policy.ReceiverWork

/**
 * Brings the volume guard back in a process that a background job (report, update) started: if the system killed the
 * process and did not honour the guard's sticky restart, such a job may be the only thing that runs the app again
 * until the home screen comes to the front. Only as Device Owner (the exemption that allows a foreground service start
 * from the background), only while the crash-loop escape is known to be off, and not again in a boot in which
 * `startForeground` failed: after `startForegroundService` such a failure gets the process killed, and the hourly
 * jobs must not repeat that (the home screen, a reboot or an app update still try). Uses [VolumeGuardService.start].
 * Never throws.
 */
object GuardFromJob {
    /** Called from `onStartJob` (main thread): the checks (a Binder call, a file read) run on the receivers' thread. */
    fun ensure(context: Context, reason: String) {
        try {
            if (VolumeGuardService.running) return
            val app = context.applicationContext ?: context
            ReceiverWork.serial.execute {
                ensureWith(
                    running = { VolumeGuardService.running },
                    owner = { DeviceOwnerRelease.ownerUnlessReleasing { PolicyApplier(app).ownerState() } },
                    escaped = { PolicyApplier(app).escapedOrUnknown() },
                    foregroundFailed = { guardRecord(app).foregroundFailedWithin(Long.MAX_VALUE) },
                    start = { VolumeGuardService.start(app, reason) },
                    warn = { Log.w(GUARD_TAG, "guard start from $reason failed", it) },
                )
            }
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "guard start from $reason not queued", t)
        }
    }

    /**
     * Starts the guard unless it runs, if the app is Device Owner (and no release is under way), the escape is known
     * to be off and no `startForeground` failed in this boot; asks in that order and stops at the first no. True if
     * [start] was called. Never throws.
     */
    internal fun ensureWith(
        running: () -> Boolean,
        owner: () -> Boolean,
        escaped: () -> Boolean?,
        foregroundFailed: () -> Boolean,
        start: () -> Unit,
        warn: (Throwable) -> Unit,
    ): Boolean = try {
        if (running() || !owner() || escaped() != false || foregroundFailed()) {
            false
        } else {
            start()
            true
        }
    } catch (t: Throwable) {
        try {
            warn(t)
        } catch (ignored: Throwable) {
        }
        false
    }
}
