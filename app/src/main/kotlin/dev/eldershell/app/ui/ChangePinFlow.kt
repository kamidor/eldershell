package dev.eldershell.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.eldershell.app.R
import dev.eldershell.app.admin.NewPinProblem
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.admin.newPinProblem

private enum class ChangePinStep { CURRENT, NEW, REPEAT }

/**
 * "Change PIN": current PIN (through the shared [checker], so its attempt throttle applies and the build PIN is
 * accepted as well), then the new PIN twice. All three on the PIN screen's number pad. Rule violations show on the
 * pad and do not count as wrong attempts; a mismatch starts the new PIN over.
 *
 * @param onSave gets the new PIN once both entries agree and pass the rules; the caller stores it off the main thread
 *   via [PinChecker.change] and leaves the flow.
 */
@Composable
fun ChangePinFlow(checker: PinChecker, onSave: (newPin: String, repeated: String) -> Unit, onBack: () -> Unit) {
    var step by remember { mutableStateOf(ChangePinStep.CURRENT) }
    var first by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<NewPinProblem?>(null) }

    // A fresh pad per step, so no input or state of the previous one is carried over.
    key(step) {
        when (step) {
            ChangePinStep.CURRENT -> PinEntry(
                title = stringResource(R.string.admin_pin_current),
                checker = checker,
                onSuccess = { step = ChangePinStep.NEW },
                onBack = onBack,
            )
            ChangePinStep.NEW -> PinPad(
                title = stringResource(R.string.admin_pin_new),
                message =
                problem?.let { stringResource(problemText(it)) } ?: stringResource(R.string.admin_pin_new_hint),
                accepting = true,
                onSubmit = { pin ->
                    problem = newPinProblem(pin)
                    if (problem == null) {
                        first = pin
                        step = ChangePinStep.REPEAT
                    }
                },
                onBack = onBack,
            )
            ChangePinStep.REPEAT -> PinPad(
                title = stringResource(R.string.admin_pin_repeat),
                message = "",
                accepting = true,
                onSubmit = { repeated ->
                    problem = newPinProblem(first, repeated)
                    if (problem == null) {
                        onSave(first, repeated)
                    } else {
                        first = ""
                        step = ChangePinStep.NEW
                    }
                },
                onBack = onBack,
            )
        }
    }
}

fun problemText(problem: NewPinProblem) = when (problem) {
    NewPinProblem.LENGTH -> R.string.admin_pin_rule_length
    NewPinProblem.TRIVIAL -> R.string.admin_pin_rule_trivial
    NewPinProblem.MISMATCH -> R.string.admin_pin_rule_mismatch
}
