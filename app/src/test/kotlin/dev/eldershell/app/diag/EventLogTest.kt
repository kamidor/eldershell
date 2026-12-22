package dev.eldershell.app.diag

import dev.eldershell.app.Config
import dev.eldershell.app.awaitUntil
import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.ThrowingClock
import dev.eldershell.app.policy.ThrowingStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.concurrent.Executor

class EventLogTest {
    private val clock = FakeClock(elapsed = 12_345_678, boot = 12)
    private var wall = 1_797_000_000_000L
    private val store = FakeStore()
    private val queued = mutableListOf<Runnable>()
    private val deferred = Executor { queued += it }

    private fun log(
        executor: Executor = Executor { it.run() },
        capacity: Int = EventRing.CAPACITY,
        s: FakeStore = store,
    ) = EventLog(s, clock, { wall }, executor, capacity)

    private fun event(
        kind: EventKind = EventKind.BOOT,
        message: String = "m",
        boot: Int = 12,
        at: Long = 1,
        seq: Long = 1,
    ) = LoggedEvent(wallMillis = at, elapsedMillis = at, bootCount = boot, kind = kind, message = message, seq = seq)

    @Test
    fun ringKeepsTheNewest() {
        var events = emptyList<LoggedEvent>()
        for (i in 1..60) events = EventRing.append(events, event(message = "e$i"))
        assertEquals(EventRing.CAPACITY, events.size)
        assertEquals("e11", events.first().message)
        assertEquals("e60", events.last().message)
    }

    @Test
    fun repeatOfTheNewestIsCollapsed() {
        var events = EventRing.append(emptyList(), event(at = 1))
        events = EventRing.append(events, event(at = 5))
        events = EventRing.append(events, event(at = 9))
        assertEquals(1, events.size)
        assertEquals(3, events.single().repeats)
        assertEquals(1L, events.single().firstWallMillis)
        assertEquals(9L, events.single().wallMillis)
        // Another boot, kind or message is a new entry.
        events = EventRing.append(events, event(boot = 13))
        events = EventRing.append(events, event(boot = 13, kind = EventKind.CRASH))
        events = EventRing.append(events, event(boot = 13, kind = EventKind.CRASH, message = "x"))
        assertEquals(4, events.size)
    }

    @Test
    fun formatAndParseRoundTrip() {
        val events = listOf(
            event(EventKind.CRASH, "java.lang.IllegalStateException @ a.B.c:1"),
            LoggedEvent(
                5,
                6,
                -1,
                EventKind.ENFORCE_FAILED,
                "restriction:no_wifi",
                repeats = 4,
                firstWallMillis = 2,
                seq = 2,
            ),
            event(EventKind.BOOT, "", seq = 3),
        )
        assertEquals(events, EventRing.parse(EventRing.format(events)))
    }

    @Test
    fun parseIsTotal() {
        assertEquals(emptyList<LoggedEvent>(), EventRing.parse(null))
        assertEquals(emptyList<LoggedEvent>(), EventRing.parse(""))
        assertEquals(emptyList<LoggedEvent>(), EventRing.parse("v9\n1\t2\t3\tBOOT\t1\t1\tm"))
        assertEquals(emptyList<LoggedEvent>(), EventRing.parse("garbage\u0000\t\n\t\t"))
        val good = EventRing.format(listOf(event(message = "ok")))
        val mixed = good + "\nx\ty\n1\t2\t3\tNO_SUCH_KIND\t1\t1\tm\n1\t2\t3\tBOOT\t0\t1\tzero repeats\n1\t2\t3\tBOOT\t1"
        assertEquals(listOf("ok"), EventRing.parse(mixed).map { it.message })
        // Truncated in the middle of the last line.
        assertEquals(1, EventRing.parse(good + "\n17\t2").size)
        // More lines than fit: the newest.
        val many = EventRing.format((1..80).map { event(message = "e$it") })
        assertEquals("e31", EventRing.parse(many).first().message)
    }

    @Test
    fun sanitizeRemovesControlCharactersAndTruncates() {
        assertEquals("a b  c", EventRing.sanitize("a\tb\n\rc"))
        val long = EventRing.sanitize("x".repeat(10_000))
        assertEquals(EventRing.MAX_MESSAGE, long.length)
        assertTrue(long.endsWith("…"))
        // A message with a tab survives the round trip as one field.
        val events = listOf(event(message = "a\tb\nc"))
        assertEquals("a b c", EventRing.parse(EventRing.format(events)).single().message)
    }

    @Test
    fun crashSummaryHasClassesAndInnermostFramesButNoMessages() {
        val root = IllegalArgumentException("tel:0301234567 Anna Beispiel")
        root.stackTrace = Array(8) { StackTraceElement("dev.eldershell.app.X$it", "m$it", "X.kt", it) }
        val outer = RuntimeException("Unable to start activity: Anna Beispiel", root)
        val summary = EventRing.crashSummary(outer)
        assertEquals(
            "java.lang.RuntimeException < java.lang.IllegalArgumentException @ " +
                (0 until 5).joinToString(" | ") { "dev.eldershell.app.X$it.m$it:$it" },
            summary,
        )
        assertFalse(summary.contains("0301234567"))
        assertFalse(summary.contains("Anna"))
    }

    @Test
    fun crashSummarySurvivesCauseCycles() {
        val a = IllegalStateException()
        val b = RuntimeException(a)
        a.initCause(b)
        assertTrue(EventRing.crashSummary(b).startsWith("java.lang.RuntimeException < java.lang.IllegalStateException"))
    }

    @Test
    fun formatsTimes() {
        assertEquals("01.01.1970 00:00:00", EventRing.formatWall(0, ZoneId.of("UTC")))
        assertEquals("3:25:45", EventRing.formatUptime(12_345_678))
        assertEquals("0:00:00", EventRing.formatUptime(-5))
    }

    @Test
    fun formatsWallTimeInTheLanguageOfTheTextsAndTheSystemClockSetting() {
        val utc = ZoneId.of("UTC")
        val afternoon = 14 * 3_600_000L + 10 * 60_000L
        assertEquals(
            "01.01.1970, 14:10:00",
            EventRing.formatWallLocalized(afternoon, utc, java.util.Locale.GERMAN, true),
        )
        // English with 24-hour time (e.g. en-GB settings): no AM/PM, like the home screen clock.
        assertEquals(
            "Jan 1, 1970, 14:10:00",
            EventRing.formatWallLocalized(afternoon, utc, java.util.Locale.ENGLISH, true),
        )
        assertEquals(
            "Jan 1, 1970, 2:10:00 PM",
            EventRing.formatWallLocalized(afternoon, utc, java.util.Locale.ENGLISH, false),
        )
        // German with 12-hour time: the home screen shows 12-hour time, so does the log.
        val german12 = EventRing.formatWallLocalized(afternoon, utc, java.util.Locale.GERMAN, false)
        assertTrue(german12, german12.startsWith("01.01.1970, 2:10:00 "))
        assertEquals(EventRing.formatWallLocalized(0, utc, java.util.Locale.GERMAN, true), "01.01.1970, 00:00:00")
    }

    @Test
    fun recordStoresWithTimesAndBoot() {
        val log = log()
        log.record(EventKind.BOOT, "locked")
        val stored = EventRing.parse(store.values["events"] as String)
        assertEquals(listOf(LoggedEvent(wall, 12_345_678, 12, EventKind.BOOT, "locked", seq = 1)), stored)
        // A fresh instance (next process) reads it back.
        assertEquals(stored, log().events())
    }

    @Test
    fun backgroundWriteHappensLaterAndWritesTheCurrentState() {
        val log = log(deferred)
        log.record(EventKind.BOOT, "a")
        log.record(EventKind.APP_UPDATED, "b")
        assertFalse(store.values.containsKey("events"))
        assertEquals(2, log.events()!!.size)
        // A synchronous crash write comes first; the queued, older writes must not drop it.
        log.recordCrash(IllegalStateException())
        queued.forEach { it.run() }
        assertEquals(
            listOf(EventKind.BOOT, EventKind.APP_UPDATED, EventKind.CRASH),
            EventRing.parse(store.values["events"] as String).map { it.kind },
        )
    }

    @Test
    fun onlyTheFirstCrashOfTheProcessCounts() {
        val log = log()
        log.recordCrash(IllegalStateException())
        log.recordCrash(IllegalArgumentException())
        assertEquals(1, log.events()!!.size)
    }

    @Test
    fun enforceRecordsOnlyChanges() {
        val log = log(deferred)
        log.enforced(emptySet())
        log.enforced(setOf("restriction:no_wifi", "home"))
        log.enforced(setOf("restriction:no_wifi", "home"))
        log.enforced(setOf("restriction:no_wifi"))
        log.enforced(setOf("restriction:no_wifi"))
        assertEquals(
            listOf(EventKind.ENFORCE_FAILED to "home, restriction:no_wifi", EventKind.ENFORCE_RECOVERED to "home"),
            log.events()!!.map { it.kind to it.message },
        )
        // The two changes share the one waiting write; unchanged results queue none.
        assertEquals(1, queued.size)
        queued.forEach { it.run() }
        queued.clear()
        log.enforced(setOf("restriction:no_wifi"))
        assertTrue(queued.isEmpty())
        // The failing set survives a restart: the same failure is not logged again.
        val next = log()
        next.enforced(setOf("restriction:no_wifi"))
        assertEquals(2, next.events()!!.size)
    }

    @Test
    fun partialEnforceKeepsTheStateOfWhatItDidNotCheck() {
        val log = log()
        val isSweep: (String) -> Boolean = { it.startsWith("uninstall_blocked:") }
        val notSweep: (String) -> Boolean = { !isSweep(it) }
        log.enforced(setOf("uninstall_blocked:a", "home"))
        // The guard tick checks everything but the sweep: home recovered, uninstall_blocked:a is not reported.
        log.enforced(emptySet(), notSweep)
        log.enforced(emptySet(), notSweep)
        // The sweep alone still fails for a: no new event; then it works.
        log.enforced(setOf("uninstall_blocked:a"), isSweep)
        log.enforced(emptySet(), isSweep)
        assertEquals(
            listOf(
                EventKind.ENFORCE_FAILED to "home, uninstall_blocked:a",
                EventKind.ENFORCE_RECOVERED to "home",
                EventKind.ENFORCE_RECOVERED to "uninstall_blocked:a",
            ),
            log.events()!!.map { it.kind to it.message },
        )
    }

    @Test
    fun clearEmptiesTheLog() {
        val log = log()
        log.record(EventKind.BOOT, "a")
        log.clear()
        assertEquals(emptyList<LoggedEvent>(), log.events())
        assertEquals(emptyList<LoggedEvent>(), log().events())
    }

    @Test
    fun corruptStoredLogReadsAsEmptyAndIsReplaced() {
        store.values["events"] = 42L
        val log = log()
        assertEquals(emptyList<LoggedEvent>(), log.events())
        log.record(EventKind.BOOT, "a")
        assertEquals(1, log().events()!!.size)
    }

    @Test
    fun neverThrows() {
        val log =
            EventLog(
                ThrowingStore(),
                ThrowingClock(),
                { throw IllegalStateException() },
                { throw IllegalStateException() },
            )
        log.record(EventKind.BOOT, "a")
        log.record(EventKind.BOOT, "a", sync = true)
        log.recordCrash(IllegalStateException())
        log.enforced(setOf("home"))
        log.clear()
        log.events()
        val rejecting = log(Executor { throw java.util.concurrent.RejectedExecutionException() })
        rejecting.record(EventKind.BOOT, "a")
        assertEquals(1, rejecting.events()!!.size)
    }

    @Test
    fun failingWritesKeepTheMemoryCopy() {
        store.failWrites = true
        val log = log()
        log.record(EventKind.BOOT, "a")
        assertEquals(1, log.events()!!.size)
    }

    @Test
    fun anUnreadableStoreIsNoEmptyLogAndItsEntriesAreNeverWrittenOver() {
        log().also {
            it.record(EventKind.BOOT, "a")
            it.record(EventKind.BOOT, "b")
        }
        // The prefs file cannot be opened for a while: unreadable, not empty, and nothing is cached or written.
        store.unavailable = true
        val l = log()
        assertNull(l.events())
        assertNull(l.snapshot())
        assertNull(l.clear())
        assertFalse(l.enforced(setOf("home")))
        l.record(EventKind.CRASH, "x")
        l.record(EventKind.CRASH, "x", sync = true)
        assertNull(l.events())
        // Readable again: the stored entries, then the ones recorded meanwhile, numbered after them.
        store.unavailable = false
        assertEquals(listOf("a" to 1L, "b" to 2L, "x" to 3L), l.events()!!.map { it.message to it.seq })
        assertEquals(2, l.events()!!.last().repeats)
        l.record(EventKind.BOOT, "c")
        assertEquals(listOf("a", "b", "x", "c"), log().events()!!.map { it.message })
        assertEquals(listOf(1L, 2L, 3L, 4L), log().events()!!.map { it.seq })
    }

    /** A log with "a" #1 and "b" #2 stored and "x" recorded while the store could not be read; its writes failed. */
    private fun logWithAnUnstoredEntry(): EventLog {
        log().also {
            it.record(EventKind.BOOT, "a")
            it.record(EventKind.BOOT, "b")
        }
        store.unavailable = true
        val l = log(deferred)
        l.record(EventKind.CRASH, "x")
        // The writes the record queued run while the store is still unreadable: they store nothing.
        queued.toList().also { queued.clear() }.forEach { it.run() }
        store.unavailable = false
        assertEquals(listOf("a", "b"), log().events()!!.map { it.message })
        assertTrue(queued.isEmpty())
        return l
    }

    @Test
    fun entriesTakenOverByAReadAreWrittenInTheBackground() {
        val l = logWithAnUnstoredEntry()
        assertEquals(listOf("a" to 1L, "b" to 2L, "x" to 3L), l.events()!!.map { it.message to it.seq })
        assertEquals(1, queued.size)
        queued.toList().also { queued.clear() }.forEach { it.run() }
        // Stored: a restart (a new log) still has them, and the counter with them.
        assertEquals(listOf("a" to 1L, "b" to 2L, "x" to 3L), log().events()!!.map { it.message to it.seq })
        assertEquals(3L, store.values["event_seq"])
        // Once stored, a further read writes nothing.
        l.events()
        assertTrue(queued.isEmpty())
    }

    @Test
    fun entriesTakenOverByASnapshotAreStoredBeforeTheArchiveGetsThem() {
        val l = logWithAnUnstoredEntry()
        val snap = l.snapshot(2)!!
        assertEquals(3L, snap.lastSeq)
        // Written before snapshot returned, not left to the background.
        assertEquals(listOf("a" to 1L, "b" to 2L, "x" to 3L), log().events()!!.map { it.message to it.seq })
        assertEquals(3L, store.values["event_seq"])
    }

    @Test
    fun entriesTakenOverByAnUnchangedEnforceAreWrittenInTheBackground() {
        val l = logWithAnUnstoredEntry()
        assertFalse(l.enforced(emptySet()))
        queued.toList().also { queued.clear() }.forEach { it.run() }
        assertEquals(listOf("a", "b", "x"), log().events()!!.map { it.message })
    }

    private fun runQueued() = queued.toList().also { queued.clear() }.forEach { it.run() }

    /** [logWithAnUnstoredEntry], read once, with that first write refused by a full store: the cool-down runs. */
    private fun logAfterARefusedWrite(): EventLog {
        val l = logWithAnUnstoredEntry()
        store.failWrites = true
        // The first read after the store became readable queues the write at once.
        l.events()
        assertEquals(1, queued.size)
        runQueued()
        assertEquals(listOf("a", "b"), log().events()!!.map { it.message })
        return l
    }

    @Test
    fun unchangedEnforceAndReadsQueueAtMostOneWriteAndRetryOnlyAfterTheCooldown() {
        val l = logWithAnUnstoredEntry()
        store.failWrites = true
        // Guard ticks and admin refreshes before the queued write ran: still one write waiting.
        repeat(5) {
            assertFalse(l.enforced(emptySet()))
            l.events()
        }
        assertEquals(1, queued.size)
        runQueued()
        // Refused (storage full): no retry from unchanged ticks and reads during the cool-down.
        repeat(5) {
            assertFalse(l.enforced(emptySet()))
            l.events()
        }
        clock.elapsed += Config.EVENT_LOG_RETRY_COOLDOWN_MILLIS - 1
        l.enforced(emptySet())
        l.events()
        assertTrue(queued.isEmpty())
        // Passed: one retry, again at most one queued.
        clock.elapsed += 1
        l.enforced(emptySet())
        l.events()
        assertEquals(1, queued.size)
        store.failWrites = false
        runQueued()
        assertEquals(listOf("a" to 1L, "b" to 2L, "x" to 3L), log().events()!!.map { it.message to it.seq })
        l.events()
        assertTrue(queued.isEmpty())
    }

    @Test
    fun aNewEntryOrAChangedEnforceIsWrittenAtOnceDuringTheCooldown() {
        val l = logAfterARefusedWrite()
        l.events()
        assertTrue(queued.isEmpty())
        store.failWrites = false
        l.record(EventKind.BOOT, "y")
        assertEquals(1, queued.size)
        runQueued()
        assertEquals(listOf("a", "b", "x", "y"), log().events()!!.map { it.message })
        // Stored: the cool-down no longer matters, and a changed enforce result writes at once as always.
        assertTrue(l.enforced(setOf("p")))
        assertEquals(1, queued.size)
        runQueued()
        assertEquals(EventKind.ENFORCE_FAILED, log().events()!!.last().kind)
    }

    @Test
    fun theArchiveTransferStoresAtOnceDuringTheCooldown() {
        val l = logAfterARefusedWrite()
        store.failWrites = false
        assertEquals(3L, l.snapshot()!!.lastSeq)
        assertEquals(listOf("a", "b", "x"), log().events()!!.map { it.message })
        assertTrue(queued.isEmpty())
    }

    @Test
    fun aRecordWhileAWriteIsQueuedAddsNoSecondWriteButIsStoredByIt() {
        val l = log(deferred)
        l.record(EventKind.BOOT, "a")
        l.record(EventKind.BOOT, "b")
        l.record(EventKind.BOOT, "c")
        assertEquals(1, queued.size)
        runQueued()
        assertEquals(listOf("a", "b", "c"), log().events()!!.map { it.message })
        // Once it ran, the next record queues the next one.
        l.record(EventKind.BOOT, "d")
        assertEquals(1, queued.size)
    }

    @Test
    fun technicalTimesHaveAsciiDigitsWhateverTheLocale() {
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertEquals("1:02:03", EventRing.formatUptime(3_723_000))
            assertEquals("01.01.1970 00:00:00", EventRing.formatWall(0, ZoneId.of("UTC")))
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun uninstalledEventsAreANoOp() {
        // JVM tests never install the log: the hooks in policy and guard code must do nothing.
        Events.record(EventKind.BOOT, "a")
        Events.crash(IllegalStateException())
        Events.enforced(setOf("home"))
        assertEquals(null, Events.log())
    }

    @Test
    fun crashOnAnInterruptedThreadIsStillRecorded() {
        val l = log()
        Thread.currentThread().interrupt()
        try {
            l.recordCrash(IllegalStateException("boom"))
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        assertEquals(listOf(EventKind.CRASH), l.events()!!.map { it.kind })
        assertTrue(store.values.containsKey("events"))
    }

    @Test
    fun readsFormatV1AndNumbersItsEntries() {
        store.values["events"] = "v1\n5\t6\t12\tBOOT\t1\t5\tlocked\n7\t8\t12\tCRASH\t2\t6\tx.Y @ a.B.c:1"
        val l = log()
        assertEquals(
            listOf(
                LoggedEvent(5, 6, 12, EventKind.BOOT, "locked", seq = 1),
                LoggedEvent(7, 8, 12, EventKind.CRASH, "x.Y @ a.B.c:1", repeats = 2, firstWallMillis = 6, seq = 2),
            ),
            l.events(),
        )
        l.record(EventKind.APP_UPDATED, "b")
        // Written back as v2 with the numbers and the counter.
        val text = store.values["events"] as String
        assertTrue(text.startsWith("v2\n1\t"))
        assertEquals(listOf(1L, 2L, 3L), EventRing.parse(text).map { it.seq })
        assertEquals(3L, store.values["event_seq"])
    }

    @Test
    fun everyNewEntryGetsTheNextNumberAndRepeatsKeepTheirs() {
        val l = log()
        l.record(EventKind.BOOT, "a")
        l.record(EventKind.BOOT, "a")
        l.record(EventKind.BOOT, "b")
        l.recordCrash(IllegalStateException())
        l.enforced(setOf("home"))
        assertEquals(listOf(1L, 2L, 3L, 4L), l.events()!!.map { it.seq })
        assertEquals(2, l.events()!!.first().repeats)
        assertEquals(4L, l.lastSeq())
    }

    @Test
    fun theCounterNeverGoesBackAfterClearOrACorruptBlock() {
        val l = log()
        repeat(3) { l.record(EventKind.BOOT, "e$it") }
        assertEquals(3L, l.clear())
        l.record(EventKind.BOOT, "after clear")
        assertEquals(listOf(4L), l.events()!!.map { it.seq })
        // A fresh process after clearing: still on.
        val next = log()
        next.clear()
        next.record(EventKind.BOOT, "x")
        assertEquals(5L, next.events()!!.single().seq)
        // The block becomes unreadable (wrong type, garbage): the counter's own key carries on.
        store.values["events"] = 42L
        log().also { it.record(EventKind.BOOT, "y") }.let { assertEquals(6L, it.events()!!.single().seq) }
        store.values["events"] = "garbage"
        log().also { it.record(EventKind.BOOT, "z") }.let { assertEquals(7L, it.events()!!.single().seq) }
        // The counter key lost but the block readable: the highest number in it carries on.
        store.values.remove("event_seq")
        val restored = log()
        restored.record(EventKind.CRASH, "w")
        assertEquals(listOf(7L, 8L), restored.events()!!.map { it.seq })
        // A counter key below the block (or broken) never lowers it.
        store.values["event_seq"] = 2L
        assertEquals(8L, log().lastSeq())
    }

    @Test
    fun snapshotRaisesTheCounterOnlyUpwards() {
        val l = log()
        l.record(EventKind.BOOT, "a")
        assertEquals(1L, l.snapshot(0)!!.lastSeq)
        assertEquals(40L, l.snapshot(40)!!.lastSeq)
        assertEquals(40L, l.snapshot(10)!!.lastSeq)
        l.record(EventKind.BOOT, "b")
        assertEquals(listOf(1L, 41L), l.events()!!.map { it.seq })
        assertEquals(41L, log().lastSeq())
    }

    @Test
    fun anOutOfRangeCounterIsRejectedNotClampedAcrossRestarts() {
        for (corrupt in listOf(Long.MAX_VALUE, EventRing.MAX_SEQ, -5L)) {
            val s = FakeStore()
            s.values["events"] = EventRing.format(listOf(event(seq = 3), event(message = "n", seq = 4)))
            s.values["event_seq"] = corrupt
            // Two restarts: the highest valid number in the block takes over, and stays a valid number.
            repeat(2) { round ->
                val l = log(s = s)
                assertEquals("$corrupt round $round", 4L + round, l.lastSeq())
                l.record(EventKind.CRASH, "r$round")
                assertEquals(5L + round, l.events()!!.last().seq)
                assertEquals(5L + round, s.values["event_seq"])
            }
        }
    }

    @Test
    fun theLastValidCounterStaysOnValidNumbers() {
        // MAX_SEQ - 1 is the highest valid counter: the next entry cannot go above it, and nothing is dropped.
        val s = FakeStore()
        s.values["event_seq"] = EventRing.MAX_SEQ - 1
        repeat(2) { round ->
            val l = log(s = s)
            l.record(EventKind.BOOT, "r$round")
            assertTrue(EventRing.isSeq(l.events()!!.last().seq))
            assertEquals(round + 1, l.events()!!.size)
            assertEquals(EventRing.MAX_SEQ - 1, s.values["event_seq"])
        }
        // A block line numbered MAX_SEQ is out of range: unreadable, it cannot push the counter onto the bound.
        assertNull(EventRing.parseLine("${EventRing.MAX_SEQ}\t1\t2\t3\tBOOT\t1\t1\tm"))
    }

    @Test
    fun snapshotAndClearIgnoreAnOutOfRangeFloor() {
        val l = log()
        l.record(EventKind.BOOT, "a")
        for (floor in listOf(Long.MAX_VALUE, EventRing.MAX_SEQ)) {
            val writes = store.batchWrites
            assertEquals(1L, l.snapshot(floor)!!.lastSeq)
            // Nothing raised, nothing written.
            assertEquals(writes, store.batchWrites)
            assertEquals(1L, l.clear(floor))
        }
        assertEquals(EventRing.MAX_SEQ - 1, l.snapshot(EventRing.MAX_SEQ - 1)!!.lastSeq)
    }

    /** [FakeStore] whose next [failures] batch writes fail, and that runs [onPutAll] inside each batch write. */
    private class FlakyStore(val inner: FakeStore, var failures: Int = 0) : KeyValueStore by inner {
        var onPutAll: () -> Unit = {}
        var attempts = 0

        override fun putAll(values: Map<String, Any>): Boolean {
            attempts++
            onPutAll()
            if (failures > 0) {
                failures--
                return false
            }
            return inner.putAll(values)
        }
    }

    @Test(timeout = 10_000)
    fun aClearThatCannotBeStoredDeletesNothing() {
        val l = log()
        repeat(2) { l.record(EventKind.BOOT, "e$it") }
        val flaky = FlakyStore(store, failures = Int.MAX_VALUE)
        val failing = EventLog(flaky, clock, { wall }, deferred, EventRing.CAPACITY)
        assertEquals(2, failing.events()!!.size)
        assertNull(failing.clear())
        // The first try and two retries, then it gives up: memory and disk keep both entries.
        assertEquals(3, flaky.attempts)
        assertEquals(listOf(1L, 2L), failing.events()!!.map { it.seq })
        assertEquals(listOf(1L, 2L), log().events()!!.map { it.seq })
        assertTrue(queued.isEmpty())
    }

    @Test(timeout = 10_000)
    fun aClearIsRetriedAndThenSurvivesARestart() {
        val flaky = FlakyStore(store)
        val l = EventLog(flaky, clock, { wall }, deferred, EventRing.CAPACITY)
        repeat(3) { l.record(EventKind.BOOT, "e$it") }
        queued.toList().also { queued.clear() }.forEach { it.run() }
        flaky.failures = 2
        assertEquals(3L, l.clear())
        assertEquals(emptyList<LoggedEvent>(), l.events())
        // Stored before clear returned, without any background write.
        assertTrue(queued.isEmpty())
        val restarted = log()
        assertEquals(emptyList<LoggedEvent>(), restarted.events())
        restarted.record(EventKind.CRASH, "after")
        assertEquals(4L, restarted.events()!!.single().seq)
    }

    @Test(timeout = 10_000)
    fun anEntryRecordedWhileTheClearIsStoredIsKept() {
        val flaky = FlakyStore(store)
        val l = EventLog(flaky, clock, { wall }, deferred, EventRing.CAPACITY)
        repeat(3) { l.record(EventKind.BOOT, "e$it") }
        queued.toList().also { queued.clear() }.forEach { it.run() }
        var once = true
        flaky.onPutAll = {
            if (once) {
                once = false
                l.record(EventKind.CRASH, "meanwhile")
            }
        }
        assertEquals(3L, l.clear())
        assertEquals(listOf(4L), l.events()!!.map { it.seq })
        // Its own write and the one after the clear store it.
        queued.toList().also { queued.clear() }.forEach { it.run() }
        assertEquals(listOf(4L), log().events()!!.map { it.seq })
    }

    @Test(timeout = 10_000)
    fun aCrashDuringAClearIsStoredWithoutWaitingForTheRetries() {
        // The clear's first two writes fail. A crash comes during the first: it waits for that one write only (the IO
        // lock is not held across the pause between tries), and the retry that succeeds stores it.
        val flaky = FlakyStore(store)
        val l = EventLog(flaky, clock, { wall }, deferred, EventRing.CAPACITY)
        repeat(3) { l.record(EventKind.BOOT, "e$it") }
        queued.toList().also { queued.clear() }.forEach { it.run() }
        flaky.failures = 2
        var crashMillis = -1L
        var crash: Thread? = null
        flaky.onPutAll = {
            if (crash == null) {
                crash = Thread {
                    val started = System.nanoTime()
                    l.recordCrash(IllegalStateException())
                    crashMillis = (System.nanoTime() - started) / 1_000_000
                }.apply { start() }
                // Until the crash is in memory; its write then waits for this one.
                awaitUntil(message = "the crash in the event log") { l.events()!!.any { it.kind == EventKind.CRASH } }
            }
        }
        assertEquals(3L, l.clear())
        crash!!.join(5_000)
        assertTrue("crash took $crashMillis ms", crashMillis in 0..1_000)
        assertEquals(listOf(EventKind.CRASH), l.events()!!.map { it.kind })
        // On disk before any queued (background) write ran: a process dying after the crash keeps it.
        assertEquals(listOf(4L), log().events()!!.map { it.seq })
        assertEquals(EventKind.CRASH, log().events()!!.single().kind)
    }

    @Test(timeout = 10_000)
    fun aSynchronousRecordThatCouldNotWriteIsWrittenLater() {
        val l = log(deferred)
        store.failWrites = true
        l.record(EventKind.ESCAPE_STARTED, "complete", sync = true)
        assertEquals(1, queued.size)
        store.failWrites = false
        queued.toList().also { queued.clear() }.forEach { it.run() }
        assertEquals(1, log().events()!!.size)
    }

    @Test
    fun theLogKnowsNothingOfTheArchive() {
        // Structural: nothing reachable from the crash writer can write the archive.
        val archiveTypes = setOf(EventArchiver::class.java, TextFile::class.java, ArchiveState::class.java)
        val types = EventLog::class.java.declaredFields.map { it.type } +
            EventLog::class.java.declaredConstructors.flatMap { it.parameterTypes.toList() }
        assertTrue(types.none { t -> archiveTypes.any { it.isAssignableFrom(t) } })
    }

    @Test(timeout = 10_000)
    fun crashesAndSyncRecordsNeverTouchTheArchive() {
        val file = FakeTextFile()
        val archiveTasks = mutableListOf<Runnable>()
        val l = log()
        val archiver = EventArchiver(file, l, { archiveTasks += it }, 2000, 1)
        Events.installForTest(l, archiver)
        try {
            Events.crash(IllegalStateException("boom"))
            Events.record(EventKind.ESCAPE_STARTED, "complete", sync = true)
            Events.received(android.content.Intent.ACTION_BOOT_COMPLETED)
            Events.guardSetupFailed("start:x")
            l.recordCrash(IllegalStateException())
            assertEquals(0, file.reads + file.writes)
            assertEquals(emptyList<Runnable>(), archiveTasks)
            assertEquals(4, l.events()!!.size)
            // The normal path does schedule a transfer (after the start transfer).
            assertTrue(archiver.transfer())
            Events.record(EventKind.BOOT, "normal")
            assertEquals(1, archiveTasks.size)
        } finally {
            Events.installForTest(null, null)
        }
    }

    @Test
    fun syncRecordDoesNotWaitForeverForABusyLog() {
        val inside = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var block = false
        // The wall clock is read while the log's lock is held: blocking it keeps the lock busy.
        val l = EventLog(store, clock, {
            if (block) {
                inside.countDown()
                release.await()
            }
            wall
        }, Executor { }, EventRing.CAPACITY)
        block = true
        val holder = Thread { l.record(EventKind.BOOT, "holder") }.apply { start() }
        assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS))
        block = false
        val sync = Thread { l.record(EventKind.ESCAPE_STARTED, "x", sync = true) }.apply { start() }
        sync.join(3_000)
        val finished = !sync.isAlive
        release.countDown()
        holder.join(5_000)
        sync.join(5_000)
        assertTrue("sync record blocked on a busy log", finished)
    }
}
