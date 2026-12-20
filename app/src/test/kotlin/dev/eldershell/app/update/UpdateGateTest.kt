package dev.eldershell.app.update

import dev.eldershell.app.Config
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateGateTest {
    private val size = 30L * 1024 * 1024
    private val open = GateInputs(
        deviceOwner = true,
        escaped = false,
        maintenance = false,
        userUnlocked = true,
        callActive = false,
        minutesSinceCall = 60,
        freeBytes = 1L shl 33,
        batteryPercent = 80,
        minutesSinceBoot = 600,
        localMinuteOfDay = 3 * 60,
        window = NightWindow(2, 5),
        screenOn = false,
    )

    private fun auto(i: GateInputs) = UpdateGate.evaluate(i, size, manual = false)
    private fun manual(i: GateInputs) = UpdateGate.evaluate(i, size, manual = true)

    @After
    fun reset() = CallQuiet.resetForTest()

    @Test
    fun openWhenEverythingHolds() {
        assertNull(auto(open))
        assertNull(manual(open))
    }

    @Test
    fun aDeviceOwnerReleaseUnderWayBlocksEveryRun() {
        // An install would end the process in the middle of "Remove Device Owner".
        for (releasing in listOf(true, null)) {
            val i = open.copy(releasingDeviceOwner = releasing)
            assertEquals("not_device_owner", auto(i))
            assertEquals("not_device_owner", manual(i))
            assertEquals("not_device_owner", UpdateGate.evaluate(i, 0, manual = true, downloaded = true, staged = true))
        }
        assertNull(auto(open.copy(releasingDeviceOwner = false)))
    }

    @Test
    fun theStagedCopyLeavesOutOnlyTheStorageRule() {
        val full = open.copy(freeBytes = 0)
        assertEquals("storage_low", UpdateGate.evaluate(full, size, manual = false, downloaded = true))
        assertNull(UpdateGate.evaluate(full, size, manual = false, downloaded = true, staged = true))
        assertNull(UpdateGate.evaluate(full, size, manual = true, downloaded = true, staged = true))
        assertEquals(
            "screen_on",
            UpdateGate.evaluate(full.copy(screenOn = true), size, manual = false, downloaded = true, staged = true),
        )
        assertNull(
            UpdateGate.evaluate(full.copy(screenOn = true), size, manual = true, downloaded = true, staged = true),
        )
        assertEquals(
            "battery_low",
            UpdateGate.evaluate(full.copy(batteryPercent = 1), size, manual = true, downloaded = true, staged = true),
        )
    }

    @Test
    fun theReleaseSignalIsSetOnlyWhileAReleaseRuns() {
        val release = dev.eldershell.app.policy.DeviceOwnerRelease
        assertFalse(release.inProgress())
        assertTrue(release.during { release.inProgress() })
        try {
            release.during { throw IllegalStateException("release failed") }
        } catch (expected: IllegalStateException) {
        }
        assertFalse(release.inProgress())
    }

    @Test
    fun theEscapesAutomaticEndSeesNoOwnerWhileAReleaseRuns() {
        // The policy side of the automatic end (`PolicyApplier.endEscapeAutomatically`).
        val release = dev.eldershell.app.policy.DeviceOwnerRelease
        assertTrue(release.ownerUnlessReleasing { true })
        assertFalse(release.ownerUnlessReleasing { null })
        assertFalse(release.during { release.ownerUnlessReleasing { true } })
    }

    @Test
    fun theCrashEscapeDoesNotBlock() {
        // Owner decision: an update is the way out of a crashing version, automatic and "Update now" alike.
        for (escaped in listOf(true, null)) {
            assertNull(UpdateGate.evaluate(open.copy(escaped = escaped), 1000, manual = false))
            assertNull(UpdateGate.evaluate(open.copy(escaped = escaped), 1000, manual = true))
        }
        // Maintenance mode still does.
        assertEquals("maintenance", UpdateGate.evaluate(open.copy(escaped = true, maintenance = true), 1000, false))
    }

    @Test
    fun alwaysBlocking() {
        val cases = mapOf(
            open.copy(deviceOwner = false) to "not_device_owner",
            open.copy(deviceOwner = null) to "not_device_owner",
            open.copy(maintenance = true) to "maintenance",
            open.copy(maintenance = null) to "maintenance",
            open.copy(userUnlocked = false) to "locked",
            open.copy(userUnlocked = null) to "locked",
            open.copy(callActive = true) to "call_active",
            open.copy(callActive = null) to "call_active",
            open.copy(minutesSinceCall = Config.UPDATE_CALL_QUIET_MINUTES - 1L) to "call_recent",
            open.copy(minutesSinceCall = null) to "call_recent",
            open.copy(freeBytes = 3 * size + UpdateGate.RESERVE_BYTES - 1) to "storage_low",
            open.copy(freeBytes = null) to "storage_low",
            open.copy(batteryPercent = null) to "battery_unknown",
            open.copy(batteryPercent = Config.UPDATE_BATTERY_MIN_PERCENT - 1) to "battery_low",
        )
        for ((inputs, reason) in cases) {
            assertEquals(reason, auto(inputs))
            assertEquals(reason, manual(inputs))
        }
        assertNull(manual(open.copy(minutesSinceCall = Config.UPDATE_CALL_QUIET_MINUTES.toLong())))
    }

    @Test
    fun automaticOnlyConditionsAreOverriddenByUpdateNow() {
        val cases = mapOf(
            open.copy(minutesSinceBoot = Config.UPDATE_BOOT_DELAY_MINUTES - 1L) to "boot_delay",
            open.copy(minutesSinceBoot = null) to "boot_delay",
            open.copy(localMinuteOfDay = 5 * 60) to "outside_window",
            open.copy(localMinuteOfDay = null) to "outside_window",
            open.copy(screenOn = true) to "screen_on",
            open.copy(screenOn = null) to "screen_on",
        )
        for ((inputs, reason) in cases) {
            assertEquals(reason, auto(inputs))
            assertNull(reason, manual(inputs))
        }
    }

    @Test
    fun oneBatteryThresholdForEveryInstallChargingOrNot() {
        // Owner decision: the phones are not charged at night, so the charger is no condition; 30 % for every install.
        assertEquals(30, Config.UPDATE_BATTERY_MIN_PERCENT)
        val at30 = open.copy(batteryPercent = 30)
        val at29 = open.copy(batteryPercent = 29)
        assertNull(auto(at30))
        assertNull(manual(at30))
        assertEquals("battery_low", auto(at29))
        assertEquals("battery_low", manual(at29))
    }

    @Test
    fun nightWindow() {
        val w = NightWindow(2, 5)
        assertFalse(w.contains(119))
        assertTrue(w.contains(120))
        assertTrue(w.contains(299))
        assertFalse(w.contains(300))
        val wrap = NightWindow(23, 4)
        assertTrue(wrap.contains(23 * 60))
        assertTrue(wrap.contains(0))
        assertTrue(wrap.contains(239))
        assertFalse(wrap.contains(240))
        assertFalse(wrap.contains(22 * 60 + 59))
    }

    @Test
    fun noCallSeenSinceTheStartIsItsOwnReason() {
        assertEquals("call_recent", UpdateGate.evaluate(open.copy(minutesSinceCall = 2), 1000, manual = true))
        assertEquals(
            UpdateGate.CALL_UNKNOWN,
            UpdateGate.evaluate(open.copy(minutesSinceCall = 2, callSeen = false), 1000, manual = true),
        )
        assertEquals(
            "call_recent",
            UpdateGate.evaluate(open.copy(minutesSinceCall = null, callSeen = false), 1000, true),
        )
        assertNull(UpdateGate.evaluate(open.copy(minutesSinceCall = 5, callSeen = false), 1000, manual = true))
        // What CallQuiet reports.
        assertFalse(CallQuiet.callSeen())
        CallQuiet.listening(0, 60_000)
        assertFalse(CallQuiet.callSeen())
        CallQuiet.noteMode(2, 120_000)
        assertTrue(CallQuiet.callSeen())
        CallQuiet.listening(3, 600_000)
        assertTrue(CallQuiet.callSeen())
    }

    @Test
    fun callQuiet() {
        val min = 60_000L
        assertNull(CallQuiet.minutesSinceCall(0))
        CallQuiet.listening(0, 1 * min)
        assertEquals(0L, CallQuiet.minutesSinceCall(1 * min))
        assertEquals(9L, CallQuiet.minutesSinceCall(10 * min))
        // A 10-minute call: 0 during it, and the quiet time counts from its END, not its start.
        CallQuiet.noteMode(2, 10 * min)
        assertEquals(0L, CallQuiet.minutesSinceCall(19 * min))
        CallQuiet.noteMode(0, 20 * min)
        assertEquals(0L, CallQuiet.minutesSinceCall(20 * min + 1_000))
        assertEquals(4L, CallQuiet.minutesSinceCall(24 * min + 59_000))
        assertEquals(5L, CallQuiet.minutesSinceCall(25 * min))
        // Normal again without a call in between does not restart it.
        CallQuiet.noteMode(0, 26 * min)
        assertEquals(6L, CallQuiet.minutesSinceCall(26 * min))
        // A VoIP call switching modes (in communication, then in call) is one call.
        CallQuiet.noteMode(3, 30 * min)
        CallQuiet.noteMode(2, 31 * min)
        assertEquals(0L, CallQuiet.minutesSinceCall(40 * min))
        CallQuiet.noteMode(0, 41 * min)
        assertEquals(2L, CallQuiet.minutesSinceCall(43 * min))
        // The updater itself saw a call (Telecom, a SIM): at least then.
        CallQuiet.noteCall(43 * min)
        assertEquals(0L, CallQuiet.minutesSinceCall(43 * min))
        CallQuiet.stopped()
        assertNull(CallQuiet.minutesSinceCall(90 * min))
        // Registered during a call (mode not normal): a call until it ends.
        CallQuiet.listening(3, 100 * min)
        assertEquals(0L, CallQuiet.minutesSinceCall(120 * min))
        CallQuiet.noteMode(0, 121 * min)
        assertEquals(4L, CallQuiet.minutesSinceCall(125 * min + 30_000))
        // An unreadable mode counts as a call.
        CallQuiet.listening(null, 200 * min)
        assertEquals(0L, CallQuiet.minutesSinceCall(230 * min))
    }

    /** Registering the mode listener with a call starting or ending at that moment. */
    private class FakeModes(var mode: Int = 0) : CallQuietObserver.ModeSource {
        var listener: ((Int) -> Unit)? = null
        var removed = 0
        var failMode = false
        var duringRead: (() -> Unit)? = null

        override fun add(onMode: (Int) -> Unit) {
            listener = onMode
        }
        override fun remove() {
            removed++
            listener = null
        }
        override fun mode(): Int {
            if (failMode) throw IllegalStateException("audio")
            val m = mode
            duringRead?.invoke()
            return m
        }
    }

    @Test
    fun theObserverIsRegisteredOnlyWithItsModeRead() {
        val min = 60_000L
        CallQuietObserver.resetForTest()
        val modes = FakeModes().apply { failMode = true }
        assertFalse(CallQuietObserver.register(modes, { 1 * min }))
        assertEquals(1, modes.removed)
        assertNull(CallQuiet.minutesSinceCall(2 * min))
        // The next try registers.
        modes.failMode = false
        assertTrue(CallQuietObserver.register(modes, { 1 * min }))
        assertEquals(1L, CallQuiet.minutesSinceCall(2 * min))
        assertTrue(CallQuietObserver.register(FakeModes(2), { 3 * min }))
        assertEquals(2L, CallQuiet.minutesSinceCall(3 * min))
        CallQuietObserver.resetForTest()
    }

    @Test
    fun aCallStartingOrEndingWhileTheListenerIsRegisteredIsNotLost() {
        val min = 60_000L
        // A call starts right after the mode (normal) was read: still a call ten minutes later.
        CallQuietObserver.resetForTest()
        CallQuiet.resetForTest()
        val starting = FakeModes(0)
        starting.duringRead = { starting.listener!!.invoke(2) }
        var now = 10 * min
        assertTrue(CallQuietObserver.register(starting) { now })
        now = 20 * min
        assertEquals(0L, CallQuiet.minutesSinceCall(now))
        starting.listener!!.invoke(0)
        assertEquals(5L, CallQuiet.minutesSinceCall(25 * min))
        // A call ends right after the mode (in a call) was read: not a call forever.
        CallQuietObserver.resetForTest()
        CallQuiet.resetForTest()
        val ending = FakeModes(2)
        ending.duringRead = { ending.listener!!.invoke(0) }
        now = 30 * min
        assertTrue(CallQuietObserver.register(ending) { now })
        assertEquals(10L, CallQuiet.minutesSinceCall(40 * min))
        CallQuietObserver.resetForTest()
    }
}
