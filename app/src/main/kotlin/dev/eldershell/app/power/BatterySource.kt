package dev.eldershell.app.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.core.content.ContextCompat

/** Battery state for the charge hint, injectable for tests. */
interface BatterySource {
    /**
     * Calls [onReading] on the main thread with the current reading (if known) and on every change until the
     * returned handle is closed.
     */
    fun observe(onReading: (BatteryReading?) -> Unit): AutoCloseable
}

/** No battery information: the hint never shows. */
object NoBattery : BatterySource {
    override fun observe(onReading: (BatteryReading?) -> Unit) = AutoCloseable {}
}

/** The sticky `ACTION_BATTERY_CHANGED` broadcast. Never throws: a failure means "no reading". */
class SystemBatterySource(context: Context) : BatterySource {
    private val context = context.applicationContext ?: context

    override fun observe(onReading: (BatteryReading?) -> Unit): AutoCloseable {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                onReading(i?.let(::read))
            }
        }
        val sticky = try {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (e: Exception) {
            Log.w(TAG, "battery receiver not registered", e)
            return AutoCloseable {}
        }
        // The sticky broadcast is the current state: the hint is right from the first frame.
        onReading(sticky?.let(::read))
        return AutoCloseable {
            try {
                context.unregisterReceiver(receiver)
            } catch (e: Exception) {
                Log.w(TAG, "battery receiver not unregistered", e)
            }
        }
    }

    private fun read(intent: Intent): BatteryReading? = try {
        batteryReading(
            present = intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true),
            level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
        )
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val TAG = "ElderShellBattery"
    }
}
