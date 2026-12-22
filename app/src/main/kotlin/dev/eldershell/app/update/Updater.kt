package dev.eldershell.app.update

import android.content.pm.PackageInstaller
import dev.eldershell.app.Config
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.net.JsonException
import dev.eldershell.app.policy.BootClock
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.RestoringStore
import dev.eldershell.app.policy.SafeClock
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.policy.lockForEscape
import dev.eldershell.app.policy.logWarning
import dev.eldershell.app.work.RunControl
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The side effects the [Updater] needs. Every method may throw; the updater turns that into a recorded failure.
 * Files are the one candidate APK in app-private, credential-encrypted storage.
 */
interface UpdateOps {
    fun installedVersionCode(): Long

    /**
     * The requests. [meteredAllowed]: the admin allowed this one run over a metered network; without it, while "Only
     * over Wi-Fi" holds, every connection stays on the unmetered network (`net.SystemNetwork.route`), and a request
     * its rule stops fails with [UpdateHttp.NETWORK_STOPPED] plus the reason.
     */
    fun fetch(etag: String?, meteredAllowed: Boolean): UpdateHttp.ListResult
    fun download(release: Release, meteredAllowed: Boolean, cancelled: () -> Boolean): UpdateHttp.DownloadResult
    fun fetchChecksum(asset: ReleaseAsset, meteredAllowed: Boolean): UpdateHttp.SmallResult

    /** Null if the downloaded candidate may replace this app, else the reason id. */
    fun verify(expectedVersionCode: Long): String?
    fun prepareSession(): Int
    fun commitSession(sessionId: Int)
    fun sessionActive(sessionId: Int): Boolean
    fun abandonSession(sessionId: Int)

    /** The ids of every install session this app owns (committed or not). */
    fun ownSessions(): List<Int>

    /** Deletes the candidate and partial downloads; false if storage is locked (before the first unlock). */
    fun deleteFiles(): Boolean

    /** Whether the downloaded candidate is on disk; null if that cannot be told (storage locked). */
    fun candidatePresent(): Boolean? = null
}

/** Per-device settings and build facts the updater reads at every step. */
data class UpdateConfig(
    /** False without a repository in this build: no check, no install. */
    val configured: Boolean,
    val channel: UpdateChannel,
    val delayDays: Int,
    /** The repository (`owner/name`) the releases come from; a change starts the version bookkeeping afresh. */
    val repository: String = "",
)

/** What a run did; [reason] is an id for the admin area and the logs. */
data class UpdateOutcome(val kind: Kind, val reason: String = "") {
    enum class Kind { OFF, BUSY, CHECK_FAILED, NOTHING, WAITING, BLOCKED, REFUSED, FAILED, COMMITTED }
}

/** Everything the admin area shows; read-only snapshot of the stored state. */
data class UpdateStatus(
    val configured: Boolean,
    val channel: UpdateChannel,
    val delayDays: Int,
    val lastCheckAt: Long?,
    val lastCheckResult: String?,
    val nextCheckAt: Long?,
    val install: Release?,
    val waiting: Release?,
    val waitingUntil: Long?,
    val phase: String,
    val phaseCode: Long?,
    val lastResult: String?,
    val lastResultAt: Long?,
    val lastError: String?,
    val lastErrorAt: Long?,
    val lastBlocked: String?,
    val badVersions: List<Long>,
    /**
     * Versions above the installed one given up after [Updater.MAX_ATTEMPTS] failures of their own or
     * [Updater.MAX_GENERIC_FAILURES] generic install failures; ascending.
     */
    val givenUp: List<Long>,
    /** The version on trial; only ever the installed one. */
    val probationCode: Long?,
    /**
     * The stored end of the trial, by the wall clock of its start (the server's where there was one): off by as much
     * as the device clock was wrong then (also while the trial is measured by the uptime clock).
     */
    val probationUntil: Long?,
    /** The installed versionCode (0 if unreadable). */
    val installed: Long,
    /** A release list from a successful check is stored (none after a new version or repository until one). */
    val releasesKnown: Boolean,
    /** This app is Device Owner: without it nothing is checked, downloaded or installed. Null: the check failed. */
    val deviceOwner: Boolean?,
    /** A given-up version "Update now" may try again by hand, while nothing else is to install ([install] null). */
    val retry: Release? = null,
) {
    /** The installed version itself is marked faulty: a deviation until a newer version replaces it. */
    val installedFaulty: Boolean get() = installed in badVersions

    /** Faulty versions that are no longer installed: history, never installed again. */
    val earlierFaulty: List<Long> get() = badVersions.filter { it != installed }
}

/**
 * The update state machine. Persisted phases: `idle` -> `downloading` -> `verifying` -> `installing` -> `idle`.
 * Each phase is stored before its work starts, so a process that dies anywhere is resolved by [recover] at the next
 * start: an interrupted download or verification is a failed attempt (a verification whose candidate is gone was a
 * stop, not counted; before the first unlock it is resolved at the first unlock, run or check); a pending install is a
 * success if the installed versionCode reached the target, else it waits for its session (at most
 * [INSTALL_TIMEOUT_MILLIS]) and then fails. After any failed attempt, and after a run stopped once its APK download
 * began, nothing is tried again before a new successful check (at most one download per check). Limit: the next check
 * is due only at its normal time (hours later), so a phone with a narrow nightly window of Wi-Fi and install
 * conditions gets about one download attempt per night while something keeps stopping it.
 * Only failures of the candidate itself count as attempts ([countsAsAttempt]); a version whose own failures reach
 * [MAX_ATTEMPTS] is given up (that version only; see [GIVEN_UP_VERSIONS]). The installer's generic error is counted
 * apart ([isGenericInstallFailure]) and gives a version up after [MAX_GENERIC_FAILURES].
 *
 * Not thread-safe: one thread only (`UpdateWork`), except [status] (the admin area's refresh), whose only writes are
 * the probation's, under the probation lock. Never throws: every failure ends in a stored, visible state.
 * Event and error texts are ids and exception class names only.
 */
class Updater(
    store: KeyValueStore,
    clock: BootClock,
    private val wallClock: () -> Long,
    private val ops: UpdateOps,
    private val config: () -> UpdateConfig,
    /**
     * Null if an install may start now (with [manual] overrides), else the blocking reason id; see UpdateGate.
     * [downloaded]: the candidate of [size] bytes is already on disk (its space is taken).
     */
    private val blocker: (manual: Boolean, size: Long, downloaded: Boolean) -> String?,
    private val event: (EventKind, String) -> Unit,
    private val random: () -> Double = { Math.random() },
    /** The call rule alone (`UpdateGate.callProblem`), asked once more right before the commit. */
    private val callBlocker: () -> String? = { null },
    /** Shared with [UpdateProbation]: the crash handler and this updater never write the probation at once. */
    private val probationLock: Lock = UpdateProbation.LOCK,
    /**
     * The network rule (`net.NetworkUse`: only an unmetered network while the setting is on), asked right before
     * every request (the release list, the checksum file, the APK): null if the request may start, else the reason
     * id. [meteredAllowed]: the admin confirmed this one "Check now" or "Update now" over a metered network. The
     * requests themselves stay on that unmetered network ([UpdateOps]: pinned, stopped at once when it is lost or
     * metered); during the download the rule is also asked every [NETWORK_LOOK_MILLIS] as a backstop. A run it holds
     * back, or a request that failed while it held the run back, is blocked: no check is recorded, no attempt
     * counted, the back-off stays as it was (a run stopped during the APK download waits for the next check, see
     * `stop`).
     */
    private val network: (meteredAllowed: Boolean) -> String? = { null },
    /**
     * Whether this app is Device Owner (false also when it cannot be told). Without it nothing can be installed, so
     * no check, no download and no data use either: every run and check is held back with `not_device_owner`.
     */
    private val deviceOwner: () -> Boolean = { true },
    /**
     * Like [event], but the entry is on disk when this returns (briefly bounded, never throwing): for the last event
     * before the install session is committed, which may end this process at once (self-update).
     */
    private val storedEvent: (EventKind, String) -> Unit = event,
    /**
     * [blocker] once the APK is staged in the install session, right before the commit: the same conditions without
     * the storage rule (the staged copy itself took the space). Null if the commit may go ahead.
     */
    private val stagedBlocker: (manual: Boolean) -> String? = { manual -> blocker(manual, 0L, true) },
) {
    private val store = guardedStore(store)
    private val clock = SafeClock(clock)

    /** Resolves what a previous process left; at every process start, before anything else. */
    fun recover(unlocked: Boolean) = guard("recover") {
        forgetOnNewIdentity()
        // State of earlier builds that must not count: a give-up mark from an unverified file name, a single slot.
        if (string(LEGACY_GIVEN_UP) != null || long(LEGACY_GIVEN_UP) != null || long(LEGACY_ATTEMPTS) != null) {
            store.remove(LEGACY_GIVEN_UP, LEGACY_ATTEMPTS_CODE, LEGACY_ATTEMPTS)
        }
        settleProbation()
        when (val phase = string(PHASE) ?: IDLE) {
            IDLE -> filesAfterRecover(unlocked)
            DOWNLOADING, VERIFYING -> if (phase == VERIFYING && !unlocked) {
                // Before the first unlock the candidate cannot be seen: left for the first unlock, run or check
                // ([cleanPendingFiles]), which resolves it before the files go.
                verifyingLeft = LEFT_UNSEEN
                filesAfterRecover(unlocked = false)
            } else {
                resolveInterrupted(phase, unlocked)
            }
            INSTALLING -> resolveInstall(unlocked)
            else -> {
                store.putString(PHASE, IDLE)
                filesAfterRecover(unlocked)
            }
        }
        abandonOrphanSessions()
    }

    /**
     * A process that died between creating a session and storing it (or before abandoning one) leaves a session
     * with a 64 MiB copy behind; every own session but the stored one of a pending install is abandoned. On its own,
     * so a failure here never affects the phase.
     */
    private fun abandonOrphanSessions() {
        try {
            val keep = if (string(PHASE) == INSTALLING) long(SESSION)?.toInt() else null
            for (id in ops.ownSessions()) {
                if (id != keep) ops.abandonSession(id)
            }
        } catch (t: Throwable) {
            recordError("orphans:${t.javaClass.simpleName}")
        }
    }

    /**
     * A download or verification phase a dead process left. A verification the process died in left its candidate
     * behind (the verifier itself may have been killed by it): a counted failure. Without the candidate the run was
     * stopped after its verification and only the write back to idle was lost (a full disk, or killed right after
     * deleting): back to idle without a failure, the last result and error stay, and like after any stop a new check
     * first. A candidate that cannot be seen (storage locked) counts. [present]: the candidate as read once (by the
     * caller, or here); null if that cannot be told. True if the phase is back to idle on disk.
     */
    private fun resolveInterrupted(
        phase: String,
        unlocked: Boolean,
        present: Boolean? = if (phase == VERIFYING && unlocked) candidatePresent() else null,
    ): Boolean {
        val stopped = phase == VERIFYING && unlocked && present == false
        filesAfterRecover(unlocked)
        if (!stopped) return fail(long(TARGET) ?: 0, "interrupted_$phase")
        val idle = store.putAll(mapOf(PHASE to IDLE, CHECKED_SINCE_ATTEMPT to 0L))
        if (idle) logWarning("update: stopped verification resolved, not counted")
        return idle
    }

    /**
     * A verifying phase [recover] found before the first unlock, resolved by [cleanPendingFiles]: null if there is
     * none; [LEFT_UNSEEN] until its candidate could be seen; then whether it was there ([LEFT_PRESENT],
     * [LEFT_GONE]), kept until the phase is back to idle on disk, so a retry after a failed write classifies it the
     * same way (its candidate is deleted by then).
     */
    private var verifyingLeft: Int? = null

    /** Whether the downloaded candidate is on disk; null if that cannot be told. */
    private fun candidatePresent(): Boolean? = try {
        ops.candidatePresent()
    } catch (t: Throwable) {
        null
    }

    /**
     * Records the end of the installed version's probation once it is seen ([UpdateProbation.recordEnd]): at every
     * process start, run and check. Never throws.
     */
    private fun settleProbation() {
        try {
            val boot = clock.bootCount()
            settleProbation(wallClock(), clock.elapsedRealtime(), boot)
        } catch (t: Throwable) {
            logWarning("update: probation end not recorded (${t.javaClass.simpleName})")
        }
    }

    /** [settleProbation] at the given clock sample. Never throws. */
    private fun settleProbation(wall: Long, elapsed: Long, boot: Int?) {
        try {
            probationLock.withLock { UpdateProbation.recordEnd(store, wall, elapsed, boot) }
                ?.let { event(EventKind.UPDATE_BAD_VERSION, it) }
        } catch (t: Throwable) {
            logWarning("update: probation end not recorded (${t.javaClass.simpleName})")
        }
    }

    /** The status of an own session ([PackageInstaller] status codes). */
    fun onInstallStatus(sessionId: Int, status: Int, unlocked: Boolean) = guard("status") {
        if (string(PHASE) != INSTALLING || long(SESSION) != sessionId.toLong()) return@guard
        val code = long(TARGET) ?: 0
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> resolveInstall(unlocked)
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Only possible without Device Owner; the app never shows the system prompt.
                ops.abandonSession(sessionId)
                filesAfterRecover(unlocked)
                fail(code, "user_action")
            }
            STATUS_MISSING -> {
                filesAfterRecover(unlocked)
                fail(code, "install_status_missing")
            }
            else -> {
                filesAfterRecover(unlocked)
                fail(code, "install_status_$status")
            }
        }
    }

    /** The scheduled run: a check if one is due, then an install if one may start (all conditions). */
    fun runScheduled(control: RunControl = RunControl()): UpdateOutcome =
        run(manual = false, forceCheck = false, expected = null, control = control, meteredAllowed = false)

    /**
     * "Check now" in the admin area: a check unless a rate limit or the last check (under a minute) forbids it.
     * [meteredAllowed]: the admin confirmed this one check over a metered network (see [network]); never stored. A
     * check the network holds back is [UpdateOutcome.Kind.BLOCKED] and leaves no trace in the stored state: it was
     * no install try.
     */
    fun checkNow(meteredAllowed: Boolean = false): UpdateOutcome = runOrError("check") {
        cleanPendingFiles()
        settleProbation()
        val cfg = config()
        if (!cfg.configured || cfg.channel == UpdateChannel.OFF) return@runOrError UpdateOutcome(UpdateOutcome.Kind.OFF)
        if (!deviceOwner()) return@runOrError UpdateOutcome(UpdateOutcome.Kind.BLOCKED, NOT_DEVICE_OWNER)
        forgetOnNewIdentity()
        resolveStaleInstall()
        resolveStalePhase()
        if (string(PHASE) != IDLE && string(PHASE) != null) return@runOrError UpdateOutcome(UpdateOutcome.Kind.BUSY)
        network(meteredAllowed)?.let { return@runOrError UpdateOutcome(UpdateOutcome.Kind.BLOCKED, it) }
        politeCheckRefusal()?.let { return@runOrError UpdateOutcome(UpdateOutcome.Kind.CHECK_FAILED, it) }
        check(cfg, RunControl(), meteredAllowed) ?: selectionOutcome(cfg)
    }

    /**
     * "Update now" for the release with [expectedCode] the admin confirmed: the conditions without time window,
     * screen and boot delay (never the call, maintenance and the others). A fresh check first if
     * the last one is older than [MANUAL_CHECK_MAX_AGE_MILLIS] or from another boot. [meteredAllowed]: the admin
     * confirmed that this one run may use a metered network (see [network]); never stored.
     */
    fun updateNow(
        expectedCode: Long,
        control: RunControl = RunControl(),
        meteredAllowed: Boolean = false,
    ): UpdateOutcome = run(
        manual = true,
        forceCheck = true,
        expected = expectedCode,
        control = control,
        meteredAllowed = meteredAllowed,
    )

    /**
     * [control]: the caller may give up (the job was stopped, the admin left "Update now"). Asked before the check,
     * before and during the download, after the verification, after the session preparation and after the
     * install-started event; the commit itself runs only if the run was not given up, decided atomically with giving
     * up ([RunControl.proceed]). A run given up before that decision installs nothing and counts no attempt; once the
     * commit was decided, giving up neither stops nor waits for the commit call (the one window left).
     */
    private fun run(
        manual: Boolean,
        forceCheck: Boolean,
        expected: Long?,
        control: RunControl,
        meteredAllowed: Boolean,
    ): UpdateOutcome = runOrError("run") {
        val cancelled = control::isCancelled
        // Before the returns below: a candidate left while storage was locked goes also with updates off.
        cleanPendingFiles()
        settleProbation()
        val cfg = config()
        if (!cfg.configured ||
            cfg.channel == UpdateChannel.OFF
        ) {
            return@runOrError UpdateOutcome(UpdateOutcome.Kind.OFF)
        }
        // Before anything that uses the network: without Device Owner nothing could be installed. Not stored as the
        // last try's reason: no install was held back, and the admin area says so in its own row.
        if (!deviceOwner()) return@runOrError UpdateOutcome(UpdateOutcome.Kind.BLOCKED, NOT_DEVICE_OWNER)
        forgetOnNewIdentity()
        resolveStaleInstall()
        resolveStalePhase()
        if ((string(PHASE) ?: IDLE) != IDLE) return@runOrError UpdateOutcome(UpdateOutcome.Kind.BUSY)
        val now = wallClock()
        val due = if (forceCheck) {
            // Also after a failed attempt (it needs a new check) and after a failed check (its list may be stale).
            val last = long(LAST_CHECK_AT)
            // Also when no release list is stored (dropped for a new version or repository).
            last == null || now - last !in 0..MANUAL_CHECK_MAX_AGE_MILLIS || !serverTimeFromThisBoot() ||
                long(CHECKED_SINCE_ATTEMPT) == 0L || !lastCheckSucceeded() || string(RELEASES) == null
        } else {
            // After a reboot one check at once (the server time is per boot), unless the last one failed: then its
            // back-off (errors, rate limit) holds. A server without a Date header gets no further early checks.
            UpdateBackoff.isDue(now, long(NEXT_CHECK_AT)) || (lastCheckSucceeded() && !checkedThisBoot())
        }
        if (cancelled()) return@runOrError blocked(CANCELLED)
        if (due) {
            // Before the request: a check held back by the network rule is no check (nothing recorded).
            network(meteredAllowed)?.let { return@runOrError blocked(it) }
            val refusal = if (forceCheck) politeCheckRefusal() else null
            if (refusal != null) return@runOrError UpdateOutcome(UpdateOutcome.Kind.CHECK_FAILED, refusal)
            check(cfg, control, meteredAllowed)?.let {
                return@runOrError if (it.kind == UpdateOutcome.Kind.BLOCKED) blocked(it.reason) else it
            }
        }
        val selection = select(cfg)
        // "Update now" may also try a version given up automatically, when nothing else is to install (never a faulty
        // one); see [retryCandidate].
        val release = selection.install ?: (if (manual) retryCandidate(cfg) else null)
            ?: return@runOrError selectionOutcome(cfg)
        if (expected != null && release.versionCode.toLong() != expected) {
            return@runOrError UpdateOutcome(UpdateOutcome.Kind.REFUSED, "changed")
        }
        attempt(release, manual, control, meteredAllowed)
    }

    /**
     * A version installed since the bookkeeping was written (by this updater or any other way), or another configured
     * repository: given-up versions and attempt counts were judged by the old build (its verifier, its repository
     * rule) and are dropped, and so are the release list and its ETag of the old repository. A check is due at once
     * unless the last one failed (its back-off holds). The first run with no identity stored only records it.
     */
    private fun forgetOnNewIdentity() {
        val installed = ops.installedVersionCode()
        val identity = "$installed@${config().repository}"
        val stored = string(STATE_IDENTITY)
        if (stored == identity) return
        // Also without a stored identity: a build before this record may have left bookkeeping of its own.
        // Never the safety state (BAD, CRASHED_VERSION, the probation of the installed version).
        store.remove(GIVEN_UP_VERSIONS, ATTEMPT_COUNTS, GENERIC_FAILURE_COUNTS, RELEASES, ETAG)
        // A probation of another version (one replaced another way, e.g. `adb install -r`) protects nothing any more.
        // Under the probation lock, only for its read and write (the version was read before): the crash handler
        // waits for it only briefly and writes only the installed version's probation.
        probationLock.withLock {
            val trial = long(PROBATION_CODE)
            if (trial != null && trial != installed) store.remove(*UpdateProbation.KEYS)
        }
        if (lastCheckSucceeded()) store.remove(NEXT_CHECK_AT)
        store.putString(STATE_IDENTITY, identity)
    }

    private fun checkedThisBoot(): Boolean {
        val boot = clock.bootCount() ?: return true
        return long(LAST_CHECK_BOOT) == boot.toLong()
    }

    private fun lastCheckSucceeded(): Boolean {
        val last = string(LAST_CHECK_RESULT) ?: return true
        return last != RATE_LIMITED && !last.startsWith("error:")
    }

    /**
     * An install whose status never arrived while this process kept running: resolved like at a process start (done
     * if the version is installed, else failed once the session is gone or [INSTALL_TIMEOUT_MILLIS] passed).
     */
    private fun resolveStaleInstall() {
        // This process runs the job or the admin area: storage is unlocked (deleteFiles checks it once more).
        if (string(PHASE) == INSTALLING) resolveInstall(unlocked = true)
    }

    /**
     * A download or verification phase seen at the start of a step is stale: this updater runs on one thread and
     * resolves every phase of a step before the step ends, and [recover] resolves those of a dead process. It is left
     * only by a write back to idle that failed (a full disk; [RestoringStore] keeps the phase then): back to idle, no
     * attempt counted, the candidate deleted, and like after any failure a new check first. If that write fails as
     * well, the step is busy and the next one tries again.
     */
    private fun resolveStalePhase() {
        // A verifying phase left before the first unlock waits for its own resolution ([cleanPendingFiles]).
        if (verifyingLeft != null) return
        val phase = string(PHASE)
        if (phase != DOWNLOADING && phase != VERIFYING) return
        cleanFiles()
        if (store.putAll(mapOf(PHASE to IDLE, CHECKED_SINCE_ATTEMPT to 0L))) {
            logWarning("update: stale phase $phase reset")
        }
    }

    /**
     * Deletes a candidate a process left while storage was locked ([FILES_PENDING]), once storage is unlocked: at the
     * user's first unlock (`UpdateWork.onUserUnlocked`) and at the start of every run and check. Before that, a
     * verifying phase [recover] found while storage was locked is resolved, once, as soon as the candidate can be seen
     * (`resolveInterrupted`: counted only if it is still there). While the candidate cannot be seen, the phase, its
     * files and [FILES_PENDING] stay and every run or check is busy; the first look that can see it (the unlock, a
     * run, a check) resolves it, and a process start that finds storage unlocked resolves it in [recover] (an unseen
     * candidate counts there). A resolution whose write fails stays pending with its first answer until a write
     * works. Limit: an unlock that cannot see the candidate leaves this pending and schedules no look of its own; a
     * later run of the update job, a check or "Update now" in the admin area, or a process start with storage unlocked
     * resolves it (with "Only over Wi-Fi" on, a new scheduled run starts only on an unmetered network). Never throws.
     */
    fun cleanPendingFiles() = guard("files") {
        // First a verifying phase left before the first unlock, while its candidate is still there to be seen; its
        // candidate read once, and resolved once it could be seen (storage unlocked).
        verifyingLeft?.let { left ->
            val present = when (left) {
                LEFT_PRESENT -> true
                LEFT_GONE -> false
                else -> candidatePresent() ?: return@guard
            }
            verifyingLeft = if (present) LEFT_PRESENT else LEFT_GONE
            if (string(PHASE) != VERIFYING || resolveInterrupted(VERIFYING, unlocked = true, present)) {
                verifyingLeft = null
            }
        }
        if (long(FILES_PENDING) != null) cleanFiles()
    }

    /** A manual check is refused while a rate limit lasts and within a minute of the last check. */
    private fun politeCheckRefusal(): String? {
        val now = wallClock()
        val next = long(NEXT_CHECK_AT)
        if (string(LAST_CHECK_RESULT) == RATE_LIMITED && next != null && !UpdateBackoff.isDue(now, next)) {
            return RATE_LIMITED
        }
        val last = long(LAST_CHECK_AT)
        if (last != null && now - last in 0 until MIN_MANUAL_CHECK_GAP_MILLIS) return "too_soon"
        return null
    }

    /**
     * Fetches and stores the release list; null on success, else the failed outcome. A fetch that failed because the
     * run was given up or the network rule stopped it (or holds it back now) is no check: an unstored
     * [UpdateOutcome.Kind.BLOCKED] (the caller decides whether to keep it as `last_blocked`), with no error level, no
     * back-off and no check time recorded.
     */
    private fun check(cfg: UpdateConfig, control: RunControl, meteredAllowed: Boolean): UpdateOutcome? {
        val now = wallClock()
        val level = (long(FAIL_LEVEL) ?: 0).toInt()
        val result = try {
            ops.fetch(string(ETAG), meteredAllowed)
        } catch (t: Throwable) {
            UpdateHttp.ListResult.Failed("io:${t.javaClass.simpleName}")
        }
        val values = mutableMapOf<String, Any>(LAST_CHECK_AT to now)
        val outcome: String
        when (result) {
            is UpdateHttp.ListResult.Ok -> {
                val parsed = try {
                    ReleaseJson.parse(result.body)
                } catch (e: JsonException) {
                    // A list cut short because the network went away (its route stopped) is no failed check.
                    notAFailure("", control, meteredAllowed)?.let {
                        return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, it)
                    }
                    return checkFailed(values, now, level, "parse_error:${e.javaClass.simpleName}")
                }
                values[RELEASES] = ReleaseListCodec.encode(parsed.releases)
                if (result.etag != null) values[ETAG] = result.etag else store.remove(ETAG)
                outcome = if (parsed.skipped.isEmpty()) OK else "$OK skipped=${parsed.skipped}"
                result.dateMillis?.let { serverTime(values, it) }
            }
            is UpdateHttp.ListResult.NotModified -> {
                outcome = NOT_MODIFIED
                result.dateMillis?.let { serverTime(values, it) }
            }
            is UpdateHttp.ListResult.RateLimited -> {
                values[LAST_CHECK_RESULT] = RATE_LIMITED
                values[NEXT_CHECK_AT] = UpdateBackoff.afterRateLimit(now, result.retryAfterMillis, level)
                values[FAIL_LEVEL] = (level + 1).toLong()
                store.putAll(values)
                logCheck(RATE_LIMITED)
                return UpdateOutcome(UpdateOutcome.Kind.CHECK_FAILED, RATE_LIMITED)
            }
            is UpdateHttp.ListResult.Failed -> {
                notAFailure(result.reason, control, meteredAllowed)?.let {
                    return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, it)
                }
                return checkFailed(values, now, level, result.reason)
            }
        }
        values[LAST_CHECK_RESULT] = outcome
        values[NEXT_CHECK_AT] = UpdateBackoff.afterSuccess(now, random())
        values[FAIL_LEVEL] = 0L
        values[CHECKED_SINCE_ATTEMPT] = 1L
        values[LAST_CHECK_BOOT] = (clock.bootCount() ?: -1).toLong()
        store.putAll(values)
        val selection = select(cfg)
        logCheck(
            "$outcome available=${selection.install?.versionCode ?: "none"} " +
                "waiting=${selection.waiting?.versionCode ?: "none"}",
        )
        return null
    }

    private fun checkFailed(values: MutableMap<String, Any>, now: Long, level: Int, reason: String): UpdateOutcome {
        values[LAST_CHECK_RESULT] = "error:$reason"
        values[NEXT_CHECK_AT] = UpdateBackoff.afterError(now, level, random())
        values[FAIL_LEVEL] = (level + 1).toLong()
        store.putAll(values)
        logCheck("error:$reason")
        return UpdateOutcome(UpdateOutcome.Kind.CHECK_FAILED, reason)
    }

    private fun serverTime(values: MutableMap<String, Any>, date: Long) {
        values[SERVER_DATE] = date
        values[SERVER_ELAPSED] = clock.elapsedRealtime()
        values[SERVER_BOOT] = (clock.bootCount() ?: -1).toLong()
    }

    /** Only an outcome different from the last logged one is logged: a quiet check every 6 h must not flood the log. */
    private fun logCheck(message: String) {
        if (string(LAST_CHECK_LOGGED) == message) return
        store.putString(LAST_CHECK_LOGGED, message)
        event(EventKind.UPDATE_CHECKED, message)
    }

    private fun serverTime(): TrustedTime.ServerTime? {
        val date = long(SERVER_DATE) ?: return null
        val elapsed = long(SERVER_ELAPSED) ?: return null
        val boot = long(SERVER_BOOT) ?: return null
        return TrustedTime.ServerTime(date, elapsed, boot.toInt())
    }

    private fun serverTimeFromThisBoot(): Boolean {
        val boot = clock.bootCount() ?: return false
        return serverTime()?.boot == boot
    }

    /** [withGivenUp]: given-up versions may be selected too (faulty ones never). */
    private fun select(cfg: UpdateConfig, withGivenUp: Boolean = false): ReleaseSelection.Result =
        ReleaseSelection.select(
            releases = ReleaseListCodec.decode(string(RELEASES)),
            channel = cfg.channel,
            installedCode = ops.installedVersionCode(),
            excluded = (badVersions() + if (withGivenUp) emptyList() else givenUp()).map { it.toInt() }.toSet(),
            delayDays = cfg.delayDays,
            trustedNow = TrustedTime.now(wallClock(), serverTime(), clock.elapsedRealtime(), clock.bootCount()),
        )

    /**
     * The given-up version "Update now" may try again by hand while nothing else is to install: the one the selection
     * would take if no version were given up (never a faulty one, and only one the channel and waiting time allow).
     */
    private fun retryCandidate(cfg: UpdateConfig): Release? =
        select(cfg, withGivenUp = true).install?.takeIf { it.versionCode.toLong() in givenUp() }

    private fun selectionOutcome(cfg: UpdateConfig): UpdateOutcome {
        val s = select(cfg)
        return when {
            s.install != null -> UpdateOutcome(UpdateOutcome.Kind.WAITING, "available_${s.install.versionCode}")
            s.waiting != null -> UpdateOutcome(UpdateOutcome.Kind.WAITING, "delay_${s.waiting.versionCode}")
            else -> UpdateOutcome(UpdateOutcome.Kind.NOTHING)
        }
    }

    private fun attempt(
        release: Release,
        manual: Boolean,
        control: RunControl,
        meteredAllowed: Boolean,
    ): UpdateOutcome {
        val cancelled = control::isCancelled
        val code = release.versionCode.toLong()
        // Only "Update now" retries a given-up version (the admin chose it); the scheduled run never.
        if (!manual && code in givenUp()) return UpdateOutcome(UpdateOutcome.Kind.REFUSED, "given_up")
        // The back-off after any failure: a new successful check first.
        if (long(CHECKED_SINCE_ATTEMPT) == 0L) return UpdateOutcome(UpdateOutcome.Kind.REFUSED, "needs_check")
        if (!manual &&
            !TrustedTime.deviceClockTrusted(wallClock(), serverTime(), clock.elapsedRealtime(), clock.bootCount())
        ) {
            // The night window is read from the device clock; it must agree with the server's.
            return blocked("clock_untrusted")
        }
        blocker(manual, release.apk.size, false)?.let { return blocked(it) }
        if (cancelled()) return blocked(CANCELLED)
        // After the install conditions: this reason then means the run waits only for the network.
        network(meteredAllowed)?.let { return blocked(it) }
        if (!enter(DOWNLOADING, code)) return UpdateOutcome(UpdateOutcome.Kind.FAILED, "state_not_written")
        event(EventKind.UPDATE_DOWNLOAD_STARTED, "$code ${release.tag}${if (manual) " manual" else ""}")
        // The small checksum file first: a release whose checksum is gone or broken costs no APK download.
        val published = when (val c = publishedChecksum(release, meteredAllowed)) {
            is Published.Hash -> c.sha256
            is Published.Problem -> {
                // Given up, or the network lost or metered meanwhile: waits, no failure, no attempt counted.
                notAFailure(c.fetchReason, control, meteredAllowed)?.let { return stoppedAfterStart(code, it) }
                return failed(code, c.reason)
            }
            null -> null
        }
        if (cancelled()) return stoppedAfterStart(code, CANCELLED)
        network(meteredAllowed)?.let { return stoppedAfterStart(code, it) }
        val downloadStarted = clock.elapsedRealtime()
        val tooLong = { clock.elapsedRealtime() - downloadStarted !in 0 until DOWNLOAD_LIMIT_MILLIS }
        // The phone may switch from Wi-Fi to mobile data during the download: looked at every few seconds.
        var networkLookAt = downloadStarted
        var networkProblem: String? = null
        val networkGone = {
            val now = clock.elapsedRealtime()
            if (now - networkLookAt !in 0 until NETWORK_LOOK_MILLIS) {
                networkLookAt = now
                networkProblem = network(meteredAllowed)
            }
            networkProblem != null
        }
        when (val d = ops.download(release, meteredAllowed) { cancelled() || tooLong() || networkGone() }) {
            is UpdateHttp.DownloadResult.Failed -> {
                if (cancelled()) return stoppedInDownload(code, CANCELLED)
                // Stopped by the network rule, or broken off because the network changed: waits, no failure.
                (networkProblem ?: notAFailure(d.reason, control, meteredAllowed))?.let {
                    return stoppedInDownload(code, it)
                }
                return failed(code, "download_${d.reason}")
            }
            is UpdateHttp.DownloadResult.Ok -> {
                checksumProblem(release, published, d.sha256)?.let {
                    if (cancelled()) return stoppedAfterDownload(code, CANCELLED)
                    return failed(code, it)
                }
            }
        }
        if (!enter(VERIFYING, code)) return failed(code, "state_not_written")
        ops.verify(code)?.let {
            event(EventKind.UPDATE_VERIFY_FAILED, "$code $it")
            return failed(code, "verify_$it")
        }
        // The conditions again: the download may have taken long (a call may have started meanwhile). The candidate
        // itself now takes space, so the storage rule counts it as present. A run given up meanwhile (job stopped,
        // "Update now" no longer awaited) stops here.
        val after = if (cancelled()) CANCELLED else blocker(manual, release.apk.size, true)
        if (after != null) return stoppedAfterDownload(code, after)
        val session = try {
            ops.prepareSession()
        } catch (t: Throwable) {
            return failed(code, "session:${t.javaClass.simpleName}")
        }
        // Preparing copies the whole APK (seconds): the run may have been given up, or a condition changed, meanwhile.
        stagedProblem(manual, control)?.let { return notInstalled(session, code, it) }
        // Persisted before the commit: the commit may kill this process at once (self-update).
        val written = store.putAll(
            mapOf(
                PHASE to INSTALLING,
                SESSION to session.toLong(),
                PHASE_AT to wallClock(),
                PHASE_ELAPSED to clock.elapsedRealtime(),
                PHASE_BOOT to (clock.bootCount() ?: -1).toLong(),
            ),
        )
        if (!written) {
            ops.abandonSession(session)
            return failed(code, "state_not_written")
        }
        // Stored before the commit, which may end this process; a failure to record it never stops the install. Its
        // write may wait (the log's locks, a commit to disk): the conditions are asked once more after it.
        try {
            storedEvent(EventKind.UPDATE_INSTALL_STARTED, "$code committing session")
        } catch (t: Throwable) {
            logWarning("update: install event not recorded (${t.javaClass.simpleName})")
        }
        stagedProblem(manual, control)?.let { return notInstalled(session, code, it) }
        return try {
            // Decided atomically with giving up: a run given up first commits nothing. Only the commit runs after
            // that decision, outside the control's monitor, so a job stop (main thread) never waits for it; a run
            // given up or a call that starts during the commit call itself no longer stops the install.
            val committed = control.proceed { ops.commitSession(session) }
            if (committed == null) return notInstalled(session, code, CANCELLED)
            UpdateOutcome(UpdateOutcome.Kind.COMMITTED, code.toString())
        } catch (t: Throwable) {
            ops.abandonSession(session)
            failed(code, "commit:${t.javaClass.simpleName}")
        }
    }

    /**
     * Why a prepared session must not be committed now, else null: the run was given up, or the conditions this run
     * started under no longer hold. An automatic run asks all of its conditions (the trusted clock among them), "Update
     * now" only the ones it has; both without the storage rule (the staged copy itself took space, see
     * [stagedBlocker]) and with the call rule ([callBlocker]).
     */
    private fun stagedProblem(manual: Boolean, control: RunControl): String? {
        if (control.isCancelled()) return CANCELLED
        if (!manual &&
            !TrustedTime.deviceClockTrusted(wallClock(), serverTime(), clock.elapsedRealtime(), clock.bootCount())
        ) {
            return "clock_untrusted"
        }
        return stagedBlocker(manual) ?: callBlocker()
    }

    /**
     * A prepared session that is not committed: abandoned, then stopped like [stoppedAfterDownload]. The stored
     * session goes only once the phase is back to idle: a phase left at `installing` (that write failed) keeps its
     * session, so it is resolved like any install whose session is gone (`no_result`, not counted).
     */
    private fun notInstalled(session: Int, code: Long, reason: String): UpdateOutcome {
        try {
            ops.abandonSession(session)
        } catch (t: Throwable) {
            recordError("abandon:${t.javaClass.simpleName}")
        }
        if (stop(code, reason, apkRequested = true, downloaded = true)) store.remove(SESSION)
        return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, reason)
    }

    private sealed interface Published {
        data class Hash(val sha256: String) : Published

        /** [fetchReason]: the request's own reason if the request failed, else empty. */
        data class Problem(val reason: String, val fetchReason: String = "") : Published
    }

    /** The hash of the release's checksum file; null without one. Reasons: `checksum_` plus the fetch reason. */
    private fun publishedChecksum(release: Release, meteredAllowed: Boolean): Published? {
        val asset = release.checksum ?: return null
        val result = try {
            ops.fetchChecksum(asset, meteredAllowed)
        } catch (t: Throwable) {
            UpdateHttp.SmallResult.Failed("io:${t.javaClass.simpleName}")
        }
        return when (result) {
            is UpdateHttp.SmallResult.Failed -> Published.Problem("checksum_${result.reason}", result.reason)
            is UpdateHttp.SmallResult.Ok ->
                ReleaseJson.checksumFileHash(result.text)?.let { Published.Hash(it) }
                    ?: Published.Problem("checksum_unreadable")
        }
    }

    /**
     * Why a request that failed with [reason] is no failure, else null: the run was given up ([CANCELLED]), the
     * route's rule stopped it ([UpdateHttp.NETWORK_STOPPED]), or the network rule holds the run back now (the
     * network was lost or became metered meanwhile). An unreadable checksum file (empty [reason]: the request itself
     * worked) stays a failure unless the run was given up or the network rule holds it back now.
     */
    private fun notAFailure(reason: String, control: RunControl, meteredAllowed: Boolean): String? = when {
        control.isCancelled() -> CANCELLED
        reason.startsWith(UpdateHttp.NETWORK_STOPPED) -> reason.removePrefix(UpdateHttp.NETWORK_STOPPED)
        else -> network(meteredAllowed)
    }

    /** Null if the download matches every published hash (API digest, checksum file), else the reason id. */
    private fun checksumProblem(release: Release, published: String?, sha: String): String? {
        release.apk.sha256?.let { if (it != sha) return "digest_mismatch" }
        return if (published == null || published == sha) null else "checksum_mismatch"
    }

    /** A started attempt stopped for [reason] before its APK download began: see [stop]. */
    private fun stoppedAfterStart(code: Long, reason: String): UpdateOutcome {
        stop(code, reason, apkRequested = false, downloaded = false)
        return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, reason)
    }

    /** A started attempt stopped for [reason] while its APK was downloading: see [stop]. */
    private fun stoppedInDownload(code: Long, reason: String): UpdateOutcome {
        stop(code, reason, apkRequested = true, downloaded = false)
        return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, reason)
    }

    /** A started attempt stopped for [reason] once its APK was downloaded: see [stop]. */
    private fun stoppedAfterDownload(code: Long, reason: String): UpdateOutcome {
        stop(code, reason, apkRequested = true, downloaded = true)
        return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, reason)
    }

    /**
     * A started attempt stopped for [reason] (given up, or a condition no longer holds; not the candidate's fault): no
     * attempt counted. Files first, so on a full disk the candidate's space lets the phase and the reason be written,
     * in one write. [apkRequested]: the APK download had begun, so like after a failure the next attempt waits for a
     * new check (at most one APK download per check, also when a condition flaps or a slow download is stopped again
     * and again; "Update now" makes that check itself). [downloaded]: the whole APK was there, so the event log says
     * that the install did not start (a run stopped before has no install to speak of; its download-started entry
     * stays the last). True if the phase is back to idle on disk; if not, the next step resolves the stale phase
     * without counting it (`resolveStalePhase`; `resolveStaleInstall` and [recover] as `no_result`; a verifying
     * phase without its candidate by `resolveInterrupted`, also one [recover] found before the first unlock). The next
     * check comes only at its normal time: with a narrow nightly window, a stop like this can cost the rest of that
     * night.
     */
    private fun stop(code: Long, reason: String, apkRequested: Boolean, downloaded: Boolean): Boolean {
        cleanFiles()
        val values = mutableMapOf<String, Any>(PHASE to IDLE, LAST_BLOCKED to reason)
        if (apkRequested) values[CHECKED_SINCE_ATTEMPT] = 0L
        val idle = store.putAll(values)
        if (!idle) logWarning("update: stop not stored ($reason)")
        if (downloaded) event(EventKind.UPDATE_FAILED, "$code $INSTALL_NOT_STARTED $reason not_counted")
        return idle
    }

    private fun blocked(reason: String): UpdateOutcome {
        store.putString(LAST_BLOCKED, reason)
        return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, reason)
    }

    private fun enter(phase: String, code: Long): Boolean = store.putAll(
        mapOf(
            PHASE to phase,
            TARGET to code,
            PHASE_AT to wallClock(),
            PHASE_ELAPSED to clock.elapsedRealtime(),
            PHASE_BOOT to (clock.bootCount() ?: -1).toLong(),
            LAST_BLOCKED to "",
        ),
    )

    private fun failed(code: Long, reason: String): UpdateOutcome {
        // Files first: on a full disk the candidate's space lets the state below be written.
        cleanFiles()
        fail(code, reason)
        return UpdateOutcome(UpdateOutcome.Kind.FAILED, reason)
    }

    /** Deletes the candidate; if storage is still locked, the next run of an unlocked process does it. */
    private fun cleanFiles() {
        if (ops.deleteFiles()) {
            if (long(FILES_PENDING) != null) store.remove(FILES_PENDING)
        } else {
            store.putLong(FILES_PENDING, 1L)
        }
    }

    /** After a process start: only an unlocked one can delete; a locked one leaves a note for the next run. */
    private fun filesAfterRecover(unlocked: Boolean) {
        if (unlocked) cleanFiles() else store.putLong(FILES_PENDING, 1L)
    }

    /**
     * Records a failed attempt for [code] and goes back to idle. Files are the caller's. Every failure needs a new
     * check before the next attempt; only one of the candidate itself counts towards giving the version up ([counts]
     * overrides [countsAsAttempt] where the caller knows better). The event only once the failure is stored: the log
     * never names an attempt or a give-up that is not there (the phase then stays and the next step resolves it).
     * Limit: a failure that cannot be stored is neither counted nor in an [EventKind.UPDATE_FAILED] event (a refused
     * verification has its cause in its own event before). The phase stays; a later step resets it without an entry
     * ([resolveStalePhase], or [recover] when the candidate is gone), records it as interrupted ([recover]) or retries
     * a verification left before the first unlock ([cleanPendingFiles]); an install is resolved by [resolveInstall]
     * (`no_result` only if the version is not installed and its session is gone or timed out). True if stored.
     */
    private fun fail(code: Long, reason: String, counts: Boolean? = null): Boolean {
        val now = wallClock()
        val values = mutableMapOf<String, Any>(
            PHASE to IDLE,
            CHECKED_SINCE_ATTEMPT to 0L,
            LAST_RESULT to "failed:$code:$reason",
            LAST_RESULT_AT to now,
            LAST_ERROR to reason,
            LAST_ERROR_AT to now,
        )
        val installed = try {
            ops.installedVersionCode()
        } catch (t: Throwable) {
            0L
        }
        var note = "not_counted"
        val counted = code > 0 && (counts ?: countsAsAttempt(reason))
        val generic = code > 0 && !counted && isGenericInstallFailure(reason)
        if ((counted || generic) && code in givenUp()) {
            // A manual retry of a given-up version ("Update now") failed again: it stays given up, nothing is counted.
            note = "given_up"
        } else if (counted) {
            val attempts = countFailure(values, ATTEMPT_COUNTS, MAX_ATTEMPTS, code, installed)
            note = "attempt=$attempts/$MAX_ATTEMPTS"
            if (attempts >= MAX_ATTEMPTS) note += " given_up"
        } else if (generic) {
            val failures = countFailure(values, GENERIC_FAILURE_COUNTS, MAX_GENERIC_FAILURES, code, installed)
            note = "generic=$failures/$MAX_GENERIC_FAILURES"
            if (failures >= MAX_GENERIC_FAILURES) note += " given_up"
        }
        val stored = store.putAll(values)
        store.remove(SESSION)
        if (stored) event(EventKind.UPDATE_FAILED, "$code $reason $note") else logWarning("update: failure not stored")
        return stored
    }

    /**
     * Adds a failure of [code] to the counts under [key] (into [values]) and returns the new count; at [limit] the
     * version is given up instead. Kept in the order of their last failure: at the cap the one that failed longest ago
     * goes.
     */
    private fun countFailure(
        values: MutableMap<String, Any>,
        key: String,
        limit: Long,
        code: Long,
        installed: Long,
    ): Long {
        val counts = LinkedHashMap(parseCounts(string(key), limit).filterKeys { it > installed })
        val failures = (counts.remove(code) ?: 0) + 1
        if (failures >= limit) {
            values[GIVEN_UP_VERSIONS] = encodeCodes(capped(givenUp().filter { it > installed } + code))
        } else {
            counts[code] = failures
        }
        values[key] = encodeCounts(counts)
        return failures
    }

    private fun resolveInstall(unlocked: Boolean) {
        val code = long(TARGET) ?: 0
        val session = long(SESSION)?.toInt()
        val installed = ops.installedVersionCode()
        if (code > 0 && installed > code) {
            // Another, higher version came meanwhile (`adb install -r`, another installer): this attempt installed
            // nothing. Back to idle without crediting [code] and without a counted failure.
            store.putAll(
                mapOf(PHASE to IDLE, LAST_RESULT to "$SUPERSEDED:$code:$installed", LAST_RESULT_AT to wallClock()),
            )
            store.remove(SESSION)
            if (session != null) {
                try {
                    ops.abandonSession(session)
                } catch (t: Throwable) {
                    recordError("abandon:${t.javaClass.simpleName}")
                }
            }
            event(EventKind.UPDATE_FAILED, "$code superseded_by=$installed not_counted")
            filesAfterRecover(unlocked)
            return
        }
        if (installed == code && code > 0) {
            val now = wallClock()
            val values = mutableMapOf<String, Any>(
                PHASE to IDLE,
                LAST_RESULT to "installed:$code",
                LAST_RESULT_AT to now,
                ATTEMPT_COUNTS to encodeCounts(attemptCounts().filterKeys { it > code }),
                GENERIC_FAILURE_COUNTS to encodeCounts(
                    parseCounts(string(GENERIC_FAILURE_COUNTS), MAX_GENERIC_FAILURES).filterKeys { it > code },
                ),
                GIVEN_UP_VERSIONS to encodeCodes(givenUp().filter { it > code }),
            )
            // Read before the lock: the boot count is a Binder call, and the crash handler waits for the lock only
            // briefly (a crash it cannot count is lost).
            val elapsed = clock.elapsedRealtimeOrNull()
            val boot = clock.bootCount()
            val start = UpdateProbation.startValues(
                code,
                UpdateProbation.startWall(store, now, elapsed ?: 0, boot),
                elapsed ?: UpdateProbation.UNKNOWN_ELAPSED,
                boot,
                0L,
            )
            // The crash handler may have started the probation already (crashes before this ran count); a version
            // marked bad meanwhile gets none. Read and written under the probation lock, in one write.
            val bad = probationLock.withLock {
                val bad = code in badVersions()
                val started = long(PROBATION_CODE) == code
                if (!bad && !started) values += start
                store.putAll(values)
                if (bad) store.remove(*UpdateProbation.KEYS)
                bad
            }
            store.remove(SESSION)
            event(
                EventKind.UPDATE_INSTALLED,
                if (bad) "$code bad" else "$code probation=${UpdateProbation.PERIOD_MILLIS / HOUR} h",
            )
            filesAfterRecover(unlocked)
            return
        }
        val active = session != null && ops.sessionActive(session)
        val boot = clock.bootCount()?.toLong()
        val started = long(PHASE_ELAPSED)
        val sameBoot = boot != null && long(PHASE_BOOT) == boot && started != null
        val age = if (sameBoot) clock.elapsedRealtime() - started else Long.MAX_VALUE
        if (active && age in 0 until INSTALL_TIMEOUT_MILLIS) return
        // Not active any more (failed, or never committed before the process died) or timed out: drop it.
        if (session != null) ops.abandonSession(session)
        filesAfterRecover(unlocked)
        fail(code, "no_result")
    }

    /**
     * What the admin area shows; from a background thread (the admin area's refresh), never the main thread. First
     * settles the probation ([settleProbation], under the probation lock): the admin area may be the only one to see
     * its end before a restart with a wrong clock. The same clock sample settles the probation and decides whether
     * the installed version's trial is shown: a trial this sample sees as over is not shown, also where storing its
     * end fails (see [UpdateProbation]). A trial that a first start registers after the sample can be missing from
     * this refresh; the next one shows it. If the clocks cannot be read, this refresh neither settles nor shows the
     * trial. Otherwise read-only. Never throws.
     */
    fun status(): UpdateStatus {
        val sample = try {
            Triple(wallClock(), clock.elapsedRealtime(), clock.bootCount())
        } catch (t: Throwable) {
            logWarning("update: probation not settled or shown (${t.javaClass.simpleName})")
            null
        }
        sample?.let { (wall, elapsed, boot) -> settleProbation(wall, elapsed, boot) }
        val cfg = try {
            config()
        } catch (t: Throwable) {
            UpdateConfig(false, UpdateChannel.OFF, 0)
        }
        val selection = try {
            select(cfg)
        } catch (t: Throwable) {
            ReleaseSelection.Result(null, null, null)
        }
        val installed = try {
            ops.installedVersionCode()
        } catch (t: Throwable) {
            0L
        }
        // Only the installed version's trial: one of a version replaced meanwhile is no trial of anything.
        val probationCode = sample?.let { (wall, elapsed, boot) ->
            long(PROBATION_CODE)?.takeIf { it == installed && UpdateProbation.running(store, wall, elapsed, boot) }
        }
        return UpdateStatus(
            configured = cfg.configured,
            channel = cfg.channel,
            delayDays = cfg.delayDays,
            lastCheckAt = long(LAST_CHECK_AT),
            lastCheckResult = string(LAST_CHECK_RESULT),
            nextCheckAt = long(NEXT_CHECK_AT),
            install = selection.install,
            waiting = selection.waiting,
            waitingUntil = selection.waitingUntilMillis,
            phase = string(PHASE) ?: IDLE,
            phaseCode = long(TARGET),
            lastResult = string(LAST_RESULT),
            lastResultAt = long(LAST_RESULT_AT),
            lastError = string(LAST_ERROR),
            lastErrorAt = long(LAST_ERROR_AT),
            // An earlier build stored "not Device Owner" as a try's reason; the owner state has a row of its own.
            lastBlocked = string(LAST_BLOCKED)?.takeIf { it.isNotEmpty() && it != NOT_DEVICE_OWNER },
            badVersions = badVersions(),
            givenUp = givenUp().filter { it > installed }.sorted(),
            retry = try {
                if (selection.install == null) retryCandidate(cfg) else null
            } catch (t: Throwable) {
                null
            },
            probationCode = probationCode,
            probationUntil = long(PROBATION_UNTIL)?.takeIf { probationCode != null },
            installed = installed,
            releasesKnown = string(RELEASES) != null,
            deviceOwner = try {
                deviceOwner()
            } catch (t: Throwable) {
                false
            },
        )
    }

    private fun givenUp(): List<Long> = parseCodes(string(GIVEN_UP_VERSIONS))

    private fun attemptCounts(): Map<Long, Long> = parseCounts(string(ATTEMPT_COUNTS))

    private fun badVersions(): List<Long> = UpdateProbation.parseBad(string(BAD))

    private fun long(key: String) = store.getLong(key)
    private fun string(key: String) = store.getString(key)

    private inline fun guard(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            recordError("$what:${t.javaClass.simpleName}")
        }
    }

    private inline fun runOrError(what: String, block: () -> UpdateOutcome): UpdateOutcome = try {
        block()
    } catch (t: Throwable) {
        val reason = "$what:${t.javaClass.simpleName}"
        recordError(reason)
        // A failure inside a download or verification must not leave its phase behind: this process would stay busy.
        try {
            val phase = string(PHASE)
            if (verifyingLeft == null && (phase == DOWNLOADING || phase == VERIFYING)) {
                cleanFiles()
                fail(long(TARGET) ?: 0, reason)
            }
        } catch (ignored: Throwable) {
        }
        UpdateOutcome(UpdateOutcome.Kind.FAILED, reason)
    }

    private fun recordError(reason: String) {
        try {
            store.putAll(mapOf(LAST_ERROR to reason, LAST_ERROR_AT to wallClock()))
            event(EventKind.UPDATE_FAILED, reason)
        } catch (ignored: Throwable) {
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 3L

        /** Generic install failures ([isGenericInstallFailure]) that give a version up. */
        const val MAX_GENERIC_FAILURES = Config.UPDATE_MAX_GENERIC_INSTALL_FAILURES

        /** Read by [UpdateStatusReceiver] when a status broadcast carries no status (no PackageInstaller status). */
        const val STATUS_MISSING = Int.MIN_VALUE
        const val HOUR = 60L * 60 * 1000
        const val INSTALL_TIMEOUT_MILLIS = 20L * 60 * 1000

        /** A download that takes longer (a server trickling bytes) is cancelled and counts as a failed attempt. */
        const val DOWNLOAD_LIMIT_MILLIS = 20L * 60 * 1000

        /** How often a running download asks the network rule again (a backstop to the route's own watch). */
        const val NETWORK_LOOK_MILLIS = 5_000L
        const val MANUAL_CHECK_MAX_AGE_MILLIS = 10L * 60 * 1000
        const val MIN_MANUAL_CHECK_GAP_MILLIS = 60L * 1000

        const val IDLE = "idle"
        const val DOWNLOADING = "downloading"
        const val VERIFYING = "verifying"
        const val INSTALLING = "installing"
        const val OK = "ok"
        const val NOT_MODIFIED = "not_modified"
        const val RATE_LIMITED = "rate_limited"
        const val CANCELLED = "cancelled"
        const val NOT_DEVICE_OWNER = "not_device_owner"

        /** `superseded:<target>:<installed>` in [LAST_RESULT]: a higher version was installed another way. */
        const val SUPERSEDED = "superseded"

        // Stored keys (device-protected prefs "updater"). Never rename: a newer version reads them.
        const val PHASE = "phase"
        const val TARGET = "target_code"
        const val SESSION = "session_id"
        const val PHASE_AT = "phase_at"
        const val PHASE_ELAPSED = "phase_elapsed"
        const val PHASE_BOOT = "phase_boot"
        const val LEGACY_ATTEMPTS_CODE = "attempts_code"
        const val LEGACY_ATTEMPTS = "attempts"
        const val CHECKED_SINCE_ATTEMPT = "checked_since_attempt"
        const val ETAG = "etag"
        const val RELEASES = "releases"
        const val LAST_CHECK_AT = "last_check_at"
        const val LAST_CHECK_RESULT = "last_check_result"
        const val LAST_CHECK_LOGGED = "last_check_logged"
        const val NEXT_CHECK_AT = "next_check_at"
        const val FAIL_LEVEL = "fail_level"
        const val SERVER_DATE = "server_date"
        const val SERVER_ELAPSED = "server_elapsed"
        const val SERVER_BOOT = "server_boot"
        const val LAST_RESULT = "last_result"
        const val LAST_RESULT_AT = "last_result_at"
        const val LAST_ERROR = "last_error"
        const val LAST_ERROR_AT = "last_error_at"
        const val LAST_BLOCKED = "last_blocked"
        const val PROBATION_CODE = "probation_code"
        const val PROBATION_UNTIL = "probation_until"
        const val PROBATION_CRASHES = "probation_crashes"
        const val BAD = "bad_versions"

        /** The highest versionCode that ever had an uncaught crash (any time, any probation); see UpdateProbation. */
        const val CRASHED_VERSION = "crashed_version"
        const val LEGACY_GIVEN_UP = "given_up_through"

        /**
         * Given-up versionCodes, comma-separated, in the order they were given up, at most [MAX_TRACKED]. Only versions
         * above the installed one are kept; at the cap the one given up longest ago is dropped (it may then be tried
         * again: three more downloads at most, each after its own check), never by its versionCode, so high bogus
         * versions cannot crowd out a lower one. The release list is fetched with `per_page=10`, fewer than the cap,
         * so the versions of one list always fit. Dropped when another version is installed or the repository
         * changes ([STATE_IDENTITY]).
         */
        const val GIVEN_UP_VERSIONS = "given_up_versions"

        /**
         * Counted failures per versionCode ("code:count", comma-separated) in the order of their last failure, at most
         * [MAX_TRACKED] entries (the oldest goes).
         */
        const val ATTEMPT_COUNTS = "attempt_counts"

        /** Generic install failures per versionCode, in the format and order of [ATTEMPT_COUNTS]. */
        const val GENERIC_FAILURE_COUNTS = "generic_failure_counts"
        const val MAX_TRACKED = 20

        /**
         * Whether a failure says something about the candidate itself (the same bytes would fail again on a healthy
         * phone and network): a hash or verification refusal, an interrupted verification (the verifier itself may
         * kill the process on a hostile APK) and an install status that judges the APK. Network, storage, process
         * death during the download, cancelled runs and the phone's own errors do not count: they only wait for the
         * next check. The installer's generic error does not count either; it has its own, higher bound
         * ([isGenericInstallFailure]).
         */
        fun countsAsAttempt(reason: String): Boolean = when {
            reason == "verify_installed_unreadable" || reason.startsWith("verify_error:") -> false
            reason.startsWith("verify_") -> true
            reason == "digest_mismatch" || reason == "checksum_mismatch" || reason == "checksum_unreadable" -> true
            // The checksum file itself: gone, or larger than any checksum file. Not the network (as below).
            reason in CANDIDATE_CHECKSUM_FAILURES -> true
            reason == "interrupted_verifying" -> true
            // The asset itself: gone (404, 410), or not what the release announces (another length header, more
            // bytes). Not the network (io:, 5xx, rate limits, refused redirects, a stream that ends early), which
            // never counts.
            reason in CANDIDATE_DOWNLOAD_FAILURES -> true
            reason.startsWith("install_status_") ->
                reason.removePrefix("install_status_").toIntOrNull() in CANDIDATE_INSTALL_STATUSES
            else -> false
        }

        private val CANDIDATE_DOWNLOAD_FAILURES = setOf(
            "download_http_404",
            "download_http_410",
            "download_size",
            "download_size_mismatch",
            "download_too_large",
        )

        private val CANDIDATE_CHECKSUM_FAILURES = setOf(
            "checksum_http_404",
            "checksum_http_410",
            "checksum_too_large",
        )

        /**
         * The installer's generic error: STATUS_FAILURE, or a status broadcast without a status. Android reports it for
         * errors of the phone itself as well as of the APK, so it is not an attempt ([countsAsAttempt]); a version is
         * given up only after [MAX_GENERIC_FAILURES] of them, so a release that always fails this way is not downloaded
         * every night forever.
         */
        fun isGenericInstallFailure(reason: String): Boolean = reason in GENERIC_INSTALL_FAILURES

        private val GENERIC_INSTALL_FAILURES = setOf(
            "install_status_${PackageInstaller.STATUS_FAILURE}",
            "install_status_missing",
        )

        // Not the generic STATUS_FAILURE: see isGenericInstallFailure.
        private val CANDIDATE_INSTALL_STATUSES = setOf(
            PackageInstaller.STATUS_FAILURE_INVALID,
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
        )

        /** In stored order (oldest first). */
        fun parseCodes(value: String?): List<Long> = value.orEmpty().split(',')
            .mapNotNull { it.trim().toLongOrNull()?.takeIf { c -> c > 0 } }
            .distinct()

        fun encodeCodes(codes: List<Long>): String = codes.distinct().joinToString(",")

        /** At most [MAX_TRACKED], the last ones (the most recent) kept. */
        fun capped(codes: List<Long>): List<Long> = codes.distinct().takeLast(MAX_TRACKED)

        /** Counts from 1 to below [limit]; anything else is dropped. */
        fun parseCounts(value: String?, limit: Long = MAX_ATTEMPTS): Map<Long, Long> =
            value.orEmpty().split(',').mapNotNull { entry ->
                val parts = entry.split(':')
                val code = parts.getOrNull(0)?.trim()?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                val count = parts.getOrNull(1)?.trim()?.toLongOrNull()?.takeIf { it in 1 until limit }
                    ?: return@mapNotNull null
                code to count
            }.toMap()

        /** In the map's order; at most [MAX_TRACKED], the last ones kept. */
        fun encodeCounts(counts: Map<Long, Long>): String =
            counts.keys.toList().takeLast(MAX_TRACKED).joinToString(",") { "$it:${counts.getValue(it)}" }
        const val FILES_PENDING = "files_pending"
        const val LAST_CHECK_BOOT = "last_check_boot"

        /** "versionCode@repository" the bookkeeping was written for; see `forgetOnNewIdentity`. */
        const val STATE_IDENTITY = "state_identity"
        const val PROBATION_ELAPSED = "probation_elapsed"
        const val PROBATION_BOOT = "probation_boot"

        /**
         * Second word of the [EventKind.UPDATE_FAILED] entry of a run stopped once its APK was downloaded (`stop`): no
         * failure, the event log shows it under a neutral label.
         */
        const val INSTALL_NOT_STARTED = "install_not_started"

        // States of `verifyingLeft`.
        private const val LEFT_UNSEEN = 0
        private const val LEFT_PRESENT = 1
        private const val LEFT_GONE = 2

        /** The versionCode whose probation was seen over ([UpdateProbation.recordEnd]): it never runs again. */
        const val PROBATION_DONE = "probation_done"

        /** The String keys of the store; the legacy keys are in neither set (see [RestoringStore]). */
        private val STRING_KEYS = setOf(
            PHASE, ETAG, RELEASES, LAST_CHECK_RESULT, LAST_CHECK_LOGGED, LAST_RESULT, LAST_ERROR, LAST_BLOCKED, BAD,
            GIVEN_UP_VERSIONS, ATTEMPT_COUNTS, GENERIC_FAILURE_COUNTS, STATE_IDENTITY,
        )

        private val LONG_KEYS = setOf(
            TARGET, SESSION, PHASE_AT, PHASE_ELAPSED, PHASE_BOOT, CHECKED_SINCE_ATTEMPT, LAST_CHECK_AT, NEXT_CHECK_AT,
            FAIL_LEVEL, SERVER_DATE, SERVER_ELAPSED, SERVER_BOOT, LAST_RESULT_AT, LAST_ERROR_AT, PROBATION_CODE,
            PROBATION_UNTIL, PROBATION_CRASHES, PROBATION_ELAPSED, PROBATION_BOOT, PROBATION_DONE, CRASHED_VERSION,
            FILES_PENDING, LAST_CHECK_BOOT,
        )

        /**
         * The store as [Updater] and [UpdateProbation] use it: never throwing, and a write that fails on disk is
         * undone in memory ([RestoringStore]).
         */
        fun guardedStore(store: KeyValueStore): KeyValueStore = RestoringStore(SafeStore(store), STRING_KEYS, LONG_KEYS)
    }
}

/**
 * Probation after an update this app installed: for [PERIOD_MILLIS] every uncaught crash is counted; the
 * [BAD_CRASHES]th, or the crash-loop escape, marks the version bad. A bad version is never selected again and never
 * on probation again. Android cannot roll back: the bad version stays until a higher one is published. The period is
 * measured with `elapsedRealtime` within the boot of the install (a wall clock corrected meanwhile does not end or
 * stretch it), after a reboot with the wall clock; a wall clock behind the install time then keeps the probation
 * running ([ProbationPeriod.CLOCK_BEHIND]) until it has caught up, or until the current boot alone has lasted a whole
 * period ([ProbationPeriod.OVER_BY_UPTIME]; also, whatever the boots, once the uptime clock has gone on by a whole
 * period since the start). Its end is stored once seen ([Updater.PROBATION_DONE], by the updater at every process
 * start, run and check, by the admin area's refresh (`Updater.status`), by the escape's automatic end before it
 * decides, and by the crash handler), so a probation that is over never runs again after a later reboot with a wrong
 * clock. The end time is taken from the server's clock where the boot of the start has one ([startWall]), so a device
 * clock far ahead at the install does not stretch it. A start whose uptime could not be read is measured by the wall
 * clock only ([UNKNOWN_ELAPSED]).
 *
 * Limits: without a server time in the boot of the start, a device clock ahead then stretches the stored end; after
 * every reboot that probation runs on for at most one period of that boot's uptime (a phone restarted more often keeps
 * it until the clock reaches the stored end), and in the boot of the install it ends by the uptime clock. A wall clock
 * wrongly ahead after a reboot ends the probation for good ([ProbationPeriod.OVER_BY_WALL_CLOCK] is recorded). An end
 * that cannot be stored can still be shown as over by the admin area; after a reboot with the wall clock behind, the
 * probation can run again, and its crashes count where their count can be stored.
 *
 * A self-update the new process has not resolved yet (`Updater.recover` runs in the background, after the first
 * crashes may have happened) counts as well: the first crash starts its probation, with that crash counted, in one
 * write.
 *
 * Runs in the crash handler: synchronous, never throwing, no Binder call (the boot count is read once, when this is
 * created at process start), and waiting at most [lockTimeoutMillis] for [LOCK] (held by `Updater.resolveInstall`,
 * and by `Updater` dropping the probation of a version no longer installed or recording its end, for a few store
 * operations); if it does not get it, this crash is not counted. A write that fails ends the step.
 */
class UpdateProbation(
    store: KeyValueStore,
    clock: BootClock,
    private val wallClock: () -> Long,
    private val installedCode: () -> Long,
    private val lockTimeoutMillis: Long = LOCK_TIMEOUT_MILLIS,
    private val event: (EventKind, String) -> Unit,
) {
    private val store = Updater.guardedStore(store)
    private val clock = SafeClock(clock)
    private val boot: Int? = this.clock.bootCount()

    /**
     * Every uncaught crash: first the crashed version is recorded ([Updater.CRASHED_VERSION], outside the lock and
     * the probation period, so no lock wait, interrupt or ended period can lose it; the escape's automatic end never
     * trusts a version that crashed), then the probation counts it.
     */
    fun onCrash() {
        recordCrashedVersion()
        countCrash()
    }

    private fun recordCrashedVersion() {
        try {
            val installed = installedCode()
            val recorded = store.getLong(Updater.CRASHED_VERSION)
            if (recorded == null || recorded < installed) store.putLong(Updater.CRASHED_VERSION, installed)
        } catch (ignored: Throwable) {
            // The crash handler must go on.
        }
    }

    private fun countCrash() = step { code, started ->
        val crashes = if (started) {
            1L
        } else {
            val next = (store.getLong(Updater.PROBATION_CRASHES) ?: 0) + 1
            if (!store.putLong(Updater.PROBATION_CRASHES, next)) return@step null
            next
        }
        if (crashes >= BAD_CRASHES) markBad(code, "crashes=$crashes") else null
    }

    fun onEscape() = step { code, _ -> markBad(code, "crash_escape") }

    /**
     * Runs [block] for the version on probation under [LOCK] ([started]: its probation was started by this crash);
     * the event [block] returns is recorded after the lock is released.
     */
    private fun step(block: (code: Long, started: Boolean) -> String?) {
        try {
            // Not a plain timed tryLock: a crashing thread may carry an interrupt, which would make it throw.
            if (!lockForEscape(LOCK, lockTimeoutMillis)) return
            var message: String? = null
            try {
                val active = activeCode()
                if (active != null) message = block(active.first, active.second)
            } finally {
                LOCK.unlock()
            }
            message?.let { event(EventKind.UPDATE_BAD_VERSION, it) }
        } catch (ignored: Throwable) {
            // The crash handler must go on.
        }
    }

    /**
     * The version on probation and whether its probation started now; null if none (or the start not stored). The end
     * of a probation seen over is stored ([recordEnd] without its bad-mark retry, which is the updater's).
     */
    private fun activeCode(): Pair<Long, Boolean>? {
        val installed = installedCode()
        if (installed in parseBad(store.getString(Updater.BAD))) return null
        val now = wallClock()
        val sample = clock.elapsedRealtimeOrNull()
        val elapsed = sample ?: 0
        if (store.getLong(Updater.PROBATION_CODE) == installed) {
            if (running(store, now, elapsed, boot)) return installed to false
            recordEnd(store, now, elapsed, boot, retryBadMark = false)
            return null
        }
        // Installed by this app, not resolved yet: the probation starts with this crash, counted.
        if (store.getString(Updater.PHASE) == Updater.INSTALLING && store.getLong(Updater.TARGET) == installed) {
            val start =
                startValues(installed, startWall(store, now, elapsed, boot), sample ?: UNKNOWN_ELAPSED, boot, 1L)
            if (!store.putAll(start)) return null
            return installed to true
        }
        return null
    }

    private fun markBad(code: Long, why: String): String? = markBad(store, code, why)

    companion object {
        const val PERIOD_MILLIS = 48L * 60 * 60 * 1000
        const val BAD_CRASHES = 3L
        const val MAX_BAD = 20
        const val LOCK_TIMEOUT_MILLIS = 300L

        /** [Updater.PROBATION_ELAPSED] of a start whose uptime could not be read: no uptime rule applies to it. */
        const val UNKNOWN_ELAPSED = -1L

        /** Process-wide: the probation's read-modify-write in the crash handler and in `Updater`. */
        val LOCK = ReentrantLock()

        val KEYS = arrayOf(
            Updater.PROBATION_CODE,
            Updater.PROBATION_UNTIL,
            Updater.PROBATION_CRASHES,
            Updater.PROBATION_ELAPSED,
            Updater.PROBATION_BOOT,
            Updater.PROBATION_DONE,
        )

        /**
         * The wall time a probation starts at: the server's clock carried forward within this boot (the HTTP `Date`
         * of a check in this boot, see [TrustedTime]) where there is one, else the device clock [wallNow].
         */
        fun startWall(store: KeyValueStore, wallNow: Long, elapsedNow: Long, boot: Int?): Long {
            val date = store.getLong(Updater.SERVER_DATE) ?: return wallNow
            val at = store.getLong(Updater.SERVER_ELAPSED) ?: return wallNow
            val serverBoot = store.getLong(Updater.SERVER_BOOT) ?: return wallNow
            if (serverBoot !in 0..Int.MAX_VALUE) return wallNow
            return TrustedTime.serverNow(TrustedTime.ServerTime(date, at, serverBoot.toInt()), elapsedNow, boot)
                ?: wallNow
        }

        /**
         * Settles the stored probation; under [LOCK]. A stored crash count of [BAD_CRASHES] or more whose bad mark is
         * missing (that write failed) is never recorded as passed; with [retryBadMark] it is marked bad now, at any
         * time (the updater thread and the escape-end job only, never the crash handler or the escape: the stored
         * count keeps the escape until then). Otherwise stores that the probation is over ([Updater.PROBATION_DONE])
         * once [period] says so. [period] reads that record only where the uptime rule of the boot of the start does
         * not apply (after a reboot), so within that boot the escape's automatic end still sees
         * [ProbationPeriod.OVER_IN_ONE_BOOT]. Returns the bad-version event text if a bad mark was stored now (the
         * caller records it once the lock is released), else null.
         */
        fun recordEnd(
            store: KeyValueStore,
            wallNow: Long,
            elapsedNow: Long,
            boot: Int?,
            retryBadMark: Boolean = true,
        ): String? {
            val code = store.getLong(Updater.PROBATION_CODE) ?: return null
            if (code in parseBad(store.getString(Updater.BAD))) return null
            val crashes = store.getLong(Updater.PROBATION_CRASHES) ?: 0
            if (crashes >= BAD_CRASHES) return if (retryBadMark) markBad(store, code, "crashes=$crashes") else null
            if (store.getLong(Updater.PROBATION_DONE) == code) return null
            when (period(store, wallNow, elapsedNow, boot)) {
                ProbationPeriod.OVER_IN_ONE_BOOT, ProbationPeriod.OVER_BY_WALL_CLOCK, ProbationPeriod.OVER_BY_UPTIME ->
                    store.putLong(Updater.PROBATION_DONE, code)
                else -> Unit
            }
            return null
        }

        /**
         * Marks [code] bad; the probation ends only once the mark is stored (otherwise the next crash or [recordEnd]
         * tries again). The event text if the mark is stored, else null: the log never names a mark that is not there.
         */
        fun markBad(store: KeyValueStore, code: Long, why: String): String? {
            val bad = (parseBad(store.getString(Updater.BAD)) + code).distinct().takeLast(MAX_BAD)
            if (!store.putString(Updater.BAD, bad.joinToString(","))) return null
            store.remove(*KEYS)
            return "$code $why"
        }

        fun startValues(code: Long, wallNow: Long, elapsedNow: Long, boot: Int?, crashes: Long): Map<String, Any> =
            mapOf(
                Updater.PROBATION_CODE to code,
                Updater.PROBATION_UNTIL to wallNow + PERIOD_MILLIS,
                Updater.PROBATION_CRASHES to crashes,
                Updater.PROBATION_ELAPSED to elapsedNow,
                Updater.PROBATION_BOOT to (boot ?: -1).toLong(),
            )

        fun period(store: KeyValueStore, wallNow: Long, elapsedNow: Long, boot: Int?): ProbationPeriod {
            val startElapsed = store.getLong(Updater.PROBATION_ELAPSED)
            val startBoot = store.getLong(Updater.PROBATION_BOOT)
            // A start whose uptime could not be read ([UNKNOWN_ELAPSED]) is measured by the wall clock below.
            if (boot != null && startBoot == boot.toLong() && startElapsed != null && startElapsed >= 0 &&
                elapsedNow >= startElapsed
            ) {
                return if (elapsedNow - startElapsed <
                    PERIOD_MILLIS
                ) {
                    ProbationPeriod.RUNNING
                } else {
                    ProbationPeriod.OVER_IN_ONE_BOOT
                }
            }
            val code = store.getLong(Updater.PROBATION_CODE)
            if (code != null && store.getLong(Updater.PROBATION_DONE) == code) return ProbationPeriod.OVER_RECORDED
            val until = store.getLong(Updater.PROBATION_UNTIL) ?: return ProbationPeriod.UNKNOWN
            val left = until - wallNow
            // Only with both boots known: the current boot started after the install, so the version has run at least
            // this boot's uptime. With a boot unknown this could be the boot of the install itself.
            val laterBoot = boot != null && startBoot != null && startBoot >= 0 && startBoot != boot.toLong()
            // Whatever the boots: the uptime clock has gone on by a whole period since the start, so at least that
            // much time has passed (after a reboot in between it started again at 0, so this can only be late).
            // An unreadable uptime clock reads 0 (SafeClock): never over by this; nor a start whose uptime is unknown.
            val uptimeSinceStart =
                startElapsed != null && startElapsed >= 0 && elapsedNow - startElapsed >= PERIOD_MILLIS
            return when {
                left <= 0 -> ProbationPeriod.OVER_BY_WALL_CLOCK
                laterBoot && elapsedNow >= PERIOD_MILLIS -> ProbationPeriod.OVER_BY_UPTIME
                uptimeSinceStart -> ProbationPeriod.OVER_BY_UPTIME
                left <= PERIOD_MILLIS -> ProbationPeriod.RUNNING
                else -> ProbationPeriod.CLOCK_BEHIND
            }
        }

        /**
         * Whether the stored probation counts as running (see the class comment): also while the wall clock is behind
         * the install time after a reboot ([ProbationPeriod.CLOCK_BEHIND]), so crashes of the new version are still
         * counted and the admin area still shows its trial; the escape's automatic end needs more ([EscapeAutoEnd]).
         */
        fun running(store: KeyValueStore, wallNow: Long, elapsedNow: Long, boot: Int?): Boolean =
            when (period(store, wallNow, elapsedNow, boot)) {
                ProbationPeriod.RUNNING, ProbationPeriod.CLOCK_BEHIND -> true
                else -> false
            }

        /**
         * The probation as the escape's automatic end needs it, read under [LOCK] (waiting at most [waitMillis]) once
         * it is settled ([recordEnd]: an end seen is stored before the escape may end on it); [marked] gets the event
         * text of a bad mark stored now, after the lock is released. Null if the lock was not free in time, or if an
         * end within one boot was seen but could not be stored (the escape then stays). [store] must undo a failed
         * write in memory ([Updater.guardedStore]).
         */
        fun snapshot(
            store: KeyValueStore,
            wallNow: Long,
            elapsedNow: Long,
            boot: Int?,
            waitMillis: Long = 2_000,
            marked: (String) -> Unit = {},
        ): ProbationSnapshot? {
            if (!LOCK.tryLock(waitMillis, TimeUnit.MILLISECONDS)) return null
            var mark: String? = null
            try {
                mark = recordEnd(store, wallNow, elapsedNow, boot)
                val code = store.getLong(Updater.PROBATION_CODE)
                val period = period(store, wallNow, elapsedNow, boot)
                if (code != null && period == ProbationPeriod.OVER_IN_ONE_BOOT &&
                    store.getLong(Updater.PROBATION_DONE) != code
                ) {
                    return null
                }
                return ProbationSnapshot(
                    code = store.getLong(Updater.PROBATION_CODE),
                    crashes = store.getLong(Updater.PROBATION_CRASHES),
                    bad = parseBad(store.getString(Updater.BAD)),
                    period = period,
                    crashedVersion = store.getLong(Updater.CRASHED_VERSION),
                )
            } finally {
                LOCK.unlock()
                mark?.let(marked)
            }
        }

        fun parseBad(value: String?): List<Long> =
            value.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull()?.takeIf { c -> c > 0 } }
    }
}

/** The stored probation, read in one hold of [UpdateProbation.LOCK]; [crashedVersion]: the highest that crashed. */
data class ProbationSnapshot(
    val code: Long?,
    val crashes: Long?,
    val bad: List<Long>,
    val period: ProbationPeriod,
    val crashedVersion: Long? = null,
)

/** Where the stored probation period stands: the one time rule for the probation and the escape's end. */
enum class ProbationPeriod {
    RUNNING,

    /** Over, measured with the uptime clock within the boot it started in: the only proof of a whole period. */
    OVER_IN_ONE_BOOT,

    /** Over by the wall clock after a reboot, which may be wrong: ends the probation, proves nothing more. */
    OVER_BY_WALL_CLOCK,

    /** Over after a reboot: this boot alone has lasted a whole period (the version has run at least that long). */
    OVER_BY_UPTIME,

    /** Over, as stored when its end was first seen ([UpdateProbation.recordEnd]); read only after a reboot. */
    OVER_RECORDED,

    /**
     * After a reboot the wall clock is behind the install time (more than a whole period left; a clock not yet set
     * after the battery ran empty, or turned back): the probation still runs, until the clock has caught up or this
     * boot has lasted a whole period, unless its end was recorded before.
     */
    CLOCK_BEHIND,

    /** Nothing (usable) stored. */
    UNKNOWN,
}
