package dev.eldershell.app.policy

import android.content.Context
import android.os.Process
import dev.eldershell.app.BuildConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.Lock
import kotlin.system.exitProcess

/**
 * Crash-loop escape. A persistent HOME that crashes on start, with safe boot and factory reset disallowed, would
 * leave the phone unusable. Pure decision logic: [THRESHOLD] crashes within the last [WINDOW_MILLIS] (elapsed time
 * of one boot, one app version: see [CrashGuard]) mean "escape".
 */
object CrashLoop {
    const val THRESHOLD = 3
    const val WINDOW_MILLIS = 2 * 60_000L

    /** Adds [now] and keeps only the crashes that can still count. */
    fun record(previous: List<Long>, now: Long): List<Long> =
        (previous.filter { now - it in 0..WINDOW_MILLIS } + now).takeLast(THRESHOLD)

    /** Only crashes in the window that ends at [now] count; ones "in the future" or older do not. */
    fun isEscapeDue(times: List<Long>, now: Long): Boolean = times.count { now - it in 0..WINDOW_MILLIS } >= THRESHOLD

    fun parse(value: String?): List<Long> =
        value?.split(',')?.mapNotNull { it.trim().toLongOrNull() }?.filter { it >= 0 }.orEmpty()

    fun format(times: List<Long>): String = times.joinToString(",")
}

/**
 * The crash history of one boot and one app version ([versionCode], a build constant: no lookup on the crash path).
 * A crash of another version (or one stored by a build without the version) starts the history afresh and never
 * counts towards an escape, so crashes of version N never trigger the escape on a freshly installed N+1 (nor mark it
 * faulty through its trial); a crash loop of N+1 itself is caught after its own [CrashLoop.THRESHOLD] crashes.
 */
class CrashGuard(store: KeyValueStore, clock: BootClock, private val versionCode: Long) {
    private val store = SafeStore(store)
    private val clock = SafeClock(clock)

    // A process can report several uncaught exceptions (other threads, the handler chain); one crash is one entry.
    private val recorded = AtomicBoolean(false)

    fun recordCrash() {
        if (!recorded.compareAndSet(false, true)) return
        // -1 when unreadable: the crash is stored, but isEscapeDue never trusts it (fail closed).
        val boot = clock.bootCount()?.toLong() ?: -1
        val previous = if (boot >= 0 &&
            store.getLong(BOOT) == boot &&
            store.getLong(VERSION) == versionCode
        ) {
            CrashLoop.parse(store.getString(TIMES))
        } else {
            emptyList()
        }
        val times = CrashLoop.format(CrashLoop.record(previous, clock.elapsedRealtime()))
        store.putAll(mapOf(TIMES to times, BOOT to boot, VERSION to versionCode))
    }

    /** Read-only. False if the boot count is unreadable or the log is from another boot or another version. */
    fun isEscapeDue(): Boolean {
        val boot = clock.bootCount() ?: return false
        if (store.getLong(BOOT) != boot.toLong()) return false
        if (store.getLong(VERSION) != versionCode) return false
        return CrashLoop.isEscapeDue(CrashLoop.parse(store.getString(TIMES)), clock.elapsedRealtime())
    }

    /** Call only after the escape went through, so a failed escape is retried on the next start. */
    fun clear(): Boolean = store.remove(TIMES, BOOT, VERSION)

    private companion object {
        const val TIMES = "crash_times_elapsed"
        const val BOOT = "crash_boot_count"
        const val VERSION = "crash_version_code"
    }
}

/** What the crash-loop escape needs from the Device Owner API. Implementations may throw. */
interface EscapeOps {
    fun clearRestriction(key: String)
    fun clearHome()

    /** The restrictions on this admin (see [Restrictions.foreignRestrictions]). */
    fun activeRestrictions(): Set<String> = emptySet()
}

/**
 * Lifts the lock-in: marks the escape with the crashing [versionCode] (so enforce() keeps restrictions and HOME off),
 * clears the restrictions and the pinned HOME. The HOME flag is only cleared once the pinned HOME is really gone.
 * Returns true if every step went through; never throws.
 */
fun escapeCrashLoop(ops: EscapeOps, state: PolicyState, versionCode: Long? = null): Boolean {
    var ok = state.setEscaped(true, versionCode)

    // Every restriction this app can set or has set, from the static lists: never from the per-device settings, which
    // may be what crashes, and whose "not managed" marks must not keep a restriction in place here. Then, best effort
    // and never a reason for an incomplete escape, any other restriction on this admin; a failed read skips those.
    fun clear(key: String) {
        try {
            ops.clearRestriction(key)
        } catch (t: Throwable) {
            logWarning("escape: clear $key failed", t)
            ok = false
        }
    }
    Restrictions.OWN_RESTRICTIONS.forEach(::clear)
    val foreign = try {
        Restrictions.foreignRestrictions(ops.activeRestrictions())
    } catch (t: Throwable) {
        logWarning("escape: restrictions unreadable: ${t.javaClass.simpleName}")
        emptySet()
    }
    val refused = clearForeignRestrictions(foreign, ops::clearRestriction)
    if (refused.isNotEmpty()) logWarning("escape: restrictions not set by this app stay: $refused")
    val homeCleared = clearPinnedHome(ops, state)
    return homeCleared && ok
}

/** Clears the pinned HOME, then the flag. Used by the escape and, while escaped, by every enforce(). */
fun clearPinnedHome(ops: EscapeOps, state: PolicyState): Boolean = try {
    ops.clearHome()
    state.setHomeApplied(false)
} catch (t: Throwable) {
    logWarning("escape: clear HOME failed", t)
    false
}

fun crashGuard(context: Context) =
    CrashGuard(DeviceProtectedStore(context), SystemBootClock(context), BuildConfig.VERSION_CODE.toLong())

/**
 * The handler's own work for one uncaught exception: record the crash first (the one record the escape depends on;
 * no lock to wait for), then the further records of [record] (event log, update trial), and if the crash makes
 * [CrashLoop.THRESHOLD] crashes in the window, lift the lock-in right away with [escape] (true if it went through), so
 * the escape does not depend on a further start that may never come (crash dialog left open, reboot). The check in
 * `ElderShellApp.onCreate` stays as the fallback when the crashing process cannot finish the escape. Never throws.
 */
fun onUncaughtCrash(guard: CrashGuard, record: () -> Unit = {}, escape: () -> Boolean) {
    try {
        guard.recordCrash()
    } catch (t: Throwable) {
        logWarning("recording crash failed", t)
    }
    try {
        record()
    } catch (t: Throwable) {
        logWarning("crash records failed: ${t.javaClass.simpleName}")
    }
    try {
        if (guard.isEscapeDue() && escape()) guard.clear()
    } catch (t: Throwable) {
        logWarning("crash-loop escape in the handler failed", t)
    }
}

/**
 * Handles the first uncaught exception of the process with [onUncaughtCrash], then always hands every exception to
 * [previous] (crash dialog, kill), or calls [kill] without one. Another thread that crashes meanwhile waits up to
 * [waitMillis] for that work to finish before it chains: the previous handler kills the process, which would cut off
 * the record or the escape half-way. The handling thread itself never waits (a crash inside the escape). [entered] is
 * called first, by every thread that reaches the handler (it must not block: [CrashPath.enter]).
 *
 * The handling thread's bounded lock waits (each only while another thread holds the lock): crash event 3 x 0.3 s;
 * update trial 0.3 s, plus a synchronous event 3 x 0.3 s when it marks the version faulty; on the escaping crash also
 * the trial's mark 0.3 s + 3 x 0.3 s, the policy lock [ESCAPE_LOCK_TIMEOUT_MILLIS] and the escape event 3 x 0.3 s
 * (written after the policy lock is released). At most 2.1 s on an ordinary crash and [CRASH_HANDLING_MAX_WAIT_MILLIS]
 * on the escaping one, which [waitMillis] covers. Not bounded: SharedPreferences commits, the first load of a
 * preference file in the process and the Device Owner Binder calls. The boot count is read once at process start
 * ([SystemBootClock]).
 */
fun crashHandler(
    guard: CrashGuard,
    escape: () -> Boolean,
    previous: Thread.UncaughtExceptionHandler?,
    waitMillis: Long = CRASH_HANDLER_WAIT_MILLIS,
    entered: () -> Unit = {},
    kill: () -> Unit,
): Thread.UncaughtExceptionHandler {
    // A process can report several uncaught exceptions (other threads, the handler chain); one crash is one entry.
    val handled = AtomicBoolean(false)
    val finished = CountDownLatch(1)
    val handlingThread = AtomicReference<Thread?>(null)
    return Thread.UncaughtExceptionHandler { thread, error ->
        try {
            entered()
            if (handled.compareAndSet(false, true)) {
                handlingThread.set(Thread.currentThread())
                try {
                    onUncaughtCrash(
                        guard,
                        record = {
                            try {
                                dev.eldershell.app.diag.Events.crash(error)
                            } catch (t: Throwable) {
                                logWarning("crash event failed: ${t.javaClass.simpleName}")
                            }
                            dev.eldershell.app.update.UpdateWork.crashed()
                        },
                        escape = escape,
                    )
                } finally {
                    finished.countDown()
                }
            } else if (Thread.currentThread() !== handlingThread.get()) {
                try {
                    finished.await(waitMillis, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        } catch (t: Throwable) {
            logWarning("crash handler failed", t)
        }
        if (previous != null) previous.uncaughtException(thread, error) else kill()
    }
}

/**
 * Takes [lock] for the escape from the crash handler, waiting at most [timeoutMillis]. An uncontended lock is taken
 * even when the crashing thread is interrupted (the timed wait would throw at once); the interrupt flag is kept.
 */
fun lockForEscape(lock: Lock, timeoutMillis: Long): Boolean {
    if (lock.tryLock()) return true
    return try {
        lock.tryLock(timeoutMillis, TimeUnit.MILLISECONDS)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        lock.tryLock()
    }
}

/**
 * The escape as Device Owner. [isDeviceOwner] must throw when it cannot tell (no DevicePolicyManager, Binder
 * failure): that is a failed escape (false), so the crash history stays for the next start. Only a definite "not
 * Device Owner" means there is nothing to escape from (true). Never throws.
 */
fun escapeIfDeviceOwner(isDeviceOwner: () -> Boolean, escape: () -> Boolean): Boolean = try {
    if (!isDeviceOwner()) true else escape()
} catch (t: Throwable) {
    logWarning("escapeCrashLoop failed", t)
    false
}

/** How long the handler waits for the policy lock: a crash must not hang because another thread holds it. */
internal const val ESCAPE_LOCK_TIMEOUT_MILLIS = 2_000L

/** The sum of the handling thread's bounded lock waits on the escaping crash (see [crashHandler]). */
internal const val CRASH_HANDLING_MAX_WAIT_MILLIS = ESCAPE_LOCK_TIMEOUT_MILLIS + 14 * 300L

/** How long another crashing thread waits for the handling one (see [crashHandler]): the waits plus 1 s of work. */
internal const val CRASH_HANDLER_WAIT_MILLIS = CRASH_HANDLING_MAX_WAIT_MILLIS + 1_000L

/** Records the first uncaught exception of the process and escapes a crash loop, then chains to the previous handler. */
fun installCrashRecorder(context: Context) {
    val appContext = context.applicationContext ?: context
    // Read once now (kept for the process), so the crash handler does not wait on the settings provider for it.
    SystemBootClock(appContext).bootCount()
    val guard = crashGuard(context)
    Thread.setDefaultUncaughtExceptionHandler(
        crashHandler(
            guard = guard,
            escape = {
                dev.eldershell.app.update.UpdateWork.escaped()
                PolicyApplier(appContext).escapeCrashLoop(lockTimeoutMillis = ESCAPE_LOCK_TIMEOUT_MILLIS)
            },
            previous = Thread.getDefaultUncaughtExceptionHandler(),
            entered = CrashPath::enter,
            kill = {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            },
        ),
    )
}

/**
 * Set as the first step of the crash handler ([installCrashRecorder]); never cleared: the process is on its way out.
 * Hooks that would start background work (the automatic report's event hook) skip while it is set, so nothing but
 * the handler's own bounded steps runs on the crash path. A plain volatile write: it cannot block or throw.
 */
object CrashPath {
    @Volatile var entered = false
        private set

    fun enter() {
        entered = true
    }
}
