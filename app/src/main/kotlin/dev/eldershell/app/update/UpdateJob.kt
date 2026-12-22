package dev.eldershell.app.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.util.Log
import dev.eldershell.app.work.JobControls

/**
 * The updater's periodic run (hourly, with network; only an unmetered one while "Only over Wi-Fi" is on): each run checks if a check is due and if an install may start
 * (see [Updater.runScheduled]). Not direct boot aware: it never runs before the first unlock. Never throws.
 */
class UpdateJobService : JobService() {
    private val controls = JobControls()

    override fun onStartJob(params: JobParameters): Boolean = try {
        val control = controls.start(params.jobId)
        // A process woken only for this job: the volume guard comes back too (see GuardFromJob).
        dev.eldershell.app.guard.GuardFromJob.ensure(this, "update job")
        if (params.jobId == EscapeEndScheduler.JOB_ID) {
            UpdateWork.checkEscapeEnd(this, control) { finish(params) }
        } else {
            UpdateWork.runScheduled(this, control) { finish(params) }
        }
        true
    } catch (t: Throwable) {
        Log.w(UPDATE_TAG, "job not started", t)
        false
    }

    private fun finish(params: JobParameters) {
        try {
            jobFinished(params, false)
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "job not finished", t)
        }
    }

    // Only the stopped job's run is told to stop (a download ends at its next block, nothing is installed unless the
    // commit already started); returns at once. The periodic schedule stays.
    override fun onStopJob(params: JobParameters): Boolean {
        controls.stop(params.jobId)
        return false
    }
}

/**
 * Keeps exactly one periodic update job while updates are configured and on, none otherwise. It waits for an
 * unmetered network while the per-device setting "Only over Wi-Fi" is on, for any network while it is off. The
 * constraint only holds when a run starts: the run itself asks the network rule again before each request. Never
 * throws.
 */
object UpdateScheduler {
    const val JOB_ID = 3701
    const val PERIOD_MILLIS = 60L * 60 * 1000
    const val FLEX_MILLIS = 15L * 60 * 1000

    /** What [sync] sets: the same period, flex, persistence and network requirement. */
    fun sameJob(a: JobInfo, b: JobInfo): Boolean = a.intervalMillis == b.intervalMillis &&
        a.flexMillis == b.flexMillis &&
        a.isPersisted == b.isPersisted &&
        network(a) == network(b) &&
        a.service == b.service

    // NetworkRequest.equals also compares request ids, which differ for a restored job.
    private fun network(job: JobInfo) = job.requiredNetwork?.let {
        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) to
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** The job's network requirement for the setting "Only over Wi-Fi". */
    fun networkType(onlyUnmetered: Boolean): Int =
        if (onlyUnmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY

    /**
     * [onlyUnmetered]: the setting; null while the settings cannot be read, which keeps the network requirement of a
     * scheduled job (a new one waits for an unmetered network).
     */
    fun sync(context: Context, wanted: Boolean, onlyUnmetered: Boolean?) {
        try {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val pending = scheduler.getPendingJob(JOB_ID)
            if (!wanted) {
                if (pending != null) scheduler.cancel(JOB_ID)
                return
            }
            val unmetered = onlyUnmetered ?: pending?.let { network(it)?.second } ?: true
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, UpdateJobService::class.java))
                .setPeriodic(PERIOD_MILLIS, FLEX_MILLIS)
                .setRequiredNetworkType(networkType(unmetered))
                .setPersisted(true)
                .build()
            // Scheduling the same job again would restart the period at every process start; a changed one (a new
            // version with another definition, the setting "Only over Wi-Fi" switched) replaces the old.
            if (pending != null && sameJob(pending, job)) return
            val result = scheduler.schedule(job)
            Log.i(UPDATE_TAG, "update job scheduled: ${result == JobScheduler.RESULT_SUCCESS}")
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "update job not scheduled", t)
        }
    }
}

/**
 * Keeps one periodic job (hourly, without any network or update condition) while the crash-loop escape is active, so
 * its automatic end ([EscapeAutoEnd]) does not depend on updates being on, a network or the process staying alive;
 * none otherwise. Never throws.
 */
object EscapeEndScheduler {
    const val JOB_ID = 3702

    fun sync(context: Context, escaped: Boolean) {
        try {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val pending = scheduler.getPendingJob(JOB_ID)
            if (!escaped) {
                if (pending != null) scheduler.cancel(JOB_ID)
                return
            }
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, UpdateJobService::class.java))
                .setPeriodic(UpdateScheduler.PERIOD_MILLIS, UpdateScheduler.FLEX_MILLIS)
                .setPersisted(true)
                .build()
            if (pending != null && UpdateScheduler.sameJob(pending, job)) return
            val result = scheduler.schedule(job)
            Log.i(UPDATE_TAG, "escape end job scheduled: ${result == JobScheduler.RESULT_SUCCESS}")
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "escape end job not scheduled", t)
        }
    }
}
