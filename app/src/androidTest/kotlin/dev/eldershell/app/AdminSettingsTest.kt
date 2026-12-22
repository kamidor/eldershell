package dev.eldershell.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.Config
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.admin.SettingsFileStatus
import dev.eldershell.app.admin.VolumeStatus
import dev.eldershell.app.policy.PolicyResult
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.settings.SettingsCodec
import dev.eldershell.app.settings.SettingsTransfer
import dev.eldershell.app.ui.AdminScreen
import dev.eldershell.app.ui.SettingsTransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The editable per-device settings of the admin screen, against a fake backend that sanitises like the store. */
@RunWith(AndroidJUnit4::class)
class AdminSettingsTest {
    @get:Rule
    val rule = createComposeRule()

    private class Backend : AdminBackend {
        @Volatile var settings = DeviceSettings.DEFAULTS
        val updates = java.util.concurrent.CopyOnWriteArrayList<DeviceSettings>()

        @Volatile var fail = false

        @Volatile var fileStatus = SettingsFileStatus()

        override fun snapshot() = AdminSnapshot(
            deviceOwner = true,
            // Like the applier: a restriction that is not managed is lifted and flagged.
            policy = listOf(
                Restrictions.FACTORY_RESET to R.string.policy_factory_reset,
                Restrictions.ADD_USER to R.string.policy_add_user,
            )
                .map { (key, label) ->
                    val managed = settings.isManaged(key)
                    PolicyResult(
                        "restriction:$key",
                        label,
                        if (managed) PolicyResult.State.ACTIVE else PolicyResult.State.INACTIVE,
                        managed,
                    )
                },
            guard = null,
            maintenanceRemainingMillis = 0,
            escaped = false,
            volumes = VolumeStatus(5, 7, 5, 5, 7, 5),
            settings = settings,
            settingsFile = fileStatus,
        )
        override fun startMaintenance() = true
        override fun endMaintenance() = true
        override fun endEscape() = true
        override fun release() = ReleaseResult(false, emptyList())
        override fun restartGuard() = Unit
        val imports = java.util.concurrent.CopyOnWriteArrayList<DeviceSettings>()

        // Like the store: applies only to the settings the confirmation was computed against.
        override fun importSettings(
            expected: DeviceSettings,
            settings: DeviceSettings,
        ): DeviceSettingsStore.ReplaceResult {
            if (fail) return DeviceSettingsStore.ReplaceResult.FAILED
            if (expected != this.settings) return DeviceSettingsStore.ReplaceResult.CHANGED_MEANWHILE
            this.settings = SettingsCodec.sanitize(settings)
            imports += this.settings
            return DeviceSettingsStore.ReplaceResult.DONE
        }
        override fun updateSettings(change: (DeviceSettings) -> DeviceSettings): Boolean {
            if (fail) return false
            settings = SettingsCodec.sanitize(change(settings))
            updates += settings
            return true
        }

        @Volatile var homeApps: List<dev.eldershell.app.apps.InstalledApp>? = listOf(
            dev.eldershell.app.apps.InstalledApp("com.example.chat", "Chat"),
            dev.eldershell.app.apps.InstalledApp(Config.SIGNAL_PACKAGE, "Signal"),
        )

        override fun homeAppChoices() = homeApps
    }

    private val backend = Backend()

    private fun str(id: Int, vararg args: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private val settingsChanged = java.util.concurrent.atomic.AtomicInteger()

    private var transfer by androidx.compose.runtime.mutableStateOf<SettingsTransferState?>(null)
    private val exports = java.util.concurrent.atomic.AtomicInteger()
    private var pickerWorks = true
    private var backDispatcher: androidx.activity.OnBackPressedDispatcher? = null

    private fun show(readyTag: String = "setting:minRing") {
        rule.setContent {
            backDispatcher =
                androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            AdminScreen(
                backend = backend,
                pinChecker = PinChecker("4711", clock = { 0L }),
                onOpen = { true },
                onManageApps = {},
                onBack = {},
                onSettingsChanged = { settingsChanged.incrementAndGet() },
                transfer = transfer,
                onTransferDone = { transfer = null },
                onExportSettings = { exports.incrementAndGet(); pickerWorks },
                onImportSettings = { pickerWorks },
            )
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(readyTag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForUpdates(n: Int) {
        rule.waitUntil(5_000) { backend.updates.size >= n }
        rule.waitForIdle()
    }

    private fun slideTo(percent: Float) {
        rule.onNodeWithTag("settingSlider").performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue("slider refused $percent", it(percent))
        }
    }

    @Test
    fun aJumpLinkBringsItsSectionIntoView() {
        show()
        // The first row of "Configuration" is far below the status card.
        rule.onNodeWithTag("changePin").assertIsNotDisplayed()
        rule.onNodeWithTag("jump:config").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("changePin").assertIsDisplayed()
        // The test backend is a Device Owner, so the danger zone has its link too.
        rule.onNodeWithTag("jump:release").assertExists()
    }

    @Test
    fun theSliderCannotGoBelowTheLowestFloor() {
        show()
        rule.onNodeWithTag("setting:minRing").performScrollTo().performClick()
        slideTo(0f)
        rule.onNodeWithTag("settingValue").assertExists()
        rule.onNodeWithText(
            str(R.string.admin_config_percent, DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT),
            substring = false,
        ).assertExists()
        rule.onNodeWithTag("settingSave").performClick()
        // 30 % is below 50 %: a confirmation first.
        rule.onNodeWithTag("confirmDialog").assertExists()
        rule.onNodeWithTag("confirmChange").performClick()
        waitForUpdates(1)
        assertEquals(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, backend.settings.minRingPercent)
    }

    @Test
    fun aLowFloorNeedsAConfirmationAndCancelKeepsTheValue() {
        show()
        rule.onNodeWithTag("setting:minNotification").performScrollTo().performClick()
        slideTo(40f)
        rule.onNodeWithTag("settingSave").performClick()
        rule.onNodeWithTag("confirmDialog").assertExists()
        rule.onNodeWithTag("cancelChange").performClick()
        rule.waitForIdle()
        assertTrue(backend.updates.isEmpty())
        assertEquals(DeviceSettings.DEFAULTS.minNotificationPercent, backend.settings.minNotificationPercent)
    }

    @Test
    fun aFloorFromFiftyUpIsSavedWithoutAsking() {
        show()
        rule.onNodeWithTag("setting:minRing").performScrollTo().performClick()
        // Exactly the boundary: 50 % is saved without a question (below it asks, see above).
        slideTo(DeviceSettings.VOLUME_FLOOR_CONFIRM_BELOW_PERCENT.toFloat())
        rule.onNodeWithTag("settingSave").performClick()
        waitForUpdates(1)
        assertEquals(0, rule.onAllNodesWithTag("confirmDialog").fetchSemanticsNodes().size)
        assertEquals(DeviceSettings.VOLUME_FLOOR_CONFIRM_BELOW_PERCENT, backend.settings.minRingPercent)
        // The row says that the value is changed and what the default is.
        val default = str(R.string.admin_config_percent, DeviceSettings.DEFAULTS.minRingPercent)
        val shown = str(R.string.admin_config_percent, DeviceSettings.VOLUME_FLOOR_CONFIRM_BELOW_PERCENT)
        rule.onNodeWithText(shown + " · " + str(R.string.admin_setting_changed, default)).assertExists()
    }

    @Test
    fun resetToDefault() {
        backend.settings = DeviceSettings.DEFAULTS.copy(minRingPercent = 50)
        show()
        rule.onNodeWithTag("setting:minRing").performScrollTo().performClick()
        rule.onNodeWithTag("settingReset").performClick()
        waitForUpdates(1)
        assertEquals(DeviceSettings.DEFAULTS.minRingPercent, backend.settings.minRingPercent)
    }

    @Test
    fun switchingCallConfirmationOffAsksFirst() {
        show()
        rule.onNodeWithTag("setting:confirmCall").performScrollTo().assertIsOn().performClick()
        rule.onNodeWithTag("confirmDialog").assertExists()
        rule.onNodeWithTag("confirmChange").performClick()
        waitForUpdates(1)
        assertEquals(false, backend.settings.confirmBeforeCall)
        rule.onNodeWithTag("setting:confirmCall").assertIsOff()
        // Back on needs no confirmation.
        rule.onNodeWithTag("setting:confirmCall").performClick()
        waitForUpdates(2)
        assertEquals(true, backend.settings.confirmBeforeCall)
    }

    @Test
    fun markerSwitchesApplyAtOnce() {
        show()
        rule.onNodeWithTag("setting:missedCalls").performScrollTo().performClick()
        waitForUpdates(1)
        rule.onNodeWithTag("setting:signalMarker").performScrollTo().performClick()
        waitForUpdates(2)
        assertEquals(false, backend.settings.showMissedCalls)
        assertEquals(false, backend.settings.showSignalMarker)
    }

    private fun expandRestrictions() {
        rule.onNodeWithTag("policyGroup").performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test
    fun unmanagingARestrictionAsksAndShowsItAsNotManaged() {
        show()
        expandRestrictions()
        rule.onNodeWithTag("managed:restriction:no_factory_reset").performScrollTo().assertIsOn().performClick()
        rule.onNodeWithTag("confirmDialog").assertExists()
        // Factory reset gets its own warning on top.
        rule.onNodeWithText(str(R.string.admin_unmanage_factory_reset), substring = true).assertExists()
        rule.onNodeWithTag("confirmChange").performClick()
        waitForUpdates(1)
        assertEquals(setOf(Restrictions.FACTORY_RESET), backend.settings.unmanagedRestrictions)
        rule.onNodeWithTag("managed:restriction:no_factory_reset").assertIsOff()
        rule.onNodeWithText(str(R.string.status_not_managed), substring = true).assertExists()
        // Not a deviation: the status card stays green, and the group counts only what is managed.
        rule.onNodeWithText(str(R.string.admin_drift_none)).assertExists()
        rule.onNodeWithText(str(R.string.admin_policy_group_count, 1, 1)).assertExists()
    }

    @Test
    fun cancellingKeepsTheRestrictionManaged() {
        show()
        expandRestrictions()
        rule.onNodeWithTag("managed:restriction:no_add_user").performScrollTo().performClick()
        rule.onNodeWithTag("cancelChange").performClick()
        rule.waitForIdle()
        assertTrue(backend.updates.isEmpty())
        rule.onNodeWithTag("managed:restriction:no_add_user").assertIsOn()
    }

    @Test
    fun managingAgainNeedsNoConfirmation() {
        backend.settings = DeviceSettings.DEFAULTS.copy(unmanagedRestrictions = setOf(Restrictions.ADD_USER))
        show()
        expandRestrictions()
        rule.onNodeWithTag("managed:restriction:no_add_user").performScrollTo().assertIsOff().performClick()
        waitForUpdates(1)
        assertEquals(0, rule.onAllNodesWithTag("confirmDialog").fetchSemanticsNodes().size)
        assertEquals(emptySet<String>(), backend.settings.unmanagedRestrictions)
    }

    @Test
    fun aFailedSaveIsShown() {
        backend.fail = true
        show()
        rule.onNodeWithTag("setting:missedCalls").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("settingsFailed").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(DeviceSettings.DEFAULTS, backend.settings)
    }

    @Test
    fun theHomeScreenIsToldAfterASavedChangeOnly() {
        // Missed calls back on: the home screen behind the admin area must observe and reload the call log once the
        // backend (and with it the policy, which grants READ_CALL_LOG) is done, not only when the activity resumes.
        backend.settings = DeviceSettings.DEFAULTS.copy(showMissedCalls = false)
        show()
        rule.onNodeWithTag("setting:missedCalls").performScrollTo().performClick()
        waitForUpdates(1)
        rule.waitUntil(5_000) { settingsChanged.get() == 1 }
        assertTrue(backend.settings.showMissedCalls)

        backend.fail = true
        rule.onNodeWithTag("setting:missedCalls").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("settingsFailed").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, settingsChanged.get())
    }

    @Test
    fun unreadableSettingsShowAsADeviationAndInTheDiagnostics() {
        backend.fileStatus = SettingsFileStatus(unreadable = true)
        show()
        rule.onNodeWithTag("statusItem:SETTINGS:settings_unreadable").assertExists()
        rule.onNodeWithTag("diagSettings").performScrollTo().assertTextContains(
            str(R.string.admin_diag_settings_unreadable),
            substring = true,
        )
    }

    @Test
    fun switchingCallVolumeProtectionOffAsksAndHidesItsValues() {
        show()
        rule.onNodeWithTag("setting:callFloor").performScrollTo().assertExists()
        rule.onNodeWithTag("setting:protectCallVolume").performScrollTo().assertIsOn().performClick()
        rule.onNodeWithTag("confirmDialog").assertExists()
        rule.onNodeWithText(str(R.string.admin_setting_call_volume_off)).assertExists()
        rule.onNodeWithTag("confirmChange").performClick()
        waitForUpdates(1)
        assertEquals(false, backend.settings.protectCallVolume)
        assertEquals(0, rule.onAllNodesWithTag("setting:callFloor").fetchSemanticsNodes().size)
        // On again without a question.
        rule.onNodeWithTag("setting:protectCallVolume").performScrollTo().performClick()
        waitForUpdates(2)
        assertEquals(true, backend.settings.protectCallVolume)
    }

    @Test
    fun aLowCallVolumeFloorAsksAndRaisesTheTargetWithAHighOne() {
        show()
        rule.onNodeWithTag("setting:callFloor").performScrollTo().performClick()
        slideTo(0f)
        rule.onNodeWithTag("settingValue").assertTextEquals(
            str(R.string.admin_config_percent, DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT),
        )
        rule.onNodeWithTag("settingSave").performClick()
        rule.onNodeWithText(
            str(
                R.string.admin_setting_low_call_volume_confirm,
                str(R.string.admin_config_percent, DeviceSettings.VOLUME_FLOOR_CONFIRM_BELOW_PERCENT),
                str(R.string.admin_config_percent, DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT),
            ),
        ).assertExists()
        rule.onNodeWithTag("confirmChange").performClick()
        waitForUpdates(1)
        assertEquals(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, backend.settings.callVolumeFloorPercent)

        // A floor above the target takes the target with it, without a question.
        rule.onNodeWithTag("setting:callFloor").performScrollTo().performClick()
        slideTo(100f)
        rule.onNodeWithTag("settingSave").performClick()
        waitForUpdates(2)
        assertEquals(100, backend.settings.callVolumeFloorPercent)
        assertEquals(100, backend.settings.callVolumeTargetPercent)
    }

    @Test
    fun theCallTargetCannotGoBelowTheFloor() {
        backend.settings = DeviceSettings.DEFAULTS.copy(callVolumeFloorPercent = 60, callVolumeTargetPercent = 80)
        show()
        rule.onNodeWithTag("setting:callTarget").performScrollTo().performClick()
        slideTo(0f)
        rule.onNodeWithTag("settingValue").assertTextEquals(str(R.string.admin_config_percent, 60))
        rule.onNodeWithTag("settingSave").performClick()
        waitForUpdates(1)
        assertEquals(0, rule.onAllNodesWithTag("confirmDialog").fetchSemanticsNodes().size)
        assertEquals(60, backend.settings.callVolumeTargetPercent)
    }

    @Test
    fun theChargeHintStaysInItsRange() {
        show()
        rule.onNodeWithTag("setting:lowBattery").performScrollTo().performClick()
        slideTo(0f)
        rule.onNodeWithTag("settingValue").assertTextEquals(
            str(R.string.admin_config_percent, DeviceSettings.LOW_BATTERY_LOWEST_PERCENT),
        )
        slideTo(100f)
        rule.onNodeWithTag("settingValue").assertTextEquals(
            str(R.string.admin_config_percent, DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT),
        )
        rule.onNodeWithTag("settingSave").performClick()
        waitForUpdates(1)
        assertEquals(0, rule.onAllNodesWithTag("confirmDialog").fetchSemanticsNodes().size)
        assertEquals(DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT, backend.settings.lowBatteryPercent)
    }

    @Test
    fun showingSimContactsAsksAndPhotosApplyAtOnce() {
        show()
        rule.onNodeWithTag("setting:contactPhotos").performScrollTo().performClick()
        waitForUpdates(1)
        assertEquals(!DeviceSettings.DEFAULTS.showContactPhotos, backend.settings.showContactPhotos)
        rule.onNodeWithTag("setting:hideSim").performScrollTo().assertIsOn().performClick()
        rule.onNodeWithText(str(R.string.admin_setting_hide_sim_off)).assertExists()
        rule.onNodeWithTag("cancelChange").performClick()
        rule.waitForIdle()
        assertEquals(1, backend.updates.size)
        assertTrue(backend.settings.hideSimContacts)
        rule.onNodeWithTag("setting:hideSim").performClick()
        rule.onNodeWithTag("confirmChange").performClick()
        waitForUpdates(2)
        assertEquals(false, backend.settings.hideSimContacts)
    }

    @Test
    fun theHomeScreenAfterACallIsOnByDefaultAndSwitchesWithoutAsking() {
        show()
        rule.onNodeWithTag("setting:returnHome").performScrollTo().assertIsOn().performClick()
        waitForUpdates(1)
        assertEquals(0, rule.onAllNodesWithTag("confirmDialog").fetchSemanticsNodes().size)
        assertEquals(false, backend.settings.returnHomeAfterCall)
        rule.onNodeWithTag("setting:returnHome").performScrollTo().assertIsOff().performClick()
        waitForUpdates(2)
        assertTrue(backend.settings.returnHomeAfterCall)
    }

    private fun parsed(body: String) = SettingsTransfer.parse(
        (SettingsTransfer.HEADER + ", app 1, schema 1\nschema_version=1\n" + body).toByteArray(),
    ) as SettingsTransfer.Parsed.Ok

    @Test
    fun anImportListsEveryChangeCallsOutLowerProtectionAndAppliesOnce() {
        backend.settings = DeviceSettings.DEFAULTS.copy(minRingPercent = 80)
        transfer = SettingsTransferState.ImportReady(
            parsed(
                "call_volume_floor_percent=40\nprotect_call_volume=true\nlow_battery_percent=99\nhidden.add=com.example\n",
            ),
        )
        show(readyTag = "importConfirm")
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("importConfirm").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("importRiskyTitle").assertExists()
        rule.onNodeWithTag("importRisky:call_volume_floor_percent").assertExists()
        // Back to the default 70 % from 80 %: listed, but no lower protection.
        rule.onNodeWithTag("importChange:min_ring_volume_percent").assertExists()
        rule.onNodeWithTag("importChange:low_battery_percent").assertExists()
        rule.onNodeWithTag("importAdjusted").performScrollTo()
        rule.onNodeWithTag("importUnknown").performScrollTo()
        rule.onNodeWithText("• hidden.add").assertExists()
        assertTrue(backend.imports.isEmpty())
        rule.onNodeWithTag("importDo").performClick()
        rule.waitUntil(5_000) { backend.imports.size == 1 }
        rule.waitUntil(5_000) { transfer == null }
        assertEquals(1, backend.imports.size)
        assertEquals(0, backend.updates.size)
        assertEquals(40, backend.settings.callVolumeFloorPercent)
        assertEquals(DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT, backend.settings.lowBatteryPercent)
        assertEquals(DeviceSettings.DEFAULTS.minRingPercent, backend.settings.minRingPercent)
        rule.waitUntil(5_000) { settingsChanged.get() == 1 }
        rule.onNodeWithTag("importResult").assertExists()
    }

    @Test
    fun cancellingAnImportChangesNothing() {
        transfer = SettingsTransferState.ImportReady(parsed("min_ring_volume_percent=40\n"))
        show(readyTag = "importConfirm")
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("importConfirm").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("importCancel").performClick()
        rule.waitUntil(5_000) { transfer == null }
        rule.waitForIdle()
        assertTrue(backend.imports.isEmpty())
        assertEquals(DeviceSettings.DEFAULTS, backend.settings)
        rule.onAllNodesWithTag("importConfirm").assertCountEquals(0)
    }

    @Test
    fun aFileWithoutChangesOffersNoImportButton() {
        transfer = SettingsTransferState.ImportReady(parsed(""))
        show(readyTag = "importConfirm")
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("importConfirm").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(str(R.string.admin_import_nothing)).assertExists()
        rule.onAllNodesWithTag("importDo").assertCountEquals(0)
    }

    @Test
    fun aRefusedFileIsExplained() {
        transfer =
            SettingsTransferState.ImportRefused(
                SettingsTransfer.Parsed.Refused(SettingsTransfer.Refusal.NEWER_SCHEMA, "7"),
            )
        show()
        rule.onNodeWithTag("transferResult").assertExists()
        rule.onNodeWithText(
            str(
                R.string.admin_import_refused_newer,
                "7",
                dev.eldershell.app.settings.SettingsCodec.SCHEMA_VERSION.toInt(),
            ),
        ).assertExists()
        assertTrue(backend.imports.isEmpty())
    }

    @Test
    fun exportStartsThePickerAndAMissingPickerIsShown() {
        show()
        rule.onNodeWithTag("exportSettings").performScrollTo().performClick()
        assertEquals(1, exports.get())
        rule.onAllNodesWithText(str(R.string.admin_picker_failed)).assertCountEquals(0)
        pickerWorks = false
        rule.onNodeWithTag("exportSettings").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.admin_picker_failed)).assertExists()
        // The outcome of an export comes back as a message.
        transfer = SettingsTransferState.Exported(true)
        rule.onNodeWithText(str(R.string.admin_export_done)).assertExists()
    }

    @Test
    fun theSettingsAsTextAreTheExportText() {
        backend.settings = DeviceSettings.DEFAULTS.copy(minRingPercent = 50)
        show()
        rule.onNodeWithTag("settingsTextRow").performScrollTo().performClick()
        rule.onNodeWithTag("settingsText").assertExists()
        rule.onNodeWithText("min_ring_volume_percent=50", substring = true).assertExists()
        rule.onNodeWithText(SettingsTransfer.HEADER, substring = true).assertExists()
    }

    @Test
    fun whileTheSettingsAreUnreadableNoImportIsOffered() {
        backend.fileStatus = SettingsFileStatus(unreadable = true)
        transfer = SettingsTransferState.ImportReady(parsed("min_ring_volume_percent=40\n"))
        show(readyTag = "importConfirm")
        rule.onNodeWithTag("importBlocked").assertExists()
        rule.onAllNodesWithTag("importDo").assertCountEquals(0)
        rule.onAllNodesWithTag("importChange:min_ring_volume_percent").assertCountEquals(0)
        rule.onNodeWithTag("importCancel").performClick()
        rule.waitUntil(5_000) { transfer == null }
        assertTrue(backend.imports.isEmpty())
    }

    @Test
    fun anImportOfSettingsThatChangedMeanwhileIsShownAgainFirst() {
        transfer = SettingsTransferState.ImportReady(parsed("min_ring_volume_percent=40\n"))
        show(readyTag = "importConfirm")
        // Changed elsewhere after the list was built (the next snapshot is up to 15 s away).
        backend.settings = DeviceSettings.DEFAULTS.copy(lowBatteryPercent = 30)
        rule.onNodeWithTag("importDo").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("importChangedMeanwhile").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(backend.imports.isEmpty())
        // The list is rebuilt against the current settings: the threshold goes back to its default too.
        rule.onNodeWithTag("importChange:low_battery_percent").assertExists()
        rule.onNodeWithTag("importDo").performClick()
        rule.waitUntil(5_000) { backend.imports.size == 1 }
        assertEquals(DeviceSettings.DEFAULTS.copy(minRingPercent = 40), backend.settings)
    }

    @Test
    fun aLiftedRestrictionInAnImportSaysSoWithItsWarning() {
        transfer =
            SettingsTransferState.ImportReady(
                parsed("managed.no_factory_reset=false\nuninstall_blocked.remove=org.thoughtcrime.securesms\n"),
            )
        show(readyTag = "importConfirm")
        rule.onNodeWithTag("importRiskyNote:managed.no_factory_reset")
            .assertTextContains(str(R.string.admin_import_unmanaged_lifted), substring = true)
            .assertTextContains(str(R.string.admin_unmanage_factory_reset), substring = true)
        rule.onNodeWithTag("importRisky:uninstall_blocked.remove")
            .assertTextContains(str(R.string.admin_import_uninstall_remove), substring = true)
    }

    @Test
    fun theSettingsAsTextSayWhenTheyAreUnreadable() {
        backend.fileStatus = SettingsFileStatus(unreadable = true)
        show()
        rule.onNodeWithTag("settingsTextRow").performScrollTo().performClick()
        rule.onNodeWithTag("settingsTextUnreadable").assertExists()
        rule.onAllNodesWithTag("settingsText").assertCountEquals(0)
    }

    @Test
    fun theSettingsAsTextNameWhatTheyCannotCarry() {
        backend.fileStatus = SettingsFileStatus(version = 2, unknownKeys = listOf("future_key"))
        show()
        rule.onNodeWithTag("settingsTextRow").performScrollTo().performClick()
        rule.onNodeWithText("# Not exported:", substring = true).assertExists()
        rule.onNodeWithText("future_key", substring = true).assertExists()
    }

    @Test
    fun exportOutcomesForUnreadableAndPartialSettings() {
        transfer = SettingsTransferState.ExportUnreadable
        show()
        rule.onNodeWithText(str(R.string.admin_export_unreadable)).assertExists()
        transfer = SettingsTransferState.Exported(ok = true, partial = true)
        rule.onNodeWithText(str(R.string.admin_export_partial)).assertExists()
    }

    @Test
    fun whileATransferWorksTheScreenIsInertAndBackCancelsIt() {
        show()
        transfer = SettingsTransferState.Working
        rule.waitForIdle()
        rule.onNodeWithTag("setting:minRing").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("exportSettings").performScrollTo().performClick()
        rule.onNodeWithTag("setting:minRing").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(0, exports.get())
        rule.onAllNodesWithTag("settingSlider").assertCountEquals(0)
        rule.runOnUiThread { backDispatcher!!.onBackPressed() }
        rule.waitUntil(5_000) { transfer == null }
        // Back to normal: the rows work again.
        rule.onNodeWithTag("setting:minRing").performScrollTo().assertIsEnabled()
    }

    @Test
    fun theHomeAppIsChosenFromTheListAndSignalIsTheDefaultOnTop() {
        show()
        val signal = str(R.string.app_signal)
        val row = rule.onNodeWithTag("setting:homeApp").performScrollTo()
        row.assertTextContains(str(R.string.admin_home_app_default, signal))
        row.performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("homeApp:com.example.chat").fetchSemanticsNodes().isNotEmpty() }
        // Signal once, as the default on top, chosen; ElderShell's list is the backend's.
        rule.onNodeWithTag("homeApp:default").assertIsSelected()
        rule.onAllNodesWithTag("homeApp:${Config.SIGNAL_PACKAGE}").assertCountEquals(0)
        rule.onNodeWithTag("homeApp:com.example.chat").assertIsNotSelected().performClick()
        waitForUpdates(1)
        // No question: the blocks move with the app.
        assertEquals(0, rule.onAllNodesWithTag("confirmDialog").fetchSemanticsNodes().size)
        assertEquals("com.example.chat", backend.settings.homeAppPackage)
        assertEquals("Chat", backend.settings.homeAppName)
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("Chat (com.example.chat)").fetchSemanticsNodes().isNotEmpty()
        }
        // Back to the default.
        rule.onNodeWithTag("setting:homeApp").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("homeApp:default").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("homeApp:com.example.chat").assertIsSelected()
        rule.onNodeWithTag("homeApp:default").performClick()
        waitForUpdates(2)
        assertEquals(DeviceSettings.DEFAULTS, backend.settings)
    }

    @Test
    fun anUnreadableAppListStillOffersTheDefault() {
        backend.settings = DeviceSettings.DEFAULTS.copy(homeAppPackage = "com.example.chat", homeAppName = "Chat")
        backend.homeApps = null
        show()
        rule.onNodeWithTag("setting:homeApp").performScrollTo().performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText(str(R.string.manage_apps_load_failed)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("homeApp:default").performClick()
        waitForUpdates(1)
        assertEquals(DeviceSettings.DEFAULTS, backend.settings)
    }
}
