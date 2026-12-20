package dev.eldershell.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.ui.theme.Radius
import dev.eldershell.app.ui.theme.Space
import dev.eldershell.app.ui.theme.SubtleBorder
import kotlinx.coroutines.delay

/** [name] is null when only a typed number is known. */
@Composable
fun ConfirmCallDialog(name: String?, number: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    // A trembling double tap on a tile must not confirm the call by itself.
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(Config.CONFIRM_ARM_DELAY_MILLIS)
        armed = true
    }
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(Space.Large),
            shape = Radius.Dialog,
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = Space.DialogElevation,
            border = BorderStroke(Space.Hairline, SubtleBorder),
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(Space.ExtraLarge),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.Large),
            ) {
                Text(
                    text = name ?: number,
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (name != null) {
                    Text(text = number, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                }
                BigButton(
                    text = stringResource(R.string.call),
                    onClick = onConfirm,
                    enabled = armed,
                    kind = ButtonKind.Call,
                    icon = Icons.Filled.Phone,
                    modifier = Modifier.fillMaxWidth(),
                )
                BigButton(
                    text = stringResource(R.string.cancel),
                    onClick = onCancel,
                    kind = ButtonKind.Neutral,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
