package dev.eldershell.app.guard

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.R
import dev.eldershell.app.policy.Coalescer
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.policy.ReceiverWork
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.settings.settingsForCaller
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the ringer audible: raises ring and notification volume to the configured minimum, sets the ringer back
 * to normal and lifts DND (see [VolumeDecision]). Never touches music or alarm volume, and does nothing while
 * a call rings or is active, except keeping the call volume up ([CallVolumeGuard]).
 * All work runs on the main thread except the policy pass of the tick and the start, which goes to the receivers'
 * thread ([ReceiverWork.serial]); every platform call is guarded, because this app is the pinned launcher and must
 * not crash.
 */
class VolumeGuardService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var audio: AudioManager? = null
    private var notifications: NotificationManager? = null
    private val record by lazy { guardRecord(this) }
    private val policy by lazy { PolicyApplier(this) }
    private val limiter = CorrectionLimiter(MAX_REACTIVE_CORRECTIONS, LIMIT_WINDOW_MILLIS)
    private var triggersRegistered = false
    private val registrationProblems = mutableListOf<String>()
    private var throttleLogged = false
    private var lastFailed: List<String> = emptyList()
    private val debouncer = TriggerDebouncer(DEBOUNCE_MILLIS)
    private var inCheck = false

    // Its own runnable: the debounce of the other triggers removes and reposts reactiveCheck, which would cancel or
    // push back a pending call volume retry.
    private val callVolume = CallVolumeGuard(this) { delay ->
        handler.removeCallbacks(callRecheck)
        handler.postDelayed(callRecheck, delay)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = scheduleCheck()
    }
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            // content://settings/system/<key>; just the table (or no uri) means "something changed".
            val key = uri?.pathSegments?.takeIf { it.size >= 2 }?.last()
            if (VolumeDecision.isRelevantSettingsKey(key)) scheduleCheck()
        }
    }
    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        // Straight from the listener, not through the debounced check: the call end is seen when it happens.
        safely("return home") { returnHome.onModeChanged(mode) }
        scheduleCheck()
    }

    // Fed only by the mode listener; reads the mode itself again after its quiet period.
    private val returnHome by lazy {
        ReturnHomeAfterCall(this, handler, policy, readMode = {
            try {
                audio?.mode
            } catch (t: Throwable) {
                null
            }
        })
    }
    private val reactiveCheck = Runnable { check(tick = false) }
    private val callRecheck = Runnable { check(tick = false) }

    /**
     * The core policy pass (about 20 Binder calls) on the receivers' thread, never on the main thread, and never two at
     * once: a request while one waits joins it, one while it runs queues a single next pass ([Coalescer]). It also
     * ends an expired maintenance window. Skipped for this round if a release, maintenance switch or admin apply holds
     * the policy lock; the next tick tries again.
     */
    private val enforcer by lazy {
        Coalescer<String>("guard enforce", ReceiverWork.serial, { first, _ -> first }) { what ->
            if (policy.tryEnforce() == null) Log.i(GUARD_TAG, "$what: policy busy, enforce skipped")
        }
    }

    private fun enforceInBackground(what: String) {
        try {
            enforcer.submit(what)
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "enforce from $what not queued", t)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            enforceInBackground("tick")
            check(tick = true)
            handler.postDelayed(this, TICK_MILLIS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // Main thread; only for the one wait on the first loaded settings.
    private val scope = MainScope()

    override fun onCreate() {
        super.onCreate()
        // Off the main thread: the first check finds the minimum volumes in the cache.
        DeviceSettingsStore.preload(this)
        // If the first checks ran before the settings were loaded, the loaded minimums are checked at once rather
        // than at the next volume change or tick.
        try {
            val store = DeviceSettingsStore.get(this)
            if (store.peek() == null) {
                scope.launch {
                    store.flow.first { it != null }
                    scheduleCheck()
                }
            }
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "settings watch not started", t)
        }
        try {
            audio = getSystemService(AudioManager::class.java)
            notifications = getSystemService(NotificationManager::class.java)
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "system services unavailable", t)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // First thing on every start, including the sticky restart with a null intent.
        val type = startInForeground()
        if (type == null) {
            running = false
            // If this start came from startForegroundService (boot, update), the system now kills the process
            // (ForegroundServiceDidNotStartInTimeException, observed on Android 15 with a simulated failure); the
            // app cannot catch that. The back-off stops further startForegroundService attempts for a while.
            safely("record foreground failure") { record.recordForegroundFailure() }
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        Log.i(
            GUARD_TAG,
            "started type=$type reason=${intent?.getStringExtra(EXTRA_REASON) ?: "sticky restart"} at=${now()}",
        )
        if (!triggersRegistered) {
            triggersRegistered = true
            registerTriggers(registrationProblems)
            handler.postDelayed(tick, TICK_MILLIS)
            // At once rather than at the first tick: e.g. a maintenance window that expired while the guard was not
            // running. In the background and skipped if the policy lock is held, like the tick.
            enforceInBackground("start")
        }
        safely("record start") {
            record.clearForegroundFailure()
            if (registrationProblems.isEmpty()) {
                record.clearSetupFailure()
            } else {
                record.recordSetupFailure(registrationProblems.joinToString(","))
            }
        }
        scheduleCheck()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        deferredForCall = false
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        if (triggersRegistered) {
            safely("unregister receiver") { unregisterReceiver(receiver) }
            safely("unregister observer") { contentResolver.unregisterContentObserver(observer) }
            safely("remove mode listener") { audio?.removeOnModeChangedListener(modeListener) }
        }
        callVolume.stop(audio)
        ReturnHomeSignals.modeListenerRegistered = false
        safely("stop return home") { returnHome.stop() }
        Log.i(GUARD_TAG, "destroyed at=${now()}")
        super.onDestroy()
    }

    /** Returns the foreground service type used, or null if every attempt failed. */
    // InlinedApi: both types are API 34 constants (minSdk 33). Android 13 should accept them as unknown bits that the
    // manifest declares too (not verified on Android 13); a failure is caught below and recorded.
    @SuppressLint("InlinedApi")
    private fun startInForeground(): Int? {
        val notification = try {
            buildNotification()
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "notification failed", t)
            safely("record") { record.recordSetupFailure("notification:${t.javaClass.simpleName}") }
            return null
        }
        // systemExempted is the honest type for a Device Owner but throws without it (spike C12); it can also be
        // lost while the service runs (Device Owner released), so specialUse is always the fallback.
        val types = if (isDeviceOwner()) {
            listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
        var failure: Throwable? = null
        if (DebugHooks.failForegroundStart(this)) {
            failure = IllegalStateException("debug: foreground start failure simulated")
        } else {
            for (type in types) {
                try {
                    startForeground(NOTIFICATION_ID, notification, type)
                    return type
                } catch (t: Throwable) {
                    Log.w(GUARD_TAG, "startForeground type=$type failed", t)
                    failure = t
                }
            }
        }
        safely("record") { record.recordSetupFailure("foreground:${failure?.javaClass?.simpleName}") }
        return null
    }

    private fun buildNotification(): Notification {
        safely("create channel") {
            notifications?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.guard_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(getString(R.string.guard_notification_title))
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    private fun registerTriggers(problems: MutableList<String>) {
        fun register(what: String, block: () -> Unit) {
            try {
                block()
            } catch (t: Throwable) {
                Log.w(GUARD_TAG, "register $what failed", t)
                problems += "$what:${t.javaClass.simpleName}"
            }
        }
        register("receiver") {
            val filter = IntentFilter().apply {
                addAction(VOLUME_CHANGED_ACTION)
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
            // System broadcasts; RECEIVER_EXPORTED is what worked in the spike.
            registerReceiver(receiver, filter, RECEIVER_EXPORTED)
        }
        register("observer") {
            contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
            contentResolver.registerContentObserver(Settings.Global.getUriFor(ZEN_MODE), false, observer)
        }
        register("mode") {
            audio!!.addOnModeChangedListener(mainExecutor, modeListener)
            // Without the listener no call end is seen: the home screen after a call stays off (see the admin area).
            ReturnHomeSignals.modeListenerRegistered = true
            safely("start return home") { returnHome.start() }
        }
        register("callroute") { callVolume.registerRouteListener(audio!!, mainExecutor) { scheduleCheck() } }
    }

    /**
     * Checks at once after a quiet period (see [TriggerDebouncer]); bursts (slider drags, our own changes echoing
     * back) are coalesced into one trailing check.
     */
    private fun scheduleCheck() {
        // An event caused by a running check (its own change echoing back) gets a trailing check.
        val decision = if (inCheck) {
            TriggerDebouncer.Decision.CHECK_LATER
        } else {
            try {
                debouncer.onEvent(now())
            } catch (t: Throwable) {
                TriggerDebouncer.Decision.CHECK_LATER
            }
        }
        // Either way at most one check is queued: a leading check makes a queued (possibly overdue) one redundant.
        handler.removeCallbacks(reactiveCheck)
        if (decision == TriggerDebouncer.Decision.CHECK_NOW) {
            check(tick = false)
        } else {
            handler.postDelayed(reactiveCheck, DEBOUNCE_MILLIS)
        }
    }

    private fun check(tick: Boolean) {
        if (inCheck) return
        inCheck = true
        try {
            debouncer.onCheck(now())
            checks++
            val am = audio ?: return
            // The one exception to "nothing during a call": the call volume. Own limits, never throws.
            callVolume.check(am, now())
            val before = snapshot(am)
            if (before.callActive != deferredForCall) {
                Log.i(
                    GUARD_TAG,
                    "at=${now()} call ${if (before.callActive) "active: corrections paused" else "ended"} mode=${am.mode}",
                )
            }
            deferredForCall = before.callActive
            // Not loaded yet (main thread, no disk access): the protections no setting can change, with the lowest
            // minimum; the loaded settings bring a check of their own (see onCreate).
            val actions = guardActions(before, settingsForCaller(this))
            if (actions.isEmpty()) {
                // Nothing wrong (or deferred for a call): an earlier failure no longer applies.
                if (!before.callActive) {
                    lastFailed = emptyList()
                    safely("record") { record.recordCheck(emptyList(), emptyList()) }
                }
                return
            }
            if (!tick && !limiter.tryAcquire(now())) {
                if (!throttleLogged) Log.w(GUARD_TAG, "corrections do not stick, waiting for the tick: $actions")
                throttleLogged = true
                return
            }
            throttleLogged = false
            // Each action on its own and verified, not assumed: a DND that cannot be lifted (HyperOS) or throws does
            // not stop the ringer and volume corrections, and each outcome is recorded.
            val (applied, failed, errors) = runCorrections(actions, { snapshot(am) }) { perform(am, it) }
            // A failure that keeps repeating (e.g. DND without policy access, retried by every tick) is logged once.
            if (applied.isNotEmpty() || failed != lastFailed) {
                Log.i(
                    GUARD_TAG,
                    "check${if (tick) "[tick]" else ""} at=${now()} applied=$applied failed=$failed " +
                        "before=${describe(before)} after=${describe(snapshot(am))}" +
                        if (errors.isEmpty()) "" else " errors=$errors",
                )
            }
            lastFailed = failed
            safely("record") { record.recordCheck(applied, failed) }
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "check failed", t)
        } finally {
            inCheck = false
        }
    }

    /** May throw; the caller verifies the effect. */
    private fun perform(am: AudioManager, action: GuardAction) {
        when (action) {
            GuardAction.LiftDnd -> {
                // Both calls are tried, whichever fails. At targetSdk 35+ the ringer is what lifts user DND on stock
                // Android 15 (spike D); setInterruptionFilter is the documented path up to targetSdk 34 and ignored
                // for user DND at 35+. On HyperOS neither lifted a DND set to priority (see docs/device-owner.md).
                var ringerError: Throwable? = null
                try {
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                } catch (t: Throwable) {
                    ringerError = t
                }
                try {
                    notifications?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                } catch (t: Throwable) {
                    // Full text kept: the call takes only a constant, so the message names no contact, number, Uri or
                    // path; it says why DND could not be lifted.
                    Log.w(GUARD_TAG, "setInterruptionFilter failed: $t")
                }
                if (ringerError != null) throw ringerError
            }
            GuardAction.RingerNormal -> am.ringerMode = AudioManager.RINGER_MODE_NORMAL
            is GuardAction.RaiseVolume -> {
                val stream = streamOf(action.stream)
                am.setStreamVolume(stream, action.atLeast.coerceAtMost(am.getStreamMaxVolume(stream)), 0)
            }
        }
    }

    private fun snapshot(am: AudioManager): AudioSnapshot {
        val filter = try {
            notifications?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (t: Throwable) {
            NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }
        return AudioSnapshot(
            ringVolume = am.getStreamVolume(AudioManager.STREAM_RING),
            ringMax = am.getStreamMaxVolume(AudioManager.STREAM_RING),
            notificationVolume = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION),
            notificationMax = am.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION),
            ringerMode = when (am.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> RingerMode.SILENT
                AudioManager.RINGER_MODE_VIBRATE -> RingerMode.VIBRATE
                else -> RingerMode.NORMAL
            },
            interruptionFilter = when (filter) {
                NotificationManager.INTERRUPTION_FILTER_ALL -> InterruptionFilter.ALL
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> InterruptionFilter.PRIORITY
                NotificationManager.INTERRUPTION_FILTER_NONE -> InterruptionFilter.NONE
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> InterruptionFilter.ALARMS
                else -> InterruptionFilter.UNKNOWN
            },
            // RINGTONE, IN_CALL, IN_COMMUNICATION, CALL_SCREENING, CALL_REDIRECT, COMMUNICATION_REDIRECT.
            callActive = am.mode > AudioManager.MODE_NORMAL,
        )
    }

    private fun describe(s: AudioSnapshot) =
        "ring=${s.ringVolume}/${s.ringMax} notification=${s.notificationVolume}/${s.notificationMax} " +
            "ringer=${s.ringerMode} filter=${s.interruptionFilter} call=${s.callActive}"

    private fun streamOf(stream: GuardStream) = when (stream) {
        GuardStream.RING -> AudioManager.STREAM_RING
        GuardStream.NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
    }

    private fun isDeviceOwner(): Boolean = try {
        getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(packageName) == true
    } catch (t: Throwable) {
        false
    }

    private inline fun safely(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.w(GUARD_TAG, "$what failed", t)
        }
    }

    companion object {
        private const val CHANNEL_ID = "guard"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_REASON = "reason"
        private const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
        private const val ZEN_MODE = "zen_mode"
        private const val TICK_MILLIS = 30_000L
        private const val DEBOUNCE_MILLIS = 150L
        private const val MAX_REACTIVE_CORRECTIONS = 5
        private const val LIMIT_WINDOW_MILLIS = 30_000L
        private const val RESTART_WAIT_MILLIS = 3_000L
        private const val FOREGROUND_RETRY_MILLIS = 10 * 60_000L

        /** Written on the main thread. */
        @Volatile var running = false
            private set

        @Volatile var deferredForCall = false
            private set

        /** Number of checks run in this process; for the debug hook (shows the guard is idle). */
        @Volatile var checks = 0L
            private set

        private fun now() = SystemClock.elapsedRealtime()

        /**
         * Starts the guard unless it already runs in this process. Never throws; a refused start is recorded.
         * [inForeground]: called from a visible activity. [force] (package update) ignores the back-off after a
         * failed `startForeground`.
         */
        fun start(
            context: Context,
            reason: String,
            inForeground: Boolean = false,
            force: Boolean = false,
            ignoreRunning: Boolean = false,
        ) {
            if (running && !ignoreRunning) return
            val intent = Intent(context, VolumeGuardService::class.java).putExtra(EXTRA_REASON, reason)
            try {
                if (inForeground) {
                    try {
                        // Not startForegroundService: after that, a failing startForeground makes the system kill
                        // the process (observed). A plain start, allowed while the activity is visible, only ends
                        // the service in that case.
                        context.startService(intent)
                        return
                    } catch (e: IllegalStateException) {
                        // BackgroundServiceStartNotAllowedException: not in front after all; use the foreground path.
                        Log.w(GUARD_TAG, "plain start ($reason) refused, trying startForegroundService", e)
                    }
                }
                if (!force && guardRecord(context).foregroundFailedWithin(FOREGROUND_RETRY_MILLIS)) {
                    Log.w(GUARD_TAG, "not starting ($reason): startForeground failed recently")
                    return
                }
                context.startForegroundService(intent)
            } catch (t: Throwable) {
                // ForegroundServiceStartNotAllowedException (background start without Device Owner) and others.
                Log.w(GUARD_TAG, "start ($reason) refused", t)
                try {
                    guardRecord(context).recordSetupFailure("start:${t.javaClass.simpleName}")
                } catch (e: Throwable) {
                    Log.w(GUARD_TAG, "record failed", e)
                }
            }
        }

        /**
         * Stop, wait until the service is gone (at most [RESTART_WAIT_MILLIS]), then start. Blocks: call it off the
         * main thread, because `running` is cleared by `onDestroy` on the main thread. If the service is still
         * reported running after the wait, the start is issued anyway so that a pending stop cannot be the last word.
         */
        fun restart(context: Context, reason: String) {
            stop(context)
            val deadline = now() + RESTART_WAIT_MILLIS
            while (running && now() < deadline) {
                try {
                    Thread.sleep(50)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            if (running) Log.w(GUARD_TAG, "restart ($reason): still running after the wait, starting anyway")
            start(context, reason, inForeground = true, force = true, ignoreRunning = true)
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, VolumeGuardService::class.java))
            } catch (t: Throwable) {
                Log.w(GUARD_TAG, "stop failed", t)
            }
        }
    }
}
