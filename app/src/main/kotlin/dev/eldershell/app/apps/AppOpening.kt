package dev.eldershell.app.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.eldershell.app.guard.CallState
import dev.eldershell.app.markers.SignalNotificationListener

/**
 * The intent a tap on an app button starts, decided at the tap by [decideAppOpen]: a copy of [intent] with
 * `FLAG_ACTIVITY_CLEAR_TASK` for a fresh start, else a copy as it is. The resolved intent is never changed (it is
 * kept for the next tap). Main thread (a click handler): Telecom and the notification listener answer at once. Never
 * throws; if anything fails, the app comes back as it was.
 */
fun appStartIntent(context: Context, intent: Intent): Intent = try {
    val pkg = targetPackage(context, intent)
    val notifications = pkg?.let(SignalNotificationListener::activeNotificationsOf)
        ?.map(SignalNotificationListener::factsOf)
    when (decideAppOpen(callState(context), notifications, pkg)) {
        AppOpen.Resume -> Intent(intent)
        AppOpen.Fresh -> Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
} catch (t: Throwable) {
    appsWarning("app start not decided (${t.javaClass.simpleName})")
    Intent(intent)
}

/** Whether a call is going on ([CallState]); null if it cannot be read (no READ_PHONE_STATE, a failing query). */
private fun callState(context: Context): Boolean? = try {
    CallState.telecomOrSimInCall(context)
} catch (t: Throwable) {
    appsWarning("call state not readable (${t.javaClass.simpleName})")
    null
}

/** The package [intent] starts: its component's or package, else the activity it resolves to; null if none. */
private fun targetPackage(context: Context, intent: Intent): String? = intent.component?.packageName ?: intent.`package`
    ?: context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
