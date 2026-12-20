package dev.eldershell.app.update

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** The call quiet time is watched from the process start, without the volume guard, and registering again is harmless. */
@RunWith(AndroidJUnit4::class)
class CallQuietObserverTest {
    @Test
    fun watchingStartsWithTheProcessAndEnsureIsIdempotent() {
        // Application.onCreate already registered the listener in this process (the guard is not involved).
        assertNotNull(CallQuiet.minutesSinceCall(SystemClock.elapsedRealtime()))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        CallQuietObserver.ensure(context)
        CallQuietObserver.ensure(context)
        assertNotNull(CallQuiet.minutesSinceCall(SystemClock.elapsedRealtime()))
    }
}
