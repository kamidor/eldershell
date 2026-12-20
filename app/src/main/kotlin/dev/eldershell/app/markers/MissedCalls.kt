package dev.eldershell.app.markers

import android.provider.CallLog
import dev.eldershell.app.Config
import dev.eldershell.app.contacts.Contact
import dev.eldershell.app.contacts.allNumbers
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

// Missed-call markers. A missed call counts when its number belongs to a contact the app shows; unknown, withheld
// and unsaved numbers never count. A marker ends with a newer outgoing or answered call with the same contact, or
// [Config.MISSED_CALL_MARKER_HOURS] after the missed call. Rejected and blocked calls neither count nor end a marker.

const val HOUR_MILLIS = 3_600_000L

/** How long a missed call stays marked. */
const val MISSED_CALL_MARKER_MILLIS = Config.MISSED_CALL_MARKER_HOURS * HOUR_MILLIS

enum class CallKind {
    MISSED,

    /** Outgoing, or incoming and answered (also on another device): ends a marker of the same contact. */
    TALKED,

    /** Rejected, blocked, voicemail and anything unknown: neither counts nor ends a marker. */
    OTHER,
}

/** `CallLog.Calls.TYPE` to [CallKind]. */
fun callKindOf(type: Int): CallKind = when (type) {
    CallLog.Calls.MISSED_TYPE -> CallKind.MISSED
    CallLog.Calls.OUTGOING_TYPE, CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> CallKind.TALKED
    else -> CallKind.OTHER
}

/** One call log row, reduced to what the markers need. [number] is null for withheld or unknown callers. */
data class CallRecord(val number: String?, val kind: CallKind, val timeMillis: Long)

/** [count] missed calls of one contact are open; the latest at [latestMillis]. */
data class MissedCallMark(val count: Int, val latestMillis: Long)

/**
 * The open missed calls per contact id. [sameNumber] compares two phone numbers (on the device
 * `PhoneNumberUtils.areSamePhoneNumber`). A number shared by several contacts marks each of them.
 *
 * Each distinct call log number is compared once per contact number, and only contacts with the number of a recent
 * missed call are compared with the other calls: a large address book costs about contacts × numbers × the few
 * missed numbers, not × every call.
 */
fun missedCallMarks(
    calls: List<CallRecord>,
    contacts: List<Contact>,
    nowMillis: Long,
    sameNumber: (String, String) -> Boolean,
    maxAgeMillis: Long = MISSED_CALL_MARKER_MILLIS,
): Map<Long, MissedCallMark> {
    val cutoff = nowMillis - maxAgeMillis
    val usable = calls.filter { it.kind != CallKind.OTHER && !it.number.isNullOrBlank() }
    val byNumber = usable.groupBy { it.number!! }
    val missedNumbers = usable.filter { it.kind == CallKind.MISSED && it.timeMillis > cutoff }
        .mapTo(LinkedHashSet()) { it.number!! }
    if (missedNumbers.isEmpty()) return emptyMap()
    val marks = LinkedHashMap<Long, MissedCallMark>()
    for (contact in contacts.distinctBy { it.id }) {
        val numbers = contact.allNumbers().filter { it.isNotBlank() }
        fun owns(number: String) = numbers.any { sameNumber(number, it) }
        // Without a recent missed call no marker can be open for this contact.
        if (missedNumbers.none(::owns)) continue
        val own = byNumber.filterKeys(::owns).values.flatten()
        val talkedAt = own.filter { it.kind == CallKind.TALKED }.maxOfOrNull { it.timeMillis } ?: Long.MIN_VALUE
        val open = own.filter { it.kind == CallKind.MISSED && it.timeMillis > talkedAt && it.timeMillis > cutoff }
        if (open.isNotEmpty()) marks[contact.id] = MissedCallMark(open.size, open.maxOf { it.timeMillis })
    }
    return marks
}

/** Marked contacts first, the most recent missed call on top; the others keep their order. */
fun markedFirst(contacts: List<Contact>, marks: Map<Long, MissedCallMark>): List<Contact> {
    if (marks.isEmpty()) return contacts
    val (marked, rest) = contacts.partition { it.id in marks }
    return marked.sortedByDescending { marks.getValue(it.id).latestMillis } + rest
}

/**
 * The words of the marker line, from the string resources; [several] takes the count as `%1$d`. [locale] is the
 * language of those resources (weekday names), [clock] the time pattern, see [clockPattern].
 */
data class MissedCallTexts(
    val once: String,
    val several: String,
    val yesterday: String,
    val locale: Locale,
    val clock: String,
)

/** "HH:mm" with the 24-hour setting, else "h:mm a". */
fun clockPattern(is24Hour: Boolean): String = if (is24Hour) "HH:mm" else "h:mm a"

/** "Missed call" + "yesterday 2:10 PM"; [text] joins them as "Missed call, yesterday 2:10 PM". */
data class MissedCallLabel(val lead: String, val time: String) {
    val text: String get() = "$lead, $time"
}

/** Today: the time only; yesterday: "yesterday" and the time; earlier (or later): the weekday and the time. */
fun missedCallLabel(mark: MissedCallMark, nowMillis: Long, zone: ZoneId, texts: MissedCallTexts): MissedCallLabel {
    val at = Instant.ofEpochMilli(mark.latestMillis).atZone(zone)
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val clock = at.format(DateTimeFormatter.ofPattern(texts.clock, texts.locale))
    val time = when (at.toLocalDate()) {
        today -> clock
        today.minusDays(1) -> "${texts.yesterday} $clock"
        else -> "${weekday(at.dayOfWeek, texts.locale)} $clock"
    }
    val lead = if (mark.count == 1) texts.once else String.format(texts.locale, texts.several, mark.count)
    return MissedCallLabel(lead, time)
}

private fun weekday(day: DayOfWeek, locale: Locale) = day.getDisplayName(TextStyle.FULL, locale)
