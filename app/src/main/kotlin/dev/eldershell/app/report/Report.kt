package dev.eldershell.app.report

import dev.eldershell.app.diag.ArchiveEntry
import dev.eldershell.app.diag.EventArchive
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.diag.LoggedEvent
import java.time.ZoneId

/** The phone's state for the report. Null: could not be read (printed as "unknown"). */
data class ReportStatus(
    val createdWallMillis: Long,
    /** Version name, code, commit and build type, as `Events.buildVersion`. */
    val appVersion: String,
    val guardRunning: Boolean?,
    val batteryPercent: Int?,
    /** The admin area's deviations as `area:key` (policy ids may name packages), in its order. */
    val deviations: List<String>?,
    /** `Settings.Global.BOOT_COUNT` of the running boot. */
    val bootCount: Int?,
    /** Wall time the phone was switched on (now minus the time since boot). */
    val bootWallMillis: Long?,
    /** True while the crash-loop escape is active now; null: unknown (the runner fills it in from its own probe). */
    val escapeActive: Boolean? = null,
    /**
     * Every input that can drop an entry from [deviations] when its read fails was read (`admin.deviationInputsRead`);
     * false: an entry missing from [deviations] may only be unread, so the list cannot show a recovery.
     */
    val deviationsComplete: Boolean = false,
) {
    /**
     * The deviations line of the alive notice and the report, without its line break: the count, "unknown" without a
     * list, and for a list that is not complete ([deviationsComplete]) "unknown (incomplete)" with the number listed
     * as a lower bound, as entries may be missing from it.
     */
    fun deviationsLine(): String {
        val list = deviations ?: return "deviations: unknown"
        return when {
            deviationsComplete -> "deviations: ${list.size}"
            list.isEmpty() -> "deviations: unknown (incomplete)"
            else -> "deviations: unknown (incomplete, at least ${list.size})"
        }
    }
}

/**
 * A finished report. [status] is the first line with the format version and the status lines (each ending with a
 * line break); [eventLines] the events, oldest first, from [eventsSource] ("archive", or the log when the archive is
 * unavailable; null: no events readable). Each target takes the [text] that fits it.
 */
data class Report(
    val subject: String,
    val status: String,
    val eventsSource: String?,
    val eventLines: List<String>,
    val createdWallMillis: Long,
    /** Highest running number among the events; 0 if none. Lets a target skip a report it already sent. */
    val highestSeq: Long,
) {
    /**
     * The whole report as text, at most [maxChars] characters: beyond that the oldest events are left out, with a
     * note; the status always stays.
     */
    fun text(maxChars: Int = Int.MAX_VALUE): String {
        if (eventsSource == null) return status + "events: unavailable\n"
        val kept = keptLines(maxChars)
        val omitted = eventLines.size - kept
        return buildString {
            append(status).append(eventsHeader())
            if (omitted > 0) append(", $omitted oldest left out (size limit)")
            append('\n')
            for (line in eventLines.takeLast(kept)) append(line).append('\n')
        }
    }

    /** Events [text] leaves out at [maxChars]. */
    fun omittedEntries(maxChars: Int = Int.MAX_VALUE): Int =
        if (eventsSource == null) 0 else eventLines.size - keptLines(maxChars)

    private fun eventsHeader() = "events: ${eventLines.size} entries ($eventsSource, oldest first)"

    // Newest first into the budget. The note on left-out events is counted at its longest.
    private fun keptLines(maxChars: Int): Int {
        var budget = maxChars.toLong() - status.length - eventsHeader().length - OMITTED_NOTE_RESERVE
        var kept = 0
        for (line in eventLines.asReversed()) {
            if (line.length + 1 > budget) break
            budget -= line.length + 1
            kept++
        }
        return kept
    }

    private companion object {
        // Room for ", N oldest left out (size limit)" and the line break.
        const val OMITTED_NOTE_RESERVE = 48
    }
}

/**
 * Builds the report: status and archive as plain technical text (English, ASCII digits, times in the zone given). The
 * first line names the format version; change [FORMAT_VERSION] when the layout changes. Contains what the event log
 * contains (ids, package names, class names, times) and no names, numbers or message texts.
 */
object ReportBuilder {
    const val FORMAT_VERSION = 1
    private const val FIRST_LINE = "ElderShell report v$FORMAT_VERSION"

    /**
     * [archive]: the archive, oldest first; null if unavailable, then [log] (the event log) stands in, also null if
     * that is unavailable too.
     */
    fun build(status: ReportStatus, archive: List<ArchiveEntry>?, log: List<LoggedEvent>?, zone: ZoneId): Report {
        val head = buildString {
            append(FIRST_LINE).append('\n')
            append("created: ").append(EventRing.formatWall(status.createdWallMillis, zone)).append(' ')
                .append(zone.id).append('\n')
            append("app: ").append(status.appVersion).append('\n')
            append("guard running: ").append(yesNo(status.guardRunning)).append('\n')
            append("battery: ").append(status.batteryPercent?.let { "$it%" } ?: UNKNOWN).append('\n')
            append(status.deviationsLine()).append('\n')
            status.deviations?.forEach { append("  ").append(it).append('\n') }
            append("last boot: ")
            append(status.bootCount?.let { "no. $it" } ?: "no. $UNKNOWN").append(", ")
            append(status.bootWallMillis?.let { EventRing.formatWall(it, zone) } ?: UNKNOWN).append('\n')
        }
        val (source, lines, highest) = when {
            archive != null -> Triple(
                "archive",
                archive.map { EventArchive.describe(it, zone) },
                archive.maxOfOrNull { (it as? ArchiveEntry.Event)?.event?.seq ?: 0 } ?: 0,
            )
            log != null -> Triple(
                "log, archive unavailable",
                log.map { EventArchive.describe(it, zone) },
                log.maxOfOrNull { it.seq } ?: 0,
            )
            else -> Triple(null, emptyList(), 0L)
        }
        return Report(
            subject = "ElderShell report ${EventRing.formatWall(status.createdWallMillis, zone)}",
            status = head,
            eventsSource = source,
            eventLines = lines,
            createdWallMillis = status.createdWallMillis,
            highestSeq = highest,
        )
    }

    private fun yesNo(value: Boolean?) = when (value) {
        true -> "yes"
        false -> "no"
        null -> UNKNOWN
    }

    private const val UNKNOWN = "unknown"
}

/**
 * The report document and the mark of the event log it covers ([ReportRunner] commits it once the document was
 * delivered): taken from the same entries the document's lines were built from, so it never covers an entry the
 * document does not hold, nor misses one it does. [status] is the status the document was built from (null: not
 * known); the runner decides on a deviation-only document and stores its fingerprint from it.
 */
class ReportDocument(val report: Report, val mark: Watermark, val status: ReportStatus? = null) {
    companion object {
        /**
         * [ReportBuilder.build] with its mark: the archive's newest event (its last one; the archive is oldest first)
         * when the archive is used, else the newest entry of [log]. Pure.
         */
        fun build(status: ReportStatus, archive: List<ArchiveEntry>?, log: List<LoggedEvent>?, zone: ZoneId) =
            ReportDocument(
                ReportBuilder.build(status, archive, log, zone),
                if (archive != null) {
                    val last = archive.lastOrNull { it is ArchiveEntry.Event } as ArchiveEntry.Event?
                    last?.let { Watermark.of(it.event) } ?: Watermark.NONE
                } else {
                    Watermark.newest(log.orEmpty())
                },
                status,
            )
    }
}
