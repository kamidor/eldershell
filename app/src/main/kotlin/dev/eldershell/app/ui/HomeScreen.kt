package dev.eldershell.app.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.apps.ResolvedAppButton
import dev.eldershell.app.contacts.Contact
import dev.eldershell.app.contacts.ContactPhotoSource
import dev.eldershell.app.ui.theme.MarkerFill
import dev.eldershell.app.ui.theme.MarkerText
import dev.eldershell.app.ui.theme.Radius
import dev.eldershell.app.ui.theme.Space
import dev.eldershell.app.ui.theme.TileBorder
import dev.eldershell.app.ui.theme.TileFill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

@Composable
fun HomeScreen(
    favourites: List<Contact>?,
    permissionsGranted: Boolean,
    homeAppButton: ResolvedAppButton,
    onRequestPermissions: () -> Unit,
    onContact: (Contact) -> Unit,
    onAllContacts: () -> Unit,
    onDialPad: () -> Unit,
    onApps: () -> Unit,
    onLaunchApp: (Intent) -> Unit,
    onAdminGesture: () -> Unit,
    clockTick: Int,
    photoReloadKey: Int = 0,
    missedCallers: Set<Long> = emptySet(),
    missedContacts: Int = 0,
    appMarked: Boolean = false,
    chargeHint: Boolean = false,
    photos: ContactPhotoSource? = null,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.Large),
        verticalArrangement = Arrangement.spacedBy(Space.Medium),
    ) {
        ClockHeader(tick = clockTick, onLongPress = onAdminGesture, chargeHint = chargeHint)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                !permissionsGranted -> PermissionRequest(onRequestPermissions)
                favourites == null -> Unit
                favourites.isEmpty() -> Text(
                    text = stringResource(R.string.home_no_favourites),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(16.dp),
                )
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(Space.Medium),
                    verticalArrangement = Arrangement.spacedBy(Space.Medium),
                ) {
                    items(favourites, key = { it.id }) {
                        ContactTile(it, it.id in missedCallers, photos, photoReloadKey, onClick = { onContact(it) })
                    }
                }
            }
        }
        BigButton(
            text = stringResource(R.string.all_contacts),
            onClick = onAllContacts,
            modifier = Modifier.fillMaxWidth(),
            markerText = if (missedContacts > 0) stringResource(R.string.all_contacts_missed, missedContacts) else null,
        )
        BigButton(
            text = stringResource(R.string.dial_number),
            onClick = onDialPad,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Fixed layout: exactly these two buttons, always in this order. Any app name stays on one line and
            // shrinks; the marker says "<name> · new" in the same room.
            val homeAppLabel = homeAppButton.label.asString()
            BigButton(
                text = homeAppLabel,
                onClick = { homeAppButton.intent?.let(onLaunchApp) },
                enabled = homeAppButton.intent != null,
                kind = ButtonKind.Neutral,
                shrinkToFit = true,
                modifier = Modifier.weight(1f),
                markerText = if (appMarked) stringResource(R.string.app_new, homeAppLabel) else null,
            )
            BigButton(
                text = stringResource(R.string.apps),
                onClick = onApps,
                kind = ButtonKind.Neutral,
                shrinkToFit = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun PermissionRequest(onRequest: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.home_permission_hint),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        BigButton(
            text = stringResource(R.string.home_permission_button),
            onClick = onRequest,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Height of the phone icon line at the top of a tile; a marked tile has its marker line there instead. */
private val TILE_ICON_LINE = 28.dp

/** The tile's marker line is never larger than the name. */
private val TILE_MARKER_MAX_FONT = 30.sp

/**
 * [missed]: the tile is marked and the icon line becomes the marker line; size and place stay the same.
 * [photos]: source of the contact photo, null when photos are off; [reloadKey] makes it check for a changed photo.
 * A photo replaces the phone icon as a round avatar in the room above the name ([PhotoTileContent]); the name and the
 * tile keep their size and place. A marked tile shows the marker line there instead of the avatar: the missed call
 * matters more, and the two would take the same room. Without a photo (also while loading or after a failure) the
 * tile is the plain tile.
 */
@Composable
private fun ContactTile(
    contact: Contact,
    missed: Boolean,
    photos: ContactPhotoSource?,
    reloadKey: Int,
    onClick: () -> Unit,
) {
    val photoPx = with(LocalDensity.current) { PHOTO_LOAD_SIZE.roundToPx() }
    val photo = if (photos == null) null else rememberContactPhoto(photos, contact, photoPx, reloadKey)
    val name = @Composable {
        Text(
            text = contact.name,
            fontSize = 30.sp,
            lineHeight = 36.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
        shape = Radius.Tile,
        color = if (!missed) TileFill else MarkerFill,
        shadowElevation = Space.CardElevation,
        border = if (!missed) BorderStroke(Space.Outline, TileBorder) else markerBorder(),
    ) {
        when {
            missed -> MarkedTileContent(name, Modifier.padding(Space.Small))
            photo != null -> PhotoTileContent(photo, name, Modifier.padding(Space.Small))
            else -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(Space.Small),
            ) {
                Icon(
                    Icons.Filled.Phone,
                    contentDescription = null,
                    modifier = Modifier.size(TILE_ICON_LINE),
                    tint = TileBorder,
                )
                name()
            }
        }
    }
}

/** Size the photo is loaded at: a little above the largest avatar, so it stays sharp. */
private val PHOTO_LOAD_SIZE = 64.dp

/** Space between the avatar and the tile edge above it, and between the avatar and the name. */
private val AVATAR_GAP = Space.Tiny

/**
 * The name exactly where the plain tile has it (same arithmetic as [MarkedTileContent]); the avatar takes all the
 * room above it, from [AVATAR_GAP] below the tile edge (inside the padding) to [AVATAR_GAP] above the name. Never
 * smaller than the icon it replaces: the icon line is always above the name.
 */
@Composable
private fun PhotoTileContent(photo: ImageBitmap, name: @Composable () -> Unit, modifier: Modifier) {
    Layout(
        modifier = modifier,
        content = {
            Image(
                bitmap = photo,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.clip(CircleShape).testTag("tilePhoto"),
            )
            name()
        },
    ) { measurables, constraints ->
        val nameP = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val icon = TILE_ICON_LINE.roundToPx()
        val height = maxOf(constraints.minHeight, icon + nameP.height)
        val width = constraints.maxWidth
        val nameY = ((height - icon - nameP.height) / 2f).roundToInt() + icon
        // From the gap below the tile edge (inside the padding) to the gap above the name.
        val top = (Space.Small - AVATAR_GAP).roundToPx()
        val size = (nameY + top - AVATAR_GAP.roundToPx()).coerceIn(0, width)
        val avatarP = measurables[0].measure(Constraints.fixed(size, size))
        layout(width, height) {
            avatarP.place(((width - size) / 2f).roundToInt(), -top)
            nameP.place(((width - nameP.width) / 2f).roundToInt(), nameY)
        }
    }
}

/**
 * The photo for [contact], [sizePx] square: the last loaded one at once (no flash when the home screen comes back),
 * then checked again in the background whenever [reloadKey] changes (activity resume). Never goes back to "no photo"
 * while loading, and a failure keeps the photo shown: only a contact without a photo gives the plain tile.
 */
@Composable
private fun rememberContactPhoto(
    source: ContactPhotoSource,
    contact: Contact,
    sizePx: Int,
    reloadKey: Int,
): ImageBitmap? {
    var photo by remember(source, contact.id) { mutableStateOf(source.peekSafely(contact.id)) }
    LaunchedEffect(source, contact.id, sizePx, reloadKey) {
        try {
            photo = source.photo(contact, sizePx, sizePx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keeps what is shown.
        }
    }
    return photo
}

private fun ContactPhotoSource.peekSafely(contactId: Long): ImageBitmap? = try {
    peek(contactId)
} catch (e: Exception) {
    null
}

/**
 * The name stays exactly where the unmarked tile has it: icon line and name centred together in max(minimum height,
 * icon line + name). The marker line takes all the room above the name (at least the icon line) and its text shrinks
 * to fit.
 */
@Composable
private fun MarkedTileContent(name: @Composable () -> Unit, modifier: Modifier) {
    // Fixed short text, as large as the room allows: time, day and count are in the "All contacts" list.
    val text = stringResource(R.string.missed_call_once)
    Layout(
        modifier = modifier,
        content = {
            FittedText(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(color = MarkerText, textAlign = TextAlign.Center),
                maxLines = 1,
                maxFontSize = TILE_MARKER_MAX_FONT,
                semanticsText = text,
                // The room is fixed (at least the icon line), so the system font scale would only make it overflow.
                ignoreFontScale = true,
                modifier = Modifier
                    .padding(horizontal = Space.Tiny)
                    .testTag("tileMarker"),
            )
            name()
        },
    ) { measurables, constraints ->
        val nameP = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val icon = TILE_ICON_LINE.roundToPx()
        val height = maxOf(constraints.minHeight, icon + nameP.height)
        val width = constraints.maxWidth
        // Same arithmetic as Arrangement.Center and Alignment.CenterHorizontally in the unmarked column.
        val nameY = ((height - icon - nameP.height) / 2f).roundToInt() + icon
        val lineP = measurables[0].measure(Constraints.fixed(width, nameY))
        layout(width, height) {
            lineP.place(0, 0)
            nameP.place(((width - nameP.width) / 2f).roundToInt(), nameY)
        }
    }
}

/** [fixedTime] and [clock] (the time pattern) are for tests; by default the current time and the system's setting. */
@Composable
internal fun ClockHeader(
    tick: Int,
    onLongPress: () -> Unit,
    chargeHint: Boolean,
    fixedTime: LocalDateTime? = null,
    clock: String = systemClockPattern(),
) {
    var now by remember(fixedTime) { mutableStateOf(fixedTime ?: LocalDateTime.now()) }
    // [tick] follows the system clock (also after sleep or a time change) and activity resume, see [rememberClockTick].
    LaunchedEffect(tick) { now = fixedTime ?: LocalDateTime.now() }
    // In the language of the texts: "Freitag, 18. Dezember 2026" or "Friday, December 18, 2026".
    val locale = textLocale()
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    val timeFormat = remember(locale, clock) { DateTimeFormatter.ofPattern(clock, locale) }
    // The clock is the first thing to give way when space is short: it grows with the system font scale
    // only a little, so the buttons and tiles below keep their room.
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, 1.15f))) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                // Hidden admin entry: hold the clock for ADMIN_LONG_PRESS_MILLIS.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        val released = withTimeoutOrNull(Config.ADMIN_LONG_PRESS_MILLIS) {
                            waitForUpOrCancellation()
                            true
                        }
                        if (released == null) {
                            // A short tick tells the person who holds the clock that the hold was recognised.
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongPress()
                            waitForUpOrCancellation()
                        }
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // One centred line: "23:59" keeps the full size; a wider 12-hour time ("12:59 PM") shrinks to fit rather
            // than wrap. The line height is fixed in sp, so the header keeps its height either way.
            val timeStyle = MaterialTheme.typography.displayLarge
            BasicText(
                text = now.format(timeFormat),
                style = timeStyle.merge(color = LocalContentColor.current, textAlign = TextAlign.Center),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = timeStyle.fontSize),
                modifier = Modifier.fillMaxWidth().testTag("clockTime"),
            )
            val date = @Composable { modifier: Modifier ->
                Text(
                    text = now.format(dateFormat),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = modifier,
                )
            }
            if (!chargeHint) {
                date(Modifier)
            } else {
                // Takes the date line's room: the header keeps its height, nothing below moves.
                MarkerLabelOver(
                    text = stringResource(R.string.charge_hint),
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = MarkerText,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    ),
                    maxLines = 1,
                    modifier = Modifier.background(MarkerFill, Radius.Small).testTag("chargeHint"),
                    reserve = date,
                )
            }
        }
    }
}
