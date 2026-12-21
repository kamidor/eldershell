package dev.eldershell.app.admin

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.eldershell.app.BuildConfig
import dev.eldershell.app.Config
import dev.eldershell.app.apps.InstalledApp
import dev.eldershell.app.apps.ManagedAppsStore
import dev.eldershell.app.apps.launchableApps
import dev.eldershell.app.diag.ClearOutcome
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.Events
import dev.eldershell.app.diag.LoggedEvent
import dev.eldershell.app.guard.CallVolumeDecision
import dev.eldershell.app.guard.CallVolumeGuard
import dev.eldershell.app.guard.CallVolumeRecord
import dev.eldershell.app.guard.GuardStatus
import dev.eldershell.app.guard.ReturnHomeAvailability
import dev.eldershell.app.guard.ReturnHomeSignals
import dev.eldershell.app.guard.ReturnHomeTracker
import dev.eldershell.app.guard.VolumeDecision
import dev.eldershell.app.guard.VolumeGuardService
import dev.eldershell.app.guard.callVolumeRecord
import dev.eldershell.app.guard.guardStatus
import dev.eldershell.app.markers.SignalNotificationListener
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.net.TransportPolicy
import dev.eldershell.app.policy.DeviceOwnerRelease
import dev.eldershell.app.policy.DeviceValueStatus
import dev.eldershell.app.policy.EscapeAutoEndRecord
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.policy.PolicyResult
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.policy.SystemBootClock
import dev.eldershell.app.policy.isPackagePresent
import dev.eldershell.app.report.NetworkSendSession
import dev.eldershell.app.report.Report
import dev.eldershell.app.report.ReportDocument
import dev.eldershell.app.report.ReportNotice
import dev.eldershell.app.report.ReportStatus
import dev.eldershell.app.report.ReportWork
import dev.eldershell.app.report.SendResult
import dev.eldershell.app.report.reason
import dev.eldershell.app.report.telegram.CredentialsStatus
import dev.eldershell.app.report.telegram.TelegramCredentials
import dev.eldershell.app.report.telegram.TelegramTarget
import dev.eldershell.app.report.telegram.TelegramWiring
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.settings.SettingsCodec
import dev.eldershell.app.update.EscapeFollowUp
import dev.eldershell.app.update.UpdateOutcome
import dev.eldershell.app.update.UpdateStatus
import dev.eldershell.app.update.UpdateWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.util.Locale

data class AdminSnapshot(
    /** Also true when the owner check failed ([deviceOwnerUnknown]): then every policy item reads as FAILED. */
    val deviceOwner: Boolean,
    val policy: List<PolicyResult>,
    val guard: GuardStatus?,
    val maintenanceRemainingMillis: Long,
    val escaped: Boolean,
    /** Packages named by policy items (`uninstall_blocked:<pkg>`, `user_control_disabled:<pkg>`) that are not installed. */
    val missingPackages: Set<String> = emptySet(),
    /** Current and configured minimum ring and notification volume; null if unreadable. */
    val volumes: VolumeStatus? = null,
    /** Number of apps the caregiver put on the Apps page; null if unreadable. */
    val managedAppsCount: Int? = null,
    val diagnostics: Diagnostics? = null,
    /**
     * Notification access of the app button marker's listener; null if unknown or if the marker is off
     * (then it is not wanted and no drift).
     */
    val notificationListenerAccess: Boolean? = null,
    /** The local event log, oldest first; null if it is unavailable. */
    val events: List<LoggedEvent>? = emptyList(),
    /** Call volume guard; null if unreadable. */
    val callVolume: CallVolumeStatus? = null,
    /** The per-device settings as loaded (defaults if they cannot be read). */
    val settings: DeviceSettings = DeviceSettings.DEFAULTS,
    /** How the settings file reads: schema version, unusable keys, or unreadable. */
    val settingsFile: SettingsFileStatus = SettingsFileStatus(),
    /** Whether the home screen after a call can work right now; null if unreadable. */
    val returnHome: ReturnHomeAvailability? = null,
    /** Minutes since the call whose return waits for the next unlock ended; null if none waits. */
    val returnHomeDeferredMinutes: Long? = null,
    /** What the last ended call led to (technical id, see ReturnHomeSignals.lastOutcome); null if none since start. */
    val returnHomeLastOutcome: String? = null,
    /** The guard's screen receiver is registered; without it nothing is deferred to the next unlock. */
    val returnHomeScreenReceiver: Boolean = true,
    /** Where updates come from (`owner/repo`, with the test server of a debug build); null: none in this build. */
    val updateSource: String? = null,
    /** The self-update's stored state; null if unreadable. */
    val update: UpdateStatus? = null,
    /**
     * "Only over Wi-Fi" holds the app's network traffic (the self-update) back on the network the phone uses now (no
     * unmetered network, or none at all; see `net.NetworkUse`).
     */
    val updateWaitsForWifi: Boolean = false,
    /** The active network, without anything that names it: what the admin area says about the wait. */
    val networkState: NetworkState = NetworkState.UNMETERED,
    /** The last automatic end of the crash-loop escape; null if there was none. */
    val escapeAutoEnd: EscapeAutoEndRecord? = null,
    /**
     * The device values (docs/administration.md, "Device values"), one per value in display order; empty if unreadable.
     */
    val deviceValues: List<DeviceValueStatus> = emptyList(),
    /** The owner check failed: neither "Device Owner" nor "no Device Owner" is known. */
    val deviceOwnerUnknown: Boolean = false,
    /** The Telegram report target: credentials masked, never the raw values (see [TelegramView]). */
    val telegram: TelegramView = TelegramView(),
)

/**
 * [unreadable]: the file could not be read, so restrictions, user control and further uninstall blocks are left as
 * they are (a deviation); [version] the stored schema version (0: nothing stored, all defaults); [problems] keys
 * whose stored value was unusable and replaced by its default or clamped.
 */
data class SettingsFileStatus(
    val unreadable: Boolean = false,
    val version: Long = 0,
    val problems: List<String> = emptyList(),
    /** Stored keys this version does not know (left by a newer version); an export cannot carry them. */
    val unknownKeys: List<String> = emptyList(),
) {
    /** The stored schema if a newer app version wrote the file, else null. */
    val newerVersion: Long? get() = version.takeIf { it > SettingsCodec.SCHEMA_VERSION }
}

/**
 * `STREAM_VOICE_CALL` on the output device in use now, its target and floor indices from the settings, and the guard's
 * record. Outside a call the volume is the one the next call would start with on that device.
 */
data class CallVolumeStatus(
    val enabled: Boolean,
    val volume: Int,
    val max: Int,
    val target: Int,
    val floor: Int,
    /** Mode IN_CALL or IN_COMMUNICATION as the guard last saw it. */
    val inCall: Boolean,
    /** Corrections did not hold and stopped for the running call. */
    val gaveUp: Boolean,
    val record: CallVolumeRecord.Snapshot,
)

/** Stream volumes as `AudioManager` indices; [ringMinimum] / [notificationMinimum] follow from the settings. */
data class VolumeStatus(
    val ring: Int,
    val ringMax: Int,
    val ringMinimum: Int,
    val notification: Int,
    val notificationMax: Int,
    val notificationMinimum: Int,
)

/** Read-only facts for the "Diagnostics" section. */
data class Diagnostics(
    /** Runtime permission name to granted, in display order. */
    val permissions: List<Pair<String, Boolean>>,
    val versionName: String,
    val versionCode: Long,
    val debuggable: Boolean,
    val testOnly: Boolean,
    val androidRelease: String,
    val sdkInt: Int,
    /** Short git hash the APK was built from, `-dirty` with uncommitted changes, or "unknown". */
    val commit: String = "unknown",
)

/**
 * What the admin screen needs from policy and guard, so that tests can inject a fake. Everything except
 * [stopGuard] / [startGuard] blocks (process-wide lock, Binder calls, [restartGuard] waits): call it off the main thread.
 */
interface AdminBackend {
    fun snapshot(): AdminSnapshot

    /** The "Maintenance mode" switch turned on. False if no window started (e.g. it could not be stored). */
    fun startMaintenance(): Boolean

    /** The "Maintenance mode" switch turned off: ends maintenance mode only. False if the end could not be stored. */
    fun endMaintenance(): Boolean

    /**
     * "Turn restrictions back on": ends the crash-loop escape (and maintenance mode). False if the end could not be
     * stored; then nothing changed.
     */
    fun endEscape(): Boolean
    fun release(): ReleaseResult

    /** Stop, wait until the service is gone, start. Never leaves the guard stopped; blocks up to a few seconds. */
    fun restartGuard()

    /** Empties the local event log and its archive; see [ClearOutcome] for what a failure left. */
    fun clearEvents(): ClearOutcome = ClearOutcome.CLEARED

    /**
     * Status and event archive as a report (see `ReportBuilder`); null if it cannot be built. Blocks (file IO, a
     * snapshot).
     */
    fun eventReport(): Report? = null

    /**
     * Applies [change] to the per-device settings (sanitised, see `SettingsCodec.sanitize`) and enforces the result.
     * False if the change could not be stored; then nothing changed.
     */
    fun updateSettings(change: (DeviceSettings) -> DeviceSettings): Boolean = false

    /** The apps that can be put on the home page (launcher entry, not this app), by name; null if not readable. */
    fun homeAppChoices(): List<InstalledApp>? = emptyList()

    /**
     * Replaces the settings with [settings] from an import file: one write (recorded as `import`), then one enforce.
     * Only if the settings are still [expected], the state the confirmation showed its changes against; otherwise
     * nothing is written ([DeviceSettingsStore.ReplaceResult.CHANGED_MEANWHILE]). FAILED: nothing changed.
     */
    fun importSettings(expected: DeviceSettings, settings: DeviceSettings): DeviceSettingsStore.ReplaceResult =
        DeviceSettingsStore.ReplaceResult.FAILED

    /**
     * Asks the update source now (blocks up to the download of the list). [meteredAllowed]: the admin confirmed that
     * this one check may use a metered network (mobile data) although "Only over Wi-Fi" is on.
     */
    fun checkUpdates(meteredAllowed: Boolean): UpdateOutcome = UpdateOutcome(UpdateOutcome.Kind.OFF)

    /**
     * Installs [versionCode], the version the confirmation named, now: without the night window and screen
     * conditions, never during or right after a call. On success the app is replaced and restarts. [meteredAllowed]:
     * the admin confirmed that this one run may use a metered network (mobile data) although "Only over Wi-Fi" is on.
     */
    fun updateNow(versionCode: Long, meteredAllowed: Boolean): UpdateOutcome = UpdateOutcome(UpdateOutcome.Kind.OFF)

    /**
     * Stores the Telegram bot token and chat id after the format check ([TelegramCredentials.of]) and tells the
     * automatic report. False if they are not valid or could not be stored; then nothing changed. Blocks (file IO).
     */
    fun saveTelegramCredentials(token: String, chatId: String): Boolean = false

    /**
     * Removes the Telegram credentials and their identity in one write and tells the automatic report. False if that
     * failed; then nothing changed and the report is not told. Blocks (file IO).
     */
    fun clearTelegramCredentials(): Boolean = false

    /**
     * Sends a short test message to the Telegram chat now, as a person at the phone ([NetworkSendSession.manual]);
     * [meteredAllowed]: the admin confirmed mobile data for this one send although "Only over Wi-Fi" is on. On
     * [SendResult.Ok] a setup stop and the back-off of those credentials are lifted. Main-safe; cancelling the
     * coroutine breaks the send off. Never throws apart from cancellation.
     */
    suspend fun sendTelegramTest(meteredAllowed: Boolean): SendResult =
        SendResult.SetupNeeded(TelegramTarget.NOT_CONFIGURED)
}

class SystemAdminBackend(context: Context) : AdminBackend {
    private val context = context.applicationContext ?: context
    private val applier = PolicyApplier(this.context)

    private val settingsStore = DeviceSettingsStore.get(this.context)

    override fun snapshot(): AdminSnapshot {
        val decoded = settingsStore.decoded()
        val settings = decoded.settings
        val fileStatus = SettingsFileStatus(
            unreadable = settingsStore.isUnreadable(),
            version = decoded.version,
            problems = decoded.problems,
            unknownKeys = settingsStore.exportSource()?.unknownKeys.orEmpty(),
        )
        // One owner check for the rows and the flags, so they cannot disagree.
        val owner = applier.ownerState()
        val (deviceOwner, ownerUnknown) = ownerFlags(owner)
        val policy = applier.status(owner)
        val network = UpdateWork.networkView(context)
        return AdminSnapshot(
            deviceOwner = deviceOwner,
            deviceOwnerUnknown = ownerUnknown,
            policy = policy,
            missingPackages = missingPackages(policy),
            guard = try {
                guardStatus(context)
            } catch (e: Exception) {
                Log.w(TAG, "guardStatus failed", e)
                null
            },
            maintenanceRemainingMillis = applier.maintenanceRemainingMillis(),
            escaped = applier.isEscaped(),
            escapeAutoEnd = applier.escapeAutoEnd(),
            volumes = volumes(settings),
            managedAppsCount = try {
                ManagedAppsStore.from(context).load().size
            } catch (e: Exception) {
                Log.w(TAG, "managed apps unreadable (${e.javaClass.simpleName})")
                null
            },
            diagnostics = diagnostics(settings),
            notificationListenerAccess = notificationListenerAccess(settings),
            events = Events.log()?.events(),
            callVolume = callVolume(settings),
            settings = settings,
            settingsFile = fileStatus,
            returnHome = returnHomeAvailability(settings, owner, fileStatus.unreadable),
            returnHomeDeferredMinutes = ReturnHomeTracker.deferredMinutes(
                ReturnHomeSignals.deferredEndedAt,
                SystemClock.elapsedRealtime(),
            ),
            returnHomeLastOutcome = ReturnHomeSignals.lastOutcome,
            returnHomeScreenReceiver = ReturnHomeSignals.screenReceiverRegistered,
            updateSource = UpdateWork.endpoint(context)?.let {
                if (it.base == TransportPolicy.API_BASE) it.repository else "${it.repository} (${it.base})"
            },
            // The same owner check as the rows above: an unknown one is not "no Device Owner" here either.
            update = UpdateWork.status(context)?.copy(deviceOwner = owner),
            updateWaitsForWifi = network.problem != null,
            networkState = network.state,
            deviceValues = applier.deviceValues(),
            telegram = telegramView(),
        )
    }

    /**
     * The credentials (masked) with their identity in one read, and the automatic report's state. Also read on the
     * report's workers (the report's status comes from [snapshot]); takes only the stores' own locks. Never throws.
     */
    private fun telegramView(): TelegramView {
        val read = try {
            TelegramWiring.credentials(context).loadWithIdentity()
        } catch (t: Throwable) {
            null
        }
        val credentials = read?.let {
            try {
                CredentialsStatus.of(it.stored)
            } catch (t: Throwable) {
                null
            }
        } ?: CredentialsStatus.Unreadable
        return TelegramView(credentials, read?.identity, ReportWork.stateForAdmin(context))
    }

    private fun returnHomeAvailability(
        settings: DeviceSettings,
        owner: Boolean?,
        settingsUnreadable: Boolean,
    ): ReturnHomeAvailability? = try {
        returnHomeAvailabilityOf(
            settingsUnreadable = settingsUnreadable,
            enabled = settings.returnHomeAfterCall,
            owner = owner,
            guardRunning = VolumeGuardService.running,
            modeListener = ReturnHomeSignals.modeListenerRegistered,
            phoneState =
            context.checkSelfPermission(Restrictions.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED,
        )
    } catch (e: Exception) {
        Log.w(TAG, "return home availability unreadable", e)
        null
    }

    private fun callVolume(settings: DeviceSettings): CallVolumeStatus? = try {
        val am = context.getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_VOICE_CALL
        val min = am.getStreamMinVolume(stream)
        val max = am.getStreamMaxVolume(stream)
        CallVolumeStatus(
            enabled = settings.protectCallVolume,
            volume = am.getStreamVolume(stream),
            max = max,
            target = CallVolumeDecision.targetIndex(
                settings.callVolumeTargetPercent,
                settings.callVolumeFloorPercent,
                min,
                max,
            ),
            floor = CallVolumeDecision.indexFor(settings.callVolumeFloorPercent, min, max),
            inCall = CallVolumeGuard.inCall,
            gaveUp = CallVolumeGuard.gaveUpThisCall,
            record = callVolumeRecord(context).snapshot(),
        )
    } catch (e: Exception) {
        Log.w(TAG, "call volume unreadable", e)
        null
    }

    private fun notificationListenerAccess(settings: DeviceSettings): Boolean? {
        if (!settings.showSignalMarker) return null
        return try {
            context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(SignalNotificationListener.component(context))
        } catch (e: Exception) {
            Log.w(TAG, "notification listener access unreadable", e)
            null
        }
    }

    private fun volumes(settings: DeviceSettings): VolumeStatus? = try {
        val am = context.getSystemService(AudioManager::class.java)
        val ringMax = am.getStreamMaxVolume(AudioManager.STREAM_RING)
        val notificationMax = am.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION)
        VolumeStatus(
            ring = am.getStreamVolume(AudioManager.STREAM_RING),
            ringMax = ringMax,
            ringMinimum = VolumeDecision.minimumIndex(settings.minRingPercent, ringMax),
            notification = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION),
            notificationMax = notificationMax,
            notificationMinimum = VolumeDecision.minimumIndex(settings.minNotificationPercent, notificationMax),
        )
    } catch (e: Exception) {
        Log.w(TAG, "volumes unreadable", e)
        null
    }

    private fun diagnostics(settings: DeviceSettings): Diagnostics? = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val flags = context.applicationInfo.flags
        Diagnostics(
            permissions = Restrictions.selfGrantedPermissions(Build.VERSION.SDK_INT, settings.showMissedCalls).map {
                it to (context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED)
            },
            versionName = info.versionName ?: "?",
            versionCode = info.longVersionCode,
            debuggable = flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
            testOnly = flags and ApplicationInfo.FLAG_TEST_ONLY != 0,
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            commit = BuildConfig.GIT_COMMIT,
        )
    } catch (e: Exception) {
        Log.w(TAG, "diagnostics unreadable", e)
        null
    }

    private fun missingPackages(policy: List<PolicyResult>): Set<String> {
        val packages = policy.mapNotNull { packageOfPolicy(it.id) }.toSet()
        return packages.filterNot { pkg ->
            try {
                // A hidden app is present: getPackageInfo(pkg, 0) would call it missing.
                isPackagePresent(context.packageManager, pkg)
            } catch (e: Exception) {
                // Unknown is not "missing": the row keeps the state the applier reported.
                Log.w(TAG, "getPackageInfo($pkg) failed", e)
                true
            }
        }.toSet()
    }

    override fun startMaintenance() = startMaintenance(null)

    /** [durationMillis] null is the configured duration; shorter ones are for the debug hook. */
    fun startMaintenance(durationMillis: Long?): Boolean {
        val started = applier.startMaintenance(durationMillis)
        val remaining = applier.maintenanceRemainingMillis()
        if (started && remaining > 0) Events.record(EventKind.MAINTENANCE_STARTED, "${ceilMinutes(remaining)} min")
        return started
    }

    /** Never ends a crash-loop escape (see [PolicyApplier.endMaintenance]); recorded only if it was stored. */
    override fun endMaintenance(): Boolean {
        val maintenance = applier.maintenanceRemainingMillis() > 0
        val ended = applier.endMaintenance()
        if (ended && maintenance) Events.record(EventKind.MAINTENANCE_ENDED, "by admin")
        return ended
    }

    /** Ends the escape and maintenance mode (see [PolicyApplier.endEscape]); each recorded only if it was stored. */
    override fun endEscape(): Boolean {
        val maintenance = applier.maintenanceRemainingMillis() > 0
        val escaped = applier.isEscaped()
        val ended = applier.endEscape()
        EscapeFollowUp.afterManualEnd(applier.isEscaped(), UpdateWork.followUpEffects(context))
        if (ended && maintenance) Events.record(EventKind.MAINTENANCE_ENDED, "by admin")
        if (ended && escaped) Events.record(EventKind.ESCAPE_ENDED, "by admin")
        return ended
    }

    // The release signal from the first slow step on (the owner lookup, the synchronous event): the escape's automatic
    // end must not re-apply the restrictions meanwhile.
    override fun release(): ReleaseResult = DeviceOwnerRelease.during { releaseNow() }

    private fun releaseNow(): ReleaseResult {
        Events.record(EventKind.RELEASE_ATTEMPT, "deviceOwner=${applier.isDeviceOwner()}", sync = true)
        val result = applier.releaseDeviceOwner()
        EscapeFollowUp.afterRelease(result.released, UpdateWork.followUpEffects(context))
        val outcome = when {
            result.released && result.failedSteps.isEmpty() -> "released"
            result.released -> "released, failed: " + result.failedSteps.joinToString { it.id }
            result.failedSteps.isEmpty() -> "not released (not Device Owner)"
            else -> "not released, failed: " + result.failedSteps.joinToString { it.id }
        }
        Events.record(EventKind.RELEASE_RESULT, outcome, sync = true)
        return result
    }

    override fun clearEvents() = Events.clear()

    override fun eventReport(): Report? = try {
        eventDocument()?.report
    } catch (e: Exception) {
        Log.w(TAG, "event report failed", e)
        null
    }

    /**
     * The phone's state for the report, as the share and the automatic report print it. Blocks (a snapshot, Binder
     * calls): background threads only. Throws if the snapshot fails.
     */
    fun reportStatus(): ReportStatus {
        val snap = snapshot()
        val now = System.currentTimeMillis()
        return ReportStatus(
            createdWallMillis = now,
            appVersion = Events.buildVersion(),
            guardRunning = snap.guard?.running,
            batteryPercent = try {
                context.getSystemService(BatteryManager::class.java)
                    .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
            } catch (e: Exception) {
                null
            },
            deviations = statusSummary(statusEntries(snap)).drifting.map {
                "${it.area.name.lowercase(Locale.ROOT)}:${it.key}"
            },
            bootCount = SystemBootClock(context).bootCount(),
            bootWallMillis = now - SystemClock.elapsedRealtime(),
            deviationsComplete = deviationInputsRead(snap),
        )
    }

    /**
     * Status and event archive as a report with the log mark it covers (the share's [eventReport] and the automatic
     * report build it the same way); null if it cannot be built. Blocks: background threads only.
     */
    fun eventDocument(): ReportDocument? = try {
        val status = reportStatus()
        val archive = Events.archive()
        // Without the archive the 50 entries of the log stand in.
        val log = if (archive == null) Events.log()?.events() else null
        ReportDocument.build(status, archive, log, ZoneId.systemDefault())
    } catch (e: Exception) {
        Log.w(TAG, "event report failed", e)
        null
    }

    override fun restartGuard() = VolumeGuardService.restart(context, "admin")

    override fun updateSettings(change: (DeviceSettings) -> DeviceSettings): Boolean =
        updateSettings("admin", change) != null

    override fun homeAppChoices(): List<InstalledApp>? = try {
        launchableApps(context)
    } catch (t: Throwable) {
        Log.w(TAG, "home app choices not read (${t.javaClass.simpleName})")
        null
    }

    /**
     * Every writer of the per-device settings except an import ([importSettings]) goes through here, the admin area
     * and the debug hook alike: the store under [source] (event log), then the same follow-up. Returns the policy
     * items enforce could not apply, or null if nothing was stored (then nothing follows).
     */
    fun updateSettings(source: String, change: (DeviceSettings) -> DeviceSettings): Set<String>? {
        if (!settingsStore.update(source, change)) return null
        return follow()
    }

    override fun checkUpdates(meteredAllowed: Boolean): UpdateOutcome = UpdateWork.checkNow(context, meteredAllowed)

    override fun updateNow(versionCode: Long, meteredAllowed: Boolean): UpdateOutcome =
        UpdateWork.updateNow(context, versionCode, meteredAllowed)

    override fun importSettings(expected: DeviceSettings, settings: DeviceSettings): DeviceSettingsStore.ReplaceResult {
        val result = settingsStore.replace("import", expected, settings)
        if (result == DeviceSettingsStore.ReplaceResult.DONE) follow()
        return result
    }

    /** What follows every stored change of the settings; returns the policy items enforce could not apply. */
    private fun follow(): Set<String> {
        // The policy follows at once (restrictions, grants, uninstall blocks); the home screen collects the store's
        // flow; the guard checks again now instead of at its next trigger, the marker listener re-reads (package too).
        val failed = applier.enforce()
        if (failed.isNotEmpty()) Log.w(TAG, "settings changed, enforce failed: $failed")
        VolumeGuardService.start(context, "settings", inForeground = true, ignoreRunning = true)
        SignalNotificationListener.refresh()
        // The hourly update job follows the channel (off: cancelled) and "Only over Wi-Fi" (its network requirement).
        UpdateWork.sync(context)
        // The automatic report follows the switch (off: both report jobs cancelled) and "Only over Wi-Fi".
        ReportWork.settingsChanged(context)
        return failed
    }

    override fun saveTelegramCredentials(token: String, chatId: String): Boolean {
        val credentials = TelegramCredentials.of(token, chatId) ?: return false
        val saved = try {
            TelegramWiring.credentials(context).save(credentials)
        } catch (t: Throwable) {
            false
        }
        // Also after a failed write: the report looks again and finds what is stored.
        ReportWork.credentialsChanged(context)
        return saved
    }

    override fun clearTelegramCredentials(): Boolean {
        val cleared = try {
            TelegramWiring.credentials(context).clear()
        } catch (t: Throwable) {
            false
        }
        // A failed removal changed nothing (one write): nothing for the report to look at.
        if (cleared) ReportWork.credentialsChanged(context)
        return cleared
    }

    override suspend fun sendTelegramTest(meteredAllowed: Boolean): SendResult {
        val target = try {
            TelegramWiring.target(context)
        } catch (t: Throwable) {
            return SendResult.RetryLater(TelegramTarget.FAILED)
        }
        val notice = ReportNotice(ReportNotice.Kind.TEST, TEST_MESSAGE)
        val attempt = withTimeoutOrNull(Config.TELEGRAM_TEST_TIMEOUT_MILLIS) {
            target.sendNoticeTracked(notice, NetworkSendSession.manual(meteredAllowed = meteredAllowed))
        } ?: return SendResult.RetryLater(TEST_TIMEOUT)
        if (attempt.result == SendResult.Ok) {
            // Waits (briefly, off the main thread) until a stop is lifted: the snapshot read next shows it already.
            withContext(Dispatchers.IO) {
                ReportWork.manualSendSucceeded(context, attempt.identity, Config.TELEGRAM_TEST_APPLY_WAIT_MILLIS)
            }
        }
        Log.i(TAG, "telegram test: ${attempt.result.reason}")
        return attempt.result
    }

    private companion object {
        const val TAG = "ElderShellAdmin"

        /** The test message: fixed, technical like the automatic report's texts. */
        const val TEST_MESSAGE = "ElderShell test message: Telegram reports from this phone reach this chat."

        /** Reason id of a test send that did not end within [Config.TELEGRAM_TEST_TIMEOUT_MILLIS]. */
        const val TEST_TIMEOUT = "timeout"
    }
}
