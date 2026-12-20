package dev.eldershell.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import dev.eldershell.app.R
import dev.eldershell.app.markers.MissedCallLabel
import dev.eldershell.app.markers.MissedCallMark
import dev.eldershell.app.markers.MissedCallTexts
import dev.eldershell.app.markers.missedCallLabel
import java.time.ZoneId

/**
 * [tick] changes every minute (system clock tick), after a time or time zone change, and whenever the resume key
 * changes: it drives the clock and the expiry of the missed-call markers. [timeSet] changes only after a time or time
 * zone change: the call log is then read again, since its query window depends on the clock.
 */
data class ClockTicks(val tick: Int, val timeSet: Int)

@Composable
fun rememberClockTicks(resumeKey: Int): ClockTicks {
    var tick by remember { mutableIntStateOf(0) }
    var timeSet by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                tick++
                if (i?.action == Intent.ACTION_TIME_CHANGED || i?.action == Intent.ACTION_TIMEZONE_CHANGED) timeSet++
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        // A failure leaves the clock to the resume key instead of crashing the home screen.
        val registered = try {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            true
        } catch (e: Exception) {
            Log.w("ElderShellMarker", "clock receiver not registered (${e.javaClass.simpleName})")
            false
        }
        tick++
        onDispose {
            if (registered) {
                try {
                    context.unregisterReceiver(receiver)
                } catch (e: Exception) {
                    Log.w("ElderShellMarker", "clock receiver not unregistered (${e.javaClass.simpleName})")
                }
            }
        }
    }
    LaunchedEffect(resumeKey) { tick++ }
    return ClockTicks(tick, timeSet)
}

/** The marker line texts for every marked contact, in the words of the string resources. */
@Composable
fun missedCallLabels(marks: Map<Long, MissedCallMark>, nowMillis: Long, zone: ZoneId): Map<Long, MissedCallLabel> {
    val texts = MissedCallTexts(
        once = stringResource(R.string.missed_call_once),
        several = stringResource(R.string.missed_call_several),
        yesterday = stringResource(R.string.missed_call_yesterday),
        locale = textLocale(),
        clock = systemClockPattern(),
    )
    return remember(marks, nowMillis, zone, texts) {
        marks.mapValues { (_, mark) -> missedCallLabel(mark, nowMillis, zone, texts) }
    }
}

/** As shown: if the line ever wraps, it wraps only after the comma. */
fun MissedCallLabel.display(): String = lead.replace(' ', '\u00A0') + ", " + time.replace(' ', '\u00A0')
