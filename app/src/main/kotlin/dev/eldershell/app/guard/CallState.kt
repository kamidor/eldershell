package dev.eldershell.app.guard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

/**
 * The one reader of "is a call going on" besides the audio mode, shared by the home screen after a call and the
 * updater's install conditions: Telecom has a call (any state), or a SIM is not idle (every active subscription; the
 * default one if none is listed). Ringing on a silenced SIM counts although the audio mode stays normal.
 */
object CallState {
    /**
     * True if a call is going on, false if none; null without READ_PHONE_STATE ([granted] overrides the permission
     * check, for tests) or if a query fails. Throws: callers decide what an error means.
     */
    fun telecomOrSimInCall(context: Context, granted: Boolean? = null): Boolean? {
        val permitted = granted
            ?: (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
        if (!permitted) return null
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return null
        if (telecom.isInCall) return true
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return false
        val subscriptions = context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList
        return if (subscriptions.isNullOrEmpty()) {
            telephony.callStateForSubscription != TelephonyManager.CALL_STATE_IDLE
        } else {
            subscriptions.any {
                telephony.createForSubscriptionId(it.subscriptionId).callStateForSubscription !=
                    TelephonyManager.CALL_STATE_IDLE
            }
        }
    }
}
