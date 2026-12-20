package dev.eldershell.app.work

import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * A run its caller may give up: the job is stopped, or the admin who waits for "Update now" left. [external] is
 * asked as well (for tests and callers with their own flag). [proceed] decides atomically with [cancel] whether its
 * block runs: a [cancel] that came first skips the block; once [proceed] decided to run it, the block runs to its end
 * and a later [cancel] neither stops nor waits for it. Only the decision is under this monitor, never the block, so
 * [cancel] (a job stop on the main thread) never waits for a running block.
 */
class RunControl(private val external: () -> Boolean = { false }) {
    private var cancelled = false
    private val onCancel = mutableListOf<() -> Unit>()

    /** Gives the run up; then runs every [whenCancelled] action once (outside this lock, none may throw out). */
    fun cancel() {
        val actions = synchronized(this) {
            cancelled = true
            onCancel.toList().also { onCancel.clear() }
        }
        for (action in actions) {
            try {
                action()
            } catch (ignored: Throwable) {
                // The others still run; the caller (a job stop) must not fail.
            }
        }
    }

    /** Runs [action] when the run is given up ([cancel]); at once if it was given up already. */
    fun whenCancelled(action: () -> Unit) {
        val now = synchronized(this) {
            if (cancelled) true else false.also { onCancel += action }
        }
        if (now) action()
    }

    @Synchronized fun isCancelled(): Boolean = cancelled || external()

    /** [block]'s result, or null without running it if the run was given up; [block] runs outside this monitor. */
    fun <T : Any> proceed(block: () -> T): T? {
        if (isCancelled()) return null
        return block()
    }
}

/**
 * The updater's single worker: background work is queued in order ([submit]); work for an admin who waits
 * ([runNow]) runs only if nothing is queued or running (otherwise busy, never queued behind it). The check, the count
 * and the hand-over to the executor happen under one lock, so a [submit] cannot slip in between. Plain Kotlin.
 */
class SerialWork(private val executor: Executor) {
    private val lock = Any()
    private var inFlight = 0

    /** Queues [task]; throws if the executor refuses it (then nothing is counted). */
    fun submit(task: () -> Unit) = synchronized(lock) {
        inFlight++
        try {
            executor.execute {
                try {
                    task()
                } finally {
                    done()
                }
            }
        } catch (t: Throwable) {
            inFlight--
            throw t
        }
    }

    /**
     * Runs [block] now on the worker and waits for it up to [timeoutMillis]; [busy] if other work is queued or
     * running. When the wait ends early (timeout, the waiting thread interrupted: the admin left) the run's
     * [RunControl] is cancelled and the exception is thrown on; [block] stops at its next check. An interrupt is
     * reported by the [InterruptedException] alone: the flag is not set again, so a caller that turns the exception
     * into a result leaves no interrupt behind on its (pooled) thread.
     */
    fun <T> runNow(timeoutMillis: Long, busy: T, block: (RunControl) -> T): T {
        val control = RunControl()
        val task = FutureTask {
            try {
                block(control)
            } finally {
                done()
            }
        }
        synchronized(lock) {
            if (inFlight > 0) return busy
            inFlight++
            try {
                executor.execute(task)
            } catch (t: Throwable) {
                inFlight--
                throw t
            }
        }
        try {
            return task.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            control.cancel()
            throw t
        }
    }

    private fun done() = synchronized(lock) { inFlight-- }
}

/**
 * One [RunControl] per job id: the update job and the escape-end job share [UpdateJobService], and stopping one
 * must not give up the other's run. Each start gets a new control, so a new start never revives a stopped run.
 * Plain Kotlin.
 */
class JobControls {
    private val controls = java.util.concurrent.ConcurrentHashMap<Int, RunControl>()

    fun start(jobId: Int): RunControl = RunControl().also { controls[jobId] = it }

    fun stop(jobId: Int) {
        controls[jobId]?.cancel()
    }
}
