package dev.eldershell.app.diag

import dev.eldershell.app.policy.logWarning
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/** What "Delete all events" achieved. */
enum class ClearOutcome {
    CLEARED,

    /** The log could not be emptied: log and archive are as before. */
    NOTHING_DELETED,

    /** The log was emptied, the archive still holds its entries; clearing again finishes it. */
    PARTLY_DELETED,
}

/** One entry of the archive: an event of the log, or a note the archive made about the numbering. */
sealed interface ArchiveEntry {
    data class Event(val event: LoggedEvent) : ArchiveEntry

    /**
     * The numbers [firstSeq] to [lastSeq] never reached the archive: the log dropped them before a transfer, or its
     * storage was lost. [wallMillis]: time of the entry after the gap.
     */
    data class Lost(val firstSeq: Long, val lastSeq: Long, val wallMillis: Long) : ArchiveEntry {
        val count: Long get() = lastSeq - firstSeq + 1
    }

    /**
     * The log's numbering went back: number [seq] came again although the archive had already seen up to
     * [highestSeq] (the log's storage was lost). The entries before and after are both kept.
     */
    data class Restarted(val highestSeq: Long, val seq: Long, val wallMillis: Long) : ArchiveEntry
}

/**
 * The archive: [entries] oldest first; [highestSeq] the highest running number it has seen, transferred or deleted
 * with "Delete all events". It survives the deletion and lets the log's counter rise again after a loss.
 */
data class ArchiveState(val highestSeq: Long = 0, val entries: List<ArchiveEntry> = emptyList())

/** Pure parts of the archive: transfer from the log, file format. */
object EventArchive {
    private const val HEADER = "a1"
    private const val EVENT = "E"
    private const val LOST = "L"
    private const val RESTARTED = "R"

    /**
     * Takes the entries of the log ([log], oldest first) over into [state]; the result keeps the newest [capacity]
     * entries. Idempotent: the same log again changes nothing, also if it holds a number twice (a corrupt block, or
     * the end of the number range).
     * - A number above everything seen is a new entry; numbers skipped before it become one [ArchiveEntry.Lost].
     * - A number already seen updates its entry if it is the same entry counted further (more repeats), wherever that
     *   entry is in the archive; an older state of it (fewer repeats, from a log write that never got stored) does not.
     * - Otherwise the numbering went back: an [ArchiveEntry.Restarted] note, then the entry; the old ones stay. Entries
     *   after such a note continue it until the numbers are above everything seen again.
     * [capacity] must be at least twice the log's size (every entry may come with a note), or entries pushed out
     * would count as new again.
     */
    fun merge(state: ArchiveState, log: List<LoggedEvent>, capacity: Int): ArchiveState {
        val out = state.entries.toMutableList()
        var highest = state.highestSeq
        for (event in log) {
            if (!EventRing.isSeq(event.seq)) continue
            val segmentStart = out.indexOfLast { it is ArchiveEntry.Restarted } + 1
            val restart = out.getOrNull(segmentStart - 1) as? ArchiveEntry.Restarted
            if (event.seq > highest) {
                addAfterGap(out, highest, event)
                highest = event.seq
                continue
            }
            val index = (out.size - 1 downTo segmentStart).firstOrNull {
                (out[it] as? ArchiveEntry.Event)?.event?.seq == event.seq
            }
            val existing = index?.let { (out[it] as ArchiveEntry.Event).event }
            val segmentHigh = restart?.let { r ->
                maxOf(r.seq - 1, out.subList(segmentStart, out.size).maxOfOrNull { seqOf(it) } ?: 0)
            }
            when {
                existing != null && existing.sameEntryAs(event) ->
                    if (event.repeats > existing.repeats) out[index] = ArchiveEntry.Event(event)
                else -> {
                    // Already archived, before a later note, under a number used twice or out of order: updated,
                    // never added again.
                    val same = out.indexOfLast { (it as? ArchiveEntry.Event)?.event?.sameEntryAs(event) == true }
                    when {
                        same >= 0 -> if (event.repeats > (out[same] as ArchiveEntry.Event).event.repeats) {
                            out[same] = ArchiveEntry.Event(event)
                        }
                        existing == null && segmentHigh != null && event.seq > segmentHigh ->
                            addAfterGap(out, segmentHigh, event)
                        else -> {
                            out += ArchiveEntry.Restarted(highest, event.seq, event.wallMillis)
                            out += ArchiveEntry.Event(event)
                        }
                    }
                }
            }
        }
        return state.copy(highestSeq = highest, entries = out.takeLast(capacity.coerceAtLeast(1)))
    }

    /** After "Delete all events": nothing kept, every number up to [highestSeq] counts as seen (an invalid one as none). */
    fun cleared(highestSeq: Long): ArchiveState = ArchiveState(highestSeq.takeIf(EventRing::isCounter) ?: 0)

    private fun addAfterGap(out: MutableList<ArchiveEntry>, before: Long, event: LoggedEvent) {
        if (event.seq > before + 1) out += ArchiveEntry.Lost(before + 1, event.seq - 1, event.wallMillis)
        out += ArchiveEntry.Event(event)
    }

    private fun seqOf(entry: ArchiveEntry): Long = (entry as? ArchiveEntry.Event)?.event?.seq ?: 0

    /**
     * One entry as a line of plain technical text (English, times in [zone], ASCII digits), for the report and the
     * debug dump: `#12 18.12.2026 14:10:00 boot=12 up=3:25:45 BOOT x2 (first 18.12.2026 14:00:00) locked`.
     */
    fun describe(entry: ArchiveEntry, zone: ZoneId): String = when (entry) {
        is ArchiveEntry.Event -> describe(entry.event, zone)
        is ArchiveEntry.Lost -> "-- ${entry.count} entries lost (#${entry.firstSeq}-#${entry.lastSeq})"
        is ArchiveEntry.Restarted -> "-- numbering went back to #${entry.seq} (seen up to #${entry.highestSeq})"
    }

    /** One event of the log as in [describe]. */
    fun describe(event: LoggedEvent, zone: ZoneId): String = buildString {
        append('#').append(event.seq).append(' ').append(EventRing.formatWall(event.wallMillis, zone))
        append(" boot=").append(if (event.bootCount >= 0) event.bootCount.toString() else "?")
        append(" up=").append(uptime(event.elapsedMillis))
        append(' ').append(event.kind.name).append(" x").append(event.repeats)
        if (event.repeats > 1) {
            append(" (first ").append(EventRing.formatWall(event.firstWallMillis, zone)).append(')')
        }
        if (event.message.isNotEmpty()) append(' ').append(event.message)
    }

    private fun uptime(millis: Long): String {
        val s = millis.coerceAtLeast(0) / 1000
        return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }

    fun format(state: ArchiveState): String = buildString {
        append(HEADER).append('\t').append(state.highestSeq.takeIf(EventRing::isCounter) ?: 0)
        for (entry in state.entries) {
            append('\n')
            when (entry) {
                is ArchiveEntry.Event -> {
                    append(EVENT).append('\t')
                    EventRing.appendLine(this, entry.event)
                }
                is ArchiveEntry.Lost ->
                    append(LOST).append('\t').append(entry.firstSeq).append('\t').append(entry.lastSeq).append('\t')
                        .append(entry.wallMillis)
                is ArchiveEntry.Restarted ->
                    append(RESTARTED).append('\t').append(entry.highestSeq).append('\t').append(entry.seq)
                        .append('\t').append(entry.wallMillis)
            }
        }
    }

    /**
     * Total: an unknown header or garbage gives an empty archive; unreadable lines are skipped; at most the newest
     * [capacity] entries. Numbers out of range (see [EventRing.MAX_SEQ]) count as unreadable; an unreadable highest
     * number in the header is dropped, the entries are kept.
     */
    fun parse(text: String?, capacity: Int = Int.MAX_VALUE): ArchiveState {
        if (text == null) return ArchiveState()
        val lines = text.lineSequence()
        val header = lines.firstOrNull()?.split('\t') ?: return ArchiveState()
        if (header.size != 2 || header[0] != HEADER) return ArchiveState()
        val highest = header[1].toLongOrNull()?.takeIf(EventRing::isCounter) ?: 0
        val entries = lines.drop(1).mapNotNull(::parseEntry).toList().takeLast(capacity.coerceAtLeast(1))
        return ArchiveState(highestSeq = maxOf(highest, entries.maxOfOrNull(::seqOf) ?: 0), entries = entries)
    }

    private fun parseEntry(line: String): ArchiveEntry? {
        val type = line.substringBefore('\t', "")
        val rest = line.substringAfter('\t', "")
        return when (type) {
            EVENT -> EventRing.parseLine(rest)?.let { ArchiveEntry.Event(it) }
            LOST -> longs(rest)?.takeIf { EventRing.isSeq(it[0]) && EventRing.isSeq(it[1]) && it[1] >= it[0] }
                ?.let { ArchiveEntry.Lost(it[0], it[1], it[2]) }
            RESTARTED -> longs(rest)?.takeIf { EventRing.isCounter(it[0]) && EventRing.isSeq(it[1]) }
                ?.let { ArchiveEntry.Restarted(it[0], it[1], it[2]) }
            else -> null
        }
    }

    private fun longs(fields: String): List<Long>? {
        val f = fields.split('\t')
        if (f.size != 3) return null
        return f.map { it.toLongOrNull() ?: return null }
    }
}

/** A whole text file, replaced atomically. Implementations may throw; [EventArchiver] catches. */
interface TextFile {
    /** The content, or null if the file does not exist (or is too large to be the archive). */
    fun read(): String?

    /** Replaces the content; false if that failed (the old content is then still there). */
    fun write(text: String): Boolean

    fun delete(): Boolean
}

/**
 * The archive of the event log: its own file, the newest [capacity] entries (at least twice the log's size). Fed from
 * [log] by [transfer]: on every app start ([transferLater] from `Events.install`) and when [afterRecord] finds
 * [transferEvery] new log entries since the last attempt. Only the normal write path calls [afterRecord]; the crash path
 * and synchronous records never reach this class, and [EventLog] holds no reference to it. Never throws: a failure
 * leaves the archive as it was (or off), never the log.
 */
class EventArchiver(
    private val file: TextFile,
    private val log: EventLog,
    private val background: Executor,
    capacity: Int,
    private val transferEvery: Int,
) {
    private val capacity = capacity.coerceAtLeast(2 * EventRing.CAPACITY)
    private val lock = ReentrantLock()

    // The archive as last read or written; null: read the file again.
    private var state: ArchiveState? = null

    // Highest number deleted by "Delete all events" in this process: an archive read again (one that could not be
    // emptied but was deleted, or not even that) never counts those numbers as lost. Only goes up.
    private var clearedUpTo = 0L

    // The log's record count ([EventLog.recorded]) when the last transfer started, failed or not; -1 before the
    // first. A count, not the running numbers: those can stand still (repeats, the end of the range) or go back.
    @Volatile private var attemptedRecords = -1L
    private val checkQueued = AtomicBoolean(false)

    /** Queues a [transfer] on the background executor. */
    fun transferLater() {
        try {
            background.execute { transfer() }
        } catch (t: Throwable) {
            logWarning("archive: could not schedule transfer", t)
        }
    }

    /**
     * After an entry was recorded on the normal path: once the log recorded [transferEvery] entries since the last
     * attempt (synchronous ones and crashes included), a transfer in the background. At most one waits at a time.
     */
    fun afterRecord() {
        if (!due()) return
        if (!checkQueued.compareAndSet(false, true)) return
        try {
            background.execute {
                checkQueued.set(false)
                if (due()) transfer()
            }
        } catch (t: Throwable) {
            checkQueued.set(false)
            logWarning("archive: could not schedule check", t)
        }
    }

    /** Takes the log over now (blocks: file IO). False if the archive could not be read or written. */
    fun transfer(): Boolean = try {
        lock.lock()
        try {
            transferLocked().stored
        } finally {
            lock.unlock()
        }
    } catch (t: Throwable) {
        // A throwing read has left [state] null: the next use reads the file again.
        logWarning("archive: transfer failed", t)
        false
    }

    /**
     * The archive after a transfer, oldest first; null if it cannot be read. Blocks: call it off the main thread.
     * If the transfer cannot be written (storage full), the archive with the log taken over all the same, in memory
     * only: the next transfer tries to write it again. If the log cannot be read, the archive as stored.
     */
    fun entries(): List<ArchiveEntry>? = try {
        lock.lock()
        try {
            val transferred = try {
                transferLocked().archive
            } catch (t: Throwable) {
                logWarning("archive: transfer before reading failed", t)
                null
            }
            (transferred ?: current()).entries
        } finally {
            lock.unlock()
        }
    } catch (t: Throwable) {
        logWarning("archive: read failed", t)
        null
    }

    /**
     * "Delete all events": empties the log, stored, and only then the archive; the running number goes on, also above
     * what only the archive had seen. [ClearOutcome.NOTHING_DELETED] if the log could not be emptied (log and archive
     * stay as they are), [ClearOutcome.PARTLY_DELETED] if the log was emptied but the archive could not be.
     */
    fun clear(): ClearOutcome {
        var logCleared = false
        return try {
            lock.lock()
            try {
                val seen = try {
                    current().highestSeq
                } catch (t: Throwable) {
                    0L
                }
                // Lock order: this lock, then the log's IO lock and its lock (inside [EventLog.clear]).
                val last = log.clear(seen) ?: return ClearOutcome.NOTHING_DELETED
                logCleared = true
                val cleared = EventArchive.cleared(maxOf(last, seen))
                clearedUpTo = maxOf(clearedUpTo, cleared.highestSeq)
                state = null
                val emptied = if (write(cleared)) {
                    state = cleared
                    true
                } else {
                    // A full archive must not outlive "Delete all": without the file it starts empty. The small empty
                    // archive is tried once more in the space that frees, so its highest number survives a restart.
                    logWarning("archive: clear failed, deleting")
                    file.delete().also { deleted -> if (deleted && write(cleared)) state = cleared }
                }
                if (emptied) ClearOutcome.CLEARED else ClearOutcome.PARTLY_DELETED
            } finally {
                lock.unlock()
            }
        } catch (t: Throwable) {
            logWarning("archive: clear failed", t)
            if (logCleared) ClearOutcome.PARTLY_DELETED else ClearOutcome.NOTHING_DELETED
        }
    }

    // Caller holds [lock]. Throws if the file cannot be read.
    private fun current(): ArchiveState = state ?: EventArchive.parse(file.read(), capacity).let {
        if (it.highestSeq < clearedUpTo) it.copy(highestSeq = clearedUpTo) else it
    }.also { state = it }

    // Caller holds [lock]. False instead of throwing.
    private fun write(next: ArchiveState): Boolean = try {
        file.write(EventArchive.format(next))
    } catch (t: Throwable) {
        logWarning("archive: write failed", t)
        false
    }

    // Before the first attempt the start transfer is still to come.
    private fun due(): Boolean {
        val attempted = attemptedRecords
        return attempted >= 0 && log.recorded() - attempted >= transferEvery
    }

    /** [archive] with the log taken over as far as it could be read; [stored]: that is what the file holds now. */
    private class Transfer(val archive: ArchiveState, val stored: Boolean)

    // Caller holds [lock]. Throws if the file cannot be read.
    private fun transferLocked(): Transfer {
        // Set first: a failing attempt still waits for the next [transferEvery] records before it is tried again.
        attemptedRecords = log.recorded()
        val before = current()
        // Raises the log's counter to what the archive has seen, stored before the archive is written.
        val snap = log.snapshot(before.highestSeq) ?: return Transfer(before, stored = false)
        val merged = EventArchive.merge(before, snap.events, capacity).let {
            it.copy(highestSeq = maxOf(it.highestSeq, snap.lastSeq.takeIf(EventRing::isCounter) ?: 0))
        }
        if (merged == before) return Transfer(before, stored = true)
        state = null
        if (!write(merged)) {
            logWarning("archive: write failed")
            // Not kept as [state]: the next transfer reads the file again and tries to write it once more.
            return Transfer(merged, stored = false)
        }
        state = merged
        return Transfer(merged, stored = true)
    }
}
