package dev.eldershell.app.markers

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.apps.conversationKeyOf
import dev.eldershell.app.settings.settingsForCaller

/**
 * Tracks only whether the home page's app ([markerPackageOf]: Signal unless another app was chosen) has active
 * message notifications and publishes that to
 * [AppNotificationMarker]. Reads package, flags, category, group key, template, shortcut ID, tag and ID of the
 * notifications, never their content, and stores nothing. A tap on an app button also reads them
 * ([activeNotificationsOf]) and may send one's content intent. Notification access cannot be self-granted; `scripts/provision.sh` grants it.
 */
class SignalNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        source.connect(this)
        update()
    }

    override fun onListenerDisconnected() {
        source.disconnect(this)
        try {
            requestRebind(component(this))
        } catch (e: Exception) {
            Log.w(TAG, "requestRebind failed", e)
        }
    }

    override fun onDestroy() {
        source.disconnect(this)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn?.packageName == markerPackage(this)) update()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.packageName == markerPackage(this)) update()
    }

    /**
     * Recomputed from the active notifications every time, so a missed event cannot leave a stale marker. Runs only
     * on the main thread (the listener's callbacks, and [refresh] posts there), so an older reading is never published
     * after a newer one and no callback waits for another thread's Binder call; published through [source], so a
     * reading taken before a disconnect is never published after it.
     */
    private fun update() {
        // Off while the settings are not loaded yet (the main thread does not load them; refreshed once they are, see
        // ElderShellApp); the home screen also checks the setting.
        // Switch and package from one snapshot, so a changed home app is never counted under the old one's switch.
        val settings = settingsForCaller(this)
        if (settings?.showSignalMarker != true) {
            source.publish(this, false)
            return
        }
        val pkg = markerPackageOf(DebugHooks.markerPackage(this), settings)
        val facts = try {
            activeNotifications.orEmpty().filter { it.packageName == pkg }.map(::factsOf)
        } catch (e: Exception) {
            // E.g. SecurityException right after access was revoked: no marker rather than a stale one.
            // Only the class: the message could quote notification content.
            Log.w(TAG, "activeNotifications failed (${e.javaClass.simpleName})")
            emptyList()
        }
        source.publish(this, messageNotificationCount(facts, pkg) > 0)
    }

    companion object {
        private const val TAG = "ElderShellMarker"
        private val MESSAGING_STYLE = Notification.MessagingStyle::class.java.name

        /** The connected instance; only its readings reach [AppNotificationMarker]. */
        private val source = ConnectedSource<SignalNotificationListener>(AppNotificationMarker::set)

        fun component(context: Context) = ComponentName(context, SignalNotificationListener::class.java)

        /**
         * The home app (see [markerPackageOf]); debug builds can point it at another package (see
         * `DebugPolicyReceiver`). On the main thread only from loaded settings.
         */
        fun markerPackage(context: Context): String =
            markerPackageOf(DebugHooks.markerPackage(context), settingsForCaller(context))

        /**
         * Re-reads the active notifications if the listener is connected (after the settings were loaded or changed, or
         * a debug override changed). Any thread: the reading runs on the main thread shortly after. Never throws.
         */
        fun refresh() {
            try {
                Handler(Looper.getMainLooper()).post {
                    try {
                        source.current()?.update()
                    } catch (t: Throwable) {
                        Log.w(TAG, "refresh failed (${t.javaClass.simpleName})")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "refresh not scheduled (${t.javaClass.simpleName})")
            }
        }

        /**
         * The active notifications of [packageName], read now from the connected listener; null if no listener is
         * connected (no notification access) or the read fails. Main thread (a tap). Never throws.
         */
        fun activeNotificationsOf(packageName: String): List<StatusBarNotification>? = try {
            source.current()?.activeNotifications?.filter { it.packageName == packageName }
        } catch (t: Throwable) {
            Log.w(TAG, "activeNotifications for a tap failed (${t.javaClass.simpleName})")
            null
        }

        fun factsOf(sbn: StatusBarNotification): NotificationFacts {
            val flags = sbn.notification?.flags ?: 0
            return NotificationFacts(
                packageName = sbn.packageName,
                ongoing = sbn.isOngoing,
                foregroundService = flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
                groupSummary = flags and Notification.FLAG_GROUP_SUMMARY != 0,
                groupKey = sbn.groupKey,
                category = sbn.notification?.category,
                messagingStyle = sbn.notification?.extras?.getString(Notification.EXTRA_TEMPLATE) == MESSAGING_STYLE,
                conversation = conversationKeyOf(sbn.notification?.shortcutId, sbn.tag, sbn.id),
                key = sbn.key,
                postTime = sbn.postTime,
            )
        }
    }
}
