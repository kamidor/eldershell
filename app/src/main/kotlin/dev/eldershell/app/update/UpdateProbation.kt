package dev.eldershell.app.update

import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.policy.BootClock
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.SafeClock
import dev.eldershell.app.policy.lockForEscape
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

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
