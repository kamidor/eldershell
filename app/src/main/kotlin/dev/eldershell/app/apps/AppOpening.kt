package dev.eldershell.app.apps

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import dev.eldershell.app.guard.CallState
import dev.eldershell.app.markers.SignalNotificationListener

/**
 * Opens the app of a tap on an app button as [decideAppOpen] decides at the tap ([homeButton]: the home page's app
 * button). Returns the intent to start: a copy of [intent], with `FLAG_ACTIVITY_CLEAR_TASK` for a fresh start; null
 * if a conversation was opened through its notification. The resolved intent is never changed (it is kept for the
 * next tap). Main thread (a click handler): Telecom and the notification listener answer at once. Never throws; a
 * conversation that cannot be opened gives the fresh start, any other failure the app as it was left.
 */
fun openApp(context: Context, intent: Intent, homeButton: Boolean): Intent? = try {
    val pkg = targetPackage(context, intent)
    val active = pkg?.let(SignalNotificationListener::activeNotificationsOf)
    val facts = active?.map(SignalNotificationListener::factsOf)
    when (val open = decideAppOpen(callState(context), facts, pkg, homeButton)) {
        AppOpen.Resume -> Intent(intent)
        AppOpen.Fresh -> fresh(intent)
        is AppOpen.Conversation -> {
            val sbn = active?.firstOrNull { it.key == open.notificationKey }
            if (sendContentIntent(context, sbn)) null else fresh(intent)
        }
    }
} catch (t: Throwable) {
    appsWarning("app start not decided (${t.javaClass.simpleName})")
    Intent(intent)
}

private fun fresh(intent: Intent) =
    Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

/**
 * Sends the content intent of [sbn], as a tap on the notification does; true if it was sent. Only one that starts an
 * activity: a broadcast or service would open nothing visible. Never throws.
 */
private fun sendContentIntent(context: Context, sbn: StatusBarNotification?): Boolean = try {
    val pending = sbn?.notification?.contentIntent
    if (pending == null || !pending.isActivity) {
        false
    } else {
        pending.send(context, 0, null, null, null, null, senderOptions())
        true
    }
} catch (t: Throwable) {
    // CanceledException (the app withdrew it), SecurityException and the like. Only the class: never the intent.
    appsWarning("conversation not opened (${t.javaClass.simpleName})")
    false
}

/**
 * Lets the sent intent use ElderShell's own right to start an activity, which it has while it is visible. From
 * Android 14 a sender must opt in to this; Android 16 replaced the "allowed" mode by "allow if visible".
 */
private fun senderOptions(): Bundle? {
    val mode = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA ->
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
        // The mode of Android 14 and 15; deprecated from Android 16, which takes the branch above.
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            @Suppress("DEPRECATION")
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        // Android 13 grants the sender's right without an opt-in.
        else -> return null
    }
    return ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()
}

/**
 * Whether a call is going on ([callStateOf]: the audio mode, then [CallState]); null if it cannot be read (no
 * AudioManager, no READ_PHONE_STATE, a failing query).
 */
private fun callState(context: Context): Boolean? = try {
    val mode = context.getSystemService(AudioManager::class.java)?.mode
    callStateOf(mode, if (mode == AudioManager.MODE_NORMAL) CallState.telecomOrSimInCall(context) else null)
} catch (t: Throwable) {
    appsWarning("call state not readable (${t.javaClass.simpleName})")
    null
}

/** The package [intent] starts: its component's or package, else the activity it resolves to; null if none. */
private fun targetPackage(context: Context, intent: Intent): String? = intent.component?.packageName ?: intent.`package`
    ?: context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
