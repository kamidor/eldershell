package dev.eldershell.app.diag

import dev.eldershell.app.Config
import dev.eldershell.app.policy.BootClock
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.SafeClock
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.policy.lockForEscape
import dev.eldershell.app.policy.logWarning
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

/** What happened. The name is the stored id: never rename an entry, only add new ones. */
enum class EventKind {
    CRASH,
    ESCAPE_STARTED,
    ESCAPE_ENDED,
    ESCAPE_AUTO_ENDED,
    GUARD_CORRECTION_FAILED,
    GUARD_SETUP_FAILED,
    ENFORCE_FAILED,
    ENFORCE_RECOVERED,
    MAINTENANCE_STARTED,
    MAINTENANCE_ENDED,
    MAINTENANCE_EXPIRED,
    RELEASE_ATTEMPT,
    RELEASE_RESULT,
    APP_UPDATED,
    BOOT,
    PIN_CHANGED,
    CALL_VOLUME_FAILED,
    SETTINGS_UNREADABLE,
    SETTINGS_READ_AGAIN,
    SETTINGS_CHANGED,
    RETURNED_HOME,
    RETURN_HOME_FAILED,
    UPDATE_CHECKED,
    UPDATE_DOWNLOAD_STARTED,
    UPDATE_VERIFY_FAILED,
    UPDATE_INSTALL_STARTED,
    UPDATE_INSTALLED,
    UPDATE_FAILED,
    UPDATE_BAD_VERSION,
    PIN_PROMPT_OFF,
    PIN_PROMPT_ON,

    /** An earlier process was ended as not responding; recorded at the next start (see [ProcessExitRecorder]). */
    ANR,

    /** An earlier process ended in a native crash; recorded at the next start (see [ProcessExitRecorder]). */
    NATIVE_CRASH,
}

/**
 * One entry of the event log. Repeats of the newest entry (same kind, message and boot) are collapsed into it:
 * [repeats] counts them, [wallMillis] / [elapsedMillis] are the latest occurrence, [firstWallMillis] the first; the
 * entry keeps its [seq].
 */
data class LoggedEvent(
    /** `System.currentTimeMillis()`; may be wrong before the phone got the network time. */
    val wallMillis: Long,
    /** `elapsedRealtime` in boot [bootCount]. */
    val elapsedMillis: Long,
    /** `Settings.Global.BOOT_COUNT`, -1 if unknown. */
    val bootCount: Int,
    val kind: EventKind,
    val message: String,
    val repeats: Int = 1,
    val firstWallMillis: Long = wallMillis,
    /** Running number of the entry, from 1 on; 0: not numbered (read from format v1, numbered when loaded). */
    val seq: Long = 0,
) {
    /** The same entry, possibly with more repeats since: what the archive matches on. */
    fun sameEntryAs(other: LoggedEvent): Boolean = seq == other.seq && kind == other.kind &&
        message == other.message && bootCount == other.bootCount && firstWallMillis == other.firstWallMillis
}

/**
 * Pure parts of the event log: ring buffer, serialisation, sanitising.
 *
 * Privacy: messages must only carry ids, package names, exception class names and stack frames, never contact
 * names, phone numbers or notification text. For crashes [crashSummary] therefore records no exception messages at
 * all, not even of platform exceptions: those can carry user data (an `ActivityNotFoundException` names the
 * `tel:` URI, a `NumberFormatException` the input string).
 */
object EventRing {
    const val CAPACITY = 50
    const val MAX_MESSAGE = 600

    /**
     * Bound of the running numbers, far from overflow: an entry number ([isSeq]) and a counter ([isCounter]) are both
     * below it. A stored value out of range is corrupt: it is rejected, never clamped onto the bound. At the end of
     * the range (out of reach in practice) the last number, `MAX_SEQ - 1`, is used again for every new entry; the
     * archive copes with repeated numbers.
     */
    const val MAX_SEQ = 1L shl 62

    /** A valid entry number. */
    fun isSeq(n: Long): Boolean = n in 1 until MAX_SEQ

    /** A valid highest-number-used (0: none yet). */
    fun isCounter(n: Long): Boolean = n in 0 until MAX_SEQ

    const val FRAMES = 5
    private const val MAX_CAUSES = 5
    private const val HEADER_V1 = "v1"
    private const val HEADER = "v2"
    private const val FIELDS_V1 = 7
    private const val FIELDS = 8

    /**
     * Appends [event], collapsing it into the newest entry if that is the same event again (the entry keeps its
     * number and its first time); keeps [capacity].
     */
    fun append(events: List<LoggedEvent>, event: LoggedEvent, capacity: Int = CAPACITY): List<LoggedEvent> {
        val last = events.lastOrNull()
        val merged = if (last != null && last.kind == event.kind && last.message == event.message &&
            last.bootCount == event.bootCount
        ) {
            events.dropLast(1) +
                event.copy(repeats = last.repeats + 1, firstWallMillis = last.firstWallMillis, seq = last.seq)
        } else {
            events + event
        }
        return merged.takeLast(capacity.coerceAtLeast(1))
    }

    /** Format v2: one line per event, its number first, no control characters inside a field (see [sanitize]). */
    fun format(events: List<LoggedEvent>): String = buildString {
        append(HEADER)
        for (event in events) {
            append('\n')
            appendLine(this, event)
        }
    }

    /** [event] as the fields of a v2 line, without the line break; the archive stores its events the same way. */
    fun appendLine(out: StringBuilder, event: LoggedEvent) {
        out.append(event.seq).append('\t')
        out.append(event.wallMillis).append('\t').append(event.elapsedMillis).append('\t')
        out.append(event.bootCount).append('\t').append(event.kind.name).append('\t').append(event.repeats).append('\t')
        out.append(event.firstWallMillis).append('\t')
        out.append(sanitize(event.message))
    }

    /**
     * Total: unknown version, garbage or truncated input give the readable entries, at most [capacity]. Reads the
     * formats v2 and v1; v1 entries have no number ([LoggedEvent.seq] 0).
     */
    fun parse(text: String?, capacity: Int = CAPACITY): List<LoggedEvent> {
        if (text == null) return emptyList()
        val lines = text.split('\n')
        val parseOne: (String) -> LoggedEvent? = when (lines.firstOrNull()) {
            HEADER -> ::parseLine
            HEADER_V1 -> ::parseLineV1
            else -> return emptyList()
        }
        return lines.asSequence().drop(1).mapNotNull(parseOne).toList().takeLast(capacity.coerceAtLeast(1))
    }

    /** One line as [appendLine] writes it; null if it is none (a number below 1 included). */
    fun parseLine(line: String): LoggedEvent? {
        val f = line.split('\t', limit = FIELDS)
        if (f.size != FIELDS) return null
        val seq = f[0].toLongOrNull()?.takeIf(::isSeq) ?: return null
        return fields(f.subList(1, FIELDS))?.copy(seq = seq)
    }

    private fun parseLineV1(line: String): LoggedEvent? {
        val f = line.split('\t', limit = FIELDS_V1)
        return if (f.size == FIELDS_V1) fields(f) else null
    }

    /**
     * Gives the entries without a number (format v1) the next numbers after [lastSeq] and every number already used,
     * in their order. Returns the entries and the highest number used now.
     */
    fun numbered(events: List<LoggedEvent>, lastSeq: Long): Pair<List<LoggedEvent>, Long> {
        var last = maxOf(lastSeq.takeIf(::isCounter) ?: 0, events.filter { isSeq(it.seq) }.maxOfOrNull { it.seq } ?: 0)
        return events.mapNotNull {
            when {
                isSeq(it.seq) -> it
                it.seq != 0L -> null
                else -> {
                    last = minOf(last + 1, MAX_SEQ - 1)
                    it.copy(seq = last)
                }
            }
        } to last
    }

    // The seven fields of a v1 line, which a v2 line has after its number.
    private fun fields(f: List<String>): LoggedEvent? {
        val kind = EventKind.entries.firstOrNull { it.name == f[3] } ?: return null
        return LoggedEvent(
            wallMillis = f[0].toLongOrNull() ?: return null,
            elapsedMillis = f[1].toLongOrNull() ?: return null,
            bootCount = f[2].toIntOrNull() ?: return null,
            kind = kind,
            repeats = f[4].toIntOrNull()?.takeIf { it >= 1 } ?: return null,
            firstWallMillis = f[5].toLongOrNull() ?: return null,
            message = sanitize(f[6]),
        )
    }

    /** Control characters (tab, newline) become spaces; at most [MAX_MESSAGE] characters. */
    fun sanitize(message: String): String {
        val clean = buildString(minOf(message.length, MAX_MESSAGE + 1)) {
            for (c in message) {
                if (length > MAX_MESSAGE) break
                append(if (c < ' ' || c == '\u007f') ' ' else c)
            }
        }.trim()
        return if (clean.length > MAX_MESSAGE) clean.take(MAX_MESSAGE - 1) + "…" else clean
    }

    /**
     * Class names of [t] and its causes, then the top [FRAMES] frames of the innermost cause (where it really
     * happened; the outer ones are mostly framework wrappers). No exception messages, see [EventRing].
     */
    fun crashSummary(t: Throwable): String {
        val chain = generateSequence(t) { it.cause }.take(MAX_CAUSES).toList()
        val frames =
            chain.last().stackTrace.take(FRAMES).joinToString(" | ") {
                "${it.className}.${it.methodName}:${it.lineNumber}"
            }
        return sanitize(chain.joinToString(" < ") { it.javaClass.name } + if (frames.isEmpty()) "" else " @ $frames")
    }

    private val wallFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss", Locale.ROOT)

    /**
     * For the admin screens: the date in the medium style of [locale] (the language of the texts), the time in the
     * system's 12/24-hour setting like the home screen: "Jan 1, 1970, 2:10:00 PM" or "01.01.1970, 14:10:00".
     */
    fun formatWallLocalized(millis: Long, zone: ZoneId, locale: Locale, is24Hour: Boolean): String = try {
        val at = Instant.ofEpochMilli(millis).atZone(zone)
        val time = DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm:ss" else "h:mm:ss a", locale)
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(at) + ", " + time.format(at)
    } catch (e: Exception) {
        millis.toString()
    }

    /** Fixed `dd.MM.yyyy HH:mm:ss`, ASCII digits whatever the phone's locale: for logs and the report. */
    fun formatWall(millis: Long, zone: ZoneId): String = try {
        wallFormat.format(Instant.ofEpochMilli(millis).atZone(zone))
    } catch (e: Exception) {
        millis.toString()
    }

    /** Time since boot as `h:mm:ss`, ASCII digits whatever the phone's locale (like the English and German texts). */
    fun formatUptime(millis: Long): String {
        val s = millis.coerceAtLeast(0) / 1000
        return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }
}

/**
 * Small persistent event log, newest last, at most [EventRing.CAPACITY] entries. Never throws.
 *
 * [record] updates the in-memory copy and hands the write to [background]; [recordCrash] writes synchronously, for
 * the uncaught-exception handler. Every write serialises the copy as it is at write time, under one IO lock, so a
 * late background write can never drop a newer entry.
 *
 * Every new entry gets the next running number ([LoggedEvent.seq]). The highest number used is stored under its own
 * key in the same commit as the block, so it survives [clear] and an unreadable block; [snapshot] lets the archive
 * raise it after the whole file was lost. This class knows nothing of the archive ([EventArchiver]): the crash path
 * cannot reach it.
 *
 * At most one background write waits at a time: it writes the state as it is when it runs. Entries kept in memory
 * only ([unstored]) are written again by an unchanged [enforced] or [events] at most once per [retryCooldownMillis]
 * after a write the store refused (storage full); a new entry and [snapshot] write at once.
 */
class EventLog(
    store: KeyValueStore,
    clock: BootClock,
    private val wallClock: () -> Long,
    private val background: Executor,
    private val capacity: Int = EventRing.CAPACITY,
    private val retryCooldownMillis: Long = Config.EVENT_LOG_RETRY_COOLDOWN_MILLIS,
) {
    private val store = SafeStore(store)
    private val clock = SafeClock(clock)

    // Read once: the crash path must not make a Binder call.
    private val boot: Int = this.clock.bootCount() ?: -1
    private val lock = ReentrantLock()
    private val ioLock = ReentrantLock()
    private val crashRecorded = AtomicBoolean(false)
    private val recorded = AtomicLong(0)
    private var events: List<LoggedEvent>? = null

    // Entries recorded while the store could not be read, not numbered yet: they go after the stored ones once it can.
    private var unread: List<LoggedEvent> = emptyList()

    // True from the read that took [unread] into [events] until a write stored them: they are in memory only.
    private var unstored = false

    // A background write is queued and has not started yet.
    private val writeQueued = AtomicBoolean(false)

    // `elapsedRealtime` of the last write the store refused; null once a write went through. Volatile, not under
    // [lock]: the crash path sets it without taking another lock.
    @Volatile private var writeFailedAt: Long? = null

    // Highest running number used; valid once [events] is loaded.
    private var lastSeq = 0L

    private var enforceFailing: Set<String>? = null

    /** The entries and the highest number used, read together under the lock. */
    data class Snapshot(val events: List<LoggedEvent>, val lastSeq: Long)

    /** [sync]: written before this returns; then it waits at most briefly for the locks (also used on the crash path). */
    fun record(kind: EventKind, message: String, sync: Boolean = false) {
        guard("record $kind") {
            if (sync) {
                if (!lockForEscape(lock, WAIT_MILLIS)) {
                    logWarning("events: $kind skipped, log busy")
                    return
                }
            } else {
                lock.lock()
            }
            try {
                add(kind, message)
            } finally {
                lock.unlock()
            }
            // A synchronous write that did not get through (store busy) is tried again in the background.
            if (!sync || !write(WAIT_MILLIS)) persistLater()
        }
    }

    /** First uncaught exception of the process only. Waits at most briefly for the locks; skips rather than hangs. */
    fun recordCrash(t: Throwable) {
        if (!crashRecorded.compareAndSet(false, true)) return
        guard("record crash") {
            val message = EventRing.crashSummary(t)
            if (!lockForEscape(lock, WAIT_MILLIS)) return
            try {
                add(EventKind.CRASH, message)
            } finally {
                lock.unlock()
            }
            write(WAIT_MILLIS)
        }
    }

    /**
     * Result of one enforce run: items that newly failed and items that work again get one event each run. An
     * unchanged result touches only memory, because every guard tick and `HomeActivity.onCreate` (main thread) call
     * this (the one exception is a background write of entries taken over from an unreadable phase, see [unstored];
     * after a failed write only once the cool-down has passed, see [retryDue]). [checked] tells
     * which ids the run covered: a partial run (without settings, enforce skips some items) keeps the earlier state
     * of every other id, so it neither reports them as recovered nor forgets that they failed.
     */
    fun enforced(failed: Set<String>, checked: (String) -> Boolean = { true }): Boolean = try {
        lock.lock()
        val (changed, write) = try {
            // An unreadable store throws here: nothing is compared with (or cached from) a state read as empty.
            loaded()
            val previous = enforceFailing ?: parseIds(store.getString(FAILING))
            val newlyFailed = failed - previous
            val recovered = previous.filter(checked).toSet() - failed
            enforceFailing = previous.filterNot(checked).toSet() + failed
            if (newlyFailed.isNotEmpty()) add(EventKind.ENFORCE_FAILED, newlyFailed.sorted().joinToString(", "))
            if (recovered.isNotEmpty()) add(EventKind.ENFORCE_RECOVERED, recovered.sorted().joinToString(", "))
            val changed = newlyFailed.isNotEmpty() || recovered.isNotEmpty()
            // Entries recorded while the store could not be read, taken over by this read: stored like a change.
            changed to (changed || (unstored && retryDue()))
        } finally {
            lock.unlock()
        }
        if (write) persistLater()
        changed
    } catch (t: Throwable) {
        logWarning("events: record enforce failed", t)
        false
    }

    /**
     * Oldest first; null if the store cannot be read (nothing is cached then: the next call reads again). Entries
     * recorded while it could not be read and not stored yet are written in the background (after a failed write
     * only once the cool-down has passed, see [retryDue]).
     */
    fun events(): List<LoggedEvent>? = try {
        lock.lock()
        val (list, write) = try {
            loaded() to (unstored && retryDue())
        } finally {
            lock.unlock()
        }
        if (write) persistLater()
        list
    } catch (t: Throwable) {
        logWarning("events: read failed", t)
        null
    }

    /**
     * Empties the log, stored before this returns; the running number goes on, at least from [floor] (ignored if not
     * a valid number). Returns the highest number deleted (every later entry is above it), or null if the empty log
     * could not be stored: then nothing is deleted, also not in memory. An entry recorded meanwhile is kept and
     * stored with it. Blocks (a few tries, each an ordinary write; the IO lock is not held between them): call it off
     * the main thread, never from the crash path.
     */
    fun clear(floor: Long = 0): Long? = try {
        lock.lock()
        val cutoff = try {
            loaded()
            if (EventRing.isCounter(floor) && floor > lastSeq) lastSeq = floor
            lastSeq
        } finally {
            lock.unlock()
        }
        var stored = false
        for (attempt in 1..CLEAR_ATTEMPTS) {
            if (attempt > 1) Thread.sleep(CLEAR_RETRY_MILLIS)
            stored = write(BACKGROUND_WAIT_MILLIS, above = cutoff)
            if (stored) break
        }
        if (stored) {
            cutoff
        } else {
            logWarning("events: clear not stored, nothing deleted")
            null
        }
    } catch (t: Throwable) {
        logWarning("events: clear failed", t)
        null
    }

    /** Entries recorded by this process on every path, repeats included; only goes up. Never blocks. */
    fun recorded(): Long = recorded.get()

    /** Highest running number used so far; 0 if none or unreadable. */
    fun lastSeq(): Long = snapshot()?.lastSeq ?: 0

    /**
     * The entries and the highest number used, as one consistent view. A [floor] above that number raises the
     * counter to it first: the archive's record of the numbers it saw, so the counter does not go back after the log's
     * storage was lost. A raised counter is written before this returns (falling back to the background write), so it
     * is stored before the archive is; only the archive's thread passes a [floor]. Entries recorded while the store
     * could not be read and not stored yet are written the same way, so the archive never gets a number before the
     * log stored it. Null if unreadable.
     */
    fun snapshot(floor: Long = 0): Snapshot? = try {
        // The start transfer is often the first reader: the prefs file loads from disk here, outside [lock], so a
        // crash write meanwhile does not wait for the disk. Read only: nothing is removed outside the locks.
        store.preload()
        lock.lock()
        val (snap, unsaved) = try {
            val list = loaded()
            // A floor out of range (corrupt archive) is ignored, never clamped onto the boundary.
            val raised = EventRing.isCounter(floor) && floor > lastSeq
            if (raised) lastSeq = floor
            Snapshot(list, lastSeq) to (raised || unstored)
        } finally {
            lock.unlock()
        }
        if (unsaved && !write(BACKGROUND_WAIT_MILLIS)) persistLater()
        snap
    } catch (t: Throwable) {
        logWarning("events: snapshot failed", t)
        null
    }

    // Caller holds [lock].
    private fun add(kind: EventKind, message: String) {
        val list = try {
            loaded()
        } catch (t: Throwable) {
            null
        }
        val event = LoggedEvent(
            wallMillis = wallClock(),
            elapsedMillis = clock.elapsedRealtime(),
            bootCount = boot,
            kind = kind,
            message = EventRing.sanitize(message),
            // [lastSeq] is a valid counter; at the (unreachable) end of the range the last number is used again.
            seq = minOf(lastSeq + 1, EventRing.MAX_SEQ - 1),
        )
        if (list == null) {
            // Numbered and written once the store can be read (see [loaded]); nothing is written before.
            unread = EventRing.append(unread, event.copy(seq = 0), capacity)
            recorded.incrementAndGet()
            return
        }
        val next = EventRing.append(list, event, capacity)
        // A collapsed repeat keeps the number of the entry it went into.
        if (next.last().seq == event.seq) lastSeq = event.seq
        events = next
        recorded.incrementAndGet()
    }

    // Caller holds [lock]. Entries of format v1 and those recorded while the store could not be read get their
    // numbers here; the next write stores them. Throws if the store cannot be read: nothing is cached then, so no
    // write stores a log read as empty over the real one, and the next call reads again.
    private fun loaded(): List<LoggedEvent> = events ?: run {
        val seq = try {
            store.getLongOrThrow(SEQ)
        } catch (e: ClassCastException) {
            // Another type (corrupt): read as missing and dropped, like any unreadable value.
            store.getLong(SEQ)
        }
        val parsed = EventRing.parse(store.getString(EVENTS), capacity)
        // An out-of-range counter (corrupt) is dropped: the highest valid number in the block takes over.
        val stored = seq?.takeIf(EventRing::isCounter) ?: 0
        val (numbered, last) = EventRing.numbered((parsed + unread).takeLast(capacity.coerceAtLeast(1)), stored)
        lastSeq = maxOf(lastSeq, last)
        if (unread.isNotEmpty()) unstored = true
        unread = emptyList()
        events = numbered
        numbered
    }

    // Caller holds [lock]. Whether entries kept in memory only may be written again: always, unless the last write was
    // refused less than [retryCooldownMillis] ago. A clock that went back (0 from a failing clock) counts as passed.
    private fun retryDue(): Boolean {
        val failedAt = writeFailedAt ?: return true
        val now = clock.elapsedRealtime()
        return now < failedAt || now - failedAt >= retryCooldownMillis
    }

    // At most one waits: the flag is cleared before the write reads the state, so an entry added meanwhile either goes
    // with that write or queues the next one.
    private fun persistLater() {
        if (!writeQueued.compareAndSet(false, true)) return
        try {
            background.execute {
                writeQueued.set(false)
                guard("write") { write(BACKGROUND_WAIT_MILLIS) }
            }
        } catch (t: Throwable) {
            writeQueued.set(false)
            logWarning("events: could not schedule write", t)
        }
    }

    // True if the current state is stored. [above] > 0 ([clear]): only the entries numbered above it are stored, and
    // once that is stored, memory drops the others too (still under [ioLock], so no other write comes in between).
    private fun write(waitMillis: Long, above: Long = 0): Boolean {
        // Never an unbounded wait, and an interrupted (crashing) thread still gets a free lock.
        if (!lockForEscape(ioLock, waitMillis)) {
            logWarning("events: write skipped, store busy")
            return false
        }
        return try {
            if (!lockForEscape(lock, waitMillis)) return false
            val values = mutableMapOf<String, Any>()
            val (failing, written, absorbed) = try {
                val kept = loaded().filter { it.seq > above }
                values[EVENTS] = EventRing.format(kept)
                values[SEQ] = lastSeq
                Triple(enforceFailing, kept, unstored)
            } finally {
                lock.unlock()
            }
            if (failing != null) values[FAILING] = failing.sorted().joinToString(",")
            val ok = store.putAll(values)
            writeFailedAt = if (ok) null else clock.elapsedRealtime()
            // The entries taken over from [unread] went with this write (or were cleared by it): stored now. If the
            // lock is busy the flag stays and causes one more write, nothing worse.
            if (ok && absorbed && lockForEscape(lock, waitMillis)) {
                try {
                    unstored = false
                } finally {
                    lock.unlock()
                }
            }
            if (!ok) {
                logWarning("events: write failed")
            } else if (above > 0) {
                lock.lock()
                val changed = try {
                    // Entries recorded meanwhile have higher numbers; a repeat counted meanwhile goes with its entry.
                    val now = loaded().filter { it.seq > above }
                    events = now
                    now != written
                } finally {
                    lock.unlock()
                }
                if (changed) persistLater()
            }
            ok
        } finally {
            ioLock.unlock()
        }
    }

    private inline fun guard(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            logWarning("events: $what failed", t)
        }
    }

    private fun parseIds(value: String?): Set<String> =
        value?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    private companion object {
        const val EVENTS = "events"

        // The highest running number used; its own key, so clearing or losing the block does not reset it.
        const val SEQ = "event_seq"
        const val FAILING = "enforce_failing"
        const val WAIT_MILLIS = 300L
        const val BACKGROUND_WAIT_MILLIS = 5_000L

        // "Delete all events": the first try and two short retries before it reports failure.
        const val CLEAR_ATTEMPTS = 3
        const val CLEAR_RETRY_MILLIS = 100L
    }
}
