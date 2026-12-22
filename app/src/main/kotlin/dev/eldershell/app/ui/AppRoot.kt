package dev.eldershell.app.ui

import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.apps.ManagedAppsBackend
import dev.eldershell.app.apps.NoManagedApps
import dev.eldershell.app.apps.ResolvedAppButton
import dev.eldershell.app.call.CallPlan
import dev.eldershell.app.call.DoubleCallGuard
import dev.eldershell.app.call.planCall
import dev.eldershell.app.contacts.Contact
import dev.eldershell.app.contacts.ContactsRepository
import dev.eldershell.app.contacts.ContactsUnavailableException
import dev.eldershell.app.contacts.FavouriteOrder
import dev.eldershell.app.markers.CallLogSource
import dev.eldershell.app.markers.CallRecord
import dev.eldershell.app.markers.MISSED_CALL_MARKER_MILLIS
import dev.eldershell.app.markers.MissedCallMark
import dev.eldershell.app.markers.NoCallLog
import dev.eldershell.app.markers.NoNotificationMarker
import dev.eldershell.app.markers.NotificationMarker
import dev.eldershell.app.markers.markedFirst
import dev.eldershell.app.markers.missedCallMarks
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.ui.theme.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId

/** Waits before the retries of a first load that found the contacts provider unavailable: 5 tries in 15 s. */
private val CONTACTS_RETRY_DELAYS_MILLIS = longArrayOf(1_000, 2_000, 4_000, 8_000)

/**
 * @param permissionsGranted whether READ_CONTACTS is granted (CALL_PHONE is handled by the caller's fallback).
 * @param onPermissionLost called when the repository reports a missing permission although it was thought granted.
 * @param elapsedRealtime monotonic clock in ms, injectable for tests.
 * @param reloadKey changes whenever contacts and apps should be reloaded (activity resume).
 * @param adminBackend policy and guard access of the admin screen; @param pinChecker shared so that the attempt
 *   throttle survives leaving and re-entering the PIN screen.
 * @param homeSignal incremented when a HOME intent arrives while the activity is alive.
 * @param onLaunchApp a button on the Apps page; @param onLaunchHomeApp the home page's app button (the same unless
 *   given).
 * @param favouriteOrder turns the alphabetical favourites into the remembered home screen order.
 * @param callLog source of the missed-call markers; @param callLogKey changes when the call log changed.
 * @param appMarker whether the home app button (Signal) has new notifications.
 * @param wallClock current time in ms since the epoch and @param zone the current time zone, injectable for tests.
 * @param settings the per-device settings (call confirmation, markers, contact photos, charge hint threshold).
 * @param onAdminAreaChanged true while the PIN pad, the admin area or "Manage apps" is shown.
 * @param isEmergencyNumber whether the phone knows a number as an emergency number: never held back by the
 *   double-call guard.
 */
@Composable
fun AppRoot(
    repository: ContactsRepository,
    permissionsGranted: Boolean,
    homeAppButton: ResolvedAppButton,
    appButtons: List<ResolvedAppButton>,
    reloadKey: Int,
    homeSignal: Int,
    onRequestPermissions: () -> Unit,
    onCall: (CallPlan) -> Unit,
    onLaunchApp: (Intent) -> Unit,
    onOpenSystemApp: (Intent) -> Boolean,
    adminBackend: AdminBackend,
    pinChecker: PinChecker,
    onLaunchHomeApp: (Intent) -> Unit = onLaunchApp,
    managedApps: ManagedAppsBackend = NoManagedApps,
    favouriteOrder: FavouriteOrder = FavouriteOrder.Alphabetical,
    onManagedAppsChanged: () -> Unit = {},
    onSettingsChanged: () -> Unit = {},
    onPermissionLost: () -> Unit = {},
    elapsedRealtime: () -> Long = { SystemClock.elapsedRealtime() },
    callLog: CallLogSource = NoCallLog,
    callLogKey: Int = 0,
    appMarker: NotificationMarker = NoNotificationMarker,
    wallClock: () -> Long = { System.currentTimeMillis() },
    zone: () -> ZoneId = { ZoneId.systemDefault() },
    battery: dev.eldershell.app.power.BatterySource = dev.eldershell.app.power.NoBattery,
    contactPhotos: dev.eldershell.app.contacts.ContactPhotoSource? = null,
    settings: DeviceSettings = DeviceSettings.DEFAULTS,
    settingsTransfer: SettingsTransferState? = null,
    onTransferStart: () -> Unit = {},
    onTransferDone: () -> Unit = {},
    onExportSettings: () -> Boolean = { false },
    onImportSettings: () -> Boolean = { false },
    onAdminAreaChanged: (Boolean) -> Unit = {},
    isEmergencyNumber: (String) -> Boolean = { false },
) {
    AppTheme {
        var screen by rememberSaveable(stateSaver = Screen.Saver) { mutableStateOf<Screen>(Screen.Home) }
        // Not saveable: a confirmation must never come back armed after the activity was stopped or recreated.
        // pendingNumber is the planned number: the dialog shows exactly what is dialled.
        var pendingNumber by remember { mutableStateOf<String?>(null) }
        var pendingName by remember { mutableStateOf<String?>(null) }
        var favourites by remember { mutableStateOf<List<Contact>?>(null) }
        var allContacts by remember { mutableStateOf<List<Contact>?>(null) }

        // One load at a time, so that a superseded load cannot store an order computed from older data.
        val loadLock = remember { Mutex() }
        LaunchedEffect(reloadKey, permissionsGranted) {
            if (!permissionsGranted) {
                // Both screens show the permission request first; null keeps the "empty" hints from flashing.
                favourites = null
                allContacts = null
                return@LaunchedEffect
            }
            var attempt = 0
            while (true) {
                try {
                    loadLock.withLock {
                        // Both lists are read before arranging: the order needs to know who is still in the
                        // address book. Only a successful read may change the remembered order.
                        val current = repository.favourites()
                        val everyone = repository.all()
                        ensureActive()
                        val arranged = favouriteOrder.arrange(current, everyone)
                        ensureActive()
                        favourites = arranged
                        allContacts = everyone
                    }
                    return@LaunchedEffect
                } catch (e: SecurityException) {
                    favourites = null
                    allContacts = null
                    onPermissionLost()
                    return@LaunchedEffect
                } catch (e: ContactsUnavailableException) {
                    // Provider not reachable: what is shown stays until the next reload. With nothing shown yet,
                    // try again a few times.
                    if (favourites != null || attempt >= CONTACTS_RETRY_DELAYS_MILLIS.size) return@LaunchedEffect
                    delay(CONTACTS_RETRY_DELAYS_MILLIS[attempt++])
                }
            }
        }
        // Missed-call markers, apart from the contacts load: their failures never touch the contacts or the order.
        val clock = rememberClockTicks(reloadKey)
        var calls by remember { mutableStateOf<List<CallRecord>>(emptyList()) }
        // The query window follows the clock: read again after a time or time zone change, not every minute.
        LaunchedEffect(reloadKey, callLogKey, permissionsGranted, clock.timeSet, settings.showMissedCalls) {
            if (!settings.showMissedCalls || !permissionsGranted) {
                calls = emptyList()
                return@LaunchedEffect
            }
            calls = try {
                callLog.recentCalls(wallClock() - MISSED_CALL_MARKER_MILLIS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
        var marks by remember { mutableStateOf<Map<Long, MissedCallMark>>(emptyMap()) }
        var marksAt by remember { mutableLongStateOf(wallClock()) }
        var marksZone by remember { mutableStateOf(zone()) }
        // Re-evaluated on every clock tick, so a marker also expires (and "today" moves on, also into a new time
        // zone) while the screen stays open.
        LaunchedEffect(calls, allContacts, clock.tick) {
            val contacts = allContacts
            val now = wallClock()
            val nowZone = zone()
            marks = if (contacts == null || calls.isEmpty()) {
                emptyMap()
            } else {
                val current = calls
                withContext(Dispatchers.Default) { missedCallMarks(current, contacts, now, callLog.numberMatcher()) }
            }
            marksAt = now
            marksZone = nowZone
        }
        val missedLabels = missedCallLabels(marks, marksAt, marksZone)
        val listed = remember(allContacts, marks) { allContacts?.let { markedFirst(it, marks) } }
        val appMarked by appMarker.active.collectAsState()
        // Here, not on the home screen: the hysteresis must hold across sub-screens.
        val chargeHint = rememberChargeHint(battery, settings.lowBatteryPercent)

        LaunchedEffect(screen) {
            onAdminAreaChanged(screen.isAdminArea)
        }
        LaunchedEffect(homeSignal) {
            if (homeSignal != 0) {
                screen = Screen.Home
                pendingNumber = null
                pendingName = null
            }
        }
        // Starting the file picker of an export or import closes the admin area (see pickerLaunched). The picked
        // document waits unopened for the PIN: only a PIN entered for this very request starts the write or read, so
        // the picker is no way around it. Leaving the PIN or the admin area drops the document or the outcome. With
        // the PIN prompt switched off the pick itself unlocks its request: the admin area opens and starts it.
        var unlockedRequest by remember { mutableStateOf<Long?>(null) }
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(settingsTransfer) {
            val pending = settingsTransfer as? SettingsTransferState.Pending ?: return@LaunchedEffect
            // Only in the foreground: a stopped app never opens the admin area.
            val started = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (!started || pinNeeded(pinChecker::pinAsked)) {
                if (screen != Screen.Pin) screen = Screen.Pin
            } else {
                unlockedRequest = pending.request
                screen = Screen.Admin
            }
        }
        // The admin area never sits over a pick its PIN was not entered for (e.g. a PIN check that started before the
        // pick and ended after it): back to the PIN for this pick, or with the prompt off, this pick is unlocked.
        LaunchedEffect(screen, settingsTransfer, unlockedRequest) {
            val pending = settingsTransfer as? SettingsTransferState.Pending
            if (screen == Screen.Admin && pending != null) {
                when {
                    pending.request == unlockedRequest -> onTransferStart()
                    pinNeeded(pinChecker::pinAsked) -> screen = Screen.Pin
                    else -> unlockedRequest = pending.request
                }
            }
        }
        LaunchedEffect(screen) {
            if (screen != Screen.Pin && screen != Screen.Admin) {
                unlockedRequest = null
                if (settingsTransfer != null) onTransferDone()
            }
        }
        // The picker is another app: the admin area is left at once, not only when this activity stops (it may not,
        // e.g. with a floating or split-screen picker).
        fun pickerLaunched(launch: () -> Boolean): Boolean {
            onTransferDone()
            val launched = launch()
            if (launched) screen = Screen.Home
            return launched
        }
        // Admin and PIN never stay open when the app goes to the background (Home, Recents, settings opened from admin).
        // Neither does a call confirmation (incoming call, screen off): it would come back already armed.
        val transferDone by rememberUpdatedState(onTransferDone)
        // Counted up on every ON_STOP: a PIN check that started before it never opens the admin area (see
        // pinCheckMayOpenAdmin). A stopped activity does not recompose, so the PIN pad and its check outlive the
        // change to Home below until the app comes back.
        var foregroundSession by remember { mutableIntStateOf(0) }
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event != Lifecycle.Event.ON_STOP) return@LifecycleEventObserver
                foregroundSession++
                if (screen.isAdminArea) {
                    screen = Screen.Home
                }
                transferDone()
                pendingNumber = null
                pendingName = null
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        BackHandler {
            when (screen) {
                Screen.Home -> Unit
                Screen.ManageApps -> screen = Screen.Admin
                else -> screen = Screen.Home
            }
        }

        // After a call the user comes back to the launcher; that must be the home screen, not a sub-screen.
        val doubleCallGuard = remember { DoubleCallGuard(Config.DOUBLE_CALL_GUARD_MILLIS) }
        fun place(plan: CallPlan) {
            // A second direct call right after the first (double tap, tremor) is ignored and changes nothing on
            // screen (the dial pad keeps its number); the system dialer and emergency numbers are never held back.
            if (!doubleCallGuard.allow(plan, elapsedRealtime(), isEmergencyNumber)) return
            screen = Screen.Home
            onCall(plan)
        }

        fun requestCall(name: String?, number: String) {
            when (val plan = planCall(number, Config.EMERGENCY_NUMBERS)) {
                CallPlan.Invalid -> Unit
                // The system dialer is the confirmation for emergency numbers.
                is CallPlan.OpenDialer -> place(plan)
                is CallPlan.Direct ->
                    if (settings.confirmBeforeCall) {
                        pendingName = name
                        pendingNumber = plan.number
                    } else {
                        place(plan)
                    }
            }
        }

        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.safeDrawingPadding()) {
                when (screen) {
                    Screen.Home -> HomeScreen(
                        favourites = favourites,
                        permissionsGranted = permissionsGranted,
                        homeAppButton = homeAppButton,
                        onRequestPermissions = onRequestPermissions,
                        onContact = { requestCall(it.name, it.number) },
                        onAllContacts = { screen = Screen.AllContacts },
                        onDialPad = { screen = Screen.DialPad },
                        onApps = { screen = Screen.Apps },
                        onLaunchApp = onLaunchHomeApp,
                        // Read at the press, so a switch changed in the admin area applies at once.
                        onAdminGesture = {
                            screen = if (pinNeeded(pinChecker::pinAsked)) Screen.Pin else Screen.Admin
                        },
                        clockTick = clock.tick,
                        missedCallers = marks.keys,
                        missedContacts = marks.size,
                        appMarked = settings.showSignalMarker && appMarked,
                        chargeHint = chargeHint,
                        photos = contactPhotos.takeIf { settings.showContactPhotos },
                        photoReloadKey = reloadKey,
                    )
                    Screen.AllContacts -> AllContactsScreen(
                        contacts = listed,
                        missedCalls = missedLabels,
                        permissionsGranted = permissionsGranted,
                        onRequestPermissions = onRequestPermissions,
                        onContact = { requestCall(it.name, it.number) },
                        onBack = { screen = Screen.Home },
                    )
                    Screen.Apps -> AppsScreen(
                        appButtons = appButtons,
                        onLaunchApp = {
                            // Like after a call: coming back to the launcher must show Home, not the Apps page.
                            screen = Screen.Home
                            onLaunchApp(it)
                        },
                        onBack = { screen = Screen.Home },
                    )
                    Screen.DialPad -> DialPadScreen(
                        onCall = { requestCall(null, it) },
                        onBack = { screen = Screen.Home },
                    )
                    // Keyed on the pick: a pick arriving while the PIN pad is open starts it afresh (typed digits and a
                    // check still running from before the pick are discarded).
                    Screen.Pin -> key((settingsTransfer as? SettingsTransferState.Pending)?.request) {
                        val session = foregroundSession
                        PinScreen(
                            checker = pinChecker,
                            onSuccess = {
                                // A check that ends after the app was left (or the PIN screen) opens nothing.
                                val started = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                                if (pinCheckMayOpenAdmin(screen, started, session, foregroundSession)) {
                                    unlockedRequest = (settingsTransfer as? SettingsTransferState.Pending)?.request
                                    screen = Screen.Admin
                                }
                            },
                            onBack = { screen = Screen.Home },
                        )
                    }
                    Screen.Admin -> AdminScreen(
                        backend = adminBackend,
                        pinChecker = pinChecker,
                        onOpen = onOpenSystemApp,
                        onManageApps = { screen = Screen.ManageApps },
                        onBack = { screen = Screen.Home },
                        onSettingsChanged = onSettingsChanged,
                        transfer = settingsTransfer,
                        onTransferDone = onTransferDone,
                        onExportSettings = { pickerLaunched(onExportSettings) },
                        onImportSettings = { pickerLaunched(onImportSettings) },
                    )
                    Screen.ManageApps -> ManageAppsScreen(
                        backend = managedApps,
                        onChanged = onManagedAppsChanged,
                        onBack = { if (screen == Screen.ManageApps) screen = Screen.Admin },
                    )
                }
            }
        }

        pendingNumber?.let { number ->
            ConfirmCallDialog(
                name = pendingName,
                number = number,
                onConfirm = {
                    // A second confirm for an already closed dialog must not call again.
                    val current = pendingNumber
                    if (current != null) {
                        pendingNumber = null
                        pendingName = null
                        place(CallPlan.Direct(current))
                    }
                },
                onCancel = {
                    pendingNumber = null
                    pendingName = null
                },
            )
        }
    }
}
