package dev.eldershell.app.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import dev.eldershell.app.policy.DeviceProtectedStore
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.ReceiverWork
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.policy.logWarning
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * One earlier end of this app's process as Android recorded it (`ApplicationExitInfo`), of a kind the event log
 * records. [timestampMillis]: wall clock of the exit; [status]: the signal of a native crash; [importance]: the
 * process importance at the exit; [cause]: a fixed token for an ANR ([ProcessExits.anrCause]), never the system's text.
 */
data class ProcessExit(
    val timestampMillis: Long,
    val kind: EventKind,
    val status: Int,
    val importance: Int,
    val cause: String? = null,
)

/**
 * Records ANRs and native crashes of earlier processes in the event log, each once, at the next process start: the
 * crash handler only sees uncaught Kotlin/Java exceptions. They are recorded and reported only; they do not count
 * towards the crash-loop escape or an update's trial. The newest exit time handled is kept in [store]; only later
 * exits are recorded. The first run (nothing kept yet) records nothing and only remembers the newest exit, so
 * exits from before this version are not reported. Limit: an exit with a wall time at or before the kept one (the
 * clock set back) is never recorded. Plain Kotlin; never throws.
 */
class ProcessExitRecorder(store: KeyValueStore, private val record: (EventKind, String) -> Unit) {
    private val store = SafeStore(store)

    /** [exits] in any order. Returns the number recorded. */
    fun handle(exits: List<ProcessExit>): Int = try {
        val newest = exits.maxOfOrNull { it.timestampMillis } ?: 0L
        val seen = store.getLong(SEEN_UNTIL)
        val fresh = if (seen == null) emptyList() else exits.filter { it.timestampMillis > seen }
        when {
            seen != null && fresh.isEmpty() -> 0
            // First the mark, then the entries: a mark that cannot be stored records nothing, so a start that keeps
            // failing to store it never alerts about the same exit again and again.
            !store.putLong(SEEN_UNTIL, maxOf(newest, seen ?: 0L)) -> {
                logWarning("process exits: mark not stored, nothing recorded")
                0
            }
            else -> {
                val recorded = fresh.sortedBy { it.timestampMillis }.takeLast(MAX_RECORDED)
                for (exit in recorded) record(exit.kind, ProcessExits.message(exit))
                recorded.size
            }
        }
    } catch (t: Throwable) {
        logWarning("process exits: not recorded (${t.javaClass.simpleName})")
        0
    }

    companion object {
        const val SEEN_UNTIL = "exits_seen_until_wall"

        /** At most this many per start (the newest): a burst of ANRs is a few entries, not the whole log. */
        const val MAX_RECORDED = 5
    }
}

/** The event message of an exit, and the ANR cause as a fixed token. Plain Kotlin. */
object ProcessExits {
    /** `at=<exit time, UTC> [cause=<token>|signal=<n>] importance=<n>`. */
    fun message(exit: ProcessExit): String = buildString {
        append("at=").append(utc(exit.timestampMillis))
        when (exit.kind) {
            EventKind.ANR -> append(" cause=").append(exit.cause ?: UNKNOWN)
            EventKind.NATIVE_CRASH -> append(" signal=").append(exit.status)
            else -> {}
        }
        append(" importance=").append(exit.importance)
    }

    /**
     * What the system's ANR text says timed out, as a token (`input`, `service`, `broadcast`, `provider`,
     * `foreground_service`, `other`, `unknown`): the text itself can name windows and is never recorded.
     */
    fun anrCause(description: String?): String {
        val d = description?.lowercase() ?: return UNKNOWN
        return when {
            "input dispatching timed out" in d -> "input"
            "startforeground" in d -> "foreground_service"
            "executing service" in d -> "service"
            "broadcast of" in d -> "broadcast"
            "contentprovider" in d -> "provider"
            else -> "other"
        }
    }

    private fun utc(millis: Long): String = try {
        Instant.ofEpochMilli(millis).truncatedTo(ChronoUnit.SECONDS).toString()
    } catch (e: Exception) {
        millis.toString()
    }

    private const val UNKNOWN = "unknown"
}

/** Android wiring of [ProcessExitRecorder]: reads the exit history once per process start, off the main thread. */
object ProcessExitWork {
    /** How many of the newest exits of any reason are read; enough for a few starts' worth. */
    private const val READ_MAX = 16

    /** Queues the check on the receivers' thread and returns at once. Never throws. */
    fun recordLater(context: Context) {
        try {
            val app = context.applicationContext ?: context
            ReceiverWork.serial.execute {
                try {
                    // Each entry is on disk before this returns: the mark is stored first, so an entry still
                    // queued when this process dies would be lost for good.
                    ProcessExitRecorder(DeviceProtectedStore(app, "process_exits")) { kind, message ->
                        Events.record(kind, message, sync = true)
                    }.handle(read(app))
                } catch (t: Throwable) {
                    logWarning("process exits: check failed (${t.javaClass.simpleName})")
                }
            }
        } catch (t: Throwable) {
            logWarning("process exits: check not queued (${t.javaClass.simpleName})")
        }
    }

    private fun read(app: Context): List<ProcessExit> {
        val am = app.getSystemService(ActivityManager::class.java) ?: return emptyList()
        return am.getHistoricalProcessExitReasons(app.packageName, 0, READ_MAX).mapNotNull { info ->
            val kind = when (info.reason) {
                ApplicationExitInfo.REASON_ANR -> EventKind.ANR
                ApplicationExitInfo.REASON_CRASH_NATIVE -> EventKind.NATIVE_CRASH
                else -> return@mapNotNull null
            }
            ProcessExit(
                timestampMillis = info.timestamp,
                kind = kind,
                status = info.status,
                importance = info.importance,
                cause = if (kind == EventKind.ANR) ProcessExits.anrCause(info.description) else null,
            )
        }
    }
}
