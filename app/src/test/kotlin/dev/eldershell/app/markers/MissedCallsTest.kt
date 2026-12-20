package dev.eldershell.app.markers

import dev.eldershell.app.contacts.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class MissedCallsTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    // Thursday, 17 December 2026, 15:00.
    private val now = at(17, 15)

    /** Stands in for PhoneNumberUtils: digits only, a leading 0 counts as +49. */
    private fun normalize(n: String): String {
        val digits = n.filter { it.isDigit() || it == '+' }
        return when {
            digits.startsWith("+") -> digits.drop(1)
            digits.startsWith("00") -> digits.drop(2)
            digits.startsWith("0") -> "49" + digits.drop(1)
            else -> digits
        }
    }
    private val same: (String, String) -> Boolean = { a, b -> normalize(a) == normalize(b) }

    private val anna = Contact(1, "Anna", "+49 151 1111111")
    private val bernd = Contact(2, "Bernd", "0151 2222222", numbers = listOf("0151 2222222", "030 2222222"))
    private val clara = Contact(3, "Clara", "+49 151 3333333")
    private val contacts = listOf(anna, bernd, clara)

    private fun missed(number: String?, time: Long) = CallRecord(number, CallKind.MISSED, time)
    private fun talked(number: String?, time: Long) = CallRecord(number, CallKind.TALKED, time)
    private fun marks(vararg calls: CallRecord) = missedCallMarks(calls.toList(), contacts, now, same)

    @Test
    fun callTypesMapToKinds() {
        assertEquals(CallKind.MISSED, callKindOf(android.provider.CallLog.Calls.MISSED_TYPE))
        assertEquals(CallKind.TALKED, callKindOf(android.provider.CallLog.Calls.OUTGOING_TYPE))
        assertEquals(CallKind.TALKED, callKindOf(android.provider.CallLog.Calls.INCOMING_TYPE))
        assertEquals(CallKind.TALKED, callKindOf(android.provider.CallLog.Calls.ANSWERED_EXTERNALLY_TYPE))
        assertEquals(CallKind.OTHER, callKindOf(android.provider.CallLog.Calls.REJECTED_TYPE))
        assertEquals(CallKind.OTHER, callKindOf(android.provider.CallLog.Calls.BLOCKED_TYPE))
        assertEquals(CallKind.OTHER, callKindOf(android.provider.CallLog.Calls.VOICEMAIL_TYPE))
        assertEquals(CallKind.OTHER, callKindOf(99))
    }

    @Test
    fun missedCallOfAContactIsMarkedInBothNumberForms() {
        assertEquals(mapOf(1L to MissedCallMark(1, at(17, 14, 10))), marks(missed("0151 1111111", at(17, 14, 10))))
        assertEquals(mapOf(1L to MissedCallMark(1, at(17, 14, 10))), marks(missed("+491511111111", at(17, 14, 10))))
    }

    @Test
    fun unknownWithheldAndUnsavedNumbersAreNeverMarked() {
        assertEquals(
            emptyMap<Long, MissedCallMark>(),
            marks(
                missed(null, at(17, 14)),
                missed("", at(17, 14)),
                missed("  ", at(17, 14)),
                missed("0900 123456", at(17, 14)),
            ),
        )
    }

    @Test
    fun rejectedAndBlockedCallsNeitherCountNorEndAMarker() {
        val rejected = CallRecord("0151 1111111", CallKind.OTHER, at(17, 14, 30))
        assertEquals(emptyMap<Long, MissedCallMark>(), marks(rejected))
        assertEquals(mapOf(1L to MissedCallMark(1, at(17, 14))), marks(missed("0151 1111111", at(17, 14)), rejected))
    }

    @Test
    fun severalMissedCallsAreGroupedPerContactOverAllItsNumbers() {
        val result = marks(
            missed("0151 2222222", at(17, 9)),
            missed("+49 30 2222222", at(17, 11, 5)),
            missed("0151 1111111", at(16, 20)),
        )
        assertEquals(mapOf(2L to MissedCallMark(2, at(17, 11, 5)), 1L to MissedCallMark(1, at(16, 20))), result)
    }

    @Test
    fun newerOutgoingOrAnsweredCallWithTheContactEndsTheMarker() {
        val call = missed("0151 1111111", at(17, 10))
        assertEquals(emptyMap<Long, MissedCallMark>(), marks(call, talked("+491511111111", at(17, 10, 30))))
        // Any number of the same contact ends it.
        val bernds = missed("0151 2222222", at(17, 10))
        assertEquals(emptyMap<Long, MissedCallMark>(), marks(bernds, talked("030 2222222", at(17, 12))))
        // An older call does not, and a call with someone else does not either.
        assertEquals(
            mapOf(1L to MissedCallMark(1, at(17, 10))),
            marks(talked("0151 1111111", at(17, 9)), call, talked("0151 3333333", at(17, 11))),
        )
        // Only the missed calls after the last talk count.
        assertEquals(
            mapOf(1L to MissedCallMark(1, at(17, 12))),
            marks(call, talked("0151 1111111", at(17, 11)), missed("0151 1111111", at(17, 12))),
        )
    }

    @Test
    fun markerEndsAfterTheConfiguredHours() {
        assertEquals(48, dev.eldershell.app.Config.MISSED_CALL_MARKER_HOURS)
        val justInside = now - MISSED_CALL_MARKER_MILLIS + 1
        assertEquals(mapOf(1L to MissedCallMark(1, justInside)), marks(missed("0151 1111111", justInside)))
        assertEquals(emptyMap<Long, MissedCallMark>(), marks(missed("0151 1111111", now - MISSED_CALL_MARKER_MILLIS)))
        // Of several calls only those within the window count.
        assertEquals(
            mapOf(1L to MissedCallMark(1, at(17, 8))),
            marks(missed("0151 1111111", at(15, 8)), missed("0151 1111111", at(17, 8))),
        )
    }

    @Test
    fun numberSharedByTwoContactsMarksBoth() {
        val dora = Contact(4, "Dora", "0151 1111111")
        val result = missedCallMarks(listOf(missed("0151 1111111", at(17, 9))), listOf(anna, dora), now, same)
        assertEquals(setOf(1L, 4L), result.keys)
    }

    @Test
    fun markedContactsComeFirstNewestOnTopTheRestKeepsItsOrder() {
        val dora = Contact(4, "Dora", "4")
        val all = listOf(anna, bernd, clara, dora)
        val marks = mapOf(3L to MissedCallMark(1, at(17, 9)), 4L to MissedCallMark(2, at(17, 12)))
        assertEquals(listOf(dora, clara, anna, bernd), markedFirst(all, marks))
        assertEquals(all, markedFirst(all, emptyMap()))
    }

    private val texts =
        MissedCallTexts("hat angerufen", "%1\$d× angerufen", "gestern", Locale.GERMAN, clockPattern(true))
    private fun label(count: Int, time: Long) = missedCallLabel(MissedCallMark(count, time), now, zone, texts).text

    @Test
    fun labelSaysTodayYesterdayOrTheWeekday() {
        assertEquals("hat angerufen, 14:10", label(1, at(17, 14, 10)))
        assertEquals("hat angerufen, 00:05", label(1, at(17, 0, 5)))
        assertEquals("hat angerufen, gestern 23:59", label(1, at(16, 23, 59)))
        assertEquals("hat angerufen, gestern 14:10", label(1, at(16, 14, 10)))
        assertEquals("hat angerufen, Dienstag 18:30", label(1, at(15, 18, 30)))
    }

    @Test
    fun labelCountsSeveralCalls() {
        assertEquals("2× angerufen, 14:10", label(2, at(17, 14, 10)))
        assertEquals("3× angerufen, gestern 08:00", label(3, at(16, 8)))
        val parts = missedCallLabel(MissedCallMark(2, at(16, 8)), now, zone, texts)
        assertEquals(MissedCallLabel("2× angerufen", "gestern 08:00"), parts)
    }

    @Test
    fun labelFollowsTheLanguageAndTheTwelveHourClock() {
        val english =
            MissedCallTexts("Missed call", "%1\$d missed calls", "yesterday", Locale.ENGLISH, clockPattern(false))
        fun en(count: Int, time: Long) = missedCallLabel(MissedCallMark(count, time), now, zone, english).text
        assertEquals("Missed call, 2:10 PM", en(1, at(17, 14, 10)))
        assertEquals("Missed call, yesterday 12:05 AM", en(1, at(16, 0, 5)))
        assertEquals("3 missed calls, Tuesday 6:30 PM", en(3, at(15, 18, 30)))
        assertEquals("HH:mm", clockPattern(true))
    }

    @Test
    fun aLargeAddressBookIsComparedOnlyWithTheMissedNumbers() {
        // 300 contacts with two numbers each, 100 calls from 50 numbers in the window, one missed call.
        val book = (1..300).map {
            val mobile = "0151 ${1_000_000 + it}"
            Contact(it.toLong(), "C$it", mobile, numbers = listOf(mobile, "030 ${2_000_000 + it}"))
        }
        val talks = (0 until 100).map { talked("0151 ${1_000_001 + it % 50}", at(17, 9) + it * 60_000L) }
        val calls = talks + missed("030 2000007", at(17, 14))
        var comparisons = 0
        val counting: (String, String) -> Boolean = { a, b ->
            comparisons++
            same(a, b)
        }
        assertEquals(mapOf(7L to MissedCallMark(1, at(17, 14))), missedCallMarks(calls, book, now, counting))
        // Every contact number against the one missed number, then contact 7 against the 51 distinct numbers;
        // comparing every contact with every call would take 300 × 2 × 101.
        assertTrue("$comparisons comparisons", comparisons <= 300 * 2 + 2 * 51)
    }
}
