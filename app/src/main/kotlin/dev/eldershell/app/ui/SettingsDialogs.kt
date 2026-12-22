package dev.eldershell.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import kotlin.math.roundToInt

/**
 * Whether "Reset to default" would change [value]: the default is clamped into [lowest]..[highest] like any stored
 * value (a call volume at call start never below the minimum call volume, see `SettingsCodec.sanitize`), so a reset
 * that would store the value it has already is not offered.
 */
fun resetChangesValue(value: Int, default: Int, lowest: Int, highest: Int): Boolean =
    value != default.coerceIn(lowest, highest)

/**
 * Edits a number (a percentage unless [label] says otherwise) between [lowest] and [highest] in steps of [step]. The
 * slider cannot go below [lowest]; the stored value is clamped again when it is written. "Reset to default" stores
 * [default] at once; it is off while that would change nothing ([resetChangesValue]).
 */
@Composable
fun PercentDialog(
    title: String,
    hint: String,
    value: Int,
    default: Int,
    lowest: Int,
    onSave: (Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    step: Int = 10,
    highest: Int = 100,
    /** How a value reads; "70 %" by default. */
    label: @Composable (Int) -> String = { stringResource(R.string.admin_config_percent, it) },
) {
    var current by remember { mutableIntStateOf(value.coerceIn(lowest, highest)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(hint, style = MaterialTheme.typography.bodyMedium)
                Text(
                    label(current),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.testTag("settingValue"),
                )
                // A range without room (a target whose minimum is already 100 %) has nothing to slide.
                if (highest > lowest) {
                    StepSlider(
                        value = current.toFloat(),
                        onValueChange = { v ->
                            current =
                                (((v - lowest) / step).roundToInt() * step + lowest).coerceIn(lowest, highest)
                        },
                        valueRange = lowest.toFloat()..highest.toFloat(),
                        steps = ((highest - lowest) / step - 1).coerceAtLeast(0),
                        modifier = Modifier.testTag("settingSlider"),
                    )
                }
                Text(
                    stringResource(R.string.admin_setting_default, label(default)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = onReset,
                    enabled = resetChangesValue(value, default, lowest, highest),
                    modifier = Modifier.testTag("settingReset"),
                ) {
                    Text(stringResource(R.string.admin_setting_reset))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(current.coerceIn(lowest, highest)) },
                modifier = Modifier.testTag("settingSave"),
            ) {
                Text(stringResource(R.string.admin_setting_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        modifier = Modifier.testTag("settingDialog"),
    )
}

/** Asks before a change that makes the phone less protected; [onConfirm] applies it. */
@Composable
fun ConfirmChangeDialog(text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_setting_confirm_title)) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("confirmChange")) {
                Text(stringResource(R.string.admin_setting_confirm_do))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("cancelChange")) {
                Text(
                    stringResource(R.string.cancel),
                )
            }
        },
        modifier = Modifier.testTag("confirmDialog"),
    )
}

/** A slider over [valueRange] with [steps] stops in between. Its thumb stands at the stop nearest to [value]. */
@Composable
fun StepSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    modifier: Modifier = Modifier,
) {
    val state = remember(steps, valueRange) { SliderState(value, steps, valueRange) }
    state.value = value
    Slider(state = state, onValueChange = onValueChange, modifier = modifier)
}
