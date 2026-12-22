package dev.eldershell.app.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminIntents
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.CallVolumeStatus
import dev.eldershell.app.admin.DND_ACCESS
import dev.eldershell.app.admin.Diagnostics
import dev.eldershell.app.admin.GUARD_CORRECTION
import dev.eldershell.app.admin.GUARD_SETUP
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.NOTIFICATION_LISTENER_ACCESS
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.admin.ReturnHomeOutcome
import dev.eldershell.app.admin.SETTINGS_PROBLEMS
import dev.eldershell.app.admin.SettingsFileStatus
import dev.eldershell.app.admin.StatusArea
import dev.eldershell.app.admin.StatusEntry
import dev.eldershell.app.admin.StatusSummary
import dev.eldershell.app.admin.TelegramTestOutcome
import dev.eldershell.app.admin.VOLUME_CALL
import dev.eldershell.app.admin.VOLUME_RING
import dev.eldershell.app.admin.agoMinutes
import dev.eldershell.app.admin.callVolumeIndicator
import dev.eldershell.app.admin.ceilMinutes
import dev.eldershell.app.admin.guardIndicator
import dev.eldershell.app.admin.ownerConfirmed
import dev.eldershell.app.admin.permissionIndicator
import dev.eldershell.app.admin.policyRows
import dev.eldershell.app.admin.returnHomeIndicator
import dev.eldershell.app.admin.returnHomeOutcome
import dev.eldershell.app.admin.showsEscapeAutoEndNote
import dev.eldershell.app.admin.showsMaintenanceNote
import dev.eldershell.app.admin.statusEntries
import dev.eldershell.app.admin.statusSummary
import dev.eldershell.app.admin.telegramTestOutcome
import dev.eldershell.app.admin.volumeIndicator
import dev.eldershell.app.apps.AppButton
import dev.eldershell.app.apps.AppTarget
import dev.eldershell.app.diag.ClearOutcome
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.diag.LoggedEvent
import dev.eldershell.app.guard.GuardAction
import dev.eldershell.app.guard.GuardStatus
import dev.eldershell.app.guard.GuardStream
import dev.eldershell.app.guard.ReturnHomeAvailability
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.policy.DeviceValue
import dev.eldershell.app.policy.EscapeAutoEndRecord
import dev.eldershell.app.policy.PolicyIds
import dev.eldershell.app.policy.PolicyResult
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.report.ManualSession
import dev.eldershell.app.report.ReportTargets
import dev.eldershell.app.report.SendResult
import dev.eldershell.app.report.telegram.CredentialsStatus
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.settings.SettingsCodec
import dev.eldershell.app.settings.SettingsDocuments
import dev.eldershell.app.settings.SettingsTransfer
import dev.eldershell.app.ui.theme.AdminTheme
import dev.eldershell.app.ui.theme.BadRed
import dev.eldershell.app.ui.theme.GoodGreen
import dev.eldershell.app.ui.theme.SubtleBorder
import dev.eldershell.app.ui.theme.SurfaceWhite
import dev.eldershell.app.ui.theme.WarnFill
import dev.eldershell.app.update.Release
import dev.eldershell.app.update.UpdateOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private sealed interface ReleaseStep {
    data object Idle : ReleaseStep
    data object AskPin : ReleaseStep
    data object Confirm : ReleaseStep
}

private const val REFRESH_MILLIS = 15_000L

// One extra reload this long after a change that the device values follow in the background.
private const val FOLLOW_UP_RELOAD_MILLIS = 1_500L
private const val GUARD_RESTART_PAUSE_MILLIS = 300L

/** The percentage setting being edited. */
private enum class FloorEdit { RING, NOTIFICATION, CALL_TARGET, CALL_FLOOR, LOW_BATTERY }

/**
 * The open "Update now" confirmation for [release]; [overMobileData]: decided when it opened ("Only over Wi-Fi" held
 * updates back on a metered network then).
 */
private data class UpdateNowPrompt(val release: Release, val overMobileData: Boolean)

/**
 * True if "Only over Wi-Fi" holds updates back on a metered network now: a run would need the admin's allowance for
 * mobile data. Without any network (or an unknown one) there is nothing to allow.
 */
private fun overMobileData(snapshot: AdminSnapshot?): Boolean = snapshot != null && snapshot.updateWaitsForWifi &&
    (snapshot.networkState == NetworkState.METERED_WIFI || snapshot.networkState == NetworkState.METERED_OTHER)

/** A change to the settings waiting for a confirmation: [text] says what it means. */
private class PendingChange(val text: String, val change: (DeviceSettings) -> DeviceSettings)

/** Outcome of the last release attempt. [alreadyGone]: not released because Device Owner was not active any more. */
private data class ReleaseMessage(val result: ReleaseResult, val alreadyGone: Boolean)

/**
 * The relative's screen, a compact settings list. Every call into [backend] that can block runs on
 * [Dispatchers.IO]. [busy] is set synchronously (on the main thread, before the coroutine starts), which disables
 * all controls, makes Back a no-op and swallows a double tap. [mutex] serialises actions and the periodic refresh,
 * so an old snapshot can never replace a newer one. Messages (wait, release outcome, open failed) sit in a fixed
 * area under the top bar, so they are visible whatever the scroll position.
 *
 * @param onOpen starts a system app; returns false if that failed.
 */
@Composable
fun AdminScreen(
    backend: AdminBackend,
    pinChecker: PinChecker,
    onOpen: (Intent) -> Boolean,
    onManageApps: () -> Unit,
    onBack: () -> Unit,
    onSettingsChanged: () -> Unit = {},
    transfer: SettingsTransferState? = null,
    onTransferDone: () -> Unit = {},
    onExportSettings: () -> Boolean = { false },
    onImportSettings: () -> Boolean = { false },
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scrollState = rememberScrollState()
    // Top of each section in the scrolled column, for the jump links.
    val sectionTops = remember { mutableMapOf<AdminSection, Int>() }
    val mutex = remember { Mutex() }
    var snapshot by remember { mutableStateOf<AdminSnapshot?>(null) }
    // An action of this screen runs; [busy] below also covers a running export or import.
    var actionBusy by remember { mutableStateOf(true) }
    // The picked document is written or read: everything waits for it (Back cancels it).
    val transferBusy = transfer is SettingsTransferState.Working || transfer is SettingsTransferState.Pending
    var step by remember { mutableStateOf<ReleaseStep>(ReleaseStep.Idle) }
    var releaseMessage by remember { mutableStateOf<ReleaseMessage?>(null) }
    var openFailed by remember { mutableStateOf(false) }
    var policyExpanded by remember { mutableStateOf(false) }
    var showEvents by remember { mutableStateOf(false) }
    var shareFailed by remember { mutableStateOf(false) }
    var clearOutcome by remember { mutableStateOf<ClearOutcome?>(null) }
    var changingPin by remember { mutableStateOf(false) }
    var pinChange by remember { mutableStateOf<PinChecker.ChangeResult?>(null) }
    // The PIN prompt switch as stored; switching it off waits for [confirmPinOff].
    var pinAsked by remember { mutableStateOf(pinNeeded(pinChecker::pinAsked)) }
    var confirmPinOff by remember { mutableStateOf(false) }
    var editingFloor by remember { mutableStateOf<FloorEdit?>(null) }
    var pendingChange by remember { mutableStateOf<PendingChange?>(null) }
    var settingsFailed by remember { mutableStateOf(false) }

    // Ending maintenance mode or the crash escape could not be stored: nothing changed.
    var endFailed by remember { mutableStateOf(false) }

    // Maintenance mode could not be started (not stored, or Device Owner or the boot count unknown): nothing changed.
    var startFailed by remember { mutableStateOf(false) }
    var showSettingsText by remember { mutableStateOf(false) }
    var pickerFailed by remember { mutableStateOf(false) }
    var importOutcome by remember { mutableStateOf<Boolean?>(null) }
    var importChangedMeanwhile by remember { mutableStateOf(false) }
    var updateEdit by remember { mutableStateOf<UpdateEdit?>(null) }
    var updateNowFor by remember { mutableStateOf<UpdateNowPrompt?>(null) }
    var checkOverMobileData by remember { mutableStateOf(false) }
    var editingTelegram by remember { mutableStateOf(false) }
    var testOverMobileData by remember { mutableStateOf(false) }
    var telegramTest by remember { mutableStateOf<TelegramTestOutcome?>(null) }
    var telegramChangeFailed by remember { mutableStateOf<TelegramChange?>(null) }
    var editingFontScale by remember { mutableStateOf(false) }
    var editingHomeApp by remember { mutableStateOf(false) }
    // The running "Update now", cancelled on ON_STOP directly: a stopped activity may not recompose, so closing the
    // admin area by state alone could leave it running until the activity starts again.
    val updateNowRun = remember { AtomicReference<Job?>(null) }
    // The running "Send test message", cancelled on ON_STOP like "Update now".
    val telegramTestRun = remember { AtomicReference<Job?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    // Counted up on every ON_STOP (main thread): a PIN check or a share that started before it does not act on its
    // result (see lateResultMayAct).
    val foregroundSession = remember { AtomicInteger(0) }
    fun mayAct(sessionAtStart: Int) = lateResultMayAct(
        lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
        sessionAtStart,
        foregroundSession.get(),
    )
    var releaseSession by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                foregroundSession.incrementAndGet()
                updateNowRun.get()?.cancel()
                telegramTestRun.get()?.cancel()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var updateOutcome by remember { mutableStateOf<UpdateOutcome?>(null) }

    suspend fun loadSnapshot() {
        snapshot = withContext(Dispatchers.IO) { backend.snapshot() }
    }

    // A reload unless an action holds the mutex (that action reloads itself).
    suspend fun reloadIfIdle() {
        if (mutex.tryLock()) {
            try {
                loadSnapshot()
            } finally {
                mutex.unlock()
            }
        }
    }

    // The device values follow a settings change or the end of maintenance on a thread of their own: one more reload
    // shortly afterwards shows the result without waiting for the next refresh. Waits for nothing.
    fun reloadSoon() {
        scope.launch {
            delay(FOLLOW_UP_RELOAD_MILLIS)
            reloadIfIdle()
        }
    }

    // [block] runs with the mutex held; call loadSnapshot(), never a locking reload, inside it. Returns the launched
    // job, or null if another action is running.
    fun act(block: suspend () -> Unit): Job? {
        if (actionBusy || transferBusy) return null
        actionBusy = true
        return scope.launch {
            try {
                mutex.withLock { block() }
            } finally {
                actionBusy = false
            }
        }
    }

    /** Stores a settings change off the main thread, then shows the state after it. */
    fun applySettings(change: (DeviceSettings) -> DeviceSettings) {
        act {
            val ok = withContext(Dispatchers.IO + NonCancellable) { backend.updateSettings(change) }
            settingsFailed = !ok
            // After the policy followed (e.g. READ_CALL_LOG granted again): the home screen behind catches up.
            if (ok) onSettingsChanged()
            loadSnapshot()
            if (ok) reloadSoon()
        }
    }

    /**
     * Sends the Telegram test message ([meteredAllowed]: confirmed for mobile data), only while the admin waits here:
     * ON_STOP or leaving the screen cancels it, also while it still waits for the mutex. Then the state after it.
     */
    fun runTelegramTest(meteredAllowed: Boolean) {
        telegramTest = null
        act {
            val self = currentCoroutineContext()[Job]
            try {
                // Stopped while waiting, before the observer knew the job: never start.
                if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@act
                currentCoroutineContext().ensureActive()
                val result = withContext(Dispatchers.IO) { backend.sendTelegramTest(meteredAllowed) }
                telegramTest = telegramTestOutcome(result)
            } finally {
                telegramTestRun.compareAndSet(self, null)
            }
            loadSnapshot()
            // The automatic report applies a success on its own worker: one more look shortly afterwards.
            reloadSoon()
        }?.let(telegramTestRun::set)
    }

    /**
     * Stores or removes ([kind]) the Telegram credentials ([change]: true if it worked), then shows the state after
     * it.
     */
    fun changeTelegramCredentials(kind: TelegramChange, change: () -> Boolean) {
        act {
            val ok = withContext(Dispatchers.IO + NonCancellable) { change() }
            telegramChangeFailed = if (ok) null else kind
            telegramTest = null
            loadSnapshot()
            reloadSoon()
        }
    }

    /** Stores the PIN prompt switch off the main thread, then shows what is stored. */
    fun storePinAsked(asked: Boolean) {
        act {
            val ok = withContext(Dispatchers.IO + NonCancellable) { pinChecker.setPinAsked(asked) }
            settingsFailed = !ok
            pinAsked = pinNeeded(pinChecker::pinAsked)
        }
    }

    val lowersFallback = stringResource(R.string.admin_import_risky)

    /**
     * Every settings control goes through here. A change that makes the phone less protected than [current] (the
     * settings shown; [SettingsCodec.lowersProtection], the same rule as for an import) asks first with
     * [confirmText], or with the list of what it lowers if the control has none; any other change is stored at once.
     */
    fun changeSettings(current: DeviceSettings, confirmText: String?, change: (DeviceSettings) -> DeviceSettings) {
        val lowers = SettingsCodec.lowersProtection(current, change(current))
        if (lowers.isEmpty()) {
            applySettings(change)
        } else {
            pendingChange = PendingChange(confirmText ?: lowersFallback + "\n" + SettingsCodec.describe(lowers), change)
        }
    }

    LaunchedEffect(Unit) {
        try {
            mutex.withLock { loadSnapshot() }
        } finally {
            actionBusy = false
        }
        // Keeps the remaining maintenance time and the guard state current while the screen stays open.
        while (true) {
            delay(REFRESH_MILLIS)
            reloadIfIdle()
        }
    }

    val busy = actionBusy || transferBusy

    // While an action runs Back does nothing, so its result is not lost; inside the release steps it goes one step back.
    // A running export or import is cancelled by Back (a cloud document may take long), and nothing else happens; also
    // while the first snapshot still loads (no action of this screen can run during a transfer, so none is lost).
    BackHandler {
        when {
            transferBusy -> onTransferDone()
            actionBusy -> Unit
            showEvents -> showEvents = false
            showSettingsText -> showSettingsText = false
            transfer is SettingsTransferState.ImportReady -> {
                importChangedMeanwhile = false
                onTransferDone()
            }
            changingPin -> changingPin = false
            step != ReleaseStep.Idle -> step = ReleaseStep.Idle
            else -> onBack()
        }
    }

    // The PIN entry keeps the large senior look of the PIN screen, so it stays outside AdminTheme.
    if (step == ReleaseStep.AskPin) {
        PinEntry(
            title = stringResource(R.string.admin_release_pin_title),
            checker = pinChecker,
            // A check that ends after the app was stopped does not lead on to the confirmation.
            onSuccess = { if (step == ReleaseStep.AskPin && mayAct(releaseSession)) step = ReleaseStep.Confirm },
            onBack = { step = ReleaseStep.Idle },
        )
        return
    }

    // Also on the large pad; the outcome is shown on the list under the top bar.
    if (changingPin) {
        ChangePinFlow(
            checker = pinChecker,
            onSave = { newPin, repeated ->
                changingPin = false
                act {
                    pinChange = withContext(Dispatchers.IO + NonCancellable) { pinChecker.change(newPin, repeated) }
                }
            },
            onBack = { changingPin = false },
        )
        return
    }

    AdminTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (step == ReleaseStep.Confirm) {
                ReleaseConfirm(
                    busy = busy,
                    onConfirm = {
                        act {
                            val result = withContext(Dispatchers.IO + NonCancellable) { backend.release() }
                            // Reload first: the idle step must show the state after the release.
                            loadSnapshot()
                            val gone =
                                !result.released && result.failedSteps.isEmpty() && snapshot?.deviceOwner == false
                            releaseMessage = ReleaseMessage(result, alreadyGone = gone)
                            step = ReleaseStep.Idle
                        }
                    },
                    onCancel = { step = ReleaseStep.Idle },
                )
                return@Surface
            }
            val ready = transfer as? SettingsTransferState.ImportReady
            val loaded = snapshot
            if (ready != null && loaded != null) {
                ImportConfirm(
                    current = loaded.settings,
                    parsed = ready.parsed,
                    busy = busy,
                    unreadable = loaded.settingsFile.unreadable,
                    changedMeanwhile = importChangedMeanwhile,
                    onConfirm = {
                        // The settings the shown changes were computed against: the import applies only to them.
                        val expected = loaded.settings
                        act {
                            // One write and one enforce; the confirmation stays until it is done.
                            val result = withContext(Dispatchers.IO + NonCancellable) {
                                backend.importSettings(expected, ready.parsed.settings)
                            }
                            loadSnapshot()
                            if (result == DeviceSettingsStore.ReplaceResult.CHANGED_MEANWHILE) {
                                // Changed since the list was shown: the list now shows the changes against them.
                                importChangedMeanwhile = true
                            } else {
                                val ok = result == DeviceSettingsStore.ReplaceResult.DONE
                                importOutcome = ok
                                settingsFailed = false
                                importChangedMeanwhile = false
                                if (ok) onSettingsChanged()
                                onTransferDone()
                                // As after any settings change: the device values pass shows without the refresh.
                                if (ok) reloadSoon()
                            }
                        }
                    },
                    onCancel = {
                        if (!busy) {
                            importChangedMeanwhile = false
                            onTransferDone()
                        }
                    },
                )
                return@Surface
            }
            if (showSettingsText && loaded != null) {
                val file = loaded.settingsFile
                SettingsTextScreen(
                    text = if (file.unreadable) {
                        null
                    } else {
                        SettingsTransfer.exportText(
                            loaded.settings,
                            SettingsDocuments.appVersion(),
                            file.newerVersion,
                            file.unknownKeys,
                        )
                    },
                    onBack = { showSettingsText = false },
                )
                return@Surface
            }
            if (showEvents) {
                EventLogScreen(
                    events = snapshot?.events,
                    busy = busy,
                    onShare = {
                        val startedIn = foregroundSession.get()
                        act {
                            shareFailed = false
                            val target = ReportTargets.forShareButton(ReportTargets.all(context))
                            val report = withContext(Dispatchers.IO) { backend.eventReport() }
                            // Targets are called off the main thread; the share sheet switches back itself to start.
                            // It opens only if the app has not been left meanwhile: a share sheet must never come up
                            // from the background (over a call, or when the screen is turned on again).
                            val session = ManualSession { intent -> mayAct(startedIn) && onOpen(intent) }
                            val result = if (report == null || target == null) {
                                null
                            } else {
                                withContext(Dispatchers.IO) { target.send(report, session) }
                            }
                            shareFailed = result != SendResult.Ok
                        }
                    },
                    shareFailed = shareFailed,
                    clearOutcome = clearOutcome,
                    onClear = {
                        act {
                            clearOutcome = null
                            clearOutcome = withContext(Dispatchers.IO + NonCancellable) { backend.clearEvents() }
                            loadSnapshot()
                        }
                    },
                    onBack = { showEvents = false },
                )
                return@Surface
            }
            Column(modifier = Modifier.fillMaxSize()) {
                AdminTopBar(
                    title = stringResource(R.string.admin_title),
                    backEnabled = !busy,
                    onBack = { if (!busy) onBack() },
                )
                Messages(
                    busy = busy,
                    releaseMessage = releaseMessage,
                    openFailed = openFailed || pickerFailed,
                    pinChange = pinChange,
                    settingsFailed = settingsFailed,
                    endFailed = endFailed,
                    startFailed = startFailed,
                    transfer = transfer?.let { transferMessage(it) },
                    importOutcome = importOutcome,
                    openFailedText = if (pickerFailed) R.string.admin_picker_failed else R.string.admin_open_failed,
                )
                Column(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState)) {
                    val snap = snapshot ?: return@Column
                    // One derivation feeds the status card and the rows, so they cannot disagree.
                    val rows = policyRows(snap)
                    StatusCard(snap, statusSummary(statusEntries(snap)))
                    JumpLinks(snap.deviceOwner) { section ->
                        sectionTops[section]?.let { scope.launch { scrollState.animateScrollTo(it) } }
                    }
                    SectionAnchor(AdminSection.DEVICE, sectionTops)
                    DeviceSection(
                        snap = snap,
                        policyRows = rows,
                        expanded = policyExpanded,
                        onExpandedChange = { policyExpanded = it },
                        busy = busy,
                        onEndEscape = {
                            act {
                                val ok = withContext(Dispatchers.IO + NonCancellable) { backend.endEscape() }
                                endFailed = !ok
                                startFailed = false
                                loadSnapshot()
                                if (ok) reloadSoon()
                            }
                        },
                        onToggleMaintenance = {
                            act {
                                val ending = snap.maintenanceRemainingMillis > 0
                                val ok = withContext(Dispatchers.IO + NonCancellable) {
                                    if (ending) backend.endMaintenance() else backend.startMaintenance()
                                }
                                endFailed = ending && !ok
                                startFailed = !ending && !ok
                                loadSnapshot()
                                if (ok && snap.maintenanceRemainingMillis > 0) reloadSoon()
                            }
                        },
                        onManagedChange = { key, managed, confirmText ->
                            changeSettings(snap.settings, confirmText) { s ->
                                s.copy(
                                    unmanagedRestrictions = if (managed) {
                                        s.unmanagedRestrictions - key
                                    } else {
                                        s.unmanagedRestrictions + key
                                    },
                                )
                            }
                        },
                    )
                    SectionAnchor(AdminSection.APPS, sectionTops)
                    AppsSection(
                        managedCount = snap.managedAppsCount,
                        signalMarker = snap.settings.showSignalMarker,
                        enabled = !busy,
                        onManageApps = onManageApps,
                        onOpen = { openFailed = !onOpen(it) },
                    )
                    SectionAnchor(AdminSection.VOLUME, sectionTops)
                    val callVolumeOff = stringResource(R.string.admin_setting_call_volume_off)
                    VolumeSection(
                        snap = snap,
                        busy = busy,
                        onEditFloor = { editingFloor = it },
                        onProtectCallVolume = { on ->
                            changeSettings(snap.settings, callVolumeOff) { it.copy(protectCallVolume = on) }
                        },
                        onRestart = {
                            act {
                                // Not cancellable: leaving the screen must not leave the guard stopped.
                                withContext(Dispatchers.IO + NonCancellable) { backend.restartGuard() }
                                delay(GUARD_RESTART_PAUSE_MILLIS)
                                loadSnapshot()
                            }
                        },
                    )
                    SectionAnchor(AdminSection.CONFIG, sectionTops)
                    val confirmCallOff = stringResource(R.string.admin_setting_confirm_call_off)
                    val hideSimOff = stringResource(R.string.admin_setting_hide_sim_off)
                    val onlyWifiOff = stringResource(R.string.admin_update_only_wifi_off_confirm)
                    ConfigSection(
                        settings = snap.settings,
                        enabled = !busy,
                        onChangePin = { pinChange = null; changingPin = true },
                        pinAsked = pinAsked,
                        onPinAsked = { on -> if (on) storePinAsked(true) else confirmPinOff = true },
                        onConfirmCall = { on ->
                            changeSettings(snap.settings, confirmCallOff) { it.copy(confirmBeforeCall = on) }
                        },
                        onMissedCalls = { on ->
                            changeSettings(snap.settings, null) { it.copy(showMissedCalls = on) }
                        },
                        onSignalMarker = { on ->
                            changeSettings(snap.settings, null) { it.copy(showSignalMarker = on) }
                        },
                        onEditHomeApp = { editingHomeApp = true },
                        onContactPhotos = { on ->
                            changeSettings(snap.settings, null) { it.copy(showContactPhotos = on) }
                        },
                        onHideSim = { on ->
                            changeSettings(snap.settings, hideSimOff) { it.copy(hideSimContacts = on) }
                        },
                        onReturnHome = { on ->
                            changeSettings(snap.settings, null) { it.copy(returnHomeAfterCall = on) }
                        },
                        onEditLowBattery = { editingFloor = FloorEdit.LOW_BATTERY },
                        // The picker leaves the app (which closes this screen); the outcome comes back after the PIN
                        // (if asked).
                        onExport = { importOutcome = null; pickerFailed = !onExportSettings() },
                        onImport = { importOutcome = null; pickerFailed = !onImportSettings() },
                    )
                    SectionAnchor(AdminSection.DEVICE_VALUES, sectionTops)
                    val sosOff = stringResource(R.string.admin_device_value_sos_off_confirm)
                    val powerOff = stringResource(R.string.admin_device_value_power_off_confirm)
                    DeviceValuesSection(
                        snap = snap,
                        packageName = context.packageName,
                        enabled = !busy,
                        onKeep = { value, keep ->
                            // Asks only where letting go lowers protection (SettingsCodec.lowersProtection).
                            val text = when (value) {
                                DeviceValue.EMERGENCY_GESTURE -> sosOff
                                DeviceValue.POWER_BUTTON_ENDS_CALL -> powerOff
                                else -> null
                            }
                            changeSettings(snap.settings, text) { withKept(it, value, keep) }
                        },
                        onEditFontScale = { editingFontScale = true },
                    )
                    SectionAnchor(AdminSection.UPDATES, sectionTops)
                    UpdateSection(
                        source = snap.updateSource,
                        status = snap.update,
                        settings = snap.settings,
                        diagnostics = snap.diagnostics,
                        outcome = updateOutcome,
                        enabled = !busy,
                        onEdit = { updateEdit = it },
                        onCheck = {
                            // Over a metered network only after a question; without a network the check is
                            // held back and says so.
                            if (overMobileData(snap)) {
                                checkOverMobileData = true
                            } else {
                                act {
                                    updateOutcome = withContext(Dispatchers.IO) { backend.checkUpdates(false) }
                                    loadSnapshot()
                                }
                            }
                        },
                        // Whether it would go over mobile data is decided now, while the dialog opens: a refresh
                        // meanwhile can only take that allowance away, never add it under the admin's finger.
                        onUpdateNow = { updateNowFor = UpdateNowPrompt(it, overMobileData(snap)) },
                        waitsForWifi = snap.updateWaitsForWifi,
                        networkState = snap.networkState,
                        onOnlyWifi = { on ->
                            changeSettings(snap.settings, onlyWifiOff) { it.copy(onlyUnmeteredNetwork = on) }
                        },
                    )
                    SectionAnchor(AdminSection.REPORTS, sectionTops)
                    ReportSection(
                        snap = snap,
                        testOutcome = telegramTest,
                        changeFailed = telegramChangeFailed,
                        enabled = !busy,
                        onToggle = { on ->
                            changeSettings(snap.settings, null) { it.copy(telegramReportsEnabled = on) }
                        },
                        onEditCredentials = { editingTelegram = true },
                        onTest = {
                            // Over a metered network only after a question, as "Check now".
                            if (overMobileData(snap)) testOverMobileData = true else runTelegramTest(false)
                        },
                        onOnlyWifi = { on ->
                            changeSettings(snap.settings, onlyWifiOff) { it.copy(onlyUnmeteredNetwork = on) }
                        },
                    )
                    SectionAnchor(AdminSection.DIAGNOSTICS, sectionTops)
                    DiagnosticsSection(
                        snap.diagnostics,
                        snap.guard,
                        snap.notificationListenerAccess,
                        snap.settings.showSignalMarker,
                        snap.settingsFile,
                        ReturnHomeDiag(
                            snap.returnHome,
                            snap.returnHomeDeferredMinutes,
                            snap.returnHomeLastOutcome,
                            snap.returnHomeScreenReceiver,
                            snap.deviceOwnerUnknown,
                        ),
                    )
                    NavigationRow(
                        headline = stringResource(R.string.admin_settings_text),
                        icon = Icons.Filled.Info,
                        enabled = !busy,
                        onClick = { showSettingsText = true },
                        modifier = Modifier.testTag("settingsTextRow"),
                    )
                    EventsRow(snap.events, enabled = !busy, onOpen = {
                        shareFailed = false
                        clearOutcome = null
                        showEvents = true
                    })
                    // At the very end, away from the everyday controls.
                    if (snap.deviceOwner) {
                        SectionAnchor(AdminSection.RELEASE, sectionTops)
                        ReleaseSection(busy) {
                            releaseMessage = null
                            releaseSession = foregroundSession.get()
                            // With the PIN prompt off, the confirmation alone guards it.
                            step = if (pinNeeded(pinChecker::pinAsked)) ReleaseStep.AskPin else ReleaseStep.Confirm
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
            val snap = snapshot
            val floor = editingFloor
            if (floor != null && snap != null) {
                FloorDialog(
                    floor = floor,
                    settings = snap.settings,
                    onSave = { percent ->
                        editingFloor = null
                        // Asks only for a minimum (ring, notification, call) lowered below 50 %.
                        val text = lowFloorText(context, percent, call = floor == FloorEdit.CALL_FLOOR)
                        changeSettings(snap.settings, text) { s -> withPercent(s, floor, percent) }
                    },
                    onDismiss = { editingFloor = null },
                    onReset = {
                        editingFloor = null
                        changeSettings(snap.settings, null) { s ->
                            withPercent(s, floor, percentOf(DeviceSettings.DEFAULTS, floor))
                        }
                    },
                )
            }
            if (snap != null) {
                UpdateDialogs(
                    edit = updateEdit,
                    settings = snap.settings,
                    onDone = { updateEdit = null },
                    onChange = { text, change -> changeSettings(snap.settings, text, change) },
                )
            }
            if (editingHomeApp && snap != null) {
                HomeAppDialog(
                    settings = snap.settings,
                    load = { withContext(Dispatchers.IO) { backend.homeAppChoices() } },
                    onPick = { pkg, name ->
                        editingHomeApp = false
                        changeSettings(snap.settings, null) { it.copy(homeAppPackage = pkg, homeAppName = name) }
                    },
                    onDismiss = { editingHomeApp = false },
                )
            }
            if (editingFontScale && snap != null) {
                FontScaleDialog(
                    current = snap.settings.fontScalePercent,
                    onPick = { percent ->
                        editingFontScale = false
                        changeSettings(snap.settings, null) { it.copy(fontScalePercent = percent) }
                    },
                    onDismiss = { editingFontScale = false },
                )
            }
            if (checkOverMobileData) {
                CheckOverMobileDataDialog(
                    onConfirm = {
                        checkOverMobileData = false
                        // Asked because the network was metered; still metered now, or no allowance.
                        val allowed = overMobileData(snapshot)
                        act {
                            updateOutcome = withContext(Dispatchers.IO) { backend.checkUpdates(allowed) }
                            loadSnapshot()
                        }
                    },
                    onDismiss = { checkOverMobileData = false },
                )
            }
            if (testOverMobileData) {
                TestMessageOverMobileDataDialog(
                    onConfirm = {
                        testOverMobileData = false
                        // Asked because the network was metered; still metered now, or no allowance.
                        runTelegramTest(overMobileData(snapshot))
                    },
                    onDismiss = { testOverMobileData = false },
                )
            }
            if (editingTelegram && snap != null) {
                val credentials = snap.telegram.credentials
                TelegramCredentialsDialog(
                    removable =
                    credentials is CredentialsStatus.Configured || credentials is CredentialsStatus.Malformed,
                    onSave = { token, chatId ->
                        editingTelegram = false
                        changeTelegramCredentials(TelegramChange.SAVE) {
                            backend.saveTelegramCredentials(token, chatId)
                        }
                    },
                    onRemove = {
                        editingTelegram = false
                        changeTelegramCredentials(TelegramChange.REMOVE) { backend.clearTelegramCredentials() }
                    },
                    onDismiss = { editingTelegram = false },
                )
            }
            updateNowFor?.let { prompt ->
                val release = prompt.release
                // "Only over Wi-Fi" held updates back on a metered network when the dialog opened: it says so, and
                // confirming it allows this one run over mobile data. The run asks the network again.
                UpdateNowDialog(
                    release = release,
                    overMobileData = prompt.overMobileData,
                    onConfirm = {
                        updateNowFor = null
                        // Only narrows: the network is still metered now, or this run gets no allowance.
                        val overMobileData = prompt.overMobileData && overMobileData(snapshot)
                        // Only while the admin waits here: ON_STOP (Home, power button, a call) or leaving the
                        // screen cancels this coroutine, which interrupts the wait, and the run is given up before
                        // it installs. Known to the ON_STOP observer at once, also while it still waits for the
                        // mutex (a refresh holding it), so a stop meanwhile cancels it before it starts.
                        val job = act {
                            val self = currentCoroutineContext()[Job]
                            try {
                                // Stopped while waiting, before the observer knew the job: never start.
                                if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                    return@act
                                }
                                currentCoroutineContext().ensureActive()
                                updateOutcome = runInterruptible(Dispatchers.IO) {
                                    backend.updateNow(release.versionCode.toLong(), meteredAllowed = overMobileData)
                                }
                            } finally {
                                updateNowRun.compareAndSet(self, null)
                            }
                            loadSnapshot()
                        }
                        updateNowRun.set(job)
                    },
                    onDismiss = { updateNowFor = null },
                )
            }
            if (confirmPinOff) {
                ConfirmChangeDialog(
                    text = stringResource(R.string.admin_pin_prompt_off_confirm),
                    onConfirm = {
                        confirmPinOff = false
                        storePinAsked(false)
                    },
                    onDismiss = { confirmPinOff = false },
                )
            }
            pendingChange?.let { pending ->
                ConfirmChangeDialog(
                    text = pending.text,
                    onConfirm = {
                        pendingChange = null
                        applySettings(pending.change)
                    },
                    onDismiss = { pendingChange = null },
                )
            }
        }
    }
}

/** Wait indicator, release outcome, open failure and PIN change outcome; stays put while the list scrolls. */
@Composable
private fun Messages(
    busy: Boolean,
    releaseMessage: ReleaseMessage?,
    openFailed: Boolean,
    pinChange: PinChecker.ChangeResult?,
    settingsFailed: Boolean,
    endFailed: Boolean = false,
    startFailed: Boolean = false,
    transfer: Pair<String, Boolean>? = null,
    importOutcome: Boolean? = null,
    openFailedText: Int = R.string.admin_open_failed,
) {
    if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    val nothing =
        releaseMessage == null && !openFailed && pinChange == null && !settingsFailed && !endFailed &&
            !startFailed && transfer == null && importOutcome == null
    if (!busy && nothing) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 200.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (busy) Text(stringResource(R.string.admin_wait), style = MaterialTheme.typography.bodyMedium)
        // The one place for the release outcome, whatever the Device Owner state is.
        releaseMessage?.let { ReleaseOutcomeText(it) }
        if (openFailed) {
            Text(
                text = stringResource(openFailedText),
                style = MaterialTheme.typography.bodyMedium,
                color = BadRed,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("openFailed"),
            )
        }
        pinChange?.let { PinChangeText(it) }
        transfer?.let { (text, ok) ->
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (ok) GoodGreen else BadRed,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("transferResult"),
            )
        }
        importOutcome?.let { ImportOutcomeText(it) }
        if (settingsFailed) {
            Text(
                text = stringResource(R.string.admin_setting_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = BadRed,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("settingsFailed"),
            )
        }
        if (endFailed) {
            Text(
                text = stringResource(R.string.admin_end_not_saved),
                style = MaterialTheme.typography.bodyMedium,
                color = BadRed,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("endFailed"),
            )
        }
        if (startFailed) {
            Text(
                text = stringResource(R.string.admin_start_not_saved),
                style = MaterialTheme.typography.bodyMedium,
                color = BadRed,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("startFailed"),
            )
        }
    }
    HorizontalDivider()
}

private fun lowFloorText(context: android.content.Context, percent: Int, call: Boolean = false): String =
    context.getString(
        if (call) R.string.admin_setting_low_call_volume_confirm else R.string.admin_setting_low_volume_confirm,
        context.getString(R.string.admin_config_percent, DeviceSettings.VOLUME_FLOOR_CONFIRM_BELOW_PERCENT),
        context.getString(R.string.admin_config_percent, percent),
    )

private fun percentOf(s: DeviceSettings, edit: FloorEdit): Int = when (edit) {
    FloorEdit.RING -> s.minRingPercent
    FloorEdit.NOTIFICATION -> s.minNotificationPercent
    FloorEdit.CALL_TARGET -> s.callVolumeTargetPercent
    FloorEdit.CALL_FLOOR -> s.callVolumeFloorPercent
    FloorEdit.LOW_BATTERY -> s.lowBatteryPercent
}

/** A minimum call volume above the target raises the target with it (see `SettingsCodec.sanitize`). */
private fun withPercent(s: DeviceSettings, edit: FloorEdit, percent: Int): DeviceSettings = when (edit) {
    FloorEdit.RING -> s.copy(minRingPercent = percent)
    FloorEdit.NOTIFICATION -> s.copy(minNotificationPercent = percent)
    FloorEdit.CALL_TARGET -> s.copy(callVolumeTargetPercent = percent)
    FloorEdit.CALL_FLOOR -> s.copy(callVolumeFloorPercent = percent)
    FloorEdit.LOW_BATTERY -> s.copy(lowBatteryPercent = percent)
}

@Composable
private fun FloorDialog(
    floor: FloorEdit,
    settings: DeviceSettings,
    onSave: (Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (title, hint) = when (floor) {
        FloorEdit.RING -> R.string.admin_config_min_ring to R.string.admin_setting_floor_hint
        FloorEdit.NOTIFICATION -> R.string.admin_config_min_notification to R.string.admin_setting_floor_hint
        FloorEdit.CALL_TARGET -> R.string.admin_config_call_volume_target to R.string.admin_setting_call_target_hint
        FloorEdit.CALL_FLOOR -> R.string.admin_config_call_volume_floor to R.string.admin_setting_call_floor_hint
        FloorEdit.LOW_BATTERY -> R.string.admin_config_low_battery to R.string.admin_setting_low_battery_hint
    }
    // The target cannot go below the minimum call volume; the charge hint has a range of its own.
    val (lowest, highest, step) = when (floor) {
        FloorEdit.CALL_TARGET -> Triple(settings.callVolumeFloorPercent, 100, 10)
        FloorEdit.LOW_BATTERY -> Triple(
            DeviceSettings.LOW_BATTERY_LOWEST_PERCENT,
            DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT,
            5,
        )
        else -> Triple(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, 100, 10)
    }
    PercentDialog(
        title = stringResource(title),
        hint = stringResource(hint),
        value = percentOf(settings, floor),
        default = percentOf(DeviceSettings.DEFAULTS, floor),
        lowest = lowest,
        highest = highest,
        step = step,
        onSave = onSave,
        onReset = onReset,
        onDismiss = onDismiss,
    )
}

/** "70 %", or "50 % · changed (default 70 %)" when the value differs from its default. */
@Composable
private fun percentWithDefault(value: Int, default: Int): String {
    val text = stringResource(R.string.admin_config_percent, value)
    return if (value == default) {
        text
    } else {
        text + " · " +
            stringResource(R.string.admin_setting_changed, stringResource(R.string.admin_config_percent, default))
    }
}

/** "on" / "off", plus "changed (default on)" when the value differs from its default. */
@Composable
internal fun switchWithDefault(value: Boolean, default: Boolean): String {
    fun word(v: Boolean) = if (v) R.string.admin_config_on else R.string.admin_config_off
    val text = stringResource(word(value))
    return if (value == default) {
        text
    } else {
        text + " · " + stringResource(R.string.admin_setting_changed, stringResource(word(default)))
    }
}

/**
 * Drift over all areas at the very top. Maintenance and a missing Device Owner are information, not drift: they get
 * a neutral second line.
 */
@Composable
private fun StatusCard(snap: AdminSnapshot, summary: StatusSummary) {
    val drift = summary.driftCount
    Card(
        colors = CardDefaults.cardColors(containerColor = if (drift > 0) WarnFill else SurfaceWhite),
        border = BorderStroke(1.dp, if (drift > 0) BadRed else SubtleBorder),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).testTag("statusCard"),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.admin_status_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = if (drift > 0) Icons.Filled.Warning else Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = if (drift > 0) BadRed else GoodGreen,
                )
                Text(
                    text = if (drift > 0) {
                        pluralStringResource(R.plurals.admin_drift_count, drift, drift)
                    } else {
                        stringResource(R.string.admin_drift_none)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (drift > 0) BadRed else GoodGreen,
                    modifier = Modifier.testTag("statusSummary"),
                )
            }
            summary.drifting.forEach { entry ->
                Text(
                    text =
                    "• " +
                        stringResource(
                            R.string.admin_status_item,
                            entryName(snap, entry),
                            stringResource(areaLabel(entry.area)),
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = BadRed,
                    modifier = Modifier.testTag("statusItem:${entry.area.name}:${entry.key}"),
                )
            }
            val notes = buildList {
                if (!snap.deviceOwner) add(stringResource(R.string.admin_status_no_owner))
                // Without a confirmed Device Owner or during a crash escape nothing is paused: the note would mislead.
                if (showsMaintenanceNote(snap)) {
                    add(
                        stringResource(
                            R.string.admin_status_maintenance,
                            ceilMinutes(snap.maintenanceRemainingMillis).toInt(),
                        ),
                    )
                }
            }
            notes.forEach {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("statusNote"),
                )
            }
        }
    }
}

private fun areaLabel(area: StatusArea) = when (area) {
    StatusArea.POLICY -> R.string.admin_area_policy
    StatusArea.PERMISSION -> R.string.admin_area_permission
    // The section the row stands in; "volume guard (volume guard)" would say nothing.
    StatusArea.GUARD -> R.string.admin_area_volume
    StatusArea.VOLUME -> R.string.admin_area_volume
    StatusArea.SETTINGS -> R.string.admin_area_settings
    StatusArea.DEVICE_VALUE -> R.string.admin_section_device_values
    StatusArea.UPDATE -> R.string.admin_section_updates
    StatusArea.REPORT -> R.string.admin_section_reports
}

/** The same name the entry's row shows further down. */
@Composable
private fun entryName(snap: AdminSnapshot, entry: StatusEntry): String = when (entry.area) {
    StatusArea.POLICY -> snap.policy.firstOrNull { it.id == entry.key }?.let { policyLabel(it) } ?: entry.key
    StatusArea.PERMISSION -> when (entry.key) {
        DND_ACCESS -> stringResource(R.string.admin_perm_dnd)
        NOTIFICATION_LISTENER_ACCESS -> stringResource(R.string.admin_perm_listener)
        else -> permissionLabel(entry.key)
    }
    StatusArea.GUARD -> stringResource(
        when (entry.key) {
            GUARD_SETUP -> R.string.admin_guard_setup
            GUARD_CORRECTION -> R.string.admin_guard_failed
            else -> R.string.admin_guard
        },
    )
    StatusArea.VOLUME -> stringResource(
        when (entry.key) {
            VOLUME_RING -> R.string.admin_volume_ring
            VOLUME_CALL -> R.string.admin_volume_call
            else -> R.string.admin_volume_notification
        },
    )
    StatusArea.SETTINGS -> stringResource(
        if (entry.key == SETTINGS_PROBLEMS) R.string.admin_diag_settings else R.string.admin_settings_unreadable,
    )
    StatusArea.DEVICE_VALUE -> DeviceValue.entries.firstOrNull { it.id == entry.key }
        ?.let { stringResource(deviceValueLabel(it)) } ?: entry.key
    StatusArea.UPDATE -> stringResource(R.string.admin_update_bad)
    StatusArea.REPORT -> stringResource(R.string.admin_telegram_status)
}

@Composable
private fun DeviceSection(
    snap: AdminSnapshot,
    policyRows: List<Pair<PolicyResult, Indicator>>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    busy: Boolean,
    onEndEscape: () -> Unit,
    onToggleMaintenance: () -> Unit,
    onManagedChange: (key: String, managed: Boolean, confirmText: String) -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_device))
    if (snap.deviceOwnerUnknown) {
        // The rows below then read as failed: an owner check that fails is no "No Device Owner".
        StatusRow(
            headline = stringResource(R.string.admin_device_owner),
            indicator = Indicator.FAILED,
            detail = stringResource(R.string.admin_device_owner_unknown),
            modifier = Modifier.testTag("ownerUnknown"),
        )
    } else if (snap.deviceOwner) {
        StatusRow(
            stringResource(R.string.admin_device_owner),
            Indicator.OK,
            stringResource(R.string.admin_device_owner_yes),
        )
    } else {
        StatusRow(
            headline = stringResource(R.string.admin_device_owner),
            indicator = Indicator.NO_DEVICE_OWNER,
            detail = stringResource(R.string.admin_no_owner),
            modifier = Modifier.testTag("noOwner"),
        )
    }

    if (snap.deviceOwner && snap.escaped) {
        EscapeBanner(busy, onEndEscape)
    } else if (showsEscapeAutoEndNote(snap)) {
        // "The restrictions are on again" is true only as a confirmed Device Owner.
        snap.escapeAutoEnd?.let { EscapeAutoEndNote(it) }
    }

    if (snap.deviceOwner) {
        val maintenance = snap.maintenanceRemainingMillis > 0
        val remaining = snap.maintenanceRemainingMillis
        // During the escape the restrictions are off anyway; only "Turn restrictions back on" ends it.
        SwitchRow(
            headline = stringResource(R.string.admin_maintenance),
            checked = maintenance,
            supporting = if (snap.escaped) {
                stringResource(R.string.admin_maintenance_escaped)
            } else if (!ownerConfirmed(snap)) {
                // "The restrictions are lifted" would claim what nobody could check.
                stringResource(R.string.admin_owner_not_checked)
            } else if (maintenance) {
                stringResource(R.string.admin_maintenance_on, ceilMinutes(remaining).toInt())
            } else {
                pluralStringResource(
                    R.plurals.admin_maintenance_off,
                    Config.MAINTENANCE_MINUTES,
                    Config.MAINTENANCE_MINUTES,
                )
            },
            supportingModifier = Modifier.testTag("maintenanceState"),
            enabled = !busy && !snap.escaped,
            onToggle = onToggleMaintenance,
            modifier = Modifier.testTag("maintenanceSwitch"),
        )
    }
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
    PolicyGroupRow(
        active = policyRows.count { it.second == Indicator.OK },
        // Restrictions not managed here on purpose are not counted, also not one whose lift failed (a deviation of its
        // own): "8 of 8" stays the all-clear.
        total = policyRows.count { it.second != Indicator.NOT_MANAGED && (it.first.managed || !snap.deviceOwner) },
        expanded = expanded,
        onToggle = { onExpandedChange(!expanded) },
    )
    // Collapsed, the drifting rows stay: the list never hides what the status card reports.
    policyRows.filter { expanded || it.second == Indicator.DRIFT }.forEach { (item, indicator) ->
        PolicyRow(item, indicator, busy, onManagedChange)
    }
}

/** "Remove Device Owner", under a heading of its own at the end of the list. */
@Composable
private fun ReleaseSection(busy: Boolean, onRelease: () -> Unit) {
    SectionHeader(stringResource(R.string.admin_section_release))
    OutlinedButton(
        onClick = onRelease,
        enabled = !busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = BadRed),
        border = BorderStroke(1.dp, if (busy) MaterialTheme.colorScheme.outlineVariant else BadRed),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.admin_release))
    }
}

/** Header of the policy list: "Restrictions", how many hold, and a chevron that expands or collapses the rows. */
@Composable
private fun PolicyGroupRow(active: Int, total: Int, expanded: Boolean, onToggle: () -> Unit) {
    val state = stringResource(if (expanded) R.string.admin_expanded else R.string.admin_collapsed)
    ListItem(
        headlineContent = { Text(stringResource(R.string.admin_policy_group)) },
        supportingContent = { Text(stringResource(R.string.admin_policy_group_count, active, total)) },
        leadingContent = {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        trailingContent = {
            Icon(
                imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
            )
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = state }
            .testTag("policyGroup"),
    )
}

/** The crash-loop escape ended by itself: when, and which versions. Shown until the next escape. */
@Composable
private fun EscapeAutoEndNote(record: EscapeAutoEndRecord) {
    val at = EventRing.formatWallLocalized(record.atMillis, ZoneId.systemDefault(), textLocale(), systemIs24Hour())
    Text(
        text = stringResource(R.string.admin_escape_auto_ended, at, record.fromVersion, record.toVersion),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("escape:autoEnded"),
    )
}

@Composable
private fun EscapeBanner(busy: Boolean, onEndEscape: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.admin_escape_banner),
                style = MaterialTheme.typography.bodyMedium,
                color = BadRed,
                fontWeight = FontWeight.Bold,
            )
            Button(
                onClick = onEndEscape,
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = BadRed),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.admin_escape_button))
            }
        }
    }
}

/** The row label. */
@Composable
private fun policyLabel(item: PolicyResult): String =
    item.labelArg?.let { stringResource(item.labelRes, it) } ?: stringResource(item.labelRes)

/**
 * One policy item. A restriction has a "managed" switch at the end: off, the app lifts it on this phone and keeps it
 * lifted ([onManagedChange] with the confirmation text to show), on, it is enforced again.
 */
@Composable
private fun PolicyRow(
    item: PolicyResult,
    indicator: Indicator,
    busy: Boolean,
    onManagedChange: ((key: String, managed: Boolean, confirmText: String) -> Unit)? = null,
) {
    val on = R.string.admin_policy_on
    val off = R.string.admin_policy_off
    // Not managed: the app keeps it lifted, so "not active" is expected.
    val desired = if (item.managed) on else off
    val detail = when (indicator) {
        Indicator.OK, Indicator.DRIFT, Indicator.PAUSED_MAINTENANCE -> stringResource(
            R.string.admin_desired_actual,
            stringResource(desired),
            stringResource(
                when (item.state) {
                    PolicyResult.State.ACTIVE -> on
                    PolicyResult.State.FAILED -> R.string.admin_policy_unreadable
                    else -> off
                },
            ),
        )
        // Only a missing package makes a policy row not applicable.
        Indicator.NOT_APPLICABLE -> stringResource(R.string.admin_policy_app_missing)
        Indicator.NOT_MANAGED -> stringResource(R.string.admin_policy_not_managed)
        else -> null
    }
    val key = item.id.removePrefix(PolicyIds.restriction(""))
    if (onManagedChange == null || key == item.id) {
        StatusRow(policyLabel(item), indicator, detail, modifier = Modifier.testTag("policy:${item.id}"))
        return
    }
    val label = policyLabel(item)
    val confirmText = unmanageText(label, key)
    val switchLabel = stringResource(R.string.admin_policy_managed_switch, label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusRow(label, indicator, detail, modifier = Modifier.weight(1f).testTag("policy:${item.id}"))
        Switch(
            checked = item.managed,
            onCheckedChange = { onManagedChange(key, it, confirmText) },
            enabled = !busy,
            modifier = Modifier
                .padding(end = 16.dp)
                .semantics { contentDescription = switchLabel }
                .testTag("managed:${item.id}"),
        )
    }
}

/** What not managing [key] means, with an extra warning for the restrictions that guard calls and data. */
@Composable
private fun unmanageText(label: String, key: String): String {
    val base = stringResource(R.string.admin_unmanage_confirm, label)
    val extra = unmanageWarning(key)
    return if (extra == null) base else base + "\n\n" + stringResource(extra)
}

/** The extra warning for a restriction whose release is especially risky; shared with the import confirmation. */
internal fun unmanageWarning(key: String): Int? = when (key) {
    Restrictions.FACTORY_RESET -> R.string.admin_unmanage_factory_reset
    Restrictions.SAFE_BOOT -> R.string.admin_unmanage_safe_boot
    Restrictions.AIRPLANE_MODE, Restrictions.CONFIG_MOBILE_NETWORKS -> R.string.admin_unmanage_calls
    else -> null
}

@Composable
private fun AppsSection(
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

@Composable
private fun VolumeSection(
    snap: AdminSnapshot,
    busy: Boolean,
    onEditFloor: (FloorEdit) -> Unit,
    onProtectCallVolume: (Boolean) -> Unit,
    onRestart: () -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_volume))
    val guard = snap.guard
    if (guard == null) {
        StatusRow(
            stringResource(R.string.admin_guard),
            Indicator.UNKNOWN,
            stringResource(R.string.admin_guard_unavailable),
        )
    } else {
        GuardRows(guard)
    }
    snap.volumes?.let { v ->
        val pausedForCall = guard?.deferredForCall == true
        StatusRow(
            headline = stringResource(R.string.admin_volume_ring),
            indicator = volumeIndicator(v.ring, v.ringMinimum, pausedForCall),
            detail = stringResource(R.string.admin_volume_value, v.ringMinimum, v.ringMax, v.ring, v.ringMax),
        )
        StatusRow(
            headline = stringResource(R.string.admin_volume_notification),
            indicator = volumeIndicator(v.notification, v.notificationMinimum, pausedForCall),
            detail = stringResource(
                R.string.admin_volume_value,
                v.notificationMinimum,
                v.notificationMax,
                v.notification,
                v.notificationMax,
            ),
        )
    }
    // The minimums themselves, editable; the rows above compare them with the actual volume.
    val d = DeviceSettings.DEFAULTS
    ValueRow(
        headline = stringResource(R.string.admin_config_min_ring),
        value = percentWithDefault(snap.settings.minRingPercent, d.minRingPercent),
        enabled = !busy,
        onClick = { onEditFloor(FloorEdit.RING) },
        modifier = Modifier.testTag("setting:minRing"),
    )
    ValueRow(
        headline = stringResource(R.string.admin_config_min_notification),
        value = percentWithDefault(snap.settings.minNotificationPercent, d.minNotificationPercent),
        enabled = !busy,
        onClick = { onEditFloor(FloorEdit.NOTIFICATION) },
        modifier = Modifier.testTag("setting:minNotification"),
    )
    snap.callVolume?.let { CallVolumeRows(it) }
    val s = snap.settings
    SwitchRow(
        headline = stringResource(R.string.admin_config_call_volume),
        checked = s.protectCallVolume,
        supporting = switchWithDefault(s.protectCallVolume, d.protectCallVolume),
        enabled = !busy,
        onToggle = { onProtectCallVolume(!s.protectCallVolume) },
        modifier = Modifier.testTag("setting:protectCallVolume"),
    )
    if (s.protectCallVolume) {
        ValueRow(
            headline = stringResource(R.string.admin_config_call_volume_target),
            value = percentWithDefault(s.callVolumeTargetPercent, d.callVolumeTargetPercent),
            enabled = !busy,
            onClick = { onEditFloor(FloorEdit.CALL_TARGET) },
            modifier = Modifier.testTag("setting:callTarget"),
        )
        ValueRow(
            headline = stringResource(R.string.admin_config_call_volume_floor),
            value = percentWithDefault(s.callVolumeFloorPercent, d.callVolumeFloorPercent),
            enabled = !busy,
            onClick = { onEditFloor(FloorEdit.CALL_FLOOR) },
            modifier = Modifier.testTag("setting:callFloor"),
        )
    }
    ListItem(
        headlineContent = { Text(stringResource(R.string.admin_guard_restart)) },
        leadingContent = {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier.clickable(enabled = !busy, role = Role.Button, onClick = onRestart),
    )
}

@Composable
private fun GuardRows(guard: GuardStatus) {
    val indicator = guardIndicator(guard.running, guard.deferredForCall)
    StatusRow(
        headline = stringResource(R.string.admin_guard),
        indicator = indicator,
        detail = when (indicator) {
            Indicator.PAUSED_CALL -> stringResource(R.string.admin_guard_paused)
            else -> stringResource(
                R.string.admin_desired_actual,
                stringResource(R.string.admin_guard_running),
                stringResource(if (guard.running) R.string.admin_guard_running else R.string.admin_guard_stopped),
            )
        },
        modifier = Modifier.testTag("guardState"),
    )
    val rec = guard.record
    InfoRow(
        headline = stringResource(R.string.admin_guard_last),
        value = rec.lastCorrection?.let { guardCorrectionNames(it) }?.let { c ->
            rec.lastCorrectionAgoMillis?.let {
                stringResource(R.string.admin_guard_last_ago, c, agoMinutes(it).toInt())
            }
                ?: c
        } ?: stringResource(R.string.admin_guard_last_none),
    )
    val failed = rec.failedCorrection
    StatusRow(
        headline = stringResource(R.string.admin_guard_failed),
        indicator = if (failed == null) Indicator.OK else Indicator.FAILED,
        detail = failed?.let { guardCorrectionNames(it) }?.let { c ->
            rec.failedCorrectionAgoMillis?.let {
                stringResource(
                    R.string.admin_guard_last_ago,
                    c,
                    agoMinutes(it).toInt(),
                )
            }
                ?: c
        } ?: stringResource(R.string.admin_guard_failed_none),
    )
    rec.setupFailure?.let { StatusRow(stringResource(R.string.admin_guard_setup), Indicator.FAILED, it) }
}

/**
 * Comma-separated guard action ids (`ring`, `notification`, `ringer`, `dnd`, each with `:<exception class>` if it
 * threw) in words; the exception class stays as it is, an unknown id too.
 */
@Composable
private fun guardCorrectionNames(ids: String): String = ids.split(',').filter { it.isNotBlank() }.map { id ->
    val kind = id.substringBefore(':')
    val res = when (kind) {
        GuardStream.RING.id -> R.string.admin_volume_ring
        GuardStream.NOTIFICATION.id -> R.string.admin_volume_notification
        GuardAction.RingerNormal.id -> R.string.admin_guard_action_ringer
        GuardAction.LiftDnd.id -> R.string.admin_guard_action_dnd
        else -> null
    }
    val name = res?.let { stringResource(it) } ?: kind
    if (':' in id) "$name (${id.substringAfter(':')})" else name
}.joinToString(", ")

@Composable
private fun CallVolumeRows(c: CallVolumeStatus) {
    val indicator = callVolumeIndicator(c)
    StatusRow(
        headline = stringResource(R.string.admin_volume_call),
        indicator = indicator,
        detail = when {
            !c.enabled -> stringResource(R.string.admin_volume_call_off)
            c.gaveUp -> stringResource(R.string.admin_volume_call_gave_up, c.volume, c.max)
            else -> stringResource(R.string.admin_volume_call_value, c.target, c.floor, c.max, c.volume)
        },
        modifier = Modifier.testTag("callVolume"),
    )
    if (!c.enabled) return
    val rec = c.record
    InfoRow(
        headline = stringResource(R.string.admin_volume_call_last),
        value = rec.lastCorrection?.let { id ->
            val name = callCorrectionName(id)
            rec.lastCorrectionAgoMillis?.let {
                stringResource(
                    R.string.admin_guard_last_ago,
                    name,
                    agoMinutes(it).toInt(),
                )
            }
                ?: name
        } ?: stringResource(R.string.admin_guard_last_none),
    )
    rec.failedCorrection?.let { failed ->
        val name = callCorrectionName(failed)
        StatusRow(
            headline = stringResource(R.string.admin_volume_call_failed),
            indicator = Indicator.FAILED,
            detail =
            rec.failedCorrectionAgoMillis?.let {
                stringResource(
                    R.string.admin_guard_last_ago,
                    name,
                    agoMinutes(it).toInt(),
                )
            }
                ?: name,
        )
    }
}

/** `call_start`, `call_floor[:Exception]`, `call:unstable` in words; the exception class stays as it is. */
@Composable
private fun callCorrectionName(id: String): String {
    val kind = id.substringBefore(':')
    val res = when {
        id == "call:unstable" -> R.string.admin_volume_call_unstable
        kind == "call_start" -> R.string.admin_volume_call_start
        kind == "call_floor" -> R.string.admin_volume_call_floor
        else -> null
    }
    val name = res?.let { stringResource(it) } ?: kind
    val error = if (id != "call:unstable" && ':' in id) id.substringAfter(':') else null
    return error?.let { "$name ($it)" } ?: name
}

@Composable
private fun ConfigSection(
    settings: DeviceSettings,
    enabled: Boolean,
    onChangePin: () -> Unit,
    pinAsked: Boolean,
    onPinAsked: (Boolean) -> Unit,
    onConfirmCall: (Boolean) -> Unit,
    onMissedCalls: (Boolean) -> Unit,
    onSignalMarker: (Boolean) -> Unit,
    onEditHomeApp: () -> Unit,
    onContactPhotos: (Boolean) -> Unit,
    onHideSim: (Boolean) -> Unit,
    onReturnHome: (Boolean) -> Unit,
    onEditLowBattery: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    SectionHeader(stringResource(R.string.admin_section_config))
    // Without the prompt a changed PIN would not be asked; it can be changed again once the prompt is on.
    NavigationRow(
        headline = stringResource(R.string.admin_pin_change),
        icon = Icons.Filled.Lock,
        enabled = enabled && pinAsked,
        onClick = onChangePin,
        supporting = stringResource(R.string.admin_pin_change_hint),
        modifier = Modifier.testTag("changePin"),
    )
    // Not part of the exported settings: the PIN and its prompt belong to this phone.
    SwitchRow(
        headline = stringResource(R.string.admin_pin_prompt),
        checked = pinAsked,
        supporting = stringResource(if (pinAsked) R.string.admin_pin_prompt_on else R.string.admin_pin_prompt_off),
        enabled = enabled,
        onToggle = { onPinAsked(!pinAsked) },
        modifier = Modifier.testTag("setting:askPin"),
    )
    // Settings of this phone: they stay when the app is updated (and when Device Owner is removed).
    val d = DeviceSettings.DEFAULTS
    SwitchRow(
        headline = stringResource(R.string.admin_config_confirm_call),
        checked = settings.confirmBeforeCall,
        supporting = switchWithDefault(settings.confirmBeforeCall, d.confirmBeforeCall),
        enabled = enabled,
        onToggle = { onConfirmCall(!settings.confirmBeforeCall) },
        modifier = Modifier.testTag("setting:confirmCall"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_missed_calls),
        checked = settings.showMissedCalls,
        supporting = switchWithDefault(settings.showMissedCalls, d.showMissedCalls),
        enabled = enabled,
        onToggle = { onMissedCalls(!settings.showMissedCalls) },
        modifier = Modifier.testTag("setting:missedCalls"),
    )
    ValueRow(
        headline = stringResource(R.string.admin_home_app),
        value = homeAppText(settings),
        enabled = enabled,
        onClick = onEditHomeApp,
        modifier = Modifier.testTag("setting:homeApp"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_signal_marker),
        checked = settings.showSignalMarker,
        supporting = switchWithDefault(settings.showSignalMarker, d.showSignalMarker),
        enabled = enabled,
        onToggle = { onSignalMarker(!settings.showSignalMarker) },
        modifier = Modifier.testTag("setting:signalMarker"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_contact_photos),
        checked = settings.showContactPhotos,
        supporting = switchWithDefault(settings.showContactPhotos, d.showContactPhotos),
        enabled = enabled,
        onToggle = { onContactPhotos(!settings.showContactPhotos) },
        modifier = Modifier.testTag("setting:contactPhotos"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_hide_sim),
        checked = settings.hideSimContacts,
        supporting = switchWithDefault(settings.hideSimContacts, d.hideSimContacts),
        enabled = enabled,
        onToggle = { onHideSim(!settings.hideSimContacts) },
        modifier = Modifier.testTag("setting:hideSim"),
    )
    SwitchRow(
        headline = stringResource(R.string.admin_config_return_home),
        checked = settings.returnHomeAfterCall,
        supporting = switchWithDefault(settings.returnHomeAfterCall, d.returnHomeAfterCall),
        enabled = enabled,
        onToggle = { onReturnHome(!settings.returnHomeAfterCall) },
        modifier = Modifier.testTag("setting:returnHome"),
    )
    ValueRow(
        headline = stringResource(R.string.admin_config_low_battery),
        value = percentWithDefault(settings.lowBatteryPercent, d.lowBatteryPercent),
        enabled = enabled,
        onClick = onEditLowBattery,
        modifier = Modifier.testTag("setting:lowBattery"),
    )
    NavigationRow(
        headline = stringResource(R.string.admin_export_settings),
        icon = Icons.Filled.Share,
        enabled = enabled,
        onClick = onExport,
        supporting = stringResource(R.string.admin_export_settings_hint),
        modifier = Modifier.testTag("exportSettings"),
    )
    NavigationRow(
        headline = stringResource(R.string.admin_import_settings),
        icon = Icons.Filled.Create,
        enabled = enabled,
        onClick = onImport,
        supporting = stringResource(R.string.admin_import_settings_hint),
        modifier = Modifier.testTag("importSettings"),
    )
    // The PIN and the switches above can be changed here; everything below is fixed in the build. A divider and a
    // heading of their own make clear that the hint belongs to the values below.
    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    Text(
        text = stringResource(R.string.admin_config_fixed_title),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp).semantics { heading() },
    )
    Text(
        text = stringResource(R.string.admin_config_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
    )
    InfoRow(
        stringResource(R.string.admin_config_maintenance),
        pluralStringResource(R.plurals.admin_config_minutes, Config.MAINTENANCE_MINUTES, Config.MAINTENANCE_MINUTES),
    )
    InfoRow(
        stringResource(R.string.admin_config_uninstall_blocked),
        settings.uninstallBlocked().joinToString(", ").ifEmpty { stringResource(R.string.admin_config_none) },
    )
    InfoRow(
        stringResource(R.string.admin_config_missed_call_hours),
        pluralStringResource(
            R.plurals.admin_config_hours,
            Config.MISSED_CALL_MARKER_HOURS,
            Config.MISSED_CALL_MARKER_HOURS,
        ),
    )
    InfoRow(
        stringResource(R.string.admin_config_app_buttons),
        Config.APP_BUTTONS
            .map { describe(it) }
            .joinToString("\n")
            .ifEmpty { stringResource(R.string.admin_config_none) },
    )
}

@Composable
private fun describe(button: AppButton): String {
    val target = when (val t = button.target) {
        is AppTarget.Package -> t.name
        is AppTarget.Action -> listOfNotNull(t.action, t.category).joinToString(" + ")
    }
    return stringResource(button.labelRes) + " (" + target + ")"
}

@Composable
private fun DiagnosticsSection(
    diagnostics: Diagnostics?,
    guard: GuardStatus?,
    listenerAccess: Boolean?,
    signalMarker: Boolean,
    settingsFile: SettingsFileStatus,
    returnHome: ReturnHomeDiag,
) {
    SectionHeader(stringResource(R.string.admin_section_diagnostics))
    if (diagnostics == null) {
        StatusRow(stringResource(R.string.admin_diag_unavailable), Indicator.UNKNOWN, detail = null)
    } else {
        diagnostics.permissions.forEach { (permission, granted) ->
            PermissionRow(permissionLabel(permission), permission.substringAfterLast('.'), granted)
        }
    }
    // Needed to leave silent mode and to lift DND; automatic for a Device Owner.
    PermissionRow(stringResource(R.string.admin_perm_dnd), "ACCESS_NOTIFICATION_POLICY", guard?.policyAccess)
    // Granted by scripts/provision.sh (cmd notification allow_listener) or by hand; an app cannot grant it itself.
    if (signalMarker) {
        PermissionRow(stringResource(R.string.admin_perm_listener), NOTIFICATION_LISTENER_ACCESS, listenerAccess)
    }
    if (diagnostics != null) {
        InfoRow(
            stringResource(R.string.admin_diag_version),
            stringResource(R.string.admin_diag_version_value, diagnostics.versionName, diagnostics.versionCode),
        )
        val build = buildList {
            add(stringResource(if (diagnostics.debuggable) R.string.admin_diag_debug else R.string.admin_diag_release))
            if (diagnostics.testOnly) add(stringResource(R.string.admin_diag_test_only))
        }.joinToString(", ")
        InfoRow(stringResource(R.string.admin_diag_build), build)
        InfoRow(
            stringResource(R.string.admin_diag_commit),
            diagnostics.commit,
            modifier = Modifier.testTag("diagCommit"),
        )
        InfoRow(
            stringResource(R.string.admin_diag_android),
            stringResource(R.string.admin_diag_android_value, diagnostics.androidRelease, diagnostics.sdkInt),
        )
    }
    SettingsFileRow(settingsFile)
    ReturnHomeRow(returnHome)
}

/** The diagnostics of the home screen after a call; see [ReturnHomeRow]. */
private class ReturnHomeDiag(
    val availability: ReturnHomeAvailability?,
    val deferredMinutes: Long?,
    val lastOutcome: String?,
    val screenReceiver: Boolean,
    val ownerUnknown: Boolean,
)

/**
 * Whether the home screen after a call can work: without the mode listener or the call state it does nothing. Below
 * it a return deferred to the next unlock, that nothing can be deferred (no screen receiver while the feature is
 * active), or else what the last call led to, in plain words ([returnHomeOutcome]). Opening the PIN pad drops a
 * deferred return, so here the last outcome usually reads "the admin area was open" instead.
 */
@Composable
private fun ReturnHomeRow(diag: ReturnHomeDiag) {
    val availability = diag.availability
    val state = when (availability) {
        null -> if (diag.ownerUnknown) R.string.admin_owner_not_checked else R.string.admin_diag_return_home_unknown
        ReturnHomeAvailability.ACTIVE -> R.string.admin_diag_return_home_active
        ReturnHomeAvailability.SETTING_OFF -> R.string.admin_diag_return_home_off
        ReturnHomeAvailability.NOT_DEVICE_OWNER -> R.string.admin_diag_return_home_no_owner
        ReturnHomeAvailability.GUARD_NOT_RUNNING -> R.string.admin_diag_return_home_no_guard
        ReturnHomeAvailability.NO_MODE_LISTENER -> R.string.admin_diag_return_home_no_listener
        ReturnHomeAvailability.NO_PHONE_STATE -> R.string.admin_diag_return_home_no_phone_state
    }
    val extra = when {
        diag.deferredMinutes != null ->
            stringResource(R.string.admin_diag_return_home_deferred, diag.deferredMinutes)
        availability == ReturnHomeAvailability.ACTIVE && !diag.screenReceiver ->
            stringResource(R.string.admin_diag_return_home_no_defer)
        diag.lastOutcome != null -> stringResource(
            R.string.admin_diag_return_home_last,
            stringResource(returnHomeOutcomeText(returnHomeOutcome(diag.lastOutcome))),
        )
        else -> null
    }
    StatusRow(
        stringResource(R.string.admin_diag_return_home),
        returnHomeIndicator(availability),
        detail = stringResource(state) + (extra?.let { "\n$it" } ?: ""),
        modifier = Modifier.testTag("diagReturnHome"),
    )
}

private fun returnHomeOutcomeText(outcome: ReturnHomeOutcome): Int = when (outcome) {
    ReturnHomeOutcome.SHOWN -> R.string.admin_diag_return_home_outcome_shown
    ReturnHomeOutcome.SHOWN_AT_UNLOCK -> R.string.admin_diag_return_home_outcome_shown_at_unlock
    ReturnHomeOutcome.WAITING_FOR_UNLOCK -> R.string.admin_diag_return_home_outcome_waiting
    ReturnHomeOutcome.START_FAILED -> R.string.admin_diag_return_home_outcome_failed
    ReturnHomeOutcome.TOO_LATE -> R.string.admin_diag_return_home_outcome_too_late
    ReturnHomeOutcome.EXPIRED -> R.string.admin_diag_return_home_outcome_expired
    ReturnHomeOutcome.ALREADY_HOME -> R.string.admin_diag_return_home_outcome_already_home
    ReturnHomeOutcome.PHONE_USED -> R.string.admin_diag_return_home_outcome_phone_used
    ReturnHomeOutcome.ADMIN_OPEN -> R.string.admin_diag_return_home_outcome_admin_open
    ReturnHomeOutcome.ANOTHER_CALL -> R.string.admin_diag_return_home_outcome_another_call
    ReturnHomeOutcome.LOCKED -> R.string.admin_diag_return_home_outcome_locked
    ReturnHomeOutcome.EMERGENCY_CALLBACK -> R.string.admin_diag_return_home_outcome_emergency_callback
    ReturnHomeOutcome.NOT_POSSIBLE -> R.string.admin_diag_return_home_outcome_not_possible
    ReturnHomeOutcome.NOT_SHOWN -> R.string.admin_diag_return_home_outcome_not_shown
}

/** Whether the settings file reads: saved with its schema, only defaults, partly unusable, or unreadable. */
@Composable
private fun SettingsFileRow(file: SettingsFileStatus) {
    val headline = stringResource(R.string.admin_diag_settings)
    val modifier = Modifier.testTag("diagSettings")
    when {
        file.unreadable -> StatusRow(
            headline,
            Indicator.FAILED,
            stringResource(R.string.admin_diag_settings_unreadable),
            modifier,
        )
        file.problems.isNotEmpty() -> StatusRow(
            headline,
            Indicator.FAILED,
            stringResource(R.string.admin_diag_settings_problems, file.problems.joinToString(", ")),
            modifier,
        )
        file.version == 0L -> InfoRow(headline, stringResource(R.string.admin_diag_settings_defaults), modifier)
        else -> InfoRow(headline, stringResource(R.string.admin_diag_settings_stored, file.version), modifier)
    }
}

/** Last row of "Diagnostics": count and time of the newest event; opens the list. */
@Composable
private fun EventsRow(events: List<LoggedEvent>?, enabled: Boolean, onOpen: () -> Unit) {
    val latest = events?.lastOrNull()
    NavigationRow(
        headline = stringResource(R.string.admin_events),
        icon = Icons.AutoMirrored.Filled.List,
        enabled = enabled,
        onClick = onOpen,
        supporting = when {
            events == null -> stringResource(R.string.admin_events_unavailable)
            latest == null -> stringResource(R.string.admin_events_none)
            else -> pluralStringResource(
                R.plurals.admin_events_count,
                events.size,
                events.size,
                EventRing.formatWallLocalized(
                    latest.wallMillis,
                    ZoneId.systemDefault(),
                    textLocale(),
                    systemIs24Hour(),
                ),
            )
        },
        modifier = Modifier.testTag("eventsRow"),
    )
}

@Composable
private fun permissionLabel(permission: String): String = when (permission) {
    Restrictions.READ_CONTACTS -> stringResource(R.string.admin_perm_contacts)
    Restrictions.CALL_PHONE -> stringResource(R.string.admin_perm_call)
    Restrictions.POST_NOTIFICATIONS -> stringResource(R.string.admin_perm_notifications)
    Restrictions.READ_PHONE_STATE -> stringResource(R.string.admin_perm_phone_state)
    Restrictions.READ_CALL_LOG -> stringResource(R.string.admin_perm_call_log)
    else -> permission.substringAfterLast('.')
}

@Composable
private fun PermissionRow(label: String, name: String, granted: Boolean?) {
    val indicator = permissionIndicator(granted)
    val actual = when (granted) {
        true -> R.string.admin_perm_granted
        false -> R.string.admin_perm_missing
        null -> R.string.status_unknown
    }
    StatusRow(
        headline = label,
        indicator = indicator,
        detail = stringResource(
            R.string.admin_desired_actual,
            stringResource(R.string.admin_perm_granted),
            stringResource(actual),
        ) + " (" + name + ")",
        modifier = Modifier.testTag("permission:$name"),
    )
}

@Composable
private fun PinChangeText(result: PinChecker.ChangeResult) {
    val (text, ok) = when (result) {
        PinChecker.ChangeResult.Changed -> stringResource(R.string.admin_pin_changed) to true
        PinChecker.ChangeResult.NotStored -> stringResource(R.string.admin_pin_not_stored) to false
        // The flow checks the rules before saving; kept for completeness.
        is PinChecker.ChangeResult.Refused -> stringResource(problemText(result.problem)) to false
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (ok) GoodGreen else BadRed,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.testTag("pinChangeResult"),
    )
}

@Composable
private fun ReleaseOutcomeText(message: ReleaseMessage) {
    val result = message.result
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.testTag("releaseResult")) {
        val headline = when {
            result.released && result.failedSteps.isEmpty() -> R.string.admin_release_done
            result.released -> R.string.admin_release_done_with_failures
            message.alreadyGone -> R.string.admin_release_already_gone
            result.failedSteps.isEmpty() -> R.string.admin_release_failed_nodetail
            else -> R.string.admin_release_failed
        }
        val ok = result.released && result.failedSteps.isEmpty()
        Text(
            stringResource(headline),
            style = MaterialTheme.typography.bodyMedium,
            color = if (ok) GoodGreen else BadRed,
            fontWeight = FontWeight.Bold,
        )
        result.failedSteps.forEach {
            Text("• " + policyLabel(it), style = MaterialTheme.typography.bodyMedium, color = BadRed)
        }
    }
}

@Composable
private fun ReleaseConfirm(busy: Boolean, onConfirm: () -> Unit, onCancel: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(text = stringResource(R.string.admin_release), style = MaterialTheme.typography.headlineSmall)
        Text(text = stringResource(R.string.admin_release_confirm), style = MaterialTheme.typography.bodyLarge)
        if (busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.admin_wait), style = MaterialTheme.typography.bodyMedium)
        }
        Button(
            onClick = onConfirm,
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(containerColor = BadRed),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.admin_release_do))
        }
        OutlinedButton(onClick = onCancel, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.cancel))
        }
    }
}

/** The sections of the admin page that the jump links lead to, in page order. */
private enum class AdminSection(val label: Int, val tag: String) {
    DEVICE(R.string.admin_section_device, "device"),
    APPS(R.string.admin_section_apps, "apps"),
    VOLUME(R.string.admin_section_volume, "volume"),
    CONFIG(R.string.admin_section_config, "config"),
    DEVICE_VALUES(R.string.admin_section_device_values, "deviceValues"),
    UPDATES(R.string.admin_section_updates, "updates"),
    REPORTS(R.string.admin_section_reports, "reports"),
    DIAGNOSTICS(R.string.admin_section_diagnostics, "diagnostics"),
    RELEASE(R.string.admin_section_release, "release"),
}

/** An empty marker that records where its section starts in the scrolled column (for [JumpLinks]). */
@Composable
private fun SectionAnchor(section: AdminSection, tops: MutableMap<AdminSection, Int>) {
    Spacer(
        Modifier
            .onGloballyPositioned { tops[section] = it.positionInParent().y.toInt() }
            .testTag("section:${section.tag}"),
    )
}

/** A compact, wrapping row of links under the status card that scroll to the sections below. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JumpLinks(deviceOwner: Boolean, onJump: (AdminSection) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        Text(
            text = stringResource(R.string.admin_jump_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (section in AdminSection.entries) {
                if (section == AdminSection.RELEASE && !deviceOwner) continue
                val label = stringResource(section.label)
                AssistChip(
                    onClick = { onJump(section) },
                    label = { Text(label) },
                    // The words are the section headings below: only a description is exposed, so that a search
                    // for a heading by its text finds the heading alone.
                    modifier = Modifier
                        .testTag("jump:${section.tag}")
                        .clearAndSetSemantics {
                            contentDescription = label
                            role = Role.Button
                            onClick { onJump(section); true }
                        },
                )
            }
        }
    }
}
