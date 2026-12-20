package dev.eldershell.app.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.apps.AppLabel
import dev.eldershell.app.apps.ResolvedAppButton
import dev.eldershell.app.ui.theme.Space

@Composable
fun AppLabel.asString(): String = when (this) {
    is AppLabel.Res -> stringResource(id)
    is AppLabel.Text -> value
}

/** Second page with the apps that do not fit the fixed home screen. Order follows [appButtons]. */
@Composable
fun AppsScreen(appButtons: List<ResolvedAppButton>, onLaunchApp: (Intent) -> Unit, onBack: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.Large),
        verticalArrangement = Arrangement.spacedBy(Space.Medium),
    ) {
        Text(
            text = stringResource(R.string.apps),
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.padding(top = 8.dp),
        )
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Space.Medium),
        ) {
            items(appButtons, key = { it.key }) { app ->
                BigButton(
                    text = app.label.asString(),
                    onClick = { app.intent?.let(onLaunchApp) },
                    enabled = app.intent != null,
                    kind = ButtonKind.Neutral,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        BigButton(
            text = stringResource(R.string.back),
            onClick = onBack,
            kind = ButtonKind.Neutral,
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        )
    }
}
