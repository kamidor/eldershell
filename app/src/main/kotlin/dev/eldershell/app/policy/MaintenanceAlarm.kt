package dev.eldershell.app.policy

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/** What this process knows about the maintenance alarm. [Unknown] after a process start: one may still be pending. */
sealed interface AlarmState {
    data object Unknown : AlarmState
    data object None : AlarmState
    data class At(val elapsed: Long) : AlarmState
}

sealed interface AlarmAction {
    data class Schedule(val elapsed: Long) : AlarmAction
    data object Cancel : AlarmAction
    data object Keep : AlarmAction
}

/**
 * Keeps one alarm at the end of an active maintenance window and none otherwise. [remainingMillis] 0 means no
 * active window. A deadline that moved by more than [toleranceMillis] (new window) is scheduled again.
 */
fun maintenanceAlarmAction(
    remainingMillis: Long,
    now: Long,
    state: AlarmState,
    toleranceMillis: Long = 1_000,
): AlarmAction {
    if (remainingMillis <= 0) return if (state == AlarmState.None) AlarmAction.Keep else AlarmAction.Cancel
    val deadline = now + remainingMillis
    return if (state is AlarmState.At && kotlin.math.abs(state.elapsed - deadline) <= toleranceMillis) {
        AlarmAction.Keep
    } else {
        AlarmAction.Schedule(deadline)
    }
}

/**
 * What is known after the alarm for [firedAt] went off ([firedAt] null: not readable). Only the alarm this process
 * set is gone; a newer window's alarm set meanwhile is still pending, and anything else is not known, so the next
 * sync cancels or schedules instead of trusting it.
 */
fun alarmStateAfterFired(state: AlarmState, firedAt: Long?, toleranceMillis: Long = 1_000): AlarmState = when {
    state !is AlarmState.At -> AlarmState.Unknown
    firedAt == null -> AlarmState.Unknown
    kotlin.math.abs(state.elapsed - firedAt) <= toleranceMillis -> AlarmState.None
    else -> state
}

/** The platform side of the alarm. Implementations may throw. */
interface MaintenanceAlarmOps {
    fun schedule(elapsed: Long)
    fun cancel()
}

/**
 * `setWindow` with `ELAPSED_REALTIME_WAKEUP`: needs no exact-alarm permission and wakes the phone. The platform may
 * widen the window (to 10 minutes from Android 12 on) and defers it while the phone is in Doze; the guard tick and
 * the home screen's resume stay as further triggers.
 */
class SystemMaintenanceAlarm(private val context: Context) : MaintenanceAlarmOps {
    override fun schedule(elapsed: Long) {
        alarmManager().setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, WINDOW_MILLIS, pendingIntent(elapsed))
    }

    override fun cancel() {
        alarmManager().cancel(pendingIntent(null))
    }

    private fun alarmManager(): AlarmManager = context.getSystemService(AlarmManager::class.java)!!

    private fun pendingIntent(elapsed: Long?): PendingIntent {
        val intent = Intent(context, MaintenanceAlarmReceiver::class.java).setAction(ACTION)
        if (elapsed != null) intent.putExtra(EXTRA_AT, elapsed)
        return PendingIntent.getBroadcast(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        const val ACTION = "dev.eldershell.app.MAINTENANCE_END"
        const val EXTRA_AT = "at"
        private const val WINDOW_MILLIS = 60_000L
    }
}

/** Fires at the end of a maintenance window and re-applies the policy, which ends the expired window. */
class MaintenanceAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SystemMaintenanceAlarm.ACTION) return
        val at = intent.getLongExtra(SystemMaintenanceAlarm.EXTRA_AT, -1)
        val pending = goAsync()
        val app = context.applicationContext ?: context
        // Off the main thread: enforce() may wait for the policy lock.
        ReceiverWork.run("maintenance alarm", pending::finish) {
            val late = if (at >= 0) SystemClock.elapsedRealtime() - at else null
            Log.i(TAG, "maintenance alarm fired, late=${late ?: "?"} ms")
            PolicyApplier(app).onMaintenanceAlarmFired(at.takeIf { it >= 0 })
        }
    }

    private companion object {
        const val TAG = "ElderShellPolicy"
    }
}
