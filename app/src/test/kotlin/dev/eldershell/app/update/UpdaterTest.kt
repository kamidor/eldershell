package dev.eldershell.app.update

import android.content.pm.PackageInstaller
import dev.eldershell.app.Config
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.StatusArea
import dev.eldershell.app.admin.StatusEntry
import dev.eldershell.app.admin.UPDATE_FAULTY
import dev.eldershell.app.admin.statusEntries
import dev.eldershell.app.admin.statusSummary
import dev.eldershell.app.admin.updateIndicator
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.net.PinnedRoute
import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.update.UpdateOutcome.Kind
import dev.eldershell.app.work.RunControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class UpdaterTest {
    private val sha = "cd".repeat(32)
    private val t0 = 1_800_000_000_000L
    private val day = ReleaseSelection.DAY_MILLIS

    /** Thrown by [FakeOps] to stand for the process being killed at that step. */
    private class Death : Error()

    private inner class FakeOps : UpdateOps {
        var installed = 2L
        var list: UpdateHttp.ListResult = UpdateHttp.ListResult.Ok("[]", "\"e1\"", t0)
        var downloaded: UpdateHttp.DownloadResult = UpdateHttp.DownloadResult.Ok(sha)
        var downloadedFor: (Long) -> UpdateHttp.DownloadResult? = { null }

        /** The checksum file's text; null: fetching it fails with [checksumFailure]. */
        var checksum: String? = null
        var checksumFailure = "io:SocketTimeoutException"
        var checksumHook: () -> Unit = {}
        var verifyResult: String? = null
        var sessionIsActive = false
        var cancelCheck: (() -> Boolean)? = null
        var commitInstalls = true
        var dieAt: String? = null
        var serverNow: (() -> Long)? = { now }

        /** The store as persisted at the moment of the simulated death. */
        var snapshot: Map<String, Any>? = null
        val calls = mutableListOf<String>()
        var files = false

        /** Set once the "process" died: everything after that is the dead process's and is not recorded. */
        var dead = false

        private fun step(name: String) {
            if (dead) throw Death()
            calls += name
            if (dieAt == name) die()
        }

        fun die(): Nothing {
            snapshot = store.values.toMap()
            dead = true
            throw Death()
        }

        override fun installedVersionCode(): Long {
            if (dead) throw Death()
            return installed
        }

        /** The admin's allowance each request was made with, in order. */
        val allowances = mutableListOf<Boolean>()

        /**
         * The route a request ("list", "checksum" or "download") goes over with the real HTTP client, as in the app;
         * null: the fake answers it.
         */
        var viaHttp: (String) -> NetworkRoute? = { null }
        private val http = UpdateHttp(UpdateEndpoint("https://api.github.com", "owner/repo"))

        /** Run when the list is fetched, e.g. to lose the network meanwhile. */
        var onFetch: () -> Unit = {}

        override fun fetch(etag: String?, meteredAllowed: Boolean): UpdateHttp.ListResult {
            step("fetch:${etag ?: "-"}")
            allowances += meteredAllowed
            onFetch()
            viaHttp("list")?.let { route -> return route.use { http.fetchReleases(etag, it) } }
            // The server's Date follows the device clock unless a test sets its own (serverNow = null).
            val date = serverNow?.invoke() ?: return list
            return when (val l = list) {
                is UpdateHttp.ListResult.Ok -> l.copy(dateMillis = date)
                is UpdateHttp.ListResult.NotModified -> l.copy(dateMillis = date)
                else -> l
            }
        }
        override fun download(
            release: Release,
            meteredAllowed: Boolean,
            cancelled: () -> Boolean,
        ): UpdateHttp.DownloadResult {
            step("download:${release.versionCode}")
            allowances += meteredAllowed
            cancelCheck = cancelled
            onDownload()
            files = true
            viaHttp("download")?.let { route ->
                val partial = java.io.File.createTempFile("download", ".tmp").apply { deleteOnExit() }
                return route.use { http.download(release.apk.id, release.apk.size, partial, it, cancelled) }
            }
            return downloadedFor(release.versionCode.toLong()) ?: downloaded
        }
        override fun fetchChecksum(asset: ReleaseAsset, meteredAllowed: Boolean): UpdateHttp.SmallResult {
            step("checksum")
            allowances += meteredAllowed
            checksumHook()
            viaHttp("checksum")?.let { route -> return route.use { http.fetchSmall(asset.id, route = it) } }
            return checksum?.let { UpdateHttp.SmallResult.Ok(it) } ?: UpdateHttp.SmallResult.Failed(checksumFailure)
        }
        override fun verify(expectedVersionCode: Long): String? {
            step("verify:$expectedVersionCode")
            return verifyResult
        }

        /** Run when the session is prepared (the 64 MiB copy), e.g. to give the run up meanwhile. */
        var onPrepare: () -> Unit = {}

        override fun prepareSession(): Int {
            step("prepare")
            onPrepare()
            return 77
        }
        override fun commitSession(sessionId: Int) {
            step("commit:$sessionId")
            if (commitInstalls) {
                // A self-update: Android replaces the package and kills the process.
                installed = store.getLong(Updater.TARGET)!!
                die()
            }
        }
        override fun sessionActive(sessionId: Int) = sessionIsActive
        override fun abandonSession(sessionId: Int) {
            if (dead) throw Death()
            calls += "abandon:$sessionId"
            sessions -= sessionId
        }

        /** The install sessions the system holds for this app. */
        val sessions = mutableListOf<Int>()
        var sessionsFail = false

        override fun ownSessions(): List<Int> {
            if (dead) throw Death()
            if (sessionsFail) throw SecurityException("no sessions")
            return sessions.toList()
        }
        var locked = false
        var resultAtDelete: Any? = null
        var onDownload: () -> Unit = {}

        /** Run when the files are deleted, e.g. to free the space a full disk lacked. */
        var onDelete: () -> Unit = {}

        override fun deleteFiles(): Boolean {
            if (dead) throw Death()
            if (locked) return false
            calls += "delete"
            resultAtDelete = store.values[Updater.LAST_RESULT]
            files = false
            onDelete()
            return true
        }

        /** Answers of [candidatePresent] before the usual one (null: cannot be told), in order; then [locked]. */
        val presentAnswers = ArrayDeque<Boolean?>()
        var presentProbes = 0

        override fun candidatePresent(): Boolean? {
            presentProbes++
            if (presentAnswers.isNotEmpty()) return presentAnswers.removeFirst()
            return if (locked) null else files
        }
    }

    private var store = FakeStore()
    private val clock = FakeClock(elapsed = 1_000_000, boot = 5)
    private var now = t0
    private val ops = FakeOps()
    private var config = UpdateConfig(configured = true, channel = UpdateChannel.STABLE, delayDays = 7)
    private var blockReason: String? = null
    private var blockAfterDownload: String? = null
    private var gate: ((Boolean, Long, Boolean) -> String?)? = null
    private val events = mutableListOf<Pair<EventKind, String>>()

    /** The events written through the synchronous sink (on disk before it returns), in order. */
    private val storedEvents = mutableListOf<EventKind>()
    private var storedEventFails = false

    /** Run at each look at the conditions once the APK is staged. */
    private var onStagedLook: () -> Unit = {}

    /** Run at every event written through the plain sink. */
    private var onEvent: (EventKind) -> Unit = {}

    /** Run while the install-started event is written (it may wait for the log's locks). */
    private var onStoredEvent: () -> Unit = {}

    /** The system facts the real gate reads ([UpdateGate.evaluate]); null: [gate] and the fixed reasons decide. */
    private var inputs: GateInputs? = null

    private fun updater(
        kv: dev.eldershell.app.policy.KeyValueStore = store,
        bootClock: dev.eldershell.app.policy.BootClock = clock,
        wall: () -> Long = { now },
    ) = Updater(
        store = kv,
        clock = bootClock,
        wallClock = wall,
        ops = ops,
        config = { config },
        blocker = { manual, size, downloaded ->
            inputs?.let { UpdateGate.evaluate(it, size, manual, downloaded) }
                ?: gate?.invoke(manual, size, downloaded)
                ?: if (downloaded) blockAfterDownload else blockReason
        },
        stagedBlocker = { manual ->
            onStagedLook()
            inputs?.let { UpdateGate.evaluate(it, 0L, manual, downloaded = true, staged = true) }
                ?: gate?.invoke(manual, 0L, true)
                ?: blockAfterDownload
        },
        event = { k, m ->
            if (!ops.dead) events += k to m
            onEvent(k)
        },
        storedEvent = { k, m ->
            onStoredEvent()
            if (storedEventFails) throw IllegalStateException("events unavailable")
            if (!ops.dead) {
                events += k to m
                storedEvents += k
            }
        },
        random = { 0.0 },
        callBlocker = { callNow },
        network = { meteredAllowed ->
            val state = when (unmetered) {
                true -> NetworkState.UNMETERED
                false -> NetworkState.METERED_OTHER
                null -> NetworkState.NONE
            }
            NetworkUse.problem(onlyUnmetered, state, meteredAllowed)
        },
        deviceOwner = { deviceOwner },
    )

    /** Whether the app is Device Owner. */
    private var deviceOwner = true

    /**
     * The setting "Only over Wi-Fi" and the active network for the rule: unmetered (true), metered (false) or none
     * (null).
     */
    private var onlyUnmetered: Boolean? = true
    private var unmetered: Boolean? = true

    /** What the call rule says right before the commit. */
    private var callNow: String? = null

    private fun releaseJson(
        code: Int,
        pre: Boolean = false,
        publishedDaysAgo: Int = 10,
        checksum: Boolean = false,
        digest: String? = null,
    ): String {
        val published = java.time.Instant.ofEpochMilli(t0 - publishedDaysAgo * day).toString()
        val assets = mutableListOf(
            """{"id":$code,"name":"eldershell-$code.apk","size":1000,"state":"uploaded"""" +
                (digest?.let { ""","digest":"sha256:$it"""" } ?: "") + "}",
        )
        if (checksum) {
            assets +=
                """{"id":${code + 1000},"name":"eldershell-$code.apk.sha256","size":80,"state":"uploaded"}"""
        }
        return """{"tag_name":"v$code","draft":false,"prerelease":$pre,"published_at":"$published",""" +
            """"assets":[${assets.joinToString(",")}]}"""
    }

    private fun serve(vararg releases: String, etag: String = "\"e1\"") {
        ops.list = UpdateHttp.ListResult.Ok("[${releases.joinToString(",")}]", etag, now)
    }

    /** Runs [block]; a [Death] ends the "process": a new updater then starts from the persisted snapshot. */
    private fun dies(block: () -> Unit) {
        try {
            block()
        } catch (d: Death) {
            // Unwinding through the updater's own catch blocks is the dead process; only the snapshot counts.
        }
        val persisted = ops.snapshot ?: throw AssertionError("did not die")
        store = FakeStore().apply { values.putAll(persisted) }
        ops.dieAt = null
        ops.snapshot = null
        ops.dead = false
    }

    private fun stored(key: String) = store.values[key]

    /** Time passes for the device clock and the boot clock alike. */
    private fun advance(millis: Long) {
        now += millis
        clock.elapsed += millis
    }

    @Test
    fun scheduledRunChecksThenInstallsAndTheNewVersionConfirms() {
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        assertEquals(
            listOf("fetch:-", "download:3", "verify:3", "prepare", "commit:77"),
            ops.calls,
        )
        assertEquals(Updater.INSTALLING, stored(Updater.PHASE))
        assertEquals(77L, stored(Updater.SESSION))
        // The new version starts.
        updater().recover(unlocked = true)
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertEquals("installed:3", stored(Updater.LAST_RESULT))
        assertEquals(3L, stored(Updater.PROBATION_CODE))
        assertEquals(t0 + UpdateProbation.PERIOD_MILLIS, stored(Updater.PROBATION_UNTIL))
        assertFalse(ops.files)
        assertEquals(
            listOf(
                EventKind.UPDATE_CHECKED,
                EventKind.UPDATE_DOWNLOAD_STARTED,
                EventKind.UPDATE_INSTALL_STARTED,
                EventKind.UPDATE_INSTALLED,
            ),
            events.map { it.first },
        )
        assertEquals("ok available=3 waiting=none", events.first().second)
        // The new version checks once at once (its own judgement, a fresh list), then only when due.
        ops.calls.clear()
        assertEquals(Kind.NOTHING, updater().runScheduled().kind)
        assertEquals(listOf("fetch:-"), ops.calls)
        ops.calls.clear()
        assertEquals(Kind.NOTHING, updater().runScheduled().kind)
        assertEquals(emptyList<String>(), ops.calls)
    }

    @Test
    fun processDeathAtEveryStepIsResolvedOnTheNextStart() {
        val expected = mapOf(
            "checksum" to "failed:3:interrupted_downloading",
            "download:3" to "failed:3:interrupted_downloading",
            "verify:3" to "failed:3:interrupted_verifying",
            "prepare" to "failed:3:interrupted_verifying",
            "commit:77" to "failed:3:no_result",
        )
        for ((step, result) in expected) {
            store = FakeStore()
            ops.calls.clear()
            ops.installed = 2
            ops.commitInstalls = false
            serve(releaseJson(3, checksum = true))
            ops.checksum = sha
            ops.dieAt = step
            dies { updater().runScheduled() }
            ops.files = true
            updater().recover(unlocked = true)
            assertEquals(step, Updater.IDLE, stored(Updater.PHASE))
            assertEquals(step, result, stored(Updater.LAST_RESULT))
            // Only an interrupted verification counts (the verifier may be what killed the process).
            val counted = result.endsWith("interrupted_verifying")
            assertEquals(step, if (counted) "3:1" else null, stored(Updater.ATTEMPT_COUNTS))
            assertEquals(step, 0L, stored(Updater.CHECKED_SINCE_ATTEMPT))
            assertFalse(step, ops.files)
        }
        // Death during the check itself: no attempt, nothing stored.
        store = FakeStore()
        ops.dieAt = "fetch:-"
        dies { updater().runScheduled() }
        updater().recover(unlocked = true)
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertNull(stored(Updater.LAST_CHECK_AT))
    }

    @Test
    fun pendingInstallWaitsForAnActiveSessionThenGivesUp() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        ops.dieAt = "commit:77"
        dies { updater().runScheduled() }
        ops.sessionIsActive = true
        updater().recover(unlocked = true)
        assertEquals(Updater.INSTALLING, stored(Updater.PHASE))
        clock.elapsed += Updater.INSTALL_TIMEOUT_MILLIS
        updater().recover(unlocked = true)
        assertEquals("failed:3:no_result", stored(Updater.LAST_RESULT))
        assertTrue("abandon:77" in ops.calls)
    }

    @Test
    fun beforeTheFirstUnlockFilesAreLeftForLater() {
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        ops.calls.clear()
        updater().recover(unlocked = false)
        assertEquals("installed:3", stored(Updater.LAST_RESULT))
        assertFalse("delete" in ops.calls)
        updater().recover(unlocked = true)
        assertTrue("delete" in ops.calls)
    }

    @Test
    fun installStatusFailureAndUserAction() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        val u = updater()
        assertEquals(Kind.COMMITTED, u.runScheduled().kind)
        u.onInstallStatus(76, PackageInstaller.STATUS_FAILURE_ABORTED, unlocked = true)
        assertEquals(Updater.INSTALLING, stored(Updater.PHASE))
        u.onInstallStatus(77, PackageInstaller.STATUS_FAILURE_CONFLICT, unlocked = true)
        assertEquals("failed:3:install_status_${PackageInstaller.STATUS_FAILURE_CONFLICT}", stored(Updater.LAST_RESULT))
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        // A new check, then the same version once more: the system wants the user to confirm.
        advance(UpdateBackoff.CHECK_INTERVAL)
        assertEquals(Kind.COMMITTED, u.runScheduled().kind)
        u.onInstallStatus(77, PackageInstaller.STATUS_PENDING_USER_ACTION, unlocked = true)
        assertEquals("failed:3:user_action", stored(Updater.LAST_RESULT))
        assertTrue("abandon:77" in ops.calls)
    }

    @Test
    fun theGenericInstallFailureGivesAVersionUpOnlyAfterItsOwnBound() {
        // STATUS_FAILURE (also a status broadcast without a status) is the phone's error as often as the APK's: no
        // attempt, but a version that always fails this way is given up after its own, higher bound.
        assertTrue(Updater.isGenericInstallFailure("install_status_${PackageInstaller.STATUS_FAILURE}"))
        assertTrue(Updater.isGenericInstallFailure("install_status_missing"))
        assertFalse(Updater.isGenericInstallFailure("install_status_${PackageInstaller.STATUS_FAILURE_INVALID}"))
        val max = Updater.MAX_GENERIC_FAILURES
        fun failUntilGivenUp(u: Updater, code: Long) {
            for (failures in 1..max) {
                assertEquals(UpdateOutcome(Kind.COMMITTED, "$code"), u.runScheduled())
                if (failures == 1L) {
                    u.onInstallStatus(77, Updater.STATUS_MISSING, unlocked = true)
                    assertEquals("failed:$code:install_status_missing", stored(Updater.LAST_RESULT))
                } else {
                    u.onInstallStatus(77, PackageInstaller.STATUS_FAILURE, unlocked = true)
                    assertEquals(
                        "failed:$code:install_status_${PackageInstaller.STATUS_FAILURE}",
                        stored(Updater.LAST_RESULT),
                    )
                }
                assertNull(stored(Updater.ATTEMPT_COUNTS))
                if (failures < max) {
                    assertTrue(events.last().second.endsWith("generic=$failures/$max"))
                    assertEquals("$code:$failures", stored(Updater.GENERIC_FAILURE_COUNTS))
                    assertEquals(emptyList<Long>(), u.status().givenUp)
                }
                advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
            }
            assertTrue(events.last().second.endsWith("generic=$max/$max given_up"))
            assertEquals("", stored(Updater.GENERIC_FAILURE_COUNTS))
            assertEquals(listOf(code), u.status().givenUp)
        }
        serve(releaseJson(4), releaseJson(3))
        ops.commitInstalls = false
        val u = updater()
        failUntilGivenUp(u, 4)
        // The lower version is installed instead; its install drops the counts of versions up to it.
        store.values[Updater.GENERIC_FAILURE_COUNTS] = "3:2,5:1"
        ops.calls.clear()
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.runScheduled())
        assertFalse(ops.calls.contains("download:4"))
        ops.installed = 3
        u.onInstallStatus(77, PackageInstaller.STATUS_SUCCESS, unlocked = true)
        assertEquals("installed:3", stored(Updater.LAST_RESULT))
        assertEquals("5:1", stored(Updater.GENERIC_FAILURE_COUNTS))

        // A single release: not tried again by the scheduled run, but "Update now" may; a generic failure of that
        // manual try counts nothing.
        store = FakeStore()
        ops.installed = 2
        serve(releaseJson(3))
        val v = updater()
        failUntilGivenUp(v, 3)
        ops.calls.clear()
        assertEquals(Kind.NOTHING, v.runScheduled().kind)
        assertFalse(ops.calls.any { it.startsWith("download") })
        assertEquals(3, v.status().retry?.versionCode)
        advance(Updater.MANUAL_CHECK_MAX_AGE_MILLIS + UpdateBackoff.MINUTE)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), v.updateNow(3))
        v.onInstallStatus(77, PackageInstaller.STATUS_FAILURE, unlocked = true)
        assertTrue(events.last().second.endsWith("install_status_${PackageInstaller.STATUS_FAILURE} given_up"))
        assertEquals("", stored(Updater.GENERIC_FAILURE_COUNTS))
        assertEquals(listOf(3L), v.status().givenUp)
    }

    @Test
    fun updateNowRetriesAGivenUpVersion() {
        serve(releaseJson(3))
        ops.verifyResult = "signer"
        val u = updater()
        repeat(3) {
            assertEquals(Kind.FAILED, u.runScheduled().kind)
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertEquals(listOf(3L), u.status().givenUp)
        assertNull(u.status().install)
        assertEquals(3, u.status().retry?.versionCode)
        // The scheduled run never tries it again.
        ops.calls.clear()
        assertEquals(Kind.NOTHING, u.runScheduled().kind)
        assertFalse(ops.calls.any { it.startsWith("download") })
        // A manual retry that fails again for the same reason: still given up, nothing counted.
        assertEquals(UpdateOutcome(Kind.FAILED, "verify_signer"), u.updateNow(3))
        assertTrue(events.last().second.endsWith("verify_signer given_up"))
        assertEquals(listOf(3L), u.status().givenUp)
        assertNull(Updater.parseCounts(stored(Updater.ATTEMPT_COUNTS) as String?)[3L])
        // Once the cause is gone, "Update now" installs it.
        advance(Updater.MANUAL_CHECK_MAX_AGE_MILLIS + UpdateBackoff.MINUTE)
        ops.verifyResult = null
        ops.commitInstalls = false
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.updateNow(3))
    }

    @Test
    fun aFaultyVersionIsNeverOfferedForARetry() {
        serve(releaseJson(3))
        ops.verifyResult = "signer"
        val u = updater()
        repeat(3) {
            u.runScheduled()
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertEquals(3, u.status().retry?.versionCode)
        store.values[Updater.BAD] = "3"
        assertNull(updater().status().retry)
        ops.calls.clear()
        assertEquals(Kind.NOTHING, updater().updateNow(3).kind)
        assertFalse(ops.calls.any { it.startsWith("download") })
    }

    @Test
    fun sameVersionNeedsANewCheckAndIsGivenUpAfterThreeFailures() {
        serve(releaseJson(3))
        ops.verifyResult = "signer"
        val u = updater()
        assertEquals(UpdateOutcome(Kind.FAILED, "verify_signer"), u.runScheduled())
        assertEquals(
            EventKind.UPDATE_VERIFY_FAILED to "3 signer",
            events.first { it.first == EventKind.UPDATE_VERIFY_FAILED },
        )
        // No check due yet: not again.
        advance(UpdateBackoff.HOUR)
        assertEquals(UpdateOutcome(Kind.REFUSED, "needs_check"), u.runScheduled())
        advance(UpdateBackoff.CHECK_INTERVAL)
        assertEquals(Kind.FAILED, u.runScheduled().kind)
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        assertEquals(Kind.FAILED, u.runScheduled().kind)
        assertEquals(listOf(3L), u.status().givenUp)
        assertTrue(events.last().second.endsWith("attempt=3/3 given_up"))
        ops.calls.clear()
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        assertEquals(Kind.NOTHING, u.runScheduled().kind)
        assertFalse(ops.calls.any { it.startsWith("download") })
        // A higher version is tried.
        serve(releaseJson(3), releaseJson(4))
        ops.verifyResult = null
        ops.commitInstalls = false
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "4"), u.runScheduled())
    }

    @Test
    fun conditionsBlockBeforeAndAfterTheDownload() {
        serve(releaseJson(3))
        blockReason = "screen_on"
        val u = updater()
        assertEquals(UpdateOutcome(Kind.BLOCKED, "screen_on"), u.runScheduled())
        assertEquals("screen_on", u.status().lastBlocked)
        assertFalse(ops.calls.any { it.startsWith("download") })
        blockReason = null
        blockAfterDownload = "call_active"
        assertEquals(UpdateOutcome(Kind.BLOCKED, "call_active"), u.runScheduled())
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertFalse(ops.files)
    }

    private val waitsForWifi = UpdateOutcome(Kind.BLOCKED, NetworkUse.WAITS_FOR_UNMETERED)

    /** What a run held back by the network rule must leave as it was: back-off, attempts, errors, results. */
    private val bookkeeping = listOf(
        Updater.LAST_CHECK_AT, Updater.LAST_CHECK_RESULT, Updater.LAST_CHECK_BOOT, Updater.NEXT_CHECK_AT,
        Updater.FAIL_LEVEL, Updater.CHECKED_SINCE_ATTEMPT, Updater.ATTEMPT_COUNTS, Updater.GENERIC_FAILURE_COUNTS,
        Updater.GIVEN_UP_VERSIONS,
        Updater.LAST_RESULT, Updater.LAST_ERROR, Updater.ETAG, Updater.RELEASES, Updater.PHASE,
    )

    private fun bookkeeping() = bookkeeping.associateWith { stored(it) }

    @Test
    fun withoutAnUnmeteredNetworkNoCheckIsMadeAndTheBackOffStays() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        // A metered network waits for Wi-Fi; no network at all (or an unknown one) says so, and is held back too.
        for ((network, reason) in listOf(false to NetworkUse.WAITS_FOR_UNMETERED, null to NetworkUse.NO_NETWORK)) {
            unmetered = network
            val u = updater()
            val before = bookkeeping()
            val held = UpdateOutcome(Kind.BLOCKED, reason)
            assertEquals(held, u.checkNow())
            // "Check now" was no install try: it leaves no "last try waited" behind.
            assertNull(u.status().lastBlocked)
            assertEquals(held, u.runScheduled())
            assertEquals(held, u.updateNow(3))
            assertEquals(emptyList<String>(), ops.calls)
            assertEquals(before, bookkeeping())
            assertEquals(emptyList<Pair<EventKind, String>>(), events)
            assertEquals(reason, u.status().lastBlocked)
            store.remove(Updater.LAST_BLOCKED)
        }
        // After a failed check the network rule neither shortens nor lengthens its back-off.
        unmetered = true
        ops.list = UpdateHttp.ListResult.Failed("http_500")
        updater().runScheduled()
        val failed = bookkeeping()
        unmetered = false
        advance(30 * UpdateBackoff.MINUTE)
        assertEquals(waitsForWifi, updater().runScheduled())
        assertEquals(failed, bookkeeping())
        // On Wi-Fi again the next run checks and installs.
        unmetered = true
        serve(releaseJson(3))
        ops.calls.clear()
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), updater().runScheduled())
        assertEquals(listOf("fetch:-", "download:3", "verify:3", "prepare", "commit:77"), ops.calls)
    }

    @Test
    fun withTheSettingOffAnyNetworkIsUsed() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        onlyUnmetered = false
        unmetered = false
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), updater().runScheduled())
        // Settings that cannot be read count as on.
        store = FakeStore()
        onlyUnmetered = null
        assertEquals(waitsForWifi, updater().runScheduled())
    }

    @Test
    fun aCheckedVersionWaitsForWifiBeforeItsDownload() {
        serve(releaseJson(3, checksum = true))
        ops.checksum = "$sha  eldershell-3.apk"
        ops.commitInstalls = false
        blockReason = "outside_window"
        val u = updater()
        assertEquals(UpdateOutcome(Kind.BLOCKED, "outside_window"), u.runScheduled())
        // The install conditions come first: this reason means the run waits only for the network.
        unmetered = false
        assertEquals(UpdateOutcome(Kind.BLOCKED, "outside_window"), u.runScheduled())
        blockReason = null
        val before = bookkeeping()
        ops.calls.clear()
        assertEquals(waitsForWifi, u.runScheduled())
        assertEquals(emptyList<String>(), ops.calls)
        assertEquals(before, bookkeeping())
        assertFalse(events.any { it.first == EventKind.UPDATE_DOWNLOAD_STARTED })
        unmetered = true
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.runScheduled())
        assertEquals(listOf("checksum", "download:3", "verify:3", "prepare", "commit:77"), ops.calls)
    }

    @Test
    fun aNetworkChangeDuringTheDownloadStopsItWithoutAFailure() {
        // After the checksum file, before the APK.
        serve(releaseJson(3, checksum = true))
        ops.checksum = "$sha  eldershell-3.apk"
        ops.checksumHook = { unmetered = false }
        assertEquals(waitsForWifi, updater().runScheduled())
        assertFalse(ops.calls.any { it.startsWith("download") })
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertEquals(1L, stored(Updater.CHECKED_SINCE_ATTEMPT))
        // During the download: looked at every few seconds; the download stops and nothing counts.
        ops.checksumHook = {}
        unmetered = true
        ops.calls.clear()
        var lookedEarly: Boolean? = null
        var lookedLater: Boolean? = null
        ops.onDownload = {
            unmetered = false
            lookedEarly = ops.cancelCheck!!()
            clock.elapsed += Updater.NETWORK_LOOK_MILLIS
            lookedLater = ops.cancelCheck!!()
        }
        ops.downloaded = UpdateHttp.DownloadResult.Failed("cancelled")
        assertEquals(waitsForWifi, updater().runScheduled())
        assertEquals(false, lookedEarly)
        assertEquals(true, lookedLater)
        assertEquals(listOf("checksum", "download:3", "delete"), ops.calls)
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertFalse(ops.files)
        // The APK download had begun: the next one waits for a new check (at most one per check).
        assertEquals(0L, stored(Updater.CHECKED_SINCE_ATTEMPT))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertNull(stored(Updater.LAST_ERROR))
        assertFalse(events.any { it.first == EventKind.UPDATE_FAILED })
        // A download broken off by the change (Wi-Fi gone) before the next look waits as well.
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        unmetered = true
        ops.onDownload = { unmetered = false }
        ops.downloaded = UpdateHttp.DownloadResult.Failed("io:SocketException")
        assertEquals(waitsForWifi, updater().runScheduled())
        assertNull(stored(Updater.LAST_ERROR))
        // On an unmetered network the same failure is one.
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        unmetered = true
        ops.onDownload = {}
        assertEquals(UpdateOutcome(Kind.FAILED, "download_io:SocketException"), updater().runScheduled())
    }

    @Test
    fun updateNowUsesAMeteredNetworkOnlyForTheOneRunTheAdminAllowed() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        unmetered = false
        val u = updater()
        assertEquals(waitsForWifi, u.updateNow(3))
        assertEquals(emptyList<String>(), ops.calls)
        // Allowed: checks, downloads and installs over the metered network.
        blockAfterDownload = "call_active"
        assertEquals(UpdateOutcome(Kind.BLOCKED, "call_active"), u.updateNow(3, meteredAllowed = true))
        assertEquals(listOf("fetch:-", "download:3", "verify:3", "delete"), ops.calls)
        // Not remembered: the next runs wait for Wi-Fi again (after a minute "Update now" may check again).
        advance(Updater.MIN_MANUAL_CHECK_GAP_MILLIS)
        blockAfterDownload = null
        ops.calls.clear()
        assertEquals(waitsForWifi, u.updateNow(3))
        // The scheduled run waits for its next check first (the APK was downloaded once for this one).
        assertEquals(UpdateOutcome(Kind.REFUSED, "needs_check"), u.runScheduled())
        assertEquals(emptyList<String>(), ops.calls)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.updateNow(3, meteredAllowed = true))
        // Every request of an allowed run carries the allowance; no other request does.
        assertTrue(ops.allowances.isNotEmpty() && ops.allowances.all { it })
    }

    @Test
    fun checkNowUsesAMeteredNetworkOnlyForTheOneCheckTheAdminAllowed() {
        serve(releaseJson(3))
        unmetered = false
        val u = updater()
        assertEquals(waitsForWifi, u.checkNow())
        assertEquals(emptyList<String>(), ops.calls)
        assertEquals(UpdateOutcome(Kind.WAITING, "available_3"), u.checkNow(meteredAllowed = true))
        assertEquals(listOf("fetch:-"), ops.calls)
        assertEquals(listOf(true), ops.allowances)
        // Not remembered; the network rule is asked before the politeness rule (here: the last check under a minute
        // ago), so the answer says what holds the check back.
        ops.calls.clear()
        assertEquals(waitsForWifi, u.checkNow())
        assertEquals(emptyList<String>(), ops.calls)
        assertNull(u.status().lastBlocked)
        // Without any network the allowance allows nothing.
        unmetered = null
        advance(UpdateBackoff.HOUR)
        assertEquals(UpdateOutcome(Kind.BLOCKED, NetworkUse.NO_NETWORK), u.checkNow(meteredAllowed = true))
        assertEquals(UpdateOutcome(Kind.BLOCKED, NetworkUse.NO_NETWORK), u.updateNow(3, meteredAllowed = true))
        assertEquals(emptyList<String>(), ops.calls)
    }

    @Test
    fun aNetworkLostDuringTheListFetchIsNoFailedCheck() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        val u = updater()
        val before = bookkeeping()
        // The connection breaks because Wi-Fi went away (mobile data now): no error level, no back-off, no check.
        ops.list = UpdateHttp.ListResult.Failed("io:SocketException")
        ops.onFetch = { unmetered = false }
        assertEquals(waitsForWifi, u.runScheduled())
        assertEquals(before, bookkeeping())
        assertEquals(NetworkUse.WAITS_FOR_UNMETERED, u.status().lastBlocked)
        // "Check now" the same, without a "last try waited" left behind.
        store.remove(Updater.LAST_BLOCKED)
        unmetered = true
        assertEquals(waitsForWifi, u.checkNow())
        assertEquals(before, bookkeeping())
        assertNull(u.status().lastBlocked)
        // The route stopped the request (the network was lost for a moment and is back now): waits as well.
        ops.onFetch = {}
        unmetered = true
        ops.list = UpdateHttp.ListResult.Failed(UpdateHttp.NETWORK_STOPPED + NetworkUse.NO_NETWORK)
        assertEquals(UpdateOutcome(Kind.BLOCKED, NetworkUse.NO_NETWORK), u.runScheduled())
        assertEquals(before, bookkeeping())
        // A job stopped meanwhile (Android: the unmetered network is gone): given up, no failure.
        val control = RunControl()
        ops.list = UpdateHttp.ListResult.Failed("io:SocketException")
        ops.onFetch = { control.cancel() }
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), u.runScheduled(control))
        assertEquals(before, bookkeeping())
        // On a network that is still allowed the same failure is one, with its back-off.
        ops.onFetch = {}
        assertEquals(UpdateOutcome(Kind.CHECK_FAILED, "io:SocketException"), u.runScheduled())
        assertEquals(1L, stored(Updater.FAIL_LEVEL))
    }

    @Test
    fun aNetworkLostDuringTheChecksumFetchIsNoFailedAttempt() {
        serve(releaseJson(3, checksum = true))
        ops.commitInstalls = false
        val u = updater()
        // Answers a lost connection may produce on the way: a broken socket, or the error page of a new network.
        for (failure in listOf("io:SocketException", "http_404")) {
            ops.checksum = null
            ops.checksumFailure = failure
            ops.checksumHook = { unmetered = false }
            assertEquals(waitsForWifi, u.runScheduled())
            assertEquals(Updater.IDLE, stored(Updater.PHASE))
            assertEquals(1L, stored(Updater.CHECKED_SINCE_ATTEMPT))
            assertNull(stored(Updater.ATTEMPT_COUNTS))
            assertNull(stored(Updater.LAST_ERROR))
            assertFalse(events.any { it.first == EventKind.UPDATE_FAILED })
            assertFalse(ops.files)
            unmetered = true
        }
        // Stopped by the route; the network is back meanwhile.
        ops.checksumHook = {}
        ops.checksumFailure = UpdateHttp.NETWORK_STOPPED + NetworkUse.WAITS_FOR_UNMETERED
        assertEquals(waitsForWifi, u.runScheduled())
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        // On a network that is still allowed a missing checksum file is the release's fault.
        ops.checksumFailure = "http_404"
        assertEquals(UpdateOutcome(Kind.FAILED, "checksum_http_404"), u.runScheduled())
    }

    /**
     * A connection on a route the system stops during the request: [code] (a 302 without a Location: stopped while
     * the headers are read), then [body], then the next read waits for bytes while the network goes away ([stall]
     * stops the route, which disconnects this connection), and the body ends early, as a disconnected stream may,
     * without an exception.
     */
    private class CutConnection(
        url: URL,
        private val code: Int,
        private val body: ByteArray,
        private val stall: () -> Unit,
    ) : HttpURLConnection(url) {
        private var disconnected = false

        override fun connect() = Unit

        override fun disconnect() {
            disconnected = true
        }

        override fun usingProxy() = false

        override fun getResponseCode() = code

        override fun getContentLengthLong() = -1L

        override fun getHeaderField(name: String?): String? {
            if (code == HTTP_MOVED_TEMP && name == "Location") stall()
            return null
        }

        override fun getInputStream(): InputStream = object : InputStream() {
            private var at = 0

            override fun read(): Int = throw UnsupportedOperationException()

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at < body.size) {
                    val n = minOf(len, body.size - at)
                    body.copyInto(b, off, at, at + n)
                    at += n
                    return n
                }
                stall()
                check(disconnected) { "the stop did not disconnect" }
                return -1
            }
        }
    }

    /** A pinned route whose connections are [CutConnection]s; its network looks fine again (the flap). */
    private fun cutRoute(code: Int = 200, body: String = ""): PinnedRoute {
        lateinit var route: PinnedRoute
        route = PinnedRoute(
            opener = { url -> CutConnection(url, code, body.toByteArray()) { route.stop(NetworkUse.NO_NETWORK) } },
            look = { null },
        )
        return route
    }

    private val lostNetwork = UpdateOutcome(Kind.BLOCKED, NetworkUse.NO_NETWORK)

    @Test
    fun aListCutShortByAStoppedRouteIsNoFailedCheckEvenWithTheNetworkBack() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        val u = updater()
        val before = bookkeeping()
        ops.viaHttp = { if (it == "list") cutRoute(body = "[{\"tag_name\":\"v3\",") else null }
        assertEquals(lostNetwork, u.runScheduled())
        assertEquals(before, bookkeeping())
        assertEquals(lostNetwork, u.checkNow())
        assertEquals(before, bookkeeping())
        // An unreadable list while the rule holds now (Wi-Fi gone, mobile data meanwhile): waits as well.
        ops.viaHttp = { null }
        ops.list = UpdateHttp.ListResult.Ok("[{", null, null)
        ops.onFetch = { unmetered = false }
        assertEquals(waitsForWifi, u.runScheduled())
        assertEquals(before, bookkeeping())
        // On a network that is still allowed it is a failed check, with its back-off.
        ops.onFetch = {}
        unmetered = true
        assertEquals(UpdateOutcome(Kind.CHECK_FAILED, "parse_error:JsonException"), u.runScheduled())
        assertEquals(1L, stored(Updater.FAIL_LEVEL))
    }

    @Test
    fun aRequestOfAnAttemptCutShortByAStoppedRouteCountsNothingEvenWithTheNetworkBack() {
        val cases = listOf(
            // The checksum body ends early.
            "checksum" to { cutRoute(body = sha.take(20)) },
            // The APK ends early.
            "download" to { cutRoute(body = "x".repeat(400)) },
            // Stopped between the redirect and its Location.
            "download" to { cutRoute(code = HttpURLConnection.HTTP_MOVED_TEMP) },
            "checksum" to { cutRoute(code = HttpURLConnection.HTTP_MOVED_TEMP) },
        )
        for ((request, route) in cases) {
            store = FakeStore()
            events.clear()
            serve(releaseJson(3, checksum = true))
            ops.checksum = "$sha  eldershell-3.apk\n"
            ops.commitInstalls = false
            ops.viaHttp = { if (it == request) route() else null }
            assertEquals(request, lostNetwork, updater().runScheduled())
            assertEquals(request, Updater.IDLE, stored(Updater.PHASE))
            // Once the APK download began, the next one waits for a new check.
            assertEquals(request, if (request == "download") 0L else 1L, stored(Updater.CHECKED_SINCE_ATTEMPT))
            assertNull(request, stored(Updater.ATTEMPT_COUNTS))
            assertNull(request, stored(Updater.GIVEN_UP_VERSIONS))
            assertNull(request, stored(Updater.LAST_ERROR))
            // The check itself went well: no back-off level.
            assertEquals(request, 0L, stored(Updater.FAIL_LEVEL))
            assertFalse(request, events.any { it.first == EventKind.UPDATE_FAILED })
        }
    }

    @Test
    fun aDownloadTheRouteStoppedWaits() {
        serve(releaseJson(3))
        ops.downloaded = UpdateHttp.DownloadResult.Failed(UpdateHttp.NETWORK_STOPPED + NetworkUse.NO_NETWORK)
        assertEquals(UpdateOutcome(Kind.BLOCKED, NetworkUse.NO_NETWORK), updater().runScheduled())
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertEquals(0L, stored(Updater.CHECKED_SINCE_ATTEMPT))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertNull(stored(Updater.LAST_ERROR))
        assertFalse(ops.files)
    }

    @Test
    fun publishedHashesMustMatch() {
        serve(releaseJson(3, digest = "ab".repeat(32)))
        assertEquals(UpdateOutcome(Kind.FAILED, "digest_mismatch"), updater().runScheduled())
        store = FakeStore()
        serve(releaseJson(3, checksum = true))
        ops.checksum = "ef".repeat(32) + "  eldershell-3.apk"
        assertEquals(UpdateOutcome(Kind.FAILED, "checksum_mismatch"), updater().runScheduled())
        store = FakeStore()
        ops.checksum = null
        assertEquals(UpdateOutcome(Kind.FAILED, "checksum_io:SocketTimeoutException"), updater().runScheduled())
        store = FakeStore()
        ops.checksum = "garbage"
        assertEquals(UpdateOutcome(Kind.FAILED, "checksum_unreadable"), updater().runScheduled())
        store = FakeStore()
        ops.checksum = "$sha  eldershell-3.apk\n"
        ops.commitInstalls = false
        assertEquals(Kind.COMMITTED, updater().runScheduled().kind)
        store = FakeStore()
        serve(releaseJson(3))
        ops.downloaded = UpdateHttp.DownloadResult.Failed("http_404")
        assertEquals(UpdateOutcome(Kind.FAILED, "download_http_404"), updater().runScheduled())
    }

    @Test
    fun notModifiedSelectsFromTheStoredListAlsoAfterAChannelChange() {
        serve(releaseJson(3), releaseJson(4, pre = true))
        ops.commitInstalls = false
        blockReason = "outside_window"
        val u = updater()
        u.runScheduled()
        assertEquals(3, u.status().install?.versionCode)
        ops.list = UpdateHttp.ListResult.NotModified(now)
        config = config.copy(channel = UpdateChannel.BETA)
        advance(UpdateBackoff.CHECK_INTERVAL)
        assertEquals(UpdateOutcome(Kind.BLOCKED, "outside_window"), u.runScheduled())
        assertEquals("fetch:\"e1\"", ops.calls.last { it.startsWith("fetch") })
        assertEquals(4, u.status().install?.versionCode)
        assertEquals(Updater.NOT_MODIFIED, stored(Updater.LAST_CHECK_RESULT))
    }

    @Test
    fun checkFailuresBackOffAndAreLoggedOncePerOutcome() {
        ops.list = UpdateHttp.ListResult.Failed("http_500")
        val u = updater()
        assertEquals(UpdateOutcome(Kind.CHECK_FAILED, "http_500"), u.runScheduled())
        assertEquals(t0 + 30 * UpdateBackoff.MINUTE, stored(Updater.NEXT_CHECK_AT))
        advance(30 * UpdateBackoff.MINUTE)
        u.runScheduled()
        assertEquals(now + UpdateBackoff.HOUR, stored(Updater.NEXT_CHECK_AT))
        assertEquals(1, events.count { it.first == EventKind.UPDATE_CHECKED })
        ops.list = UpdateHttp.ListResult.RateLimited(2 * UpdateBackoff.HOUR)
        advance(UpdateBackoff.HOUR)
        u.runScheduled()
        assertEquals(now + 2 * UpdateBackoff.HOUR, stored(Updater.NEXT_CHECK_AT))
        assertEquals(UpdateOutcome(Kind.CHECK_FAILED, Updater.RATE_LIMITED), u.checkNow())
        ops.list = UpdateHttp.ListResult.Ok("{", null, now)
        advance(2 * UpdateBackoff.HOUR)
        assertEquals(UpdateOutcome(Kind.CHECK_FAILED, "parse_error:JsonException"), u.runScheduled())
        serve()
        advance(UpdateBackoff.MAX)
        assertEquals(Kind.NOTHING, u.runScheduled().kind)
        assertEquals(0L, stored(Updater.FAIL_LEVEL))
        assertEquals(4, events.count { it.first == EventKind.UPDATE_CHECKED })
        // A thrown network error is a failed check, not a crash.
        ops.list = UpdateHttp.ListResult.Ok("[]", null, now)
        advance(UpdateBackoff.MAX)
        assertEquals(Kind.NOTHING, u.runScheduled().kind)
    }

    @Test
    fun manualCheckIsPolite() {
        serve()
        val u = updater()
        assertEquals(Kind.NOTHING, u.checkNow().kind)
        assertEquals(UpdateOutcome(Kind.CHECK_FAILED, "too_soon"), u.checkNow())
        advance(Updater.MIN_MANUAL_CHECK_GAP_MILLIS)
        assertEquals(Kind.NOTHING, u.checkNow().kind)
    }

    @Test
    fun updateNowChecksFreshAndInstallsOnlyTheConfirmedVersion() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        val u = updater()
        assertEquals(UpdateOutcome(Kind.REFUSED, "changed"), u.updateNow(4))
        assertEquals(1, ops.calls.count { it.startsWith("fetch") })
        // A check under ten minutes ago in this boot is enough.
        advance(5 * UpdateBackoff.MINUTE)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.updateNow(3))
        assertEquals(1, ops.calls.count { it.startsWith("fetch") })
    }

    @Test
    fun stableDelayUsesTheServerClock() {
        serve(releaseJson(3, publishedDaysAgo = 3))
        ops.list = (ops.list as UpdateHttp.ListResult.Ok).copy(dateMillis = t0)
        ops.serverNow = null
        // The device clock is a year ahead; the server clock says three days.
        now = t0 + 365 * day
        val u = updater()
        assertEquals(UpdateOutcome(Kind.WAITING, "delay_3"), u.runScheduled())
        clock.elapsed += 4 * day
        ops.commitInstalls = false
        // Old enough by the server clock; but the night window cannot trust a device clock that far off.
        assertEquals(UpdateOutcome(Kind.BLOCKED, "clock_untrusted"), u.runScheduled())
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.updateNow(3))
    }

    @Test
    fun afterARebootTheServerTimeIsRefreshedFirst() {
        serve(releaseJson(3))
        blockReason = "outside_window"
        val u = updater()
        u.runScheduled()
        ops.calls.clear()
        clock.boot = 6
        u.runScheduled()
        assertEquals("fetch:\"e1\"", ops.calls.first())
    }

    @Test
    fun aFailedCheckKeepsItsBackOffAlsoWithoutAServerTime() {
        ops.list = UpdateHttp.ListResult.Failed("http_500")
        val u = updater()
        u.runScheduled()
        ops.calls.clear()
        advance(10 * UpdateBackoff.MINUTE)
        u.runScheduled()
        clock.boot = 6
        u.runScheduled()
        assertEquals(emptyList<String>(), ops.calls.filter { it.startsWith("fetch") })
        advance(30 * UpdateBackoff.MINUTE)
        u.runScheduled()
        assertEquals(1, ops.calls.count { it.startsWith("fetch") })
    }

    @Test
    fun anInstallWhoseStatusNeverCameIsResolvedWithoutARestart() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        ops.sessionIsActive = true
        val u = updater()
        assertEquals(Kind.COMMITTED, u.runScheduled().kind)
        assertEquals(Updater.INSTALLING, stored(Updater.PHASE))
        assertEquals(Kind.BUSY, u.checkNow().kind)
        // The session ended without a broadcast: the next run finds that out and the attempt fails.
        ops.sessionIsActive = false
        advance(UpdateBackoff.MINUTE)
        u.runScheduled()
        assertEquals("failed:3:no_result", stored(Updater.LAST_RESULT))
        assertTrue("abandon:77" in ops.calls)
        // Installed meanwhile (the old process kept running somehow): the next run records it.
        store.values[Updater.PHASE] = Updater.INSTALLING
        ops.installed = 3
        u.checkNow()
        assertEquals("installed:3", stored(Updater.LAST_RESULT))
    }

    @Test
    fun aDownloadIsCancelledAfterItsTimeLimit() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        updater().runScheduled()
        val cancelled = ops.cancelCheck!!
        assertFalse(cancelled())
        clock.elapsed += Updater.DOWNLOAD_LIMIT_MILLIS - 1
        assertFalse(cancelled())
        clock.elapsed += 1
        assertTrue(cancelled())
    }

    private val mib = 1024L * 1024

    /** Every condition met except what [free] says about the storage. */
    private fun okInputs(free: Long) = GateInputs(
        deviceOwner = true, escaped = false, maintenance = false, userUnlocked = true, callActive = false,
        minutesSinceCall = 60, freeBytes = free, batteryPercent = 90, minutesSinceBoot = 600,
        localMinuteOfDay = 3 * 60, window = NightWindow(2, 5), screenOn = false,
    )

    private fun probation(installed: Long) = UpdateProbation(store, clock, { now }, { installed }) { k, m ->
        events += k to m
    }

    @Test
    fun aCrashLoopBeforeTheInstallIsResolvedStillCounts() {
        // The new version crashes before the background recover() writes its probation.
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        assertEquals(Updater.INSTALLING, stored(Updater.PHASE))
        assertNull(stored(Updater.PROBATION_CODE))
        repeat(2) { probation(3).onCrash() }
        assertNull(stored(Updater.BAD))
        // recover() now runs: the probation goes on, its crashes are kept.
        updater().recover(unlocked = true)
        assertEquals(2L, stored(Updater.PROBATION_CRASHES))
        probation(3).onCrash()
        assertEquals("3", stored(Updater.BAD))
        // The crash-loop escape at the next start, before anything was resolved, marks it as well.
        store = FakeStore()
        events.clear()
        serve(releaseJson(4))
        ops.installed = 3
        dies { updater().runScheduled() }
        probation(4).onEscape()
        assertEquals("4", stored(Updater.BAD))
        assertEquals(EventKind.UPDATE_BAD_VERSION to "4 crash_escape", events.last())
        // A version marked bad never starts a probation, also when recover() resolves its install afterwards.
        updater().recover(unlocked = true)
        assertNull(stored(Updater.PROBATION_CODE))
        assertEquals("installed:4", stored(Updater.LAST_RESULT))
        assertEquals(EventKind.UPDATE_INSTALLED to "4 bad", events.last())
        probation(4).onCrash()
        assertNull(stored(Updater.PROBATION_CRASHES))
    }

    @Test(timeout = 10_000)
    fun aCrashWhileTheInstallIsResolvedIsNotLost() {
        // The crash handler runs on another thread exactly while resolveInstall has read "no probation yet".
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        val inner = store
        var armed = true
        val crashThread = arrayOfNulls<Thread>(1)
        val hooked = object : dev.eldershell.app.policy.KeyValueStore by inner {
            override fun getLong(key: String): Long? {
                val value = inner.getLong(key)
                if (key == Updater.PROBATION_CODE && armed && Thread.currentThread().name == "test-updater") {
                    armed = false
                    crashThread[0] = Thread { probation(3).onCrash() }.apply {
                        start()
                        join(100)
                    }
                }
                return value
            }
        }
        val resolver = Thread({
            Updater(hooked, clock, { now }, ops, { config }, { _, _, _ -> null }, { k, m -> events += k to m })
                .recover(unlocked = true)
        }, "test-updater")
        resolver.start()
        resolver.join(5_000)
        crashThread[0]!!.join(5_000)
        assertFalse(armed)
        assertEquals(3L, stored(Updater.PROBATION_CODE))
        assertEquals(1L, stored(Updater.PROBATION_CRASHES))
    }

    @Test
    fun theFirstCrashStartsTheProbationCountedAndAFailedWriteCountsNothing() {
        // An old probation's crash count must not carry over to the new version.
        store.values += mapOf(
            Updater.PROBATION_CODE to 2L,
            Updater.PROBATION_CRASHES to 2L,
            Updater.PHASE to Updater.INSTALLING,
            Updater.TARGET to 3L,
        )
        store.failWrites = true
        probation(3).onCrash()
        assertEquals(2L, stored(Updater.PROBATION_CODE))
        assertNull(stored(Updater.BAD))
        store.failWrites = false
        probation(3).onCrash()
        assertEquals(3L, stored(Updater.PROBATION_CODE))
        assertEquals(1L, stored(Updater.PROBATION_CRASHES))
        assertNull(stored(Updater.BAD))
    }

    @Test(timeout = 10_000)
    fun theCrashHandlerWaitsBoundedForTheLockAndMakesNoBinderCall() {
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = now + day
        var bootReads = 0
        val counting = object : dev.eldershell.app.policy.BootClock {
            override fun elapsedRealtime() = clock.elapsed
            override fun bootCount(): Int? {
                bootReads++
                return clock.boot
            }
        }
        val p = UpdateProbation(store, counting, { now }, { 3L }, lockTimeoutMillis = 50) { k, m -> events += k to m }
        assertEquals(1, bootReads)
        p.onCrash()
        assertEquals(1, bootReads)
        assertEquals(1L, stored(Updater.PROBATION_CRASHES))
        // The lock held elsewhere: the crash handler gives up after its bound, writing nothing.
        val held = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        // A daemon that lets go by itself after 5 s: a regression fails the test instead of hanging the build.
        val holder = Thread {
            UpdateProbation.LOCK.lock()
            try {
                held.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                UpdateProbation.LOCK.unlock()
            }
        }.apply {
            isDaemon = true
            start()
        }
        val tookMillis = try {
            held.await()
            val started = System.nanoTime()
            p.onCrash()
            (System.nanoTime() - started) / 1_000_000
        } finally {
            release.countDown()
            holder.join(5_000)
        }
        assertTrue(tookMillis < 1_000)
        assertEquals(1L, stored(Updater.PROBATION_CRASHES))
    }

    @Test
    fun theProbationEndsOnlyOnceTheBadMarkIsStored() {
        // A failed write of the bad mark keeps the probation, so the next crash tries again.
        val failing = object : dev.eldershell.app.policy.KeyValueStore by store {
            var failBad = true
            override fun putString(key: String, value: String) =
                if (key == Updater.BAD && failBad) false else store.putString(key, value)
        }
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = now + day
        val p = UpdateProbation(failing, clock, { now }, { 3L }) { k, m -> events += k to m }
        repeat(3) { p.onCrash() }
        assertNull(stored(Updater.BAD))
        assertEquals(3L, stored(Updater.PROBATION_CODE))
        failing.failBad = false
        p.onCrash()
        assertEquals("3", stored(Updater.BAD))
        assertNull(stored(Updater.PROBATION_CODE))
    }

    @Test
    fun theProbationPeriodFollowsTheBootClockNotAWrongWallClock() {
        // Installed with a clock 3 days behind; the corrected clock does not end the probation.
        now = t0 - 3 * day
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        updater().recover(unlocked = true)
        now = t0
        clock.elapsed += UpdateBackoff.HOUR
        assertEquals(3L, updater().status().probationCode)
        probation(3).onEscape()
        assertEquals("3", stored(Updater.BAD))
        // After a reboot the wall clock counts; one behind the install time (more than a period left) keeps the
        // probation running until it has caught up.
        store = FakeStore()
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = now + 365 * day
        store.values[Updater.PROBATION_ELAPSED] = 1L
        store.values[Updater.PROBATION_BOOT] = 1L
        probation(3).onEscape()
        assertEquals("3", stored(Updater.BAD))
        store.remove(Updater.BAD)
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = now + day
        probation(3).onEscape()
        assertEquals("3", stored(Updater.BAD))
        store.remove(Updater.BAD)
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = now - 1
        probation(3).onEscape()
        assertNull(stored(Updater.BAD))
    }

    @Test
    fun givenUpVersionsAreSkippedOneByOneAndNeverPingPong() {
        // Ping-pong: v3 and v4 both fail. Each is given up after its own 3 failures; nothing resets
        // a count or a give-up (another version's failure, an install), so the downloads end.
        serve(releaseJson(3), releaseJson(4))
        ops.verifyResult = "signer"
        val u = updater()
        repeat(6) {
            assertEquals(Kind.FAILED, u.runScheduled().kind)
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertEquals(listOf(3L, 4L), u.status().givenUp)
        assertEquals(
            listOf(4L, 4L, 4L, 3L, 3L, 3L),
            ops.calls.filter { it.startsWith("download") }.map {
                it.removePrefix("download:").toLong()
            },
        )
        ops.calls.clear()
        repeat(4) {
            assertEquals(Kind.NOTHING, u.runScheduled().kind)
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertFalse(ops.calls.any { it.startsWith("download") })
        // Alternating candidates (a channel switched back and forth) keep their counts per version.
        store = FakeStore()
        serve(releaseJson(3), releaseJson(4, pre = true))
        ops.calls.clear()
        repeat(6) { i ->
            config = config.copy(channel = if (i % 2 == 0) UpdateChannel.BETA else UpdateChannel.STABLE)
            updater().runScheduled()
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertEquals(listOf(3L, 4L), updater().status().givenUp)
        assertEquals(6, ops.calls.count { it.startsWith("download") })
        // A lower version than a given-up one is tried again (each version on its own).
        store = FakeStore()
        store.values[Updater.STATE_IDENTITY] = "2@"
        store.values[Updater.GIVEN_UP_VERSIONS] = "4"
        config = config.copy(channel = UpdateChannel.STABLE)
        serve(releaseJson(3), releaseJson(4))
        ops.verifyResult = null
        ops.commitInstalls = false
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), updater().runScheduled())
    }

    @Test
    fun onlyFailuresOfTheCandidateCountTowardsGivingUp() {
        // A broken network or a full disk never gives a version up: it only waits for the next check.
        serve(releaseJson(3, checksum = true))
        val u = updater()
        for (transient in listOf("io:SocketException", "http_503", "cancelled", "http_429")) {
            ops.downloaded = UpdateHttp.DownloadResult.Failed(transient)
            assertEquals(Kind.FAILED, u.runScheduled().kind)
            assertEquals(UpdateOutcome(Kind.REFUSED, "needs_check"), u.runScheduled())
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        ops.downloaded = UpdateHttp.DownloadResult.Ok(sha)
        ops.checksum = null
        repeat(3) {
            assertEquals(UpdateOutcome(Kind.FAILED, "checksum_io:SocketTimeoutException"), u.runScheduled())
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertEquals(emptyList<Long>(), u.status().givenUp)
        assertTrue(events.last().second.endsWith("not_counted"))
        // A refusal of the candidate counts.
        ops.checksum = "ef".repeat(32)
        assertEquals(UpdateOutcome(Kind.FAILED, "checksum_mismatch"), u.runScheduled())
        assertEquals("3:1", stored(Updater.ATTEMPT_COUNTS))
        // Which reasons count.
        for (r in listOf(
            "verify_signer",
            "verify_debuggable",
            "digest_mismatch",
            "interrupted_verifying",
            "install_status_4",
            "install_status_5",
            "install_status_7",
            "download_http_404",
            "download_http_410",
            "download_size",
            "download_size_mismatch",
            "download_too_large",
            "checksum_http_404",
            "checksum_http_410",
            "checksum_too_large",
        )) {
            assertTrue(r, Updater.countsAsAttempt(r))
        }
        for (r in listOf(
            "install_status_1",
            "download_http_500",
            "download_http_503",
            "download_http_429",
            "download_http_403",
            "download_io:SocketTimeoutException",
            "download_io:UnknownHostException",
            "download_refused_redirect",
            "checksum_io:SocketTimeoutException",
            "checksum_http_503",
            "checksum_http_429",
            "checksum_refused_redirect",
            "download_truncated",
            "interrupted_downloading",
            "no_result",
            "user_action",
            "session:IOException",
            "commit:IOException",
            "state_not_written",
            "run:IllegalStateException",
            "verify_installed_unreadable",
            "verify_error:IOException",
            "install_status_2",
            "install_status_3",
            "install_status_6",
            "install_status_8",
        )) {
            assertFalse(r, Updater.countsAsAttempt(r))
        }
    }

    @Test
    fun aNewestReleaseWhoseAssetIsGoneIsGivenUpAndTheOlderOneInstalled() {
        // 4's asset answers 404: given up after 3 tries, then the good 3 is installed. A network failure never counts.
        serve(releaseJson(4), releaseJson(3))
        ops.downloadedFor = { code -> if (code == 4L) UpdateHttp.DownloadResult.Failed("http_404") else null }
        val u = updater()
        repeat(3) {
            assertEquals(UpdateOutcome(Kind.FAILED, "download_http_404"), u.runScheduled())
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertEquals(listOf(4L), u.status().givenUp)
        ops.commitInstalls = false
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.runScheduled())
        assertTrue(ops.calls.contains("download:3"))
        // The same with a timeout: never given up.
        store = FakeStore()
        ops.calls.clear()
        ops.installed = 2
        ops.downloadedFor = { code ->
            if (code == 4L) UpdateHttp.DownloadResult.Failed("io:SocketTimeoutException") else null
        }
        val v = updater()
        repeat(5) {
            assertEquals(UpdateOutcome(Kind.FAILED, "download_io:SocketTimeoutException"), v.runScheduled())
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertEquals(emptyList<Long>(), v.status().givenUp)
        assertFalse(ops.calls.contains("download:3"))
    }

    @Test
    fun aHostileListOfBogusVersionsEndsInBoundedDownloads() {
        // Ten bogus high versions (the list holds ten): each gets 3 downloads, one per check, then none.
        serve(*(100..109).map { releaseJson(it) }.toTypedArray())
        ops.verifyResult = "signer"
        val u = updater()
        repeat(40) {
            u.runScheduled()
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertEquals(30, ops.calls.count { it.startsWith("download") })
        assertEquals((100L..109L).toList(), u.status().givenUp)
        // The given-up set is bounded; at the cap the lowest goes.
        assertEquals((11L..30L).toList(), Updater.capped((1L..30L).toList()))
        // The old high-water mark of an earlier build is dropped, not obeyed.
        store.values[Updater.LEGACY_GIVEN_UP] = 999_999_999L
        updater().recover(unlocked = true)
        assertNull(stored(Updater.LEGACY_GIVEN_UP))
    }

    @Test
    fun theCandidateOnDiskCountsAsUsedStorage() {
        // 155 MiB free, a 30 MiB APK needs 3 x 30 + 50 = 140 before and 2 x 30 + 50 = 110 after the
        // download (the candidate itself took 30). Not an endless download loop.
        serve(releaseJson(3).replace("\"size\":1000", "\"size\":${30 * mib}"))
        ops.commitInstalls = false
        gate = { manual, size, downloaded ->
            val free = 155 * mib - if (ops.files) size else 0
            UpdateGate.evaluate(okInputs(free), size, manual, downloaded)
        }
        assertEquals(Kind.COMMITTED, updater().runScheduled().kind)
        // Too little for the download itself: never starts it.
        store = FakeStore()
        ops.calls.clear()
        gate = { manual, size, downloaded -> UpdateGate.evaluate(okInputs(139 * mib), size, manual, downloaded) }
        assertEquals(UpdateOutcome(Kind.BLOCKED, "storage_low"), updater().runScheduled())
        assertFalse(ops.calls.any { it.startsWith("download") })
    }

    @Test
    fun bothPublishedHashesAreChecked() {
        serve(releaseJson(3, checksum = true, digest = sha))
        ops.checksum = "ef".repeat(32)
        assertEquals(UpdateOutcome(Kind.FAILED, "checksum_mismatch"), updater().runScheduled())
        store = FakeStore()
        serve(releaseJson(3, checksum = true, digest = "ab".repeat(32)))
        ops.checksum = sha
        assertEquals(UpdateOutcome(Kind.FAILED, "digest_mismatch"), updater().runScheduled())
    }

    @Test
    fun filesLeftWhileLockedAreDeletedByTheNextRun() {
        // `recover()` before the first unlock cannot delete; the next run in the unlocked process does.
        ops.files = true
        ops.locked = true
        updater().recover(unlocked = false)
        assertEquals(1L, stored(Updater.FILES_PENDING))
        ops.locked = false
        serve()
        updater().runScheduled()
        assertTrue("delete" in ops.calls)
        assertNull(stored(Updater.FILES_PENDING))
        // A failed attempt frees the candidate before it writes its state (a full disk).
        store = FakeStore()
        serve(releaseJson(3))
        ops.verifyResult = "signer"
        updater().runScheduled()
        assertNull(ops.resultAtDelete)
        assertEquals("failed:3:verify_signer", stored(Updater.LAST_RESULT))
    }

    @Test
    fun aStaleInstallDeletesTheCandidate() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        ops.sessionIsActive = false
        val u = updater()
        u.runScheduled()
        assertTrue(ops.files)
        advance(UpdateBackoff.MINUTE)
        u.runScheduled()
        assertEquals("failed:3:no_result", stored(Updater.LAST_RESULT))
        assertFalse(ops.files)
    }

    @Test
    fun aServerWithoutDateIsCheckedOncePerBootOnly() {
        // A 200 without Date must not turn the hourly job into an hourly check.
        ops.serverNow = null
        ops.list = UpdateHttp.ListResult.Ok("[]", "\"e1\"", null)
        val u = updater()
        u.runScheduled()
        assertEquals(1, ops.calls.count { it.startsWith("fetch") })
        repeat(5) {
            advance(UpdateBackoff.HOUR)
            u.runScheduled()
        }
        assertEquals(1, ops.calls.count { it.startsWith("fetch") })
        clock.boot = 6
        u.runScheduled()
        assertEquals(2, ops.calls.count { it.startsWith("fetch") })
        // An unreadable boot count: no early checks at all.
        clock.boot = null
        advance(UpdateBackoff.HOUR)
        u.runScheduled()
        assertEquals(2, ops.calls.count { it.startsWith("fetch") })
    }

    @Test
    fun aCancelledRunInstallsNothingAndCountsNoAttempt() {
        // The job was stopped, or "Update now" is no longer awaited.
        serve(releaseJson(3))
        var cancel = false
        ops.downloaded = UpdateHttp.DownloadResult.Failed("cancelled")
        // Stopped before the run: not even a check.
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), updater().runScheduled(RunControl { true }))
        assertFalse(ops.calls.any { it.startsWith("fetch") })
        // Stopped during the download.
        var stopAt = "download"
        val stop = { ops.calls.any { it.startsWith(stopAt) } }
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), updater().runScheduled(RunControl(stop)))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        // A checksum that could not be fetched because the run was stopped: not a failure at all.
        store = FakeStore()
        serve(releaseJson(3, checksum = true))
        ops.downloaded = UpdateHttp.DownloadResult.Ok(sha)
        ops.checksum = null
        stopAt = "checksum"
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), updater().runScheduled(RunControl(stop)))
        assertEquals(1L, stored(Updater.CHECKED_SINCE_ATTEMPT))
        // Stopped while the session was prepared: abandoned, nothing committed.
        store = FakeStore()
        ops.checksum = sha
        ops.calls.clear()
        stopAt = "prepare"
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), updater().runScheduled(RunControl(stop)))
        assertTrue(ops.calls.any { it.startsWith("abandon") })
        assertFalse(ops.calls.any { it.startsWith("commit") })
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        store = FakeStore()
        serve(releaseJson(3))
        // Cancelled after the download finished: stops before the session.
        ops.downloaded = UpdateHttp.DownloadResult.Ok(sha)
        ops.onDownload = { cancel = true }
        ops.calls.clear()
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), updater().updateNow(3, RunControl { cancel }))
        assertFalse(ops.calls.any { it == "prepare" })
        assertFalse(ops.files)
        assertNull(stored(Updater.ATTEMPT_COUNTS))
    }

    @Test
    fun givingUpWhileTheSessionIsPreparedNeverRecordsAnInstall() {
        // Given up during the long session copy: the session is abandoned before the install state is written.
        serve(releaseJson(3))
        val control = RunControl()
        ops.onPrepare = { control.cancel() }
        val phases = mutableListOf<Any?>()
        val inner = store
        val hooked = object : dev.eldershell.app.policy.KeyValueStore by inner {
            override fun putAll(values: Map<String, Any>): Boolean {
                phases += values[Updater.PHASE]
                return inner.putAll(values)
            }
        }
        val u = Updater(hooked, clock, { now }, ops, { config }, { _, _, _ -> null }, { k, m -> events += k to m })
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), u.updateNow(3, control))
        assertFalse(Updater.INSTALLING in phases)
        assertTrue(ops.calls.any { it.startsWith("abandon") })
        assertFalse(ops.calls.any { it.startsWith("commit") })
    }

    @Test
    fun givingUpJustBeforeTheCommitCommitsNothing() {
        // The admin leaves while the install state is written: the commit, atomic with giving up, never starts.
        serve(releaseJson(3))
        val control = RunControl()
        val inner = store
        val hooked = object : dev.eldershell.app.policy.KeyValueStore by inner {
            override fun putAll(values: Map<String, Any>): Boolean {
                val ok = inner.putAll(values)
                if (values[Updater.PHASE] == Updater.INSTALLING) control.cancel()
                return ok
            }
        }
        val u = Updater(hooked, clock, { now }, ops, { config }, { _, _, _ -> null }, { k, m -> events += k to m })
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), u.updateNow(3, control))
        assertFalse(ops.calls.any { it.startsWith("commit") })
        assertTrue(ops.calls.any { it.startsWith("abandon") })
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertNull(stored(Updater.SESSION))
        // The install-started entry is written before the last look; the log then says the install did not start.
        assertEquals(
            listOf(EventKind.UPDATE_INSTALL_STARTED, EventKind.UPDATE_FAILED),
            events.map { it.first }.filter { it == EventKind.UPDATE_INSTALL_STARTED || it == EventKind.UPDATE_FAILED },
        )
        assertEquals("3 install_not_started cancelled not_counted", events.last().second)
    }

    @Test
    fun duringTheCrashEscapeOnlyAHigherGoodVersionIsInstalled() {
        // Owner decision: the escape does not stop updates; the gate sees it (escaped) and lets the run go on.
        gate = { manual, size, downloaded ->
            UpdateGate.evaluate(okInputs(1L shl 40).copy(escaped = true), size, manual, downloaded)
        }
        // Version 3 was installed by this app and crash-loops: the escape marks it bad.
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        ops.installed = 3
        probation(3).onEscape()
        updater().recover(unlocked = true)
        assertEquals("3", stored(Updater.BAD))
        ops.calls.clear()

        /** "Update now" for [code] after a fresh check of [releases]: its outcome, and whether anything was fetched. */
        fun manual(code: Long, vararg releases: String): UpdateOutcome {
            serve(*releases)
            advance(Updater.MANUAL_CHECK_MAX_AGE_MILLIS + UpdateBackoff.MINUTE)
            val fetches = ops.calls.count { it.startsWith("fetch") }
            val outcome = updater().updateNow(code)
            assertEquals(fetches + 1, ops.calls.count { it.startsWith("fetch") })
            return outcome
        }
        // The same version and a lower one are never candidates.
        assertEquals(Kind.NOTHING, manual(3, releaseJson(2), releaseJson(3)).kind)
        // A bad version is not, also when it is higher (the phone went back to 2).
        ops.installed = 2
        assertEquals(Kind.NOTHING, manual(3, releaseJson(3)).kind)
        // A given-up higher version is not tried by the scheduled run either ("Update now" may retry it, see
        // updateNowRetriesAGivenUpVersion).
        ops.installed = 3
        store.values[Updater.STATE_IDENTITY] = "3@"
        store.values[Updater.GIVEN_UP_VERSIONS] = "4"
        serve(releaseJson(4))
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        val fetches = ops.calls.count { it.startsWith("fetch") }
        assertEquals(Kind.NOTHING, updater().runScheduled().kind)
        assertEquals(fetches + 1, ops.calls.count { it.startsWith("fetch") })
        assertFalse(ops.calls.any { it.startsWith("download") })
        // The repaired version 5 is installed with "Update now" and is on probation afterwards.
        ops.commitInstalls = false
        assertEquals(UpdateOutcome(Kind.COMMITTED, "5"), manual(5, releaseJson(4), releaseJson(5)))
        ops.installed = 5
        updater().recover(unlocked = true)
        assertEquals(5L, stored(Updater.PROBATION_CODE))
        // And automatically, like any night.
        serve(releaseJson(6))
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "6"), updater().runScheduled())
    }

    @Test
    fun offAndUnconfiguredDoNothing() {
        config = config.copy(channel = UpdateChannel.OFF)
        assertEquals(Kind.OFF, updater().runScheduled().kind)
        assertEquals(Kind.OFF, updater().checkNow().kind)
        config = UpdateConfig(configured = false, channel = UpdateChannel.STABLE, delayDays = 7)
        assertEquals(Kind.OFF, updater().updateNow(3).kind)
        assertTrue(ops.calls.isEmpty())
    }

    @Test
    fun unwritableStateNeverStartsAnInstall() {
        serve(releaseJson(3))
        blockReason = "outside_window"
        val u = updater()
        u.runScheduled()
        blockReason = null
        store.failWrites = true
        assertEquals(UpdateOutcome(Kind.FAILED, "state_not_written"), u.runScheduled())
        assertFalse(ops.calls.any { it.startsWith("download") })
    }

    @Test
    fun anExceptionInAStepEndsTheAttempt() {
        serve(releaseJson(3))
        val throwing = object : UpdateOps by ops {
            override fun verify(expectedVersionCode: Long): String? = throw IllegalStateException("boom 0151 1234")
        }
        val u =
            Updater(
                store,
                clock,
                { now },
                throwing,
                { config },
                { _, _, _ -> null },
                { k, m -> events += k to m },
                { 0.0 },
            )
        val outcome = u.runScheduled()
        assertEquals(UpdateOutcome(Kind.FAILED, "run:IllegalStateException"), outcome)
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertEquals("failed:3:run:IllegalStateException", stored(Updater.LAST_RESULT))
        assertTrue(events.none { "boom" in it.second || "0151" in it.second })
    }

    @Test
    fun probationMarksACrashingVersionBad() {
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = t0 + day
        val p = UpdateProbation(store, clock, { now }, { 3L }) { k, m -> events += k to m }
        p.onCrash()
        p.onCrash()
        assertTrue(events.isEmpty())
        p.onCrash()
        assertEquals(EventKind.UPDATE_BAD_VERSION to "3 crashes=3", events.single())
        assertEquals("3", stored(Updater.BAD))
        assertNull(stored(Updater.PROBATION_CODE))
        // Never offered again, also after going back to an older version.
        ops.installed = 2
        serve(releaseJson(3))
        assertEquals(Kind.NOTHING, updater().runScheduled().kind)
        assertEquals(listOf(3L), updater().status().badVersions)
    }

    @Test
    fun probationOnlyForTheRunningVersionWithinThePeriod() {
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = t0 + day
        UpdateProbation(store, clock, { now }, { 4L }) { k, m -> events += k to m }.onEscape()
        UpdateProbation(store, clock, { t0 + day }, { 3L }) { k, m -> events += k to m }.onEscape()
        assertTrue(events.isEmpty())
        // Seen over once: a clock that goes back does not start it again.
        assertEquals(3L, stored(Updater.PROBATION_DONE))
        UpdateProbation(store, clock, { now }, { 3L }) { k, m -> events += k to m }.onEscape()
        assertTrue(events.isEmpty())
        store.remove(Updater.PROBATION_DONE)
        UpdateProbation(store, clock, { now }, { 3L }) { k, m -> events += k to m }.onEscape()
        assertEquals(EventKind.UPDATE_BAD_VERSION to "3 crash_escape", events.single())
        // Broken storage in the crash handler: nothing thrown.
        val broken = dev.eldershell.app.policy.ThrowingStore()
        val brokenClock = dev.eldershell.app.policy.ThrowingClock()
        UpdateProbation(broken, brokenClock, { now }, { 3L }) { _, _ -> error("x") }.onCrash()
    }

    @Test
    fun highBogusVersionsNeverCrowdOutALowerBrokenOne() {
        // Twenty high bogus versions fill both lists; v5 (asset gone) must still be counted
        // and given up, so the good v4 gets installed.
        val bogus = (999_999_980L..999_999_999L).toList()
        store.values[Updater.STATE_IDENTITY] = "2@"
        store.values[Updater.GIVEN_UP_VERSIONS] = bogus.joinToString(",")
        store.values[Updater.ATTEMPT_COUNTS] = bogus.joinToString(",") { "$it:1" }
        serve(releaseJson(5), releaseJson(4))
        ops.downloadedFor = { code -> if (code == 5L) UpdateHttp.DownloadResult.Failed("http_404") else null }
        val u = updater()
        repeat(3) {
            assertEquals(UpdateOutcome(Kind.FAILED, "download_http_404"), u.runScheduled())
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertTrue(5L in u.status().givenUp)
        assertEquals(Updater.MAX_TRACKED, Updater.parseCodes(stored(Updater.GIVEN_UP_VERSIONS) as String).size)
        ops.commitInstalls = false
        assertEquals(UpdateOutcome(Kind.COMMITTED, "4"), u.runScheduled())
        // The count of a lower version survives as well while the counts are full.
        store = FakeStore()
        store.values[Updater.STATE_IDENTITY] = "${ops.installed}@"
        store.values[Updater.ATTEMPT_COUNTS] = bogus.joinToString(",") { "$it:1" }
        serve(releaseJson(5))
        ops.calls.clear()
        assertEquals(UpdateOutcome(Kind.FAILED, "download_http_404"), updater().runScheduled())
        assertEquals(1L, Updater.parseCounts(stored(Updater.ATTEMPT_COUNTS) as String)[5L])
        // At the cap the oldest entry goes, whatever its versionCode.
        assertEquals((11L..30L).toList(), Updater.capped((1L..30L).toList()))
        assertEquals(
            (2L..20L).toList() + 1L,
            Updater.parseCodes(Updater.encodeCodes(Updater.capped((1L..20L).toList().filter { it != 1L } + 1L))),
        )
    }

    @Test
    fun versionsAtOrBelowTheInstalledOneAreDroppedAndNeverShown() {
        // An install prunes the given-up set; status shows only versions still ahead.
        store.values[Updater.STATE_IDENTITY] = "2@"
        store.values[Updater.GIVEN_UP_VERSIONS] = "3,9"
        ops.installed = 4
        assertEquals(listOf(9L), updater().status().givenUp)
        store = FakeStore()
        ops.installed = 2
        store.values[Updater.GIVEN_UP_VERSIONS] = "1,9"
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        store.values[Updater.STATE_IDENTITY] = "3@"
        store.values[Updater.GIVEN_UP_VERSIONS] = "1,2,3,9"
        updater().recover(unlocked = true)
        assertEquals("installed:3", stored(Updater.LAST_RESULT))
        assertEquals("9", stored(Updater.GIVEN_UP_VERSIONS))
    }

    @Test
    fun aNewVersionOrRepositoryStartsTheBookkeepingAfresh() {
        // Version 10 gave v12 up (its repository rule refused it) and installed v11, whose successor rule
        // accepts v12. v11 must try v12 again, with a fresh list (no ETag of the old judgement).
        serve(releaseJson(12), releaseJson(11))
        ops.installed = 10
        ops.verifyResult = "repository"
        ops.downloadedFor = { null }
        val u = updater()
        repeat(3) {
            assertEquals(UpdateOutcome(Kind.FAILED, "verify_repository"), u.runScheduled())
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertEquals(listOf(12L), u.status().givenUp)
        ops.verifyResult = null
        dies { u.runScheduled() }
        assertEquals(11L, ops.installed)
        assertTrue(ops.calls.last() == "commit:77")
        updater().recover(unlocked = true)
        assertEquals("installed:11", stored(Updater.LAST_RESULT))
        assertEquals(emptyList<Long>(), Updater.parseCodes(stored(Updater.GIVEN_UP_VERSIONS) as String?))
        assertNull(stored(Updater.ETAG))
        assertNull(stored(Updater.RELEASES))
        // A check is due at once, without the old ETag, and v12 is installed.
        ops.calls.clear()
        ops.commitInstalls = false
        advance(UpdateBackoff.HOUR)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "12"), updater().runScheduled())
        assertEquals("fetch:-", ops.calls.first())
        // The same version with another repository: forgotten as well.
        store = FakeStore()
        store.values[Updater.STATE_IDENTITY] = "2@owner/old"
        store.values[Updater.GIVEN_UP_VERSIONS] = "5"
        store.values[Updater.ETAG] = "\"e0\""
        store.values[Updater.RELEASES] = "[]"
        ops.installed = 2
        config = config.copy(repository = "owner/new")
        updater().recover(unlocked = true)
        assertNull(stored(Updater.GIVEN_UP_VERSIONS))
        assertNull(stored(Updater.ETAG))
        assertEquals("2@owner/new", stored(Updater.STATE_IDENTITY))
        // A failed check keeps its back-off; nothing changes for the same identity.
        store.values[Updater.GIVEN_UP_VERSIONS] = "5"
        store.values[Updater.LAST_CHECK_RESULT] = "error:http_500"
        store.values[Updater.NEXT_CHECK_AT] = now + UpdateBackoff.HOUR
        updater().recover(unlocked = true)
        assertEquals("5", stored(Updater.GIVEN_UP_VERSIONS))
        config = config.copy(repository = "owner/newer")
        updater().recover(unlocked = true)
        assertNull(stored(Updater.GIVEN_UP_VERSIONS))
        assertEquals(now + UpdateBackoff.HOUR, stored(Updater.NEXT_CHECK_AT))
    }

    @Test
    fun aBrokenChecksumFileCostsNoDownloadAndIsGivenUp() {
        // Version 5's checksum file answers 404. It is fetched before the APK, so no APK is
        // downloaded, the failure counts, v5 is given up after three checks and the good v4 is installed.
        serve(releaseJson(5, checksum = true), releaseJson(4))
        ops.checksumFailure = "http_404"
        val u = updater()
        repeat(3) {
            assertEquals(UpdateOutcome(Kind.FAILED, "checksum_http_404"), u.runScheduled())
            advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        }
        assertFalse(ops.calls.any { it.startsWith("download") })
        assertEquals(listOf(5L), u.status().givenUp)
        ops.commitInstalls = false
        assertEquals(UpdateOutcome(Kind.COMMITTED, "4"), u.runScheduled())
        // A run given up while the checksum file was fetched: no download, nothing counted.
        store = FakeStore()
        ops.calls.clear()
        ops.installed = 2
        serve(releaseJson(5, checksum = true))
        ops.checksum = sha
        val control = RunControl()
        ops.checksumHook = { control.cancel() }
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), updater().runScheduled(control))
        assertFalse(ops.calls.any { it.startsWith("download") })
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        // A stream that ended early does not count; a wrong length header does.
        store = FakeStore()
        ops.checksumHook = {}
        ops.downloaded = UpdateHttp.DownloadResult.Failed("truncated")
        assertEquals(UpdateOutcome(Kind.FAILED, "download_truncated"), updater().runScheduled())
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        ops.downloaded = UpdateHttp.DownloadResult.Failed("size_mismatch")
        assertEquals(UpdateOutcome(Kind.FAILED, "download_size_mismatch"), updater().runScheduled())
        assertEquals("5:1", stored(Updater.ATTEMPT_COUNTS))
    }

    @Test
    fun anOrphanedSessionIsAbandonedAtTheNextStart() {
        // Status-table item: the process died after createSession and before the install was stored.
        ops.sessions += listOf(40, 41)
        updater().recover(unlocked = true)
        assertEquals(emptyList<Int>(), ops.sessions)
        assertTrue(ops.calls.containsAll(listOf("abandon:40", "abandon:41")))
        // The session of a pending install stays; every other one goes.
        serve(releaseJson(3))
        ops.commitInstalls = false
        ops.dieAt = "commit:77"
        dies { updater().runScheduled() }
        ops.sessions += listOf(77, 78)
        ops.sessionIsActive = true
        ops.calls.clear()
        updater().recover(unlocked = true)
        assertEquals(Updater.INSTALLING, stored(Updater.PHASE))
        assertEquals(listOf(77), ops.sessions)
        // Once the install is resolved (here: timed out), its session goes as well.
        clock.elapsed += Updater.INSTALL_TIMEOUT_MILLIS
        updater().recover(unlocked = true)
        assertEquals(emptyList<Int>(), ops.sessions)
        // Sessions that cannot be listed: the phase is still resolved.
        store = FakeStore()
        ops.sessionsFail = true
        store.values[Updater.PHASE] = Updater.DOWNLOADING
        store.values[Updater.TARGET] = 3L
        updater().recover(unlocked = true)
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertEquals("failed:3:interrupted_downloading", stored(Updater.LAST_RESULT))
    }

    @Test(timeout = 10_000)
    fun theInstallHoldsTheProbationLockOnlyForItsWrite() {
        // No Binder call (boot count) and no second commit while the crash handler may wait.
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        store.values[Updater.STATE_IDENTITY] = "3@"
        val underLock = mutableListOf<String>()
        fun note(what: String) {
            if (UpdateProbation.LOCK.isHeldByCurrentThread) underLock += what
        }
        val inner = store
        val watched = object : dev.eldershell.app.policy.KeyValueStore by inner {
            override fun putAll(values: Map<String, Any>): Boolean {
                note("putAll")
                return inner.putAll(values)
            }
            override fun remove(vararg keys: String): Boolean {
                note("remove:${keys.joinToString()}")
                return inner.remove(*keys)
            }
            override fun putLong(key: String, value: Long): Boolean {
                note("putLong:$key")
                return inner.putLong(key, value)
            }
            override fun putString(key: String, value: String): Boolean {
                note("putString:$key")
                return inner.putString(key, value)
            }
        }
        val watchedClock = object : dev.eldershell.app.policy.BootClock {
            override fun elapsedRealtime(): Long {
                note("elapsedRealtime")
                return clock.elapsed
            }
            override fun bootCount(): Int? {
                note("bootCount")
                return clock.boot
            }
        }
        Updater(watched, watchedClock, { now }, ops, { config }, { _, _, _ -> null }, { k, m -> events += k to m })
            .recover(unlocked = true)
        assertEquals("installed:3", stored(Updater.LAST_RESULT))
        assertEquals(3L, stored(Updater.PROBATION_CODE))
        assertNull(stored(Updater.SESSION))
        assertEquals(listOf("putAll"), underLock)
    }

    @Test(timeout = 10_000)
    fun anInterruptedCrashingThreadStillCountsItsCrash() {
        // A crashing thread may carry an interrupt; a timed tryLock would throw at once.
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = now + day
        Thread.currentThread().interrupt()
        try {
            probation(3).onCrash()
        } finally {
            Thread.interrupted()
        }
        assertEquals(1L, stored(Updater.PROBATION_CRASHES))
    }

    @Test(timeout = 10_000)
    fun everyCrashRecordsItsVersionAlsoAfterTheProbationAndWithoutTheLock() {
        // A crash of 6 after its 48 h is not counted by the probation, but it is recorded,
        // so the escape's automatic end never trusts 6.
        store.values.putAll(UpdateProbation.startValues(6, now, clock.elapsed, clock.boot, 0))
        clock.elapsed += UpdateProbation.PERIOD_MILLIS + 1
        probation(6).onCrash()
        assertEquals(0L, stored(Updater.PROBATION_CRASHES))
        assertEquals(6L, stored(Updater.CRASHED_VERSION))
        // A lower version never lowers the record.
        probation(5).onCrash()
        assertEquals(6L, stored(Updater.CRASHED_VERSION))
        // The probation lock held elsewhere: the crash is not counted, but recorded.
        store = FakeStore()
        val release = java.util.concurrent.CountDownLatch(1)
        val held = java.util.concurrent.CountDownLatch(1)
        val holder = Thread {
            UpdateProbation.LOCK.lock()
            try {
                held.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                UpdateProbation.LOCK.unlock()
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            held.await()
            UpdateProbation(store, clock, { now }, { 7L }, lockTimeoutMillis = 20) { _, _ -> }.onCrash()
        } finally {
            release.countDown()
            holder.join(5_000)
        }
        assertEquals(7L, stored(Updater.CRASHED_VERSION))
    }

    @Test
    fun aCallThatStartedWhileTheSessionWasPreparedStopsTheCommit() {
        // Preparing copies 64 MiB and syncs; a call may start meanwhile.
        serve(releaseJson(3))
        ops.onPrepare = { callNow = "call_active" }
        assertEquals(UpdateOutcome(Kind.BLOCKED, "call_active"), updater().runScheduled())
        assertFalse(ops.calls.any { it.startsWith("commit") })
        assertTrue("abandon:77" in ops.calls)
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertNull(stored(Updater.SESSION))
        assertFalse(ops.files)
        // Quiet again: the next run after the next check installs.
        callNow = null
        ops.onPrepare = {}
        ops.commitInstalls = false
        assertEquals(UpdateOutcome(Kind.REFUSED, "needs_check"), updater().runScheduled())
        advance(UpdateBackoff.CHECK_INTERVAL + UpdateBackoff.JITTER)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), updater().runScheduled())
    }

    @Test
    fun theFirstStartAfterABuildWithoutTheRecordStartsAfreshButKeepsTheSafetyState() {
        // A build before STATE_IDENTITY gave up v12 (built for the next repository); the
        // transitional v11 must judge it itself. The faulty versions, the crash record and the probation stay.
        store.values[Updater.GIVEN_UP_VERSIONS] = "12"
        store.values[Updater.ATTEMPT_COUNTS] = "13:2"
        store.values[Updater.ETAG] = "\"e0\""
        store.values[Updater.RELEASES] = "[]"
        store.values[Updater.BAD] = "9"
        store.values[Updater.CRASHED_VERSION] = 9L
        store.values[Updater.PROBATION_CODE] = 2L
        updater().recover(unlocked = true)
        assertNull(stored(Updater.GIVEN_UP_VERSIONS))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertNull(stored(Updater.ETAG))
        assertNull(stored(Updater.RELEASES))
        assertEquals("9", stored(Updater.BAD))
        assertEquals(9L, stored(Updater.CRASHED_VERSION))
        assertEquals(2L, stored(Updater.PROBATION_CODE))
        assertEquals("2@", stored(Updater.STATE_IDENTITY))
    }

    /**
     * "Update now" right after a failed attempt checks again instead of answering
     * `needs_check` for ten minutes; within a minute of the last check it says so (a refusal with its own text).
     */
    @Test
    fun updateNowAfterAFailedAttemptChecksAgainAndInstalls() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        val u = updater()
        assertEquals(UpdateOutcome(Kind.WAITING, "available_3"), u.checkNow())
        ops.downloaded = UpdateHttp.DownloadResult.Failed("io:SocketTimeoutException")
        assertEquals(Kind.FAILED, u.updateNow(3).kind)
        assertEquals(0L, stored(Updater.CHECKED_SINCE_ATTEMPT))
        ops.downloaded = UpdateHttp.DownloadResult.Ok(sha)
        // At once: the check it needs is less than a minute after the last one.
        val tooSoon = u.updateNow(3)
        assertEquals(UpdateOutcome(Kind.CHECK_FAILED, "too_soon"), tooSoon)
        assertEquals(Refusal.TOO_SOON, UpdateView.refusal(tooSoon.reason))
        advance(2 * UpdateBackoff.MINUTE)
        ops.calls.clear()
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.updateNow(3))
        assertEquals("fetch:\"e1\"", ops.calls.first())
    }

    /** After a failed check "Update now" does not act on the older list. */
    @Test
    fun updateNowAfterAFailedCheckChecksAgain() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        val u = updater()
        u.checkNow()
        advance(2 * UpdateBackoff.MINUTE)
        ops.list = UpdateHttp.ListResult.Failed("http_500")
        assertEquals(UpdateOutcome(Kind.CHECK_FAILED, "http_500"), u.checkNow())
        advance(2 * UpdateBackoff.MINUTE)
        serve(releaseJson(3), releaseJson(4))
        assertEquals(UpdateOutcome(Kind.COMMITTED, "4"), u.updateNow(4))
    }

    /** Every refusal the admin area can get from "Check now" or "Update now" has a text of its own. */
    @Test
    fun everyRefusalHasItsOwnText() {
        val source = java.io.File(
            listOf("src/main/kotlin", "app/src/main/kotlin").first { java.io.File(it).isDirectory },
            "dev/eldershell/app/update/Updater.kt",
        ).readText()
        val ids = Regex("""Kind\.(?:REFUSED|CHECK_FAILED), "([a-z_]+)"""").findAll(source).map { it.groupValues[1] }
            .toSet() + Regex("""return "([a-z_]+)"""").findAll(source.substringAfter("fun politeCheckRefusal"))
            .first().groupValues[1] + Updater.RATE_LIMITED
        assertEquals(setOf("changed", "given_up", "needs_check", "too_soon", Updater.RATE_LIMITED), ids)
        for (id in ids) assertNotNull(id, UpdateView.refusal(id))
        // A failed request is no refusal: it is shown as a failed check with its id as a detail.
        assertNull(UpdateView.refusal("http_500"))
    }

    /** Point a: without Device Owner nothing is checked or downloaded; the job's runs go on once it is back. */
    @Test
    fun withoutDeviceOwnerNothingIsCheckedOrDownloaded() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        deviceOwner = false
        val u = updater()
        val held = UpdateOutcome(Kind.BLOCKED, Updater.NOT_DEVICE_OWNER)
        assertEquals(held, u.runScheduled())
        assertEquals(held, u.checkNow())
        assertEquals(held, u.updateNow(3))
        assertEquals(emptyList<String>(), ops.calls)
        assertNull(stored(Updater.LAST_CHECK_AT))
        assertEquals(false, u.status().deviceOwner)
        deviceOwner = true
        assertEquals(true, u.status().deviceOwner)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), u.runScheduled())
    }

    @Test
    fun aRunWithoutDeviceOwnerLeavesNoWaitingReasonBehind() {
        // "Last try waited: not Device Owner" after the app became Device Owner.
        serve(releaseJson(3))
        deviceOwner = false
        val u = updater()
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.NOT_DEVICE_OWNER), u.runScheduled())
        assertNull(stored(Updater.LAST_BLOCKED))
        // Stored by an earlier build: not shown either.
        store.values[Updater.LAST_BLOCKED] = Updater.NOT_DEVICE_OWNER
        deviceOwner = true
        assertNull(u.status().lastBlocked)
        store.values[Updater.LAST_BLOCKED] = "screen_on"
        assertEquals("screen_on", u.status().lastBlocked)
    }

    @Test
    fun updateNowChecksWhenTheReleaseListWasDroppedForANewVersion() {
        // A new version installed minutes after a check drops the list; "Update now"
        // must check again instead of finding nothing.
        serve(releaseJson(3))
        ops.commitInstalls = false
        val u = updater()
        u.checkNow()
        assertNotNull(stored(Updater.RELEASES))
        ops.installed = 3
        advance(2 * 60_000L)
        serve(releaseJson(4))
        ops.calls.clear()
        assertEquals(UpdateOutcome(Kind.COMMITTED, "4"), u.updateNow(4))
        assertTrue(ops.calls.any { it.startsWith("fetch:") })
    }

    @Test
    fun theInstallEventIsStoredBeforeTheCommit() {
        // The commit may end the process at once; an entry queued for later would be lost.
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        assertEquals(listOf(EventKind.UPDATE_INSTALL_STARTED), storedEvents)
        assertEquals("commit:77", ops.calls.last())
    }

    @Test
    fun anInstallEventThatCannotBeStoredNeverStopsTheInstall() {
        serve(releaseJson(3))
        storedEventFails = true
        dies { updater().runScheduled() }
        assertEquals("commit:77", ops.calls.last())
        assertEquals(Updater.INSTALLING, stored(Updater.PHASE))
    }

    /**
     * A higher version installed another way (`adb install -r`) while an install was
     * pending: the old target is not recorded as installed and gets no probation; a probation of a replaced version is
     * neither shown nor kept.
     */
    @Test
    fun aVersionInstalledAnotherWayLeavesNoStaleInstallOrProbation() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        ops.dieAt = "commit:77"
        dies { updater().runScheduled() }
        ops.installed = 4
        ops.sessions += 77
        updater().recover(unlocked = true)
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertEquals("superseded:3:4", stored(Updater.LAST_RESULT))
        assertNull(stored(Updater.PROBATION_CODE))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertTrue("abandon:77" in ops.calls)
        assertFalse(events.any { it.first == EventKind.UPDATE_INSTALLED })

        // A self-update to 3 on trial, then 4 by adb.
        store = FakeStore()
        ops.installed = 2
        ops.commitInstalls = true
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        updater().recover(unlocked = true)
        assertEquals(3L, updater().status().probationCode)
        ops.installed = 4
        val status = updater().status()
        assertNull(status.probationCode)
        assertNull(status.probationUntil)
        updater().runScheduled()
        assertNull(stored(Updater.PROBATION_CODE))
    }

    /** "this is the newest" only after a successful check of the stored list. */
    @Test
    fun theAvailableVersionIsHonestInEveryState() {
        val u = updater()
        fun available(channel: UpdateChannel = UpdateChannel.STABLE) = UpdateView.availability(u.status(), channel)
        assertEquals(Availability.NOT_CHECKED, available())
        assertEquals(Availability.OFF, available(UpdateChannel.OFF))
        ops.list = UpdateHttp.ListResult.Failed("http_500")
        u.runScheduled()
        assertEquals(Availability.CHECK_FAILED, available())
        advance(UpdateBackoff.HOUR)
        serve()
        assertEquals(Kind.NOTHING, u.runScheduled().kind)
        assertEquals(Availability.NEWEST, available())
        assertEquals(
            Availability.SKIPPED,
            UpdateView.availability(u.status().copy(givenUp = listOf(5)), config.channel),
        )
        // A rate limit is no successful check either.
        assertEquals(
            Availability.CHECK_FAILED,
            UpdateView.availability(u.status().copy(lastCheckResult = Updater.RATE_LIMITED), config.channel),
        )
        // Another version installed: its list is dropped, nothing is proven until it checks itself.
        ops.installed = 3
        updater().recover(unlocked = true)
        assertEquals(Availability.NOT_CHECKED, UpdateView.availability(updater().status(), config.channel))
        serve(releaseJson(4))
        blockReason = "outside_window"
        updater().runScheduled()
        assertEquals(Availability.INSTALL, UpdateView.availability(updater().status(), config.channel))
    }

    /**
     * The installed version marked faulty is a deviation, counted in "Device
     * status"; once a newer version replaced it, it is history and no deviation.
     */
    @Test
    fun aFaultyVersionCountsOnlyWhileItIsInstalled() {
        store.values[Updater.BAD] = "3"
        ops.installed = 3
        val installed = updater().status()
        assertTrue(installed.installedFaulty)
        assertEquals(emptyList<Long>(), installed.earlierFaulty)
        assertEquals(Indicator.DRIFT, updateIndicator(installed))
        fun drifting(status: UpdateStatus) = statusSummary(
            statusEntries(
                AdminSnapshot(true, emptyList(), null, 0L, false, emptySet(), null, null, null, update = status),
            ),
        ).drifting
        assertEquals(listOf(StatusEntry(StatusArea.UPDATE, UPDATE_FAULTY, Indicator.DRIFT)), drifting(installed))
        ops.installed = 4
        val replaced = updater().status()
        assertFalse(replaced.installedFaulty)
        assertEquals(listOf(3L), replaced.earlierFaulty)
        assertNull(updateIndicator(replaced))
        assertEquals(emptyList<StatusEntry>(), drifting(replaced))
    }

    // Android keeps a failed write in memory; the updater must not act on it.

    @Test
    fun aFailedPhaseWriteLeavesNoBusyUpdaterAndNothingDirtyBehind() {
        val prefs = PrefsLikeStore()
        serve(releaseJson(3))
        blockReason = "outside_window"
        updater(prefs).runScheduled()
        blockReason = null
        prefs.failWrites = true
        assertEquals(UpdateOutcome(Kind.FAILED, "state_not_written"), updater(prefs).runScheduled())
        assertEquals(prefs.disk[Updater.PHASE], prefs.values[Updater.PHASE])
        assertEquals(prefs.disk[Updater.TARGET], prefs.values[Updater.TARGET])
        // Storage is free again: a later write of the same process (a crash recorded) stores no phase that never was.
        prefs.failWrites = false
        UpdateProbation(prefs, clock, { now }, { 2L }) { _, _ -> }.onCrash()
        assertEquals(2L, prefs.disk[Updater.CRASHED_VERSION])
        assertFalse(Updater.DOWNLOADING in prefs.diskPhases)
        // And the same process installs: not busy.
        ops.commitInstalls = false
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), updater(prefs).runScheduled())
    }

    @Test
    fun aFailedWriteBackToIdleDoesNotLeaveTheUpdaterBusy() {
        // The disk fills during the download: entering the verification fails, and so does the failure's own write.
        val prefs = PrefsLikeStore()
        serve(releaseJson(3))
        ops.onDownload = { prefs.failWrites = true }
        assertEquals(UpdateOutcome(Kind.FAILED, "state_not_written"), updater(prefs).runScheduled())
        assertEquals(Updater.DOWNLOADING, prefs.values[Updater.PHASE])
        prefs.failWrites = false
        ops.onDownload = {}
        ops.commitInstalls = false
        // Nothing runs on the updater's thread meanwhile: the phase is stale, not busy. No attempt was counted, but
        // like after any failure the next attempt needs a new check.
        ops.calls.clear()
        assertEquals(Kind.REFUSED, updater(prefs).runScheduled().kind)
        assertEquals(Updater.IDLE, prefs.disk[Updater.PHASE])
        assertEquals(0L, prefs.disk[Updater.CHECKED_SINCE_ATTEMPT])
        assertFalse(ops.calls.any { it.startsWith("download") })
        advance(Updater.MIN_MANUAL_CHECK_GAP_MILLIS)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), updater(prefs).updateNow(3))
        assertTrue(ops.calls.any { it.startsWith("fetch") })
        assertNull(prefs.values[Updater.ATTEMPT_COUNTS])
    }

    @Test
    fun aFailedRemoveOfAStringKeyIsPutBackWithItsType() {
        val prefs = PrefsLikeStore()
        val guarded = Updater.guardedStore(prefs)
        assertTrue(guarded.putAll(mapOf(Updater.RELEASES to "[]", Updater.LAST_CHECK_AT to 5L)))
        prefs.failWrites = true
        assertFalse(guarded.remove(Updater.RELEASES, Updater.LAST_CHECK_AT))
        assertEquals("[]", prefs.values[Updater.RELEASES])
        assertEquals(5L, prefs.values[Updater.LAST_CHECK_AT])
        assertFalse(guarded.putString(Updater.PHASE, Updater.DOWNLOADING))
        assertNull(prefs.values[Updater.PHASE])
        assertFalse(guarded.putLong(Updater.LAST_CHECK_AT, 9L))
        assertEquals(5L, prefs.values[Updater.LAST_CHECK_AT])
        assertEquals(prefs.disk, prefs.values)
    }

    @Test
    fun aFailedBadMarkOrProbationStartIsNotKeptInMemory() {
        val prefs = PrefsLikeStore()
        prefs.values[Updater.PROBATION_CODE] = 3L
        prefs.values[Updater.PROBATION_UNTIL] = now + day
        prefs.disk.putAll(prefs.values)
        val p = UpdateProbation(prefs, clock, { now }, { 3L }) { k, m -> events += k to m }
        prefs.failWrites = true
        p.onEscape()
        assertNull(prefs.values[Updater.BAD])
        assertEquals(3L, prefs.values[Updater.PROBATION_CODE])
        // Written once storage works again: the bad mark was not taken for done.
        prefs.failWrites = false
        p.onEscape()
        assertEquals("3", prefs.disk[Updater.BAD])
        // A first crash after a self-update whose start cannot be stored: no probation in memory either.
        val fresh = PrefsLikeStore()
        fresh.values[Updater.PHASE] = Updater.INSTALLING
        fresh.values[Updater.TARGET] = 4L
        fresh.disk.putAll(fresh.values)
        val q = UpdateProbation(fresh, clock, { now }, { 4L }) { k, m -> events += k to m }
        fresh.failWrites = true
        q.onCrash()
        assertNull(fresh.values[Updater.PROBATION_CODE])
        fresh.failWrites = false
        q.onCrash()
        assertEquals(1L, fresh.disk[Updater.PROBATION_CRASHES])
    }

    // The install-started event may wait; the run is given up or a call starts meanwhile.

    @Test
    fun givingUpWhileTheInstallEventIsWrittenCommitsNothing() {
        serve(releaseJson(3))
        val control = RunControl()
        onStoredEvent = { control.cancel() }
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), updater().updateNow(3, control))
        assertNoInstallAfterTheEvent("cancelled")
    }

    @Test
    fun givingUpDuringTheLastLookStillCommitsNothing() {
        // The run is given up after the last look asked whether it was: the commit decision itself sees it.
        serve(releaseJson(3))
        val control = RunControl()
        var looks = 0
        onStagedLook = { if (++looks == 2) control.cancel() }
        assertEquals(UpdateOutcome(Kind.BLOCKED, Updater.CANCELLED), updater().updateNow(3, control))
        assertEquals(2, looks)
        onStagedLook = {}
        assertNoInstallAfterTheEvent("cancelled")
    }

    @Test
    fun aCallThatStartsWhileTheInstallEventIsWrittenStopsTheCommit() {
        serve(releaseJson(3))
        onStoredEvent = { callNow = "call_active" }
        assertEquals(UpdateOutcome(Kind.BLOCKED, "call_active"), updater().runScheduled())
        assertNoInstallAfterTheEvent("call_active")
    }

    private fun assertNoInstallAfterTheEvent(reason: String) {
        assertFalse(ops.calls.any { it.startsWith("commit") })
        assertTrue("abandon:77" in ops.calls)
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertNull(stored(Updater.SESSION))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertFalse(ops.files)
        assertEquals(EventKind.UPDATE_FAILED to "3 install_not_started $reason not_counted", events.last())
        // The next run checks again first ("Update now" after a minute), then goes on as usual.
        onStoredEvent = {}
        callNow = null
        ops.commitInstalls = false
        assertEquals(0L, stored(Updater.CHECKED_SINCE_ATTEMPT))
        advance(Updater.MIN_MANUAL_CHECK_GAP_MILLIS)
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), updater().updateNow(3))
    }

    // The session copy takes seconds; the run's conditions are asked again after it.

    @Test
    fun aConditionThatChangesWhileTheSessionIsPreparedStopsAnAutomaticRun() {
        val changes = mapOf<String, (GateInputs) -> GateInputs>(
            "screen_on" to { it.copy(screenOn = true) },
            "maintenance" to { it.copy(maintenance = true) },
            "not_device_owner" to { it.copy(deviceOwner = false) },
            "outside_window" to { it.copy(localMinuteOfDay = 12 * 60) },
            "battery_low" to { it.copy(batteryPercent = Config.UPDATE_BATTERY_MIN_PERCENT - 1) },
        )
        for ((reason, change) in changes) {
            store = FakeStore()
            ops.calls.clear()
            serve(releaseJson(3))
            inputs = okInputs(1L shl 40)
            ops.onPrepare = { inputs = change(inputs!!) }
            assertEquals(reason, UpdateOutcome(Kind.BLOCKED, reason), updater().runScheduled())
            assertFalse(reason, ops.calls.any { it.startsWith("commit") })
            assertTrue(reason, "abandon:77" in ops.calls)
            assertEquals(reason, Updater.IDLE, stored(Updater.PHASE))
            assertEquals(reason, reason, stored(Updater.LAST_BLOCKED))
        }
    }

    @Test
    fun removingDeviceOwnerWhileTheSessionIsPreparedOrTheEventIsWrittenStopsTheCommit() {
        for (manual in listOf(false, true)) {
            for (during in listOf("prepare", "event")) {
                val what = "manual=$manual during=$during"
                store = FakeStore()
                ops.calls.clear()
                serve(releaseJson(3))
                inputs = okInputs(1L shl 40)
                val release = { inputs = inputs!!.copy(releasingDeviceOwner = true) }
                ops.onPrepare = if (during == "prepare") release else ({})
                onStoredEvent = if (during == "event") release else ({})
                val outcome = if (manual) updater().updateNow(3) else updater().runScheduled()
                assertEquals(what, UpdateOutcome(Kind.BLOCKED, Updater.NOT_DEVICE_OWNER), outcome)
                assertFalse(what, ops.calls.any { it.startsWith("commit") })
                assertTrue(what, "abandon:77" in ops.calls)
            }
        }
    }

    @Test
    fun updateNowAsksOnlyItsOwnConditionsAfterTheSessionCopy() {
        // A person holds the phone (screen on, by day), and the staged copy took the free space.
        serve(releaseJson(3).replace("\"size\":1000", "\"size\":${30 * mib}"))
        ops.commitInstalls = false
        inputs = okInputs(140 * mib).copy(screenOn = true, localMinuteOfDay = 12 * 60)
        ops.onPrepare = { inputs = inputs!!.copy(freeBytes = 80 * mib) }
        assertEquals(UpdateOutcome(Kind.COMMITTED, "3"), updater().updateNow(3))
        // Maintenance switched on during the copy stops it as well.
        store = FakeStore()
        ops.calls.clear()
        inputs = okInputs(1L shl 40)
        ops.onPrepare = { inputs = inputs!!.copy(maintenance = true) }
        assertEquals(UpdateOutcome(Kind.BLOCKED, "maintenance"), updater().updateNow(3))
        assertFalse(ops.calls.any { it.startsWith("commit") })
    }

    // An ended probation never comes back, and a clock ahead does not stretch one.

    @Test
    fun aClockFarAheadAtTheInstallDoesNotKeepTheVersionOnTrialAfterARestart() {
        // "Update now" with the phone's clock two years ahead; the server's Date of the check is right.
        val ahead = 730 * day
        ops.serverNow = { now - ahead }
        now += ahead
        serve(releaseJson(3))
        dies { updater().updateNow(3) }
        updater().recover(unlocked = true)
        assertEquals(t0 + UpdateProbation.PERIOD_MILLIS, stored(Updater.PROBATION_UNTIL))
        // The clock is corrected; weeks later the phone restarts. A proven version is not on trial again.
        now = t0 + 30 * day
        clock.boot = 6
        clock.elapsed = 60_000
        assertNull(updater().status().probationCode)
        repeat(3) { probation(3).onCrash() }
        assertNull(stored(Updater.BAD))
    }

    @Test
    fun aProbationWithAStretchedEndEndsByThisBootsUptimeAndStaysOver() {
        // Started with a clock ahead and no server time; the phone restarted before its end was ever recorded.
        store.values.putAll(UpdateProbation.startValues(3, t0 + 365 * day, 1_000, 4, 0))
        ops.installed = 3
        clock.boot = 5
        clock.elapsed = UpdateProbation.PERIOD_MILLIS - 1
        // Within a whole period of this boot it may still be the real probation: crashes count.
        assertEquals(3L, updater().status().probationCode)
        assertEquals(ProbationPeriod.CLOCK_BEHIND, UpdateProbation.period(store, now, clock.elapsed, 5))
        clock.elapsed = UpdateProbation.PERIOD_MILLIS
        assertNull(updater().status().probationCode)
        probation(3).onCrash()
        assertEquals(3L, stored(Updater.PROBATION_DONE))
        assertEquals(0L, stored(Updater.PROBATION_CRASHES))
        // A later short boot with the clock still behind: over for good.
        clock.boot = 6
        clock.elapsed = 60_000
        assertNull(updater().status().probationCode)
        repeat(3) { probation(3).onCrash() }
        assertNull(stored(Updater.BAD))
    }

    @Test
    fun aProbationOverInItsBootIsNotRevivedByAClockResetMonthsLater() {
        serve(releaseJson(3))
        dies { updater().runScheduled() }
        updater().recover(unlocked = true)
        advance(UpdateProbation.PERIOD_MILLIS)
        // The hourly run sees the end and records it; the escape's automatic end still sees the proof of one boot.
        updater().runScheduled()
        assertEquals(3L, stored(Updater.PROBATION_DONE))
        assertEquals(ProbationPeriod.OVER_IN_ONE_BOOT, UpdateProbation.period(store, now, clock.elapsed, 5))
        // Months later the battery runs empty: the phone restarts with its clock at 1970.
        now = 0
        clock.boot = 6
        clock.elapsed = 60_000
        assertNull(updater().status().probationCode)
        repeat(3) { probation(3).onCrash() }
        assertNull(stored(Updater.BAD))
        assertFalse(events.any { it.first == EventKind.UPDATE_BAD_VERSION })
    }

    // On a full disk the files go first, then the phase and the reason in one write.

    @Test
    fun aStopAfterTheVerificationOnAFullDiskLeavesNoPhaseBehind() {
        val prefs = PrefsLikeStore()
        serve(releaseJson(3))
        // The disk is full once the candidate is there, until it is deleted.
        gate = { _, _, downloaded ->
            if (downloaded) {
                prefs.failWrites = true
                "screen_on"
            } else {
                null
            }
        }
        ops.onDelete = { prefs.failWrites = false }
        assertEquals(UpdateOutcome(Kind.BLOCKED, "screen_on"), updater(prefs).runScheduled())
        assertEquals(Updater.IDLE, prefs.disk[Updater.PHASE])
        assertEquals("screen_on", prefs.disk[Updater.LAST_BLOCKED])
        // The next process counts nothing.
        val next = prefs.nextProcess()
        events.clear()
        updater(next).recover(unlocked = true)
        assertNull(next.disk[Updater.ATTEMPT_COUNTS])
        assertFalse(events.any { it.first == EventKind.UPDATE_FAILED })
    }

    @Test
    fun aStopAfterTheInstallEventOnAFullDiskLeavesNoInstallWithoutSession() {
        val prefs = PrefsLikeStore()
        serve(releaseJson(3))
        onStoredEvent = {
            prefs.failWrites = true
            callNow = "call_active"
        }
        ops.onDelete = { prefs.failWrites = false }
        assertEquals(UpdateOutcome(Kind.BLOCKED, "call_active"), updater(prefs).runScheduled())
        assertEquals(Updater.IDLE, prefs.disk[Updater.PHASE])
        assertNull(prefs.disk[Updater.SESSION])
        val next = prefs.nextProcess()
        events.clear()
        updater(next).recover(unlocked = true)
        assertNull(next.disk[Updater.LAST_RESULT])
        assertFalse(events.any { it.first == EventKind.UPDATE_FAILED })
    }

    @Test
    fun aStopWhosePhaseCannotBeWrittenAtAllIsNeverACountedAttempt() {
        // The disk stays full: the phase stays on disk. A new process finds the candidate gone and counts nothing.
        val prefs = PrefsLikeStore()
        serve(releaseJson(3))
        gate = { _, _, downloaded ->
            if (downloaded) {
                prefs.failWrites = true
                "screen_on"
            } else {
                null
            }
        }
        assertEquals(UpdateOutcome(Kind.BLOCKED, "screen_on"), updater(prefs).runScheduled())
        assertEquals(Updater.VERIFYING, prefs.disk[Updater.PHASE])
        assertFalse(ops.files)
        // The last genuine result and error are on disk from before.
        prefs.disk[Updater.LAST_RESULT] = "installed:2"
        prefs.disk[Updater.LAST_ERROR] = "download_io:SocketException"
        val next = prefs.nextProcess()
        events.clear()
        updater(next).recover(unlocked = true)
        assertEquals(Updater.IDLE, next.disk[Updater.PHASE])
        assertEquals(0L, next.disk[Updater.CHECKED_SINCE_ATTEMPT])
        assertNull(next.disk[Updater.ATTEMPT_COUNTS])
        // No failed check is made of it; the result and error stay as they were.
        assertEquals("installed:2", next.disk[Updater.LAST_RESULT])
        assertEquals("download_io:SocketException", next.disk[Updater.LAST_ERROR])
        assertFalse(events.any { it.first == EventKind.UPDATE_FAILED })
        // A verification the process died in leaves the candidate: that one still counts.
        val died = prefs.nextProcess()
        ops.files = true
        updater(died).recover(unlocked = true)
        assertEquals("3:1", died.disk[Updater.ATTEMPT_COUNTS])
        // The same after the install event: the session stays with the phase and ends as no_result, not counted.
        // Space comes back right after the failed phase write (at the stop's event): the session is not removed.
        val installing = PrefsLikeStore()
        store = FakeStore()
        ops.calls.clear()
        gate = null
        onStoredEvent = {
            installing.failWrites = true
            callNow = "call_active"
        }
        onEvent = { if (it == EventKind.UPDATE_FAILED) installing.failWrites = false }
        assertEquals(UpdateOutcome(Kind.BLOCKED, "call_active"), updater(installing).runScheduled())
        assertEquals(Updater.INSTALLING, installing.disk[Updater.PHASE])
        assertEquals(77L, installing.disk[Updater.SESSION])
        val after = installing.nextProcess()
        updater(after).recover(unlocked = true)
        assertEquals("failed:3:no_result", after.disk[Updater.LAST_RESULT])
        assertNull(after.disk[Updater.ATTEMPT_COUNTS])
    }

    // A condition that flaps after the download costs at most one download per check.

    @Test
    fun aRunStoppedAfterItsDownloadDownloadsAgainOnlyAfterTheNextCheck() {
        serve(releaseJson(3))
        ops.commitInstalls = false
        val downloads = { ops.calls.count { it.startsWith("download") } }
        for (reason in listOf("battery_low", "call_recent", Updater.CANCELLED)) {
            store = FakeStore()
            ops.calls.clear()
            events.clear()
            val control = RunControl()
            blockAfterDownload = if (reason == Updater.CANCELLED) null else reason
            ops.onDownload = { if (reason == Updater.CANCELLED) control.cancel() }
            assertEquals(reason, UpdateOutcome(Kind.BLOCKED, reason), updater().runScheduled(control))
            // The run leaves a trace after its download-started entry.
            assertEquals(reason, EventKind.UPDATE_FAILED to "3 install_not_started $reason not_counted", events.last())
            ops.onDownload = {}
            // Every hourly run until the next check: no download, also while the condition comes and goes.
            repeat(6) {
                advance(UpdateBackoff.HOUR - 1)
                assertEquals(reason, Kind.REFUSED, updater().runScheduled().kind)
            }
            assertEquals(reason, 1, downloads())
            blockAfterDownload = null
            advance(UpdateBackoff.JITTER + 6)
            assertEquals(reason, UpdateOutcome(Kind.COMMITTED, "3"), updater().runScheduled())
            assertEquals(reason, 2, downloads())
        }
    }

    // After a reboot with the wall clock behind the install time.

    @Test
    fun aClockBehindAfterARebootKeepsCountingCrashesOfTheNewVersion() {
        store.values[Updater.PROBATION_CODE] = 3L
        store.values[Updater.PROBATION_UNTIL] = t0 + UpdateProbation.PERIOD_MILLIS
        store.values[Updater.PROBATION_CRASHES] = 0L
        store.values[Updater.PROBATION_ELAPSED] = 1_000L
        store.values[Updater.PROBATION_BOOT] = 4L
        // Boot 5, the clock a day behind the install.
        now = t0 - day
        assertEquals(ProbationPeriod.CLOCK_BEHIND, UpdateProbation.period(store, now, clock.elapsed, 5))
        ops.installed = 3
        assertEquals(3L, updater().status().probationCode)
        repeat(3) { probation(3).onCrash() }
        assertEquals("3", stored(Updater.BAD))
        assertEquals(EventKind.UPDATE_BAD_VERSION to "3 crashes=3", events.last())
        // The escape's automatic end still needs a whole period within one boot.
        assertEquals("probation_not_over", EscapeAutoEnd.decide(escapeInputs(ProbationPeriod.CLOCK_BEHIND)))
    }

    private fun escapeInputs(period: ProbationPeriod) = EscapeAutoEndInputs(
        escaped = true,
        escapeVersion = 2,
        installed = 3,
        probationCode = 3,
        probationCrashes = 0,
        bad = emptyList(),
        probationPeriod = period,
        lastAutoEndTo = null,
        crashedVersion = 2,
        settingsReadable = true,
        gate = okInputs(1L shl 40).copy(screenOn = false),
    )

    // A candidate left before the first unlock goes also with updates off.

    @Test
    fun filesLeftWhileLockedGoAlsoWithUpdatesOffOrWithoutDeviceOwner() {
        for (case in listOf("off", "no_owner", "unlock")) {
            store = FakeStore()
            ops.calls.clear()
            ops.files = true
            ops.locked = true
            updater().recover(unlocked = false)
            assertEquals(case, 1L, stored(Updater.FILES_PENDING))
            ops.locked = false
            config = config.copy(channel = if (case == "off") UpdateChannel.OFF else UpdateChannel.STABLE)
            deviceOwner = case != "no_owner"
            when (case) {
                "off" -> assertEquals(Kind.OFF, updater().runScheduled().kind)
                "no_owner" -> assertEquals(Kind.BLOCKED, updater().checkNow().kind)
                else -> updater().cleanPendingFiles()
            }
            assertTrue(case, "delete" in ops.calls)
            assertNull(case, stored(Updater.FILES_PENDING))
            assertFalse(case, ops.files)
            assertFalse(case, ops.calls.any { it.startsWith("fetch") })
        }
    }

    // The escape-end job records the end it sees.

    @Test
    fun anEndSeenByTheEscapeEndJobIsNotRevivedByAClockResetLater() {
        store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 0))
        // No update run (no Wi-Fi), no process start: only the escape's own job looks, a whole period later.
        advance(UpdateProbation.PERIOD_MILLIS)
        val seen = UpdateProbation.snapshot(store, now, clock.elapsed, 5)
        assertEquals(ProbationPeriod.OVER_IN_ONE_BOOT, seen?.period)
        assertEquals(3L, stored(Updater.PROBATION_DONE))
        // The battery runs empty: the phone restarts with its clock at 1970.
        now = 0
        clock.boot = 6
        clock.elapsed = 60_000
        ops.installed = 3
        assertNull(updater().status().probationCode)
        repeat(3) { probation(3).onCrash() }
        assertNull(stored(Updater.BAD))
    }

    @Test
    fun anEndTheEscapeEndJobCannotStoreKeepsTheEscape() {
        // SharedPreferences semantics: a failed commit still changes memory. The store as the escape-end job builds it.
        val raw = dev.eldershell.app.policy.CommitFailingStore()
        val prefs = Updater.guardedStore(raw)
        prefs.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 0))
        advance(UpdateProbation.PERIOD_MILLIS)
        raw.failWrites = true
        assertNull(UpdateProbation.snapshot(prefs, now, clock.elapsed, 5))
        assertNull(raw.values[Updater.PROBATION_DONE])
        assertNull(raw.disk[Updater.PROBATION_DONE])
        // Still rejected at the next look while the disk stays full.
        assertNull(UpdateProbation.snapshot(prefs, now, clock.elapsed, 5))
        raw.failWrites = false
        assertEquals(ProbationPeriod.OVER_IN_ONE_BOOT, UpdateProbation.snapshot(prefs, now, clock.elapsed, 5)?.period)
        assertEquals(3L, raw.disk[Updater.PROBATION_DONE])
    }

    // A start whose boot count could not be read.

    @Test
    fun aStartWithAnUnknownBootEndsAfterAWholePeriodOfUptime() {
        // Registered with the boot count unreadable and the clock far ahead (no server time without a boot count).
        store.values.putAll(UpdateProbation.startValues(3, now + 30 * day, clock.elapsed, null, 0))
        assertEquals(-1L, stored(Updater.PROBATION_BOOT))
        ops.installed = 3
        // The boot count is readable again; the phone runs on.
        advance(UpdateProbation.PERIOD_MILLIS - 1)
        assertTrue(UpdateProbation.running(store, now, clock.elapsed, 5))
        assertTrue(UpdateProbation.running(store, now, clock.elapsed, null))
        // Weeks of uptime: over, also for a crash handler without a boot count; never the escape's proof.
        advance(21 * day)
        for (boot in listOf(5, null)) {
            val period = UpdateProbation.period(store, now, clock.elapsed, boot)
            assertEquals("$boot", ProbationPeriod.OVER_BY_UPTIME, period)
        }
        assertEquals("probation_not_over", EscapeAutoEnd.decide(escapeInputs(ProbationPeriod.OVER_BY_UPTIME)))
        clock.boot = null
        repeat(3) { probation(3).onCrash() }
        assertNull(stored(Updater.BAD))
        assertEquals(3L, stored(Updater.PROBATION_DONE))
        assertFalse(events.any { it.first == EventKind.UPDATE_BAD_VERSION })
    }

    @Test
    fun aRebootAfterAStartWithAnUnknownBootNeverEndsItEarly() {
        store.values.putAll(UpdateProbation.startValues(3, now + 30 * day, 40 * day, null, 0))
        // A reboot: the uptime clock starts again at 0 and stays below the start's, however long it runs.
        clock.elapsed = 39 * day
        now += day
        assertEquals(ProbationPeriod.CLOCK_BEHIND, UpdateProbation.period(store, now, clock.elapsed, 6))
        assertEquals(ProbationPeriod.CLOCK_BEHIND, UpdateProbation.period(store, now, clock.elapsed, null))
        // An unreadable uptime clock (0) ends nothing.
        assertEquals(ProbationPeriod.CLOCK_BEHIND, UpdateProbation.period(store, now, 0, null))
    }

    // Three crashes whose bad mark was not stored are never a passed probation.

    @Test
    fun aBadMarkThatFailedIsStoredBeforeTheEndIsRecorded() {
        val failing = object : dev.eldershell.app.policy.KeyValueStore by store {
            var failBad = true
            override fun putString(key: String, value: String) =
                if (key == Updater.BAD && failBad) false else store.putString(key, value)
        }
        store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 0))
        ops.installed = 3
        val p = UpdateProbation(failing, clock, { now }, { 3L }) { k, m -> events += k to m }
        repeat(3) { p.onCrash() }
        assertEquals(3L, stored(Updater.PROBATION_CRASHES))
        assertNull(stored(Updater.BAD))
        // The log never names a mark that is not there.
        assertFalse(events.any { it.first == EventKind.UPDATE_BAD_VERSION })
        // The period ends; with the store working again the next look marks the version bad and records no end.
        failing.failBad = false
        advance(UpdateProbation.PERIOD_MILLIS)
        updater().runScheduled()
        assertEquals("3", stored(Updater.BAD))
        assertNull(stored(Updater.PROBATION_DONE))
        assertNull(stored(Updater.PROBATION_CODE))
        val marks = events.filter { it.first == EventKind.UPDATE_BAD_VERSION }.map { it.second }
        assertEquals(listOf("3 crashes=3"), marks)
    }

    @Test
    fun theOtherLooksReconcileAFailedBadMarkToo() {
        for (look in listOf("snapshot", "status", "recover")) {
            store = FakeStore()
            events.clear()
            store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 3))
            advance(UpdateProbation.PERIOD_MILLIS)
            ops.installed = 3
            when (look) {
                "snapshot" -> {
                    val seen = UpdateProbation.snapshot(store, now, clock.elapsed, 5) {
                        events += EventKind.UPDATE_BAD_VERSION to it
                    }
                    assertEquals(look, listOf(3L), seen?.bad)
                }
                "status" -> assertEquals(look, listOf(3L), updater().status().badVersions)
                else -> updater().recover(unlocked = true)
            }
            assertEquals(look, "3", stored(Updater.BAD))
            assertNull(look, stored(Updater.PROBATION_DONE))
            assertEquals(look, EventKind.UPDATE_BAD_VERSION to "3 crashes=3", events.single())
        }
        // A mark that fails again records nothing either: no end, no event.
        store = FakeStore()
        events.clear()
        store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 3))
        advance(UpdateProbation.PERIOD_MILLIS)
        store.failWrites = true
        updater().recover(unlocked = true)
        assertNull(stored(Updater.PROBATION_DONE))
        assertTrue(events.none { it.first == EventKind.UPDATE_BAD_VERSION })
    }

    // A verifying phase found before the first unlock waits for the unlock.

    @Test
    fun aVerifyingPhaseFoundBeforeTheFirstUnlockIsResolvedOnceAfterIt() {
        for (case in listOf("stopped", "died_unlock", "died_run")) {
            store = FakeStore()
            ops.calls.clear()
            events.clear()
            store.values.putAll(
                mapOf(
                    Updater.PHASE to Updater.VERIFYING,
                    Updater.TARGET to 3L,
                    Updater.CHECKED_SINCE_ATTEMPT to 1L,
                    Updater.LAST_RESULT to "installed:2",
                ),
            )
            // A stop deleted the candidate; a death during the verification left it.
            ops.files = case != "stopped"
            ops.locked = true
            val u = updater()
            u.recover(unlocked = false)
            assertEquals(case, Updater.VERIFYING, stored(Updater.PHASE))
            assertNull(case, stored(Updater.ATTEMPT_COUNTS))
            assertTrue(case, ops.files == (case != "stopped"))
            // A look while storage is still locked resolves nothing.
            u.cleanPendingFiles()
            assertEquals(case, Updater.VERIFYING, stored(Updater.PHASE))
            assertNull(case, stored(Updater.ATTEMPT_COUNTS))
            ops.locked = false
            if (case == "died_run") {
                config = config.copy(channel = UpdateChannel.OFF)
                assertEquals(case, Kind.OFF, u.runScheduled().kind)
                config = config.copy(channel = UpdateChannel.STABLE)
            } else {
                u.cleanPendingFiles()
            }
            assertEquals(case, Updater.IDLE, stored(Updater.PHASE))
            assertFalse(case, ops.files)
            assertNull(case, stored(Updater.FILES_PENDING))
            assertEquals(case, 0L, stored(Updater.CHECKED_SINCE_ATTEMPT))
            if (case == "stopped") {
                assertNull(case, stored(Updater.ATTEMPT_COUNTS))
                assertEquals(case, "installed:2", stored(Updater.LAST_RESULT))
            } else {
                assertEquals(case, "3:1", stored(Updater.ATTEMPT_COUNTS))
                assertEquals(case, "failed:3:interrupted_verifying", stored(Updater.LAST_RESULT))
            }
            // Counted once: the next unlock, run and check count nothing more.
            u.cleanPendingFiles()
            serve()
            u.runScheduled()
            assertEquals(case, if (case == "stopped") null else "3:1", stored(Updater.ATTEMPT_COUNTS))
        }
    }

    // The admin area's refresh alone records that the trial is over.

    @Test
    fun anEndSeenOnlyByTheAdminRefreshIsNotRevivedByAClockResetLater() {
        store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 0))
        ops.installed = 3
        // No update run (no Wi-Fi), no escape, no process start: only the admin area looks, a whole period later.
        advance(UpdateProbation.PERIOD_MILLIS)
        assertNull(updater().status().probationCode)
        assertEquals(3L, stored(Updater.PROBATION_DONE))
        // The battery runs empty: the phone restarts with its clock behind the install time.
        now = t0 - day
        clock.boot = 6
        clock.elapsed = 60_000
        repeat(3) { probation(3).onCrash() }
        assertNull(stored(Updater.BAD))
    }

    @Test
    fun theAdminRefreshShowsTheTrialOverOnlyWhereItStoredItsEnd() {
        store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 0))
        ops.installed = 3
        // The refresh comes one millisecond before the end, and every look at the uptime clock takes a millisecond.
        val start = clock.elapsed
        var elapsed = start + UpdateProbation.PERIOD_MILLIS - 1
        val ticking = object : dev.eldershell.app.policy.BootClock {
            override fun elapsedRealtime() = elapsed++
            override fun bootCount() = 5
        }
        val first = updater(bootClock = ticking).status()
        assertTrue(first.probationCode == 3L || stored(Updater.PROBATION_DONE) == 3L)
        // The next refresh is past the end: it stores the end and drops the row.
        assertNull(updater(bootClock = ticking).status().probationCode)
        assertEquals(3L, stored(Updater.PROBATION_DONE))
    }

    @Test
    fun afterARebootTheAdminRefreshUsesOneWallClockSampleForTheTrial() {
        // Started in boot 4; now boot 5 with less than 48 hours of uptime, so the wall clock decides.
        store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 4, 0))
        ops.installed = 3
        // The refresh comes one millisecond before the end, and every look at the wall clock takes a millisecond.
        var wall = now + UpdateProbation.PERIOD_MILLIS - 1
        val first = updater(wall = { wall++ }).status()
        assertTrue(first.probationCode == 3L || stored(Updater.PROBATION_DONE) == 3L)
        assertNull(updater(wall = { wall++ }).status().probationCode)
        assertEquals(3L, stored(Updater.PROBATION_DONE))
    }

    @Test
    fun anAdminRefreshWhoseWallClockFailsSkipsOnlyTheTrial() {
        store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 0))
        ops.installed = 3
        advance(UpdateProbation.PERIOD_MILLIS)
        val status = updater(wall = { throw IllegalStateException("no clock") }).status()
        assertNull(status.probationCode)
        assertNull(status.probationUntil)
        assertEquals(3L, status.installed)
        assertNull(stored(Updater.PROBATION_DONE))
        // The next refresh with a clock settles it.
        assertNull(updater().status().probationCode)
        assertEquals(3L, stored(Updater.PROBATION_DONE))
    }

    @Test
    fun anEndTheAdminRefreshCannotStoreIsStoredByTheNextRefreshThatCan() {
        // The documented limit: while writes fail the row goes, but the end is neither in memory nor on disk.
        val raw = dev.eldershell.app.policy.CommitFailingStore()
        raw.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 0))
        ops.installed = 3
        advance(UpdateProbation.PERIOD_MILLIS)
        raw.failWrites = true
        repeat(2) { assertNull(updater(kv = raw).status().probationCode) }
        assertNull(raw.values[Updater.PROBATION_DONE])
        assertNull(raw.disk[Updater.PROBATION_DONE])
        raw.failWrites = false
        assertNull(updater(kv = raw).status().probationCode)
        assertEquals(3L, raw.disk[Updater.PROBATION_DONE])
    }

    // The candidate of a verifying phase left before the first unlock is read once.

    private fun leaveVerifying(present: Boolean, attempts: String? = null): Updater {
        store.values.putAll(
            mapOf(
                Updater.PHASE to Updater.VERIFYING,
                Updater.TARGET to 3L,
                Updater.CHECKED_SINCE_ATTEMPT to 1L,
                Updater.LAST_RESULT to "installed:2",
            ),
        )
        ops.files = present
        ops.locked = true
        val u = updater()
        u.recover(unlocked = false)
        ops.locked = false
        // After the first start's bookkeeping (it drops the counts of an unknown build).
        attempts?.let { store.values[Updater.ATTEMPT_COUNTS] = it }
        return u
    }

    @Test
    fun aDeferredVerificationWhoseCandidateCannotBeToldStaysPending() {
        val u = leaveVerifying(present = true)
        // At the first unlock the lookup behind the answer fails, while deleting works.
        ops.presentAnswers += null
        u.cleanPendingFiles()
        assertTrue(ops.files)
        assertEquals(Updater.VERIFYING, stored(Updater.PHASE))
        assertEquals(1L, stored(Updater.FILES_PENDING))
        // A run meanwhile is busy and resets nothing.
        ops.presentAnswers += null
        assertEquals(Kind.BUSY, u.runScheduled().kind)
        assertTrue(ops.files)
        assertEquals(Updater.VERIFYING, stored(Updater.PHASE))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        // The next look that can tell resolves it: the candidate was there, counted once.
        u.cleanPendingFiles()
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertEquals("3:1", stored(Updater.ATTEMPT_COUNTS))
        assertFalse(ops.files)
        assertNull(stored(Updater.FILES_PENDING))
    }

    @Test
    fun aDeferredVerificationIsClassifiedByOneReadOfItsCandidate() {
        val u = leaveVerifying(present = false)
        // The first read sees it gone; a second one would fail.
        ops.presentAnswers += listOf(false, null)
        ops.presentProbes = 0
        u.cleanPendingFiles()
        assertEquals(1, ops.presentProbes)
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertNull(stored(Updater.ATTEMPT_COUNTS))
        assertEquals("installed:2", stored(Updater.LAST_RESULT))
    }

    // A failure is logged only once it is stored.

    @Test
    fun aDeferredFailureThatCannotBeStoredIsNeitherLoggedNorForgotten() {
        val u = leaveVerifying(present = true, attempts = "3:2")
        events.clear()
        // The unlock deletes the candidate, but the state cannot be written.
        store.failWrites = true
        u.cleanPendingFiles()
        assertFalse(ops.files)
        assertEquals(Updater.VERIFYING, stored(Updater.PHASE))
        assertNull(stored(Updater.GIVEN_UP_VERSIONS))
        assertTrue(events.none { it.first == EventKind.UPDATE_FAILED })
        // Writes work again: the same classification (its candidate is gone now), stored and then logged.
        store.failWrites = false
        u.cleanPendingFiles()
        assertEquals(Updater.IDLE, stored(Updater.PHASE))
        assertEquals("3", stored(Updater.GIVEN_UP_VERSIONS))
        assertEquals(
            listOf(EventKind.UPDATE_FAILED to "3 interrupted_verifying attempt=3/3 given_up"),
            events.toList(),
        )
    }

    // The crash path and the escape never retry a failed bad mark.

    @Test
    fun theCrashPathLeavesAFailedBadMarkToTheUpdaterAndTheEscapeStays() {
        store.values.putAll(UpdateProbation.startValues(3, now, clock.elapsed, 5, 3))
        advance(UpdateProbation.PERIOD_MILLIS)
        ops.installed = 3
        probation(3).onCrash()
        probation(3).onEscape()
        assertNull(stored(Updater.BAD))
        assertNull(stored(Updater.PROBATION_DONE))
        assertEquals(3L, stored(Updater.PROBATION_CRASHES))
        assertTrue(events.none { it.first == EventKind.UPDATE_BAD_VERSION })
        // The stored count keeps the escape: the job's settling cannot store the mark, or its decision sees the count.
        store.failWrites = true
        assertNull(UpdateProbation.snapshot(store, now, clock.elapsed, 5))
        store.failWrites = false
        val inputs = escapeInputs(UpdateProbation.period(store, now, clock.elapsed, 5))
            .copy(probationCrashes = stored(Updater.PROBATION_CRASHES) as Long)
        assertEquals("crashed", EscapeAutoEnd.decide(inputs))
        // The updater thread marks it.
        updater().recover(unlocked = true)
        assertEquals("3", stored(Updater.BAD))
        assertEquals(listOf(EventKind.UPDATE_BAD_VERSION to "3 crashes=3"), events.toList())
    }

    // A start whose uptime could not be read.

    @Test
    fun aStartUptimeThatCouldNotBeReadNeverEndsTheTrialByUptime() {
        for (bootKnown in listOf(true, false)) {
            store = FakeStore()
            events.clear()
            // The phone has been up for longer than a whole period when the update is registered.
            clock.elapsed = 60 * Updater.HOUR
            clock.boot = if (bootKnown) 5 else null
            store.values.putAll(
                mapOf(Updater.PHASE to Updater.INSTALLING, Updater.TARGET to 3L, Updater.SESSION to 77L),
            )
            ops.installed = 3
            var uptimeFails = true
            val broken = object : dev.eldershell.app.policy.BootClock {
                override fun elapsedRealtime(): Long =
                    if (uptimeFails) throw IllegalStateException("clock broken") else clock.elapsed
                override fun bootCount(): Int? = clock.boot
            }
            updater(bootClock = broken).recover(unlocked = true)
            assertEquals("$bootKnown", 3L, stored(Updater.PROBATION_CODE))
            assertEquals("$bootKnown", UpdateProbation.UNKNOWN_ELAPSED, stored(Updater.PROBATION_ELAPSED))
            // Minutes later, every clock readable.
            uptimeFails = false
            clock.boot = 5
            advance(10 * 60_000L)
            assertEquals(
                "$bootKnown",
                ProbationPeriod.RUNNING,
                UpdateProbation.period(store, now, clock.elapsed, clock.boot),
            )
            assertEquals("$bootKnown", 3L, updater().status().probationCode)
            repeat(3) { probation(3).onCrash() }
            assertEquals("$bootKnown", "3", stored(Updater.BAD))
        }
        // The same where the first crash starts the trial (before the install is registered).
        store = FakeStore()
        store.values.putAll(mapOf(Updater.PHASE to Updater.INSTALLING, Updater.TARGET to 3L))
        val broken = object : dev.eldershell.app.policy.BootClock {
            override fun elapsedRealtime(): Long = throw IllegalStateException("clock broken")
            override fun bootCount(): Int? = 5
        }
        UpdateProbation(store, broken, { now }, { 3L }) { k, m -> events += k to m }.onCrash()
        assertEquals(1L, stored(Updater.PROBATION_CRASHES))
        assertEquals(UpdateProbation.UNKNOWN_ELAPSED, stored(Updater.PROBATION_ELAPSED))
    }
}

/**
 * Like Android's SharedPreferences: a write whose commit fails ([failWrites]) still changes what this process reads,
 * and a read with another type drops the value (as `DeviceProtectedStore` does); [disk] holds what the next process
 * would read.
 */
private class PrefsLikeStore : dev.eldershell.app.policy.KeyValueStore {
    val values = mutableMapOf<String, Any>()
    val disk = mutableMapOf<String, Any>()
    var failWrites = false

    /** Every phase that reached the disk, in order. */
    val diskPhases = mutableListOf<Any?>()

    /** What the next process reads: this [disk], in memory and on disk (a value it never writes stays there). */
    fun nextProcess() = PrefsLikeStore().also {
        it.values.putAll(disk)
        it.disk.putAll(disk)
    }

    override fun getLong(key: String): Long? = read(key)
    override fun getString(key: String): String? = read(key)
    override fun putLong(key: String, value: Long) = commit { values[key] = value }
    override fun putString(key: String, value: String) = commit { values[key] = value }
    override fun putAll(values: Map<String, Any>) = commit { this.values.putAll(values) }
    override fun remove(vararg keys: String) = commit { keys.forEach { values.remove(it) } }

    private inline fun <reified T> read(key: String): T? {
        val v = values[key] ?: return null
        if (v is T) return v
        remove(key)
        return null
    }

    private fun commit(change: () -> Unit): Boolean {
        change()
        if (failWrites) return false
        disk.clear()
        disk.putAll(values)
        diskPhases += disk[Updater.PHASE]
        return true
    }
}
