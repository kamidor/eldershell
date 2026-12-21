package dev.eldershell.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.apps.InstalledApp
import dev.eldershell.app.settings.DeviceSettings

/** "Signal (default)", or the chosen app's stored name and package. */
@Composable
fun homeAppText(settings: DeviceSettings): String = if (settings.homeAppIsDefault) {
    stringResource(R.string.admin_home_app_default, stringResource(R.string.app_signal))
} else {
    settings.homeAppName.ifEmpty { settings.homeAppPackage } + " (" + settings.homeAppPackage + ")"
}

/**
 * Picks the app of the home page's app button: the default (Signal, on top, also when it is not installed) or one of
 * the apps with a launcher entry that [load] returns (null: the list could not be read). [onPick] gets the package and
 * the app's name, both empty for the default. No free text: a typo would leave a dead button.
 */
@Composable
fun HomeAppDialog(
    settings: DeviceSettings,
    load: suspend () -> List<InstalledApp>?,
    onPick: (packageName: String, name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val loaded = load()
        if (loaded == null) failed = true else apps = loaded.filter { it.packageName != Config.SIGNAL_PACKAGE }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_home_app)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.admin_home_app_hint), style = MaterialTheme.typography.bodyMedium)
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).testTag("homeAppList")) {
                    item(key = "default") {
                        ChoiceRow(
                            name = stringResource(R.string.admin_home_app_default, stringResource(R.string.app_signal)),
                            detail = null,
                            selected = settings.homeAppIsDefault,
                            tag = "homeApp:default",
                            onClick = { onPick("", "") },
                        )
                    }
                    val list = apps
                    when {
                        failed -> item { Note(stringResource(R.string.manage_apps_load_failed)) }
                        list == null -> item { Note(stringResource(R.string.manage_apps_loading)) }
                        list.isEmpty() -> item { Note(stringResource(R.string.manage_apps_empty)) }
                        else -> items(list, key = { it.packageName }) { app ->
                            ChoiceRow(
                                name = app.label,
                                detail = app.packageName,
                                selected = app.packageName == settings.homeAppPackage,
                                tag = "homeApp:${app.packageName}",
                                onClick = { onPick(app.packageName, app.label) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        modifier = Modifier.testTag("homeAppDialog"),
    )
}

@Composable
private fun ChoiceRow(name: String, detail: String?, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp)
            .testTag(tag),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(name)
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
}
