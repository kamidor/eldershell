package dev.eldershell.app.call

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.TelephonyManager
import android.util.Log

object Caller {
    /** Never throws: a launcher must not crash because the dialer misbehaves. */
    fun start(context: Context, plan: CallPlan) = start(
        plan,
        isEmergency = { isEmergency(context, it) },
        launch = { action, number -> context.startActivity(Intent(action, tel(number))) },
    )

    /**
     * The decision without Android: [launch] starts `action` with the number. A direct call that cannot be started
     * (CALL_PHONE not granted, no app, a dialer that throws) falls back to the dialer; if that fails too, nothing
     * happens. Never throws.
     */
    internal fun start(plan: CallPlan, isEmergency: (String) -> Boolean, launch: (String, String) -> Unit) {
        when (plan) {
            is CallPlan.Direct -> {
                val emergency = try {
                    isEmergency(plan.number)
                } catch (e: Exception) {
                    false
                }
                if (emergency) dial(plan.number, launch) else call(plan.number, launch)
            }
            is CallPlan.OpenDialer -> dial(plan.number, launch)
            CallPlan.Invalid -> Unit
        }
    }

    private fun call(number: String, launch: (String, String) -> Unit) {
        try {
            launch(Intent.ACTION_CALL, number)
        } catch (e: Exception) {
            // SecurityException without CALL_PHONE, ActivityNotFoundException, or anything else: let the user finish
            // the call in the dialer.
            log("call not started (${e.javaClass.simpleName}), opening the dialer")
            dial(number, launch)
        }
    }

    /** The platform knows the local emergency numbers (SIM / country); ACTION_CALL cannot place those. Never throws. */
    fun isEmergency(context: Context, number: String): Boolean = try {
        context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true
    } catch (e: RuntimeException) {
        false
    }

    private fun dial(number: String, launch: (String, String) -> Unit) {
        try {
            launch(Intent.ACTION_DIAL, number)
        } catch (e: Exception) {
            // No dialer installed, or it refused: nothing sensible left to do.
            log("dialer not started (${e.javaClass.simpleName})")
        }
    }

    private fun tel(number: String) = Uri.fromParts("tel", number, null)

    // Only the class of an error: its message could contain the number.
    private fun log(message: String) {
        try {
            Log.w("ElderShell", message)
        } catch (ignored: Throwable) {
        }
    }
}
