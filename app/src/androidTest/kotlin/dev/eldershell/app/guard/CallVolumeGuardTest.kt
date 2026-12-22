package dev.eldershell.app.guard

import android.media.AudioManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import java.util.concurrent.Executor

/**
 * The call volume guard's Android wiring on the UI test emulator. No call is placed: the emulator is in normal audio
 * mode, so the guard must read it, decide "nothing to do" and never ask for another check. What it does in a call is
 * the tracker's JVM tests and the acceptance script's check 11d.
 */
@RunWith(AndroidJUnit4::class)
class CallVolumeGuardTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val am = app.getSystemService(AudioManager::class.java)

    @Test
    fun aCheckOutsideACallDoesNothingAndNeverThrows() {
        assumeTrue("the emulator is in a call", am.mode == AudioManager.MODE_NORMAL)
        val rechecks = mutableListOf<Long>()
        val guard = CallVolumeGuard(app) { rechecks += it }
        repeat(3) { guard.check(am, SystemClock.elapsedRealtime()) }
        assertEquals(emptyList<Long>(), rechecks)
        assertFalse(CallVolumeGuard.inCall)
        assertFalse(CallVolumeGuard.gaveUpThisCall)
    }

    @Test
    fun aCheckOnTheMainThreadStartsTheSettingsPreloadAndStillDoesNothing() {
        assumeTrue("the emulator is in a call", am.mode == AudioManager.MODE_NORMAL)
        val rechecks = mutableListOf<Long>()
        val guard = CallVolumeGuard(app) { rechecks += it }
        // The first read on the main thread has no settings yet (null) and asks for the preload: no action.
        instrumentation.runOnMainSync { guard.check(am, SystemClock.elapsedRealtime()) }
        instrumentation.runOnMainSync { guard.check(am, SystemClock.elapsedRealtime()) }
        assertEquals(emptyList<Long>(), rechecks)
        assertFalse(CallVolumeGuard.inCall)
    }

    @Test
    fun theRouteListenerCanBeAddedAndTakenAwayAgain() {
        val guard = CallVolumeGuard(app) {}
        val direct = Executor { it.run() }
        guard.registerRouteListener(am, direct) {}
        guard.stop(am)
        // Once the listener is gone, and with no listener or no audio service at all, stopping is still fine.
        guard.stop(am)
        guard.stop(null)
        CallVolumeGuard(app) {}.stop(null)
        assertFalse(CallVolumeGuard.inCall)
        assertFalse(CallVolumeGuard.gaveUpThisCall)
    }

    @Test
    fun theRecordOfThisPhoneIsReadableAndAFreshGuardDoesNotChangeIt() {
        val before = callVolumeRecord(app).snapshot()
        val guard = CallVolumeGuard(app) {}
        guard.check(am, SystemClock.elapsedRealtime())
        assertEquals(before, callVolumeRecord(app).snapshot())
    }
}
