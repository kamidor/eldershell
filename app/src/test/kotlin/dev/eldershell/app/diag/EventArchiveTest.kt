package dev.eldershell.app.diag

import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.concurrent.Executor

/** In-memory [TextFile]; can fail, throw like a full disk, or run a hook (block, inspect) inside read and write. */
class FakeTextFile : TextFile {
    @Volatile var content: String? = null
    var failWrites = false
    var failDeletes = false
    var throwOnRead = false
    var throwOnWrite = false
    var onRead: () -> Unit = {}
    var onWrite: () -> Unit = {}

    @Volatile var reads = 0

    @Volatile var writes = 0

    override fun read(): String? {
        reads++
        onRead()
        if (throwOnRead) throw java.io.IOException("broken")
        return content
    }

    override fun write(text: String): Boolean {
        writes++
        onWrite()
        if (throwOnWrite) throw java.io.IOException("ENOSPC (No space left on device)")
        if (failWrites) return false
        content = text
        return true
    }

    override fun delete(): Boolean {
        if (failDeletes) return false
        content = null
        return true
    }
}

class EventArchiveTest {
    private val clock = FakeClock(elapsed = 1_000, boot = 7)
    private var wall = 1_797_000_000_000L
    private val store = FakeStore()
    private val file = FakeTextFile()
    private val queued = mutableListOf<Runnable>()
    private val deferred = Executor { queued += it }
    private val now = Executor { it.run() }

    private fun log(s: FakeStore = store, capacity: Int = EventRing.CAPACITY) =
        EventLog(s, clock, { wall }, now, capacity)

    private fun archiver(log: EventLog, executor: Executor = now, capacity: Int = 2000, every: Int = 25) =
        EventArchiver(file, log, executor, capacity, every)

    private fun event(seq: Long, kind: EventKind = EventKind.BOOT, message: String = "m$seq", repeats: Int = 1) =
        LoggedEvent(
            wallMillis = seq * 10,
            elapsedMillis = seq,
            bootCount = 7,
            kind = kind,
            message = message,
            repeats = repeats,
            firstWallMillis = seq * 10,
            seq = seq,
        )

    private fun events(state: ArchiveState) = state.entries.filterIsInstance<ArchiveEntry.Event>().map { it.event }

    @Test
    fun mergeAppendsNewEntriesAndIsIdempotent() {
        val log = (1L..5).map { event(it) }
        val once = EventArchive.merge(ArchiveState(), log, 2000)
        assertEquals(log, events(once))
        assertEquals(5L, once.highestSeq)
        assertEquals(once, EventArchive.merge(once, log, 2000))
        // The log moved on: only the new ones are added.
        val later = (4L..8).map { event(it) }
        val twice = EventArchive.merge(once, later, 2000)
        assertEquals((1L..8).toList(), events(twice).map { it.seq })
        assertEquals(twice, EventArchive.merge(twice, later, 2000))
    }

    @Test
    fun collapsedRepeatsUpdateTheExistingEntry() {
        val first = EventArchive.merge(ArchiveState(), listOf(event(1), event(2)), 2000)
        val repeated = event(2).copy(repeats = 4, wallMillis = 99)
        val merged = EventArchive.merge(first, listOf(event(1), repeated), 2000)
        assertEquals(listOf(event(1), repeated), events(merged))
        assertEquals(2, merged.entries.size)
    }

    @Test
    fun gapsBecomeOneLostNote() {
        val first = EventArchive.merge(ArchiveState(), listOf(event(1), event(2)), 2000)
        // 3 to 9 dropped out of the log before a transfer.
        val merged = EventArchive.merge(first, (10L..12).map { event(it) }, 2000)
        assertEquals(ArchiveEntry.Lost(3, 9, 100), merged.entries[2])
        assertEquals(7L, (merged.entries[2] as ArchiveEntry.Lost).count)
        assertEquals(listOf(1L, 2, 10, 11, 12), events(merged).map { it.seq })
        assertEquals(merged, EventArchive.merge(merged, (10L..12).map { event(it) }, 2000))
        // An archive file that was lost: what came before the log's oldest entry is noted as lost too.
        val fresh = EventArchive.merge(ArchiveState(), (40L..41).map { event(it) }, 2000)
        assertEquals(ArchiveEntry.Lost(1, 39, 400), fresh.entries.first())
    }

    @Test
    fun numberingThatWentBackIsNotedAndEverythingIsKept() {
        val old = EventArchive.merge(ArchiveState(), (1L..30).map { event(it) }, 2000)
        // The log's storage was lost: it numbers from 1 again, with other entries.
        val again = (1L..3).map { event(it, kind = EventKind.CRASH) }
        val merged = EventArchive.merge(old, again, 2000)
        assertEquals(30 + 1 + 3, merged.entries.size)
        assertEquals(ArchiveEntry.Restarted(30, 1, 10), merged.entries[30])
        assertEquals(again, events(merged).takeLast(3))
        assertEquals(30L, merged.highestSeq)
        // Idempotent, also with a repeat of the newest and more entries of the new numbering.
        assertEquals(merged, EventArchive.merge(merged, again, 2000))
        val more = again.dropLast(1) + again.last().copy(repeats = 2) + event(4, kind = EventKind.CRASH)
        val next = EventArchive.merge(merged, more, 2000)
        assertEquals(1, next.entries.count { it is ArchiveEntry.Restarted })
        assertEquals(2, events(next).single { it.seq == 3L && it.kind == EventKind.CRASH }.repeats)
        // Once the counter was raised past the old numbers, the entries continue without a gap note.
        val raised = EventArchive.merge(next, more + event(31), 2000)
        assertTrue(raised.entries.none { it is ArchiveEntry.Lost })
        assertEquals(31L, raised.highestSeq)
    }

    @Test
    fun theArchiveKeepsTheNewest2000() {
        var state = ArchiveState()
        for (start in 1L..2100L step 50) {
            state = EventArchive.merge(state, (start until start + 50).map { event(it) }, 2000)
        }
        assertEquals(2000, state.entries.size)
        assertEquals(101L, events(state).first().seq)
        assertEquals(2100L, state.highestSeq)
        assertEquals(2000, EventArchive.parse(EventArchive.format(state)).entries.size)
    }

    @Test
    fun formatAndParseRoundTrip() {
        val state = ArchiveState(
            50,
            listOf(
                ArchiveEntry.Event(event(1, message = "a\tb")),
                ArchiveEntry.Lost(2, 9, 100),
                ArchiveEntry.Event(event(10, repeats = 3)),
                ArchiveEntry.Restarted(10, 1, 200),
                ArchiveEntry.Event(event(1, kind = EventKind.CRASH, message = "")),
            ),
        )
        val parsed = EventArchive.parse(EventArchive.format(state))
        assertEquals(50L, parsed.highestSeq)
        assertEquals("a b", events(parsed).first().message)
        assertEquals(state.entries.drop(1), parsed.entries.drop(1))
    }

    @Test
    fun parseIsTotal() {
        assertEquals(ArchiveState(), EventArchive.parse(null))
        assertEquals(ArchiveState(), EventArchive.parse(""))
        assertEquals(ArchiveState(), EventArchive.parse("a9\t5"))
        assertEquals(ArchiveState(), EventArchive.parse("a1\tx\nE\t1\t2"))
        val good = EventArchive.format(ArchiveState(3, listOf(ArchiveEntry.Event(event(3)))))
        val mixed = "$good\nE\t0\t1\t2\t3\tBOOT\t1\t1\tm\nL\t5\t4\t1\nX\t1\nR\t1\t2\n" +
            "E\t4\t1\t2\t3\tNO_KIND\t1\t1\tm\n\nE\t9"
        assertEquals(listOf(event(3)), events(EventArchive.parse(mixed)))
    }

    @Test
    fun describesEntriesAsPlainText() {
        val utc = ZoneId.of("UTC")
        val e = LoggedEvent(0, 3_725_000, 7, EventKind.BOOT, "locked", repeats = 2, firstWallMillis = 0, seq = 12)
        assertEquals(
            "#12 01.01.1970 00:00:00 boot=7 up=1:02:05 BOOT x2 (first 01.01.1970 00:00:00) locked",
            EventArchive.describe(ArchiveEntry.Event(e), utc),
        )
        assertEquals("-- 8 entries lost (#2-#9)", EventArchive.describe(ArchiveEntry.Lost(2, 9, 0), utc))
        assertEquals(
            "-- numbering went back to #1 (seen up to #30)",
            EventArchive.describe(ArchiveEntry.Restarted(30, 1, 0), utc),
        )
    }

    @Test
    fun transferTakesTheLogOverAndOnlyWritesOnChanges() {
        val l = log()
        val a = archiver(l)
        l.record(EventKind.BOOT, "a")
        l.record(EventKind.BOOT, "b")
        assertTrue(a.transfer())
        assertEquals(1, file.writes)
        assertTrue(a.transfer())
        assertEquals(1, file.writes)
        assertEquals(listOf(1L, 2L), a.entries()!!.map { (it as ArchiveEntry.Event).event.seq })
        // A fresh archiver (next process) reads the file.
        assertEquals(2, archiver(log()).entries()!!.size)
    }

    @Test
    fun transferAfterAbout25NewEntriesFromTheNormalPath() {
        val l = log()
        val a = archiver(l, executor = deferred, every = 25)
        a.transferLater()
        queued.removeAt(0).run()
        for (i in 1..24) {
            l.record(EventKind.BOOT, "e$i")
            a.afterRecord()
            queued.toList().also { queued.clear() }.forEach { it.run() }
        }
        assertEquals(0, file.writes)
        l.record(EventKind.BOOT, "e25")
        a.afterRecord()
        // Only one check waits at a time.
        a.afterRecord()
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        assertEquals(1, file.writes)
        assertEquals(25, EventArchive.parse(file.content).entries.size)
    }

    @Test
    fun clearEmptiesBothAndTheCounterGoesOn() {
        val l = log()
        val a = archiver(l)
        for (i in 1..5) l.record(EventKind.BOOT, "e$i")
        a.transfer()
        l.record(EventKind.BOOT, "not yet archived")
        assertEquals(ClearOutcome.CLEARED, a.clear())
        assertEquals(emptyList<LoggedEvent>(), l.events())
        assertEquals(emptyList<ArchiveEntry>(), a.entries())
        l.record(EventKind.CRASH, "after")
        val entries = a.entries()!!
        // No "lost" note for the deleted ones: the next number simply follows.
        assertEquals(listOf(7L), entries.map { (it as ArchiveEntry.Event).event.seq })
        assertEquals(7L, log().lastSeq())
    }

    @Test
    fun theArchiveRaisesTheCounterAfterTheLogWasLost() {
        val l = log()
        val a = archiver(l)
        for (i in 1..30) l.record(EventKind.BOOT, "e$i")
        a.transfer()
        // The log's prefs file is gone (corrupt file, cleared app data of the prefs only).
        val lostStore = FakeStore()
        val fresh = log(lostStore)
        fresh.record(EventKind.CRASH, "x")
        val next = archiver(fresh)
        val entries = next.entries()!!
        assertEquals(ArchiveEntry.Restarted(30, 1, wall), entries[30])
        assertEquals(32, entries.size)
        // The counter continues above everything the archive saw.
        fresh.record(EventKind.BOOT, "y")
        assertEquals(31L, fresh.events()!!.last().seq)
        val after = next.entries()!!
        assertEquals(33, after.size)
        assertTrue(after.none { it is ArchiveEntry.Lost })
        assertEquals(31L, lostStore.values["event_seq"])
    }

    @Test
    fun failuresLeaveTheArchiveOffButNeverThrow() {
        val l = log()
        l.record(EventKind.BOOT, "a")
        file.throwOnRead = true
        val a = archiver(l)
        assertFalse(a.transfer())
        assertNull(a.entries())
        file.throwOnRead = false
        file.failWrites = true
        assertFalse(a.transfer())
        // Nothing stored, but the entries still show the log taken over (in memory only).
        assertEquals(listOf(1L), seqs(a.entries()))
        assertNull(file.content)
        file.failWrites = false
        assertTrue(a.transfer())
        val throwing = EventArchiver(file, l, { throw IllegalStateException() }, 10, 1)
        throwing.transferLater()
        throwing.afterRecord()
        throwing.afterRecord()
    }

    @Test
    fun v1EntriesGetTheSameNumbersInLogAndArchive() {
        // An old v1 log: its entries are numbered when loaded, the same way in every process until it is rewritten.
        store.values["events"] = "v1\n1\t2\t7\tBOOT\t1\t1\ta\n3\t4\t7\tBOOT\t1\t3\tb"
        val a = archiver(log())
        assertEquals(listOf(1L, 2L), a.entries()!!.map { (it as ArchiveEntry.Event).event.seq })
        assertEquals(listOf(1L, 2L), log().events()!!.map { it.seq })
    }

    private fun seqs(entries: List<ArchiveEntry>?) = entries!!.map {
        when (it) {
            is ArchiveEntry.Event -> it.event.seq
            else -> -1L
        }
    }

    @Test
    fun aThrowingWriteKeepsTheStoredArchiveReadableAndClearStillEmptiesIt() {
        val l = log()
        val a = archiver(l)
        for (i in 1..3) l.record(EventKind.BOOT, "e$i")
        assertTrue(a.transfer())
        // Storage full: the file write throws.
        file.throwOnWrite = true
        l.record(EventKind.BOOT, "e4")
        assertFalse(a.transfer())
        // Sharing still gets every entry: the archive as stored and the log's newer ones, in memory only.
        assertEquals(listOf(1L, 2L, 3L, 4L), seqs(a.entries()))
        assertEquals(listOf(1L, 2L, 3L), seqs(EventArchive.parse(file.content).entries))
        // "Clear all events" cannot write the empty archive: the file is deleted, never kept full.
        assertEquals(ClearOutcome.CLEARED, a.clear())
        assertNull(file.content)
        assertEquals(emptyList<ArchiveEntry>(), a.entries())
    }

    @Test
    fun withoutAnArchiveFileAndAFullDiskTheReportStillHasTheLog() {
        val l = log()
        val a = archiver(l)
        file.throwOnWrite = true
        for (i in 1..3) l.record(EventKind.BOOT, "e$i")
        assertFalse(a.transfer())
        assertEquals(listOf(1L, 2L, 3L), seqs(a.entries()))
        assertNull(file.content)
        // Space again: the next transfer writes what could not be written before.
        file.throwOnWrite = false
        assertTrue(a.transfer())
        assertEquals(listOf(1L, 2L, 3L), seqs(EventArchive.parse(file.content).entries))
    }

    @Test
    fun aClearOnAFullDiskNeverCountsTheDeletedEntriesAsLost() {
        val l = log()
        val a = archiver(l)
        for (i in 1..5) l.record(EventKind.BOOT, "e$i")
        assertTrue(a.transfer())
        // Full disk: the empty archive cannot be written, the file is deleted instead.
        file.throwOnWrite = true
        assertEquals(ClearOutcome.CLEARED, a.clear())
        assertNull(file.content)
        l.record(EventKind.BOOT, "after")
        assertEquals(listOf(6L), seqs(a.entries()))
        assertFalse(a.transfer())
        assertEquals(listOf(6L), seqs(a.entries()))
        // Space again: still no "entries lost" note for the deleted ones.
        file.throwOnWrite = false
        assertTrue(a.transfer())
        assertEquals(listOf(6L), seqs(a.entries()))
        assertEquals(listOf(6L), seqs(EventArchive.parse(file.content).entries))
    }

    @Test
    fun aClearThatCouldOnlyDeleteTheFullArchiveStoresTheEmptyOneInTheSpaceFreed() {
        val l = log()
        val a = archiver(l)
        for (i in 1..5) l.record(EventKind.BOOT, "e$i")
        assertTrue(a.transfer())
        // The first write fails (disk full), the one after the delete fits.
        var failing = 1
        file.onWrite = { file.failWrites = failing-- > 0 }
        assertEquals(ClearOutcome.CLEARED, a.clear())
        assertEquals(5L, EventArchive.parse(file.content).highestSeq)
        // After a restart a new entry is no loss either.
        val restarted = log()
        restarted.record(EventKind.BOOT, "after")
        assertEquals(listOf(6L), seqs(archiver(restarted).entries()))
    }

    @Test
    fun clearRaisesTheCounterAboveWhatOnlyTheArchiveSaw() {
        val l = log()
        val a = archiver(l)
        for (i in 1..30) l.record(EventKind.BOOT, "e$i")
        a.transfer()
        // The log's prefs are lost; one entry comes before the start transfer, then "Clear all events".
        val lostStore = FakeStore()
        val fresh = log(lostStore)
        fresh.record(EventKind.CRASH, "x")
        val next = archiver(fresh)
        assertEquals(ClearOutcome.CLEARED, next.clear())
        fresh.record(EventKind.BOOT, "after")
        assertEquals(31L, fresh.events()!!.single().seq)
        val entries = next.entries()!!
        assertEquals(listOf(31L), seqs(entries))
        assertTrue(entries.none { it is ArchiveEntry.Restarted })
        assertEquals(31L, lostStore.values["event_seq"])
    }

    @Test(timeout = 10_000)
    fun aClearThatCannotBeStoredLeavesLogAndArchiveIntact() {
        val l = log()
        for (i in 1..5) l.record(EventKind.BOOT, "e$i")
        val a = archiver(l)
        a.transfer()
        val stored = file.content
        store.failWrites = true
        assertEquals(ClearOutcome.NOTHING_DELETED, a.clear())
        assertEquals(stored, file.content)
        assertEquals(5, l.events()!!.size)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), seqs(a.entries()))
        store.failWrites = false
        // Restart: both still hold everything.
        assertEquals(5, log().events()!!.size)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), seqs(archiver(log()).entries()))
    }

    @Test
    fun aStoredClearSurvivesARestartAndLaterEntriesAreKept() {
        val l = log()
        for (i in 1..5) l.record(EventKind.BOOT, "e$i")
        val a = archiver(l)
        a.transfer()
        assertEquals(ClearOutcome.CLEARED, a.clear())
        assertEquals("a1\t5", file.content)
        assertEquals(emptyList<LoggedEvent>(), log().events())
        assertEquals(emptyList<ArchiveEntry>(), archiver(log()).entries())
        // Later the log's prefs are lost and the phone starts before it has the network time (wall clock far behind
        // the clear): a boot entry numbered 1 before the start transfer is kept, after a note.
        wall = 1_000
        clock.boot = 8
        val lost = log(FakeStore())
        lost.record(EventKind.BOOT, "locked")
        val entries = archiver(lost).entries()!!
        assertEquals(listOf(ArchiveEntry.Restarted(5, 1, 1_000)), entries.take(1))
        assertEquals(listOf(-1L, 1L), seqs(entries))
    }

    @Test
    fun mergeIsIdempotentWithANumberUsedTwice() {
        val m = EventRing.MAX_SEQ - 1
        val log = listOf(event(m, message = "a"), event(m, message = "b"))
        val once = EventArchive.merge(ArchiveState(m - 1), log, 2000)
        assertEquals(listOf(m, -1L, m), seqs(once.entries))
        assertEquals(once, EventArchive.merge(once, log, 2000))
        // A repeat counted further in either of them updates it in place.
        val counted = listOf(log[0].copy(repeats = 2), log[1])
        val updated = EventArchive.merge(once, counted, 2000)
        assertEquals(once.entries.size, updated.entries.size)
        assertEquals(2, (updated.entries[0] as ArchiveEntry.Event).event.repeats)
        assertEquals(updated, EventArchive.merge(updated, counted, 2000))
    }

    @Test
    fun atTheEndOfTheRangeTransfersStayStableAndKeepComing() {
        store.values["event_seq"] = EventRing.MAX_SEQ - 1
        val l = log()
        val a = archiver(l, executor = deferred, every = 2)
        a.transferLater()
        queued.removeAt(0).run()
        l.record(EventKind.BOOT, "a")
        a.afterRecord()
        l.record(EventKind.CRASH, "b")
        a.afterRecord()
        // The number stands still, the record count does not: a transfer comes.
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        val first = a.entries()!!
        // Every reuse of the last number is noted as the numbering going back, once.
        assertEquals(listOf(-1L, EventRing.MAX_SEQ - 1, -1L, EventRing.MAX_SEQ - 1), seqs(first))
        repeat(3) { assertEquals(first, a.entries()) }
        l.record(EventKind.BOOT, "c")
        a.afterRecord()
        l.record(EventKind.CRASH, "d")
        a.afterRecord()
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        val messages = a.entries()!!.mapNotNull { (it as? ArchiveEntry.Event)?.event?.message }
        assertEquals(listOf("a", "b", "c", "d"), messages)
        assertEquals(a.entries(), archiver(log()).entries())
    }

    @Test
    fun aRaisedCounterIsStoredBeforeTheArchiveIsWritten() {
        val l = log()
        val a = archiver(l)
        for (i in 1..30) l.record(EventKind.BOOT, "e$i")
        a.transfer()
        // The log is lost; its background writes would only run after the transfer (same thread).
        val lostStore = FakeStore()
        val lostQueue = mutableListOf<Runnable>()
        val fresh = EventLog(lostStore, clock, { wall }, { lostQueue += it }, EventRing.CAPACITY)
        fresh.record(EventKind.CRASH, "x", sync = true)
        var storedAtArchiveWrite: Any? = null
        file.onWrite = { storedAtArchiveWrite = lostStore.values["event_seq"] }
        assertTrue(archiver(fresh).transfer())
        assertEquals(30L, storedAtArchiveWrite)
    }

    @Test
    fun aFailedStartTransferDoesNotStopTheLaterOnes() {
        val l = log()
        val a = archiver(l, executor = deferred, every = 25)
        file.throwOnRead = true
        a.transferLater()
        queued.removeAt(0).run()
        assertEquals(0, file.writes)
        file.throwOnRead = false
        for (i in 1..25) {
            l.record(EventKind.BOOT, "e$i")
            a.afterRecord()
            queued.toList().also { queued.clear() }.forEach { it.run() }
        }
        assertEquals(1, file.writes)
        assertEquals(25, EventArchive.parse(file.content).entries.size)
    }

    @Test
    fun parseRejectsImpossibleNumbersAndKeepsTheNewest() {
        val text =
            "a1\t5\nR\t-1\t1\t0\nE\t${Long.MAX_VALUE}\t1\t2\t3\tBOOT\t1\t1\tm\nL\t1\t${Long.MAX_VALUE}\t0\n" +
                (1..5).joinToString("\n") { "E\t$it\t1\t2\t3\tBOOT\t1\t1\tm$it" }
        val parsed = EventArchive.parse(text, 3)
        assertEquals(listOf(3L, 4L, 5L), seqs(parsed.entries))
        assertEquals(ArchiveState(), EventArchive.parse("a1\t${Long.MAX_VALUE}"))
        assertEquals(7L, EventArchive.parse("a1\t7").highestSeq)
        val cleared = EventArchive.cleared(9)
        assertEquals(cleared, EventArchive.parse(EventArchive.format(cleared)))
        // A broken header number drops only itself, never the entries.
        val body = "\nE\t3\t1\t2\t3\tBOOT\t1\t1\tm"
        for (header in listOf("a1\t${Long.MAX_VALUE}", "a1\t${EventRing.MAX_SEQ}", "a1\t-4", "a1\tx")) {
            val state = EventArchive.parse(header + body)
            assertEquals(header, listOf(3L), seqs(state.entries))
            assertEquals(header, 3L, state.highestSeq)
        }
        // Any other header is not this format.
        assertEquals(ArchiveState(), EventArchive.parse("a1\t3\t9\t0\t7\t5$body"))
    }

    @Test
    fun theArchiveHeaderNeverGetsANumberOutOfRange() {
        for (corrupt in listOf(Long.MAX_VALUE, EventRing.MAX_SEQ)) {
            val s = FakeStore()
            val f = FakeTextFile()
            f.content = EventArchive.format(ArchiveState(4, listOf(ArchiveEntry.Event(event(4)))))
            // Two restarts, each with the corrupt counter, the start transfer, a record and a transfer: nothing
            // dropped, the archive never wiped.
            repeat(2) { round ->
                s.values["event_seq"] = corrupt
                val l = log(s)
                val a = EventArchiver(f, l, now, 2000, 25)
                assertTrue(a.transfer())
                l.record(EventKind.CRASH, "r$round")
                assertTrue(a.transfer())
                val header = f.content!!.lineSequence().first().split('\t')
                assertTrue(EventRing.isCounter(header[1].toLong()))
                assertEquals(listOf(4L, 5L, 6L).take(round + 2), seqs(a.entries()))
            }
        }
        assertEquals(ArchiveState(), EventArchive.cleared(Long.MAX_VALUE))
        assertEquals("a1\t0", EventArchive.format(ArchiveState(EventRing.MAX_SEQ)))
    }

    @Test(timeout = 10_000)
    fun aCrashDoesNotWaitForAnArchiveStuckInFileIo() {
        for (stuckIn in listOf("read", "write")) {
            val inside = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val stuckFile = FakeTextFile()
            val block = {
                inside.countDown()
                release.await()
            }
            if (stuckIn == "read") stuckFile.onRead = block else stuckFile.onWrite = block
            val l = EventLog(FakeStore(), clock, { wall }, now, EventRing.CAPACITY)
            l.record(EventKind.BOOT, "before")
            val a = EventArchiver(stuckFile, l, now, 2000, 25)
            val transfer = Thread { a.transfer() }.apply { start() }
            try {
                assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS))
                Events.installForTest(l, a)
                val crash = Thread { Events.crash(IllegalStateException()) }.apply { start() }
                crash.join(2_000)
                assertFalse("crash waited for the archive ($stuckIn)", crash.isAlive)
                assertEquals(EventKind.CRASH, l.events()!!.last().kind)
            } finally {
                Events.installForTest(null, null)
                release.countDown()
                transfer.join(5_000)
            }
        }
    }

    @Test
    fun unchangedEnforceResultsDoNotWakeTheArchive() {
        val tasks = mutableListOf<Runnable>()
        val l = log()
        val a = EventArchiver(file, l, { tasks += it }, 2000, 1)
        assertTrue(a.transfer())
        Events.installForTest(l, a)
        try {
            Events.enforced(setOf("home"))
            assertEquals(1, tasks.size)
            tasks.clear()
            repeat(3) { Events.enforced(setOf("home")) }
            assertEquals(0, tasks.size)
        } finally {
            Events.installForTest(null, null)
        }
    }

    @Test
    fun synchronousRecordsCountTowardsTheNextTransfer() {
        val l = log()
        val a = archiver(l, executor = deferred, every = 3)
        a.transferLater()
        queued.removeAt(0).run()
        Events.installForTest(l, a)
        try {
            repeat(2) { Events.record(EventKind.ESCAPE_STARTED, "s$it", sync = true) }
            assertTrue(queued.isEmpty())
            Events.record(EventKind.BOOT, "normal")
            assertEquals(1, queued.size)
            queued.removeAt(0).run()
            assertEquals(listOf(1L, 2L, 3L), seqs(EventArchive.parse(file.content).entries))
        } finally {
            Events.installForTest(null, null)
        }
    }

    @Test
    fun anOutOfOrderBlockMergesOnce() {
        val log = listOf(event(5), event(3), event(4))
        val once = EventArchive.merge(ArchiveState(), log, 2000)
        assertEquals(once, EventArchive.merge(once, log, 2000))
        assertEquals(3, events(once).size)
    }

    /** [FakeStore] that runs [onPutAll] inside each batch write. */
    private class HookStore(val inner: FakeStore) : KeyValueStore by inner {
        var onPutAll: () -> Unit = {}

        override fun putAll(values: Map<String, Any>): Boolean {
            onPutAll()
            return inner.putAll(values)
        }
    }

    @Test(timeout = 20_000)
    fun aClearWithATransferAndARecordAtTheSameTimeNeitherDeadlocksNorLosesTheRecord() {
        // Lock order: archive lock, then the log's IO lock, then its entries' lock. A transfer waits for the clear;
        // a record goes into memory at once and its write waits for the clear's.
        val hooked = HookStore(store)
        val l = EventLog(hooked, clock, { wall }, now, EventRing.CAPACITY)
        for (i in 1..5) l.record(EventKind.BOOT, "e$i")
        val a = archiver(l)
        assertTrue(a.transfer())
        val others = mutableListOf<Thread>()
        var once = true
        hooked.onPutAll = {
            if (once) {
                once = false
                others += Thread { a.transfer() }.apply { start() }
                others += Thread { l.record(EventKind.CRASH, "meanwhile") }.apply { start() }
                // Let both reach their locks while the clear is being stored.
                Thread.sleep(200)
            }
        }
        assertEquals(ClearOutcome.CLEARED, a.clear())
        others.forEach { it.join(10_000) }
        assertTrue(others.none { it.isAlive })
        assertEquals(listOf(6L), l.events()!!.map { it.seq })
        assertEquals(listOf(6L), seqs(a.entries()))
        assertEquals(listOf(6L), log().events()!!.map { it.seq })
    }

    @Test
    fun aClearThatEmptiesOnlyTheLogSaysSoAndCanBeRepeated() {
        val l = log()
        for (i in 1..5) l.record(EventKind.BOOT, "e$i")
        val a = archiver(l)
        a.transfer()
        file.failWrites = true
        file.failDeletes = true
        assertEquals(ClearOutcome.PARTLY_DELETED, a.clear())
        assertEquals(emptyList<LoggedEvent>(), l.events())
        assertEquals(5, EventArchive.parse(file.content).entries.size)
        file.failWrites = false
        file.failDeletes = false
        assertEquals(ClearOutcome.CLEARED, a.clear())
        assertEquals(emptyList<ArchiveEntry>(), a.entries())
    }

    @Test
    fun anOlderStateOfAnArchivedEntryDoesNotReplaceIt() {
        // The archive took #5 with 4 repeats from memory; the log's write of that never got stored.
        val counted = event(5, repeats = 4)
        val archived = EventArchive.merge(ArchiveState(), listOf(counted), 2000)
        val older = listOf(event(5, repeats = 1))
        assertEquals(archived, EventArchive.merge(archived, older, 2000))
        // Also where the entry is found by identity only (behind a note).
        val noted = EventArchive.merge(archived, listOf(event(3)), 2000)
        assertEquals(noted, EventArchive.merge(noted, older + listOf(event(3)), 2000))
    }

    @Test
    fun theArchiveKeepsAtLeastTwiceTheLog() {
        // Every log entry with a note: a small archive must still hold the whole log, or merges would oscillate.
        store.values["event_seq"] = EventRing.MAX_SEQ - 1
        val l = log()
        val a = archiver(l, capacity = 10)
        a.transfer()
        for (i in 1..EventRing.CAPACITY) l.record(EventKind.BOOT, "e$i")
        assertTrue(a.transfer())
        val writes = file.writes
        val first = a.entries()
        assertEquals(2 * EventRing.CAPACITY, first!!.size)
        assertTrue(a.transfer())
        assertEquals(writes, file.writes)
        assertEquals(first, a.entries())
    }
}
