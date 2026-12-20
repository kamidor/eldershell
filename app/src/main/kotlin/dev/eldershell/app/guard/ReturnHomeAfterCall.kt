package dev.eldershell.app.guard

import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import dev.eldershell.app.HomeActivity
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.Events
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.settings.settingsForCaller
import java.security.SecureRandom

/**
 * What the home screen activity and the guard tell each other, process-wide. Written and read on the main thread;
 * volatile for the debug hook and the admin area. All times are `SystemClock.elapsedRealtime`.
 */
object ReturnHomeSignals {
    /** The admin area, the PIN pad or "Manage apps" is shown. Opening it drops a pending return. */
    @Volatile var adminOpen = false
        set(value) {
            field = value
            if (value) cancelPending("admin_open")
        }

    /** A file picker for the settings export or import was started and HomeActivity has not come back yet. */
    @Volatile var pickerOpen = false

    /** HomeActivity is resumed. */
    @Volatile var homeResumed = false

    /** The last time ElderShell started something itself (call, app, picker); 0 if never. */
    @Volatile var lastOwnActionAt = 0L
        private set

    /** The guard registered its audio mode listener; without it the feature does nothing. */
    @Volatile var modeListenerRegistered = false

    /** The screen receiver (off, on, user present) is registered; without it nothing is deferred to the unlock. */
    @Volatile var screenReceiverRegistered = false
        internal set

    /**
     * What the last ended call led to (`started`, `skipped:<reason>`, `stale`, `cancelled:<why>`, `start_failed`,
     * `not_arrived`), or its deferred return (`deferred`, `deferred_started`, `deferred_skipped:<reason>`,
     * `deferred_dropped:<why>`, `deferred_expired`, `deferred_start_failed`, `deferred_not_arrived`).
     */
    @Volatile var lastOutcome: String? = null

    /** When the call ended whose return waits for the next unlock (deferred return); 0 if none. Mirror only. */
    @Volatile var deferredEndedAt = 0L
        internal set

    /** The token of the start that has not arrived in HomeActivity yet; 0 if none. */
    @Volatile var pendingToken = 0L
        private set

    /** When [pendingToken] was started. */
    @Volatile var pendingSince = 0L
        private set

    /** [pendingToken] belongs to a deferred return. */
    @Volatile var pendingDeferred = false
        private set

    /** Set by the running [ReturnHomeAfterCall]: drops a pending return. */
    @Volatile internal var onCancel: ((String) -> Unit)? = null

    /** ElderShell starts something itself: a pending return is dropped and the call forgotten. */
    fun ownAction() {
        lastOwnActionAt = SystemClock.elapsedRealtime()
        cancelPending("own_action")
    }

    private fun cancelPending(why: String) {
        try {
            onCancel?.invoke(why)
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "return home: cancel failed", t)
        }
    }

    internal fun startPending(token: Long, deferred: Boolean) {
        pendingSince = SystemClock.elapsedRealtime()
        pendingDeferred = deferred
        pendingToken = token
    }

    internal fun clearPending() {
        pendingToken = 0L
        pendingSince = 0L
        pendingDeferred = false
    }

    /**
     * Called with each intent HomeActivity receives (created or new intent). True if it is the start after a call
     * with the token that is still pending, which then no longer is. A HOME key press carries no token.
     */
    fun consumeArrival(intent: Intent?): Boolean = arrival(intent) != null

    /**
     * Like [consumeArrival], but returns the event log detail of the arrival (`after_call`, or `after_call_deferred`
     * for a deferred return), or null if the intent is no pending start.
     */
    fun arrival(intent: Intent?): String? {
        val token = pendingToken
        if (token == 0L || intent == null) return null
        if (intent.getLongExtra(EXTRA_TOKEN, 0L) != token) return null
        val deferred = pendingDeferred
        clearPending()
        return if (deferred) "after_call_deferred" else "after_call"
    }

    /** How long a start may take to arrive before it counts as not shown. */
    const val ARRIVAL_WINDOW_MILLIS = 5_000L

    const val EXTRA_TOKEN = "dev.eldershell.app.extra.RETURN_HOME_TOKEN"
}

/**
 * Brings the home screen to the front after a phone call, for [VolumeGuardService]. The audio mode comes straight
 * from the guard's mode listener ([onModeChanged]); nothing else (volume events, the 30-second tick) feeds it, so a
 * call end is only acted on when it is seen as it happens. Without the listener the feature is off. Telecom's call
 * state (READ_PHONE_STATE, granted by the Device Owner) is read with every reading; if it cannot be read, nothing is
 * done. After the quiet period of [ReturnHomeTracker] the [ReturnHomeConditions] are checked and [HomeActivity] is
 * started (singleTask: its `onNewIntent` shows the home page).
 *
 * If the only reasons against the start are the screen being off or the keyguard showing, the return is deferred to
 * the user's next presence: `ACTION_USER_PRESENT`, which the system sends when the keyguard is dismissed and, on a
 * phone whose lock screen is set to "None", on every wake-up (AOSP `KeyguardViewMediator.onStartedWakingUp`). Then
 * every condition is checked afresh; any reason against it drops the deferred return. Without the screen receiver
 * nothing is deferred. The screen going off no longer forgets the call; the tracker remembers it to explain a
 * follow-up that the sleeping phone delayed. Nothing here turns the screen on, and nothing is started while the
 * screen is off or the keyguard shows.
 *
 * Using ElderShell and opening the admin area drop a pending or deferred return and forget the call.
 *
 * The start comes from a background service. Android allows that for a Device Owner ("The app is a device policy
 * controller running in device owner mode" in the documented exemptions from the background activity start
 * restrictions); without Device Owner nothing is started. HomeActivity records [EventKind.RETURNED_HOME] when the
 * start with this launch's token reaches it; if it does not within [ReturnHomeSignals.ARRIVAL_WINDOW_MILLIS],
 * [EventKind.RETURN_HOME_FAILED] is recorded. Main thread only; never throws.
 */
class ReturnHomeAfterCall(
    private val context: Context,
    private val handler: Handler,
    private val policy: PolicyApplier,
    private val readMode: () -> Int?,
    /** Tests only: replaces the Telecom query. */
    private val readTelecomInCall: (() -> Boolean?)? = null,
    /** Tests only: replaces the conditions read from the system. */
    private val conditionsOverride: (() -> ReturnHomeConditions)? = null,
    /** The tracker's clock; tests replace it to let time pass (deep sleep, expiry). */
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    /** Tests only: replaces the READ_PHONE_STATE check of the real call state reader. */
    private val phoneStateGranted: (() -> Boolean)? = null,
) {
    private val tracker = ReturnHomeTracker()
    private val due = Runnable { if (running) feed(readMode()) }
    private val verify = Runnable { if (running) verifyArrival() }
    private val random by lazy { SecureRandom() }
    private var screenReceiver: BroadcastReceiver? = null
    private val cancelHook: (String) -> Unit = { why -> cancel(why) }

    /** Between [start] and [stop]: events queued before [stop] (mode listener, broadcasts) do nothing after it. */
    private var running = false

    /**
     * Registers what drops a pending return (own actions) and the screen events (screen off, screen on, user
     * present). The screen receiver stays registered while the guard runs; it does nothing (no system query) unless
     * a call is followed. Without it nothing is deferred. Once only; never throws.
     */
    fun start() {
        if (running) return
        running = true
        ReturnHomeSignals.onCancel = cancelHook
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = onScreenEvent(intent.action)
        }
        try {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            screenReceiver = receiver
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "return home: screen receiver not registered, nothing is deferred", t)
        }
        ReturnHomeSignals.screenReceiverRegistered = screenReceiver != null
    }

    /** The audio mode listener's reading. */
    fun onModeChanged(mode: Int) {
        if (running) feed(mode)
    }

    /**
     * A screen broadcast (also called directly by tests: the system broadcasts are protected). Only
     * `ACTION_USER_PRESENT` is the user's presence; `ACTION_SCREEN_ON` can also come from an alarm or a call.
     */
    internal fun onScreenEvent(action: String?) {
        if (!running) return
        try {
            when (action) {
                Intent.ACTION_SCREEN_OFF -> tracker.onScreenOff()
                Intent.ACTION_SCREEN_ON -> tracker.onScreenOn(clock())
                Intent.ACTION_USER_PRESENT -> if (tracker.busy) present("user_present")
            }
        } catch (t: Throwable) {
            dropDeferred("error")
            Log.w(GUARD_TAG, "return home: screen event failed", t)
        } finally {
            mirror()
        }
    }

    private fun present(source: String) {
        when (val step = tracker.onUserPresent(clock())) {
            is ReturnHomeStep.Present -> {
                Log.i(GUARD_TAG, "return home: user present ($source), deferred return checked")
                handler.removeCallbacks(due)
                act(step.endedAt, deferred = true)
            }
            ReturnHomeStep.Expired -> {
                handler.removeCallbacks(due)
                ReturnHomeSignals.lastOutcome = "deferred_expired"
                Log.i(GUARD_TAG, "return home: deferred return expired ($source)")
            }
            else -> Unit
        }
    }

    /** Copies the deferred state to [ReturnHomeSignals] for the admin area. */
    private fun mirror() {
        ReturnHomeSignals.deferredEndedAt = tracker.deferredEndedAt ?: 0L
    }

    private fun feed(mode: Int?) {
        val deferredBefore = tracker.deferredEndedAt != null
        // Each reading replaces a queued follow-up; Wait posts it again.
        handler.removeCallbacks(due)
        try {
            val telecom = if (mode == null) null else telecomInCall()
            when (val step = tracker.onState(mode, telecom, clock())) {
                ReturnHomeStep.None -> {
                    if (mode == null || telecom == null) {
                        Log.i(GUARD_TAG, "return home: call state unreadable, forgotten")
                    }
                }
                is ReturnHomeStep.Wait -> {
                    // Only when the quiet period starts, not for every reading that falls into it.
                    if (step.millis == ReturnHomeTracker.QUIET_MILLIS) {
                        Log.i(GUARD_TAG, "return home: call ended, waiting ${step.millis} ms")
                    }
                    handler.postDelayed(due, step.millis)
                }
                ReturnHomeStep.Stale -> {
                    ReturnHomeSignals.lastOutcome = "stale"
                    Log.i(GUARD_TAG, "return home: call end seen too late, nothing done")
                }
                is ReturnHomeStep.Ready -> act(step.endedAt, deferred = false)
                // The phone slept after the screen went off: never start now, at most wait for the user.
                is ReturnHomeStep.LateEnd -> lateEnd(step.endedAt)
                // Only from onUserPresent.
                is ReturnHomeStep.Present, ReturnHomeStep.Expired -> Unit
            }
            if (deferredBefore && tracker.deferredEndedAt == null) {
                val why = when {
                    mode == null || telecom == null -> "call_state_unknown"
                    mode != AudioModes.NORMAL || telecom -> "call"
                    else -> "expired"
                }
                ReturnHomeSignals.lastOutcome = if (why == "expired") "deferred_expired" else "deferred_dropped:$why"
                Log.i(GUARD_TAG, "return home: deferred return dropped ($why)")
            }
        } catch (t: Throwable) {
            handler.removeCallbacks(due)
            tracker.reset()
            Log.w(GUARD_TAG, "return home failed", t)
        } finally {
            mirror()
        }
    }

    /** Drops a pending or deferred return and forgets the call. */
    fun cancel(why: String) {
        if (!running) return
        try {
            val pending = tracker.busy
            val deferred = tracker.deferredEndedAt != null
            handler.removeCallbacks(due)
            tracker.reset()
            if (deferred) {
                ReturnHomeSignals.lastOutcome = "deferred_dropped:$why"
                Log.i(GUARD_TAG, "return home: deferred return dropped ($why)")
            } else if (pending) {
                ReturnHomeSignals.lastOutcome = "cancelled:$why"
                Log.i(GUARD_TAG, "return home: cancelled ($why)")
            }
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "return home: cancel failed", t)
        } finally {
            mirror()
        }
    }

    /** Drops only a deferred return; a call the tracker follows stays followed. */
    private fun dropDeferred(why: String) {
        if (tracker.deferredEndedAt == null) return
        tracker.reset()
        ReturnHomeSignals.lastOutcome = "deferred_dropped:$why"
        Log.i(GUARD_TAG, "return home: deferred return dropped ($why)")
    }

    private fun conditions(): ReturnHomeConditions = conditionsOverride?.invoke() ?: SystemConditions()

    /**
     * Waits for the user's presence; [skip] is SCREEN_OFF or LOCKED. Not without the screen receiver (no presence
     * could ever be seen), and not if the user was already present since the end (that was the one chance).
     */
    private fun defer(endedAt: Long, skip: ReturnHomeSkip) {
        val why = when {
            screenReceiver == null -> "no screen receiver"
            !tracker.defer(endedAt, clock()) -> "user already present"
            else -> null
        }
        if (why != null) {
            ReturnHomeSignals.lastOutcome = "skipped:${skip.id}"
            Log.i(GUARD_TAG, "return home: skipped (${skip.id}), not deferred ($why)")
            return
        }
        ReturnHomeSignals.lastOutcome = "deferred"
        Log.i(GUARD_TAG, "return home: deferred until the user is present (${skip.id})")
    }

    /**
     * A follow-up that the sleeping phone delayed: never a start. Deferred only if the user is still absent (screen
     * off or keyguard); with the screen on and unlocked the user is present already, which was the one chance.
     */
    private fun lateEnd(endedAt: Long) {
        val skip = ReturnHomeDecision.skipReason(conditions(), endedAt)
        if (skip != null && ReturnHomeDecision.deferrable(skip)) {
            defer(endedAt, skip)
        } else {
            val id = skip?.id ?: "late"
            ReturnHomeSignals.lastOutcome = "skipped:$id"
            Log.i(GUARD_TAG, "return home: skipped ($id) after a late follow-up")
        }
    }

    /**
     * After the quiet period ([deferred] false) or at the user's first presence after a deferral ([deferred] true):
     * every condition is checked. Not deferred again: a deferred return that meets a reason against it is dropped.
     */
    private fun act(endedAt: Long, deferred: Boolean) {
        val prefix = if (deferred) "deferred_" else ""
        val skip = ReturnHomeDecision.skipReason(conditions(), endedAt)
        if (!deferred && skip != null && ReturnHomeDecision.deferrable(skip)) {
            defer(endedAt, skip)
            return
        }
        if (skip != null) {
            ReturnHomeSignals.lastOutcome = "${prefix}skipped:${skip.id}"
            Log.i(GUARD_TAG, "return home: ${if (deferred) "deferred return " else ""}skipped (${skip.id})")
            return
        }
        var token = 0L
        while (token == 0L) token = random.nextLong()
        ReturnHomeSignals.startPending(token, deferred)
        try {
            context.startActivity(
                Intent(context, HomeActivity::class.java)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(ReturnHomeSignals.EXTRA_TOKEN, token),
            )
            ReturnHomeSignals.lastOutcome = "${prefix}started"
            Log.i(GUARD_TAG, "return home: home screen started${if (deferred) " (deferred)" else ""}")
        } catch (t: Throwable) {
            ReturnHomeSignals.clearPending()
            ReturnHomeSignals.lastOutcome = "${prefix}start_failed"
            // Full text kept: the intent is our own explicit HomeActivity start (its toString shows only "has
            // extras"), so the message names no contact, number, Uri or path, and it tells why a start was blocked.
            Log.w(GUARD_TAG, "return home: start failed", t)
            Events.record(EventKind.RETURN_HOME_FAILED, "${prefix}start:${t.javaClass.simpleName}")
            return
        }
        handler.removeCallbacks(verify)
        handler.postDelayed(verify, ReturnHomeSignals.ARRIVAL_WINDOW_MILLIS)
    }

    private fun verifyArrival() {
        if (ReturnHomeSignals.pendingToken == 0L) return
        val deferred = ReturnHomeSignals.pendingDeferred
        ReturnHomeSignals.clearPending()
        // Only if no later call has an outcome of its own by now.
        val prefix = if (deferred) "deferred_" else ""
        if (ReturnHomeSignals.lastOutcome == "${prefix}started") ReturnHomeSignals.lastOutcome = "${prefix}not_arrived"
        Log.w(GUARD_TAG, "return home: the home screen did not arrive (start blocked?)")
        Events.record(EventKind.RETURN_HOME_FAILED, if (deferred) "deferred_not_arrived" else "not_arrived")
    }

    /**
     * Telecom has a call (any state), or a SIM is not idle (every active subscription; the default one if none is
     * listed); null without READ_PHONE_STATE or if a query throws. Internal for its instrumented test.
     */
    internal fun telecomInCall(): Boolean? {
        readTelecomInCall?.let { return it() }
        return try {
            CallState.telecomOrSimInCall(context, phoneStateGranted?.invoke())
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "return home: call state not readable (${t.javaClass.simpleName})")
            null
        }
    }

    /** The service ends: nothing pending, no start awaited. */
    fun stop() {
        running = false
        handler.removeCallbacks(due)
        handler.removeCallbacks(verify)
        tracker.reset()
        // The process-wide signals only if no newer instance took them over.
        if (ReturnHomeSignals.onCancel === cancelHook) {
            mirror()
            ReturnHomeSignals.clearPending()
            ReturnHomeSignals.screenReceiverRegistered = false
            ReturnHomeSignals.onCancel = null
        }
        screenReceiver?.let {
            try {
                context.unregisterReceiver(it)
            } catch (t: Throwable) {
                Log.w(GUARD_TAG, "return home: screen receiver not unregistered", t)
            }
        }
        screenReceiver = null
    }

    /** The real conditions; each read only when the decision asks for it. */
    private inner class SystemConditions : ReturnHomeConditions {
        override fun enabled() = safe(null) { settingsForCaller(context)?.returnHomeAfterCall }
        override fun adminOpen() = ReturnHomeSignals.adminOpen || ReturnHomeSignals.pickerOpen
        override fun homeInFront() = ReturnHomeSignals.homeResumed
        override fun lastOwnActionAt() = ReturnHomeSignals.lastOwnActionAt.takeIf { it > 0 }
        override fun crashEscape() = safe(true) { policy.isEscaped() }
        override fun maintenance() = safe(true) { policy.maintenanceRemainingMillis() > 0 }
        override fun deviceOwner() = safe(false) {
            context.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(context.packageName) == true
        }
        override fun homeIsOurs() = safe(false) { homePackage() == context.packageName }
        override fun callActive(): Boolean? {
            val mode = readMode() ?: return null
            val telecom = telecomInCall() ?: return null
            return mode != AudioModes.NORMAL || telecom
        }
        override fun interactive() =
            safe(false) { context.getSystemService(PowerManager::class.java)?.isInteractive == true }
        override fun keyguardLocked() = safe(true) {
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true
        }
        override fun userUnlocked() =
            safe(false) { context.getSystemService(UserManager::class.java)?.isUserUnlocked == true }
        override fun emergencyCallback() = safe(null) { emergencyCallbackMode() }
    }

    private fun homePackage(): String? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager
            .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo
            ?.packageName
    }

    /**
     * The last emergency callback mode broadcast, which the platform sends sticky; null receiver, so nothing is
     * registered. There is no public API for this state; no sticky broadcast (never in that mode since boot) is false.
     */
    private fun emergencyCallbackMode(): Boolean {
        val filter = IntentFilter(ACTION_ECM_CHANGED)
        val sticky = context.registerReceiver(null, filter, Context.RECEIVER_EXPORTED) ?: return false
        return sticky.getBooleanExtra(EXTRA_ECM_STATE, false) || sticky.getBooleanExtra(EXTRA_ECM_STATE_OLD, false)
    }

    private inline fun <T> safe(fallback: T, block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        Log.w(GUARD_TAG, "return home: condition not readable (${t.javaClass.simpleName})")
        fallback
    }

    private companion object {
        const val ACTION_ECM_CHANGED = "android.intent.action.EMERGENCY_CALLBACK_MODE_CHANGED"
        const val EXTRA_ECM_STATE = "android.telephony.extra.PHONE_IN_ECM_STATE"
        const val EXTRA_ECM_STATE_OLD = "phoneinECMState"
    }
}
