package dev.eldershell.app.report

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.eldershell.app.Config
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.admin.SystemAdminBackend
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.Events
import dev.eldershell.app.policy.CrashPath
import dev.eldershell.app.policy.DeviceProtectedStore
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.policy.RestoringStore
import dev.eldershell.app.policy.SafeClock
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.policy.SystemBootClock
import dev.eldershell.app.report.telegram.TelegramWiring
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.update.SystemGate
import dev.eldershell.app.update.UpdateWork
import dev.eldershell.app.work.JobControls
import dev.eldershell.app.work.RunControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The process-wide automatic report (Telegram): one [ReportRunner], its jobs ([ReportSchedule] on [SystemReportJobs])
 * and the hooks that ask for a `check()`. Every entry point only hands work to the report workers and returns (only
 * [manualSendSucceeded] with a wait, called off the main thread, blocks its caller, for a bounded time); none throws,
 * none does anything on the crash path ([CrashPath]) or before [onProcessStart].
 *
 * Threads: the runner's coroutines and the target's blocking requests run on "eldershell-report", a pool of at most
 * [Config.REPORT_WORKER_THREADS] daemon threads at minimum priority that end after [KEEP_ALIVE_SECONDS] idle (never
 * shared with the updater). A send that outlives its timeout (DNS before a socket exists) holds one of them; the run
 * lease allows one run at a time, so the others stay free for a check and the next run, and the job's own timer
 * ([Config.REPORT_JOB_MAX_MILLIS]) gives the stuck run up. The queue only ever holds one coalesced check
 * ([CheckQueue]) and the two jobs' runs. The main thread (job start, stop, timer) takes only [ReportSchedule]'s short
 * state lock, never the one an outcome holds for its JobScheduler calls.
 */
// [app] is only ever the application context (every setter takes applicationContext): nothing to leak.
@SuppressLint("StaticFieldLeak")
object ReportWork {
    private const val TAG = "ElderShellReport"
    private const val KEEP_ALIVE_SECONDS = 30L
    private const val RETRY_ALARM_TAG = "eldershell-report-retry"

    @Volatile private var app: Context? = null

    @Volatile private var runner: ReportRunner? = null

    // The state store of [runner] (a debug reset retires it, see [resetForDebug]).
    @Volatile private var runnerStore: RetirableStateStore? = null

    private val executor: ThreadPoolExecutor by lazy {
        ThreadPoolExecutor(
            Config.REPORT_WORKER_THREADS,
            Config.REPORT_WORKER_THREADS,
            KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
        ) { r ->
            Thread(r, "eldershell-report").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }.apply { allowCoreThreadTimeOut(true) }
    }

    private val dispatcher by lazy { executor.asCoroutineDispatcher() }

    private val scope: CoroutineScope by lazy {
        CoroutineScope(
            SupervisorJob() + dispatcher +
                CoroutineExceptionHandler { _, t -> warn("report: coroutine failed (${t.javaClass.simpleName})") },
        )
    }

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private val checks = CheckQueue(start = { gen -> launchCheck(gen) }, clock = SystemClock::elapsedRealtime)

    @Volatile private var scheduleInstance: ReportSchedule? = null

    private fun schedule(app: Context): ReportSchedule = scheduleInstance ?: synchronized(this) {
        scheduleInstance
            ?: ReportSchedule(
                SystemReportJobs(app),
                { onlyUnmetered(app) },
                ::warn,
                SystemClock::elapsedRealtime,
                postRetry = { delay, retry -> postRetry(app, delay, retry) },
                postFallback = { delay, retry ->
                    if (mainHandler.postDelayed(retry, delay)) ({ mainHandler.removeCallbacks(retry) }) else null
                },
                requestCheck = checks::request,
                handOff = {
                    executor.execute(it)
                    true
                },
            ).also { scheduleInstance = it }
    }

    /**
     * A retry after a refused job ([ReportSchedule]): an alarm in this process (counts the time asleep, wakes nothing;
     * delivered on the main thread; Android may drop it). [ReportSchedule] also posts the same retry on the main
     * thread's handler; the first of the two acts. Returns the alarm's cancel (a Binder call: [ReportSchedule] calls
     * it on a report worker); null: no alarm set.
     */
    private fun postRetry(a: Context, delayMillis: Long, retry: Runnable): (() -> Unit)? = try {
        val alarms = checkNotNull(a.getSystemService(AlarmManager::class.java)) { "no AlarmManager" }
        val listener = AlarmManager.OnAlarmListener { retry.run() }
        alarms.set(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + delayMillis,
            RETRY_ALARM_TAG,
            listener,
            null,
        )
        ({ alarms.cancel(listener) })
    } catch (t: Throwable) {
        warn("report: retry alarm not set (${t.javaClass.simpleName})")
        null
    }

    /**
     * At every process start, after the crash-loop escape check and the crash recorder: the jobs follow the switch
     * and an important event a crashed process left is picked up. Before the first unlock the check does nothing
     * ([onUserUnlocked] follows).
     */
    fun onProcessStart(context: Context) {
        try {
            app = context.applicationContext ?: context
            checks.request()
        } catch (t: Throwable) {
            warn("report: start hook failed (${t.javaClass.simpleName})")
        }
    }

    /** `BOOT_COMPLETED`: the user unlocked the phone; credentials can be read now. */
    fun onUserUnlocked(context: Context) = onProcessStart(context)

    /** The settings were loaded, changed or imported: the switch and "Only over Wi-Fi" reach the jobs. */
    fun settingsChanged(context: Context) = onProcessStart(context)

    /** The credentials were saved or cleared (step 3's admin screen). */
    fun credentialsChanged(context: Context) = onProcessStart(context)

    /**
     * A test message a person sent at the phone went through with the credentials of [identity] (read for that send;
     * null: unknown): lifts a setup stop and the back-off ([ReportRunner.manualSendSucceeded]) on a report worker,
     * then checks. Waits up to [waitMillis] (blocking: never on the main thread with a wait) until the stop is lifted,
     * so a state read afterwards shows it; 0: does not wait.
     */
    fun manualSendSucceeded(context: Context, identity: Long?, waitMillis: Long = 0) {
        try {
            val a = context.applicationContext ?: context
            app = a
            val applied = CountDownLatch(1)
            executor.execute {
                try {
                    runner(a).manualSendSucceeded(identity)
                } catch (t: Throwable) {
                    warn("report: manual success not applied (${t.javaClass.simpleName})")
                } finally {
                    applied.countDown()
                }
                checks.request()
            }
            if (waitMillis > 0) applied.await(waitMillis, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            warn("report: manual success hook failed (${t.javaClass.simpleName})")
        }
    }

    /**
     * After an entry was stored in the event log ([Events.record], outside its locks): an important kind asks for a
     * check. Only enqueues; nothing before [onProcessStart] and nothing on the crash path.
     */
    fun eventRecorded(kind: EventKind) {
        try {
            if (!ReportHooks.checkAfterEvent(kind, CrashPath.entered) || app == null) return
            checks.request()
        } catch (t: Throwable) {
            warn("report: event hook failed (${t.javaClass.simpleName})")
        }
    }

    /** One check on a report worker; its outcome applied; again while more were asked for meanwhile. */
    private fun launchCheck(gen: Long): Boolean {
        val a = app ?: return false
        scope.launch {
            do {
                try {
                    if (UpdateWork.unlocked(a)) {
                        val s = schedule(a)
                        val revision = s.revision()
                        val outcome = runner(a).check()
                        val applied = s.apply(outcome, revision)
                        Log.i(TAG, "report check: ${outcome.kind} ${outcome.reason} ${outcome.nextRunMillis} $applied")
                        if (outcome.kind == ReportOutcome.Kind.STATE_UNREADABLE) warn("report: state unreadable")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    warn("report: check failed (${t.javaClass.simpleName})")
                }
            } while (checks.finished(gen))
        }
        return true
    }

    /**
     * A job's run ([ReportJobService]): [ReportJobRun] on a report worker, [finish] (`jobFinished`) once. [control]
     * is cancelled when the job is stopped; after [Config.REPORT_JOB_MAX_MILLIS] the job finishes anyway.
     */
    fun runJob(context: Context, jobId: Int, control: RunControl, finish: () -> Unit) {
        val once = AtomicBoolean(false)
        val finishOnce = { if (once.compareAndSet(false, true)) finish() }
        try {
            val a = context.applicationContext ?: context
            app = a
            ReportJobRun(
                schedule = schedule(a),
                jobId = jobId,
                finish = finishOnce,
                run = { runner(a).run() },
                launch = { block -> scope.launch(block = block) },
                postMain = { mainHandler.post(it) },
                postTimer = { mainHandler.postDelayed(it, Config.REPORT_JOB_MAX_MILLIS) },
                removeTimer = { mainHandler.removeCallbacks(it) },
                requestCheck = checks::request,
                info = { Log.i(TAG, it) },
                warn = ::warn,
            ).start(control)
        } catch (t: Throwable) {
            warn("report: run not started (${t.javaClass.simpleName})")
            try {
                finishOnce()
            } catch (e: Throwable) {
                warn("report: job not finished (${e.javaClass.simpleName})")
            }
        }
    }

    /**
     * Instrumented tests: nothing of the automatic report is queued, running or waiting (no check, no job's run, no
     * coroutine, no busy worker). Reads only; changes nothing.
     */
    internal fun idle(): Boolean = checks.idle() && scheduleInstance?.idle() != false &&
        scope.coroutineContext[Job]?.children?.none() != false &&
        executor.activeCount == 0 && executor.queue.isEmpty()

    /**
     * Instrumented tests, only when [idle]: forgets the runner and its in-memory state; the next check builds it again
     * from the files.
     */
    internal fun forgetRunner() {
        runner = null
    }

    private fun runner(a: Context): ReportRunner = runner ?: synchronized(this) {
        runner ?: build(a).also { runner = it }
    }

    /**
     * Debug builds only (the adb hook `DebugReportReceiver`; nothing in a release build calls it, and there it does
     * nothing): the state of this process's runner, null if it cannot be had.
     */
    internal fun stateForDebug(context: Context): ReportState? {
        if (!DebugHooks.TELEGRAM_TEST_SEAM) return null
        return try {
            runner(context.applicationContext ?: context).state()
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * The admin area: the runner's state as this process knows it ([adminState]); null if the state store cannot be
     * read. Builds the runner if there is none yet. Background threads only; also called on a report worker (the
     * report's status reads the admin snapshot). Never throws.
     */
    fun stateForAdmin(context: Context): ReportState? = try {
        val r = runner(context.applicationContext ?: context)
        adminState(r::state) { runnerStore?.load() }
    } catch (t: Throwable) {
        warn("report: state not read (${t.javaClass.simpleName})")
        null
    }

    /**
     * Debug builds only, like [stateForDebug]: forgets this process's runner, retires its state store (a check or run
     * of the dropped runner still under way can neither read nor write the state any more) and clears the state file,
     * all under the lock that builds a runner, so the next one loads the empty file. The caller switches the reports
     * off before. False in a release build or if the file was not cleared.
     */
    internal fun resetForDebug(context: Context): Boolean {
        if (!DebugHooks.TELEGRAM_TEST_SEAM) return false
        return try {
            val a = context.applicationContext ?: context
            synchronized(this) {
                runnerStore?.retire()
                runner = null
                runnerStore = null
                a.createDeviceProtectedStorageContext()
                    .getSharedPreferences(KeyValueReportStateStore.FILE, Context.MODE_PRIVATE)
                    .edit().clear().commit()
            }
        } catch (t: Throwable) {
            warn("report: debug reset failed (${t.javaClass.simpleName})")
            false
        }
    }

    private fun build(a: Context): ReportRunner {
        val backend = SystemAdminBackend(a)
        val clock = SafeClock(SystemBootClock(a))
        val store = RetirableStateStore(
            KeyValueReportStateStore(
                RestoringStore(
                    SafeStore(DeviceProtectedStore(a, KeyValueReportStateStore.FILE)),
                    KeyValueReportStateStore.STRING_KEYS,
                    KeyValueReportStateStore.LONG_KEYS,
                ),
            ),
        )
        runnerStore = store
        return ReportRunner(
            target = TelegramWiring.target(a, dispatcher),
            stateStore = store,
            enabled = { settings(a)?.telegramReportsEnabled },
            callActive = { SystemGate.callActiveNow(a) },
            events = { Events.log()?.snapshot() },
            status = {
                try {
                    backend.reportStatus()
                } catch (t: Throwable) {
                    null
                }
            },
            buildReport = { backend.eventDocument() },
            bootCount = { clock.bootCount() },
            wallClock = System::currentTimeMillis,
            escapeActive = { PolicyApplier(a).escapedOrUnknown() },
            monotonicClock = SystemClock::elapsedRealtime,
            log = ::warn,
        )
    }

    private fun settings(a: Context): DeviceSettings? = try {
        DeviceSettingsStore.get(a).currentOrNull()
    } catch (t: Throwable) {
        null
    }

    private fun onlyUnmetered(a: Context): Boolean? = settings(a)?.onlyUnmeteredNetwork

    /** Fixed ids and class names only; never throws (JVM tests). */
    internal fun warn(message: String) {
        try {
            Log.w(TAG, message)
        } catch (t: Throwable) {
            // No log.
        }
    }
}

/**
 * [inner] until [retire] (only a debug reset, [ReportWork.resetForDebug], calls it): from then on every load is
 * "unreadable" and every save refused. A save under way finishes before [retire] returns.
 */
internal class RetirableStateStore(private val inner: ReportStateStore) : ReportStateStore {
    private val lock = Any()
    private var retired = false

    fun retire() = synchronized(lock) { retired = true }

    override fun load(): ReportState? = synchronized(lock) { if (retired) null else inner.load() }

    override fun save(state: ReportState): Boolean = synchronized(lock) { !retired && inner.save(state) }
}

/** [ReportJobs] on Android's JobScheduler, both jobs on [ReportJobService]. Calls may throw. */
class SystemReportJobs(private val context: Context) : ReportJobs {
    private val scheduler: JobScheduler
        get() = checkNotNull(context.getSystemService(JobScheduler::class.java)) { "no JobScheduler" }

    private val component get() = ComponentName(context, ReportJobService::class.java)

    override fun periodic(): PeriodicJob? = scheduler.getPendingJob(ReportSchedule.PERIODIC_JOB_ID)?.let { job ->
        PeriodicJob(
            unmetered = unmetered(job),
            current = job.isPeriodic && job.intervalMillis == Config.REPORT_PERIOD_MILLIS &&
                job.flexMillis == Config.REPORT_FLEX_MILLIS && job.isPersisted &&
                job.service == component && job.requiredNetwork != null,
        )
    }

    override fun schedulePeriodic(unmetered: Boolean) {
        val job = JobInfo.Builder(ReportSchedule.PERIODIC_JOB_ID, component)
            .setPeriodic(Config.REPORT_PERIOD_MILLIS, Config.REPORT_FLEX_MILLIS)
            .setRequiredNetworkType(networkType(unmetered))
            .setPersisted(true)
            .build()
        check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) { "periodic refused" }
    }

    // Never an override deadline: it would run the job without its network.
    override fun scheduleUrgent(delayMillis: Long, unmetered: Boolean) {
        val job = JobInfo.Builder(ReportSchedule.URGENT_JOB_ID, component)
            .setMinimumLatency(delayMillis)
            .setRequiredNetworkType(networkType(unmetered))
            .setPersisted(true)
            .build()
        check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) { "urgent refused" }
    }

    override fun cancelUrgent() = cancel(ReportSchedule.URGENT_JOB_ID)

    override fun cancelPeriodic() = cancel(ReportSchedule.PERIODIC_JOB_ID)

    private fun cancel(id: Int) {
        val s = scheduler
        if (s.getPendingJob(id) != null) s.cancel(id)
    }

    companion object {
        /** The job's network requirement for the setting "Only over Wi-Fi", as the update job's. */
        fun networkType(unmetered: Boolean): Int =
            if (unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY

        /** True: waits for an unmetered network; null: no network requirement. */
        fun unmetered(job: JobInfo): Boolean? =
            job.requiredNetwork?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}

/**
 * The automatic report's jobs: the periodic run (3703) and the one-shot (3704), both [ReportRunner.run]. Not direct
 * boot aware. Always finishes with `jobFinished(params, false)`; the next run is scheduled from the outcome. Never
 * throws.
 */
class ReportJobService : JobService() {
    private val controls = JobControls()

    override fun onStartJob(params: JobParameters): Boolean = try {
        val control = controls.start(params.jobId)
        // A process woken only for this job: the volume guard comes back too (see GuardFromJob).
        dev.eldershell.app.guard.GuardFromJob.ensure(this, "report job")
        ReportWork.runJob(this, params.jobId, control) { jobFinished(params, false) }
        true
    } catch (t: Throwable) {
        ReportWork.warn("report: job not started (${t.javaClass.simpleName})")
        false
    }

    // The run is cancelled and a check follows; returns at once. The periodic job stays.
    override fun onStopJob(params: JobParameters): Boolean {
        try {
            controls.stop(params.jobId)
        } catch (t: Throwable) {
            ReportWork.warn("report: job not stopped (${t.javaClass.simpleName})")
        }
        return false
    }
}

/**
 * The state for the admin area from the runner's [state] (its kept or loaded state; defaults when its load failed) and
 * a direct [load] of its store (null: unreadable). Defaults from [state] are either an empty store or a failed load:
 * then the store is read; unreadable is null, and a state read there asks the runner once more (its load now keeps
 * it). If the runner still gives defaults, what the store holds is shown, so a stop stored there is never hidden.
 */
internal fun adminState(state: () -> ReportState, load: () -> ReportState?): ReportState? {
    val first = state()
    if (first != ReportState()) return first
    val read = load() ?: return null
    if (read == ReportState()) return first
    return state().takeIf { it != ReportState() } ?: read
}
