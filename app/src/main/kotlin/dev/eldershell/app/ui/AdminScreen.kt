package dev.eldershell.app.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.admin.TelegramTestOutcome
import dev.eldershell.app.admin.policyRows
import dev.eldershell.app.admin.statusEntries
import dev.eldershell.app.admin.statusSummary
import dev.eldershell.app.admin.telegramTestOutcome
import dev.eldershell.app.diag.ClearOutcome
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.policy.DeviceValue
import dev.eldershell.app.policy.ReleaseResult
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
