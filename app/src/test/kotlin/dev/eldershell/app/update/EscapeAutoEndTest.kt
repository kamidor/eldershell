package dev.eldershell.app.update

import dev.eldershell.app.policy.EscapeAutoEndRecord
import dev.eldershell.app.policy.FakeClock
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.PolicyState
import dev.eldershell.app.policy.autoEndEscape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EscapeAutoEndTest {
    private val period = UpdateProbation.PERIOD_MILLIS

    /** Nobody uses the phone: Device Owner, no maintenance, no call for long, screen off, 03:00 in the window. */
    private val quiet = GateInputs(
        deviceOwner = true,
        escaped = true,
        maintenance = false,
        userUnlocked = true,
        callActive = false,
        minutesSinceCall = 60,
        callSeen = true,
        freeBytes = 1L shl 40,
        batteryPercent = 80,
        charging = true,
        minutesSinceBoot = 600,
        localMinuteOfDay = 3 * 60,
        window = NightWindow(2, 5),
        screenOn = false,
    )

    private val ends = EscapeAutoEndInputs(
        escaped = true,
        escapeVersion = 5,
        installed = 6,
        probationCode = 6,
        probationCrashes = 0,
        bad = emptyList(),
        probationPeriod = ProbationPeriod.OVER_IN_ONE_BOOT,
        lastAutoEndTo = null,
        crashedVersion = 5,
        settingsReadable = true,
        gate = quiet,
    )

    @Test
    fun everyConditionHoldsTheEscape() {
        assertNull(EscapeAutoEnd.decide(ends))
        val cases = mapOf(
            "not_escaped" to listOf(ends.copy(escaped = false), ends.copy(escaped = null)),
            "no_version_recorded" to listOf(ends.copy(escapeVersion = null)),
            "not_higher" to listOf(ends.copy(installed = 5, probationCode = 5), ends.copy(escapeVersion = 6)),
            "not_self_installed" to listOf(ends.copy(probationCode = null), ends.copy(probationCode = 4)),
            "bad" to listOf(ends.copy(bad = listOf(3, 6))),
            "crashed" to listOf(ends.copy(probationCrashes = 1), ends.copy(probationCrashes = null)),
            "probation_not_over" to ProbationPeriod.entries.filter { it != ProbationPeriod.OVER_IN_ONE_BOOT }
                .map { ends.copy(probationPeriod = it) },
            "ended_once_already" to listOf(ends.copy(lastAutoEndTo = 6)),
            // A crash of 6 at any time, also after its probation, disqualifies it.
            "crash_record_missing" to listOf(ends.copy(crashedVersion = null)),
            "settings_unreadable" to listOf(ends.copy(settingsReadable = false)),
            // Also while "Remove Device Owner" is under way.
            "not_device_owner" to listOf(
                gate { deviceOwner = false },
                gate { deviceOwner = null },
                ends.copy(gate = quiet.copy(releasingDeviceOwner = true)),
                ends.copy(gate = quiet.copy(releasingDeviceOwner = null)),
            ),
            "maintenance" to listOf(gate { maintenance = true }, gate { maintenance = null }),
            "call_active" to listOf(gate { callActive = true }, gate { callActive = null }),
            "call_recent" to listOf(gate { minutesSinceCall = 4 }, gate { minutesSinceCall = null }),
            UpdateGate.CALL_UNKNOWN to listOf(gate { minutesSinceCall = 2; callSeen = false }),
            "screen_on" to listOf(gate { screenOn = true }, gate { screenOn = null }),
            "outside_window" to listOf(gate { localMinuteOfDay = 12 * 60 }, gate { localMinuteOfDay = null }),
        )
        assertEquals("crashed", EscapeAutoEnd.decide(ends.copy(crashedVersion = 6)))
        assertEquals("crashed", EscapeAutoEnd.decide(ends.copy(crashedVersion = 7)))
        for ((reason, inputs) in cases) {
            for (i in inputs) assertEquals(i.toString(), reason, EscapeAutoEnd.decide(i))
        }
        assertNull(EscapeAutoEnd.decide(ends.copy(lastAutoEndTo = 5)))
        assertNull(EscapeAutoEnd.decide(ends.copy(gate = quiet.copy(minutesSinceCall = 5, callSeen = false))))
        // The escape-end job looks once more within the job when only the quiet time held it back.
        for (held in listOf(gate { minutesSinceCall = 2 }, gate { minutesSinceCall = 2; callSeen = false })) {
            val outcome = UpdateOutcome(UpdateOutcome.Kind.BLOCKED, EscapeAutoEnd.decide(held)!!)
            assertEquals(3L * 60_000 + ScheduledRun.MARGIN_MILLIS, ScheduledRun.retryDelayMillis(outcome, 2, 0))
        }
    }

    /** [ends] with its gate changed by [change]. */
    private fun gate(change: GateBuilder.() -> Unit): EscapeAutoEndInputs =
        ends.copy(gate = GateBuilder(quiet).apply(change).build())

    private class GateBuilder(private val base: GateInputs) {
        var deviceOwner = base.deviceOwner
        var maintenance = base.maintenance
        var callActive = base.callActive
        var minutesSinceCall = base.minutesSinceCall
        var callSeen = base.callSeen
        var screenOn = base.screenOn
        var localMinuteOfDay = base.localMinuteOfDay

        fun build() = base.copy(
            deviceOwner = deviceOwner,
            maintenance = maintenance,
            callActive = callActive,
            minutesSinceCall = minutesSinceCall,
            callSeen = callSeen,
            screenOn = screenOn,
            localMinuteOfDay = localMinuteOfDay,
        )
    }

    @Test(timeout = 10_000)
    fun theProbationsOwnTimeRuleWithProofOnlyWithinOneBoot() {
        val store = FakeStore()
        assertEquals(ProbationPeriod.UNKNOWN, UpdateProbation.period(store, 0, 0, 4))
        store.values.putAll(UpdateProbation.startValues(6, 1_000, 1_000, 4, 0))
        assertEquals(ProbationPeriod.RUNNING, UpdateProbation.period(store, 1_000, 1_000 + period - 1, 4))
        assertEquals(ProbationPeriod.OVER_IN_ONE_BOOT, UpdateProbation.period(store, 0, 1_000 + period, 4))
        // After a reboot only the wall clock is left: running, over (no proof), or implausible.
        assertEquals(ProbationPeriod.RUNNING, UpdateProbation.period(store, 1_000 + period - 1, 5, 5))
        assertEquals(ProbationPeriod.OVER_BY_WALL_CLOCK, UpdateProbation.period(store, 1_000 + period, 5, 5))
        assertEquals(ProbationPeriod.CLOCK_BEHIND, UpdateProbation.period(store, -10 * period, 5, 5))
        assertEquals(ProbationPeriod.OVER_BY_WALL_CLOCK, UpdateProbation.period(store, 1_000 + period, 5, null))
        // The snapshot is read under the probation lock: not while another thread holds it.
        val held = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val holder = Thread {
            UpdateProbation.LOCK.lock()
            try {
                held.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                UpdateProbation.LOCK.unlock()
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            held.await()
            assertNull(UpdateProbation.snapshot(store, 0, 1_000 + period, 4, waitMillis = 50))
        } finally {
            release.countDown()
            holder.join(5_000)
        }
        assertEquals(
            ProbationSnapshot(6, 0, emptyList(), ProbationPeriod.OVER_IN_ONE_BOOT),
            UpdateProbation.snapshot(store, 0, 1_000 + period, 4),
        )
        store.values[Updater.CRASHED_VERSION] = 6L
        assertEquals(6L, UpdateProbation.snapshot(store, 0, 1_000 + period, 4)?.crashedVersion)
    }

    @Test
    fun theEscapeRecordsItsVersionWithTheMarkOrNone() {
        val store = FakeStore()
        val state = PolicyState(store, FakeClock(0, 1), 60_000)
        assertTrue(state.setEscaped(true, 5))
        assertEquals(5L, state.escapeVersion())
        // A second escape (while escaped) records the version that crashed now.
        assertTrue(state.setEscaped(true, 6))
        assertEquals(6L, state.escapeVersion())
        assertTrue(state.setEscaped(false))
        assertNull(state.escapeVersion())
        assertNull(store.values["crash_escape_version"])
        // The combined write fails: still escaped, but without a version, never a stale one.
        state.setEscaped(true, 5)
        val noBatch = object : KeyValueStore by store {
            override fun putAll(values: Map<String, Any>) = false
        }
        val broken = PolicyState(noBatch, FakeClock(0, 1), 60_000)
        assertTrue(broken.setEscaped(true, 7))
        assertTrue(broken.isEscaped())
        assertNull(broken.escapeVersion())
    }

    @Test
    fun anUnreadableMaintenanceStateIsUnknownNotOff() {
        val store = FakeStore()
        val clock = FakeClock(10_000, 1)
        val state = PolicyState(store, clock, 60_000)
        assertEquals(false, state.maintenanceActiveOrUnknown())
        assertTrue(state.startMaintenance())
        assertEquals(true, state.maintenanceActiveOrUnknown())
        // The boot count cannot be read: unknown (isMaintenanceActive reads it as off).
        clock.boot = null
        assertNull(state.maintenanceActiveOrUnknown())
        assertFalse(state.isMaintenanceActive())
        // The store throws: unknown.
        val throwing = PolicyState(dev.eldershell.app.policy.ThrowingStore(), FakeClock(0, 1), 60_000)
        assertNull(throwing.maintenanceActiveOrUnknown())
        // A store like the real one reads an unreadable entry as missing (null) instead of
        // throwing. A window of the wrong type, or a store that is not available, is still unknown, not off.
        clock.boot = 1
        store.values["maintenance_deadline_elapsed"] = "garbage"
        assertNull(state.maintenanceActiveOrUnknown())
        assertTrue("an unreadable entry stays for the next normal read", "maintenance_deadline_elapsed" in store.values)
        store.values.clear()
        store.unavailable = true
        assertNull(state.maintenanceActiveOrUnknown())
        store.unavailable = false
        assertEquals(false, state.maintenanceActiveOrUnknown())
    }

    @Test
    fun anAutomaticEndOnlyWithEverythingReadableAndOnlyOnceStored() {
        // Device Owner, readable settings, and the end of the escape stored; a failed store
        // (SharedPreferences keeps the change in memory) re-marks the escape and re-applies nothing.
        val store = MemoryOnFailureStore()
        val state = PolicyState(store, FakeClock(0, 1), 60_000)
        val ops = Ops()
        state.setEscaped(true, 5)
        assertFalse(autoEndEscape(state, ops.copy(owner = false), 4, 6, 100))
        assertFalse(autoEndEscape(state, ops.copy(owner = false), 5, 6, 100))
        assertFalse(autoEndEscape(state, ops.copy(settings = false), 5, 6, 100))
        // Storage failing every write: the rollback fails too, but keeps the version.
        store.failWrites = true
        assertFalse(autoEndEscape(state, ops, 5, 6, 100))
        assertTrue(state.isEscaped())
        assertEquals(5L, state.escapeVersion())
        assertEquals(0, ops.enforced)
        assertNull(state.autoEnd())
        // Maintenance on, or unknown: stays.
        store.failWrites = false
        store.values["maintenance_deadline_elapsed"] = "garbage"
        assertFalse(autoEndEscape(state, ops, 5, 6, 100))
        store.values.remove("maintenance_deadline_elapsed")
        assertTrue(autoEndEscape(state, ops, 5, 6, 100))
        assertFalse(state.isEscaped())
        assertEquals(1, ops.enforced)
        assertEquals(EscapeAutoEndRecord(100, 5, 6), state.autoEnd())
    }

    @Test
    fun endingTheEscapeByHandHidesTheOldNoteButKeepsTheLoopBound() {
        // From v5 to v6 ended by itself; later 6 escapes and the admin ends it by hand.
        val store = FakeStore()
        val state = PolicyState(store, FakeClock(0, 1), 60_000)
        state.setEscaped(true, 5)
        assertTrue(autoEndEscape(state, Ops(), 5, 6, 100))
        assertEquals(EscapeAutoEndRecord(100, 5, 6), state.autoEnd())
        // Ending maintenance by hand without an escape keeps the note.
        state.startMaintenance()
        assertTrue(state.endMaintenanceAndEscape())
        assertEquals(EscapeAutoEndRecord(100, 5, 6), state.autoEnd())
        state.setEscaped(true, 6)
        assertTrue(state.endMaintenanceAndEscape())
        assertFalse(state.isEscaped())
        assertNull(state.autoEnd())
        assertEquals(6L, state.lastAutoEndTo())
    }

    private data class Ops(val owner: Boolean = true, val settings: Boolean = true) :
        dev.eldershell.app.policy.AutoEndOps {
        var enforced = 0

        override fun isDeviceOwner() = owner
        override fun settingsReadable() = settings
        override fun enforce() {
            enforced++
        }
    }

    /** Like SharedPreferences: a failed commit still changes what this process reads. */
    private class MemoryOnFailureStore : KeyValueStore {
        val values = mutableMapOf<String, Any>()
        var failWrites = false

        override fun getLong(key: String): Long? = values[key] as? Long
        override fun getString(key: String): String? = values[key] as? String
        override fun getLongOrThrow(key: String): Long? {
            val v = values[key] ?: return null
            return v as? Long ?: throw ClassCastException(key)
        }
        override fun putLong(key: String, value: Long): Boolean {
            values[key] = value
            return !failWrites
        }
        override fun putString(key: String, value: String): Boolean {
            values[key] = value
            return !failWrites
        }
        override fun putAll(values: Map<String, Any>): Boolean {
            this.values.putAll(values)
            return !failWrites
        }
        override fun remove(vararg keys: String): Boolean {
            keys.forEach { values.remove(it) }
            return !failWrites
        }
    }

    /**
     * Escape on 5; 6 installed by the update ends it after a clean probation; 6 crashes into the escape again: now 6
     * is recorded, so neither 6 nor its old clean probation ends it; only 7 after its own clean probation does.
     */
    @Test
    fun noFlipFlop() {
        val policy = PolicyState(FakeStore(), FakeClock(0, 1), 60_000)
        val updates = FakeStore()
        val elapsed = 1_000_000L
        fun install(code: Long, crashes: Long) {
            updates.values.putAll(UpdateProbation.startValues(code, 0, elapsed, 1, crashes))
        }
        fun decide(installed: Long, now: Long): String? = EscapeAutoEnd.decide(
            EscapeAutoEndInputs(
                escaped = policy.isEscaped(),
                escapeVersion = policy.escapeVersion(),
                installed = installed,
                probationCode = updates.values[Updater.PROBATION_CODE] as Long?,
                probationCrashes = updates.values[Updater.PROBATION_CRASHES] as Long?,
                bad = UpdateProbation.parseBad(updates.values[Updater.BAD] as String?),
                probationPeriod = UpdateProbation.period(updates, 0, now, 1),
                lastAutoEndTo = policy.lastAutoEndTo(),
                crashedVersion = updates.values[Updater.CRASHED_VERSION] as Long?,
                settingsReadable = true,
                gate = quiet,
            ),
        )
        fun end(from: Long, to: Long) {
            assertTrue(policy.setEscaped(false))
            assertTrue(policy.setAutoEnd(EscapeAutoEndRecord(0, from, to)))
        }
        policy.setEscaped(true, 5)
        updates.values[Updater.CRASHED_VERSION] = 5L
        install(6, 0)
        assertEquals("probation_not_over", decide(6, elapsed + period - 1))
        assertNull(decide(6, elapsed + period))
        end(5, 6)
        assertEquals("not_escaped", decide(6, elapsed + period + 1))
        // 6 crashes into the escape again after its probation: the escape now records 6.
        policy.setEscaped(true, 6)
        updates.values[Updater.CRASHED_VERSION] = 6L
        for (later in listOf(1L, period, 10 * period)) assertEquals("not_higher", decide(6, elapsed + period + later))
        // 7 crashed during its probation: stays.
        install(7, 1)
        assertEquals("crashed", decide(7, elapsed + period))
        // 7 crashed once after its probation (not counted there): stays as well.
        install(7, 0)
        updates.values[Updater.CRASHED_VERSION] = 7L
        assertEquals("crashed", decide(7, elapsed + period))
        // 7 again with a clean probation (a fresh install of the same code is not possible; a new one, 8):
        install(8, 0)
        assertNull(decide(8, elapsed + period))
        end(6, 8)
        assertFalse(policy.isEscaped())
    }

    @Test
    fun whatFollowsAnEndOrARelease() {
        // After an automatic end the guard's tick retries a partial re-apply; the job goes
        // with the escape, and with Device Owner.
        val log = mutableListOf<String>()
        val effects = object : EscapeFollowUp.Effects {
            override fun syncJob(escaped: Boolean) {
                log += "job:$escaped"
            }

            override fun startGuard(reason: String) {
                log += "guard"
            }
        }
        EscapeFollowUp.afterAutoEnd(effects)
        assertEquals(listOf("job:false", "guard"), log)
        log.clear()
        EscapeFollowUp.afterManualEnd(stillEscaped = false, effects)
        EscapeFollowUp.afterManualEnd(stillEscaped = true, effects)
        EscapeFollowUp.afterRelease(released = false, effects)
        EscapeFollowUp.afterRelease(released = true, effects)
        assertEquals(listOf("job:false", "job:true", "job:false"), log)
    }

    @Test
    fun theEscapeEndJobIsKeptOnlyWhileEscapedAndNotDefinitelyWithoutDeviceOwner() {
        assertTrue(EscapeFollowUp.jobWanted(escaped = true, owner = true))
        // Unknown owner state: kept, the job's own run decides again.
        assertTrue(EscapeFollowUp.jobWanted(escaped = true, owner = null))
        // An escape flag left over after "Remove Device Owner".
        assertFalse(EscapeFollowUp.jobWanted(escaped = true, owner = false))
        assertFalse(EscapeFollowUp.jobWanted(escaped = false, owner = true))
    }
}
