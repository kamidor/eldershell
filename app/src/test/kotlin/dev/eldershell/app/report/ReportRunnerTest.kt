package dev.eldershell.app.report

import dev.eldershell.app.Config
import dev.eldershell.app.admin.StatusArea
import dev.eldershell.app.diag.EventArchiver
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.EventLog
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.diag.FakeTextFile
import dev.eldershell.app.diag.LoggedEvent
import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneOffset
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

class ReportRunnerTest {
    private val start = 1_700_000_000_000L

    @Volatile private var now = start

    @Volatile private var enabled: Boolean? = true

    @Volatile private var call: Boolean? = false
    private var boot: Int? = 7
    private var random = 0.0
    private var mono = 1_000L

    @Volatile private var escape: Boolean? = false
    private var buildable = true
    private val log = mutableListOf<LoggedEvent>()
    private var lastSeq = 0L
    private var eventsReadable = true
    private var deviations: List<String>? = emptyList()
    private var statusReadable = true

    /** Whether the status's deviation inputs were all read ([ReportStatus.deviationsComplete]). */
    private var complete = true

    /** The deviations the builder's own status read sees, if not [deviations] (it reads the status again). */
    private var builtDeviations: (() -> List<String>?)? = null

    /** Called after each readable snapshot of the log was taken, before the runner sees it. */
    @Volatile private var onEvents: () -> Unit = {}
    private val fake = FakeStore()
    private val store = KeyValueReportStateStore(fake)
    private val target = FakeTarget()
    private val logged = mutableListOf<String>()

    private inner class FakeTarget : ReportTarget {
        override val id = "fake"
        override val needsNetwork = true
        override val manualOnly = false
        override val storesLocally = emptyList<String>()
        override val supportsNotices = true

        /** What went out: IMPORTANT_EVENTS, ALIVE, TEST or DOC. */
        val sent: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val texts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val script = ArrayDeque<SendResult>()

        /** Requests that began (network calls), counted before [onSend]. */
        val calls = AtomicInteger()

        @Volatile var identity: Long? = 1

        @Volatile var session: NetworkSendSession? = null
        var onSend: suspend () -> Unit = {}

        /** Called at each identity lookup, before it answers. */
        var onIdentity: suspend () -> Unit = {}

        override suspend fun isConfigured(): Boolean = throw AssertionError("the runner never asks isConfigured")
        override suspend fun send(report: Report, session: SendSession) = sendTracked(report, session).result
        override suspend fun setupIdentity(): Long? {
            onIdentity()
            return identity
        }
        override suspend fun sendTracked(report: Report, session: SendSession) =
            attempt("DOC", report.subject + "\n" + report.status, session)
        override suspend fun sendNoticeTracked(notice: ReportNotice, session: SendSession) =
            attempt(notice.kind.name, notice.text, session)

        private suspend fun attempt(kind: String, text: String, session: SendSession): SendAttempt {
            assertFalse(session.manual)
            this.session = session as NetworkSendSession
            assertFalse(session.isCancelled())
            val used = identity
            calls.incrementAndGet()
            onSend()
            sent += kind
            texts += text
            return SendAttempt(synchronized(script) { script.removeFirstOrNull() } ?: SendResult.Ok, used)
        }
    }

    private fun runner(stateStore: ReportStateStore = store, timeout: Long = Config.REPORT_SEND_TIMEOUT_MILLIS) =
        ReportRunner(
            target = target,
            stateStore = stateStore,
            enabled = { enabled },
            callActive = { call },
            events = { if (eventsReadable) EventLog.Snapshot(log.toList(), lastSeq).also { onEvents() } else null },
            status = { status(deviations).takeIf { statusReadable } },
            buildReport = {
                if (!buildable) {
                    null
                } else {
                    // Like the real builder: its own status read, serialised into the document it carries.
                    val built = status(builtDeviations?.invoke() ?: deviations.takeIf { statusReadable })
                    ReportDocument(
                        Report(
                            "report $now",
                            "deviations: ${built.deviations}\n",
                            "archive",
                            log.map { it.kind.name },
                            now,
                            lastSeq,
                        ),
                        Watermark.newest(log),
                        built,
                    )
                }
            },
            bootCount = { boot },
            wallClock = { now },
            escapeActive = { escape },
            monotonicClock = { mono },
            zone = { ZoneOffset.UTC },
            random = { random },
            sendTimeoutMillis = timeout,
            log = { logged += it },
        )

    private val r by lazy { runner() }

    private fun status(list: List<String>?) =
        ReportStatus(now, "1.0 (1)", true, 80, list, 3, start - 60_000, deviationsComplete = complete)

    /** Like the real log: numbered, a repeat folded into the newest entry, at most [EventRing.CAPACITY] entries. */
    private fun record(kind: EventKind, message: String = "m", at: Long = now): LoggedEvent {
        val last = log.lastOrNull()
        if (last != null && last.kind == kind && last.message == message && last.bootCount == (boot ?: -1)) {
            val folded = last.copy(wallMillis = at, repeats = last.repeats + 1)
            log[log.lastIndex] = folded
            return folded
        }
        lastSeq++
        val e = LoggedEvent(at, at - start, boot ?: -1, kind, message, seq = lastSeq)
        log += e
        while (log.size > EventRing.CAPACITY) log.removeAt(0)
        return e
    }

    private fun run(runner: ReportRunner = r) = runBlocking { runner.run() }

    private fun advance(millis: Long) {
        now += millis
    }

    /** What went out apart from the alive notices, which a test running over a day also sees. */
    private fun documents() = target.sent.filter { it != "ALIVE" }

    /** The first run sends the alive notice (no deviations: no document); afterwards only what the test does counts. */
    private fun settled(): ReportRunner {
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("ALIVE"), target.sent)
        target.sent.clear()
        target.texts.clear()
        return r
    }

    private val minute = 60_000L
    private val hour = 60 * minute

    // Result classes.

    @Test
    fun okAdvancesTheMarkOfExactlyWhatWasSentAfterTheSend() {
        settled()
        val crash = record(EventKind.CRASH)
        advance(31_000)
        // An event that comes while the alert is being sent is not covered by it.
        target.onSend = { if (target.sent.isEmpty()) record(EventKind.GUARD_SETUP_FAILED) }
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertEquals(Watermark.of(crash), r.state().alertMark)
        // The document's mark is the one its builder read: it holds the entry that came during the alert.
        assertEquals(lastSeq, r.state().reportMark.seq)
        assertTrue(target.texts[0].contains("CRASH"))
        assertFalse(target.texts[0].contains("GUARD_SETUP_FAILED"))
        target.onSend = {}
        target.sent.clear()
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        run()
        // The alert for the newer entry; the document that already held it is not sent again.
        assertEquals(listOf("IMPORTANT_EVENTS"), target.sent)
        assertTrue(target.texts.last().contains("GUARD_SETUP_FAILED"))
    }

    @Test
    fun heldBackIsNotAFailureAndIsCheckedAgainLater() {
        // A deviation: the first run sends the document too (a second item to send).
        deviations = listOf("policy:x")
        target.script += SendResult.HeldBack("no_network")
        val out = run()
        assertEquals(ReportOutcome.Kind.HELD_BACK, out.kind)
        assertEquals(Config.REPORT_HELD_BACK_RECHECK_MILLIS, out.nextRunMillis)
        assertEquals(0, r.state().failLevel)
        assertEquals(0L, r.state().nextRetryAt)
        assertEquals("no_network", r.state().heldBack)
        // No back-off: the next run (the re-check) sends at once.
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("ALIVE", "ALIVE", "DOC"), target.sent)
        assertEquals("", r.state().heldBack)
    }

    @Test
    fun retryLaterBacksOffWithJitterAndHonoursRetryAfter() {
        random = 1.0
        target.script += SendResult.RetryLater("io")
        val out = run()
        assertEquals(ReportOutcome.Kind.RETRY_LATER, out.kind)
        assertEquals(2 * minute + (2 * minute) / 10, out.nextRunMillis)
        assertEquals(1, r.state().failLevel)
        // In the back-off nothing is sent.
        advance(minute)
        assertEquals(ReportOutcome.Kind.BACKING_OFF, run().kind)
        assertEquals(1, target.sent.size)
        advance(2 * minute)
        target.script += SendResult.RetryLater("http_429", 600)
        assertEquals(10 * minute, run().nextRunMillis)
        assertEquals(2, r.state().failLevel)
        // The back-off wins when it is longer than the wait asked for.
        random = 0.0
        advance(10 * minute)
        target.script += SendResult.RetryLater("http_429", 5)
        assertEquals(15 * minute, run().nextRunMillis)
    }

    @Test
    fun rejectedDropsTheItemCountsRejectionsInARowAndOkResetsThem() {
        // A deviation: the first run sends the document too (a second item to send).
        deviations = listOf("policy:x")
        target.script += listOf(SendResult.Rejected("http_400"), SendResult.Rejected("http_400"))
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        // The alive notice and the document were both dropped; the target keeps running.
        assertEquals(listOf("ALIVE", "DOC"), target.sent)
        assertEquals(2, r.state().rejectedInRow)
        assertFalse(r.state().rejectionsInRowWarning)
        assertFalse(r.state().documentOwed)
        assertEquals(0, r.state().failLevel)
        // Not tried again before the spacing ...
        advance(Config.REPORT_DEVIATION_SPACING_MILLIS - 1)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        // ... then at a run without a notice: the rejected document did not report the deviation.
        advance(1)
        target.script += SendResult.Rejected("http_403")
        run()
        assertEquals(3, r.state().rejectedInRow)
        assertTrue(r.state().rejectionsInRowWarning)
        assertEquals("http_403", r.state().lastRejected)
        // The next Ok resets the count.
        advance(Config.REPORT_DEVIATION_SPACING_MILLIS)
        run()
        assertEquals(listOf("ALIVE", "DOC", "DOC", "DOC"), target.sent)
        assertEquals(0, r.state().rejectedInRow)
        assertFalse(r.state().rejectionsInRowWarning)
    }

    @Test
    fun setupNeededStopsAutomaticSendsUntilTheIdentityChanges() {
        target.identity = 4
        target.script += SendResult.SetupNeeded("not_configured")
        assertEquals(ReportOutcome.Kind.SETUP_NEEDED, run().kind)
        assertEquals(4L, r.state().stopIdentity)
        record(EventKind.CRASH)
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        val stopped = run()
        assertEquals(ReportOutcome.Kind.SETUP_NEEDED, stopped.kind)
        assertNull(stopped.nextRunMillis)
        assertEquals(ReportOutcome.Jobs.KEEP, stopped.jobs)
        assertEquals(1, target.sent.size)
        // An unknown identity now does not lift the stop.
        target.identity = null
        assertEquals(ReportOutcome.Kind.SETUP_NEEDED, run().kind)
        // New credentials saved: sends resume.
        target.identity = 5
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertFalse(r.state().stopped)
        assertEquals(listOf("ALIVE", "IMPORTANT_EVENTS", "ALIVE", "DOC"), target.sent)
    }

    @Test
    fun setupNeededIsLiftedByASuccessfulManualSend() {
        target.script += SendResult.SetupNeeded("credentials_malformed")
        run()
        assertTrue(r.state().stopped)
        r.manualSendSucceeded(null)
        assertFalse(r.state().stopped)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
    }

    @Test
    fun stopComesOnlyFromASendResultNeverFromNotConfigured() {
        // FakeTarget.isConfigured throws: the runner never asks it; only the class of a send's result stops it.
        target.script += SendResult.RetryLater("credentials_unreadable")
        assertEquals(ReportOutcome.Kind.RETRY_LATER, run().kind)
        assertFalse(r.state().stopped)
    }

    @Test
    fun aResultOfReplacedCredentialsSetsNoStopNoBackoffAndTheRunIsRepeated() {
        // A deviation: the first run sends the document too (a second item to send).
        deviations = listOf("policy:x")
        // Credentials saved while the first send ran: its SetupNeeded says nothing about the new ones.
        target.script += SendResult.SetupNeeded("credentials_malformed")
        target.onSend = { if (target.sent.isEmpty()) target.identity = 2 }
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertFalse(r.state().stopped)
        assertEquals(listOf("ALIVE", "ALIVE", "DOC"), target.sent)
        // The same for RetryLater (no back-off) and Rejected (nothing dropped).
        for (result in listOf(SendResult.RetryLater("io"), SendResult.Rejected("http_400"))) {
            target.sent.clear()
            advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
            target.script += result
            target.onSend = { if (target.sent.isEmpty()) target.identity = target.identity!! + 1 }
            assertEquals(ReportOutcome.Kind.SENT, run().kind)
            assertEquals(0, r.state().failLevel)
            assertEquals(0, r.state().rejectedInRow)
            // The deviation went to the old credentials only: the new chat gets the document too.
            assertEquals(listOf("ALIVE", "ALIVE", "DOC"), target.sent)
            assertEquals(target.identity, r.state().reportedIdentity)
        }
    }

    @Test
    fun credentialsChangedTwiceInARowAsksForASoonRunWithoutFailure() {
        target.onSend = { target.identity = target.identity!! + 1 }
        target.script += listOf(SendResult.RetryLater("io"), SendResult.RetryLater("io"))
        val out = run()
        assertEquals(ReportOutcome.Kind.CREDENTIALS_CHANGED, out.kind)
        assertEquals(Config.REPORT_COALESCE_MILLIS, out.nextRunMillis)
        assertEquals(0, r.state().failLevel)
    }

    // Marks.

    @Test
    fun aMarkAboveEverythingInTheLogDoesNotSwallowNewEvents() {
        settled()
        repeat(40) { record(EventKind.BOOT, "b$it") }
        record(EventKind.CRASH)
        advance(31_000)
        run()
        assertEquals(41L, r.state().alertMark.seq)
        // The log's storage was lost: numbering starts again at 1, below the mark.
        log.clear()
        lastSeq = 0
        record(EventKind.CRASH, "again")
        target.sent.clear()
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertEquals(1L, r.state().alertMark.seq)
    }

    @Test
    fun aRestartedNumberingThatPassedTheMarkIsFoundByTheEntryAtTheMark() {
        val old = LoggedEvent(start - hour, 0, 6, EventKind.CRASH, "old", seq = 3)
        val mark = Watermark.of(old)
        val restarted = (1L..5L).map { LoggedEvent(start + it, 0, 7, EventKind.BOOT, "n$it", seq = it) }
        assertTrue(mark.isVoid(restarted, 5))
        assertEquals(restarted, mark.newIn(restarted, 5))
        // The same log, not restarted: only the entries above the mark are new.
        val same = restarted.map { if (it.seq == 3L) old else it }
        assertFalse(mark.isVoid(same, 5))
        assertEquals(listOf(4L, 5L), mark.newIn(same, 5).map { it.seq })
        // Below the highest number used: void.
        assertTrue(mark.isVoid(emptyList(), 2))
        // The marked entry rotated out of the log: not void.
        assertFalse(mark.isVoid(same.drop(3), 5))
        assertFalse(Watermark.NONE.isVoid(emptyList(), 0))
    }

    @Test
    fun aRepeatFoldedIntoTheMarkedEntryIsNew() {
        settled()
        record(EventKind.CRASH, "same")
        advance(31_000)
        run()
        target.sent.clear()
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        record(EventKind.CRASH, "same")
        advance(31_000)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertEquals(2, r.state().alertMark.repeats)
        assertTrue(target.texts[2].contains("CRASH x2"))
    }

    // Limits.

    @Test
    fun aBurstWithinTheCoalescingWindowIsOneAlert() {
        settled()
        record(EventKind.CRASH, "a")
        val out = run()
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, out.kind)
        assertEquals(Config.REPORT_COALESCE_MILLIS, out.nextRunMillis)
        advance(10_000)
        record(EventKind.CRASH, "b")
        advance(10_000)
        record(EventKind.CRASH, "c")
        // The wait counts from the newest event.
        assertEquals(Config.REPORT_COALESCE_MILLIS, run().nextRunMillis)
        advance(30_000)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertTrue(target.texts[0].startsWith("ElderShell: 3 important events"))
        // An event dated after now (the clock was set back since) does not hold the alert: after the cool-down it goes.
        target.sent.clear()
        record(EventKind.CRASH, "d", at = now + 10 * hour)
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
    }

    @Test
    fun alertsWithinTheCooldownAreBundledNotDropped() {
        settled()
        record(EventKind.CRASH, "a")
        advance(31_000)
        run()
        target.sent.clear()
        advance(minute)
        record(EventKind.GUARD_SETUP_FAILED, "x")
        advance(minute)
        record(EventKind.CRASH, "b")
        advance(minute)
        val waiting = run()
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, waiting.kind)
        assertEquals(Config.REPORT_ALERT_COOLDOWN_MILLIS - 3 * minute, waiting.nextRunMillis)
        assertTrue(target.sent.isEmpty())
        advance(waiting.nextRunMillis!!)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertTrue(target.texts[2].startsWith("ElderShell: 2 important events"))
    }

    @Test
    fun theDailyCapPausesAlertsButNotTheAliveNotice() {
        settled()
        // The alerts begin 20 h before the alive notice is due, so it falls due while they pause.
        val first = start + Config.REPORT_ALIVE_PERIOD_MILLIS - 20 * hour
        now = first
        repeat(Config.REPORT_MAX_ALERTS) {
            record(EventKind.CRASH, "c$it")
            advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
            run()
        }
        assertEquals(Config.REPORT_MAX_ALERTS, target.sent.count { it == "IMPORTANT_EVENTS" })
        target.sent.clear()
        record(EventKind.ESCAPE_STARTED)
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        val paused = run()
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, paused.kind)
        assertTrue(target.sent.isEmpty())
        // Until the oldest alert is 24 h old.
        assertEquals(
            Config.REPORT_ALERT_WINDOW_MILLIS - Config.REPORT_MAX_ALERTS * Config.REPORT_ALERT_COOLDOWN_MILLIS,
            paused.nextRunMillis,
        )
        // The alive notice still goes out (a day after the first one), without a document (no deviation).
        now = start + Config.REPORT_ALIVE_PERIOD_MILLIS
        run()
        assertEquals(listOf("ALIVE"), target.sent)
        now = first + Config.REPORT_ALERT_WINDOW_MILLIS + Config.REPORT_ALERT_COOLDOWN_MILLIS
        target.sent.clear()
        run()
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
    }

    @Test
    fun escapeAndBadVersionPassTheCooldownOncePerBootButNotTheCap() {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        run()
        target.sent.clear()
        advance(minute)
        record(EventKind.ESCAPE_STARTED)
        advance(31_000)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertEquals(7L, r.state().bypassBoot)
        // A second one in the same boot waits for the cool-down.
        target.sent.clear()
        advance(minute)
        record(EventKind.UPDATE_BAD_VERSION)
        advance(31_000)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        // In the next boot it passes again.
        boot = 8
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        // Unknown boot: no pass.
        boot = null
        target.sent.clear()
        advance(minute)
        record(EventKind.ESCAPE_STARTED, "again")
        advance(31_000)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
    }

    @Test
    fun aPassOfTheCooldownStillRespectsTheCap() {
        val full = ReportState(
            lastAliveAt = now,
            lastReportAt = now,
            alertTimes = List(10) { now - it * minute },
            lastAlertAt = now,
        )
        record(EventKind.ESCAPE_STARTED)
        advance(31_000)
        val plan = ReportRunner.plan(full, EventLog.Snapshot(log, lastSeq), now, 7)
        assertTrue(plan.alert.isEmpty())
    }

    // Call, switch, settings.

    @Test
    fun duringACallTheRunIsDeferredWithoutFailureAndUnknownProceeds() {
        call = true
        val out = run()
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, out.kind)
        assertEquals(Config.REPORT_CALL_DEFER_MILLIS, out.nextRunMillis)
        assertTrue(target.sent.isEmpty())
        assertEquals(0, r.state().failLevel)
        call = null
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
    }

    @Test
    fun switchOffCancelsTheJobsAndUnreadableSettingsLeaveThem() {
        enabled = false
        val off = run()
        assertEquals(ReportOutcome.Kind.OFF, off.kind)
        assertEquals(ReportOutcome.Jobs.CANCEL, off.jobs)
        assertNull(off.nextRunMillis)
        enabled = null
        val unreadable = run()
        assertEquals(ReportOutcome.Kind.SETTINGS_UNREADABLE, unreadable.kind)
        assertEquals(ReportOutcome.Jobs.LEAVE, unreadable.jobs)
        assertTrue(target.sent.isEmpty())
    }

    // State, clock, errors.

    @Test
    fun aFailedStateWriteAfterOkDoesNotSendTheSameAgainInThisProcess() {
        settled()
        fake.failWrites = true
        record(EventKind.CRASH)
        advance(31_000)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertTrue(logged.contains("report: state not stored"))
        repeat(3) {
            advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
            assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        }
        assertEquals(2, target.sent.size)
        // The next process reads the store again and sends the same once more; so does every further process while
        // the store refuses writes (nothing is reserved before a send: duplicates, never a loss).
        repeat(2) {
            target.sent.clear()
            run(runner())
            assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        }
    }

    @Test
    fun theStateSurvivesInTheStoreWithoutSecrets() {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        target.script += listOf(SendResult.Ok, SendResult.RetryLater("io"))
        run()
        val loaded = store.load()
        assertEquals(r.state(), loaded)
        assertTrue(loaded!!.documentOwed)
        assertEquals(KeyValueReportStateStore.STRING_KEYS + KeyValueReportStateStore.LONG_KEYS, fake.values.keys)
        assertTrue(fake.values.values.none { it.toString().contains("token", ignoreCase = true) })
    }

    @Test
    fun aClockThatWentBackCausesNeitherSilenceNorABurst() {
        // Everything stored three days ahead: the clock went back.
        val ahead = now + 72 * hour
        val jumped = ReportState(
            lastAliveAt = ahead,
            lastReportAt = ahead,
            lastAlertAt = ahead,
            alertTimes = List(Config.REPORT_MAX_ALERTS) { ahead },
            failLevel = 3,
            nextRetryAt = ahead + 100 * hour,
            switchOn = true,
        )
        val normalized = ReportRunner.normalized(jumped, now)
        assertEquals(0L, normalized.lastAliveAt)
        assertEquals(now, normalized.lastAlertAt)
        assertEquals(List(Config.REPORT_MAX_ALERTS) { now }, normalized.alertTimes)
        assertEquals(now + Config.REPORT_RETRY_AFTER_MAX_MILLIS, normalized.nextRetryAt)
        // Within the tolerance a stored time counts as it is.
        assertEquals(now + hour, ReportRunner.normalized(ReportState(lastAliveAt = now + hour), now).lastAliveAt)

        store.save(jumped.copy(failLevel = 0, nextRetryAt = 0))
        record(EventKind.CRASH)
        advance(31_000)
        // The alive notice is due at once (no silence), the alert cap still holds (no burst) ...
        run()
        assertEquals(listOf("ALIVE"), target.sent)
        assertEquals(Config.REPORT_MAX_ALERTS, r.state().alertTimes.size)
        // ... and the corrected times were stored: a day later the alert goes.
        assertTrue(fake.values[KeyValueReportStateStore.LAST_ALERT_AT] as Long <= now)
        target.sent.clear()
        advance(Config.REPORT_ALERT_WINDOW_MILLIS)
        run()
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
    }

    @Test
    fun aBackoffFromAClockThatWentBackEndsWithinADay() {
        store.save(ReportState(switchOn = true, failLevel = 3, nextRetryAt = now + 500 * hour, failIdentity = 1))
        assertEquals(ReportOutcome.Kind.BACKING_OFF, run().kind)
        advance(Config.REPORT_RETRY_AFTER_MAX_MILLIS)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
    }

    @Test
    fun nothingThrowsOutOfARunButCancellationPassesThrough() {
        val broken = ReportRunner(
            target = target,
            stateStore = store,
            enabled = { true },
            callActive = { throw IllegalStateException("x") },
            events = { throw IllegalStateException("events") },
            status = { null },
            buildReport = { null },
            bootCount = { null },
            wallClock = { now },
            escapeActive = { false },
        )
        val out = runBlocking { broken.run() }
        assertEquals(ReportOutcome.Kind.ERROR, out.kind)
        assertNull(out.nextRunMillis)
        // The token was released: the next run is no BUSY.
        assertEquals(ReportOutcome.Kind.ERROR, runBlocking { broken.run() }.kind)
        target.onSend = { throw CancellationException("job stopped") }
        try {
            run()
            fail("cancellation must pass")
        } catch (e: CancellationException) {
            assertEquals("job stopped", e.message)
        }
        // The cancelled run released its token: the next run on the same instance works.
        target.onSend = {}
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("ALIVE"), target.sent)
    }

    @Test
    fun aStateStoreThatThrowsNeitherStopsNorBreaksTheRun() {
        var saves = 0
        val unreadable = object : ReportStateStore {
            override fun load(): ReportState = throw IllegalStateException("load")
            override fun save(state: ReportState): Boolean {
                saves++
                throw IllegalStateException("save")
            }
        }
        // Unreadable: nothing sent, nothing written over it, looked at again later.
        val out = run(runner(unreadable))
        assertEquals(ReportOutcome.Kind.STATE_UNREADABLE, out.kind)
        assertEquals(Config.REPORT_STATE_RECHECK_MILLIS, out.nextRunMillis)
        assertEquals(0, saves)
        assertTrue(target.sent.isEmpty())
        val throwing = object : ReportStateStore {
            override fun load(): ReportState = ReportState()
            override fun save(state: ReportState): Boolean = throw IllegalStateException("save")
        }
        val runner = runner(throwing)
        // A deviation: the document goes too, and memory keeps its fingerprint.
        deviations = listOf("policy:x")
        assertEquals(ReportOutcome.Kind.SENT, run(runner).kind)
        assertEquals(listOf("ALIVE", "DOC"), target.sent)
        // Memory holds what was sent: no loop.
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run(runner).kind)
        assertEquals(2, target.sent.size)
    }

    @Test
    fun aSendIsBoundedInTime() {
        target.onSend = { awaitCancellation() }
        val out = run(runner(timeout = 50))
        assertEquals(ReportOutcome.Kind.RETRY_LATER, out.kind)
        assertEquals(ReportRunner.SEND_TIMEOUT, out.reason)
    }

    @Test
    fun aCheckSendsNothingAndTakesNoRunToken() = runBlocking {
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
        assertTrue(target.sent.isEmpty())
        settled()
        record(EventKind.CRASH)
        assertEquals(Config.REPORT_COALESCE_MILLIS, r.check().nextRunMillis)
        // A check during a send does not make the run drop its result.
        advance(31_000)
        target.onSend = { if (target.sent.isEmpty()) r.check() }
        assertEquals(ReportOutcome.Kind.SENT, r.run().kind)
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
    }

    // Sequences.

    @Test
    fun burstOfCrashesThenEscape() {
        settled()
        repeat(3) {
            record(EventKind.CRASH, "loop")
            advance(2_000)
        }
        advance(30_000)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertTrue(target.texts[0].contains("CRASH x3"))
        target.sent.clear()
        record(EventKind.ESCAPE_STARTED)
        advance(31_000)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertTrue(target.texts[2].contains("ESCAPE_STARTED"))
        assertFalse(target.texts[2].contains("CRASH"))
    }

    @Test
    fun tooManyRequestsWithALongWait() {
        // A deviation: the first run sends the document too (a second item to send).
        deviations = listOf("policy:x")
        target.script += SendResult.RetryLater("http_429", 7_200)
        assertEquals(2 * hour, run().nextRunMillis)
        advance(hour)
        assertEquals(ReportOutcome.Kind.BACKING_OFF, run().kind)
        advance(hour)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("ALIVE", "ALIVE", "DOC"), target.sent)
    }

    @Test
    fun tenTransientFailuresThenRecovery() {
        repeat(Config.REPORT_MAX_URGENT_FAILURES) { i ->
            target.script += SendResult.RetryLater("io")
            val out = run()
            assertEquals(ReportOutcome.Kind.RETRY_LATER, out.kind)
            if (i < Config.REPORT_MAX_URGENT_FAILURES - 1) {
                assertEquals(Config.REPORT_BACKOFF_MILLIS[minOf(i, 6)], out.nextRunMillis)
                advance(out.nextRunMillis!!)
            } else {
                // Only the periodic job tries from now on.
                assertNull(out.nextRunMillis)
            }
        }
        assertEquals(Config.REPORT_MAX_URGENT_FAILURES, r.state().failLevel)
        // The full deadline is stored, and no hook gets an urgent run: not now, not after the deadline.
        assertEquals(now + Config.REPORT_BACKOFF_MILLIS.last(), r.state().nextRetryAt)
        val waiting = runBlocking { r.check() }
        assertEquals(ReportOutcome.Kind.BACKING_OFF, waiting.kind)
        assertNull(waiting.nextRunMillis)
        assertEquals(ReportOutcome.Kind.BACKING_OFF, run().kind)
        advance(6 * hour)
        assertNull(runBlocking { r.check() }.nextRunMillis)
        // Nor for an alert that waits for its coalescing.
        record(EventKind.CRASH)
        assertNull(runBlocking { r.check() }.nextRunMillis)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(0, r.state().failLevel)
        assertEquals(0L, r.state().nextRetryAt)
    }

    @Test
    fun rejectedDocumentAfterAnAcceptedNotice() {
        settled()
        record(EventKind.UPDATE_BAD_VERSION, "17")
        advance(31_000)
        target.script += listOf(SendResult.Ok, SendResult.Rejected("too_large"))
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertFalse(r.state().documentOwed)
        assertEquals(1, r.state().rejectedInRow)
        assertEquals(lastSeq, r.state().reportMark.seq)
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        target.sent.clear()
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun aDocumentOwedAfterItsNoticeIsSentAloneLater() {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        target.script += listOf(SendResult.Ok, SendResult.RetryLater("io"))
        run()
        assertTrue(r.state().documentOwed)
        target.sent.clear()
        advance(3 * minute)
        run()
        assertEquals(listOf("DOC"), target.sent)
        assertFalse(r.state().documentOwed)
    }

    @Test
    fun setupNeededNewCredentialsRecovery() {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        target.script += SendResult.SetupNeeded("not_configured")
        assertEquals(ReportOutcome.Kind.SETUP_NEEDED, run().kind)
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.SETUP_NEEDED, run().kind)
        target.identity = 2
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("IMPORTANT_EVENTS", "IMPORTANT_EVENTS", "DOC"), target.sent)
        assertEquals("", r.state().setupNeeded)
    }

    @Test
    fun lockedAtBootThenUnlockedWithoutASecondSignal() {
        // A deviation: the first run sends the document too (a second item to send).
        deviations = listOf("policy:x")
        record(EventKind.BOOT)
        target.identity = null
        target.script += SendResult.HeldBack("credentials_locked")
        val out = run()
        assertEquals(ReportOutcome.Kind.HELD_BACK, out.kind)
        // The urgent re-check is the only signal after the unlock.
        assertEquals(Config.REPORT_HELD_BACK_RECHECK_MILLIS, out.nextRunMillis)
        target.identity = 1
        advance(out.nextRunMillis!!)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("ALIVE", "ALIVE", "DOC"), target.sent)
    }

    @Test
    fun credentialsChangedDuringASend() {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        target.script += SendResult.Rejected("http_400")
        target.onSend = { if (target.sent.isEmpty()) target.identity = 9 }
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        // The alert rejected under the old credentials was not dropped: it went out with the new ones.
        assertEquals(listOf("IMPORTANT_EVENTS", "IMPORTANT_EVENTS", "DOC"), target.sent)
        assertEquals(0, r.state().rejectedInRow)
    }

    @Test
    fun withoutAReadableLogTheAliveNoticeAndDocumentStillGo() {
        eventsReadable = false
        run()
        assertEquals(listOf("ALIVE", "DOC"), target.sent)
        assertTrue(target.texts[0].contains("new events: unknown"))
    }

    // The daily alive notice and when the document goes.

    @Test
    fun theAliveNoticeIsDueOnceADay() {
        settled()
        // The periodic job's rhythm: nothing before the period is over ...
        repeat(((Config.REPORT_ALIVE_PERIOD_MILLIS - 1) / (6 * hour)).toInt()) {
            advance(6 * hour)
            assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        }
        now = start + Config.REPORT_ALIVE_PERIOD_MILLIS - 1
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
        // ... and the notice once it is.
        advance(1)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("ALIVE"), target.sent)
        assertEquals(now, r.state().lastAliveAt)
        assertEquals(24 * hour - hour, Config.REPORT_ALIVE_PERIOD_MILLIS)
    }

    @Test
    fun theDocumentGoesOnlyWhenTheDeviationsChange() {
        settled()
        // A new log entry alone (no important event) owes no document, also not with the notice.
        record(EventKind.BOOT)
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        run()
        assertEquals(listOf("ALIVE"), target.sent)
        // A new deviation: the next run sends the document on its own, without a notice.
        target.sent.clear()
        deviations = listOf("policy:x")
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("DOC"), target.sent)
        assertEquals(ReportRunner.deviationPrint(listOf("policy:x")), r.state().reportedDeviations)
        // Unchanged for two days (also in another order, or twice): only the notices.
        target.sent.clear()
        repeat(2 * 4) {
            deviations = if (it % 2 == 0) listOf("policy:x") else listOf("policy:x", "policy:x")
            advance(6 * hour)
            run()
        }
        assertEquals(listOf("ALIVE", "ALIVE"), target.sent)
        // A changed set (one more), then a changed one of the same size, then recovered (none left): one each.
        for (set in listOf(listOf("permission:y", "policy:x"), listOf("permission:y", "policy:z"), emptyList())) {
            target.sent.clear()
            deviations = set
            advance(6 * hour)
            run()
            assertEquals(listOf("DOC"), documents())
            assertEquals(ReportRunner.deviationPrint(set), r.state().reportedDeviations)
        }
        assertEquals("", r.state().reportedDeviations)
        target.sent.clear()
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun aNewImportantEventSendsOneAlertAndOneDocument() {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        target.sent.clear()
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun theFirstSwitchOnSendsADocumentOnlyWithADeviation() {
        deviations = listOf("policy:x")
        run()
        assertEquals(listOf("ALIVE", "DOC"), target.sent)
        assertEquals(ReportRunner.deviationPrint(listOf("policy:x")), r.state().reportedDeviations)
        // A fresh state without deviations: the notice only (see [settled]).
        target.sent.clear()
        deviations = emptyList()
        fake.values.clear()
        val fresh = runner()
        run(fresh)
        assertEquals(listOf("ALIVE"), target.sent)
        assertEquals("", fresh.state().reportedDeviations)
    }

    @Test
    fun anUnreadableStatusOwesTheDocumentOncePerNoticePeriod() {
        deviations = listOf("policy:x")
        run()
        target.sent.clear()
        val reported = r.state().reportedDeviations
        statusReadable = false
        // Not at every run while it stays unreadable ...
        repeat(((Config.REPORT_ALIVE_PERIOD_MILLIS - 1) / (6 * hour)).toInt()) {
            advance(6 * hour)
            run()
        }
        assertTrue(target.sent.isEmpty())
        // ... but with each notice; it never moves the fingerprint.
        repeat(2) {
            now = start + (it + 1) * Config.REPORT_ALIVE_PERIOD_MILLIS
            run()
            advance(6 * hour)
            run()
        }
        assertEquals(listOf("ALIVE", "DOC", "ALIVE", "DOC"), target.sent)
        assertEquals(reported, r.state().reportedDeviations)
        // Readable again with the deviation already reported: nothing.
        target.sent.clear()
        statusReadable = true
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun anUnreadableDeviationListCountsAsAnUnreadableStatus() {
        settled()
        deviations = null
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        run()
        assertEquals(listOf("ALIVE", "DOC"), target.sent)
        assertEquals("", r.state().reportedDeviations)
    }

    @Test
    fun theFingerprintMovesOnlyWithADocumentThatWentOut() {
        settled()
        val print = ReportRunner.deviationPrint(listOf("policy:x"))
        deviations = listOf("policy:x")
        advance(6 * hour)
        // A failed send owes nothing and keeps the old fingerprint; the next run compares again: retried, held back,
        // stopped.
        target.script += SendResult.RetryLater("io")
        assertEquals(ReportOutcome.Kind.RETRY_LATER, run().kind)
        assertFalse(r.state().documentOwed)
        assertEquals("", r.state().reportedDeviations)
        assertEquals("", store.load()!!.reportedDeviations)
        advance(hour)
        target.script += SendResult.HeldBack("no_network")
        assertEquals(ReportOutcome.Kind.HELD_BACK, run().kind)
        assertEquals("", r.state().reportedDeviations)
        target.script += SendResult.SetupNeeded("http_401")
        assertEquals(ReportOutcome.Kind.SETUP_NEEDED, run().kind)
        assertEquals("", r.state().reportedDeviations)
        // It goes out: the fingerprint moves in the same commit, stored.
        target.identity = 2
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("DOC", "DOC", "DOC", "DOC"), target.sent)
        assertFalse(r.state().documentOwed)
        assertEquals(print, r.state().reportedDeviations)
        assertEquals(print, store.load()!!.reportedDeviations)
        assertEquals(now, r.state().lastReportAt)
        // A document refused for its content is dropped, but the fingerprint stays: past the spacing it goes again.
        target.sent.clear()
        deviations = listOf("policy:y")
        advance(6 * hour)
        target.script += SendResult.Rejected("http_400")
        run()
        assertFalse(r.state().documentOwed)
        assertEquals(print, r.state().reportedDeviations)
        advance(6 * hour)
        run()
        assertEquals(listOf("DOC", "DOC"), target.sent)
        assertEquals(ReportRunner.deviationPrint(listOf("policy:y")), r.state().reportedDeviations)
    }

    @Test
    fun theDecisionAndTheFingerprintComeFromTheStatusTheDocumentWasBuiltFrom() {
        settled()
        val x = ReportRunner.deviationPrint(listOf("policy:x"))
        val y = ReportRunner.deviationPrint(listOf("policy:y"))
        // The runner's own status read equals the baseline (nothing reported), the builder's read sees y: the
        // document goes, shows y, and y is stored.
        deviations = emptyList()
        builtDeviations = { listOf("policy:y") }
        advance(6 * hour)
        run()
        assertEquals(listOf("DOC"), target.sent)
        assertTrue(target.texts.last().contains("deviations: [policy:y]"))
        assertEquals(y, r.state().reportedDeviations)
        // The runner's own read equals the new baseline y, the builder sees x: x goes out.
        deviations = listOf("policy:y")
        builtDeviations = { listOf("policy:x") }
        target.sent.clear()
        advance(6 * hour)
        run()
        assertEquals(listOf("DOC"), target.sent)
        assertTrue(target.texts.last().contains("deviations: [policy:x]"))
        assertEquals(x, r.state().reportedDeviations)
        // The runner's own read differs, the builder's does not: no document.
        target.sent.clear()
        deviations = listOf("policy:z")
        builtDeviations = { listOf("policy:x") }
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun theDocumentOfAnAlertStoresTheDeviationsItWasBuiltFrom() {
        settled()
        // Reported before: y, to chat 1.
        deviations = listOf("policy:y")
        advance(6 * hour)
        run()
        assertEquals(ReportRunner.deviationPrint(listOf("policy:y")), r.state().reportedDeviations)
        assertEquals(1L, r.state().reportedIdentity)
        target.sent.clear()
        target.identity = 2
        deviations = listOf("policy:x")
        advance(hour)
        record(EventKind.CRASH)
        advance(31_000)
        // The deviation clears while the alert is sent: the document shows the set its builder read, none.
        target.onSend = { if (target.sent.isEmpty()) deviations = emptyList() }
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertTrue(target.texts.last().contains("deviations: []"))
        // The alert's document replaced the set reported before, with the chat it went to.
        assertEquals("", r.state().reportedDeviations)
        assertEquals(2L, r.state().reportedIdentity)
        target.onSend = {}
        target.sent.clear()
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun aDeviationThatClearsBeforeTheNextRealRunSendsNothing() {
        settled()
        // Seen by a run that is deferred by a call: nothing is owed ...
        deviations = listOf("policy:x")
        call = true
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, run().kind)
        assertFalse(r.state().documentOwed)
        // ... and once it cleared, the next run sends nothing (no stale document).
        call = false
        deviations = emptyList()
        advance(Config.REPORT_CALL_DEFER_MILLIS)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        // The same after a failed upload: the back-off ends with nothing to send.
        deviations = listOf("policy:x")
        advance(6 * hour)
        target.script += SendResult.RetryLater("io")
        assertEquals(ReportOutcome.Kind.RETRY_LATER, run().kind)
        deviations = emptyList()
        advance(hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertEquals(listOf("DOC"), target.sent)
        assertEquals("", r.state().reportedDeviations)
    }

    @Test
    fun aFailedOrRejectedUploadDoesNotMoveTheFingerprint() {
        settled()
        deviations = listOf("policy:x")
        for (result in listOf(SendResult.RetryLater("io"), SendResult.Rejected("http_400"))) {
            advance(Config.REPORT_DEVIATION_SPACING_MILLIS)
            target.script += result
            run()
            assertEquals("", r.state().reportedDeviations)
            assertEquals("", store.load()!!.reportedDeviations)
            assertEquals(0L, r.state().reportedIdentity)
        }
        advance(Config.REPORT_DEVIATION_SPACING_MILLIS)
        run()
        assertEquals(listOf("DOC", "DOC", "DOC"), target.sent)
        assertEquals(ReportRunner.deviationPrint(listOf("policy:x")), store.load()!!.reportedDeviations)
        assertEquals(1L, store.load()!!.reportedIdentity)
    }

    @Test
    fun anIncompleteStatusIsNoComparison() {
        settled()
        deviations = listOf("volume:ring")
        advance(6 * hour)
        run()
        val reported = r.state().reportedDeviations
        // The volumes could not be read: the deviation is missing, but that is no recovery.
        complete = false
        deviations = emptyList()
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        // Nor is a new deviation reported from an incomplete status.
        deviations = listOf("volume:ring", "policy:x")
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertEquals(listOf("DOC"), target.sent)
        // The document of an alert still goes, without moving the fingerprint.
        record(EventKind.CRASH)
        advance(31_000)
        run()
        assertEquals(listOf("DOC", "IMPORTANT_EVENTS", "DOC"), target.sent)
        assertEquals(reported, r.state().reportedDeviations)
        // Complete again: the real change goes out.
        complete = true
        advance(6 * hour)
        run()
        assertEquals(listOf("DOC", "IMPORTANT_EVENTS", "DOC", "DOC"), documents())
        assertEquals(ReportRunner.deviationPrint(listOf("volume:ring", "policy:x")), r.state().reportedDeviations)
    }

    @Test
    fun newCredentialsCompareWithNothingReported() {
        settled()
        deviations = listOf("policy:x")
        advance(6 * hour)
        run()
        assertEquals(1L, r.state().reportedIdentity)
        // The same chat: nothing more. An unknown identity does not void the fingerprint either.
        target.identity = null
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        // Another chat: it gets the document once.
        target.identity = 9
        advance(6 * hour)
        run()
        advance(6 * hour)
        run()
        assertEquals(listOf("DOC", "DOC"), documents())
        assertEquals(9L, r.state().reportedIdentity)
        // No deviation: a new chat gets nothing for (b).
        deviations = emptyList()
        advance(6 * hour)
        run()
        target.sent.clear()
        target.identity = 10
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun credentialsReplacedDuringAnAcceptedUploadStoreTheOldIdentity() {
        settled()
        deviations = listOf("policy:x")
        // Saved while the document goes to chat 1, which accepts it.
        target.onSend = { target.identity = 2 }
        advance(6 * hour)
        run()
        target.onSend = {}
        assertEquals(listOf("DOC"), target.sent)
        assertEquals(ReportRunner.deviationPrint(listOf("policy:x")), store.load()!!.reportedDeviations)
        assertEquals(1L, store.load()!!.reportedIdentity)
        // So chat 2 has had nothing yet: past the spacing it gets the document.
        advance(Config.REPORT_DEVIATION_SPACING_MILLIS)
        run()
        assertEquals(listOf("DOC", "DOC"), target.sent)
        assertEquals(2L, r.state().reportedIdentity)
    }

    @Test
    fun anIncompleteStatusAtAnAcceptedNoticeOwesTheDocumentOncePerNoticePeriod() {
        settled()
        complete = false
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        run()
        assertEquals(listOf("ALIVE", "DOC"), target.sent)
        assertTrue(target.texts[0], target.texts[0].contains("\ndeviations: unknown (incomplete)\n"))
        assertEquals("", r.state().reportedDeviations)
        // Not again within the notice period while it stays incomplete.
        target.sent.clear()
        repeat(((Config.REPORT_ALIVE_PERIOD_MILLIS - 1) / (6 * hour)).toInt()) {
            advance(6 * hour)
            run()
        }
        assertTrue(target.sent.isEmpty())
        // A refused notice owes none.
        now = start + 2 * Config.REPORT_ALIVE_PERIOD_MILLIS
        target.script += SendResult.Rejected("http_400")
        run()
        assertEquals(listOf("ALIVE"), target.sent)
        assertFalse(r.state().documentOwed)
    }

    @Test
    fun aRejectedNoticeWithAnUnreadableLogOwesNoDocument() {
        settled()
        eventsReadable = false
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        target.script += SendResult.Rejected("http_400")
        run()
        assertEquals(listOf("ALIVE"), target.sent)
        assertFalse(r.state().documentOwed)
        assertEquals(now, r.state().lastAliveAt)
        // Accepted at the next notice: the document follows.
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        run()
        assertEquals(listOf("ALIVE", "ALIVE", "DOC"), target.sent)
    }

    @Test
    fun aStateFromBeforeTheFingerprintReadsAsNoDeviationsReported() {
        settled()
        advance(hour)
        // As an earlier version stored it: a document sent an hour ago, the key missing.
        store.save(r.state().copy(lastReportAt = now - hour))
        fake.values.remove(KeyValueReportStateStore.REPORTED_DEVIATIONS)
        assertEquals("", store.load()!!.reportedDeviations)
        // No deviation: nothing (no document just for the update).
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run(runner()).kind)
        // A deviation: one document at the first run, then none while it stays.
        fake.values.remove(KeyValueReportStateStore.REPORTED_DEVIATIONS)
        deviations = listOf("policy:x")
        val updated = runner()
        run(updated)
        assertEquals(listOf("DOC"), target.sent)
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run(updated).kind)
        assertEquals(listOf("DOC"), target.sent)
    }

    @Test
    fun aFlappingDeviationIsAttemptedAtMostOncePerSpacingAndNoHookAsksForIt() {
        settled()
        val attempts = mutableListOf<Long>()
        // Every other document refused.
        target.onSend = {
            attempts += now
            if (attempts.size % 2 == 1) target.script += SendResult.Rejected("http_400")
        }
        // A different set at every run, a run every hour for 22 hours, before the next alive notice is due (periodic
        // and one-shot runs alike).
        repeat(22) {
            deviations = listOf("policy:$it")
            // A hook (unlock, a new entry) does not ask for a run for it: only a run looks at it.
            assertEquals(ReportOutcome.Kind.NOTHING_DUE, runBlocking { r.check() }.kind)
            advance(hour)
            val out = run()
            // No run asks for another one for it.
            assertNull(out.nextRunMillis)
        }
        target.onSend = {}
        assertEquals(listOf("DOC"), target.sent.distinct())
        // The first at hour 1, then one every spacing up to hour 22 (the spacing is whole hours: runs are hourly).
        val spacing = Config.REPORT_DEVIATION_SPACING_MILLIS
        assertEquals(0L, spacing % hour)
        assertEquals((21 * hour / spacing + 1).toInt(), attempts.size)
        attempts.zipWithNext().forEach { (a, b) -> assertEquals(spacing, b - a) }
        assertEquals(4 * hour, Config.REPORT_DEVIATION_SPACING_MILLIS)
        assertEquals(6, attempts.size)
    }

    @Test
    fun theSpacingIsKeptAcrossAClockSetBack() {
        settled()
        deviations = listOf("policy:x")
        advance(6 * hour)
        run()
        // The clock goes back 3 hours: the stored attempt is ahead; it counts as now, so it holds (b) back for no
        // longer than the spacing, and not shorter either.
        deviations = listOf("policy:y")
        now -= 3 * hour
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertEquals(now, r.state().deviationAttemptAt)
        advance(Config.REPORT_DEVIATION_SPACING_MILLIS)
        run()
        assertEquals(listOf("DOC", "DOC"), target.sent)
    }

    @Test
    fun theReportChannelsOwnDeviationIsLeftOut() {
        assertEquals(StatusArea.REPORT.name.lowercase(Locale.ROOT) + ":", ReportRunner.OWN_DEVIATION_PREFIX)
        assertEquals("", ReportRunner.deviationPrint(listOf("report:telegram")))
        assertEquals(
            ReportRunner.deviationPrint(listOf("policy:x")),
            ReportRunner.deviationPrint(listOf("report:telegram", "policy:x")),
        )
        settled()
        // A failed send makes "Telegram status" red: no document for it, and none when it recovers.
        deviations = listOf("report:telegram")
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        deviations = emptyList()
        advance(6 * hour)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun theDeviationFingerprintIsShortAndStable() {
        assertEquals("", ReportRunner.deviationPrint(emptyList()))
        // The first 16 hex digits of the SHA-256 of the sorted ids joined by line breaks: fixed across versions.
        assertEquals("b248edc584794dcf", ReportRunner.deviationPrint(listOf("policy:b", "policy:a", "policy:a")))
        val many = List(500) { "policy:package.name.number$it" }
        assertEquals(16, ReportRunner.deviationPrint(many).length)
        assertTrue(ReportRunner.deviationPrint(many) != ReportRunner.deviationPrint(many.drop(1)))
    }

    // Concurrency: one run at a time, a token per run. A target that blocks without cooperating with cancellation.

    /** A run on a real thread of its own; [outcome] once it ended. */
    private inner class Background(runner: ReportRunner = r) {
        @Volatile var outcome: ReportOutcome? = null
        private val thread = Thread { outcome = runBlocking { runner.run() } }.apply { start() }

        fun join(): ReportOutcome {
            thread.join(10_000)
            assertFalse("the run did not end", thread.isAlive)
            return outcome!!
        }
    }

    /** The next send blocks (not cooperating with cancellation) until [release]; [entered] once it is inside. */
    private inner class Blocker {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        /** The session of the blocked send. */
        @Volatile var session: NetworkSendSession? = null

        init {
            var first = true
            target.onSend = {
                if (first) {
                    first = false
                    session = target.session
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }
        }

        fun awaitEntered() = assertTrue("the send did not start", entered.await(10, TimeUnit.SECONDS))
    }

    @Test(timeout = 30_000)
    fun aSecondRunWhileTheFirstSendsIsBusyAndOnlyOneRequestGoesOut() {
        // A deviation: the first run sends the document too (a second item to send).
        deviations = listOf("policy:x")
        val blocker = Blocker()
        val first = Background()
        try {
            blocker.awaitEntered()
            val writes = fake.batchWrites
            val second = run()
            assertEquals(
                ReportOutcome(ReportOutcome.Kind.BUSY, Config.REPORT_BUSY_RECHECK_MILLIS, reason = "busy"),
                second,
            )
            assertEquals(1, target.calls.get())
            // Nothing stored by the busy run.
            assertEquals(writes, fake.batchWrites)
        } finally {
            blocker.release.countDown()
        }
        assertEquals(ReportOutcome.Kind.SENT, first.join().kind)
        assertEquals(listOf("ALIVE", "DOC"), target.sent)
        // Once it ended, the next run may start.
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
    }

    @Test(timeout = 30_000)
    fun aManualSuccessWhileAnAutomaticSetupNeededIsInFlightWins() {
        // A deviation: the first run sends the document too (a second item to send).
        deviations = listOf("policy:x")
        target.script += SendResult.SetupNeeded("bot_blocked")
        val blocker = Blocker()
        val first = Background()
        try {
            blocker.awaitEntered()
            r.manualSendSucceeded(null)
            // The automatic send's transfer is broken off.
            assertTrue(blocker.session!!.isCancelled())
        } finally {
            blocker.release.countDown()
        }
        val late = first.join()
        assertEquals(ReportOutcome.Kind.SUPERSEDED, late.kind)
        assertEquals(ReportOutcome.Jobs.LEAVE, late.jobs)
        assertFalse(r.state().stopped)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("ALIVE", "ALIVE", "DOC"), target.sent)
    }

    @Test(timeout = 30_000)
    fun switchingOffDuringTheAlertDropsTheRunNoAliveNoticeAndNoDocument() {
        settled()
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        record(EventKind.CRASH)
        advance(31_000)
        val blocker = Blocker()
        val first = Background()
        try {
            blocker.awaitEntered()
            enabled = false
            assertEquals(ReportOutcome.Kind.OFF, runBlocking { r.check() }.kind)
            assertTrue(blocker.session!!.isCancelled())
        } finally {
            blocker.release.countDown()
        }
        assertEquals(ReportOutcome.Kind.SUPERSEDED, first.join().kind)
        assertEquals(listOf("IMPORTANT_EVENTS"), target.sent)
        assertFalse(r.state().switchOn)
    }

    @Test
    fun theSwitchAndTheCallAreLookedAtAgainBeforeEachRequest() {
        settled()
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        val crash = record(EventKind.CRASH)
        advance(31_000)
        target.onSend = { enabled = false }
        assertEquals(ReportOutcome.Kind.OFF, run().kind)
        assertEquals(listOf("IMPORTANT_EVENTS"), target.sent)
        // The alert's mark stays; the document it made owed stays owed.
        assertEquals(Watermark.of(crash), r.state().alertMark)
        assertTrue(r.state().documentOwed)
        target.onSend = { call = true }
        enabled = true
        target.sent.clear()
        val out = run()
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, out.kind)
        assertEquals(listOf("ALIVE"), target.sent)
        assertTrue(r.state().documentOwed)
    }

    @Test
    fun aManualSuccessWhileTheDocumentIsBuiltSendsNoDocument() {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        val runner = ReportRunner(
            target = target,
            stateStore = store,
            enabled = { enabled },
            callActive = { call },
            events = { EventLog.Snapshot(log.toList(), lastSeq) },
            status = { null },
            buildReport = {
                runnerRef!!.manualSendSucceeded(null)
                ReportDocument(Report("r", "s\n", "archive", emptyList(), now, lastSeq), Watermark.newest(log))
            },
            bootCount = { boot },
            wallClock = { now },
            escapeActive = { false },
            monotonicClock = { mono },
        )
        runnerRef = runner
        assertEquals(ReportOutcome.Kind.SUPERSEDED, run(runner).kind)
        assertEquals(listOf("IMPORTANT_EVENTS"), target.sent)
    }

    private var runnerRef: ReportRunner? = null

    @Test(timeout = 30_000)
    fun anAbandonedRunIsTakenOverAfterTheLeaseAndItsResultDropped() {
        val blocker = Blocker()
        val first = Background()
        try {
            blocker.awaitEntered()
            mono += Config.REPORT_RUN_LEASE_MILLIS - 1
            assertEquals(ReportOutcome.Kind.BUSY, run().kind)
            mono += 1
            // Taken over: the new run sends and stores; the old one's transfer is broken off.
            assertEquals(ReportOutcome.Kind.SENT, run().kind)
            assertTrue(blocker.session!!.isCancelled())
            // What the old send finally says is dropped.
            target.script += SendResult.SetupNeeded("bot_blocked")
        } finally {
            blocker.release.countDown()
        }
        val stored = r.state()
        assertEquals(ReportOutcome.Kind.SUPERSEDED, first.join().kind)
        assertEquals(stored, r.state())
        assertFalse(r.state().stopped)
    }

    @Test
    fun replacedCredentialsWhileASendTimedOutGetNoBackoff() {
        // The send hangs; meanwhile new credentials are saved. Its timeout belongs to the old ones.
        target.onSend = {
            if (target.identity == 1L) {
                target.identity = 2
                awaitCancellation()
            }
        }
        assertEquals(ReportOutcome.Kind.SENT, run(runner(timeout = 50)).kind)
        assertEquals(0, r.state().failLevel)
        assertEquals(0L, r.state().nextRetryAt)
    }

    @Test
    fun aBackoffOfReplacedCredentialsDoesNotHoldTheNewOnes() {
        target.script += SendResult.RetryLater("io")
        assertEquals(ReportOutcome.Kind.RETRY_LATER, run().kind)
        assertEquals(1L, r.state().failIdentity)
        assertEquals(ReportOutcome.Kind.BACKING_OFF, run().kind)
        target.identity = 2
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(0, r.state().failLevel)
        // An unknown identity never holds a back-off (nor a stop) for a run; a hook waits for its end only while the
        // identity is still unknown.
        val unknown = ReportState(switchOn = true, failLevel = 2, nextRetryAt = now + hour, lastAliveAt = 1)
        store.save(unknown)
        target.identity = null
        val waits = runBlocking { runner().check() }
        assertEquals(ReportOutcome.Kind.BACKING_OFF, waits.kind)
        assertEquals(hour, waits.nextRunMillis)
        target.identity = 2
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), runBlocking { runner().check() })
        target.sent.clear()
        assertEquals(ReportOutcome.Kind.SENT, run(runner()).kind)
        assertEquals(listOf("ALIVE"), target.sent)
        // A stop of an unknown identity: a hook gets no urgent run while the identity is still unknown ...
        store.save(ReportState(switchOn = true, setupNeeded = "x", stopIdentity = 0, lastAliveAt = 1))
        target.identity = null
        val stopped = runBlocking { runner().check() }
        assertEquals(ReportOutcome.Kind.SETUP_NEEDED, stopped.kind)
        assertNull(stopped.nextRunMillis)
        // ... a run still tries; and once an identity is known, a hook gets one.
        target.script += SendResult.SetupNeeded("not_configured")
        assertEquals(ReportOutcome.Kind.SETUP_NEEDED, run(runner()).kind)
        assertEquals(0L, store.load()!!.stopIdentity)
        target.identity = 3
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), runBlocking { runner().check() })
    }

    @Test(timeout = 30_000)
    fun replacedCredentialsWhileABlockedSendTimesOutGetNoBackoff() {
        // A target that does not cooperate with the cancellation; the credentials are replaced while it hangs, and it
        // is still inside the send when the timeout has passed.
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var first = true
        target.onSend = {
            if (first) {
                first = false
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
                awaitCancellation()
            }
        }
        val background = Background(runner(timeout = 50))
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            target.identity = 2
            Thread.sleep(100)
        } finally {
            release.countDown()
        }
        assertEquals(ReportOutcome.Kind.SENT, background.join().kind)
        assertTrue(logged.toString(), "report: credentials changed during the send (send_timeout)" in logged)
        assertEquals(0, store.load()!!.failLevel)
        assertEquals(0L, store.load()!!.nextRetryAt)
    }

    @Test
    fun theArchiveRaisingTheCounterOfALostLogDoesNotHideAnEscape() {
        val clock = FakeClock(elapsed = 1_000, boot = 7)
        val direct = Executor { it.run() }
        val file = FakeTextFile()
        var eventLog = EventLog(FakeStore(), clock, { now }, direct)
        var archiver = EventArchiver(file, eventLog, direct, 2000, 25)
        val runner = ReportRunner(
            target = target,
            stateStore = store,
            enabled = { true },
            callActive = { false },
            events = { eventLog.snapshot() },
            status = { null },
            buildReport = {
                eventLog.snapshot()?.let {
                    ReportDocument(Report("r", "s\n", "log", emptyList(), now, it.lastSeq), Watermark.newest(it.events))
                }
            },
            bootCount = { 7 },
            escapeActive = { false },
            wallClock = { now },
            monotonicClock = { mono },
        )
        assertEquals(ReportOutcome.Kind.SENT, run(runner).kind)
        repeat(99) { eventLog.record(EventKind.BOOT, "b$it") }
        eventLog.record(EventKind.CRASH, "c")
        advance(31_000)
        run(runner)
        assertEquals(100L, runner.state().alertMark.seq)
        assertTrue(archiver.transfer())
        // The log's storage is lost; the escape is recorded as #1 before the archive raises the counter to 100.
        eventLog = EventLog(FakeStore(), clock, { now }, direct)
        eventLog.record(EventKind.ESCAPE_STARTED, "crash_loop")
        archiver = EventArchiver(file, eventLog, direct, 2000, 25)
        assertTrue(archiver.transfer())
        assertEquals(100L, eventLog.snapshot()!!.lastSeq)
        assertEquals(1L, eventLog.snapshot()!!.events.single().seq)
        target.sent.clear()
        target.texts.clear()
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        run(runner)
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        assertTrue(target.texts.first().contains("ESCAPE_STARTED"))
        // The next entry is #101: new, and alerted.
        eventLog.record(EventKind.CRASH, "after")
        assertEquals(101L, eventLog.snapshot()!!.events.last().seq)
        target.sent.clear()
        target.texts.clear()
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        run(runner)
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        assertTrue(target.texts.first().contains("after"))
        assertFalse(target.texts.first().contains("ESCAPE_STARTED"))
    }

    // Owed alerts outlive the 50-entry log.

    @Test
    fun anEscapeThatRotatesOutWhileTheCapHoldsIsStillAlerted() {
        settled()
        repeat(Config.REPORT_MAX_ALERTS) {
            record(EventKind.CRASH, "c$it")
            advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
            run()
        }
        record(EventKind.ESCAPE_STARTED)
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertEquals(mapOf(EventKind.ESCAPE_STARTED to 1), r.state().owedAlert)
        // Another run sees it again: counted once.
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertEquals(mapOf(EventKind.ESCAPE_STARTED to 1), r.state().owedAlert)
        repeat(EventRing.CAPACITY) { record(EventKind.BOOT, "b$it") }
        assertTrue(log.none { it.kind == EventKind.ESCAPE_STARTED })
        target.sent.clear()
        target.texts.clear()
        now = start + Config.REPORT_ALERT_WINDOW_MILLIS + Config.REPORT_ALERT_COOLDOWN_MILLIS
        run()
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        assertTrue(target.texts.first().contains("ESCAPE_STARTED x1"))
        assertEquals(emptyMap<EventKind, Int>(), r.state().owedAlert)
    }

    // First switch-on (E).

    @Test
    fun theFirstSwitchOnSetsTheBaselineWithoutAnAlertExceptAnActiveEscape() {
        record(EventKind.CRASH, "old")
        record(EventKind.ESCAPE_STARTED, "old")
        advance(hour)
        escape = false
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("ALIVE"), target.sent)
        assertEquals(lastSeq, r.state().alertMark.seq)
        assertTrue(r.state().switchOn)
        // Off, an event, on again: a new baseline; this time an escape is active.
        enabled = false
        assertEquals(ReportOutcome.Kind.OFF, run().kind)
        assertFalse(r.state().switchOn)
        record(EventKind.CRASH, "while off")
        enabled = true
        escape = true
        target.sent.clear()
        target.texts.clear()
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        assertTrue(target.texts.first().contains("ESCAPE_STARTED"))
        assertFalse(target.texts.first().contains("CRASH"))
    }

    @Test
    fun anUnreadableStateStoreSendsNothingAndIsNeverWrittenOver() {
        fake.values[KeyValueReportStateStore.LAST_DAILY_AT] = now
        fake.unavailable = true
        val out = run()
        assertEquals(ReportOutcome.Kind.STATE_UNREADABLE, out.kind)
        assertEquals(Config.REPORT_STATE_RECHECK_MILLIS, out.nextRunMillis)
        r.manualSendSucceeded(null)
        assertEquals(ReportOutcome.Kind.STATE_UNREADABLE, runBlocking { r.check() }.kind)
        assertTrue(target.sent.isEmpty())
        assertEquals(0, fake.batchWrites)
        assertEquals(setOf(KeyValueReportStateStore.LAST_DAILY_AT), fake.values.keys)
        // Readable again: it goes on (an empty store would be a first switch-on).
        fake.unavailable = false
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, run().kind)
        assertEquals(now, fake.values[KeyValueReportStateStore.LAST_DAILY_AT])
    }

    // The level indexing at the limit.

    @Test
    fun aShortServerWaitAtTheFailureLimitUsesTheLastStep() {
        repeat(Config.REPORT_MAX_URGENT_FAILURES - 1) {
            target.script += SendResult.RetryLater("io")
            run()
            now = r.state().nextRetryAt
        }
        target.script += SendResult.RetryLater("http_429", 5)
        assertNull(run().nextRunMillis)
        assertEquals(now + Config.REPORT_BACKOFF_MILLIS.last(), r.state().nextRetryAt)
        // Past the limit, an alert that waits for its coalescing asks for no urgent run either.
        store.save(
            ReportState(switchOn = true, lastAliveAt = now, lastReportAt = now, failLevel = 10, failIdentity = 1),
        )
        record(EventKind.CRASH)
        val waiting = runBlocking { runner().check() }
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, waiting.kind)
        assertNull(waiting.nextRunMillis)
    }

    @Test
    fun aDocumentThatCannotBeBuiltStaysOwedAndIsTriedLater() {
        // Owed after an alert, no deviation: only the debt can bring the document of the retry.
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        buildable = false
        val out = run()
        assertEquals(ReportOutcome.Kind.DOCUMENT_NOT_BUILT, out.kind)
        assertEquals(Config.REPORT_BUILD_RETRY_MILLIS, out.nextRunMillis)
        assertTrue(r.state().documentOwed)
        buildable = true
        advance(Config.REPORT_BUILD_RETRY_MILLIS)
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertFalse(r.state().documentOwed)
    }

    @Test
    fun aDeviationOnlyDocumentThatCannotBeBuiltOwesNothingAndAsksForNoRun() {
        settled()
        deviations = listOf("policy:x")
        buildable = false
        advance(6 * hour)
        val out = run()
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, out.kind)
        assertNull(out.nextRunMillis)
        assertFalse(r.state().documentOwed)
        assertEquals(0L, r.state().deviationAttemptAt)
        // The next run that can build it sends it (no attempt was made, so no spacing).
        buildable = true
        advance(minute)
        run()
        assertEquals(listOf("DOC"), target.sent)
    }

    @Test
    fun anotherResultClassEndsTheRejectionsInARowButHeldBackDoesNot() {
        // A deviation: the first run sends the document too (a second item to send).
        deviations = listOf("policy:x")
        target.script += listOf(SendResult.Rejected("http_400"), SendResult.Rejected("http_400"))
        run()
        assertEquals(2, r.state().rejectedInRow)
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        target.script += SendResult.HeldBack("no_network")
        run()
        assertEquals(2, r.state().rejectedInRow)
        target.script += SendResult.RetryLater("io")
        run()
        assertEquals(0, r.state().rejectedInRow)
    }

    @Test
    fun aRunNeverAsksForItsNextRunSoonerThanTheFloor() {
        settled()
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        // An important event comes during the run, dated past its coalescing: due now, but asked for after the floor.
        target.onSend = { if (log.isEmpty()) record(EventKind.CRASH, at = now - minute) }
        val out = run()
        assertEquals(ReportOutcome.Kind.SENT, out.kind)
        assertEquals(Config.REPORT_MIN_DELAY_MILLIS, out.nextRunMillis)
        // A hook's check may say "due now".
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), runBlocking { r.check() })
    }

    // The baseline is set at the first observation, also by a check.

    @Test
    fun theFirstCheckSetsTheBaselineAndEventsAfterItAlert() = runBlocking {
        record(EventKind.CRASH, "old")
        advance(hour)
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
        assertEquals(Watermark.newest(log), store.load()!!.alertMark)
        record(EventKind.CRASH, "new")
        r.check()
        advance(31_000)
        r.run()
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        assertTrue(target.texts.first().contains("CRASH new"))
        assertFalse(target.texts.first().contains("old"))
    }

    // The escape state at switch-on, apart from the log.

    @Test
    fun anEscapeActiveAtSwitchOnIsOwedWithoutAReadableLog() {
        eventsReadable = false
        escape = true
        run()
        assertEquals(listOf("IMPORTANT_EVENTS", "ALIVE", "DOC"), target.sent)
        assertTrue(target.texts[0].contains("ESCAPE_STARTED x1"))
        assertTrue(target.texts[0].lines()[1] == ImportantEvents.ESCAPE_ACTIVE)
        assertTrue(target.texts[1].lines()[1] == ImportantEvents.ESCAPE_ACTIVE)
    }

    @Test
    fun anUnknownEscapeStateIsAskedAgainWithoutDueNowOnEveryHook() = runBlocking {
        eventsReadable = false
        escape = null
        r.run()
        assertEquals(listOf("ALIVE", "DOC"), target.sent)
        assertTrue(r.state().escapeUnresolved)
        // No "first switch-on, due now" again: a bounded re-check.
        repeat(2) {
            assertEquals(
                ReportOutcome(ReportOutcome.Kind.NOTHING_DUE, Config.REPORT_ESCAPE_RECHECK_MILLIS),
                r.check(),
            )
        }
        escape = true
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
        assertFalse(store.load()!!.escapeUnresolved)
        r.run()
        assertEquals("IMPORTANT_EVENTS", target.sent[2])
        // Resolved: no re-check any more.
        assertEquals(ReportOutcome(ReportOutcome.Kind.NOTHING_DUE, null), r.check())
    }

    // The final snapshot of a run is kept like the first.

    @Test
    fun anEscapeSeenAtTheEndOfARunIsKeptWhenItRotatesOut() {
        settled()
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        var first = true
        target.onSend = {
            if (first) {
                first = false
                record(EventKind.ESCAPE_STARTED, at = now - minute)
            }
        }
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(mapOf(EventKind.ESCAPE_STARTED to 1), store.load()!!.owedAlert)
        repeat(EventRing.CAPACITY) { record(EventKind.BOOT, "b$it") }
        target.sent.clear()
        target.texts.clear()
        run()
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        assertTrue(target.texts.first().contains("ESCAPE_STARTED x1"))
    }

    // A check paused between its snapshot and its commit while a run alerts and commits.

    @Test(timeout = 30_000)
    fun aStaleSnapshotNeverResurrectsAnAlertedEvent() {
        settled()
        record(EventKind.CRASH, "c1")
        advance(31_000)
        val paused = CountDownLatch(1)
        val runDone = CountDownLatch(1)
        val pauseIn = java.util.concurrent.atomic.AtomicReference<Thread>()
        onEvents = {
            if (pauseIn.compareAndSet(Thread.currentThread(), null)) {
                paused.countDown()
                // With the snapshot taken under the state lock the run cannot commit meanwhile: this times out.
                runDone.await(2, TimeUnit.SECONDS)
            }
        }
        val checker = Thread { runBlocking { r.check() } }
        pauseIn.set(checker)
        checker.start()
        assertTrue(paused.await(10, TimeUnit.SECONDS))
        record(EventKind.CRASH, "c2", at = now - minute)
        val runner = Thread {
            runBlocking { r.run() }
            runDone.countDown()
        }.apply { start() }
        checker.join(10_000)
        runner.join(10_000)
        assertFalse(checker.isAlive || runner.isAlive)
        assertEquals(listOf("IMPORTANT_EVENTS", "DOC"), target.sent)
        assertEquals(emptyMap<EventKind, Int>(), r.state().owedAlert)
        assertEquals(Watermark.newest(log), r.state().owedMark)
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        run()
        assertEquals(1, target.sent.count { it == "IMPORTANT_EVENTS" })
    }

    // A repeat folded into an alerted entry is owed.

    @Test
    fun aRepeatOfAnAlertedEntryIsKeptWhenItRotatesOutDuringTheCooldown() = runBlocking {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        r.run()
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        target.sent.clear()
        target.texts.clear()
        record(EventKind.CRASH)
        assertEquals(2, log.last().repeats)
        advance(31_000)
        assertEquals(ReportOutcome.Kind.NOTHING_DUE, r.check().kind)
        assertEquals(mapOf(EventKind.CRASH to 1), r.state().owedAlert)
        repeat(EventRing.CAPACITY) { record(EventKind.BOOT, "b$it") }
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        r.run()
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        assertTrue(target.texts.first().contains("CRASH x1"))
    }

    // An owed alert sent while the log is unreadable covers what it named.

    @Test
    fun anOwedAlertSentWithoutTheLogIsNotSentAgainOnceTheLogIsBack() = runBlocking {
        settled()
        record(EventKind.ESCAPE_STARTED)
        r.check()
        assertEquals(mapOf(EventKind.ESCAPE_STARTED to 1), r.state().owedAlert)
        eventsReadable = false
        advance(31_000)
        r.run()
        assertEquals(listOf("IMPORTANT_EVENTS"), target.sent)
        eventsReadable = true
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        r.run()
        assertEquals(1, target.sent.count { it == "IMPORTANT_EVENTS" })
        assertEquals(emptyMap<EventKind, Int>(), r.state().owedAlert)
    }

    @Test
    fun aBaselineSetDuringAnOwedAlertIsNotMovedBack() = runBlocking {
        record(EventKind.CRASH, "old")
        eventsReadable = false
        escape = true
        target.onSend = {
            if (!eventsReadable) {
                eventsReadable = true
                r.check()
            }
        }
        r.run()
        assertEquals("IMPORTANT_EVENTS", target.sent.first())
        assertEquals(Watermark.newest(log), r.state().alertMark)
        assertEquals(emptyMap<EventKind, Int>(), r.state().owedAlert)
        advance(Config.REPORT_ALERT_COOLDOWN_MILLIS)
        r.run()
        assertEquals(1, target.sent.count { it == "IMPORTANT_EVENTS" })
    }

    @Test
    fun theLastGateIsAfterTheIdentityLookupRightBeforeTheTarget() {
        settled()
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        var first = true
        target.onIdentity = {
            if (first) {
                first = false
                call = true
            }
        }
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, run().kind)
        assertTrue(target.sent.isEmpty())
        call = false
        first = true
        target.onIdentity = {
            if (first) {
                first = false
                r.manualSendSucceeded(null)
            }
        }
        assertEquals(ReportOutcome.Kind.SUPERSEDED, run().kind)
        assertTrue(target.sent.isEmpty())
    }

    @Test
    fun aRunTakenOverDuringTheLookupAfterTheSendIsNotRepeated() {
        target.script += SendResult.RetryLater("io")
        var lookups = 0
        target.onIdentity = {
            if (++lookups == 2) {
                r.manualSendSucceeded(null)
                target.identity = 2
            }
        }
        assertEquals(ReportOutcome.Kind.SUPERSEDED, run().kind)
        assertFalse(logged.toString(), logged.any { it.startsWith("report: credentials changed") })
        assertEquals(listOf("ALIVE"), target.sent)
    }

    // A manual success while the state cannot be read.

    @Test
    fun aManualSuccessWhileTheStateIsUnreadableLiftsTheStopLater() {
        store.save(
            ReportState(
                switchOn = true,
                lastAliveAt = start - Config.REPORT_ALIVE_PERIOD_MILLIS,
                setupNeeded = "bot_blocked",
                stopIdentity = 1,
            ),
        )
        fake.unavailable = true
        assertFalse(r.manualSendSucceeded(null))
        assertEquals(ReportOutcome.Kind.STATE_UNREADABLE, run().kind)
        fake.unavailable = false
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertFalse(store.load()!!.stopped)
        assertTrue(r.manualSendSucceeded(null))
    }

    // Past the failure limit HeldBack and a call ask for no urgent run either.

    @Test
    fun pastTheFailureLimitHeldBackAndACallAskForNoUrgentRun() {
        store.save(ReportState(switchOn = true, lastAliveAt = 1, failLevel = 10, failIdentity = 1))
        target.script += SendResult.HeldBack("locked")
        val held = run(runner())
        assertEquals(ReportOutcome.Kind.HELD_BACK, held.kind)
        assertNull(held.nextRunMillis)
        call = true
        val deferred = run(runner())
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, deferred.kind)
        assertNull(deferred.nextRunMillis)
    }

    // An escape that started while the baseline waited for a readable log.

    @Test
    fun aBaselineSetLaterAsksForTheEscapeStateAgain() = runBlocking {
        eventsReadable = false
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
        assertTrue(r.state().baselineOwed)
        assertFalse(r.state().escapeUnresolved)
        record(EventKind.ESCAPE_STARTED)
        escape = true
        advance(31_000)
        eventsReadable = true
        assertEquals(ReportOutcome.Kind.SENT, r.run().kind)
        assertEquals(listOf("IMPORTANT_EVENTS", "ALIVE", "DOC"), target.sent)
        assertTrue(target.texts[0], target.texts[0].contains("ESCAPE_STARTED x1"))
        // Unknown at that moment: asked again later.
        val waiting = ReportState(switchOn = true, baselineOwed = true)
        val unknown = ReportRunner.observed(waiting, EventLog.Snapshot(log.toList(), lastSeq), null)
        assertFalse(unknown.baselineOwed)
        assertTrue(unknown.escapeUnresolved)
        assertTrue(unknown.owedAlert.isEmpty())
    }

    // An escape already owed stands for the active escape.

    @Test
    fun anEscapeAlreadyOwedIsNotCountedTwiceWhenTheProbeResolves() {
        val owed = ReportState(
            switchOn = true,
            escapeUnresolved = true,
            owedAlert = mapOf(EventKind.ESCAPE_STARTED to 2, EventKind.CRASH to 2),
            owedAlertAt = start,
        )
        // The entries rotated out (or the log is unreadable): the owed count is their only trace.
        val resolved = ReportRunner.observed(owed, null, true)
        assertFalse(resolved.escapeUnresolved)
        assertEquals(mapOf(EventKind.ESCAPE_STARTED to 2, EventKind.CRASH to 2), resolved.owedAlert)
        // Without an owed escape the active one is owed once.
        val fresh = ReportRunner.observed(owed.copy(owedAlert = mapOf(EventKind.CRASH to 2)), null, true)
        assertEquals(mapOf(EventKind.CRASH to 2, EventKind.ESCAPE_STARTED to 1), fresh.owedAlert)
    }

    // A manual success lifts only what its identity holds, and is stored once a write succeeds.

    @Test
    fun aManualSuccessLiftsOnlyTheStopAndBackoffOfItsIdentity() {
        val stopped = ReportState(
            switchOn = true,
            setupNeeded = "bot_blocked",
            stopIdentity = 1,
            failLevel = 3,
            nextRetryAt = now + hour,
            failIdentity = 1,
        )
        store.save(stopped)
        assertTrue(r.manualSendSucceeded(2))
        assertTrue(r.state().stopped)
        assertEquals(3, r.state().failLevel)
        assertTrue(r.manualSendSucceeded(1))
        assertFalse(r.state().stopped)
        assertEquals(0, r.state().failLevel)
        assertEquals(0L, r.state().nextRetryAt)
        // Unknown: lifts both as before; a stored unknown identity (0) is lifted by any.
        assertFalse(ReportRunner.manualReset(stopped, null).stopped)
        assertEquals(0, ReportRunner.manualReset(stopped, null).failLevel)
        assertFalse(ReportRunner.manualReset(stopped.copy(stopIdentity = 0), 5).stopped)
    }

    @Test
    fun aManualSuccessKeptWhileUnreadableIsWrittenAgainUntilAWriteSucceeds() {
        store.save(ReportState(switchOn = true, lastAliveAt = now, setupNeeded = "bot_blocked", stopIdentity = 1))
        fake.unavailable = true
        assertFalse(r.manualSendSucceeded(1))
        fake.unavailable = false
        fake.failWrites = true
        // The first readable load applies it; the write fails.
        assertFalse(r.state().stopped)
        assertTrue(store.load()!!.stopped)
        fake.failWrites = false
        // Nothing else is written meanwhile: the next load writes it again.
        assertFalse(r.state().stopped)
        assertFalse(store.load()!!.stopped)
    }

    // Past the failure limit a build failure and a busy run ask for no urgent run either.

    @Test
    fun pastTheFailureLimitABuildFailureAndABusyRunAskForNoUrgentRun() {
        store.save(
            ReportState(switchOn = true, lastAliveAt = now, documentOwed = true, failLevel = 10, failIdentity = 1),
        )
        buildable = false
        val notBuilt = run()
        assertEquals(ReportOutcome.Kind.DOCUMENT_NOT_BUILT, notBuilt.kind)
        assertNull(notBuilt.nextRunMillis)
        buildable = true
        var busy: ReportOutcome? = null
        target.onSend = { busy = r.run() }
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(ReportOutcome.Kind.BUSY, busy!!.kind)
        assertNull(busy.nextRunMillis)
    }

    // A check respects the deferral of the last run.

    @Test
    fun aCheckKeepsTheDeferralOfTheLastRunUntilItHasPassed() = runBlocking {
        settled()
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        call = true
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, r.run().kind)
        call = false
        assertEquals(
            ReportOutcome(ReportOutcome.Kind.CALL_ACTIVE, Config.REPORT_CALL_DEFER_MILLIS, reason = "call"),
            r.check(),
        )
        mono += 4 * minute
        assertEquals(minute, r.check().nextRunMillis)
        // A new important event that is not urgent waits too.
        record(EventKind.CRASH)
        advance(31_000)
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, r.check().kind)
        mono += minute
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
        // HELD_BACK: the same.
        target.script += SendResult.HeldBack("no_network")
        assertEquals(ReportOutcome.Kind.HELD_BACK, r.run().kind)
        assertEquals(Config.REPORT_HELD_BACK_RECHECK_MILLIS, r.check().nextRunMillis)
        // A new urgent event may ask for a sooner run, never below the floor (the alive notice is due already).
        record(EventKind.ESCAPE_STARTED)
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, Config.REPORT_MIN_DELAY_MILLIS), r.check())
    }

    @Test
    fun aCheckKeepsTheDeferralOfABuildFailureAndABusyRun() = runBlocking {
        settled()
        record(EventKind.CRASH)
        advance(31_000)
        buildable = false
        assertEquals(ReportOutcome.Kind.DOCUMENT_NOT_BUILT, r.run().kind)
        val notBuilt = r.check()
        assertEquals(ReportOutcome.Kind.DOCUMENT_NOT_BUILT, notBuilt.kind)
        assertEquals(Config.REPORT_BUILD_RETRY_MILLIS, notBuilt.nextRunMillis)
        buildable = true
        var busy: ReportOutcome? = null
        target.onSend = {
            r.run()
            busy = r.check()
        }
        assertEquals(ReportOutcome.Kind.SENT, r.run().kind)
        assertEquals(ReportOutcome.Kind.BUSY, busy!!.kind)
        assertEquals(Config.REPORT_BUSY_RECHECK_MILLIS, busy.nextRunMillis)
    }

    @Test
    fun aDeferralIsDroppedByNewCredentialsAManualSuccessAndTheSwitch() = runBlocking {
        settled()
        advance(Config.REPORT_ALIVE_PERIOD_MILLIS)
        call = true
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, r.run().kind)
        call = false
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, r.check().kind)
        target.identity = 2
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
        call = true
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, r.run().kind)
        call = false
        r.manualSendSucceeded(2)
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
        call = true
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, r.run().kind)
        call = false
        enabled = false
        assertEquals(ReportOutcome.Kind.OFF, r.check().kind)
        enabled = true
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
        // A run that sent everything due drops it too.
        call = true
        assertEquals(ReportOutcome.Kind.CALL_ACTIVE, r.run().kind)
        call = false
        assertEquals(ReportOutcome.Kind.SENT, r.run().kind)
        record(EventKind.CRASH)
        advance(31_000)
        assertEquals(ReportOutcome(ReportOutcome.Kind.SENT, 0), r.check())
    }

    // The alive notice states an active escape also without a readable status.

    @Test
    fun theAliveNoticeStatesAnActiveEscapeWithoutAReadableStatus() {
        statusReadable = false
        escape = true
        assertEquals(ReportOutcome.Kind.SENT, run().kind)
        assertEquals(listOf("IMPORTANT_EVENTS", "ALIVE", "DOC"), target.sent)
        assertEquals(
            listOf("ElderShell alive", ImportantEvents.ESCAPE_ACTIVE, "status: unknown", ""),
            target.texts[1].lines(),
        )
    }
}
