package dev.eldershell.app.apps

import android.app.Notification
import dev.eldershell.app.markers.NotificationFacts

/** How a tap on an app button (the home page's or one on the Apps page) opens the app. */
sealed interface AppOpen {
    /** As the system does by itself: the app's task comes back as it was left (a running call stays in front). */
    data object Resume : AppOpen

    /** The app starts afresh at its start screen: its old task is cleared (Signal: the chat list). */
    data object Fresh : AppOpen
}

/**
 * The rule for a tap on an app button that starts [packageName] (null if not known). Fresh, except while a call may be
 * going on: [inCall] true, or null (unknown, e.g. no READ_PHONE_STATE), or the app shows an ongoing call notification
 * among [notifications] (all active notifications; null without notification access). Then the app comes back as it
 * was, so the person gets back to the call.
 */
fun decideAppOpen(inCall: Boolean?, notifications: List<NotificationFacts>?, packageName: String?): AppOpen {
    if (inCall != false) return AppOpen.Resume
    if (notifications.orEmpty().any { it.packageName == packageName && it.isOngoingCall() }) return AppOpen.Resume
    return AppOpen.Fresh
}

/** A call notification that stays while the call runs (category call, ongoing or of a foreground service). */
fun NotificationFacts.isOngoingCall(): Boolean =
    category == Notification.CATEGORY_CALL && (ongoing || foregroundService)
