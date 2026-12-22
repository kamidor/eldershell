package dev.eldershell.app.report

import dev.eldershell.app.Config
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.LoggedEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class ImportantEventsTest {
    private fun event(kind: EventKind, message: String = "") =
        LoggedEvent(1_766_192_400_000, 0, 1, kind, message, seq = 1)

    @Test
    fun theDecidedKindsAlertAndNoOthers() {
        val alerting = EventKind.entries.filter { ImportantEvents.isImportant(event(it, "17 download_io attempt=1/3")) }
        assertEquals(
            setOf(
                EventKind.CRASH,
                EventKind.ESCAPE_STARTED,
                EventKind.GUARD_SETUP_FAILED,
                EventKind.UPDATE_BAD_VERSION,
                EventKind.UPDATE_FAILED,
                EventKind.ANR,
                EventKind.NATIVE_CRASH,
            ),
            alerting.toSet(),
        )
        assertFalse(ImportantEvents.isImportant(event(EventKind.CALL_VOLUME_FAILED)))
        assertFalse(ImportantEvents.isImportant(event(EventKind.GUARD_CORRECTION_FAILED)))
    }

    @Test
    fun updateFailedEntriesThatFailedNothingDoNotAlert() {
        assertFalse(
            ImportantEvents.isImportant(event(EventKind.UPDATE_FAILED, "17 install_not_started call not_counted")),
        )
        assertFalse(ImportantEvents.isImportant(event(EventKind.UPDATE_FAILED, "17 superseded_by=18 not_counted")))
        // A real failure, counted or not, alerts.
        assertTrue(ImportantEvents.isImportant(event(EventKind.UPDATE_FAILED, "17 verify_hash not_counted")))
        assertTrue(ImportantEvents.isImportant(event(EventKind.UPDATE_FAILED, "orphans:IOException")))
        assertTrue(ImportantEvents.isImportant(event(EventKind.UPDATE_FAILED, "")))
    }

    @Test
    fun alertAndAliveTextsAreShortAndCarryOnlyLogContent() {
        val many = List(30) { event(EventKind.CRASH, "c$it").copy(seq = it + 1L, repeats = if (it == 29) 4 else 1) }
        val alert = ImportantEvents.alertText(many, ZoneOffset.UTC)
        assertTrue(alert, alert.startsWith("ElderShell: 30 important events\nnot listed: CRASH x10\n"))
        assertTrue(alert, alert.contains("CRASH x4 c29"))
        assertFalse(alert.contains(" c9\n"))
        assertTrue(alert.length < Config.TELEGRAM_MAX_MESSAGE_CHARS)
        val status = ReportStatus(
            1_766_192_400_000,
            "1.0 (1)",
            null,
            55,
            listOf("policy:a"),
            3,
            null,
            deviationsComplete = true,
        )
        val alive = ImportantEvents.aliveText(status, 2, ZoneOffset.UTC)
        assertTrue(alive, alive.startsWith("ElderShell alive 20.12.2025 01:00:00\n"))
        assertTrue(alive.contains("guard running: unknown\nbattery: 55%\ndeviations: 1\n  policy:a\n"))
        assertTrue(alive.contains("last boot: unknown\nnew events: 2\n"))
        assertEquals("ElderShell alive\nstatus: unknown\n", ImportantEvents.aliveText(null, null, ZoneOffset.UTC))
        assertEquals(
            "ElderShell alive\n${ImportantEvents.ESCAPE_ACTIVE}\nstatus: unknown\n",
            ImportantEvents.aliveText(null, null, ZoneOffset.UTC, escapeActive = true),
        )
    }

    @Test
    fun anIncompleteStatusShowsNoCountThatMayBeTooLow() {
        val listed = List(25) { "policy:restriction:" + "r".repeat(150) + it }
        val status = ReportStatus(1_766_192_400_000, "1.0 (1)", true, 80, listed, 3, null, deviationsComplete = false)
        val alive = ImportantEvents.aliveText(status, 0, ZoneOffset.UTC)
        // The entries that were read are still listed (up to 20), under a line that says the list may miss some.
        val head = "battery: 80%\ndeviations: unknown (incomplete, at least 25)\n  ${listed[0]}\n"
        assertTrue(alive, alive.contains(head))
        assertTrue(alive, alive.contains("  ${listed[19]}\n  not listed: 5 more\nlast boot: "))
        assertFalse(alive.contains(listed[20]))
        assertTrue(alive.length < Config.TELEGRAM_MAX_MESSAGE_CHARS)
        // Nothing read as a deviation: no "0".
        val none = ImportantEvents.aliveText(status.copy(deviations = emptyList()), 0, ZoneOffset.UTC)
        assertTrue(none, none.contains("battery: 80%\ndeviations: unknown (incomplete)\nlast boot: "))
        assertFalse(none, none.contains("deviations: 0"))
        // Complete, the count; no list at all, unknown.
        val complete = status.copy(deviations = emptyList(), deviationsComplete = true)
        assertTrue(ImportantEvents.aliveText(complete, 0, ZoneOffset.UTC).contains("\ndeviations: 0\nlast boot: "))
        val unread = status.copy(deviations = null)
        assertTrue(ImportantEvents.aliveText(unread, 0, ZoneOffset.UTC).contains("\ndeviations: unknown\nlast boot: "))
    }

    @Test
    fun longDeviationIdsNeverPushTheLastLinesOutOfTheNotice() {
        // 20 ids of a long package name: all 20 would take the notice past the limit.
        val ids = List(20) { "policy:app:com.example." + "p".repeat(160) + "." + it }
        for (complete in listOf(true, false)) {
            val status =
                ReportStatus(1_766_192_400_000, "1.0 (1)", true, 80, ids, 3, null, deviationsComplete = complete)
            val alive = ImportantEvents.aliveText(status, 7, ZoneOffset.UTC)
            assertTrue("$complete ${alive.length}", alive.length <= Config.TELEGRAM_MAX_MESSAGE_CHARS)
            assertTrue("$complete", alive.endsWith("\nlast boot: unknown\nnew events: 7\n"))
            val listed = alive.lines().filter { it.startsWith("  policy:") }.map { it.trim() }
            // Whole ids only, in order, and the rest counted.
            assertEquals("$complete", ids.take(listed.size), listed)
            assertTrue("$complete", listed.size in 1 until ids.size)
            assertTrue(alive, alive.contains("\n  not listed: ${ids.size - listed.size} more\nlast boot: "))
            val line = if (complete) "deviations: 20" else "deviations: unknown (incomplete, at least 20)"
            assertTrue(alive, alive.contains("\n$line\n  ${ids[0]}\n"))
        }
        // Short ids that fit: all listed, no count line.
        val short = ReportStatus(1_766_192_400_000, "1.0 (1)", true, 80, ids.map { it.takeLast(30) }, 3, null)
        assertFalse(ImportantEvents.aliveText(short, 7, ZoneOffset.UTC).contains("not listed"))
    }

    @Test
    fun urgentKindsComeFirstAndNothingIsLeftOutSilently() {
        // An escape held back while 25 newer crashes came: its line is kept, the crashes left out are counted.
        val escape = event(EventKind.ESCAPE_STARTED, "crash_loop").copy(seq = 1)
        val crashes = List(25) { event(EventKind.CRASH, "c$it").copy(seq = it + 2L) }
        val alert = ImportantEvents.alertText(listOf(escape) + crashes, ZoneOffset.UTC)
        val lines = alert.trimEnd().lines()
        assertEquals("ElderShell: 26 important events", lines[0])
        assertEquals("not listed: CRASH x6", lines[1])
        assertTrue(alert, lines[2].contains("ESCAPE_STARTED crash_loop"))
        assertEquals(2 + 20, lines.size)
        assertTrue(alert.contains(" c24\n"))
        // Events no longer in the log (rotated out while the alert waited) are named by kind, urgent ones first.
        val earlier = ImportantEvents.alertText(
            crashes.takeLast(1),
            ZoneOffset.UTC,
            mapOf(EventKind.CRASH to 2, EventKind.UPDATE_BAD_VERSION to 1),
        )
        assertTrue(
            earlier,
            earlier.startsWith("ElderShell: 4 important events\nnot listed: UPDATE_BAD_VERSION x1, CRASH x2\n"),
        )
        assertEquals(
            "ElderShell: 1 important event\nnot listed: ESCAPE_STARTED x1\n",
            ImportantEvents.alertText(emptyList(), ZoneOffset.UTC, mapOf(EventKind.ESCAPE_STARTED to 1)),
        )
    }

    @Test
    fun anActiveEscapeIsSaidPlainlyNearTheBeginning() {
        assertEquals(
            "ElderShell: 1 important event\nCrash-loop escape active\nnot listed: ESCAPE_STARTED x1\n",
            ImportantEvents.alertText(emptyList(), ZoneOffset.UTC, mapOf(EventKind.ESCAPE_STARTED to 1), true),
        )
        val status = ReportStatus(1_766_192_400_000, "1.0 (1)", true, 80, emptyList(), 3, null)
        val active = ImportantEvents.aliveText(status.copy(escapeActive = true), 0, ZoneOffset.UTC).lines()
        assertEquals("Crash-loop escape active", active[1])
        assertFalse(ImportantEvents.aliveText(status, 0, ZoneOffset.UTC).contains("escape"))
        assertFalse(ImportantEvents.aliveText(status.copy(escapeActive = false), 0, ZoneOffset.UTC).contains("escape"))
    }
}
