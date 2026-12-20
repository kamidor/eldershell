package dev.eldershell.app.policy

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.eldershell.app.guard.EnforceRequest
import dev.eldershell.app.guard.PolicyBroadcasts

/**
 * Enforces the policy as soon as this app becomes Device Owner, also while the home screen is already running (it
 * would otherwise wait for the guard's tick, and the uninstall sweep for the next app start). `dpm set-device-owner`
 * sends `onEnabled` and then the owner-changed broadcast; ownership is committed by the time either is handled
 * (observed on Android 15; DevicePolicyManager answers under the lock that `setDeviceOwner` holds). The two requests
 * are coalesced and the broadcast is finished once the core policy is enforced and the guard is started. Without
 * Device Owner (a plain device admin, or the owner just removed) nothing happens.
 *
 * `onEnabled` starts the owner period first ([PolicyApplier.startOwnerPeriod]): an escape mark or maintenance window
 * an earlier owner left is forgotten before anything is enforced, unless this process already started the period.
 * That rests on Android sending `onEnabled` when the admin is activated; a `dpm set-device-owner` repeated on a phone
 * that already is Device Owner may send it again (assumed from AOSP, not observed): in a new process that would
 * forget a live escape or window, which then fires again on the next crash loop or is started again by hand.
 * `onDisabled` ends the owner period of this process.
 */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        enforceIfOwner(context, "admin_enabled", activation = true)
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        try {
            PolicyApplier.ownerPeriodEnded()
        } catch (t: Throwable) {
            logWarning("AdminReceiver disabled: owner period not ended", t)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED) enforceIfOwner(context, "owner_changed")
    }

    private fun enforceIfOwner(context: Context, reason: String, activation: Boolean = false) {
        val app = context.applicationContext ?: context
        val owner = try {
            PolicyApplier(app).isDeviceOwner()
        } catch (t: Throwable) {
            logWarning("AdminReceiver $reason: owner state unknown", t)
            false
        }
        Log.i(TAG, "AdminReceiver: $reason deviceOwner=$owner")
        if (!owner) return
        val pending = goAsync()
        // forceGuard: a startForeground that failed before (without Device Owner) must not hold the guard back now.
        val request = EnforceRequest(
            "admin:$reason",
            withSweep = true,
            forceGuard = true,
            restartGuard = true,
            ownerGained = true,
        )
        if (!activation) {
            PolicyBroadcasts.enforce(app, request, pending::finish)
            return
        }
        // On the receivers' thread: first the owner period, then the request, which is queued behind it.
        try {
            ReceiverWork.serial.execute {
                try {
                    PolicyApplier(app).startOwnerPeriod("admin:$reason")
                } catch (t: Throwable) {
                    logWarning("AdminReceiver $reason: owner period not started", t)
                }
                PolicyBroadcasts.enforce(app, request, pending::finish)
            }
        } catch (t: Throwable) {
            logWarning("AdminReceiver $reason: owner period not queued", t)
            PolicyBroadcasts.enforce(app, request, pending::finish)
        }
    }

    private companion object {
        const val TAG = "ElderShellPolicy"
    }
}

/** Tells a running home screen that the app just became Device Owner, so it refreshes what it shows. */
object DeviceOwnerSignal {
    @Volatile var listener: (() -> Unit)? = null

    fun gained() {
        try {
            listener?.invoke()
        } catch (t: Throwable) {
            logWarning("Device Owner listener failed", t)
        }
    }
}
