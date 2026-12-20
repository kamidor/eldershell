package dev.eldershell.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.ui.theme.NeutralOutline
import dev.eldershell.app.ui.theme.Radius
import dev.eldershell.app.ui.theme.Space
import dev.eldershell.app.ui.theme.SurfaceWhite

@Composable
fun DialPadScreen(onCall: (String) -> Unit, onBack: () -> Unit) {
    // Leaving the screen drops this state, so the number is cleared.
    var number by rememberSaveable { mutableStateOf("") }
    fun press(d: String) {
        if (number.length < Config.MAX_DIAL_DIGITS) number += d
    }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = Space.Medium)) {
        // Framed field, visible also while empty.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = Space.Small, horizontal = Space.Tiny)
                .heightIn(min = 88.dp)
                .background(SurfaceWhite, Radius.Button)
                .border(BorderStroke(Space.Outline, NeutralOutline), Radius.Button)
                .padding(horizontal = Space.Medium),
            contentAlignment = Alignment.Center,
        ) {
            // Shrinks with the number so that all digits stay visible on one line.
            BasicText(
                text = number,
                style = MaterialTheme.typography.headlineLarge.copy(
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 44.sp),
                modifier = Modifier.fillMaxWidth().testTag("dialDisplay"),
            )
        }
        // Telephone layout: 1-9 in three rows, the zero centred below the 8.
        listOf("123", "456", "789").forEach { row ->
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                row.forEach { d -> Key(d.toString(), Modifier.weight(1f)) { press(d.toString()) } }
            }
        }
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            Key("0", Modifier.weight(1f)) { press("0") }
            // Same size as a digit key; the label shrinks instead of wrapping.
            BigButton(
                text = stringResource(R.string.delete),
                onClick = { number = number.dropLast(1) },
                kind = ButtonKind.Neutral,
                shrinkToFit = true,
                modifier = Modifier.weight(1f).fillMaxHeight().padding(Space.Tiny),
            )
        }
        BigButton(
            text = stringResource(R.string.call),
            onClick = { onCall(number) },
            enabled = number.isNotEmpty(),
            kind = ButtonKind.Call,
            icon = Icons.Filled.Phone,
            modifier = Modifier.fillMaxWidth().padding(Space.Tiny),
        )
        BigButton(
            text = stringResource(R.string.back),
            onClick = onBack,
            kind = ButtonKind.Neutral,
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            modifier = Modifier.fillMaxWidth().padding(
                start = Space.Tiny,
                end = Space.Tiny,
                top = Space.Tiny,
                bottom = Space.Small,
            ),
        )
    }
}

@Composable
internal fun Key(label: String, modifier: Modifier, onClick: () -> Unit) {
    BigButton(
        text = label,
        onClick = onClick,
        kind = ButtonKind.Key,
        fontSize = 40.sp,
        modifier = modifier.fillMaxHeight().padding(Space.Tiny),
    )
}
