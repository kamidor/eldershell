package dev.eldershell.app.diag

import dev.eldershell.app.policy.FakeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessExitsTest {
    private val store = FakeStore()
    private val recorded = mutableListOf<Pair<EventKind, String>>()
    private val recorder = ProcessExitRecorder(store) { kind, message -> recorded += kind to message }

    // 2025-12-20T01:00:00Z
    private val t0 = 1_766_192_400_000L

    private fun anr(at: Long, cause: String = "input") = ProcessExit(at, EventKind.ANR, 0, 100, cause)
    private fun native(at: Long) = ProcessExit(at, EventKind.NATIVE_CRASH, 11, 125)

    @Test
    fun theFirstRunOnlyRemembersTheNewestExit() {
        assertEquals(0, recorder.handle(listOf(anr(t0), native(t0 + 5))))
        assertTrue(recorded.isEmpty())
        assertEquals(t0 + 5, store.values[ProcessExitRecorder.SEEN_UNTIL])
        // Nothing at all on the first run: later exits are all new.
        val empty = FakeStore()
        ProcessExitRecorder(empty) { _, _ -> }.handle(emptyList())
        assertEquals(0L, empty.values[ProcessExitRecorder.SEEN_UNTIL])
    }

    @Test
    fun eachExitIsRecordedOnceOldestFirst() {
        store.values[ProcessExitRecorder.SEEN_UNTIL] = t0
        // The history comes newest first; the kept exit itself and older ones are not recorded again.
        assertEquals(2, recorder.handle(listOf(native(t0 + 2_000), anr(t0 + 1_000), anr(t0), anr(t0 - 1))))
        assertEquals(
            listOf(
                EventKind.ANR to "at=2025-12-20T01:00:01Z cause=input importance=100",
                EventKind.NATIVE_CRASH to "at=2025-12-20T01:00:02Z signal=11 importance=125",
            ),
            recorded,
        )
        assertEquals(t0 + 2_000, store.values[ProcessExitRecorder.SEEN_UNTIL])
        // The next start sees the same history: nothing new.
        assertEquals(0, recorder.handle(listOf(native(t0 + 2_000), anr(t0 + 1_000))))
        assertEquals(2, recorded.size)
    }

    @Test
    fun aBurstIsCappedToTheNewest() {
        store.values[ProcessExitRecorder.SEEN_UNTIL] = 0L
        val burst = (1..8).map { anr(t0 + it * 1_000L) }
        assertEquals(ProcessExitRecorder.MAX_RECORDED, recorder.handle(burst))
        assertTrue(recorded.first().second.startsWith("at=2025-12-20T01:00:04Z"))
        assertEquals(t0 + 8_000, store.values[ProcessExitRecorder.SEEN_UNTIL])
    }

    @Test
    fun aMarkThatCannotBeStoredRecordsNothing() {
        store.values[ProcessExitRecorder.SEEN_UNTIL] = t0
        store.failWrites = true
        assertEquals(0, recorder.handle(listOf(anr(t0 + 1))))
        assertTrue(recorded.isEmpty())
    }

    @Test
    fun neverThrows() {
        store.values[ProcessExitRecorder.SEEN_UNTIL] = t0
        val throwing = ProcessExitRecorder(store) { _, _ -> throw IllegalStateException("boom") }
        assertEquals(0, throwing.handle(listOf(anr(t0 + 1))))
    }

    @Test
    fun theAnrCauseIsAFixedToken() {
        assertEquals(
            "input",
            ProcessExits.anrCause("Input dispatching timed out (abc Window{1 u0 dev.eldershell.app/.HomeActivity})"),
        )
        assertEquals("service", ProcessExits.anrCause("executing service dev.eldershell.app/.guard.VolumeGuardService"))
        assertEquals(
            "foreground_service",
            ProcessExits.anrCause("Context.startForegroundService() did not then call Service.startForeground()"),
        )
        assertEquals("broadcast", ProcessExits.anrCause("Broadcast of Intent { act=android.intent.action.BOOT }"))
        assertEquals("provider", ProcessExits.anrCause("ContentProvider not responding"))
        assertEquals("other", ProcessExits.anrCause("Anna Beispiel +4915500000001"))
        assertEquals("unknown", ProcessExits.anrCause(null))
        // The message carries the token, never the text.
        val message = ProcessExits.message(anr(t0, ProcessExits.anrCause("Window{1 u0 Anna}")))
        assertEquals("at=2025-12-20T01:00:00Z cause=other importance=100", message)
    }
}
