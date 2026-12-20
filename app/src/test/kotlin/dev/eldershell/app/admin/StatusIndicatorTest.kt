package dev.eldershell.app.admin

import dev.eldershell.app.guard.CallVolumeRecord
import dev.eldershell.app.guard.GuardRecord
import dev.eldershell.app.guard.GuardStatus
import dev.eldershell.app.guard.ReturnHomeAvailability
import dev.eldershell.app.policy.DeviceValue
import dev.eldershell.app.policy.DeviceValueState
import dev.eldershell.app.policy.DeviceValueStatus
import dev.eldershell.app.policy.EscapeAutoEndRecord
import dev.eldershell.app.policy.PolicyResult
import dev.eldershell.app.policy.PolicyResult.State
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.update.UpdateChannel
import dev.eldershell.app.update.UpdateStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusIndicatorTest {
    private fun policy(state: State, maintenance: Boolean = false, missing: Boolean = false, owner: Boolean = true) =
        policyIndicator(state, pausedByMaintenance = maintenance, packageMissing = missing, deviceOwner = owner)

    @Test
    fun notManagedComesRightAfterNoDeviceOwner() {
        assertEquals(
            Indicator.NOT_MANAGED,
            policyIndicator(State.INACTIVE, false, false, deviceOwner = true, managed = false),
        )
        assertEquals(
            Indicator.NOT_MANAGED,
            policyIndicator(State.INACTIVE, true, true, deviceOwner = true, managed = false),
        )
        // A lift that did not work (still active, or unreadable) is a deviation, also in
        // maintenance mode and for a missing package.
        for (state in listOf(State.ACTIVE, State.FAILED)) {
            assertEquals(Indicator.DRIFT, policyIndicator(state, false, false, deviceOwner = true, managed = false))
            assertEquals(Indicator.DRIFT, policyIndicator(state, true, true, deviceOwner = true, managed = false))
        }
        assertEquals(
            Indicator.NO_DEVICE_OWNER,
            policyIndicator(State.INACTIVE, false, false, deviceOwner = false, managed = false),
        )
        assertEquals(
            Indicator.NO_DEVICE_OWNER,
            policyIndicator(State.NOT_DEVICE_OWNER, false, false, deviceOwner = true, managed = false),
        )
    }

    @Test
    fun notManagedIsNoDeviation() {
        val snap = AdminSnapshot(
            deviceOwner = true,
            policy = listOf(
                PolicyResult("restriction:no_add_user", 0, State.INACTIVE, managed = false),
                PolicyResult("restriction:no_safe_boot", 0, State.ACTIVE),
            ),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
        )
        assertEquals(listOf(Indicator.NOT_MANAGED, Indicator.OK), policyRows(snap).map { it.second })
        assertEquals(0, statusSummary(statusEntries(snap)).driftCount)
        // Managed again but not set yet: a deviation as before.
        val managedAgain = snap.copy(policy = listOf(PolicyResult("restriction:no_add_user", 0, State.INACTIVE)))
        assertEquals(1, statusSummary(statusEntries(managedAgain)).driftCount)
    }

    @Test
    fun unreadableSettingsAreADeviationOfTheirOwn() {
        val snap = AdminSnapshot(
            deviceOwner = true,
            policy = listOf(PolicyResult("restriction:no_safe_boot", 0, State.ACTIVE)),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
        )
        assertEquals(0, statusSummary(statusEntries(snap)).driftCount)
        val unreadable = snap.copy(settingsFile = SettingsFileStatus(unreadable = true))
        assertEquals(
            listOf(StatusEntry(StatusArea.SETTINGS, SETTINGS_UNREADABLE, Indicator.DRIFT)),
            statusSummary(statusEntries(unreadable)).drifting,
        )
        // Unusable single values (replaced by their default): the red diagnostics row counts too, once.
        val partly = snap.copy(
            settingsFile = SettingsFileStatus(version = 1, problems = listOf("min_ring_volume_percent", "x")),
        )
        assertEquals(
            listOf(StatusEntry(StatusArea.SETTINGS, SETTINGS_PROBLEMS, Indicator.DRIFT)),
            statusSummary(statusEntries(partly)).drifting,
        )
    }

    @Test
    fun anUnmanagedRestrictionThatStaysActiveIsADeviation() {
        val snap = AdminSnapshot(
            deviceOwner = true,
            policy = listOf(PolicyResult("restriction:no_config_wifi", 0, State.ACTIVE, managed = false)),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
        )
        assertEquals(listOf(Indicator.DRIFT), policyRows(snap).map { it.second })
        assertEquals(1, statusSummary(statusEntries(snap)).driftCount)
    }

    @Test
    fun anUnreadableOwnerCheckCountsEveryItem() {
        // The snapshot reports an unknown owner as owner, its items as FAILED.
        val (owner, unknown) = ownerFlags(null)
        assertEquals(false to false, ownerFlags(false))
        assertEquals(true to false, ownerFlags(true))
        val snap = AdminSnapshot(
            deviceOwner = owner,
            deviceOwnerUnknown = unknown,
            policy = listOf(
                PolicyResult("restriction:no_safe_boot", 0, State.FAILED),
                PolicyResult("home", 0, State.FAILED),
            ),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
        )
        assertEquals(2, statusSummary(statusEntries(snap)).driftCount)
    }

    private fun ownerSnap(
        owner: Boolean?,
        maintenance: Long = 0,
        escaped: Boolean = false,
        autoEnd: EscapeAutoEndRecord? = null,
        values: List<DeviceValueStatus> = emptyList(),
    ): AdminSnapshot {
        val (deviceOwner, unknown) = ownerFlags(owner)
        return AdminSnapshot(
            deviceOwner = deviceOwner,
            deviceOwnerUnknown = unknown,
            policy = emptyList(),
            guard = null,
            maintenanceRemainingMillis = maintenance,
            escaped = escaped,
            escapeAutoEnd = autoEnd,
            deviceValues = values,
        )
    }

    @Test
    fun aFailedOwnerCheckShowsManagedDeviceValuesAsNotChecked() {
        val set = DeviceValueStatus(DeviceValue.EMERGENCY_GESTURE, DeviceValueState.SET, wanted = null)
        val differs = set.copy(state = DeviceValueState.DIFFERS)
        val notManaged = set.copy(state = DeviceValueState.NOT_MANAGED)
        for (maintenance in listOf(0L, 60_000L)) {
            val unknown = ownerSnap(null, maintenance = maintenance)
            assertEquals(Indicator.UNKNOWN, deviceValueIndicator(unknown, set))
            assertEquals(Indicator.UNKNOWN, deviceValueIndicator(unknown, differs))
            assertTrue(deviceValueOwnerNotChecked(unknown, set))
            // Not managed stays not managed: nothing is claimed about it.
            assertEquals(Indicator.NOT_MANAGED, deviceValueIndicator(unknown, notManaged))
            assertFalse(deviceValueOwnerNotChecked(unknown, notManaged))
        }
        // A confirmed owner and no owner keep their usual rows and details.
        assertEquals(Indicator.OK, deviceValueIndicator(ownerSnap(true), set))
        assertFalse(deviceValueOwnerNotChecked(ownerSnap(true), set))
        assertEquals(Indicator.NO_DEVICE_OWNER, deviceValueIndicator(ownerSnap(false), set))
        assertFalse(deviceValueOwnerNotChecked(ownerSnap(false), set))
        // A key this build cannot read is "unknown" as confirmed owner too, but keeps its own detail.
        val unreadable = set.copy(state = DeviceValueState.UNREADABLE)
        assertEquals(Indicator.UNKNOWN, deviceValueIndicator(ownerSnap(true), unreadable))
        assertFalse(deviceValueOwnerNotChecked(ownerSnap(true), unreadable))
        // Unknown, not a deviation of its own: the failed check already counts every policy row.
        assertEquals(1, statusSummary(statusEntries(ownerSnap(true, values = listOf(differs)))).driftCount)
        assertEquals(0, statusSummary(statusEntries(ownerSnap(null, values = listOf(differs)))).driftCount)
    }

    @Test
    fun maintenanceAndEscapeEndNotesOnlyWithAConfirmedOwner() {
        val autoEnd = EscapeAutoEndRecord(atMillis = 1, fromVersion = 2, toVersion = 3)
        assertTrue(showsMaintenanceNote(ownerSnap(true, maintenance = 60_000)))
        assertFalse(showsMaintenanceNote(ownerSnap(null, maintenance = 60_000)))
        assertFalse(showsMaintenanceNote(ownerSnap(false, maintenance = 60_000)))
        assertFalse(showsMaintenanceNote(ownerSnap(true, maintenance = 60_000, escaped = true)))
        assertFalse(showsMaintenanceNote(ownerSnap(true)))
        assertTrue(showsEscapeAutoEndNote(ownerSnap(true, autoEnd = autoEnd)))
        assertFalse(showsEscapeAutoEndNote(ownerSnap(null, autoEnd = autoEnd)))
        assertFalse(showsEscapeAutoEndNote(ownerSnap(false, autoEnd = autoEnd)))
        assertFalse(showsEscapeAutoEndNote(ownerSnap(true, autoEnd = autoEnd, escaped = true)))
        assertFalse(showsEscapeAutoEndNote(ownerSnap(true)))
        assertTrue(ownerConfirmed(ownerSnap(true)))
        assertFalse(ownerConfirmed(ownerSnap(null)))
        assertFalse(ownerConfirmed(ownerSnap(false)))
    }

    @Test
    fun maintenanceAndNotManaged() {
        val snap = AdminSnapshot(
            deviceOwner = true,
            policy = listOf(
                PolicyResult("restriction:no_add_user", 0, State.INACTIVE, managed = false),
                PolicyResult("restriction:no_safe_boot", 0, State.INACTIVE),
            ),
            guard = null,
            maintenanceRemainingMillis = 60_000,
            escaped = false,
        )
        assertEquals(listOf(Indicator.NOT_MANAGED, Indicator.PAUSED_MAINTENANCE), policyRows(snap).map { it.second })
        assertEquals(0, statusSummary(statusEntries(snap)).driftCount)
        // During a crash escape a managed restriction is a fault, an unmanaged one still is not.
        val escaped = snap.copy(maintenanceRemainingMillis = 0, escaped = true)
        assertEquals(listOf(Indicator.NOT_MANAGED, Indicator.DRIFT), policyRows(escaped).map { it.second })
    }

    @Test
    fun activeIsOk() {
        assertEquals(Indicator.OK, policy(State.ACTIVE))
    }

    @Test
    fun inactiveOrFailedWithOwnerIsDrift() {
        assertEquals(Indicator.DRIFT, policy(State.INACTIVE))
        assertEquals(Indicator.DRIFT, policy(State.FAILED))
    }

    @Test
    fun maintenancePausesInsteadOfDrift() {
        assertEquals(Indicator.PAUSED_MAINTENANCE, policy(State.INACTIVE, maintenance = true))
        // A failed read or write is never excused.
        assertEquals(Indicator.DRIFT, policy(State.FAILED, maintenance = true))
        // What still holds during maintenance stays OK.
        assertEquals(Indicator.OK, policy(State.ACTIVE, maintenance = true))
    }

    @Test
    fun missingPackageIsNotApplicable() {
        assertEquals(Indicator.NOT_APPLICABLE, policy(State.INACTIVE, missing = true))
        assertEquals(Indicator.DRIFT, policy(State.FAILED, missing = true))
        assertEquals(Indicator.NOT_APPLICABLE, policy(State.INACTIVE, maintenance = true, missing = true))
        assertEquals(Indicator.OK, policy(State.ACTIVE, missing = true))
    }

    @Test
    fun withoutDeviceOwnerNothingIsDrift() {
        assertEquals(Indicator.NO_DEVICE_OWNER, policy(State.NOT_DEVICE_OWNER, owner = false))
        assertEquals(Indicator.NO_DEVICE_OWNER, policy(State.INACTIVE, owner = false))
        assertEquals(Indicator.NO_DEVICE_OWNER, policy(State.ACTIVE, owner = false, missing = true))
        // The applier's own "not device owner" state wins even if the owner flag lags behind.
        assertEquals(Indicator.NO_DEVICE_OWNER, policy(State.NOT_DEVICE_OWNER, owner = true))
    }

    @Test
    fun summaryCountsOnlyDrift() {
        val all = (Indicator.entries + Indicator.DRIFT).map { StatusEntry(StatusArea.POLICY, it.name, it) }
        assertEquals(2, statusSummary(all).driftCount)
        assertEquals(0, statusSummary(emptyList()).driftCount)
    }

    @Test
    fun permissionDesiredIsGranted() {
        assertEquals(Indicator.OK, permissionIndicator(true))
        assertEquals(Indicator.DRIFT, permissionIndicator(false))
        assertEquals(Indicator.UNKNOWN, permissionIndicator(null))
    }

    @Test
    fun guardDesiredIsRunningAndCallPauseIsNoDrift() {
        assertEquals(Indicator.OK, guardIndicator(running = true, pausedForCall = false))
        assertEquals(Indicator.PAUSED_CALL, guardIndicator(running = true, pausedForCall = true))
        assertEquals(Indicator.DRIFT, guardIndicator(running = false, pausedForCall = false))
        assertEquals(Indicator.DRIFT, guardIndicator(running = false, pausedForCall = true))
    }

    @Test
    fun volumeBelowMinimumIsDriftExceptDuringCall() {
        assertEquals(Indicator.OK, volumeIndicator(actual = 5, minimum = 5, pausedForCall = false))
        assertEquals(Indicator.OK, volumeIndicator(actual = 7, minimum = 5, pausedForCall = true))
        assertEquals(Indicator.DRIFT, volumeIndicator(actual = 4, minimum = 5, pausedForCall = false))
        assertEquals(Indicator.PAUSED_CALL, volumeIndicator(actual = 4, minimum = 5, pausedForCall = true))
    }

    @Test
    fun packageOfPolicyOnlyForPackageItems() {
        assertEquals("org.example", packageOfPolicy("uninstall_blocked:org.example"))
        assertEquals("org.example", packageOfPolicy("user_control_disabled:org.example"))
        assertNull(packageOfPolicy("restriction:no_config_wifi"))
        assertNull(packageOfPolicy("home"))
    }

    private fun item(id: String, state: State) = PolicyResult(id, 0, state)

    private fun guard(running: Boolean = true, call: Boolean = false, dnd: Boolean? = true) = GuardStatus(
        running = running,
        deferredForCall = call,
        policyAccess = dnd,
        notificationsAllowed = true,
        record = GuardRecord.Snapshot(null, null, null, null, null),
    )

    private fun diagnostics(vararg permissions: Pair<String, Boolean>) = Diagnostics(
        permissions.toList(),
        "1",
        1,
        debuggable = true,
        testOnly = false,
        androidRelease = "15",
        sdkInt = 35,
    )

    private fun snap(
        policy: List<PolicyResult> = listOf(item("restriction:no_wifi", State.ACTIVE)),
        owner: Boolean = true,
        maintenance: Long = 0,
        escaped: Boolean = false,
        missing: Set<String> = emptySet(),
        guard: GuardStatus? = guard(),
        volumes: VolumeStatus? = VolumeStatus(5, 7, 5, 5, 7, 5),
        diagnostics: Diagnostics? = diagnostics("android.permission.READ_CONTACTS" to true),
    ) = AdminSnapshot(owner, policy, guard, maintenance, escaped, missing, volumes, null, diagnostics)

    private fun summary(snap: AdminSnapshot) = statusSummary(statusEntries(snap))

    @Test
    fun healthyDeviceHasNoDrift() {
        val s = summary(snap())
        assertEquals(0, s.driftCount)
        assertEquals(emptyList<StatusEntry>(), s.drifting)
    }

    @Test
    fun summaryCountsDriftFromEveryAreaInOrder() {
        val s = summary(
            snap(
                policy = listOf(
                    item("restriction:no_wifi", State.INACTIVE),
                    item("home", State.FAILED),
                    item("restriction:a", State.ACTIVE),
                ),
                guard = guard(running = false, dnd = false),
                volumes = VolumeStatus(
                    ring = 2,
                    ringMax = 7,
                    ringMinimum = 5,
                    notification = 6,
                    notificationMax = 7,
                    notificationMinimum = 5,
                ),
                diagnostics = diagnostics(
                    "android.permission.READ_CONTACTS" to true,
                    "android.permission.CALL_PHONE" to false,
                ),
            ),
        )
        assertEquals(
            listOf(
                StatusEntry(StatusArea.POLICY, "restriction:no_wifi", Indicator.DRIFT),
                StatusEntry(StatusArea.POLICY, "home", Indicator.DRIFT),
                StatusEntry(StatusArea.PERMISSION, "android.permission.CALL_PHONE", Indicator.DRIFT),
                StatusEntry(StatusArea.PERMISSION, DND_ACCESS, Indicator.DRIFT),
                StatusEntry(StatusArea.GUARD, GUARD_KEY, Indicator.DRIFT),
                StatusEntry(StatusArea.VOLUME, VOLUME_RING, Indicator.DRIFT),
            ),
            s.drifting,
        )
        assertEquals(6, s.driftCount)
    }

    @Test
    fun pausedNotApplicableNoOwnerAndUnknownAreNoDrift() {
        // Maintenance pauses restrictions; a call pauses the guard and the volumes.
        assertEquals(
            0,
            summary(
                snap(
                    policy = listOf(item("restriction:no_wifi", State.INACTIVE)),
                    maintenance = 60_000,
                    guard = guard(call = true),
                    volumes = VolumeStatus(1, 7, 5, 1, 7, 5),
                ),
            ).driftCount,
        )
        // A missing package is not applicable.
        assertEquals(
            0,
            summary(
                snap(policy = listOf(item("uninstall_blocked:org.x", State.INACTIVE)), missing = setOf("org.x")),
            ).driftCount,
        )
        // Without Device Owner policy items do not count, but a missing permission still does.
        val noOwner = summary(
            snap(
                policy = listOf(item("home", State.NOT_DEVICE_OWNER)),
                owner = false,
                diagnostics = diagnostics("android.permission.CALL_PHONE" to false),
            ),
        )
        assertEquals(
            listOf(StatusEntry(StatusArea.PERMISSION, "android.permission.CALL_PHONE", Indicator.DRIFT)),
            noOwner.drifting,
        )
        // Unreadable guard, volumes and diagnostics are unknown, not drift.
        assertEquals(0, summary(snap(guard = null, volumes = null, diagnostics = null)).driftCount)
    }

    @Test
    fun crashEscapeIsNoItemAndEscapeIsNotExcusedByMaintenance() {
        val entries = statusEntries(
            snap(
                policy = listOf(item("crash_escape", State.ACTIVE), item("restriction:no_wifi", State.INACTIVE)),
                maintenance = 60_000,
                escaped = true,
            ),
        )
        assertEquals(listOf("restriction:no_wifi"), entries.filter { it.area == StatusArea.POLICY }.map { it.key })
        assertEquals(1, statusSummary(entries).driftCount)
    }

    @Test
    fun maintenanceLiftsOnlyUserRestrictions() {
        val rows = policyRows(
            snap(
                policy = listOf(item("restriction:no_wifi", State.INACTIVE), item("home", State.INACTIVE)),
                maintenance = 60_000,
            ),
        )
        assertEquals(listOf(Indicator.PAUSED_MAINTENANCE, Indicator.DRIFT), rows.map { it.second })
    }

    @Test
    fun permissionGrantedByDeviceOwnerIsCountedOnce() {
        val diagnostics = Diagnostics(listOf("android.permission.CALL_PHONE" to false), "1", 1, false, false, "15", 35)
        val item = PolicyResult("permission:android.permission.CALL_PHONE", 0, State.INACTIVE)
        fun drift(owner: Boolean) = statusSummary(
            statusEntries(
                AdminSnapshot(
                    deviceOwner = owner,
                    policy = listOf(if (owner) item else item.copy(state = State.NOT_DEVICE_OWNER)),
                    guard = null,
                    maintenanceRemainingMillis = 0,
                    escaped = false,
                    diagnostics = diagnostics,
                ),
            ),
        ).drifting
        assertEquals(listOf(StatusArea.POLICY), drift(owner = true).map { it.area })
        // Without Device Owner the policy row is neutral, so the missing permission is reported on its own.
        assertEquals(listOf(StatusArea.PERMISSION), drift(owner = false).map { it.area })
    }

    @Test
    fun guardFaultRecordsCountAsDrift() {
        fun keys(setup: String?, failed: String?) = statusSummary(
            statusEntries(
                AdminSnapshot(
                    deviceOwner = false,
                    policy = emptyList(),
                    guard = guard().copy(record = GuardRecord.Snapshot(null, null, failed, 1000, setup)),
                    maintenanceRemainingMillis = 0,
                    escaped = false,
                ),
            ),
        ).drifting.map { it.key }
        assertEquals(emptyList<String>(), keys(setup = null, failed = null))
        assertEquals(listOf(GUARD_SETUP), keys(setup = "receiver", failed = null))
        assertEquals(listOf(GUARD_CORRECTION), keys(setup = null, failed = "dnd"))
    }

    @Test
    fun notificationListenerAccessIsDriftOnlyWhenKnownMissing() {
        fun entries(access: Boolean?) = statusEntries(snap().copy(notificationListenerAccess = access))
            .filter { it.key == NOTIFICATION_LISTENER_ACCESS }
        // Unknown or not wanted (marker switched off): no row in the comparison at all.
        assertEquals(emptyList<StatusEntry>(), entries(null))
        assertEquals(
            listOf(StatusEntry(StatusArea.PERMISSION, NOTIFICATION_LISTENER_ACCESS, Indicator.OK)),
            entries(true),
        )
        assertEquals(
            listOf(StatusEntry(StatusArea.PERMISSION, NOTIFICATION_LISTENER_ACCESS, Indicator.DRIFT)),
            entries(false),
        )
        assertEquals(0, summary(snap().copy(notificationListenerAccess = true)).driftCount)
        assertEquals(
            listOf(StatusEntry(StatusArea.PERMISSION, NOTIFICATION_LISTENER_ACCESS, Indicator.DRIFT)),
            summary(snap().copy(notificationListenerAccess = false)).drifting,
        )
    }

    private fun call(
        enabled: Boolean = true,
        inCall: Boolean = false,
        gaveUp: Boolean = false,
        failed: String? = null,
        volume: Int = 3,
        floor: Int = 5,
    ) = CallVolumeStatus(
        enabled,
        volume,
        7,
        6,
        floor,
        inCall,
        gaveUp,
        CallVolumeRecord.Snapshot(null, null, failed, null),
    )

    @Test
    fun callVolumeBelowFloorOutsideACallIsNoDrift() {
        assertEquals(Indicator.OK, callVolumeIndicator(call(volume = 1)))
        assertEquals(Indicator.OK, callVolumeIndicator(call(inCall = true, volume = 5)))
        assertEquals(Indicator.DRIFT, callVolumeIndicator(call(inCall = true, volume = 4)))
    }

    @Test
    fun callVolumeFailureAndGiveUpAreDrift() {
        assertEquals(Indicator.DRIFT, callVolumeIndicator(call(failed = "call_floor")))
        assertEquals(Indicator.DRIFT, callVolumeIndicator(call(inCall = true, gaveUp = true, volume = 7)))
    }

    @Test
    fun callVolumeOffIsNotApplicable() {
        assertEquals(
            Indicator.NOT_APPLICABLE,
            callVolumeIndicator(call(enabled = false, inCall = true, volume = 1, failed = "x")),
        )
    }

    @Test
    fun callVolumeEntryOnlyWhenKnown() {
        assertEquals(0, summary(snap()).driftCount)
        assertEquals(
            listOf(StatusEntry(StatusArea.VOLUME, VOLUME_CALL, Indicator.DRIFT)),
            summary(snap().copy(callVolume = call(failed = "call:unstable"))).drifting,
        )
        assertEquals(
            StatusEntry(StatusArea.VOLUME, VOLUME_CALL, Indicator.OK),
            statusEntries(snap().copy(callVolume = call())).last(),
        )
    }

    @Test
    fun theHomeScreenAfterACallIsUnknownWhenItCannotBeTold() {
        fun of(unreadable: Boolean = false, enabled: Boolean = true, owner: Boolean? = true) = returnHomeAvailabilityOf(
            unreadable,
            enabled,
            owner,
            guardRunning = true,
            modeListener = true,
            phoneState = true,
        )
        assertEquals(ReturnHomeAvailability.ACTIVE, of())
        // Unreadable settings: the feature does nothing, whatever the defaults say.
        assertNull(of(unreadable = true))
        // A failed owner check is no "not Device Owner".
        assertNull(of(owner = null))
        assertEquals(ReturnHomeAvailability.NOT_DEVICE_OWNER, of(owner = false))
        assertEquals(ReturnHomeAvailability.SETTING_OFF, of(enabled = false, owner = null))
        assertEquals(Indicator.UNKNOWN, returnHomeIndicator(of(owner = null)))
    }

    @Test
    fun theTelegramTargetCountsOnlyWhileSwitchedOnAndNotWhileWaiting() {
        val base = AdminSnapshot(
            deviceOwner = true,
            policy = emptyList(),
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
        )
        fun report(snap: AdminSnapshot) = statusEntries(snap).filter { it.area == StatusArea.REPORT }
        // Off (the default): no entry, whatever the credentials and the state.
        assertEquals(emptyList<StatusEntry>(), report(base.copy(telegram = TelegramView(state = null))))
        val on = base.copy(settings = base.settings.copy(telegramReportsEnabled = true))
        // On without credentials: one deviation, named "report:telegram" in the report's list.
        val notSetUp = statusSummary(statusEntries(on)).drifting
        assertEquals(listOf(StatusEntry(StatusArea.REPORT, REPORT_TELEGRAM, Indicator.DRIFT)), notSetUp)
        assertEquals(
            listOf("report:telegram"),
            notSetUp.map { "${it.area.name.lowercase(java.util.Locale.ROOT)}:${it.key}" },
        )
        // Set up and only waiting for Wi-Fi, or locked: an entry, but no deviation.
        val configured = dev.eldershell.app.report.telegram.CredentialsStatus.Configured("••••abcd", "••••5678")
        val waiting = on.copy(
            telegram = TelegramView(configured, 1, dev.eldershell.app.report.ReportState()),
            updateWaitsForWifi = true,
            networkState = dev.eldershell.app.net.NetworkState.METERED_OTHER,
        )
        assertEquals(listOf(Indicator.OK), report(waiting).map { it.indicator })
        assertEquals(0, statusSummary(statusEntries(waiting)).driftCount)
        val locked = on.copy(telegram = TelegramView(dev.eldershell.app.report.telegram.CredentialsStatus.Locked))
        assertEquals(0, statusSummary(statusEntries(locked)).driftCount)
        // An unreadable state is a deviation.
        assertEquals(1, statusSummary(statusEntries(on.copy(telegram = TelegramView(configured, 1, null)))).driftCount)
    }

    private fun update() = UpdateStatus(
        configured = true, channel = UpdateChannel.STABLE, delayDays = 0, lastCheckAt = null, lastCheckResult = null,
        nextCheckAt = null, install = null, waiting = null, waitingUntil = null, phase = "idle", phaseCode = null,
        lastResult = null, lastResultAt = null, lastError = null, lastErrorAt = null, lastBlocked = null,
        badVersions = emptyList(), givenUp = emptyList(), probationCode = null, probationUntil = null, installed = 1,
        releasesKnown = true, deviceOwner = true,
    )

    @Test
    fun deviationInputsReadOnlyWhenNoInputThatCanDropADeviationFailed() {
        val value = DeviceValueStatus(DeviceValue.EMERGENCY_GESTURE, DeviceValueState.SET, wanted = null)
        val read = snap().copy(
            callVolume = call(),
            deviceValues = listOf(value),
            update = update(),
            notificationListenerAccess = true,
        )
        assertTrue(deviationInputsRead(read))
        // Steady states that are no failed read: the marker off (no listener access asked), a settings file that
        // cannot be read (a deviation itself), a device value a release build cannot read.
        val markerOff = read.copy(settings = DeviceSettings.DEFAULTS.copy(showSignalMarker = false))
        assertTrue(deviationInputsRead(markerOff.copy(notificationListenerAccess = null)))
        assertTrue(deviationInputsRead(read.copy(settingsFile = SettingsFileStatus(unreadable = true))))
        val unreadable = value.copy(state = DeviceValueState.UNREADABLE)
        assertTrue(deviationInputsRead(read.copy(deviceValues = listOf(unreadable))))
        // Each failed read.
        val markerOn = read.copy(settings = DeviceSettings.DEFAULTS.copy(showSignalMarker = true))
        assertTrue(deviationInputsRead(markerOn.copy(notificationListenerAccess = false)))
        for (failed in listOf(
            read.copy(deviceOwnerUnknown = true),
            read.copy(guard = null),
            read.copy(guard = guard(dnd = null)),
            read.copy(volumes = null),
            read.copy(callVolume = null),
            read.copy(diagnostics = null),
            read.copy(deviceValues = emptyList()),
            read.copy(update = null),
            markerOn.copy(notificationListenerAccess = null),
        )) {
            assertFalse(deviationInputsRead(failed))
        }
    }
}
