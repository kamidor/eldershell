package dev.eldershell.app.markers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationFilterTest {
    private val signal = "org.thoughtcrime.securesms"

    private fun n(
        pkg: String = signal,
        ongoing: Boolean = false,
        fgs: Boolean = false,
        summary: Boolean = false,
        group: String? = null,
    ) = NotificationFacts(pkg, ongoing, fgs, summary, group)

    @Test
    fun nothingMeansNoMarker() {
        assertEquals(0, messageNotificationCount(emptyList(), signal))
    }

    @Test
    fun messagesOfTheConfiguredPackageCount() {
        assertEquals(1, messageNotificationCount(listOf(n()), signal))
        assertEquals(2, messageNotificationCount(listOf(n(), n()), signal))
    }

    @Test
    fun otherPackagesAreIgnored() {
        assertEquals(0, messageNotificationCount(listOf(n(pkg = "com.example.mail")), signal))
    }

    @Test
    fun ongoingAndForegroundServiceNotificationsDoNotCount() {
        // "Signal is running", an ongoing call.
        assertEquals(
            0,
            messageNotificationCount(listOf(n(ongoing = true), n(fgs = true), n(ongoing = true, fgs = true)), signal),
        )
        assertEquals(1, messageNotificationCount(listOf(n(ongoing = true), n()), signal))
    }

    @Test
    fun groupSummaryIsNotCountedTwice() {
        val group = "0|$signal|g:messages"
        val messages = listOf(n(summary = true, group = group), n(group = group), n(group = group))
        assertEquals(2, messageNotificationCount(messages, signal))
        // A summary without a counted child still means something is there.
        assertEquals(1, messageNotificationCount(listOf(n(summary = true, group = group)), signal))
        // A summary whose only child is ongoing stands alone.
        assertEquals(
            1,
            messageNotificationCount(
                listOf(n(summary = true, group = group), n(ongoing = true, group = group)),
                signal,
            ),
        )
        // An ongoing summary never counts.
        assertEquals(0, messageNotificationCount(listOf(n(summary = true, ongoing = true, group = group)), signal))
    }

    @Test
    fun aReadingTakenBeforeADisconnectIsNotPublishedAfterIt() {
        var shown = false
        val source = ConnectedSource<Any> { shown = it }
        val first = Any()
        source.connect(first)
        source.publish(first, true)
        assertTrue(shown)
        // The listener disconnects while a background refresh still holds a reading with a message.
        source.disconnect(first)
        assertFalse(shown)
        source.publish(first, true)
        assertFalse(shown)
        // A new instance: only its readings count, not a late one of the old instance.
        val second = Any()
        source.connect(second)
        source.publish(second, true)
        source.publish(first, false)
        assertTrue(shown)
        assertTrue(source.current() === second)
        // The old instance goes away only now (its onDestroy after the rebind): the new one's marker stays.
        source.disconnect(first)
        assertTrue(shown)
        assertTrue(source.current() === second)
        // The connected instance goes: no marker.
        source.disconnect(second)
        assertFalse(shown)
        assertNull(source.current())
    }
}
