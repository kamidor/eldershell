package dev.eldershell.app.diag

import android.content.Context
import android.content.Intent
import dev.eldershell.app.BuildConfig
import dev.eldershell.app.Config
import dev.eldershell.app.policy.CrashPath
import dev.eldershell.app.policy.DeviceProtectedStore
import dev.eldershell.app.policy.SystemBootClock
import dev.eldershell.app.policy.logWarning
import java.util.concurrent.Executors

/**
 * The process-wide [EventLog], in device-protected storage (prefs file "events"), so it works before the first
 * unlock, and its [EventArchiver] (file "events_archive" in the same storage). [install] runs first in
 * `Application.onCreate`; until then, and in JVM unit tests, every call is a no-op. Hooks call these one-liners; none
 * of them throws. Messages carry ids and class names only (see [EventRing]).
 *
 * Only [record] without `sync` and [enforced] tell the archive about new entries; [crash] and synchronous records
 * touch the log alone.
 */
object Events {
    @Volatile
    private var log: EventLog? = null

    @Volatile
    private var archiver: EventArchiver? = null

    /**
     * Cheap: opens nothing and parses nothing; the log is read on first use. Starts no background work: the first
     * transfer into the archive is queued by [startArchive].
     */
    fun install(context: Context) {
        try {
            if (log != null) return
            val app = context.applicationContext ?: context
            val executor =
                Executors.newSingleThreadExecutor { r -> Thread(r, "ElderShellEvents").apply { isDaemon = true } }
            val created =
                EventLog(DeviceProtectedStore(app, "events"), SystemBootClock(app), System::currentTimeMillis, executor)
            log = created
            archiver = EventArchiver(
                DeviceProtectedTextFile(app, "events_archive"),
                created,
                executor,
                Config.EVENT_ARCHIVE_CAPACITY,
                Config.EVENT_ARCHIVE_TRANSFER_EVERY,
            )
        } catch (t: Throwable) {
            logWarning("events: install failed", t)
        }
    }

    /**
     * The first transfer of the log into the archive, in the background; later ones follow the records. Separate from
     * [install], which runs before the crash recorder: no background work starts before that is in place. Never
     * throws.
     */
    fun startArchive() {
        archiver?.transferLater()
    }

    /** For tests: [log] and [archiver] as if installed; null uninstalls. */
    internal fun installForTest(log: EventLog?, archiver: EventArchiver?) {
        this.log = log
        this.archiver = archiver
    }

    /** Null before [install] or if it failed. */
    fun log(): EventLog? = log

    /**
     * The archive after a transfer, oldest first; null if it cannot be read or is not installed. Blocks (file IO):
     * call it off the main thread.
     */
    fun archive(): List<ArchiveEntry>? = try {
        archiver?.entries()
    } catch (t: Throwable) {
        logWarning("events: archive read failed", t)
        null
    }

    /** "Delete all events": the log and the archive; the running number goes on. See [EventArchiver.clear]. Blocks. */
    fun clear(): ClearOutcome = try {
        val a = archiver
        when {
            a != null -> a.clear()
            log?.clear() != null -> ClearOutcome.CLEARED
            else -> ClearOutcome.NOTHING_DELETED
        }
    } catch (t: Throwable) {
        logWarning("events: clear failed", t)
        ClearOutcome.NOTHING_DELETED
    }

    fun record(kind: EventKind, message: String, sync: Boolean = false) {
        try {
            log?.record(kind, message, sync)
            // A synchronous record may be on its way out of the process (receiver, escape): it schedules nothing.
            if (!sync) archiver?.afterRecord()
        } catch (t: Throwable) {
            logWarning("events: record failed", t)
        }
        // Stored, and outside the log's locks: an important kind asks the automatic report for a check. Only enqueues;
        // nothing on the crash path (CrashPath) or before the process start hook.
        try {
            if (!CrashPath.entered) dev.eldershell.app.report.ReportWork.eventRecorded(kind)
        } catch (t: Throwable) {
            logWarning("events: report hook failed", t)
        }
    }

    /** Synchronous; for the uncaught-exception handler. Touches the log only, never the archive. */
    fun crash(error: Throwable) {
        try {
            log?.recordCrash(error)
        } catch (t: Throwable) {
            // Nothing else may happen here: the handler must go on to the previous one.
        }
    }

    /** [checked]: the ids the run covered; see [EventLog.enforced]. */
    fun enforced(failed: Set<String>, checked: (String) -> Boolean = { true }) {
        try {
            // Unchanged results (every guard tick) neither record nor wake the archive.
            if (log?.enforced(failed, checked) == true) archiver?.afterRecord()
        } catch (t: Throwable) {
            logWarning("events: enforce record failed", t)
        }
    }

    /** Boot and package-update broadcasts. Synchronous: the process may be gone right after the receiver. */
    fun received(action: String?) {
        when (action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> record(EventKind.APP_UPDATED, buildVersion(), sync = true)
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> record(EventKind.BOOT, "locked", sync = true)
            Intent.ACTION_BOOT_COMPLETED -> record(EventKind.BOOT, "unlocked", sync = true)
        }
    }

    fun escapeStarted(complete: Boolean) =
        record(EventKind.ESCAPE_STARTED, if (complete) "complete" else "incomplete, retried on next start", sync = true)

    /** [failure]: comma-separated action ids, each with `:<exception class>` if it threw. */
    fun guardCorrectionFailed(failure: String) = record(EventKind.GUARD_CORRECTION_FAILED, failure)

    /** [what]: `<step>:<exception class>`. Synchronous: a failing foreground start can get the process killed. */
    fun guardSetupFailed(what: String) = record(EventKind.GUARD_SETUP_FAILED, what, sync = true)

    /** Only that it happened: never the PIN or its hash. */
    fun pinChanged() = record(EventKind.PIN_CHANGED, "")

    /** The admin PIN prompt was switched on ([asked]) or off. */
    fun pinPromptChanged(asked: Boolean) = record(if (asked) EventKind.PIN_PROMPT_ON else EventKind.PIN_PROMPT_OFF, "")

    /** [what]: `call_start` / `call_floor` with `:<exception class>` if it threw, or `call:unstable` (gave up). */
    fun callVolumeFailed(what: String) = record(EventKind.CALL_VOLUME_FAILED, what)

    fun maintenanceExpired() = record(EventKind.MAINTENANCE_EXPIRED, "expired or ended by reboot")

    fun buildVersion(): String =
        "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.GIT_COMMIT} ${BuildConfig.BUILD_TYPE}"
}
