package dev.eldershell.app.update

import dev.eldershell.app.Config
import dev.eldershell.app.work.RunControl
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/**
 * One run of the hourly job. A process the job itself started has watched calls only since then, so the call quiet
 * time holds the first attempt back (and such a process may be gone again before the next hour). Therefore, when the
 * quiet time is the only thing in the way ([UpdateOutcome.Kind.BLOCKED] with `call_recent` or `call_unknown`), the
 * job stays open and the run is repeated once the remaining quiet time has passed: at most [MAX_RETRIES] time (it
 * fits the job's 10-minute limit) and never after the job was stopped: a stop during the wait drops the waiting
 * repetition and ends the job at once. Plain Kotlin: [schedule] runs its block after a delay and returns a handle
 * that drops it (true if it had not started), [finish] ends the job, exactly once.
 */
class ScheduledRun(
    private val runOnce: (RunControl) -> UpdateOutcome,
    private val minutesSinceCall: () -> Long?,
    private val schedule: (delayMillis: Long, block: () -> Unit) -> (() -> Boolean),
    private val finish: () -> Unit,
) {
    private val finished = java.util.concurrent.atomic.AtomicBoolean(false)

    fun start(control: RunControl) = step(control, 0)

    private fun finishOnce() {
        if (finished.compareAndSet(false, true)) finish()
    }

    private fun step(control: RunControl, retries: Int) {
        var done = true
        try {
            // Stopped before this step ran (queued behind other work, or the repetition already started): nothing.
            if (control.isCancelled()) return
            val outcome = runOnce(control)
            val delay = retryDelayMillis(outcome, minutesSinceCall(), retries)
            if (delay != null && !control.isCancelled()) {
                val drop = schedule(delay) { step(control, retries + 1) }
                done = false
                // Stopped while waiting: the repetition never runs, and the job ends now.
                control.whenCancelled { if (drop()) finishOnce() }
            }
        } catch (ignored: Throwable) {
            // A run that failed or timed out ends this job; the next one comes with the schedule.
        } finally {
            if (done) finishOnce()
        }
    }

    companion object {
        const val MAX_RETRIES = 1
        const val MARGIN_MILLIS = 30_000L

        /**
         * Threads of [timer]: one per job that runs a [ScheduledRun] (the update job and the escape-end job). A step
         * blocks its thread while it waits for the updater, and each job has at most one step running or waiting, so
         * neither job's start or repetition ever waits behind the other's step.
         */
        const val TIMER_THREADS = 2

        /** The timer for the jobs' steps and repetitions: daemon threads, nothing else runs on them. */
        fun timer(): ScheduledExecutorService = Executors.newScheduledThreadPool(TIMER_THREADS) { r ->
            Thread(r, "eldershell-update-retry").apply { isDaemon = true }
        }

        /** One step of the escape-end job: [endIfDue] (null: ended, else why not), not after a stop. */
        fun escapeEndOnce(control: RunControl, endIfDue: () -> String?): UpdateOutcome {
            if (control.isCancelled()) return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, Updater.CANCELLED)
            val reason = endIfDue() ?: return UpdateOutcome(UpdateOutcome.Kind.NOTHING)
            return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, reason)
        }

        /** One step of the update job: the escape end first, then [run]; neither after a stop. */
        fun updateOnce(control: RunControl, endEscape: () -> Unit, run: (RunControl) -> UpdateOutcome): UpdateOutcome {
            if (control.isCancelled()) return UpdateOutcome(UpdateOutcome.Kind.BLOCKED, Updater.CANCELLED)
            endEscape()
            return run(control)
        }

        /** How long to wait before the next try, or null if this outcome is final for this job. */
        fun retryDelayMillis(outcome: UpdateOutcome, minutesSinceCall: Long?, retries: Int): Long? {
            if (outcome.kind != UpdateOutcome.Kind.BLOCKED) return null
            if (outcome.reason != "call_recent" && outcome.reason != UpdateGate.CALL_UNKNOWN) return null
            if (retries >= MAX_RETRIES) return null
            val minutes = minutesSinceCall ?: return null
            val left = (Config.UPDATE_CALL_QUIET_MINUTES - minutes).coerceAtLeast(0)
            return left * 60_000 + MARGIN_MILLIS
        }
    }
}
