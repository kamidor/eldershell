package dev.eldershell.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.eldershell.app.R
import dev.eldershell.app.admin.PinChecker
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_PIN_DIGITS = 8

/**
 * The PIN pad does not grow with the system font: title, message, four rows of keys and "Back" must all fit on a small
 * screen at every font size the admin area offers (up to 130 %), and the pad is for the caregiver.
 */
private const val PIN_PAD_MAX_FONT_SCALE = 1f

/** Title "PIN" and nothing else about what this is for. */
@Composable
fun PinScreen(checker: PinChecker, onSuccess: () -> Unit, onBack: () -> Unit) {
    PinEntry(title = stringResource(R.string.pin_title), checker = checker, onSuccess = onSuccess, onBack = onBack)
}

/**
 * Masked PIN input with a number pad, checked by [checker]. The check runs in [PinChecker.offload]; while it runs,
 * keys and OK are ignored, so a double tap cannot count as two attempts. Nothing on screen changes for it.
 * Input is not saved: after process death the screen is not restored anyway.
 */
@Composable
fun PinEntry(title: String, checker: PinChecker, onSuccess: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    // The running check; cancelled when the app stops, so it does not outlive the pad (its result is dropped).
    var check by remember { mutableStateOf<Job?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) check?.cancel()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var wrongLeft by remember { mutableStateOf<Int?>(null) }
    var lockedMillis by remember { mutableLongStateOf(checker.lockedRemainingMillis()) }

    // Counts the pause down; also covers entering the screen while a pause from an earlier visit still runs.
    LaunchedEffect(lockedMillis > 0) {
        while (lockedMillis > 0) {
            delay(250)
            lockedMillis = checker.lockedRemainingMillis()
        }
    }

    val message = when {
        lockedMillis > 0 -> ((lockedMillis + 999) / 1000).toInt().let {
            pluralStringResource(
                R.plurals.pin_locked,
                it,
                it,
            )
        }
        wrongLeft != null -> stringResource(R.string.pin_wrong, wrongLeft!!)
        else -> ""
    }
    PinPad(
        title = title,
        message = message,
        accepting = !checking && lockedMillis <= 0,
        busy = checking,
        onSubmit = { entered ->
            checking = true
            // Undispatched: with an empty offload context (fakes) the whole check finishes inside the click.
            check = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    val r = withContext(checker.offload) { checker.check(entered) }
                    when (r) {
                        PinChecker.Result.Correct -> onSuccess()
                        is PinChecker.Result.Wrong -> wrongLeft = r.attemptsLeft
                        is PinChecker.Result.Locked -> {
                            wrongLeft = null
                            lockedMillis = r.remainingMillis
                        }
                    }
                } finally {
                    checking = false
                }
            }
        },
        onBack = onBack,
    )
}

/**
 * The large number pad of the PIN screen: title, masked input, a message line and the keys. [onSubmit] gets the
 * entered digits; the input is cleared on submit. While [accepting] is false keys and OK do nothing. [busy] only
 * marks the pad for tests (`pinChecking`), it changes nothing on screen. Laid out as at 100 % font size whatever the
 * system font size ([PIN_PAD_MAX_FONT_SCALE]); "Delete" and "OK" shrink rather than wrap.
 */
@Composable
fun PinPad(
    title: String,
    message: String,
    accepting: Boolean,
    onSubmit: (String) -> Unit,
    onBack: () -> Unit,
    busy: Boolean = false,
) {
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, minOf(density.fontScale, PIN_PAD_MAX_FONT_SCALE)),
    ) {
        PinPadContent(title, message, accepting, onSubmit, onBack, busy)
    }
}

@Composable
private fun PinPadContent(
    title: String,
    message: String,
    accepting: Boolean,
    onSubmit: (String) -> Unit,
    onBack: () -> Unit,
    busy: Boolean,
) {
    var input by remember { mutableStateOf("") }

    fun press(d: String) {
        if (accepting && input.length < MAX_PIN_DIGITS) input += d
    }

    fun submit() {
        if (input.isEmpty() || !accepting) return
        val entered = input
        input = ""
        onSubmit(entered)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag(if (busy) "pinChecking" else "pinPad"),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
        Text(
            text = "●".repeat(input.length),
            style = MaterialTheme.typography.headlineLarge,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(top = 8.dp).testTag("pinDisplay"),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("pinMessage"),
        )
        listOf("123", "456", "789").forEach { row ->
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                row.forEach { d -> Key(d.toString(), Modifier.weight(1f)) { press(d.toString()) } }
            }
        }
        Row(modifier = Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BigButton(
                text = stringResource(R.string.delete),
                onClick = { input = input.dropLast(1) },
                kind = ButtonKind.Neutral,
                shrinkToFit = true,
                modifier = Modifier.weight(1f).fillMaxHeight().padding(4.dp),
            )
            Key("0", Modifier.weight(1f)) { press("0") }
            BigButton(
                text = stringResource(R.string.pin_ok),
                onClick = ::submit,
                enabled = input.isNotEmpty() && accepting,
                shrinkToFit = true,
                modifier = Modifier.weight(1f).fillMaxHeight().padding(4.dp),
            )
        }
        BigButton(
            text = stringResource(R.string.back),
            onClick = onBack,
            kind = ButtonKind.Neutral,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
        )
    }
}
