package dev.eldershell.app.report

import dev.eldershell.app.diag.ArchiveEntry
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.LoggedEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class ReportBuilderTest {
    private val utc = ZoneId.of("UTC")

    // 18.12.2026 10:00:00 UTC.
    private val t0 = 1_797_588_000_000L

    private val status = ReportStatus(
        createdWallMillis = t0 + 3_600_000,
        appVersion = "0.3.0 (3) abc1234 debug",
        guardRunning = true,
        batteryPercent = 57,
        deviations = listOf("policy:restriction:no_wifi", "guard:guard"),
        bootCount = 12,
        bootWallMillis = t0 - 61_000,
        deviationsComplete = true,
    )

    private fun event(seq: Long, kind: EventKind, message: String, at: Long, repeats: Int = 1, first: Long = at) =
        LoggedEvent(at, at - t0 + 61_000, 12, kind, message, repeats = repeats, firstWallMillis = first, seq = seq)

    private val archive = listOf(
        ArchiveEntry.Event(event(1, EventKind.BOOT, "locked", t0)),
        ArchiveEntry.Lost(2, 4, t0 + 60_000),
        ArchiveEntry.Event(event(5, EventKind.ENFORCE_FAILED, "restriction:no_wifi", t0 + 60_000, 3, t0 + 1_000)),
        ArchiveEntry.Restarted(5, 1, t0 + 120_000),
        ArchiveEntry.Event(event(1, EventKind.CRASH, "java.lang.IllegalStateException @ a.B.c:1", t0 + 120_000)),
    )

    @Test
    fun fullReport() {
        val report = ReportBuilder.build(status, archive, null, utc)
        assertEquals(
            """
            ElderShell report v1
            created: 18.12.2026 11:00:00 UTC
            app: 0.3.0 (3) abc1234 debug
            guard running: yes
            battery: 57%
            deviations: 2
              policy:restriction:no_wifi
              guard:guard
            last boot: no. 12, 18.12.2026 09:58:59
            events: 5 entries (archive, oldest first)
            #1 18.12.2026 10:00:00 boot=12 up=0:01:01 BOOT x1 locked
            -- 3 entries lost (#2-#4)
            #5 18.12.2026 10:01:00 boot=12 up=0:02:01 ENFORCE_FAILED x3 (first 18.12.2026 10:00:01) restriction:no_wifi
            -- numbering went back to #1 (seen up to #5)
            #1 18.12.2026 10:02:00 boot=12 up=0:03:01 CRASH x1 java.lang.IllegalStateException @ a.B.c:1

            """.trimIndent(),
            report.text(),
        )
        assertEquals("ElderShell report 18.12.2026 11:00:00", report.subject)
        assertEquals(0, report.omittedEntries())
        assertEquals(5L, report.highestSeq)
        assertEquals(report.text(), report.text(100_000))
        assertEquals(status.createdWallMillis, report.createdWallMillis)
    }

    @Test
    fun unknownStatusAndNoEvents() {
        val unknown = ReportStatus(t0, "0.3.0 (3) abc1234 release", null, null, null, null, null)
        assertEquals(
            """
            ElderShell report v1
            created: 18.12.2026 10:00:00 UTC
            app: 0.3.0 (3) abc1234 release
            guard running: unknown
            battery: unknown
            deviations: unknown
            last boot: no. unknown, unknown
            events: unavailable

            """.trimIndent(),
            ReportBuilder.build(unknown, null, null, utc).text(10),
        )
    }

    @Test
    fun anIncompleteStatusShowsNoCountThatMayBeTooLow() {
        val incomplete = status.copy(deviationsComplete = false)
        assertEquals(
            """
            ElderShell report v1
            created: 18.12.2026 11:00:00 UTC
            app: 0.3.0 (3) abc1234 debug
            guard running: yes
            battery: 57%
            deviations: unknown (incomplete, at least 2)
              policy:restriction:no_wifi
              guard:guard
            last boot: no. 12, 18.12.2026 09:58:59
            events: unavailable

            """.trimIndent(),
            ReportBuilder.build(incomplete, null, null, utc).text(),
        )
        val none = ReportBuilder.build(incomplete.copy(deviations = emptyList()), null, null, utc).text()
        assertTrue(none, none.contains("battery: 57%\ndeviations: unknown (incomplete)\nlast boot: "))
        // The size limit still keeps the whole status.
        val many = (1L..2000).map { ArchiveEntry.Event(event(it, EventKind.BOOT, "x".repeat(600), t0 + it)) }
        val report = ReportBuilder.build(incomplete, many, null, utc)
        assertTrue(report.text(150_000).length <= 150_000)
        assertTrue(report.text(10).startsWith(report.status))
    }

    @Test
    fun withoutArchiveTheLogStandsIn() {
        val text = ReportBuilder.build(
            status.copy(guardRunning = false, deviations = emptyList()),
            null,
            listOf(event(7, EventKind.BOOT, "", t0)),
            utc,
        ).text()
        assertTrue(text, text.contains("guard running: no\n"))
        assertTrue(text, text.contains("deviations: 0\nlast boot:"))
        assertTrue(
            text,
            text.endsWith(
                "events: 1 entries (log, archive unavailable, oldest first)\n" +
                    "#7 18.12.2026 10:00:00 boot=12 up=0:01:01 BOOT x1\n",
            ),
        )
    }

    @Test
    fun theOldestEventsGoFirstWhenTooLong() {
        val many = (1L..2000).map { ArchiveEntry.Event(event(it, EventKind.BOOT, "x".repeat(600), t0 + it)) }
        val report = ReportBuilder.build(status, many, null, utc)
        assertEquals(0, report.omittedEntries())
        assertEquals(2000L, report.highestSeq)
        val text = report.text(150_000)
        assertTrue(text.length <= 150_000)
        // Lines of about 680 characters: some 220 fit.
        val omitted = report.omittedEntries(150_000)
        assertTrue("$omitted", omitted in 1700..1850)
        val lines = text.lines()
        assertEquals("ElderShell report v1", lines.first())
        assertTrue(text.contains("events: 2000 entries (archive, oldest first), $omitted oldest left out"))
        // The newest is in, the kept ones are in order.
        assertTrue(lines[lines.size - 2].startsWith("#2000 "))
        val kept = lines.filter { it.startsWith("#") }.map { it.substringBefore(' ').drop(1).toLong() }
        assertEquals(((2001 - kept.size).toLong()..2000L).toList(), kept)
        // Even a tiny limit keeps the status.
        assertTrue(report.text(10).startsWith(report.status))
        assertEquals(2000, report.omittedEntries(10))
    }

    @Test
    fun theDocumentCarriesTheMarkOfTheEntriesItWasBuiltFrom() {
        // The archive's last event (after a restarted numbering: #1, not the higher #5 before it).
        val log = listOf(event(7, EventKind.BOOT, "b", t0), event(8, EventKind.CRASH, "c", t0 + 1_000, repeats = 2))
        val fromArchive = ReportDocument.build(status, archive, log, utc)
        assertEquals(Watermark.of((archive.last() as ArchiveEntry.Event).event), fromArchive.mark)
        assertEquals(ReportBuilder.build(status, archive, log, utc).eventLines, fromArchive.report.eventLines)
        // It carries the status it was built from (the runner's deviation decision and fingerprint come from it).
        assertEquals(status, fromArchive.status)
        // Without the archive the log's newest entry, with its repeats.
        assertEquals(Watermark.of(log.last()), ReportDocument.build(status, null, log, utc).mark)
        assertEquals(Watermark.NONE, ReportDocument.build(status, null, null, utc).mark)
        assertEquals(Watermark.NONE, ReportDocument.build(status, emptyList(), log, utc).mark)
    }
}

class SharePlannerTest {
    private val report = Report(
        subject = "ElderShell report 18.12.2026 11:00:00",
        status = "ElderShell report v1\nbattery: 57%\n",
        eventsSource = "archive",
        eventLines = (1..100).map { "#$it 18.12.2026 10:00:00 boot=12 up=0:01:01 BOOT x1 " + "y".repeat(100) },
        createdWallMillis = 0,
        highestSeq = 100,
    )

    private class Files(private val answer: () -> String?) : ReportFileStore {
        var written: String? = null
        override fun write(text: String): String? {
            written = text
            return answer()
        }
    }

    @Test
    fun theWholeReportGoesIntoTheFileAndOnlyTheStatusIntoTheMessage() {
        val uri = "content://dev.eldershell.app.report/reports/eldershell-report.txt"
        val files = Files { uri }
        val request = SharePlanner.plan(report, files, 2_000)
        assertEquals(report.text(), files.written)
        assertEquals(uri, request.attachmentUri)
        assertEquals(report.status, request.text)
        assertTrue(request.text.none { it == '#' })
        assertEquals(report.subject, request.subject)
    }

    @Test
    fun withoutAFileTheCappedTextIsSent() {
        for (files in listOf(Files { null }, Files { throw java.io.IOException("ENOSPC") })) {
            val request = SharePlanner.plan(report, files, 2_000)
            assertEquals(null, request.attachmentUri)
            assertEquals(report.text(2_000), request.text)
            assertTrue(request.text.length <= 2_000)
            assertTrue(request.text.contains("oldest left out (size limit)"))
        }
    }
}

class ReportFileAgeTest {
    @Test
    fun aFileIsStaleOnlyAfterTheGracePeriodEitherWay() {
        val grace = 600_000L
        assertFalse(ReportFileAge.isStale(1_000_000, 1_000_000 + grace - 1, grace))
        assertTrue(ReportFileAge.isStale(1_000_000, 1_000_000 + grace, grace))
        // The clock went back by more than the grace period.
        assertTrue(ReportFileAge.isStale(1_000_000 + grace, 1_000_000, grace))
        assertFalse(ReportFileAge.isStale(1_000_001, 1_000_000, grace))
        // Grace 0: every file.
        assertTrue(ReportFileAge.isStale(1_000_001, 1_000_000, 0))
    }

    @Test
    fun afterABootOnlyFilesSharedSinceKeepTheirGracePeriod() {
        val grace = 600_000L
        // 30 s after the boot: a file older than that predates the boot and goes, a younger one stays.
        val bound = ReportFileAge.afterBoot(30_000, grace)
        assertEquals(30_000L, bound)
        assertTrue(ReportFileAge.isStale(1_000_000, 1_000_000 + 30_000, bound))
        assertFalse(ReportFileAge.isStale(1_000_000, 1_000_000 + 10_000, bound))
        // Long after the boot the usual grace period applies.
        assertEquals(grace, ReportFileAge.afterBoot(3_600_000, grace))
        assertEquals(0L, ReportFileAge.afterBoot(-5, grace))
    }
}
