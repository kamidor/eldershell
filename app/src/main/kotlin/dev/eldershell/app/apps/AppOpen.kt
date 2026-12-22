package dev.eldershell.app.apps

import android.app.Notification
import dev.eldershell.app.guard.AudioModes
import dev.eldershell.app.markers.NotificationFacts

/** How a tap on an app button (the home page's or one on the Apps page) opens the app. */
sealed interface AppOpen {
    /** As the system does by itself: the app's task comes back as it was left (a running call stays in front). */
    data object Resume : AppOpen

    /** The app starts afresh at its start screen: its old task is cleared (Signal: the chat list). */
    data object Fresh : AppOpen

    /** The one conversation with unread messages, opened as a tap on its notification ([NotificationFacts.key]). */
    data class Conversation(val notificationKey: String) : AppOpen
}

/**
 * The rule for a tap on an app button that starts [packageName] (null if not known):
 * - [AppOpen.Resume] while a call may be going on: [inCall] ([callStateOf]) true, or null (unknown, e.g. no
 *   READ_PHONE_STATE), or the app shows an ongoing call notification among [notifications] (all active
 *   notifications; null without notification access). The person gets back to the call.
 * - [AppOpen.Conversation] for the home page's app button ([homeButton]) when the app's message notifications belong
 *   to exactly one conversation: the newest of them.
 * - [AppOpen.Fresh] otherwise: no, or several conversations, no notification access, or the Apps page.
 */
fun decideAppOpen(
    inCall: Boolean?,
    notifications: List<NotificationFacts>?,
    packageName: String?,
    homeButton: Boolean = false,
): AppOpen {
    if (inCall != false) return AppOpen.Resume
    val own = notifications.orEmpty().filter { it.packageName == packageName }
    if (own.any { it.isOngoingCall() }) return AppOpen.Resume
    if (homeButton) {
        val messages = own.filter { it.isMessage() }
        if (messages.distinctBy { it.conversation }.size == 1) {
            return AppOpen.Conversation(messages.maxBy { it.postTime }.key)
        }
    }
    return AppOpen.Fresh
}

/**
 * Whether a call may be going on, from the audio mode ([mode], `AudioManager.MODE_*`; null if not readable) and
 * [telecomOrSim] ([dev.eldershell.app.guard.CallState]): any mode but normal is a call (also VoIP that Telecom does
 * not know), else Telecom and the SIMs decide. Null if the mode is unknown.
 */
fun callStateOf(mode: Int?, telecomOrSim: Boolean?): Boolean? = when {
    mode == null -> null
    mode != AudioModes.NORMAL -> true
    else -> telecomOrSim
}

/** A call notification that stays while the call runs (category call, ongoing or of a foreground service). */
fun NotificationFacts.isOngoingCall(): Boolean =
    category == Notification.CATEGORY_CALL && (ongoing || foregroundService)

/**
 * A notification about a message (category message or MessagingStyle); not a group summary, nothing ongoing, no
 * foreground service and no call.
 */
fun NotificationFacts.isMessage(): Boolean = !groupSummary && !ongoing && !foregroundService &&
    category != Notification.CATEGORY_CALL && (category == Notification.CATEGORY_MESSAGE || messagingStyle)

/**
 * Which conversation a notification belongs to: its shortcut ID, which Android itself uses to tell conversations apart
 * (Signal sets one per chat), else its tag and ID, which an app reuses to update the notification of one chat.
 */
fun conversationKeyOf(shortcutId: String?, tag: String?, id: Int): String =
    if (!shortcutId.isNullOrEmpty()) "s:$shortcutId" else "n:$id" + (tag?.let { ":$it" } ?: "")
