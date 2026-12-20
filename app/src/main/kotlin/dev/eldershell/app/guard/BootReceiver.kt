package dev.eldershell.app.guard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import dev.eldershell.app.policy.Coalescer
import dev.eldershell.app.policy.DeviceOwnerSignal
import dev.eldershell.app.policy.OldAppPolicyCleanup
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.policy.ReceiverWork
import dev.eldershell.app.policy.UninstallSweepWork
import dev.eldershell.app.policy.finishSafely

/** Direct-boot aware: `LOCKED_BOOT_COMPLETED` arrives before the first unlock, when only device-protected data exists. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in ACTIONS) return
        Log.i(GUARD_TAG, "BootReceiver $action")
        val app = context.applicationContext ?: context
        // After the unlock: a report file shared before the reboot (no app holds a grant to it any more). One shared
        // since this boot (the broadcast can come well after the unlock) is younger than the time since boot and keeps
        // its grace period.
        if (action == Intent.ACTION_BOOT_COMPLETED) {
            safely("report cleanup") {
                val grace = dev.eldershell.app.report.ReportFileAge.afterBoot(
                    SystemClock.elapsedRealtime(),
                    dev.eldershell.app.Config.REPORT_FILE_GRACE_MILLIS,
                )
                dev.eldershell.app.report.CacheReportFiles.deleteLater(app, grace)
            }
            // A candidate update APK left while storage was locked; deleted on the updater thread.
            safely("update files") { dev.eldershell.app.update.UpdateWork.onUserUnlocked(app) }
            // The automatic report's check, now that the credentials can be read; on its own worker.
            safely("report") { dev.eldershell.app.report.ReportWork.onUserUnlocked(app) }
        }
        // Off the main thread: enforce waits for the policy lock and makes Binder calls. If the process dies half-way,
        // nothing is lost: the next start of the app (HOME, guard restart) enforces again.
        val pending = goAsync()
        PolicyBroadcasts.enforce(
            app,
            EnforceRequest(
                reason = "receiver:$action",
                // Recorded on the receivers' thread before the broadcast is finished, not here on the main thread.
                received = listOf(action),
                // One sweep per boot is enough: BOOT_COMPLETED follows once the phone is unlocked.
                withSweep = action != Intent.ACTION_LOCKED_BOOT_COMPLETED,
                // A new APK may have fixed an earlier startForeground failure. After a reboot the back-off is over
                // anyway (it counts within one boot), and BOOT_COMPLETED must not repeat a failure from
                // LOCKED_BOOT_COMPLETED.
                forceGuard = action == Intent.ACTION_MY_PACKAGE_REPLACED,
            ),
            pending::finish,
        )
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}

/**
 * What a broadcast asks of the policy. [restartGuard] starts the guard even if it runs, so it picks up a new
 * foreground service type; [ownerGained] tells a running home screen afterwards (Device Owner just gained) and lets
 * the device values be written again after an earlier release; [received] are the broadcast actions to record in the
 * event log first (`Events.received`, synchronous: the process may be gone once the broadcast is finished).
 */
data class EnforceRequest(
    val reason: String,
    val withSweep: Boolean,
    val forceGuard: Boolean = false,
    val restartGuard: Boolean = false,
    val ownerGained: Boolean = false,
    val received: List<String> = emptyList(),
) {
    /** Two requests queued at once are served by one run that does what either asked for (both events included). */
    fun merge(other: EnforceRequest) = EnforceRequest(
        reason = "$reason+${other.reason}",
        withSweep = withSweep || other.withSweep,
        forceGuard = forceGuard || other.forceGuard,
        restartGuard = restartGuard || other.restartGuard,
        ownerGained = ownerGained || other.ownerGained,
        received = received + other.received,
    )
}

/** The receivers' enforce requests, coalesced on the receivers' thread. */
object PolicyBroadcasts {
    @Volatile private var appContext: Context? = null

    private val requests by lazy {
        Coalescer<EnforceRequest>("policy broadcast", ReceiverWork.serial, EnforceRequest::merge) { request ->
            val context = checkNotNull(appContext)
            val started = SystemClock.elapsedRealtime()
            enforcePolicyInBackground(context, request)
            Log.i(
                GUARD_TAG,
                "${request.reason}: core policy and guard took ${SystemClock.elapsedRealtime() - started} ms",
            )
        }
    }

    /**
     * Queues [request]; [finish] (the receiver's `PendingResult.finish`) is called once the core policy is enforced
     * and the guard started. The uninstall sweep runs on its own thread afterwards and is not waited for. Never throws.
     */
    fun enforce(context: Context, request: EnforceRequest, finish: () -> Unit) {
        appContext = context.applicationContext ?: context
        try {
            requests.submit(request, finish)
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "${request.reason}: not queued", t)
            finishSafely(request.reason, finish)
        }
    }
}

/**
 * What a broadcast does for the policy, on a background thread: core policy, guard, then the uninstall sweep is
 * requested on its own thread (see [UninstallSweepWork]).
 */
fun enforcePolicyInBackground(context: Context, request: EnforceRequest) {
    for (action in request.received) {
        try {
            dev.eldershell.app.diag.Events.received(action)
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "${request.reason}: event failed", t)
        }
    }
    // A new Device Owner (also the same app again after a release in this process): device values may be written.
    if (request.ownerGained) {
        try {
            dev.eldershell.app.policy.DeviceValueWork.keeper.resumeWrites()
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "${request.reason}: device values not resumed", t)
        }
    }
    val policy = try {
        PolicyApplier(context)
    } catch (t: Throwable) {
        Log.w(GUARD_TAG, "policy on ${request.reason} unavailable", t)
        null
    }
    runPolicySteps(
        enforceCore = { policy?.enforceCore() },
        startGuard = {
            VolumeGuardService.start(
                context,
                request.reason,
                force = request.forceGuard,
                ignoreRunning = request.restartGuard,
            )
        },
        sweep = if (request.withSweep) {
            {
                UninstallSweepWork.request(context, request.reason)
                OldAppPolicyCleanup.request(context)
            }
        } else {
            null
        },
        onFailure = { what, t -> Log.w(GUARD_TAG, "${request.reason}: $what failed", t) },
    )
    if (request.ownerGained) DeviceOwnerSignal.gained()
}

/**
 * First the core policy, so the notification permission is granted (as Device Owner) before the guard posts its
 * notification; the uninstall sweep (if any) only after the guard is started, so it does not delay it. Each step runs
 * whatever the previous one did.
 */
fun runPolicySteps(
    enforceCore: () -> Unit,
    startGuard: () -> Unit,
    sweep: (() -> Unit)?,
    onFailure: (String, Throwable) -> Unit,
) {
    fun step(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            try {
                onFailure(what, t)
            } catch (ignored: Throwable) {
            }
        }
    }
    step("enforceCore", enforceCore)
    step("guard start", startGuard)
    sweep?.let { step("uninstall sweep", it) }
}

private inline fun safely(what: String, block: () -> Unit) {
    try {
        block()
    } catch (t: Throwable) {
        Log.w(GUARD_TAG, "BootReceiver: $what failed", t)
    }
}
