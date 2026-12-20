package dev.eldershell.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.eldershell.app.R
import dev.eldershell.app.apps.ManageEntry
import dev.eldershell.app.apps.ManagedApp
import dev.eldershell.app.apps.ManagedAppsBackend
import dev.eldershell.app.apps.manageEntries
import dev.eldershell.app.policy.logWarning
import dev.eldershell.app.ui.theme.AdminTheme
import dev.eldershell.app.ui.theme.BadRed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Rows whose label or package name contains [query] (trimmed, case-insensitive); all rows for a blank query. */
private fun List<ManageEntry>.matching(query: String): List<ManageEntry> {
    val q = query.trim()
    if (q.isEmpty()) return this
    return filter { it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true) }
}

/** What "Manage apps" lists: the rows and the stored list. [failed]: they could not be read, the lists are empty. */
internal data class ManageList(val rows: List<ManageEntry>, val managed: List<ManagedApp>, val failed: Boolean)

/**
 * Reads the launchable apps and the stored list and orders the rows. Blocking (package manager, disk): call off the
 * main thread. Never throws: any failure (a package query, an app's broken label, an unreadable stored list) gives
 * empty lists marked [ManageList.failed].
 */
internal fun loadManageList(backend: ManagedAppsBackend): ManageList = try {
    val apps = backend.launchableApps()
    val stored = backend.managed()
    ManageList(manageEntries(apps, stored), stored, failed = false)
} catch (t: Throwable) {
    logWarning("manage apps: list not loaded (${t.javaClass.simpleName})")
    ManageList(emptyList(), emptyList(), failed = true)
}

/**
 * Turns [row] off ([on]: it is on now) or on, and returns the stored list afterwards (unchanged if the write failed,
 * see [changeStored]); null if that failed with an exception (the switches then keep the list as last returned).
 * Blocking: call off the main thread. Never throws.
 */
internal fun toggleManaged(backend: ManagedAppsBackend, row: ManageEntry, on: Boolean): List<ManagedApp>? = try {
    if (on) backend.remove(row.packageName) else backend.add(ManagedApp(row.packageName, row.label))
} catch (t: Throwable) {
    logWarning("manage apps: change failed (${t.javaClass.simpleName})")
    null
}

/**
 * Whether the change of [row] ([on]: it was on) took effect: the list [toggleManaged] returned has it turned the other
 * way. A write that could not be stored returns the list as before, unchanged.
 */
internal fun changeStored(stored: List<ManagedApp>?, row: ManageEntry, on: Boolean): Boolean =
    stored != null && stored.any { it.packageName == row.packageName } != on

private val ICON_SIZE = 40.dp

/** At most this many icons load at once, so the package manager is not flooded while flinging through the list. */
private val iconDispatcher = Dispatchers.IO.limitedParallelism(4)

/**
 * Admin-only list of all launchable apps; switching an app on puts it on the Apps page (at the end), switching it
 * off takes it off. The order (apps on the page first) is fixed when the list is loaded, so a row never moves under
 * the finger. The search field and the "Only turned on" chip filter the loaded list in memory; the chip keeps the
 * apps that were on when it was switched on, so a row switched off while it is on stays visible. Everything that
 * touches the package manager or the disk runs off the main thread; [onChanged] runs on the main thread after the
 * stored list changed. The switches show the stored list as last returned by [backend], never a guess. Nothing here
 * throws: a list that cannot be read shows as empty with a message, a change that fails says so.
 */
@Composable
fun ManageAppsScreen(backend: ManagedAppsBackend, onChanged: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var rows by remember { mutableStateOf<List<ManageEntry>?>(null) }
    var managed by remember { mutableStateOf<List<ManagedApp>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var changeFailed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    // The packages the chip shows; null while the chip is off.
    var onlyEnabled by remember { mutableStateOf<Set<String>?>(null) }
    // Loaded icons by package; a null value means "no icon", a missing key "not loaded yet".
    val icons = remember { IconCache() }

    LaunchedEffect(Unit) {
        val list = withContext(Dispatchers.IO) { loadManageList(backend) }
        managed = list.managed
        loadFailed = list.failed
        rows = list.rows
    }

    fun toggle(row: ManageEntry, on: Boolean) {
        if (busy) return
        busy = true
        changeFailed = false
        scope.launch {
            try {
                // Not cancellable: leaving the screen must not drop the write or the refresh of the Apps page.
                withContext(NonCancellable) {
                    val stored = withContext(Dispatchers.IO) { toggleManaged(backend, row, on) }
                    if (stored != null) managed = stored
                    changeFailed = !changeStored(stored, row, on)
                    onChanged()
                }
            } finally {
                busy = false
            }
        }
    }

    // Back waits for a running change, like the back arrow.
    BackHandler(enabled = busy) {}

    AdminTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                AdminTopBar(
                    title = stringResource(R.string.admin_manage_apps),
                    backEnabled = !busy,
                    onBack = { if (!busy) onBack() },
                )
                val all = rows
                if (all == null) {
                    Text(
                        stringResource(R.string.manage_apps_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                    return@Column
                }
                val onPage = managed.mapTo(HashSet()) { it.packageName }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.manage_apps_search)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    Icons.Filled.Clear,
                                    contentDescription = stringResource(R.string.manage_apps_search_clear),
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("appSearch"),
                )
                val filterOn = onlyEnabled != null
                FilterChip(
                    selected = filterOn,
                    // Not while a toggle is being stored: the chip would capture the state from before it.
                    enabled = !busy,
                    onClick = { if (!busy) onlyEnabled = if (filterOn) null else onPage },
                    label = { Text(stringResource(R.string.manage_apps_only_enabled)) },
                    leadingIcon = if (filterOn) {
                        {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.padding(horizontal = 16.dp).testTag("onlyEnabled"),
                )
                Text(
                    text = stringResource(R.string.manage_apps_summary, managed.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).testTag("manageCount"),
                )
                if (changeFailed) {
                    Text(
                        text = stringResource(R.string.manage_apps_change_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = BadRed,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                            .testTag("manageChangeFailed"),
                    )
                }
                HorizontalDivider()
                val shown = all.filter { onlyEnabled?.contains(it.packageName) != false }.matching(query)
                val q = query.trim()
                val noMatch = when {
                    filterOn && q.isEmpty() -> stringResource(R.string.manage_apps_none_enabled)
                    filterOn -> stringResource(R.string.manage_apps_no_enabled_match, q)
                    else -> stringResource(R.string.manage_apps_no_match, q)
                }
                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth().testTag("manageList")) {
                    if (loadFailed) {
                        item {
                            EmptyLine(
                                stringResource(R.string.manage_apps_load_failed),
                                Modifier.testTag("manageLoadFailed"),
                            )
                        }
                    } else if (all.isEmpty()) {
                        item { EmptyLine(stringResource(R.string.manage_apps_empty)) }
                    } else if (shown.isEmpty()) {
                        item { EmptyLine(noMatch, Modifier.testTag("noMatch")) }
                    }
                    items(shown, key = { it.packageName }) { row ->
                        val on = row.packageName in onPage
                        SwitchRow(
                            headline = row.label,
                            checked = on,
                            supporting = if (row.installed) {
                                row.packageName
                            } else {
                                row.packageName + " · " + stringResource(R.string.manage_apps_not_installed)
                            },
                            enabled = !busy,
                            onToggle = { toggle(row, on) },
                            maxHeadlineLines = 2,
                            leading = { AppIcon(row, backend, icons) },
                            modifier = Modifier.testTag("app:${row.packageName}"),
                        )
                    }
                }
            }
        }
    }
}

/** Keeps the most recently used icons only, so a phone with hundreds of apps does not pile up bitmaps. */
private class IconCache : LinkedHashMap<String, ImageBitmap?>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap?>?) = size > MAX_CACHED_ICONS
}

private const val MAX_CACHED_ICONS = 96

/**
 * The app's launcher icon, loaded once per screen into [cache] off the main thread. A letter tile stands in for an
 * app that is not installed or has no icon. Decorative: the row already names the app.
 */
@Composable
private fun AppIcon(row: ManageEntry, backend: ManagedAppsBackend, cache: IconCache) {
    val sizePx = with(LocalDensity.current) { ICON_SIZE.roundToPx() }
    val pkg = row.packageName
    val initial = when {
        !row.installed -> IconState.Loaded(null)
        cache.containsKey(pkg) -> IconState.Loaded(cache[pkg])
        else -> IconState.Loading
    }
    var state by remember(pkg, row.installed, sizePx) { mutableStateOf(initial) }
    LaunchedEffect(pkg, row.installed, sizePx) {
        if (state != IconState.Loading) return@LaunchedEffect
        val loaded = withContext(iconDispatcher) {
            // The letter tile stands in for an icon that could not be drawn (e.g. out of memory).
            try {
                backend.icon(pkg, sizePx)?.asImageBitmap()
            } catch (t: Throwable) {
                logWarning("manage apps: icon failed (${t.javaClass.simpleName})")
                null
            }
        }
        cache[pkg] = loaded
        state = IconState.Loaded(loaded)
    }
    when (val s = state) {
        // Same size while loading, so the text does not shift when the icon arrives.
        IconState.Loading -> Spacer(Modifier.size(ICON_SIZE))
        is IconState.Loaded -> if (s.bitmap != null) {
            Image(s.bitmap, contentDescription = null, modifier = Modifier.size(ICON_SIZE))
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(ICON_SIZE)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clearAndSetSemantics {},
            ) {
                Text(
                    text = row.label.take(1).uppercase(),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private sealed interface IconState {
    data object Loading : IconState
    data class Loaded(val bitmap: ImageBitmap?) : IconState
}

@Composable
private fun EmptyLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(16.dp),
    )
}
