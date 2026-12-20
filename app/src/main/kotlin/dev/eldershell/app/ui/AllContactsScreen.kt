package dev.eldershell.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.contacts.Contact
import dev.eldershell.app.markers.MissedCallLabel
import dev.eldershell.app.ui.theme.Accent
import dev.eldershell.app.ui.theme.MarkerFill
import dev.eldershell.app.ui.theme.MarkerText
import dev.eldershell.app.ui.theme.Radius
import dev.eldershell.app.ui.theme.Space
import dev.eldershell.app.ui.theme.SubtleBorder
import dev.eldershell.app.ui.theme.SurfaceWhite

@Composable
fun AllContactsScreen(
    contacts: List<Contact>?,
    permissionsGranted: Boolean,
    onRequestPermissions: () -> Unit,
    onContact: (Contact) -> Unit,
    onBack: () -> Unit,
    missedCalls: Map<Long, MissedCallLabel> = emptyMap(),
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.Large),
        verticalArrangement = Arrangement.spacedBy(Space.Medium),
    ) {
        Text(
            text = stringResource(R.string.all_contacts),
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.padding(top = 8.dp),
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (!permissionsGranted) {
                PermissionRequest(onRequestPermissions)
            } else if (contacts != null && contacts.isEmpty()) {
                Text(
                    text = stringResource(R.string.all_contacts_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(16.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(Space.Medium),
                ) {
                    items(contacts.orEmpty(), key = { it.id }) {
                        ContactRow(it, missedCalls[it.id], onClick = { onContact(it) })
                    }
                }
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

/** [missed]: the row is marked and shows the marker line in place of the number, in the same room. */
@Composable
private fun ContactRow(contact: Contact, missed: MissedCallLabel?, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp),
        shape = Radius.Button,
        color = if (missed == null) SurfaceWhite else MarkerFill,
        shadowElevation = Space.CardElevation,
        border = if (missed == null) BorderStroke(Space.Hairline, SubtleBorder) else markerBorder(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Space.Large, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text(
                    text = contact.name,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val number = @Composable { mod: Modifier ->
                    Text(
                        text = contact.number,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = mod,
                    )
                }
                if (missed == null) {
                    number(Modifier)
                } else {
                    MarkerLabelOver(
                        text = missed.display(),
                        style = MaterialTheme.typography.labelMedium.copy(color = MarkerText),
                        maxLines = 1,
                        semanticsText = missed.text,
                        textAlign = TextAlign.Start,
                        // Fixed room (the number line); a large system font would push the time off the row.
                        ignoreFontScale = true,
                        reserve = number,
                    )
                }
            }
            Spacer(Modifier.width(Space.Medium))
            Icon(Icons.Filled.Phone, contentDescription = null, modifier = Modifier.size(32.dp), tint = Accent)
        }
    }
}
