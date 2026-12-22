package dev.eldershell.app.ui

import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminIntents

@Composable
internal fun AppsSection(
    managedCount: Int?,
    signalMarker: Boolean,
    enabled: Boolean,
    onManageApps: () -> Unit,
    onOpen: (Intent) -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_apps))
    NavigationRow(
        headline = stringResource(R.string.admin_manage_apps),
        icon = Icons.AutoMirrored.Filled.List,
        enabled = enabled,
        onClick = onManageApps,
        supporting = managedCount?.let { pluralStringResource(R.plurals.admin_manage_apps_count, it, it) },
    )
    NavigationRow(
        stringResource(R.string.admin_open_play_store),
        Icons.Filled.ShoppingCart,
        enabled,
        { onOpen(AdminIntents.playStore()) },
    )
    NavigationRow(
        stringResource(R.string.admin_open_settings),
        Icons.Filled.Settings,
        enabled,
        { onOpen(AdminIntents.settings()) },
    )
    NavigationRow(
        stringResource(R.string.admin_open_phone),
        Icons.Filled.Phone,
        enabled,
        { onOpen(AdminIntents.phone()) },
    )
    NavigationRow(
        stringResource(R.string.admin_open_contacts),
        Icons.Filled.Person,
        enabled,
        { onOpen(AdminIntents.contacts()) },
    )
    if (signalMarker) {
        NavigationRow(
            stringResource(R.string.admin_open_listener_settings),
            Icons.Filled.Notifications,
            enabled,
            { onOpen(AdminIntents.notificationListenerSettings()) },
        )
    }
}
