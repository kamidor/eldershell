package dev.eldershell.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.eldershell.app.power.BatterySource
import dev.eldershell.app.power.showChargeHint

/**
 * Whether the home screen shows the charge hint ("Please charge"). The battery is observed while the activity is started; the shown
 * state lives with the caller, so the hysteresis also holds across sub-screens. Off when [threshold] is 0 or less.
 */
@Composable
fun rememberChargeHint(source: BatterySource, threshold: Int): Boolean {
    // A new threshold starts afresh: a hint shown against the old one (before the settings were loaded, or before
    // the admin changed it) is not held by the hysteresis of the new one.
    var shown by remember(threshold) { mutableStateOf(false) }
    LifecycleStartEffect(source, threshold) {
        val handle = if (threshold <= 0) {
            null
        } else {
            try {
                source.observe { shown = showChargeHint(it, shown, threshold) }
            } catch (e: Exception) {
                shown = false
                null
            }
        }
        onStopOrDispose {
            try {
                handle?.close()
            } catch (e: Exception) {
                // Nothing to do: the receiver is gone with the process anyway.
            }
        }
    }
    return threshold > 0 && shown
}
