package dev.eldershell.app.update

import android.content.Context
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import dev.eldershell.app.BuildConfig
import dev.eldershell.app.Config
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.Events
import dev.eldershell.app.guard.VolumeGuardService
import dev.eldershell.app.net.HeldRoute
import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.net.SystemNetwork
import dev.eldershell.app.net.TransportPolicy
import dev.eldershell.app.policy.DeviceProtectedStore
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.policy.SafeClock
import dev.eldershell.app.policy.SystemBootClock
import dev.eldershell.app.policy.finishSafely
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.work.RunControl
import dev.eldershell.app.work.SerialWork
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The process-wide updater: one background thread ("eldershell-updater") that runs every [Updater] step, so the
 * updater never blocks the main thread, the guard or the home screen, and two steps never overlap. Every entry point
 * only submits work (or waits for it off the main thread) and never throws.
 */
object UpdateWork {
    private val work: SerialWork by lazy {
        SerialWork(
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "eldershell-updater").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY
                }
            },
        )
    }

    @Volatile private var updater: Updater? = null

    @Volatile private var probation: UpdateProbation? = null

    /** Cheap; first in `Application.onCreate`, so the crash handler can count probation crashes. */
    fun installProbation(context: Context) {
        try {
            val app = context.applicationContext ?: context
            probation = UpdateProbation(
                DeviceProtectedStore(app, STORE),
                SystemBootClock(app),
                System::currentTimeMillis,
                { BuildConfig.VERSION_CODE.toLong() },
                // Synchronous and bounded: the crash handler ends the process right after.
                event = { kind, message -> Events.record(kind, message, sync = true) },
            )
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "probation not installed", t)
        }
    }

    /** From the crash handler: synchronous, never throws. */
    fun crashed() {
        try {
            probation?.onCrash()
        } catch (ignored: Throwable) {
        }
    }

    /** The crash-loop escape fired (in the handler or at the next start). Never throws. */
    fun escaped() {
        try {
            probation?.onEscape()
        } catch (ignored: Throwable) {
        }
    }

    /** At every process start (also the one after a self-update): resolve what a previous process left. */
    fun onProcessStart(context: Context) = submit(context, "process start", {}) { u, app ->
        u.recover(unlocked(app))
        sync(app)
        endEscapeIfDue(app)
    }

    /**
     * The escape-end job ([EscapeEndScheduler]): checks the automatic end on the updater thread; like the update job
     * ([ScheduledRun]) it looks once more within the job when only the call quiet time held it back (a process the job
     * started has watched calls only since then). [control] is cancelled when the job is stopped.
     */
    fun checkEscapeEnd(context: Context, control: RunControl, finish: () -> Unit) {
        val app = context.applicationContext ?: context
        startScheduled(app, control, finish) { c ->
            onUpdaterAndWait(app, "escape end") { _ -> ScheduledRun.escapeEndOnce(c) { endEscapeIfDue(app) } }
        }
    }

    /**
     * The automatic end of the crash-loop escape ([EscapeAutoEnd]), on this thread only: at process start, by its
     * own job (no network, independent of the update channel) and in the hourly update run, never on the crash path.
     * Anything that fails or cannot be read leaves the escape active. Null if the escape ended now, else the reason
     * it stays.
     */
    private fun endEscapeIfDue(app: Context): String? {
        try {
            val policy = PolicyApplier(app)
            val escaped = policy.isEscaped()
            EscapeEndScheduler.sync(app, EscapeFollowUp.jobWanted(escaped, policy.ownerState()))
            if (!escaped) return "not_escaped"
            val clock = SafeClock(SystemBootClock(app))
            // Settles the probation first: an end seen here is stored before the escape may end on it.
            val probation = UpdateProbation.snapshot(
                Updater.guardedStore(DeviceProtectedStore(app, STORE)),
                System.currentTimeMillis(),
                clock.elapsedRealtime(),
                clock.bootCount(),
                marked = { Events.record(EventKind.UPDATE_BAD_VERSION, it) },
            ) ?: return "probation_not_settled"
            val settings = settings(app)
            val installed = BuildConfig.VERSION_CODE.toLong()
            val inputs = EscapeAutoEndInputs(
                escaped = true,
                escapeVersion = policy.escapeVersion(),
                installed = installed,
                probationCode = probation.code,
                probationCrashes = probation.crashes,
                bad = probation.bad,
                probationPeriod = probation.period,
                lastAutoEndTo = policy.lastEscapeAutoEndTo(),
                crashedVersion = probation.crashedVersion,
                settingsReadable = settings != null,
                gate = SystemGate.read(app, settings?.updateWindow ?: DeviceSettings.DEFAULTS.updateWindow),
            )
            val reason = EscapeAutoEnd.decide(inputs)
            if (reason != null) {
                Log.i(UPDATE_TAG, "crash escape stays: $reason")
                return reason
            }
            val from = inputs.escapeVersion ?: return "no_version_recorded"
            if (!policy.endEscapeAutomatically(from, installed, System.currentTimeMillis())) return "not_ended"
            EscapeFollowUp.afterAutoEnd(followUpEffects(app))
            Events.record(EventKind.ESCAPE_AUTO_ENDED, "$from -> $installed")
            Log.i(UPDATE_TAG, "crash escape ended automatically: $from -> $installed")
            return null
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "automatic end of the crash escape failed", t)
            return "error"
        }
    }

    /**
     * The hourly job runs while this build has a repository and the phone's channel is not off, on an unmetered
     * network while "Only over Wi-Fi" is on; also without Device Owner, when each run stops before any request. Settings that cannot be read leave a scheduled job in place as it is
     * (each run then does nothing) instead of cancelling or changing it on a guess.
     */
    fun sync(context: Context) {
        val app = context.applicationContext ?: context
        val settings = settings(app)
        UpdateScheduler.sync(
            app,
            wanted = endpoint(app) != null && settings?.updateChannel != UpdateChannel.OFF,
            onlyUnmetered = settings?.onlyUnmeteredNetwork,
        )
    }

    private fun settings(app: Context): DeviceSettings? = try {
        DeviceSettingsStore.get(app).currentOrNull()
    } catch (t: Throwable) {
        null
    }

    fun onInstallStatus(context: Context, session: Int, status: Int, finish: () -> Unit) =
        submit(context, "install status", finish) { u, app -> u.onInstallStatus(session, status, unlocked(app)) }

    /**
     * The scheduled run ([ScheduledRun]: repeated within the job while only the call quiet time holds it back);
     * [control] is cancelled when the job is stopped; [finish] is called when it is done.
     */
    fun runScheduled(context: Context, control: RunControl, finish: () -> Unit) {
        val app = context.applicationContext ?: context
        startScheduled(app, control, finish) { c ->
            onUpdaterAndWait(app, "scheduled") { u ->
                ScheduledRun.updateOnce(c, { endEscapeIfDue(app) }) { u.runScheduled(it) }
                    .also { Log.i(UPDATE_TAG, "scheduled run: $it") }
            }
        }
    }

    /** A job's run as a [ScheduledRun] on the timer thread (the job itself calls on the main thread). */
    private fun startScheduled(
        app: Context,
        control: RunControl,
        finish: () -> Unit,
        runOnce: (RunControl) -> UpdateOutcome,
    ) {
        try {
            val run = ScheduledRun(
                runOnce = runOnce,
                minutesSinceCall = { CallQuiet.minutesSinceCall(SystemClock.elapsedRealtime()) },
                schedule = { delay, block ->
                    val future = retryTimer.schedule(block, delay, TimeUnit.MILLISECONDS)
                    val drop = { future.cancel(false) }
                    drop
                },
                finish = { finishSafely("scheduled", finish) },
            )
            retryTimer.execute { run.start(control) }
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "scheduled run not started", t)
            finishSafely("scheduled", finish)
        }
    }

    /** [block] on the updater thread, waited for on the calling (timer) thread. */
    private fun onUpdaterAndWait(app: Context, what: String, block: (Updater) -> UpdateOutcome): UpdateOutcome {
        val result = java.util.concurrent.CompletableFuture<UpdateOutcome>()
        // Completed in any case (the first value wins): a run that failed or never started ends this job.
        submit(app, what, { result.complete(UpdateOutcome(UpdateOutcome.Kind.FAILED, "not_run")) }) { u, _ ->
            result.complete(block(u))
        }
        return result.get(SCHEDULED_WAIT_MINUTES, TimeUnit.MINUTES)
    }

    /** Runs the jobs' steps and delays their repetitions ([ScheduledRun.timer]: one thread per job). */
    private val retryTimer by lazy { ScheduledRun.timer() }

    /** [EscapeFollowUp]'s effects on the system: the escape-end job and the volume guard. Never throw. */
    fun followUpEffects(context: Context): EscapeFollowUp.Effects = object : EscapeFollowUp.Effects {
        override fun syncJob(escaped: Boolean) = EscapeEndScheduler.sync(context, escaped)

        override fun startGuard(reason: String) = VolumeGuardService.start(context, reason)
    }

    /**
     * Blocking (not on the main thread): the admin area's "Check now". [meteredAllowed]: the admin confirmed that
     * this one check may use a metered network.
     */
    fun checkNow(context: Context, meteredAllowed: Boolean): UpdateOutcome =
        await(context) { u, _ -> u.checkNow(meteredAllowed) }

    /**
     * Blocking (not on the main thread): the admin area's "Update now" for the confirmed [versionCode]. Runs only
     * now, while the admin waits: busy if other update work is queued or running; given up when the waiting thread is
     * interrupted (the admin left the screen) or the wait times out: nothing is installed after that, unless the
     * commit call to the system had already started.
     * [meteredAllowed]: the admin confirmed that this one run may use a metered network.
     */
    fun updateNow(context: Context, versionCode: Long, meteredAllowed: Boolean): UpdateOutcome =
        await(context) { u, control -> u.updateNow(versionCode, control, meteredAllowed) }

    /**
     * The active network ([state]) and what the network rule says now for a run without the admin's allowance
     * ([problem]; null: it may start); for the admin area. Nothing that names the network.
     */
    data class NetworkView(val state: NetworkState, val problem: String?)

    /** Blocking for a moment (settings, connectivity); never throws. */
    fun networkView(context: Context): NetworkView {
        val app = context.applicationContext ?: context
        val state = SystemNetwork.state(app)
        return NetworkView(state, NetworkUse.problem(settings(app)?.onlyUnmeteredNetwork, state))
    }

    /**
     * For the admin area's refresh, never on the main thread: stores the end of a probation it sees ([Updater.status]),
     * otherwise read-only; null if the updater cannot be built. Blocking for a moment (prefs, package manager, the
     * probation lock).
     */
    fun status(context: Context): UpdateStatus? = try {
        updater(context).status()
    } catch (t: Throwable) {
        Log.w(UPDATE_TAG, "status not readable", t)
        null
    }

    /** Runs [block] for an admin who waits (see [SerialWork.runNow]); a wait that ends early is a failed outcome. */
    private fun await(context: Context, block: (Updater, RunControl) -> UpdateOutcome): UpdateOutcome = try {
        val app = context.applicationContext ?: context
        work.runNow(AWAIT_MINUTES * 60_000, UpdateOutcome(UpdateOutcome.Kind.BUSY)) { control ->
            block(updater(app), control)
        }
    } catch (t: Throwable) {
        Log.w(UPDATE_TAG, "update step failed", t)
        UpdateOutcome(UpdateOutcome.Kind.FAILED, "error:${t.javaClass.simpleName}")
    }

    private fun submit(context: Context, what: String, finish: () -> Unit, block: (Updater, Context) -> Unit) {
        val app = context.applicationContext ?: context
        try {
            work.submit {
                try {
                    block(updater(app), app)
                } catch (t: Throwable) {
                    Log.w(UPDATE_TAG, "$what failed", t)
                } finally {
                    finishSafely(what, finish)
                }
            }
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "$what not started", t)
            finishSafely(what, finish)
        }
    }

    private fun updater(app: Context): Updater = updater ?: synchronized(this) {
        updater ?: build(app).also { updater = it }
    }

    private fun build(app: Context): Updater {
        val endpoint = endpoint(app)
        return Updater(
            store = DeviceProtectedStore(app, STORE),
            clock = SystemBootClock(app),
            wallClock = System::currentTimeMillis,
            // Settings that cannot be read count as "Only over Wi-Fi" on.
            ops = SystemUpdateOps(app, endpoint) { meteredAllowed ->
                SystemNetwork.route(app, settings(app)?.onlyUnmeteredNetwork, meteredAllowed)
            },
            // Settings that cannot be read (yet) mean "off" for this run: nothing is installed on a guess.
            config = {
                val s = settings(app)
                UpdateConfig(
                    endpoint != null,
                    s?.updateChannel ?: UpdateChannel.OFF,
                    s?.updateDelayDays ?: Config.UPDATE_DELAY_DAYS,
                    endpoint?.repository.orEmpty(),
                )
            },
            blocker = { manual, size, downloaded ->
                UpdateGate.evaluate(
                    SystemGate.read(app, settings(app)?.updateWindow ?: DeviceSettings.DEFAULTS.updateWindow),
                    size,
                    manual,
                    downloaded,
                )
            },
            stagedBlocker = { manual ->
                UpdateGate.evaluate(
                    SystemGate.read(app, settings(app)?.updateWindow ?: DeviceSettings.DEFAULTS.updateWindow),
                    0L,
                    manual,
                    downloaded = true,
                    staged = true,
                )
            },
            callBlocker = {
                UpdateGate.callProblem(
                    SystemGate.read(app, settings(app)?.updateWindow ?: DeviceSettings.DEFAULTS.updateWindow),
                )
            },
            event = Events::record,
            // Settings that cannot be read count as "Only over Wi-Fi" on.
            network = { meteredAllowed ->
                NetworkUse.problem(settings(app)?.onlyUnmeteredNetwork, SystemNetwork.state(app), meteredAllowed)
            },
            // Without Device Owner (also when it cannot be told) no check and no download: nothing could be installed.
            // The job stays scheduled, so updates go on at once when Device Owner is gained again.
            deviceOwner = { PolicyApplier(app).isDeviceOwner() },
            // On this background thread; the log's write waits only briefly and is retried later if it fails.
            storedEvent = { kind, message -> Events.record(kind, message, sync = true) },
        )
    }

    /**
     * The user unlocked the phone (`BOOT_COMPLETED`): a verification phase found while storage was locked is resolved
     * (counted only if its candidate is still there) and a candidate APK that a process left while storage was locked
     * is deleted now, on the updater thread, whatever the update settings and Device Owner say. Never throws.
     */
    fun onUserUnlocked(context: Context) = submit(context, "user unlocked", {}) { u, _ -> u.cleanPendingFiles() }

    /**
     * The build's repository, on the GitHub API; null (updates off) without one. A debug build may point it at a
     * local test server (debug hook `update_base_url`); a release build has no such seam.
     */
    fun endpoint(app: Context): UpdateEndpoint? = try {
        val base = if (DebugHooks.UPDATE_TEST_SEAM) DebugHooks.updateBaseUrl(app) else null
        val repository = BuildConfig.UPDATE_REPOSITORY.ifEmpty { if (base != null) DEBUG_REPOSITORY else "" }
        if (Repository.isValid(repository)) UpdateEndpoint(base ?: TransportPolicy.API_BASE, repository) else null
    } catch (t: Throwable) {
        Log.w(UPDATE_TAG, "no update endpoint", t)
        null
    }

    fun unlocked(app: Context): Boolean = try {
        app.getSystemService(UserManager::class.java)?.isUserUnlocked == true
    } catch (t: Throwable) {
        false
    }

    /** The endpoint changed (debug hook `update_base_url`): the next step builds the updater again. */
    internal fun endpointChanged() {
        updater = null
    }

    /** Drops the stored state (debug hook `update_reset`); the next start of the updater begins afresh. */
    internal fun reset(app: Context) {
        updater = null
        DeviceProtectedStore(app, STORE).remove(*ALL_KEYS)
        SystemUpdateOps(app, null) { HeldRoute(NetworkUse.NO_NETWORK) }.deleteFiles()
    }

    private const val STORE = "updater"
    private const val DEBUG_REPOSITORY = "local/eldershell"

    // Above the download limit, so a slow but working "Update now" is not given up halfway.
    private const val AWAIT_MINUTES = 25L
    private const val SCHEDULED_WAIT_MINUTES = 30L

    private val ALL_KEYS = arrayOf(
        Updater.PHASE, Updater.TARGET, Updater.SESSION, Updater.PHASE_AT, Updater.PHASE_ELAPSED, Updater.PHASE_BOOT,
        Updater.LEGACY_ATTEMPTS_CODE, Updater.LEGACY_ATTEMPTS, Updater.LEGACY_GIVEN_UP, Updater.CHECKED_SINCE_ATTEMPT,
        Updater.ETAG, Updater.RELEASES, Updater.LAST_CHECK_AT, Updater.LAST_CHECK_RESULT, Updater.LAST_CHECK_LOGGED,
        Updater.NEXT_CHECK_AT, Updater.FAIL_LEVEL, Updater.SERVER_DATE, Updater.SERVER_ELAPSED, Updater.SERVER_BOOT,
        Updater.LAST_RESULT, Updater.LAST_RESULT_AT, Updater.LAST_ERROR, Updater.LAST_ERROR_AT, Updater.LAST_BLOCKED,
        Updater.BAD, Updater.GIVEN_UP_VERSIONS, Updater.ATTEMPT_COUNTS, Updater.GENERIC_FAILURE_COUNTS,
        Updater.FILES_PENDING, Updater.LAST_CHECK_BOOT,
        Updater.STATE_IDENTITY, Updater.CRASHED_VERSION, *UpdateProbation.KEYS,
    )
}

/**
 * The real side effects: network through [UpdateHttp], files in `noBackupFilesDir/update`, the session installer.
 * [route]: the network route of one request (its argument: the admin's allowance for this run), closed after it.
 */
class SystemUpdateOps(
    private val app: Context,
    private val endpoint: UpdateEndpoint?,
    private val route: (meteredAllowed: Boolean) -> NetworkRoute,
) : UpdateOps {
    private val dir get() = File(app.noBackupFilesDir, "update")
    private val candidate get() = File(dir, "candidate.apk")
    private val http get() = UpdateHttp(checkNotNull(endpoint) { "no endpoint" })
    private val installer get() = SessionInstaller(app)

    override fun installedVersionCode(): Long = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode

    override fun fetch(etag: String?, meteredAllowed: Boolean) =
        route(meteredAllowed).use { http.fetchReleases(etag, it) }

    override fun download(
        release: Release,
        meteredAllowed: Boolean,
        cancelled: () -> Boolean,
    ): UpdateHttp.DownloadResult {
        check(dir.isDirectory || dir.mkdirs()) { "no update directory" }
        candidate.delete()
        val partial = File(dir, "download.tmp")
        val result = route(meteredAllowed).use {
            http.download(release.apk.id, release.apk.size, partial, it, cancelled)
        }
        if (result is UpdateHttp.DownloadResult.Ok && !partial.renameTo(candidate)) {
            partial.delete()
            return UpdateHttp.DownloadResult.Failed(RequestFailure.Rename)
        }
        return result
    }

    override fun fetchChecksum(asset: ReleaseAsset, meteredAllowed: Boolean): UpdateHttp.SmallResult =
        route(meteredAllowed).use { http.fetchSmall(asset.id, route = it) }

    override fun verify(expectedVersionCode: Long): VerifyFailure? =
        ApkVerifier(app).verify(candidate, expectedVersionCode)

    override fun prepareSession(): Int = installer.prepare(candidate)

    override fun commitSession(sessionId: Int) = installer.commit(sessionId)

    override fun sessionActive(sessionId: Int): Boolean = installer.isActive(sessionId)

    override fun abandonSession(sessionId: Int) = installer.abandon(sessionId)

    override fun ownSessions(): List<Int> = installer.ownSessions()

    override fun deleteFiles(): Boolean {
        if (!UpdateWork.unlocked(app)) return false
        dir.listFiles()?.forEach { it.delete() }
        return true
    }

    override fun candidatePresent(): Boolean? = if (UpdateWork.unlocked(app)) candidate.isFile else null
}
