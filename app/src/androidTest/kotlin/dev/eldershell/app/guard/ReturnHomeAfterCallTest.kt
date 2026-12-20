package dev.eldershell.app.guard

import android.app.Activity
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.HomeActivity
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.Events
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.settings.DeviceSettingsStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The wiring of [ReturnHomeAfterCall] with a real handler and the real activity start. The call is simulated by
 * feeding audio modes and Telecom's state; the test device is no Device Owner, so the real conditions must refuse,
 * and the start path is checked with conditions that allow it.
 */
@RunWith(AndroidJUnit4::class)
class ReturnHomeAfterCallTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var mode: Int? = AudioModes.NORMAL

    @Volatile private var telecom: Boolean? = false
    private var monitor: Instrumentation.ActivityMonitor? = null
    private var subject: ReturnHomeAfterCall? = null

    /** Every condition allows the start. */
    private open class Allowed : ReturnHomeConditions {
        override fun enabled(): Boolean? = true
        override fun adminOpen() = ReturnHomeSignals.adminOpen
        override fun homeInFront() = false
        override fun lastOwnActionAt(): Long? = ReturnHomeSignals.lastOwnActionAt.takeIf { it > 0 }
        override fun crashEscape() = false
        override fun maintenance() = false
        override fun deviceOwner() = true
        override fun homeIsOurs() = true
        override fun callActive(): Boolean? = false
        override fun interactive() = true
        override fun keyguardLocked() = false
        override fun userUnlocked() = true
        override fun emergencyCallback(): Boolean? = false
    }

    /** Allows everything but the user's presence, which the test switches. */
    private class Presence : Allowed() {
        @Volatile var screenOn = false

        @Volatile var locked = false

        @Volatile var enabled: Boolean? = true
        override fun enabled(): Boolean? = enabled
        override fun interactive() = screenOn
        override fun keyguardLocked() = locked
    }

    /** Intercepts the start and keeps its intent. */
    private class Capture : Instrumentation.ActivityMonitor() {
        @Volatile var intent: Intent? = null
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.component?.className != HomeActivity::class.java.name) return null
            this.intent = intent
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }

    private fun screen(r: ReturnHomeAfterCall, action: String) =
        instrumentation.runOnMainSync { r.onScreenEvent(action) }

    @Before
    fun setUp() {
        skipped = 0L
        ReturnHomeSignals.lastOutcome = null
        ReturnHomeSignals.clearPending()
        ReturnHomeSignals.adminOpen = false
        ReturnHomeSignals.pickerOpen = false
    }

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { subject?.stop() }
        monitor?.let(instrumentation::removeMonitor)
        ReturnHomeSignals.clearPending()
        ReturnHomeSignals.adminOpen = false
        ReturnHomeSignals.pickerOpen = false
    }

    /** The wiring's clock: the real one plus [skipped] (deep sleep that the handler does not see). */
    @Volatile private var skipped = 0L

    private fun clock() = SystemClock.elapsedRealtime() + skipped

    private fun create(
        override: (() -> ReturnHomeConditions)?,
        ctx: Context = context,
        start: Boolean = true,
    ): ReturnHomeAfterCall {
        lateinit var r: ReturnHomeAfterCall
        instrumentation.runOnMainSync {
            r = ReturnHomeAfterCall(ctx, handler, PolicyApplier(context), { mode }, { telecom }, override, ::clock)
            if (start) r.start()
        }
        subject = r
        return r
    }

    private fun feed(r: ReturnHomeAfterCall, m: Int, inCall: Boolean = m != AudioModes.NORMAL) {
        mode = m
        telecom = inCall
        instrumentation.runOnMainSync { r.onModeChanged(m) }
    }

    private fun call(r: ReturnHomeAfterCall) {
        feed(r, AudioModes.IN_CALL)
        feed(r, AudioModes.NORMAL)
    }

    private fun waitFor(millis: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + millis
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }

    private fun count(kind: EventKind, message: String): Int =
        Events.log()?.events().orEmpty().filter { it.kind == kind && it.message == message }.sumOf { it.repeats }

    private fun blockStarts(): Capture = Capture().also {
        monitor = it
        instrumentation.addMonitor(it)
    }

    @Test
    fun withoutDeviceOwnerNothingIsStarted() {
        // The settings must be loaded, or the decision stops at settings_not_loaded before it gets to the owner.
        DeviceSettingsStore.preload(context)
        assertTrue("settings not loaded", waitFor(5_000) { DeviceSettingsStore.get(context).peek() != null })
        assertTrue(DeviceSettingsStore.get(context).peek()!!.returnHomeAfterCall)
        val capture = blockStarts()
        val r = create(null)
        feed(r, AudioModes.RINGTONE)
        call(r)
        assertTrue(
            "no decision",
            waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome != null },
        )
        assertEquals("skipped:not_device_owner", ReturnHomeSignals.lastOutcome)
        assertNull(capture.intent)
    }

    @Test
    fun aCallRingingWhenTheQuietPeriodEndsStartsNothing() {
        val capture = blockStarts()
        val r = create({ Allowed() })
        call(r)
        // The next call rings; the mode listener may not be heard (the due runnable reads the state itself).
        mode = AudioModes.RINGTONE
        telecom = true
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_500)
        assertNull(ReturnHomeSignals.lastOutcome)
        assertNull(capture.intent)
    }

    @Test
    fun aSilentlyRingingCallStartsNothing() {
        val capture = blockStarts()
        val r = create({ Allowed() })
        call(r)
        // Ringtone suppressed: the mode stays NORMAL, only Telecom knows about the call.
        telecom = true
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_500)
        assertNull(ReturnHomeSignals.lastOutcome)
        assertNull(capture.intent)
    }

    @Test
    fun anUnreadableCallStateStartsNothing() {
        val capture = blockStarts()
        val r = create({ Allowed() })
        call(r)
        telecom = null
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_500)
        assertNull(capture.intent)
        // Nor does a later readable reading pick the forgotten call up again.
        telecom = false
        feed(r, AudioModes.NORMAL)
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_000)
        assertNull(capture.intent)
    }

    @Test
    fun anOwnActionDropsThePendingReturn() {
        val capture = blockStarts()
        val r = create({ Allowed() })
        call(r)
        instrumentation.runOnMainSync { ReturnHomeSignals.ownAction() }
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_500)
        assertEquals("cancelled:own_action", ReturnHomeSignals.lastOutcome)
        assertNull(capture.intent)
    }

    @Test
    fun openingTheAdminAreaDropsThePendingReturn() {
        val capture = blockStarts()
        val r = create({ Allowed() })
        call(r)
        instrumentation.runOnMainSync { ReturnHomeSignals.adminOpen = true }
        instrumentation.runOnMainSync { ReturnHomeSignals.adminOpen = false }
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_500)
        assertEquals("cancelled:admin_open", ReturnHomeSignals.lastOutcome)
        assertNull(capture.intent)
    }

    @Test
    fun theStartTargetsTheHomeActivityAsHomeWithItsToken() {
        val capture = blockStarts()
        val failedBefore = count(EventKind.RETURN_HOME_FAILED, "not_arrived")
        val r = create({ Allowed() })
        call(r)
        assertTrue("not started", waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { capture.intent != null })
        val intent = capture.intent!!
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_HOME))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        val token = intent.getLongExtra(ReturnHomeSignals.EXTRA_TOKEN, 0L)
        assertNotEquals(0L, token)
        assertEquals(token, ReturnHomeSignals.pendingToken)
        assertTrue(waitFor(1_000) { ReturnHomeSignals.lastOutcome == "started" })
        // Intercepted: it never arrives, which the follow-up records.
        assertTrue(waitFor(ReturnHomeSignals.ARRIVAL_WINDOW_MILLIS + 2_000) { ReturnHomeSignals.pendingToken == 0L })
        assertTrue(
            "not_arrived not recorded",
            waitFor(2_000) { count(EventKind.RETURN_HOME_FAILED, "not_arrived") > failedBefore },
        )
        assertEquals("not_arrived", ReturnHomeSignals.lastOutcome)
    }

    @Test
    fun aHomeKeyPressIsNoArrival() {
        val capture = blockStarts()
        val r = create({ Allowed() })
        call(r)
        assertTrue(waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { capture.intent != null })
        // The HOME key brings HomeActivity an intent without the token, or with an old one.
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        assertFalse(ReturnHomeSignals.consumeArrival(home))
        assertFalse(ReturnHomeSignals.consumeArrival(Intent(home).putExtra(ReturnHomeSignals.EXTRA_TOKEN, 1L)))
        assertNotEquals(0L, ReturnHomeSignals.pendingToken)
        assertTrue(ReturnHomeSignals.consumeArrival(capture.intent))
        assertEquals(0L, ReturnHomeSignals.pendingToken)
        // Once only.
        assertFalse(ReturnHomeSignals.consumeArrival(capture.intent))
    }

    @Test
    fun stopClearsThePendingStart() {
        val capture = blockStarts()
        val r = create({ Allowed() })
        call(r)
        assertTrue(waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { capture.intent != null })
        assertNotEquals(0L, ReturnHomeSignals.pendingToken)
        instrumentation.runOnMainSync { r.stop() }
        assertEquals(0L, ReturnHomeSignals.pendingToken)
        assertFalse(ReturnHomeSignals.consumeArrival(capture.intent))
    }

    @Test
    fun theStartedHomeScreenArrives() {
        val arrivedBefore = count(EventKind.RETURNED_HOME, "after_call")
        val seen = Instrumentation.ActivityMonitor(HomeActivity::class.java.name, null, false)
        monitor = seen
        instrumentation.addMonitor(seen)
        val r = create({ Allowed() })
        call(r)
        try {
            assertTrue(
                "not started",
                waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome == "started" },
            )
            // HomeActivity took the token (created or new intent) well before the follow-up would clear it.
            assertTrue("did not arrive", waitFor(3_000) { ReturnHomeSignals.pendingToken == 0L })
            assertTrue(
                "arrival not recorded",
                waitFor(2_000) { count(EventKind.RETURNED_HOME, "after_call") > arrivedBefore },
            )
        } finally {
            // Only set if the start created the activity (singleTask: an existing one gets a new intent).
            seen.lastActivity?.finish()
        }
        assertNotNull(Events.log())
    }

    // Deferred return: the screen events are fed directly (the system broadcasts are protected).

    /** A call that ends with the screen off: after the quiet period the return waits, nothing is started. */
    private fun deferredCall(c: Presence, capture: Capture): ReturnHomeAfterCall {
        val r = create({ c })
        call(r)
        assertTrue(
            "not deferred",
            waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome == "deferred" },
        )
        assertNotEquals(0L, ReturnHomeSignals.deferredEndedAt)
        assertNull(capture.intent)
        return r
    }

    private fun quiet() = Thread.sleep(500)

    @Test
    fun aDeferredReturnStartsAtUserPresentNotAtScreenOn() {
        val capture = blockStarts()
        val c = Presence()
        val r = deferredCall(c, capture)
        // The screen comes on (an alarm, or the user): not the user's presence.
        c.screenOn = true
        screen(r, Intent.ACTION_SCREEN_ON)
        quiet()
        assertNull(capture.intent)
        assertEquals("deferred", ReturnHomeSignals.lastOutcome)
        screen(r, Intent.ACTION_USER_PRESENT)
        assertTrue("not started", waitFor(1_000) { capture.intent != null })
        assertEquals("deferred_started", ReturnHomeSignals.lastOutcome)
        assertTrue(ReturnHomeSignals.pendingDeferred)
        assertEquals(0L, ReturnHomeSignals.deferredEndedAt)
        assertEquals("after_call_deferred", ReturnHomeSignals.arrival(capture.intent))
        // A second USER_PRESENT: consumed, nothing more.
        capture.intent = null
        screen(r, Intent.ACTION_USER_PRESENT)
        quiet()
        assertNull(capture.intent)
    }

    @Test
    fun withAKeyguardNothingStartsBeforeTheUnlock() {
        val capture = blockStarts()
        val c = Presence().apply { locked = true }
        val r = deferredCall(c, capture)
        c.screenOn = true
        screen(r, Intent.ACTION_SCREEN_ON)
        c.screenOn = false
        screen(r, Intent.ACTION_SCREEN_OFF)
        quiet()
        assertNull(capture.intent)
        assertEquals("deferred", ReturnHomeSignals.lastOutcome)
        c.screenOn = true
        c.locked = false
        screen(r, Intent.ACTION_USER_PRESENT)
        assertTrue("not started", waitFor(1_000) { capture.intent != null })
    }

    @Test
    fun aKeyguardStillShowingAtUserPresentDropsIt() {
        val capture = blockStarts()
        val c = Presence().apply { locked = true }
        val r = deferredCall(c, capture)
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        assertTrue(waitFor(1_000) { ReturnHomeSignals.lastOutcome == "deferred_skipped:locked" })
        assertNull(capture.intent)
    }

    @Test
    fun theScreenGoingOffDuringTheCallNoLongerForgetsIt() {
        val capture = blockStarts()
        val c = Presence().apply { screenOn = true }
        val r = create({ c })
        feed(r, AudioModes.IN_CALL)
        c.screenOn = false
        screen(r, Intent.ACTION_SCREEN_OFF)
        feed(r, AudioModes.NORMAL)
        assertTrue(
            "not deferred",
            waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome == "deferred" },
        )
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        assertTrue("not started", waitFor(1_000) { capture.intent != null })
    }

    @Test
    fun aReasonAgainstItAtTheUnlockDropsIt() {
        val capture = blockStarts()
        val c = Presence()
        val r = deferredCall(c, capture)
        c.enabled = false
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        assertTrue(waitFor(1_000) { ReturnHomeSignals.lastOutcome == "deferred_skipped:setting_off" })
        assertEquals(0L, ReturnHomeSignals.deferredEndedAt)
        // Not retried at a later presence.
        c.enabled = true
        screen(r, Intent.ACTION_USER_PRESENT)
        quiet()
        assertNull(capture.intent)
    }

    @Test
    fun anOwnActionDropsTheDeferredReturn() {
        val capture = blockStarts()
        val c = Presence()
        val r = deferredCall(c, capture)
        instrumentation.runOnMainSync { ReturnHomeSignals.ownAction() }
        assertEquals("deferred_dropped:own_action", ReturnHomeSignals.lastOutcome)
        assertEquals(0L, ReturnHomeSignals.deferredEndedAt)
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        quiet()
        assertNull(capture.intent)
    }

    @Test
    fun aNewCallDropsTheDeferredReturn() {
        val capture = blockStarts()
        val c = Presence()
        val r = deferredCall(c, capture)
        feed(r, AudioModes.RINGTONE)
        assertEquals("deferred_dropped:call", ReturnHomeSignals.lastOutcome)
        feed(r, AudioModes.NORMAL)
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        quiet()
        assertNull(capture.intent)
    }

    @Test
    fun stopForgetsTheDeferredReturnAndIgnoresLaterEvents() {
        val capture = blockStarts()
        val c = Presence()
        val r = deferredCall(c, capture)
        instrumentation.runOnMainSync { r.stop() }
        assertEquals(0L, ReturnHomeSignals.deferredEndedAt)
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        // Mode changes queued before the stop run afterwards: nothing is followed any more, even when everything
        // would allow a start.
        ReturnHomeSignals.lastOutcome = null
        call(r)
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_500)
        assertNull(capture.intent)
        assertNull(ReturnHomeSignals.lastOutcome)
        assertEquals(0L, ReturnHomeSignals.deferredEndedAt)
    }

    @Test
    fun stoppingAnOlderInstanceLeavesTheNewerOneWorking() {
        val capture = blockStarts()
        val old = create({ Allowed() })
        val r = create({ Allowed() })
        instrumentation.runOnMainSync { old.stop() }
        call(r)
        // The own action still reaches the newer instance.
        instrumentation.runOnMainSync { ReturnHomeSignals.ownAction() }
        assertEquals("cancelled:own_action", ReturnHomeSignals.lastOutcome)
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_500)
        assertNull(capture.intent)
    }

    /** Counts the receivers registered through it; [fail] makes the registration throw. */
    private class Registrations(base: Context, val fail: Boolean) : ContextWrapper(base) {
        var count = 0
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter, flags: Int): Intent? {
            if (fail) throw SecurityException("test")
            count++
            return super.registerReceiver(receiver, filter, flags)
        }
    }

    @Test
    fun aSecondStartRegistersNothingMore() {
        val ctx = Registrations(context, fail = false)
        val r = create({ Allowed() }, ctx)
        instrumentation.runOnMainSync { r.start() }
        assertEquals(1, ctx.count)
        assertTrue(ReturnHomeSignals.screenReceiverRegistered)
    }

    @Test
    fun withoutTheScreenReceiverNothingIsDeferred() {
        val capture = blockStarts()
        val c = Presence()
        val r = create({ c }, Registrations(context, fail = true))
        assertFalse(ReturnHomeSignals.screenReceiverRegistered)
        call(r)
        assertTrue(
            "no decision",
            waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome != null },
        )
        assertEquals("skipped:screen_off", ReturnHomeSignals.lastOutcome)
        assertEquals(0L, ReturnHomeSignals.deferredEndedAt)
        assertNull(capture.intent)
        // Immediate returns still work.
        c.screenOn = true
        ReturnHomeSignals.lastOutcome = null
        call(r)
        assertTrue("not started", waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { capture.intent != null })
    }

    @Test
    fun aPresenceInTheQuietPeriodPreventsTheDeferral() {
        val capture = blockStarts()
        val c = Presence().apply { screenOn = true }
        val r = create({ c })
        call(r)
        // Unlocked right after the end, locked again before the quiet period ends.
        screen(r, Intent.ACTION_USER_PRESENT)
        c.screenOn = false
        screen(r, Intent.ACTION_SCREEN_OFF)
        assertTrue(
            "no decision",
            waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome != null },
        )
        assertEquals("skipped:screen_off", ReturnHomeSignals.lastOutcome)
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        quiet()
        assertNull(capture.intent)
    }

    @Test
    fun aLateFollowUpDefersButNeverStarts() {
        val capture = blockStarts()
        val c = Presence()
        val r = create({ c })
        feed(r, AudioModes.IN_CALL)
        screen(r, Intent.ACTION_SCREEN_OFF)
        feed(r, AudioModes.NORMAL)
        // The phone sleeps for a minute: the follow-up runs late.
        skipped = 60_000L
        assertTrue(
            "not deferred",
            waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome == "deferred" },
        )
        assertNull(capture.intent)
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        assertTrue("not started", waitFor(1_000) { capture.intent != null })
    }

    @Test
    fun aLateFollowUpWithTheUserPresentStartsNothing() {
        val capture = blockStarts()
        val c = Presence().apply { screenOn = true }
        val r = create({ c })
        feed(r, AudioModes.IN_CALL)
        screen(r, Intent.ACTION_SCREEN_OFF)
        feed(r, AudioModes.NORMAL)
        skipped = 60_000L
        assertTrue(
            "no decision",
            waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome != null },
        )
        assertEquals("skipped:late", ReturnHomeSignals.lastOutcome)
        assertEquals(0L, ReturnHomeSignals.deferredEndedAt)
        assertNull(capture.intent)
    }

    @Test
    fun aWakeBeforeTheDelayedFollowUpActsOnceAtOnce() {
        val capture = blockStarts()
        val c = Presence()
        val r = create({ c })
        feed(r, AudioModes.IN_CALL)
        screen(r, Intent.ACTION_SCREEN_OFF)
        feed(r, AudioModes.NORMAL)
        skipped = 60_000L
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        assertTrue("not started", waitFor(1_000) { capture.intent != null })
        assertEquals("deferred_started", ReturnHomeSignals.lastOutcome)
        // The start counts as arrived, so the arrival check does not change the outcome while this test waits.
        assertNotNull(ReturnHomeSignals.arrival(capture.intent))
        // The follow-up was removed: nothing more after the quiet period.
        capture.intent = null
        Thread.sleep(ReturnHomeTracker.QUIET_MILLIS + 1_000)
        assertNull(capture.intent)
        assertEquals("deferred_started", ReturnHomeSignals.lastOutcome)
    }

    @Test
    fun aDeferredReturnExpiresAfterTenMinutes() {
        val capture = blockStarts()
        val c = Presence()
        val r = deferredCall(c, capture)
        skipped = ReturnHomeTracker.DEFER_MILLIS + 1_000L
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        assertEquals("deferred_expired", ReturnHomeSignals.lastOutcome)
        assertEquals(0L, ReturnHomeSignals.deferredEndedAt)
        quiet()
        assertNull(capture.intent)
    }

    @Test
    fun aDeferredStartThatDoesNotArriveIsRecorded() {
        val capture = blockStarts()
        val failedBefore = count(EventKind.RETURN_HOME_FAILED, "deferred_not_arrived")
        val c = Presence()
        val r = deferredCall(c, capture)
        c.screenOn = true
        screen(r, Intent.ACTION_USER_PRESENT)
        assertTrue("not started", waitFor(1_000) { capture.intent != null })
        assertTrue(waitFor(ReturnHomeSignals.ARRIVAL_WINDOW_MILLIS + 2_000) { ReturnHomeSignals.pendingToken == 0L })
        assertTrue(
            "deferred_not_arrived not recorded",
            waitFor(2_000) { count(EventKind.RETURN_HOME_FAILED, "deferred_not_arrived") > failedBefore },
        )
        assertEquals("deferred_not_arrived", ReturnHomeSignals.lastOutcome)
    }

    @Test
    fun anOpenFilePickerStopsIt() {
        // The real conditions: the picker counts as the admin area, before the (missing) Device Owner is asked.
        DeviceSettingsStore.preload(context)
        assertTrue("settings not loaded", waitFor(5_000) { DeviceSettingsStore.get(context).peek() != null })
        val capture = blockStarts()
        val r = create(null)
        ReturnHomeSignals.pickerOpen = true
        call(r)
        assertTrue(
            "no decision",
            waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome != null },
        )
        assertEquals("skipped:admin_open", ReturnHomeSignals.lastOutcome)
        assertNull(capture.intent)
    }

    @Test
    fun theRealCallStateReaderNeedsThePhoneStatePermission() {
        // Granted here (granting does not restart the process; revoking would kill the test, so the missing
        // permission is injected instead). No call runs: the real queries answer idle.
        instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName,
            android.Manifest.permission.READ_PHONE_STATE,
        )
        lateinit var granted: ReturnHomeAfterCall
        lateinit var denied: ReturnHomeAfterCall
        instrumentation.runOnMainSync {
            granted = ReturnHomeAfterCall(context, handler, PolicyApplier(context), { mode })
            denied =
                ReturnHomeAfterCall(context, handler, PolicyApplier(context), { mode }, phoneStateGranted = { false })
        }
        assertEquals(
            "READ_PHONE_STATE not granted on the test device",
            android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE),
        )
        assertEquals(false, granted.telecomInCall())
        // Without the permission the reader must not query (and so not report "idle"): unreadable.
        assertNull(denied.telecomInCall())
    }

    @Test
    fun theDeferredHomeScreenArrives() {
        val arrivedBefore = count(EventKind.RETURNED_HOME, "after_call_deferred")
        val seen = Instrumentation.ActivityMonitor(HomeActivity::class.java.name, null, false)
        monitor = seen
        instrumentation.addMonitor(seen)
        val c = Presence()
        val r = create({ c })
        call(r)
        try {
            assertTrue(waitFor(ReturnHomeTracker.QUIET_MILLIS + 3_000) { ReturnHomeSignals.lastOutcome == "deferred" })
            c.screenOn = true
            screen(r, Intent.ACTION_USER_PRESENT)
            assertTrue("not started", waitFor(1_000) { ReturnHomeSignals.lastOutcome == "deferred_started" })
            assertTrue("did not arrive", waitFor(3_000) { ReturnHomeSignals.pendingToken == 0L })
            assertTrue(
                "arrival not recorded",
                waitFor(2_000) { count(EventKind.RETURNED_HOME, "after_call_deferred") > arrivedBefore },
            )
        } finally {
            seen.lastActivity?.finish()
        }
    }

    /** Allows everything but the screen, which the test switches, and the call state at the moment of acting. */
    private class CallStatePresence : Allowed() {
        @Volatile var screenOn = false

        @Volatile var call: Boolean? = false
        override fun interactive() = screenOn
        override fun callActive(): Boolean? = call
    }

    /**
     * The screen goes off in the call; the audio ends while Telecom still holds the call, and the phone sleeps before
     * the re-read (the clock moves on, the handler does not). Then it wakes: screen on, the user present.
     */
    private fun presentAfterSleepInLinger(c: CallStatePresence) {
        val r = create({ c })
        feed(r, AudioModes.IN_CALL)
        screen(r, Intent.ACTION_SCREEN_OFF)
        feed(r, AudioModes.NORMAL, inCall = true)
        skipped += 60_000
        c.screenOn = true
        screen(r, Intent.ACTION_SCREEN_ON)
        screen(r, Intent.ACTION_USER_PRESENT)
    }

    @Test
    fun aPhoneSleepingWhileTelecomHoldsTheCallReturnsAtThePresence() {
        val capture = blockStarts()
        presentAfterSleepInLinger(CallStatePresence())
        assertTrue("not started", waitFor(1_000) { capture.intent != null })
        assertEquals("deferred_started", ReturnHomeSignals.lastOutcome)
    }

    @Test
    fun aCallStillRunningAtThatPresenceStartsNothing() {
        val capture = blockStarts()
        presentAfterSleepInLinger(CallStatePresence().apply { call = true })
        assertTrue(waitFor(1_000) { ReturnHomeSignals.lastOutcome == "deferred_skipped:call_active" })
        quiet()
        assertNull(capture.intent)
    }
}
