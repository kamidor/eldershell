package dev.eldershell.app.update

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import dev.eldershell.app.guard.CallState
import dev.eldershell.app.policy.DeviceOwnerRelease
import dev.eldershell.app.policy.PolicyApplier
import java.time.LocalTime

/** Reads [GateInputs] from the system. Every value that cannot be read is null, which blocks the install. */
object SystemGate {
    fun read(app: Context, window: NightWindow): GateInputs {
        val now = SystemClock.elapsedRealtime()
        // Normally registered at process start; retried here if that failed.
        CallQuietObserver.ensure(app)
        val policy = safe { PolicyApplier(app) }
        val battery = safe { app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        val call = safe { callActive(app) }
        if (call == true) CallQuiet.noteCall(now)
        return GateInputs(
            deviceOwner = safe {
                app.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(
                    app.packageName,
                )
            },
            escaped = safe { policy?.isEscaped() },
            // Unknown (an unreadable window or boot count) blocks, like every value that cannot be read.
            maintenance = safe { policy?.maintenanceActiveOrUnknown() },
            userUnlocked = safe { app.getSystemService(UserManager::class.java)?.isUserUnlocked },
            callActive = call,
            minutesSinceCall = CallQuiet.minutesSinceCall(now),
            callSeen = CallQuiet.callSeen(),
            freeBytes = safe { StatFs(app.noBackupFilesDir.path).availableBytes },
            batteryPercent = battery?.let { intent ->
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (level < 0 || scale <= 0) null else level * 100 / scale
            },
            charging = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)?.let { if (it < 0) null else it != 0 },
            minutesSinceBoot = now / 60_000,
            localMinuteOfDay = safe { LocalTime.now().let { it.hour * 60 + it.minute } },
            window = window,
            screenOn = safe { app.getSystemService(PowerManager::class.java)?.isInteractive },
            releasingDeviceOwner = DeviceOwnerRelease.inProgress(),
        )
    }

    /** Whether a call is going on now (see [callActive]); null if it cannot be read. Never throws. */
    fun callActiveNow(app: Context): Boolean? = safe { callActive(app) }

    /**
     * The audio mode (phone and VoIP calls), then Telecom and every SIM through the same reader as the home screen
     * after a call ([CallState]); null if it cannot be read.
     */
    private fun callActive(app: Context): Boolean? {
        val mode = app.getSystemService(AudioManager::class.java)?.mode ?: return null
        if (mode != AudioManager.MODE_NORMAL) return true
        return CallState.telecomOrSimInCall(app)
    }

    private inline fun <T> safe(block: () -> T): T? = try {
        block()
    } catch (t: Throwable) {
        Log.w(UPDATE_TAG, "install condition not readable", t)
        null
    }
}
