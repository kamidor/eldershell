package dev.eldershell.app

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CallLog
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import dev.eldershell.app.admin.SystemAdminBackend
import dev.eldershell.app.admin.adminPinChecker
import dev.eldershell.app.apps.AppLabel
import dev.eldershell.app.apps.ManagedAppsStore
import dev.eldershell.app.apps.ResolvedAppButton
import dev.eldershell.app.apps.SystemManagedAppsBackend
import dev.eldershell.app.apps.openApp
import dev.eldershell.app.apps.resolveAppButtons
import dev.eldershell.app.apps.resolveHomeAppButton
import dev.eldershell.app.apps.resolveManagedApps
import dev.eldershell.app.call.Caller
import dev.eldershell.app.contacts.FavouriteOrderStore
import dev.eldershell.app.contacts.SystemContactsRepository
import dev.eldershell.app.guard.ReturnHomeSignals
import dev.eldershell.app.guard.VolumeGuardService
import dev.eldershell.app.markers.AppNotificationMarker
import dev.eldershell.app.markers.SystemCallLogSource
import dev.eldershell.app.policy.DeviceOwnerSignal
import dev.eldershell.app.policy.OldAppPolicyCleanup
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.policy.UninstallSweepWork
import dev.eldershell.app.policy.ownerGained
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.settings.SettingsApplied
import dev.eldershell.app.settings.SettingsDocuments
import dev.eldershell.app.settings.SettingsTransfer
import dev.eldershell.app.ui.AppRoot
import dev.eldershell.app.ui.SettingsTransferController
import dev.eldershell.app.ui.SettingsTransferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HomeActivity : ComponentActivity() {
    private var reloadKey by mutableIntStateOf(0)
    private var homeSignal by mutableIntStateOf(0)
    private var permissionsGranted by mutableStateOf(false)
    private val managedStore by lazy { ManagedAppsStore.from(this) }
    private val favouriteOrder by lazy { FavouriteOrderStore.from(this) }

    // The last known buttons of this process: a recreated activity shows them at once, and a refresh keeps them on
    // screen until its own result is there.
    private var homeAppButton by mutableStateOf(
        lastButtons?.home ?: ResolvedAppButton(AppLabel.Res(Config.HOME_APP_BUTTON.labelRes), null),
    )

    // The home app (package, stored name) the shown home button was resolved for; null while not known.
    private var homeChoiceShown: HomeChoice? = lastButtons?.choice
    private var appButtons by mutableStateOf(lastButtons?.apps ?: emptyList())

    // The running lookup of the app buttons; a newer one cancels it, so an older result never wins.
    private var appButtonsJob: Job? = null

    /** The check after a conversation was opened from the app button ([launchApp]); cancelled when the screen leaves. */
    private var conversationFallback: Job? = null

    private var callLogKey by mutableIntStateOf(0)
    private val callLog by lazy { SystemCallLogSource(this) }
    private val settingsStore by lazy { DeviceSettingsStore.get(this) }

    // The per-device settings; until the preload is done (never read from disk here) see DeviceSettings.NOT_LOADED.
    private var settings by mutableStateOf(DeviceSettings.NOT_LOADED)

    // Registered while the activity is started; resume reloads anyway, as HyperOS may freeze background observers.
    private var callLogObserver: ContentObserver? = null

    // True once a request came back denied without the option to ask again: only system settings can help.
    private var needsSettings = false

    // Last known Device Owner state, main thread only; null until known. See [checkDeviceOwnerGained].
    private var knownOwner: Boolean? = null

    // The owner-changed broadcast, while the activity is started.
    private var ownerReceiver: BroadcastReceiver? = null

    // Export / import through the system file picker; the outcome is shown in the admin area after the PIN (if asked).
    private var settingsTransfer by mutableStateOf<SettingsTransferState?>(null)

    // The picked document waits there, unopened, until the PIN was entered again (or the prompt is off); in memory
    // only.
    private val transfers by lazy {
        val context = applicationContext
        SettingsTransferController<Uri>(
            scope = lifecycleScope,
            io = Dispatchers.IO,
            run = { export, uri -> transfer(context, export, uri) },
            onState = { settingsTransfer = it },
            // Only the class: the message can name the document's Uri.
            onError = { Log.w("ElderShellAdmin", "settings transfer failed (${it.javaClass.simpleName})") },
        )
    }

    // A cancel returns null and changes nothing.
    private val exportRequest = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) transfers.picked(export = true, document = uri)
    }

    private val importRequest = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) transfers.picked(export = false, document = uri)
    }

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            needsSettings = essential.any { !isGranted(it) && !shouldShowRequestPermissionRationale(it) }
            refresh()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recordReturnHome(intent)
        // The app is light-only: keep the system bar icons dark even in system dark mode.
        val bars = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        // As Device Owner this grants the contacts and call permissions, so it must run before refresh() reads them.
        // Synchronous on purpose; about 12 ms on a cold start as Device Owner on the Android 15 emulator. The
        // uninstall sweep (a Binder call per installed package) follows off the main thread.
        try {
            val start = SystemClock.elapsedRealtime()
            val policy = PolicyApplier(this)
            // Unknown stays null: a failed check here must not make the next successful one look like a gain.
            knownOwner = policy.ownerState()
            policy.enforceCore()
            Log.i("ElderShellPolicy", "onCreate: enforceCore took ${SystemClock.elapsedRealtime() - start} ms")
            UninstallSweepWork.request(this, "activity")
            OldAppPolicyCleanup.request(this)
        } catch (t: Throwable) {
            // The launcher must come up whatever the policy code does.
            Log.w("ElderShellPolicy", "enforce in onCreate failed", t)
        }
        VolumeGuardService.start(this, "activity", inForeground = true)
        val peeked = settingsStore.peek()
        settings = peeked ?: DeviceSettings.NOT_LOADED
        // The admin area changes settings while this activity stays resumed.
        lifecycleScope.launch {
            settingsStore.flow.collect { loaded ->
                if (loaded != null && loaded != settings) {
                    val simChanged = loaded.hideSimContacts != settings.hideSimContacts
                    settings = loaded
                    followCallLogSetting()
                    // The contacts are read again with the SIM contacts shown or hidden.
                    if (simChanged) reloadKey++
                }
                // Another home app chosen, or the first load: the home button follows.
                if (loaded != null && HomeChoice.of(loaded) != homeChoiceShown) refreshAppButtons()
            }
        }
        // The policy that ran once the settings were loaded may only now have granted READ_CALL_LOG.
        lifecycleScope.launch {
            SettingsApplied.count.collect { n ->
                if (n > 0) {
                    followCallLogSetting()
                    callLogKey++
                }
            }
        }
        // The first start of the process: the home page's own app button (one PackageManager query, never throws) is
        // there with the first frame instead of greyed out until the lookup below is done. Settings not loaded yet:
        // the default (Signal), followed by the chosen app once they are (the collector above).
        if (lastButtons == null) {
            val known = peeked ?: DeviceSettings.DEFAULTS
            homeAppButton = resolveHomeAppButton(this, known)
            homeChoiceShown = peeked?.let(HomeChoice::of)
        }
        refresh()
        // SIM contacts stay hidden while the settings cannot be read (asked on the IO thread of every load).
        val appContext = applicationContext
        val repository = SystemContactsRepository(contentResolver) {
            dev.eldershell.app.settings.settingsForCaller(appContext)?.hideSimContacts ?: true
        }
        setContent {
            AppRoot(
                repository = repository,
                permissionsGranted = permissionsGranted,
                homeAppButton = homeAppButton,
                appButtons = appButtons,
                reloadKey = reloadKey,
                homeSignal = homeSignal,
                onRequestPermissions = ::requestPermissions,
                onPermissionLost = { permissionsGranted = false },
                onCall = {
                    ReturnHomeSignals.ownAction()
                    Caller.start(this, it)
                },
                onLaunchApp = { launchApp(it, homeButton = false) },
                onLaunchHomeApp = { launchApp(it, homeButton = true) },
                onOpenSystemApp = {
                    ReturnHomeSignals.ownAction()
                    try {
                        // An intent that only names a package (Play Store) is implicit and would need
                        // CATEGORY_DEFAULT on the target; the launch intent is explicit.
                        val target = it.`package`?.takeIf { _ -> it.component == null }
                        val intent = if (target == null) it else packageManager.getLaunchIntentForPackage(target)
                        if (intent == null) {
                            false
                        } else {
                            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            true
                        }
                    } catch (e: Exception) {
                        // ActivityNotFoundException, SecurityException: report it on the admin screen.
                        Log.w("ElderShell", "open system app ${intentTarget(it)} failed (${e.javaClass.simpleName})")
                        false
                    }
                },
                adminBackend = SystemAdminBackend(this),
                managedApps = SystemManagedAppsBackend(this),
                favouriteOrder = favouriteOrder,
                // The admin area is shown while the activity stays resumed, so onResume alone would not notice.
                onManagedAppsChanged = {
                    // Called from the "Manage apps" switch: never throws into it.
                    try {
                        refreshAppButtons()
                    } catch (t: Throwable) {
                        Log.w("ElderShell", "app buttons not refreshed (${t.javaClass.simpleName})")
                    }
                },
                onSettingsChanged = {
                    // The policy has followed the change by now (READ_CALL_LOG granted again): observe and reload.
                    followCallLogSetting()
                    callLogKey++
                },
                // Process-wide: recreating the activity must not reset the attempt throttle.
                pinChecker = adminPinChecker(this),
                callLog = callLog,
                callLogKey = callLogKey,
                appMarker = AppNotificationMarker,
                battery = androidx.compose.runtime.remember { dev.eldershell.app.power.SystemBatterySource(this) },
                contactPhotos = androidx.compose.runtime.remember {
                    dev.eldershell.app.contacts.SystemContactPhotoSource(contentResolver)
                },
                settings = settings,
                settingsTransfer = settingsTransfer,
                onTransferStart = { transfers.start() },
                onTransferDone = { transfers.drop() },
                onExportSettings = { pickDocument(export = true) },
                onImportSettings = { pickDocument(export = false) },
                onAdminAreaChanged = { ReturnHomeSignals.adminOpen = it },
                isEmergencyNumber = { Caller.isEmergency(this, it) },
            )
        }
    }

    /** Opens the picker; false if no app can handle it (the admin area says so). Never throws. */
    private fun pickDocument(export: Boolean): Boolean = try {
        // The picker is part of the admin area: no return to the home screen after a call while it is open.
        ReturnHomeSignals.pickerOpen = true
        ReturnHomeSignals.ownAction()
        if (export) {
            exportRequest.launch("eldershell-settings-" + java.time.LocalDate.now() + ".txt")
        } else {
            importRequest.launch(arrayOf("text/*", "application/octet-stream"))
        }
        true
    } catch (t: Throwable) {
        ReturnHomeSignals.pickerOpen = false
        Log.w("ElderShellAdmin", "file picker not started (${t.javaClass.simpleName})")
        false
    }

    /** Writes or reads a picked document; runs on the IO dispatcher of [transfers], after the PIN. */
    private fun transfer(context: Context, export: Boolean, uri: Uri): SettingsTransferState = if (export) {
        // Unreadable settings are not exported: a file of defaults would look like a backup and is none.
        val source = settingsStore.exportSource()
        if (source == null) {
            SettingsTransferState.ExportUnreadable
        } else {
            val text = SettingsTransfer.exportText(
                source.settings,
                SettingsDocuments.appVersion(),
                source.newerVersion,
                source.unknownKeys,
            )
            SettingsTransferState.Exported(
                ok = SettingsDocuments.write(context.contentResolver, uri, text),
                partial = source.newerVersion != null || source.unknownKeys.isNotEmpty(),
            )
        }
    } else {
        val bytes = SettingsDocuments.read(context.contentResolver, uri)
        when (val parsed = if (bytes == null) null else SettingsTransfer.parse(bytes)) {
            null -> SettingsTransferState.ImportUnreadable
            is SettingsTransfer.Parsed.Ok -> SettingsTransferState.ImportReady(parsed)
            is SettingsTransfer.Parsed.Refused -> SettingsTransferState.ImportRefused(parsed)
        }
    }

    /** The call log observer follows the missed-call setting: registered while it is on, removed when it is off. */
    private fun followCallLogSetting() {
        when {
            !settings.showMissedCalls -> stopObservingCallLog()
            // Registered only while started, like onResume does; onStop removes it.
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) -> observeCallLog()
        }
    }

    private fun stopObservingCallLog() {
        callLogObserver?.let {
            try {
                contentResolver.unregisterContentObserver(it)
            } catch (e: Exception) {
                Log.w("ElderShellMarker", "call log observer not unregistered (${e.javaClass.simpleName})")
            }
        }
        callLogObserver = null
    }

    /** Only with READ_CALL_LOG; called on every resume, since the permission can be granted while paused. */
    private fun observeCallLog() {
        if (callLogObserver != null || !settings.showMissedCalls || !callLog.granted()) return
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                callLogKey++
            }
        }
        try {
            contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
            callLogObserver = observer
        } catch (e: Exception) {
            Log.w("ElderShellMarker", "call log observer not registered (${e.javaClass.simpleName})")
        }
    }

    override fun onStart() {
        super.onStart()
        DeviceOwnerSignal.listener = { runOnUiThread { checkDeviceOwnerGained("admin receiver") } }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                checkDeviceOwnerGained("owner changed")
            }
        }
        try {
            // Exported: the system sends it.
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED),
                ContextCompat.RECEIVER_EXPORTED,
            )
            ownerReceiver = receiver
        } catch (e: Exception) {
            Log.w("ElderShellPolicy", "owner receiver not registered", e)
        }
    }

    override fun onStop() {
        // AppRoot closes the admin area on stop; its effect would only run with the next frame.
        ReturnHomeSignals.adminOpen = false
        DeviceOwnerSignal.listener = null
        ownerReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                Log.w("ElderShellPolicy", "owner receiver not unregistered", e)
            }
        }
        ownerReceiver = null
        stopObservingCallLog()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        ReturnHomeSignals.homeResumed = true
        ReturnHomeSignals.pickerOpen = false
        // Brings the guard back if its process was killed; a no-op while it runs.
        VolumeGuardService.start(this, "resume", inForeground = true)
        enforceAfterMaintenance()
        checkDeviceOwnerGained("resume")
        observeCallLog()
        refresh()
    }

    /**
     * The app became Device Owner while this activity was running (`dpm set-device-owner` after the app was already
     * the home screen): enforce now instead of at the guard's next tick (after forgetting what an earlier owner left,
     * see [PolicyApplier.startOwnerPeriod]), show the permissions it grants, move the
     * guard to the Device Owner's foreground service type, then the uninstall sweep and the clean-up of what an earlier
     * version did to other apps. Nothing happens while the state stays the same. The activity may have stopped
     * meanwhile: then it registers nothing (onStart does that).
     */
    private fun checkDeviceOwnerGained(reason: String) {
        val context = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val policy = PolicyApplier(context)
                // A failed check tells nothing: it neither counts as "no Device Owner" nor as a gain.
                val owner = policy.ownerState() ?: return@launch
                val gained =
                    withContext(Dispatchers.Main) { ownerGained(knownOwner, owner).also { knownOwner = owner } }
                if (!gained) return@launch
                Log.i("ElderShellPolicy", "Device Owner gained ($reason): enforcing now")
                // Forgets an earlier owner's state unless this owner period already started (AdminReceiver).
                policy.startOwnerPeriod("home screen: $reason")
                withContext(Dispatchers.Main) {
                    val started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    if (started) {
                        refresh()
                        observeCallLog()
                    }
                    VolumeGuardService.start(
                        context,
                        "device_owner",
                        inForeground = started,
                        force = true,
                        ignoreRunning = true,
                    )
                }
                UninstallSweepWork.request(context, "device owner gained")
                OldAppPolicyCleanup.request(context)
            } catch (t: Throwable) {
                Log.w("ElderShellPolicy", "enforce on Device Owner gained failed", t)
            }
        }
    }

    /**
     * A maintenance window that ran out while the guard was stopped or the phone slept must end when the home screen
     * comes back, not at the next tick. Off the main thread: it may wait for the policy lock.
     */
    private fun enforceAfterMaintenance() {
        val context = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val policy = PolicyApplier(context)
                if (policy.hasStoredMaintenanceWindow()) policy.enforceCore()
            } catch (t: Throwable) {
                Log.w("ElderShellPolicy", "enforce on resume failed", t)
            }
        }
    }

    override fun onPause() {
        conversationFallback?.cancel()
        ReturnHomeSignals.homeResumed = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        recordReturnHome(intent)
        homeSignal++
    }

    /**
     * The start after a call (see guard.ReturnHomeAfterCall) arrived with its token: that goes to the event log, with
     * `after_call_deferred` for a return deferred to the unlock. A HOME key press carries no token. Never throws.
     */
    private fun recordReturnHome(intent: Intent?) {
        try {
            val detail = ReturnHomeSignals.arrival(intent)
            if (detail != null) {
                Log.i("ElderShellGuard", "return home: arrived ($detail)")
                dev.eldershell.app.diag.Events.record(dev.eldershell.app.diag.EventKind.RETURNED_HOME, detail)
            }
        } catch (t: Throwable) {
            Log.w("ElderShellGuard", "return home: record failed", t)
        }
    }

    private val essential = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)

    // READ_CALL_LOG only feeds the missed-call markers and is asked for only while they are on; without it they are
    // off and nothing else changes. It is a restricted permission that the system may deny without asking, so it
    // never sends the button to the settings.
    private val requested: List<String>
        get() = if (settings.showMissedCalls) essential + Manifest.permission.READ_CALL_LOG else essential

    private fun isGranted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        try {
            if (needsSettings) {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                )
            } else {
                permissionRequest.launch(requested.toTypedArray())
            }
        } catch (e: Exception) {
            // No settings app or a refused launch: the button stays, nothing else happens.
            Log.w("ElderShell", "permission request not started (${e.javaClass.simpleName})")
        }
    }

    private fun refresh() {
        // The call permission is optional: without it the Caller falls back to the dialer.
        permissionsGranted = isGranted(Manifest.permission.READ_CONTACTS)
        if (essential.all(::isGranted)) needsSettings = false
        refreshAppButtons()
        reloadKey++
    }

    /**
     * A tap on an app button ([homeButton]: the home page's), opened as [openApp] decides. A conversation opened through
     * its notification that does not take the home screen out of front within
     * [Config.CONVERSATION_OPEN_FALLBACK_MILLIS] was dropped: then the app opens as from the Apps page.
     */
    private fun launchApp(intent: Intent, homeButton: Boolean) {
        conversationFallback?.cancel()
        ReturnHomeSignals.ownAction()
        try {
            val start = openApp(this, intent, homeButton)
            if (start != null) {
                startActivity(start)
            } else {
                conversationFallback = lifecycleScope.launch {
                    delay(Config.CONVERSATION_OPEN_FALLBACK_MILLIS)
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        Log.w("ElderShell", "conversation not opened: starting ${intentTarget(intent)}")
                        launchApp(intent, homeButton = false)
                    }
                }
            }
        } catch (e: ActivityNotFoundException) {
            refresh()
        } catch (e: Exception) {
            // SecurityException and the like: a launcher must not crash because an app misbehaves.
            Log.w("ElderShell", "start of ${intentTarget(intent)} failed (${e.javaClass.simpleName})")
        }
    }

    /**
     * The home page's app button and the Apps page (fixed entries first, then the managed apps in the order they were
     * added), looked up off the main thread: `PackageManager` queries, the apps' labels and the managed apps file.
     * What is shown stays until the result is there; a failing lookup gives a disabled button with its stored label
     * (see [resolveEach]), and anything else that fails keeps what is shown.
     */
    private fun refreshAppButtons() {
        appButtonsJob?.cancel()
        val context = applicationContext
        appButtonsJob = lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                try {
                    // Unreadable settings: the default app, as the policy assumes then.
                    val loaded = dev.eldershell.app.settings.settingsForCaller(context)
                    val known = loaded ?: DeviceSettings.DEFAULTS
                    ButtonSet(
                        home = resolveHomeAppButton(context, known),
                        apps = resolveAppButtons(context, Config.APP_BUTTONS) +
                            resolveManagedApps(context, managedStore.load()),
                        choice = loaded?.let(HomeChoice::of),
                    )
                } catch (t: Throwable) {
                    Log.w("ElderShell", "app buttons not resolved (${t.javaClass.simpleName})")
                    null
                }
            } ?: return@launch
            lastButtons = resolved
            homeAppButton = resolved.home
            homeChoiceShown = resolved.choice
            appButtons = resolved.apps
        }
    }

    /** The buttons as last resolved; [choice] the home app [home] is for, null if the settings were not known. */
    private class ButtonSet(val home: ResolvedAppButton, val apps: List<ResolvedAppButton>, val choice: HomeChoice?)

    /** What the home button depends on in the settings. */
    private data class HomeChoice(val pkg: String, val name: String) {
        companion object {
            fun of(settings: DeviceSettings) = HomeChoice(settings.homeAppPackage, settings.homeAppName)
        }
    }

    private companion object {
        // Process-wide, main thread only. Intents only, no context.
        var lastButtons: ButtonSet? = null
    }
}

/** Action and component (or package) of an app or settings start, for logcat: never its data Uri or extras. */
private fun intentTarget(intent: Intent): String =
    "${intent.action ?: "-"} ${intent.component?.flattenToShortString() ?: intent.`package` ?: "-"}"
