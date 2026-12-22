package dev.eldershell.app.markers

import dev.eldershell.app.Config
import dev.eldershell.app.settings.DeviceSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the marker of the home page's app button and a tap on an app button need to know about one active
 * notification. Content (title, text, people) is never read.
 * [groupKey] is `StatusBarNotification.getGroupKey()`, [category] `Notification.category`; [messagingStyle] whether it
 * uses `Notification.MessagingStyle` (its template name only); [conversation] see
 * [dev.eldershell.app.apps.conversationKeyOf]; [key] and [postTime] are the `StatusBarNotification`'s.
 */
data class NotificationFacts(
    val packageName: String,
    val ongoing: Boolean,
    val foregroundService: Boolean,
    val groupSummary: Boolean,
    val groupKey: String?,
    val category: String? = null,
    val messagingStyle: Boolean = false,
    val conversation: String = "",
    val key: String = "",
    val postTime: Long = 0,
)

/**
 * The number of message-like notifications of [packageName]. Ongoing and foreground-service notifications ("Signal
 * is running", an ongoing call) do not count. A group summary counts only for a group without any counted child,
 * so a group of messages counts each message once.
 */
fun messageNotificationCount(notifications: List<NotificationFacts>, packageName: String): Int {
    val relevant = notifications.filter { it.packageName == packageName && !it.ongoing && !it.foregroundService }
    val children = relevant.filter { !it.groupSummary }
    val childGroups = children.mapNotNullTo(HashSet()) { it.groupKey }
    val lonelySummaries = relevant.filter { it.groupSummary }.distinctBy { it.groupKey }
        .count { it.groupKey == null || it.groupKey !in childGroups }
    return children.size + lonelySummaries
}

/**
 * The package the marker watches: [override] (a debug hook), else the home app of [settings], else (settings not
 * known) the default.
 */
fun markerPackageOf(override: String?, settings: DeviceSettings?): String =
    override ?: settings?.homeApp ?: Config.SIGNAL_PACKAGE

/** Whether the app of the home button has unread notifications. In-process; tests use a fake. */
interface NotificationMarker {
    /** False also while unknown (no notification access, listener not connected). */
    val active: StateFlow<Boolean>
}

/** Never active. */
object NoNotificationMarker : NotificationMarker {
    override val active: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
}

/** Fed by [SignalNotificationListener]. */
object AppNotificationMarker : NotificationMarker {
    private val state = MutableStateFlow(false)
    override val active: StateFlow<Boolean> = state.asStateFlow()

    fun set(active: Boolean) {
        state.value = active
    }
}

/**
 * Passes readings to [sink] only for the listener instance that is connected now. A reading taken before that
 * instance disconnected is dropped if it arrives after the disconnect, so it cannot bring a marker back. Any thread.
 */
class ConnectedSource<T : Any>(private val sink: (Boolean) -> Unit) {
    private var current: T? = null

    @Synchronized
    fun connect(owner: T) {
        current = owner
    }

    @Synchronized
    fun current(): T? = current

    @Synchronized
    fun publish(owner: T, active: Boolean) {
        if (current === owner) sink(active)
    }

    /**
     * No marker rather than a stale one, also if [owner] was never the connected instance; but an old instance that
     * goes away after a newer one connected (its `onDestroy` after the rebind) leaves the newer one's marker alone.
     */
    @Synchronized
    fun disconnect(owner: T) {
        if (current === owner) current = null
        if (current == null) sink(false)
    }
}
