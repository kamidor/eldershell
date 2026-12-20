package dev.eldershell.app

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.policy.DeviceValue
import dev.eldershell.app.policy.DeviceValueProblem
import dev.eldershell.app.policy.DeviceValueState
import dev.eldershell.app.policy.DeviceValueStatus
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.policy.deviceValueWants
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.SettingsCodec
import dev.eldershell.app.ui.AdminScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The "Device values" section of the admin screen, against a fake backend that reports the values as set. */
@RunWith(AndroidJUnit4::class)
class AdminDeviceValuesTest {
    @get:Rule
    val rule = createComposeRule()

    private class Backend : AdminBackend {
        @Volatile var settings = DeviceSettings.DEFAULTS
        val updates = java.util.concurrent.CopyOnWriteArrayList<DeviceSettings>()

        /** Every managed value in this state (SET: holding its wanted text), with [problem]. */
        @Volatile var managedState = DeviceValueState.SET

        @Volatile var problem: DeviceValueProblem? = null

        @Volatile var maintenance = false

        @Volatile var escaped = false

        /** The SOS key as a release build sees it: unreadable, with [sosProblem] and [sosWritten]. */
        @Volatile var sosUnreadable = false

        @Volatile var sosProblem: DeviceValueProblem? = null

        @Volatile var sosWritten = false

        @Volatile var deviceOwner = true

        /** The owner check failed: `ownerFlags(null)`, owner assumed and marked unknown. */
        @Volatile var deviceOwnerUnknown = false

        override fun snapshot() = AdminSnapshot(
            deviceOwner = deviceOwner,
            deviceOwnerUnknown = deviceOwnerUnknown,
            policy = emptyList(),
            guard = null,
            maintenanceRemainingMillis = if (maintenance) 60_000 else 0,
            escaped = escaped,
            settings = settings,
            deviceValues = deviceValueWants(settings).map { want ->
                val targets = want.targets
                when {
                    targets == null -> DeviceValueStatus(want.value, DeviceValueState.NOT_MANAGED, null)
                    sosUnreadable && want.value == DeviceValue.EMERGENCY_GESTURE -> DeviceValueStatus(
                        want.value,
                        DeviceValueState.UNREADABLE,
                        targets,
                        problem = sosProblem,
                        written = sosWritten,
                    )
                    managedState == DeviceValueState.SET ->
                        DeviceValueStatus(want.value, DeviceValueState.SET, targets, targets.map { it.value })
                    // Differs: the phone's stock values.
                    else -> DeviceValueStatus(
                        want.value,
                        managedState,
                        targets,
                        targets.map { if (it.key == "font_scale") "1.0" else "1" },
                        problem,
                    )
                }
            },
        )
        override fun startMaintenance() = true
        override fun endMaintenance() = true
        override fun endEscape() = true
        override fun release() = ReleaseResult(false, emptyList())
        override fun restartGuard() = Unit
        override fun updateSettings(change: (DeviceSettings) -> DeviceSettings): Boolean {
            settings = SettingsCodec.sanitize(change(settings))
            updates += settings
            return true
        }
    }

    private val backend = Backend()

    private fun str(id: Int, vararg args: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun show() {
        rule.setContent {
            AdminScreen(
                backend = backend,
                pinChecker = PinChecker("4711", clock = { 0L }),
                onOpen = { true },
                onManageApps = {},
                onBack = {},
            )
        }
        rule.waitUntil(5_000) {
            rule.onAllNodesWithTag("deviceValue:emergency_gesture").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForUpdates(n: Int) {
        rule.waitUntil(5_000) { backend.updates.size >= n }
        rule.waitForIdle()
    }

    /** Scrolls to the status row of device value [id] and asserts that its text contains [text]. */
    private fun rowSays(id: String, text: String) {
        rule.onNodeWithTag("deviceValue:$id").performScrollTo()
        rule.onNode(
            hasAnyAncestor(hasTestTag("deviceValue:$id")) and hasText(text, substring = true),
            useUnmergedTree = true,
        ).assertExists()
    }

    @Test(timeout = 60_000)
    fun theDefaultsKeepThreeValuesAndTheHiddenOnesAreNotClaimedToWork() {
        show()
        rule.onNodeWithTag("setting:keep:emergency_gesture").performScrollTo().assertIsOn()
        rule.onNodeWithTag("setting:keep:power_button_ends_call").performScrollTo().assertIsOn()
        rule.onNodeWithTag("setting:keep:auto_rotate").performScrollTo().assertIsOn()
        rule.onNodeWithTag("setting:fontScale").performScrollTo().assertTextContains(str(R.string.status_not_managed))
        // "set", never "works": the app cannot see whether the phone acts on a hidden key.
        rowSays("emergency_gesture", str(R.string.admin_device_value_effect_unverified))
        rowSays("power_button_ends_call", str(R.string.admin_device_value_effect_unverified))
        rowSays("font_scale", str(R.string.admin_device_value_not_managed))
    }

    @Test(timeout = 60_000)
    fun lettingGoOfSosAsksWithItsOwnTextAndKeepingItAgainDoesNot() {
        show()
        rule.onNodeWithTag("setting:keep:emergency_gesture").performScrollTo().performClick()
        rule.onNodeWithTag("confirmDialog").assertExists()
        rule.onNodeWithText(str(R.string.admin_device_value_sos_off_confirm)).assertExists()
        rule.onNodeWithTag("confirmChange").performClick()
        waitForUpdates(1)
        assertFalse(backend.settings.keepEmergencyGestureOff)
        rule.onNodeWithTag("setting:keep:emergency_gesture").performScrollTo().assertIsOff()
        rowSays("emergency_gesture", str(R.string.admin_device_value_not_managed))
        rule.onNodeWithTag("setting:keep:emergency_gesture").performClick()
        waitForUpdates(2)
        assertTrue(backend.settings.keepEmergencyGestureOff)
    }

    @Test(timeout = 60_000)
    fun lettingGoOfThePowerButtonAsksAndAutoRotateDoesNot() {
        show()
        rule.onNodeWithTag("setting:keep:power_button_ends_call").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.admin_device_value_power_off_confirm)).assertExists()
        rule.onNodeWithTag("cancelChange").performClick()
        rule.waitForIdle()
        assertEquals(0, backend.updates.size)
        rule.onNodeWithTag("setting:keep:auto_rotate").performScrollTo().performClick()
        waitForUpdates(1)
        assertFalse(backend.settings.keepAutoRotateOff)
        assertTrue(backend.settings.keepPowerButtonEndsCall)
    }

    @Test(timeout = 60_000)
    fun theFontSizeIsPickedFromTheChoicesWithoutAsking() {
        show()
        rule.onNodeWithTag("setting:fontScale").performScrollTo().performClick()
        rule.onNodeWithTag("fontScaleDialog").assertExists()
        rule.onAllNodesWithTag("fontScale:200").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        rule.onNodeWithTag("fontScale:115").performClick()
        waitForUpdates(1)
        assertEquals(115, backend.settings.fontScalePercent)
        rule.onNodeWithTag("setting:fontScale").performScrollTo()
            .assertTextContains(str(R.string.admin_config_percent, 115), substring = true)
        // Back to "not managed".
        rule.onNodeWithTag("setting:fontScale").performClick()
        rule.onNodeWithTag("fontScale:0").performClick()
        waitForUpdates(2)
        assertEquals(DeviceSettings.FONT_SCALE_NOT_MANAGED, backend.settings.fontScalePercent)
    }

    @Test(timeout = 60_000)
    fun aMissingGrantNamesTheCommandAndIsNoDeviation() {
        backend.managedState = DeviceValueState.PERMISSION_MISSING
        show()
        rowSays("emergency_gesture", "adb shell pm grant dev.eldershell.app android.permission.WRITE_SECURE_SETTINGS")
        rowSays("auto_rotate", "adb shell appops set dev.eldershell.app WRITE_SETTINGS allow")
        rule.onNodeWithTag("statusSummary", useUnmergedTree = true).assertTextContains(str(R.string.admin_drift_none))
    }

    @Test(timeout = 60_000)
    fun aValueThePhoneDidNotKeepIsADeviation() {
        backend.managedState = DeviceValueState.DIFFERS
        backend.problem = DeviceValueProblem.NOT_KEPT
        show()
        rule.onNodeWithTag("statusItem:DEVICE_VALUE:emergency_gesture", useUnmergedTree = true).assertExists()
        rowSays("emergency_gesture", str(R.string.admin_device_value_not_kept))
    }

    @Test(timeout = 60_000)
    fun aDifferingValueIsPausedInMaintenance() {
        backend.managedState = DeviceValueState.DIFFERS
        backend.maintenance = true
        show()
        rule.onAllNodesWithTag("statusItem:DEVICE_VALUE:emergency_gesture", useUnmergedTree = true)
            .fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        rule.onNodeWithTag("deviceValue:auto_rotate").performScrollTo()
        rule.onAllNodes(
            hasAnyAncestor(hasTestTag("deviceValue:auto_rotate")) and hasTestTag("indicator:PAUSED_MAINTENANCE"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
    }

    @Test(timeout = 60_000)
    fun anUnreadableKeyWhoseWriteFailedIsADeviationAndNeverClaimsToBeSet() {
        backend.sosUnreadable = true
        backend.sosProblem = DeviceValueProblem.WRITE_FAILED
        show()
        rule.onNodeWithTag("statusItem:DEVICE_VALUE:emergency_gesture", useUnmergedTree = true).assertExists()
        rowSays(
            "emergency_gesture",
            str(R.string.admin_device_value_unreadable_failed, str(R.string.admin_device_value_write_failed)),
        )
        rule.onAllNodes(
            hasAnyAncestor(hasTestTag("deviceValue:emergency_gesture")) and
                hasText(str(R.string.admin_device_value_unreadable_written, str(R.string.admin_config_off))),
            useUnmergedTree = true,
        ).assertCountEquals(0)
    }

    @Test(timeout = 60_000)
    fun anUnreadableKeyIsSetOnlyAfterAWriteAndPromisesNothingWhilePausedOrEscaped() {
        backend.sosUnreadable = true
        backend.sosWritten = true
        show()
        rowSays(
            "emergency_gesture",
            str(R.string.admin_device_value_unreadable_written, str(R.string.admin_config_off)),
        )
        rule.onAllNodesWithTag("statusItem:DEVICE_VALUE:emergency_gesture", useUnmergedTree = true)
            .fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test(timeout = 60_000)
    fun anUnreadableKeyIsPausedInMaintenance() {
        backend.sosUnreadable = true
        backend.maintenance = true
        show()
        rowSays("emergency_gesture", str(R.string.admin_device_value_unreadable_paused, str(R.string.admin_config_off)))
        rule.onAllNodes(
            hasAnyAncestor(hasTestTag("deviceValue:emergency_gesture")) and hasTestTag("indicator:PAUSED_MAINTENANCE"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
    }

    @Test(timeout = 60_000)
    fun anUnreadableKeyPromisesNothingDuringTheEscape() {
        backend.sosUnreadable = true
        backend.escaped = true
        show()
        rowSays("emergency_gesture", str(R.string.admin_device_value_unreadable_escaped))
    }

    @Test(timeout = 60_000)
    fun aFailedOwnerCheckClaimsNeitherSetValuesNorLiftedRestrictions() {
        backend.deviceOwnerUnknown = true
        backend.maintenance = true
        show()
        val notChecked = str(R.string.admin_owner_not_checked)
        rowSays("auto_rotate", notChecked)
        rule.onAllNodes(
            hasAnyAncestor(hasTestTag("deviceValue:auto_rotate")) and hasTestTag("indicator:UNKNOWN"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        rule.onAllNodes(
            hasAnyAncestor(hasTestTag("deviceValue:auto_rotate")) and hasTestTag("indicator:OK"),
            useUnmergedTree = true,
        ).assertCountEquals(0)
        // Neither the status card nor the maintenance switch says the restrictions are lifted.
        rule.onAllNodesWithTag("statusNote", useUnmergedTree = true).fetchSemanticsNodes()
            .let { assertTrue(it.isEmpty()) }
        rule.onNodeWithTag("maintenanceSwitch").performScrollTo()
        rule.onNodeWithTag("maintenanceState", useUnmergedTree = true).assertTextEquals(notChecked)
    }

    /**
     * The SOS key as a release build sees it after "Remove Device Owner" (the grant stays): the row says it is only set
     * as Device Owner and promises no write, whatever the app did before.
     */
    private fun anUnreadableKeyWithoutDeviceOwnerPromisesNothing(written: Boolean, problem: DeviceValueProblem?) {
        backend.deviceOwner = false
        backend.sosUnreadable = true
        backend.sosWritten = written
        backend.sosProblem = problem
        show()
        rowSays("emergency_gesture", str(R.string.admin_device_value_no_owner))
        val off = str(R.string.admin_config_off)
        val promises = listOf(
            str(R.string.admin_device_value_unreadable_written, off),
            str(R.string.admin_device_value_unreadable, off),
            str(R.string.admin_device_value_unreadable_failed, str(R.string.admin_device_value_write_failed)),
        )
        for (text in promises) {
            rule.onAllNodes(
                hasAnyAncestor(hasTestTag("deviceValue:emergency_gesture")) and hasText(text, substring = true),
                useUnmergedTree = true,
            ).assertCountEquals(0)
        }
        rule.onAllNodes(
            hasAnyAncestor(hasTestTag("deviceValue:emergency_gesture")) and hasTestTag("indicator:NO_DEVICE_OWNER"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
    }

    @Test(timeout = 60_000)
    fun anUnreadableKeyWrittenBeforeTheReleasePromisesNothing() {
        anUnreadableKeyWithoutDeviceOwnerPromisesNothing(written = true, problem = null)
    }

    @Test(timeout = 60_000)
    fun anUnreadableKeyNotWrittenPromisesNothingWithoutDeviceOwner() {
        anUnreadableKeyWithoutDeviceOwnerPromisesNothing(written = false, problem = null)
    }

    @Test(timeout = 60_000)
    fun anUnreadableKeyWhoseWriteFailedPromisesNoRetryWithoutDeviceOwner() {
        anUnreadableKeyWithoutDeviceOwnerPromisesNothing(written = false, problem = DeviceValueProblem.WRITE_FAILED)
    }

    @Test(timeout = 60_000)
    fun aChosenFontSizeIsMarkedAsChanged() {
        backend.settings = DeviceSettings.DEFAULTS.copy(fontScalePercent = 130)
        show()
        rule.onNodeWithTag("setting:fontScale").performScrollTo().assertTextContains(
            str(R.string.admin_setting_changed, str(R.string.status_not_managed)),
            substring = true,
        )
    }
}
