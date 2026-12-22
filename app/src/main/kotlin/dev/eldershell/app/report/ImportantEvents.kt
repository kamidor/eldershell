package dev.eldershell.app.report

import dev.eldershell.app.Config
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.diag.LoggedEvent
import dev.eldershell.app.update.Updater
import java.time.ZoneId

/**
 * Which events of the log trigger an automatic alert, and the short texts of the alert and the daily alive notice.
 * Plain technical English, like the report; the texts carry only what the event log carries (kinds, ids, times).
 */
object ImportantEvents {
    /**
     * The kinds that alert. Not [EventKind.CALL_VOLUME_FAILED] and not [EventKind.GUARD_CORRECTION_FAILED]: they can
     * come once per boot on some phones and say nothing the daily report does not.
     */
    val KINDS = setOf(
        EventKind.CRASH,
        EventKind.ESCAPE_STARTED,
        EventKind.GUARD_SETUP_FAILED,
        EventKind.UPDATE_BAD_VERSION,
        EventKind.UPDATE_FAILED,
        EventKind.ANR,
        EventKind.NATIVE_CRASH,
    )

    /** These may pass the alert cool-down once per boot (never the daily cap): the phone lost its protection. */
    val URGENT_KINDS = setOf(EventKind.ESCAPE_STARTED, EventKind.UPDATE_BAD_VERSION)

    /**
     * True if [event] alerts. [EventKind.UPDATE_FAILED] alerts except the two entries the updater logs under that kind
     * for something that failed nothing: a run stopped after its download ([Updater.INSTALL_NOT_STARTED] as the second
     * word, as `eventLabel(kind, message)` tells it) and an attempt superseded by a higher version (`superseded_by=`).
     */
    fun isImportant(event: LoggedEvent): Boolean {
        if (event.kind !in KINDS) return false
        if (event.kind != EventKind.UPDATE_FAILED) return true
        val words = event.message.split(' ')
        return words.getOrNull(1) != Updater.INSTALL_NOT_STARTED && words.none { it.startsWith(SUPERSEDED) }
    }

    /**
     * The alert for [events] (oldest first) and [earlier]: important events counted by kind that are no longer in
     * the log (rotated out while the alert had to wait). At most [MAX_LINES] lines: the urgent kinds
     * ([URGENT_KINDS]) first, then the newest of the rest; what is left out, and [earlier], is summed up by kind with
     * counts, so an escape is never left out silently. [escapeActive]: a line [ESCAPE_ACTIVE] right after the first.
     */
    fun alertText(
        events: List<LoggedEvent>,
        zone: ZoneId,
        earlier: Map<EventKind, Int> = emptyMap(),
        escapeActive: Boolean = false,
    ): String = buildString {
        val total = events.size + earlier.values.sum()
        append("ElderShell: ").append(total).append(" important event")
        if (total != 1) append('s')
        append('\n')
        if (escapeActive) append(ESCAPE_ACTIVE).append('\n')
        val urgent = events.filter { it.kind in URGENT_KINDS }.takeLast(MAX_LINES)
        val rest = events.filter { it.kind !in URGENT_KINDS }.takeLast(MAX_LINES - urgent.size)
        val omitted = (events - urgent.toSet() - rest.toSet()).groupingBy { it.kind }.eachCount()
        val summary = (omitted.keys + earlier.keys).associateWith { (omitted[it] ?: 0) + (earlier[it] ?: 0) }
            .entries.sortedWith(compareBy({ it.key !in URGENT_KINDS }, { it.key.name }))
        if (summary.isNotEmpty()) {
            append("not listed: ")
            append(summary.joinToString(", ") { "${it.key.name} x${it.value}" })
            append('\n')
        }
        for (entry in urgent + rest) {
            append(EventRing.formatWall(entry.wallMillis, zone)).append(' ').append(entry.kind.name)
            if (entry.repeats > 1) append(" x").append(entry.repeats)
            if (entry.message.isNotEmpty()) append(' ').append(entry.message.take(MAX_MESSAGE_CHARS))
            append('\n')
        }
    }

    /**
     * Formats the periodic alive notice: app, guard, battery, deviations, last boot and the number of log entries since
     * the last report ([newEvents]; null: unknown), with [ESCAPE_ACTIVE] right after the first line while
     * [escapeActive] or [ReportStatus.escapeActive]. The deviations are listed whole, at most [MAX_LINES] and only as
     * many as keep the notice within [Config.TELEGRAM_MAX_MESSAGE_CHARS] with its last two lines; a line counts those
     * left out. Without a readable status: `ElderShell alive` without a timestamp, [ESCAPE_ACTIVE] while
     * [escapeActive], and `status: unknown`.
     */
    fun aliveText(status: ReportStatus?, newEvents: Int?, zone: ZoneId, escapeActive: Boolean = false): String =
        buildString {
            append("ElderShell alive")
            if (status == null) {
                append('\n')
                if (escapeActive) append(ESCAPE_ACTIVE).append('\n')
                append("status: unknown\n")
                return@buildString
            }
            append(' ').append(EventRing.formatWall(status.createdWallMillis, zone)).append('\n')
            if (escapeActive || status.escapeActive == true) append(ESCAPE_ACTIVE).append('\n')
            append("app: ").append(status.appVersion).append('\n')
            append("guard running: ").append(yesNo(status.guardRunning)).append('\n')
            append("battery: ").append(status.batteryPercent?.let { "$it%" } ?: UNKNOWN).append('\n')
            append(status.deviationsLine()).append('\n')
            val tail = "last boot: " + (status.bootWallMillis?.let { EventRing.formatWall(it, zone) } ?: UNKNOWN) +
                "\nnew events: " + (newEvents?.toString() ?: UNKNOWN) + "\n"
            val ids = status.deviations.orEmpty()
            val shown = listedIds(ids, Config.TELEGRAM_MAX_MESSAGE_CHARS - length - tail.length)
            shown.forEach { append("  ").append(it).append('\n') }
            if (shown.size < ids.size) append("  not listed: ").append(ids.size - shown.size).append(" more\n")
            append(tail)
        }

    /**
     * The first of [ids] (at most [MAX_LINES]) whose lines fit in [budget] characters, whole ones only; where some are
     * left out, the budget keeps room for the line that counts them.
     */
    private fun listedIds(ids: List<String>, budget: Int): List<String> {
        val all = ids.take(MAX_LINES)
        if (all.size == ids.size && all.sumOf { it.length + 3L } <= budget) return all
        var left = budget.toLong() - NOT_LISTED_RESERVE
        return all.takeWhile { id -> (left - (id.length + 3)).also { left = it } >= 0 }
    }

    private fun yesNo(value: Boolean?) = when (value) {
        true -> "yes"
        false -> "no"
        null -> UNKNOWN
    }

    /** The line that says the crash-loop escape is active now (its restrictions are lifted). */
    const val ESCAPE_ACTIVE = "Crash-loop escape active"

    private const val SUPERSEDED = "superseded_by="
    private const val UNKNOWN = "unknown"
    private const val MAX_LINES = 20
    private const val MAX_MESSAGE_CHARS = 120

    /** The longest line "  not listed: N more" (with its line break) for any list size. */
    private const val NOT_LISTED_RESERVE = 40
}
