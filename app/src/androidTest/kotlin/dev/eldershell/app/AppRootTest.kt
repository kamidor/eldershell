package dev.eldershell.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.center
import androidx.compose.ui.test.down
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.eldershell.app.admin.AdminBackend
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.CallVolumeStatus
import dev.eldershell.app.admin.Diagnostics
import dev.eldershell.app.admin.Indicator
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.admin.VolumeStatus
import dev.eldershell.app.apps.AppLabel
import dev.eldershell.app.apps.InstalledApp
import dev.eldershell.app.apps.ManagedApp
import dev.eldershell.app.apps.ManagedAppsBackend
import dev.eldershell.app.apps.ResolvedAppButton
import dev.eldershell.app.apps.withAdded
import dev.eldershell.app.apps.without
import dev.eldershell.app.call.CallPlan
import dev.eldershell.app.contacts.Contact
import dev.eldershell.app.contacts.ContactsRepository
import dev.eldershell.app.contacts.ContactsUnavailableException
import dev.eldershell.app.contacts.FavouriteOrderStore
import dev.eldershell.app.policy.PolicyResult
import dev.eldershell.app.policy.ReleaseResult
import dev.eldershell.app.ui.AppRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private class FakeRepository(
    var favs: List<Contact>,
    private val everyone: List<Contact>,
    private val denied: Boolean = false,
) : ContactsRepository {
    override suspend fun favourites() = if (denied) throw SecurityException("no permission") else favs
    override suspend fun all() = if (denied) throw SecurityException("no permission") else everyone
}

/** Repository with scripted failures and an optional gate that holds the next favourites() read. */
private class ScriptedRepository(var favs: List<Contact>, var everyone: List<Contact>) : ContactsRepository {
    var unavailable = 0
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var reads = 0
    private var active = 0
    var maxActive = 0

    override suspend fun favourites(): List<Contact> {
        reads++
        if (unavailable > 0) {
            unavailable--
            throw ContactsUnavailableException()
        }
        active++
        maxActive = maxOf(maxActive, active)
        try {
            val snapshot = favs
            // Not cancellable, like a provider query that is already running.
            gate?.let { g ->
                gate = null
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { g.await() }
            }
            return snapshot
        } finally {
            active--
        }
    }

    override suspend fun all() = everyone
}

private class FakeBackend(
    var owner: Boolean = true,
    var releaseResult: ReleaseResult = ReleaseResult(true, emptyList()),
) : AdminBackend {
    var escaped = false
    var restarts = 0
    var policy: List<PolicyResult> =
        listOf(PolicyResult("restriction:no_wifi", R.string.policy_wifi, PolicyResult.State.ACTIVE))
    var missing: Set<String> = emptySet()
    var guard: dev.eldershell.app.guard.GuardStatus? = null
    var volumes: VolumeStatus? = null
    var diagnostics: Diagnostics? = null
    var listenerAccess: Boolean? = null
    var callVolume: CallVolumeStatus? = null
    var maintenanceUntil = 0L
    var released = 0
    var mainThreadCalls = 0
    val imported = java.util.concurrent.CopyOnWriteArrayList<dev.eldershell.app.settings.DeviceSettings>()

    override fun importSettings(
        expected: dev.eldershell.app.settings.DeviceSettings,
        settings: dev.eldershell.app.settings.DeviceSettings,
    ): dev.eldershell.app.settings.DeviceSettingsStore.ReplaceResult {
        checkThread()
        imported += settings
        return dev.eldershell.app.settings.DeviceSettingsStore.ReplaceResult.DONE
    }
    private fun checkThread() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) mainThreadCalls++
    }

    /** How many snapshots were taken (the first load, each action, each reload). */
    val snapshots = java.util.concurrent.atomic.AtomicInteger(0)

    override fun snapshot(): AdminSnapshot {
        checkThread()
        snapshots.incrementAndGet()
        return AdminSnapshot(
            deviceOwner = owner,
            policy = policy,
            guard = guard,
            maintenanceRemainingMillis = maintenanceUntil,
            escaped = escaped,
            missingPackages = missing,
            volumes = volumes,
            diagnostics = diagnostics,
            notificationListenerAccess = listenerAccess,
            callVolume = callVolume,
        )
    }

    /** What a start returns: false acts like a window that could not be stored (nothing changes). */
    var startsStored = true

    override fun startMaintenance(): Boolean {
        checkThread()
        if (startsStored) maintenanceUntil = 29 * 60_000L + 1
        return startsStored
    }

    /** What the ends return: false acts like a write that could not be stored (nothing changes). */
    var endsStored = true
    var maintenanceEnds = 0
    var escapeEnds = 0

    // Like PolicyApplier.endMaintenance: never ends a crash-loop escape.
    override fun endMaintenance(): Boolean {
        checkThread(); maintenanceEnds++
        if (endsStored) maintenanceUntil = 0
        return endsStored
    }

    // Like PolicyApplier.endEscape: also ends maintenance mode.
    override fun endEscape(): Boolean {
        checkThread(); escapeEnds++
        if (endsStored) { maintenanceUntil = 0; escaped = false }
        return endsStored
    }
    override fun release(): ReleaseResult {
        checkThread(); released++; if (releaseResult.released) owner = false; return releaseResult
    }
    override fun restartGuard() { checkThread(); restarts++ }
}

private class FakeManagedApps(
    val installed: List<InstalledApp> = listOf(
        InstalledApp("org.example.alpha", "Alpha"),
        InstalledApp("org.example.beta", "Beta"),
        InstalledApp("org.example.gamma", "Gamma"),
    ),
    var stored: List<ManagedApp> = emptyList(),
) : ManagedAppsBackend {
    var mainThreadCalls = 0
    private fun checkThread() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) mainThreadCalls++
    }
    override fun launchableApps(): List<InstalledApp> { checkThread(); return installed }
    override fun managed(): List<ManagedApp> { checkThread(); return stored }
    override fun add(app: ManagedApp): List<ManagedApp> { checkThread(); stored = stored.withAdded(app); return stored }
    override fun remove(packageName: String): List<ManagedApp> {
        checkThread()
        stored = stored.without(packageName)
        return stored
    }
    val iconRequests = java.util.concurrent.atomic.AtomicInteger(0)
    override fun icon(packageName: String, sizePx: Int): android.graphics.Bitmap? {
        checkThread()
        iconRequests.incrementAndGet()
        return null
    }

    /** What HomeActivity builds: a launchable button when installed, else a disabled one with the stored label. */
    fun buttons() = stored.map { app ->
        val isInstalled = installed.any { it.packageName == app.packageName }
        ResolvedAppButton(
            AppLabel.Text(app.label),
            if (isInstalled) android.content.Intent("launch:${app.packageName}") else null,
            key = "pkg:${app.packageName}",
        )
    }
}

private val anna = Contact(1, "Anna Beispiel", "030 1234567")
private val bernd = Contact(2, "Bernd Muster", "+49 30 7654321")
private val clara = Contact(3, "Clara Test", "0301111111")

@RunWith(AndroidJUnit4::class)
class AppRootTest {
    @get:Rule
    val rule = createComposeRule()

    private val calls = mutableListOf<CallPlan>()
    private var permissionRequests = 0
    private var fakeTime = 10_000L
    private var permissionLost = 0
    private val backend = FakeBackend()
    private val opened = mutableListOf<android.content.Intent>()
    private var openSucceeds = true
    private var backDispatcher: androidx.activity.OnBackPressedDispatcher? = null
    private var pinTime = 0L
    private var pinChecker = PinChecker("4711", clock = { pinTime })

    // The per-device settings the home screen gets; a test may change them while the screen is shown.
    private var homeSettings by mutableStateOf(dev.eldershell.app.settings.DeviceSettings.DEFAULTS)

    // An export or import outcome as the activity hands it over after the file picker.
    private var transfer by mutableStateOf<dev.eldershell.app.ui.SettingsTransferState?>(null)

    // What the activity does once the PIN let a picked document through: by default it starts working on it.
    private var transferStarts = 0
    private var onTransferStart: () -> Unit = { transfer = dev.eldershell.app.ui.SettingsTransferState.Working }
    private var pickerLaunches = 0

    private var homeApp = ResolvedAppButton(R.string.app_signal, null)
    private val cameraIntent = android.content.Intent("x")
    private var appsPage = listOf(
        ResolvedAppButton(R.string.app_camera, cameraIntent),
        ResolvedAppButton(R.string.app_gallery, null),
    )

    private val managedApps = FakeManagedApps()

    private fun str(id: Int) = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        .targetContext.getString(id)

    private fun str(id: Int, vararg args: Any) = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        .targetContext.getString(id, *args)

    /** Lets the confirmation dialog's "Call" arm itself (virtual time, no sleeping). */
    private fun armDialog() {
        rule.mainClock.advanceTimeBy(Config.CONFIRM_ARM_DELAY_MILLIS + 100)
        rule.waitForIdle()
    }

    private fun key(digit: String) = rule.onNode(hasText(digit) and hasClickAction())
    private fun display() = rule.onNodeWithTag("dialDisplay")

    private fun show(
        favs: List<Contact> = listOf(anna, bernd),
        everyone: List<Contact> = listOf(anna, bernd, clara),
        granted: Boolean = true,
        denied: Boolean = false,
    ) {
        rule.setContent {
            var grantedState by remember { mutableStateOf(granted) }
            var managedChanges by remember { mutableStateOf(0) }
            val managedButtons = remember(managedChanges) { managedApps.buttons() }
            backDispatcher =
                androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            AppRoot(
                repository = FakeRepository(favs, everyone, denied),
                permissionsGranted = grantedState,
                onPermissionLost = { permissionLost++; grantedState = false },
                elapsedRealtime = { fakeTime },
                homeAppButton = homeApp,
                appButtons = appsPage + managedButtons,
                reloadKey = 0,
                homeSignal = 0,
                managedApps = managedApps,
                onManagedAppsChanged = { managedChanges++ },
                onRequestPermissions = { permissionRequests++ },
                onCall = { calls += it },
                onLaunchApp = { opened += it },
                onOpenSystemApp = { opened += it; openSucceeds },
                adminBackend = backend,
                pinChecker = pinChecker,
                settings = homeSettings,
                settingsTransfer = transfer,
                onTransferStart = { transferStarts++; onTransferStart() },
                onTransferDone = { transfer = null },
                onExportSettings = { pickerLaunches++; true },
                onImportSettings = { pickerLaunches++; true },
            )
        }
    }

    @Test
    fun withoutCallConfirmationATapCallsAtOnce() {
        homeSettings = homeSettings.copy(confirmBeforeCall = false)
        show()
        rule.onNodeWithText("Anna Beispiel").performClick()
        assertEquals(listOf<CallPlan>(CallPlan.Direct("0301234567")), calls)
        rule.onAllNodesWithText(str(R.string.cancel)).assertCountEquals(0)
    }

    @Test
    fun aChangedSettingReachesTheShownHomeScreen() {
        show()
        homeSettings = homeSettings.copy(confirmBeforeCall = false)
        rule.waitForIdle()
        rule.onNodeWithText("Anna Beispiel").performClick()
        assertEquals(listOf<CallPlan>(CallPlan.Direct("0301234567")), calls)
        homeSettings = homeSettings.copy(confirmBeforeCall = true)
        rule.waitForIdle()
        fakeTime += 10_000
        rule.onNodeWithText("Anna Beispiel").performClick()
        rule.onNodeWithText(str(R.string.cancel)).assertIsDisplayed()
    }

    @Test
    fun homeShowsFavouriteTilesOnly() {
        show()
        rule.onNodeWithText("Anna Beispiel").assertIsDisplayed()
        rule.onNodeWithText("Bernd Muster").assertIsDisplayed()
        rule.onAllNodesWithText("Clara Test").assertCountEquals(0)
    }

    @Test
    fun homeWithoutFavouritesShowsHint() {
        show(favs = emptyList())
        rule.onNodeWithText(str(R.string.home_no_favourites)).assertIsDisplayed()
    }

    @Test
    fun missingAppIsDisabled() {
        show()
        rule.onNodeWithText(str(R.string.app_signal)).assertIsNotEnabled()
        rule.onNodeWithText(str(R.string.apps)).assertIsEnabled()
        rule.onAllNodesWithText(str(R.string.app_camera)).assertCountEquals(0)
    }

    @Test
    fun appsButtonOpensPageWithConfiguredButtonsInOrder() {
        show()
        rule.onNodeWithText(str(R.string.apps)).performClick()
        rule.onNodeWithText(str(R.string.dial_number)).assertDoesNotExist()
        val kamera = rule.onNodeWithText(str(R.string.app_camera)).fetchSemanticsNode().boundsInRoot.top
        val galerie = rule.onNodeWithText(str(R.string.app_gallery)).fetchSemanticsNode().boundsInRoot.top
        assertTrue(kamera < galerie)
        rule.onNodeWithText(str(R.string.back)).assertIsDisplayed()
    }

    @Test
    fun appsPageBackButtonAndSystemBackReturnHome() {
        show()
        rule.onNodeWithText(str(R.string.apps)).performClick()
        rule.onNodeWithText(str(R.string.back)).performClick()
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.apps)).performClick()
        pressBack()
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
    }

    @Test
    fun appsPageDisablesUnresolvedButtonAndLaunchesAndReturnsHome() {
        show()
        rule.onNodeWithText(str(R.string.apps)).performClick()
        rule.onNodeWithText(str(R.string.app_gallery)).assertIsNotEnabled()
        rule.onNodeWithText(str(R.string.app_camera)).assertIsEnabled().performClick()
        assertEquals(listOf(cameraIntent), opened)
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
    }

    @Test
    fun appsScreenIsRestoredBySaver() {
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restoration.setContent {
            AppRoot(
                repository = FakeRepository(listOf(anna), listOf(anna), false),
                permissionsGranted = true,
                homeAppButton = homeApp,
                appButtons = appsPage,
                reloadKey = 0,
                homeSignal = 0,
                onRequestPermissions = {},
                onCall = {},
                onLaunchApp = {},
                onOpenSystemApp = { true },
                adminBackend = backend,
                pinChecker = pinChecker,
            )
        }
        rule.onNodeWithText(str(R.string.apps)).performClick()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(str(R.string.app_camera)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.dial_number)).assertDoesNotExist()
    }

    @Test
    fun homeRowStaysVisibleWithLargeFontScale() {
        val base = androidx.compose.ui.unit.Density(
            androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation().targetContext,
        )
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(base.density, 2f),
            ) {
                AppRoot(
                    repository = FakeRepository(listOf(anna), listOf(anna)),
                    permissionsGranted = true,
                    homeAppButton = homeApp,
                    appButtons = appsPage,
                    reloadKey = 0,
                    homeSignal = 0,
                    onRequestPermissions = {},
                    onCall = {},
                    onLaunchApp = {},
                    onOpenSystemApp = { true },
                    adminBackend = backend,
                    pinChecker = pinChecker,
                )
            }
        }
        rule.onNodeWithText(str(R.string.app_signal)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.apps)).assertIsDisplayed().performClick()
        rule.onNodeWithText(str(R.string.app_camera)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.back)).assertIsDisplayed()
    }

    @Test
    fun withoutPermissionShowsRequestButton() {
        show(granted = false)
        rule.onNodeWithText(str(R.string.home_permission_button)).performClick()
        assertEquals(1, permissionRequests)
        rule.onAllNodesWithText("Anna Beispiel").assertCountEquals(0)
    }

    @Test
    fun tapOnTileShowsConfirmationAndCancelClosesIt() {
        show()
        rule.onNodeWithText("Anna Beispiel").performClick()
        // The name now appears on the tile and in the dialog.
        rule.onAllNodesWithText("Anna Beispiel").assertCountEquals(2)
        rule.onNodeWithText(str(R.string.cancel)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.cancel)).performClick()
        rule.onAllNodesWithText("Anna Beispiel").assertCountEquals(1)
        assertEquals(emptyList<CallPlan>(), calls)
    }

    @Test
    fun confirmingPlacesCall() {
        show()
        rule.onNodeWithText("Anna Beispiel").performClick()
        armDialog()
        rule.onNodeWithText(str(R.string.call)).performClick()
        assertEquals(listOf<CallPlan>(CallPlan.Direct("0301234567")), calls)
        rule.onAllNodesWithText(str(R.string.cancel)).assertCountEquals(0)
    }

    @Test
    fun confirmationShowsExactlyTheDialledNumber() {
        show()
        rule.onNodeWithText("Anna Beispiel").performClick()
        // The stored "030 1234567" is shown as it will be dialled.
        rule.onNodeWithText("0301234567").assertIsDisplayed()
        rule.onAllNodesWithText("030 1234567").assertCountEquals(0)
        armDialog()
        rule.onNodeWithText(str(R.string.call)).performClick()
        assertEquals(listOf<CallPlan>(CallPlan.Direct("0301234567")), calls)
    }

    @Test
    fun numberWithPauseOrCodeOpensTheDialerUnchanged() {
        val praxis = Contact(4, "Praxis Durchwahl", "030 123456,2")
        val code = Contact(5, "Ohne Kennung", "*31# 030 123456")
        show(favs = listOf(praxis, code), everyone = listOf(praxis, code))
        rule.onNodeWithText("Praxis Durchwahl").performClick()
        // The dialer is the confirmation: no own dialog, nothing dropped.
        rule.onAllNodesWithText(str(R.string.cancel)).assertCountEquals(0)
        fakeTime += Config.DOUBLE_CALL_GUARD_MILLIS
        rule.onNodeWithText("Ohne Kennung").performClick()
        rule.onAllNodesWithText(str(R.string.cancel)).assertCountEquals(0)
        assertEquals(
            listOf<CallPlan>(CallPlan.OpenDialer("030123456,2"), CallPlan.OpenDialer("*31#030123456")),
            calls,
        )
    }

    @Test
    fun confirmationIsClearedWhenTheAppStops() {
        lateinit var owner: androidx.lifecycle.LifecycleOwner
        lateinit var registry: androidx.lifecycle.LifecycleRegistry
        rule.runOnUiThread {
            owner = object : androidx.lifecycle.LifecycleOwner {
                override val lifecycle get() = registry
            }
            registry = androidx.lifecycle.LifecycleRegistry(owner)
            registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
        }
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.lifecycle.compose.LocalLifecycleOwner provides owner,
            ) {
                AppRoot(
                    repository = FakeRepository(listOf(anna), listOf(anna)),
                    permissionsGranted = true,
                    homeAppButton = homeApp,
                    appButtons = appsPage,
                    reloadKey = 0,
                    homeSignal = 0,
                    onRequestPermissions = {},
                    onCall = { calls += it },
                    onLaunchApp = {},
                    onOpenSystemApp = { true },
                    adminBackend = backend,
                    pinChecker = pinChecker,
                    elapsedRealtime = { fakeTime },
                )
            }
        }
        rule.onNodeWithText("Anna Beispiel").performClick()
        armDialog()
        rule.onNodeWithText(str(R.string.call)).assertIsEnabled()
        rule.runOnUiThread { registry.currentState = androidx.lifecycle.Lifecycle.State.CREATED }
        rule.runOnUiThread { registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        rule.onAllNodesWithText(str(R.string.cancel)).assertCountEquals(0)
        rule.onAllNodesWithText(str(R.string.call)).assertCountEquals(0)
        assertEquals(emptyList<CallPlan>(), calls)
    }

    @Test
    fun confirmationIsNotRestored() {
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restoration.setContent {
            AppRoot(
                repository = FakeRepository(listOf(anna), listOf(anna)),
                permissionsGranted = true,
                homeAppButton = homeApp,
                appButtons = appsPage,
                reloadKey = 0,
                homeSignal = 0,
                onRequestPermissions = {},
                onCall = { calls += it },
                onLaunchApp = {},
                onOpenSystemApp = { true },
                adminBackend = backend,
                pinChecker = pinChecker,
            )
        }
        rule.onNodeWithText("Anna Beispiel").performClick()
        rule.onNodeWithText(str(R.string.cancel)).assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        rule.onAllNodesWithText(str(R.string.cancel)).assertCountEquals(0)
        assertEquals(emptyList<CallPlan>(), calls)
    }

    @Test
    fun allContactsNavigatesAndBackReturns() {
        show()
        rule.onNodeWithText(str(R.string.all_contacts)).performClick()
        rule.onNodeWithText("Clara Test").assertIsDisplayed()
        rule.onNodeWithText("0301111111").assertIsDisplayed()
        rule.onNodeWithText(str(R.string.back)).performClick()
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
    }

    @Test
    fun dialPadDigitsDeleteAndDisabledCall() {
        show()
        rule.onNodeWithText(str(R.string.dial_number)).performClick()
        rule.onNodeWithText(str(R.string.call)).assertIsNotEnabled()
        key("1").performClick()
        key("2").performClick()
        display().assertTextEquals("12")
        rule.onNodeWithText(str(R.string.call)).assertIsEnabled()
        rule.onNodeWithText(str(R.string.delete)).performClick()
        display().assertTextEquals("1")
        rule.onNodeWithText(str(R.string.delete)).performClick()
        rule.onNodeWithText(str(R.string.call)).assertIsNotEnabled()
    }

    @Test
    fun dialPadCallAsksForConfirmation() {
        show()
        rule.onNodeWithText(str(R.string.dial_number)).performClick()
        listOf("0", "3", "0", "5").forEach { key(it).performClick() }
        rule.onNodeWithText(str(R.string.call)).performClick()
        rule.onNodeWithText(str(R.string.cancel)).assertIsDisplayed()
        assertEquals(emptyList<CallPlan>(), calls)
    }

    @Test
    fun emergencyNumberSkipsConfirmation() {
        show()
        rule.onNodeWithText(str(R.string.dial_number)).performClick()
        listOf("1", "1", "2").forEach { key(it).performClick() }
        rule.onNodeWithText(str(R.string.call)).performClick()
        assertEquals(listOf<CallPlan>(CallPlan.OpenDialer("112")), calls)
        rule.onAllNodesWithText(str(R.string.cancel)).assertCountEquals(0)
    }

    @Test
    fun anEmergencyNumberRightAfterACallStillOpensTheDialer() {
        show()
        rule.onNodeWithText("Anna Beispiel").performClick()
        armDialog()
        rule.onNodeWithText(str(R.string.call)).performClick()
        // Well within the double-call guard.
        fakeTime += 100
        rule.onNodeWithText(str(R.string.dial_number)).performClick()
        listOf("1", "1", "2").forEach { key(it).performClick() }
        rule.onNodeWithText(str(R.string.call)).performClick()
        assertEquals(listOf(CallPlan.Direct("0301234567"), CallPlan.OpenDialer("112")), calls)
    }

    @Test
    fun anIgnoredSecondCallKeepsTheDialPadAndItsNumber() {
        homeSettings = homeSettings.copy(confirmBeforeCall = false)
        show()
        rule.onNodeWithText("Anna Beispiel").performClick()
        assertEquals(1, calls.size)
        fakeTime += 100
        rule.onNodeWithText(str(R.string.dial_number)).performClick()
        listOf("0", "3", "0", "5").forEach { key(it).performClick() }
        rule.onNodeWithText(str(R.string.call)).performClick()
        // Within the double-call guard: no call, and the dial pad stays with the typed number.
        assertEquals(1, calls.size)
        display().assertTextEquals("0305")
        fakeTime += Config.DOUBLE_CALL_GUARD_MILLIS
        rule.onNodeWithText(str(R.string.call)).performClick()
        assertEquals(CallPlan.Direct("0305"), calls.last())
    }

    @Test
    fun dialPadIsClearedAfterLeaving() {
        show()
        rule.onNodeWithText(str(R.string.dial_number)).performClick()
        key("7").performClick()
        rule.onNodeWithText(str(R.string.back)).performClick()
        rule.onNodeWithText(str(R.string.dial_number)).performClick()
        rule.onNodeWithText(str(R.string.call)).assertIsNotEnabled()
    }

    private fun openPin() {
        rule.mainClock.autoAdvance = true
        val clock = rule.onAllNodesWithText(":", substring = true)[0]
        clock.performTouchInput {
            down(center)
            advanceEventTime(3_200)
            up()
        }
    }

    private fun typePin(pin: String) {
        pin.forEach { key(it.toString()).performClick() }
        rule.onNodeWithText(str(R.string.pin_ok)).performClick()
    }

    private fun waitFor(text: String) {
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForTag(tag: String) {
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun openAdmin() {
        openPin()
        typePin("4711")
        waitFor(str(R.string.admin_section_device))
    }

    /** The top bar's back arrow of the admin and "Manage apps" screens. */
    private fun backArrow() = rule.onNodeWithTag("adminBack")

    /** Indicator nodes inside the row tagged [rowTag]. */
    private fun indicatorIn(rowTag: String, indicator: Indicator) = rule.onAllNodes(
        hasTestTag("indicator:${indicator.name}") and hasAnyAncestor(hasTestTag(rowTag)),
        useUnmergedTree = true,
    )

    /** All indicator nodes of one kind inside policy rows. */
    private fun policyIndicators(indicator: Indicator) = rule.onAllNodes(
        hasTestTag("indicator:${indicator.name}") and
            hasAnyAncestor(
                SemanticsMatcher("policy row") {
                    SemanticsProperties.TestTag in it.config &&
                        it.config[SemanticsProperties.TestTag].startsWith("policy:")
                },
            ),
        useUnmergedTree = true,
    )

    /** Expands the policy list ("Restrictions"); collapsed it shows only drifting rows. */
    private fun expandPolicies() {
        rule.onNodeWithTag("policyGroup").performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun statusSummary() = rule.onNodeWithTag("statusSummary", useUnmergedTree = true)

    private fun pluralStr(id: Int, n: Int) = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        .targetContext.resources.getQuantityString(id, n, n)

    @Test
    fun longPressOnClockOpensPinScreen() {
        show()
        openPin()
        rule.onNodeWithText(str(R.string.pin_title)).assertIsDisplayed()
        rule.onNodeWithTag("pinDisplay").assertTextEquals("")
    }

    @Test
    fun wrongPinStaysAndClearsInput() {
        show()
        openPin()
        typePin("1111")
        rule.onNodeWithText(str(R.string.pin_title)).assertIsDisplayed()
        rule.onNodeWithTag("pinDisplay").assertTextEquals("")
        rule.onNodeWithTag("pinMessage").assertTextEquals(str(R.string.pin_wrong).replace("%1\$d", "2"))
        rule.onAllNodesWithText(str(R.string.admin_title)).assertCountEquals(0)
    }

    @Test
    fun inputIsMasked() {
        show()
        openPin()
        key("4").performClick()
        key("7").performClick()
        rule.onNodeWithTag("pinDisplay").assertTextEquals("●●")
    }

    @Test
    fun threeWrongPinsLockUntilThePauseIsOver() {
        show()
        openPin()
        repeat(3) { typePin("0000") }
        rule.onNodeWithTag("pinMessage").assertTextEquals(pluralStr(R.plurals.pin_locked, 30))
        // Even the right PIN is refused during the pause.
        typePin("4711")
        rule.onAllNodesWithText(str(R.string.admin_title)).assertCountEquals(0)
        pinTime += 30_000
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        typePin("4711")
        waitFor(str(R.string.admin_section_device))
    }

    @Test
    fun rightPinShowsAdminScreen() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_title)).assertIsDisplayed()
        rule.onNodeWithTag("statusCard").assertIsDisplayed()
        expandPolicies()
        rule.onNodeWithText(str(R.string.policy_wifi)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.admin_open_settings)).performScrollTo().assertIsDisplayed()
        // Every section is there, in order.
        val sections = listOf(
            R.string.admin_status_title,
            R.string.admin_section_device,
            R.string.admin_section_apps,
            R.string.admin_section_volume,
            R.string.admin_section_config,
            R.string.admin_section_diagnostics,
            R.string.admin_section_release,
        ).map { rule.onNodeWithText(str(it)).fetchSemanticsNode().positionInRoot.y }
        assertEquals(sections.sorted(), sections)
        // "Remove Device Owner" is the last control of the list, under its own heading.
        val release = rule.onNodeWithText(str(R.string.admin_release)).fetchSemanticsNode().positionInRoot.y
        val events = rule.onNodeWithTag("eventsRow").fetchSemanticsNode().positionInRoot.y
        assertTrue(sections.last() < release && events < release)
        assertEquals(0, backend.mainThreadCalls)
    }

    @Test
    fun backFromAdminReturnsHomeAndAsksForPinAgain() {
        show()
        openAdmin()
        backArrow().performClick()
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
        openPin()
        rule.onNodeWithText(str(R.string.pin_title)).assertIsDisplayed()
        rule.onAllNodesWithText(str(R.string.admin_section_device)).assertCountEquals(0)
    }

    @Test
    fun maintenanceToggles() {
        show()
        openAdmin()
        val switch = rule.onNodeWithTag("maintenanceSwitch")
        switch.assertIsOff()
        rule.onNodeWithTag("maintenanceState", useUnmergedTree = true)
            .assertTextEquals(pluralStr(R.plurals.admin_maintenance_off, Config.MAINTENANCE_MINUTES))
        switch.performClick()
        waitFor(str(R.string.admin_maintenance_on).replace("%1\$d", "30"))
        switch.assertIsOn()
        switch.performClick()
        waitFor(pluralStr(R.plurals.admin_maintenance_off, Config.MAINTENANCE_MINUTES))
        switch.assertIsOff()
        assertEquals(0, backend.mainThreadCalls)
    }

    @Test
    fun openButtonsHandOverIntents() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_open_settings)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.admin_open_phone)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.admin_open_contacts)).performScrollTo().performClick()
        assertEquals(
            listOf(
                android.provider.Settings.ACTION_SETTINGS,
                android.content.Intent.ACTION_DIAL,
                android.content.Intent.ACTION_VIEW,
            ),
            opened.map { it.action },
        )
    }

    @Test
    fun releaseNeedsPinAndConfirmation() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_release)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.admin_release_pin_title)).assertIsDisplayed()
        typePin("4711")
        rule.onNodeWithText(str(R.string.admin_release_do)).assertIsDisplayed()
        assertEquals(0, backend.released)
        rule.onNodeWithText(str(R.string.admin_release_do)).performClick()
        waitFor(str(R.string.admin_release_done))
        waitForTag("noOwner")
        assertEquals(1, backend.released)
    }

    @Test
    fun buildHintBelongsToTheFixedValuesNotToThePinRow() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_config_maintenance)).performScrollTo()
        rule.onNodeWithText(str(R.string.admin_pin_change)).performScrollTo()
        // Unclipped bounds: rows scrolled out of view still have their real place in the column.
        fun bounds(text: String): androidx.compose.ui.geometry.Rect {
            val node = rule.onNodeWithText(text).fetchSemanticsNode()
            return androidx.compose.ui.geometry.Rect(node.positionInRoot, node.size.toSize())
        }
        val minRing = bounds(str(R.string.admin_config_min_ring))
        val pin = bounds(str(R.string.admin_pin_change))
        val editable = bounds(str(R.string.admin_config_low_battery))
        val title = bounds(str(R.string.admin_config_fixed_title))
        val hint = bounds(str(R.string.admin_config_hint))
        val firstValue = bounds(str(R.string.admin_config_maintenance))
        // The editable volume floor is not under the fixed heading; then the PIN row, the editable settings (the
        // charge hint last), the heading of the fixed values, the hint, and the first fixed value.
        val all = "minRing=$minRing pin=$pin editable=$editable title=$title hint=$hint value=$firstValue"
        assertTrue(all, minRing.bottom <= pin.top)
        assertTrue(all, pin.bottom <= editable.top)
        assertTrue(all, editable.bottom <= title.top)
        assertTrue(all, title.bottom <= hint.top)
        assertTrue(all, hint.bottom <= firstValue.top)
        assertTrue(all, title.height > 0 && hint.height > 0 && firstValue.height > 0)
    }

    @Test
    fun changedPinOpensTheAdminArea_andTheBuildPinStillDoes() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_pin_change)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.admin_pin_current)).assertIsDisplayed()
        typePin("4711")
        rule.onNodeWithText(str(R.string.admin_pin_new)).assertIsDisplayed()
        typePin("2580")
        rule.onNodeWithText(str(R.string.admin_pin_repeat)).assertIsDisplayed()
        typePin("2580")
        waitForTag("pinChangeResult")
        rule.onNodeWithTag("pinChangeResult").assertTextEquals(str(R.string.admin_pin_changed))
        rule.onNodeWithText(str(R.string.admin_title)).assertIsDisplayed()

        backArrow().performClick()
        openPin()
        typePin("2580")
        waitFor(str(R.string.admin_section_device))
        backArrow().performClick()
        openPin()
        typePin("4711")
        waitFor(str(R.string.admin_section_device))
    }

    @Test
    fun backDuringPinChangeReturnsToTheAdminListWithoutChange() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_pin_change)).performScrollTo().performClick()
        typePin("4711")
        rule.onNodeWithText(str(R.string.admin_pin_new)).assertIsDisplayed()
        pressBack()
        rule.waitForIdle()
        rule.onNodeWithText(str(R.string.admin_title)).assertIsDisplayed()
        rule.onAllNodesWithTag("pinChangeResult").assertCountEquals(0)
        backArrow().performClick()
        openPin()
        typePin("2580")
        rule.onNodeWithTag("pinMessage").assertTextEquals(str(R.string.pin_wrong).replace("%1\$d", "2"))
    }

    private fun realisticPolicy() = (1..14).map {
        PolicyResult("restriction:r$it", R.string.policy_wifi, PolicyResult.State.ACTIVE)
    }

    private fun pressBack() = rule.runOnUiThread { backDispatcher!!.onBackPressed() }

    @Test
    fun failedReleaseShowsStepsAtTopAndKeepsButton() {
        backend.policy = realisticPolicy()
        backend.releaseResult = ReleaseResult(
            false,
            listOf(PolicyResult("local_state", R.string.policy_release_local_state, PolicyResult.State.FAILED)),
        )
        show()
        openAdmin()
        // All rows open, so the list is long enough to scroll its top out of view.
        expandPolicies()
        rule.onNodeWithText(str(R.string.admin_release)).performScrollTo().performClick()
        typePin("4711")
        rule.onNodeWithText(str(R.string.admin_release_do)).performClick()
        waitFor(str(R.string.admin_release_failed))
        rule.onNodeWithText(str(R.string.admin_release_failed)).assertIsDisplayed()
        rule.onNodeWithText("• " + str(R.string.policy_release_local_state)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.admin_release)).assertExists()
    }

    @Test
    fun releasedWithFailedStepsSaysSoAtTop() {
        backend.policy = realisticPolicy()
        backend.releaseResult = ReleaseResult(
            true,
            listOf(PolicyResult("local_state", R.string.policy_release_local_state, PolicyResult.State.FAILED)),
        )
        show()
        openAdmin()
        // All rows open, so the list is long enough to scroll its top out of view.
        expandPolicies()
        rule.onNodeWithText(str(R.string.admin_release)).performScrollTo().performClick()
        typePin("4711")
        rule.onNodeWithText(str(R.string.admin_release_do)).performClick()
        waitFor(str(R.string.admin_release_done_with_failures))
        rule.onNodeWithText(str(R.string.admin_release_done_with_failures)).assertIsDisplayed()
        rule.onNodeWithText("• " + str(R.string.policy_release_local_state)).assertIsDisplayed()
    }

    @Test
    fun releaseWhenOwnerAlreadyGoneSaysSo() {
        backend.releaseResult = ReleaseResult(false, emptyList())
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_release)).performScrollTo().performClick()
        typePin("4711")
        backend.owner = false
        rule.onNodeWithText(str(R.string.admin_release_do)).performClick()
        waitFor(str(R.string.admin_release_already_gone))
        rule.onNodeWithText(str(R.string.admin_release_already_gone)).assertIsDisplayed()
    }

    @Test
    fun crashEscapeBannerOnlyForDeviceOwner() {
        backend.escaped = true
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_escape_banner)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.admin_escape_button)).assertIsDisplayed().performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText(str(R.string.admin_escape_button)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(1, backend.escapeEnds)
        assertEquals(0, backend.maintenanceEnds)
        assertEquals(0, backend.mainThreadCalls)
    }

    @Test
    fun maintenanceSwitchCannotEndTheCrashEscape() {
        // During the escape the switch is greyed out with its reason.
        backend.escaped = true
        backend.maintenanceUntil = 10 * 60_000L
        show()
        openAdmin()
        rule.onNodeWithTag("maintenanceSwitch").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("maintenanceState", useUnmergedTree = true)
            .assertTextEquals(str(R.string.admin_maintenance_escaped))
        rule.onNodeWithTag("maintenanceSwitch").performClick()
        rule.waitForIdle()
        assertEquals(0, backend.maintenanceEnds)
        assertTrue(backend.escaped)
    }

    @Test
    fun anEndThatIsNotStoredSaysSo() {
        // A failed commit leaves the escape on and the admin area says so.
        backend.escaped = true
        backend.endsStored = false
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_escape_button)).performScrollTo().performClick()
        waitFor(str(R.string.admin_end_not_saved))
        rule.onNodeWithText(str(R.string.admin_escape_banner)).assertExists()
        assertEquals(1, backend.escapeEnds)
    }

    @Test
    fun aStartThatIsNotStoredSaysSo() {
        // The switch does not silently bounce back.
        backend.startsStored = false
        show()
        openAdmin()
        rule.onNodeWithTag("maintenanceSwitch").performScrollTo().performClick()
        waitFor(str(R.string.admin_start_not_saved))
        assertEquals(0L, backend.maintenanceUntil)
    }

    @Test
    fun crashEscapeBannerHiddenWithoutDeviceOwner() {
        backend.escaped = true
        backend.owner = false
        show()
        openAdmin()
        rule.onAllNodesWithText(str(R.string.admin_escape_banner)).assertCountEquals(0)
        rule.onAllNodesWithText(str(R.string.admin_escape_button)).assertCountEquals(0)
    }

    @Test
    fun failedOpenShowsMessage() {
        openSucceeds = false
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_open_settings)).performScrollTo().performClick()
        rule.onNodeWithTag("openFailed").assertIsDisplayed()
        openSucceeds = true
        rule.onNodeWithText(str(R.string.admin_open_settings)).performClick()
        rule.onAllNodesWithTag("openFailed").assertCountEquals(0)
    }

    @Test
    fun failedOpenFarDownIsVisibleWithoutScrolling() {
        backend.policy = realisticPolicy()
        openSucceeds = false
        show()
        openAdmin()
        // All rows open, so the list is long enough to scroll its top out of view.
        expandPolicies()
        rule.onNodeWithText(str(R.string.admin_open_contacts)).performScrollTo().performClick()
        rule.onNodeWithTag("openFailed").assertIsDisplayed()
    }

    @Test
    fun backInReleaseStepsReturnsToAdminNotHome() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_release)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.admin_release_pin_title)).assertIsDisplayed()
        pressBack()
        rule.onNodeWithText(str(R.string.admin_title)).assertExists()
        rule.onNodeWithText(str(R.string.admin_release)).performScrollTo().performClick()
        typePin("4711")
        rule.onNodeWithText(str(R.string.admin_release_do)).assertIsDisplayed()
        pressBack()
        rule.onNodeWithText(str(R.string.admin_title)).assertExists()
        // Back from the idle admin step goes home.
        pressBack()
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
    }

    @Test
    fun backAndBackButtonAreIgnoredWhileBusy() {
        // Right after opening, the first snapshot is still loading: busy.
        val gate = java.util.concurrent.CountDownLatch(1)
        val slow = object : AdminBackend by backend {
            override fun snapshot(): AdminSnapshot {
                gate.await()
                return backend.snapshot()
            }
        }
        rule.setContent {
            backDispatcher =
                androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            dev.eldershell.app.ui.AdminScreen(
                backend = slow,
                pinChecker = pinChecker,
                onOpen = { true },
                onManageApps = {},
                onBack = { calls += CallPlan.Invalid },
            )
        }
        rule.onNodeWithText(str(R.string.admin_wait)).assertIsDisplayed()
        backArrow().assertIsNotEnabled()
        // The screen's own BackHandler consumes Back while busy; onBack must not run.
        pressBack()
        assertEquals(emptyList<CallPlan>(), calls)
        gate.countDown()
        waitFor(str(R.string.admin_section_device))
        backArrow().assertIsEnabled()
        backArrow().performClick()
        assertEquals(listOf<CallPlan>(CallPlan.Invalid), calls)
    }

    @Test
    fun notInstalledManagedAppIsNeutralNotRed() {
        backend.policy = listOf(
            PolicyResult(
                "uninstall_blocked:org.example.missing",
                R.string.policy_uninstall_app,
                PolicyResult.State.INACTIVE,
                labelArg = "Signal",
            ),
            PolicyResult("restriction:no_wifi", R.string.policy_wifi, PolicyResult.State.INACTIVE),
        )
        backend.missing = setOf("org.example.missing")
        show()
        openAdmin()
        expandPolicies()
        // Only the missing app is "not applicable"; a real inactive restriction stays drift.
        indicatorIn("policy:uninstall_blocked:org.example.missing", Indicator.NOT_APPLICABLE).assertCountEquals(1)
        indicatorIn("policy:restriction:no_wifi", Indicator.DRIFT).assertCountEquals(1)
        policyIndicators(Indicator.DRIFT).assertCountEquals(1)
        statusSummary().assertTextEquals(pluralStr(R.plurals.admin_drift_count, 1))
    }

    @Test
    fun mixedPolicyStatesHighlightAndCountDrift() {
        backend.policy = listOf(
            PolicyResult("restriction:no_wifi", R.string.policy_wifi, PolicyResult.State.ACTIVE),
            PolicyResult("restriction:no_airplane_mode", R.string.policy_airplane_mode, PolicyResult.State.INACTIVE),
            PolicyResult("home", R.string.policy_home, PolicyResult.State.FAILED),
            // Reads INACTIVE on a healthy device: it is no row and no drift.
            PolicyResult("crash_escape", R.string.policy_crash_escape, PolicyResult.State.INACTIVE),
        )
        show()
        openAdmin()
        statusSummary().assertTextEquals(pluralStr(R.plurals.admin_drift_count, 2))
        expandPolicies()
        indicatorIn("policy:restriction:no_wifi", Indicator.OK).assertCountEquals(1)
        indicatorIn("policy:restriction:no_airplane_mode", Indicator.DRIFT).assertCountEquals(1)
        indicatorIn("policy:home", Indicator.DRIFT).assertCountEquals(1)
        policyIndicators(Indicator.DRIFT).assertCountEquals(2)
        // Never colour alone: the word is in the row.
        rule.onNode(hasTestTag("indicator:DRIFT") and hasAnyAncestor(hasTestTag("policy:home")), useUnmergedTree = true)
            .assertTextEquals(
                str(R.string.status_drift) + " · " + str(R.string.admin_desired_actual)
                    .replace("%1\$s", str(R.string.admin_policy_on))
                    .replace("%2\$s", str(R.string.admin_policy_unreadable)),
            )
        rule.onAllNodesWithText(str(R.string.policy_crash_escape)).assertCountEquals(0)
    }

    @Test
    fun healthyDeviceSaysAllAsConfigured() {
        backend.policy =
            realisticPolicy() + PolicyResult("crash_escape", R.string.policy_crash_escape, PolicyResult.State.INACTIVE)
        show()
        openAdmin()
        statusSummary().assertTextEquals(str(R.string.admin_drift_none))
        rule.onAllNodesWithTag("statusNote", useUnmergedTree = true).assertCountEquals(0)
        // Collapsed and healthy: no policy row at all, but the group says how many hold.
        policyIndicators(Indicator.OK).assertCountEquals(0)
        rule.onNode(
            hasText(str(R.string.admin_policy_group_count).replace("%1\$d", "14").replace("%2\$d", "14")),
            useUnmergedTree = true,
        )
            .assertExists()
        expandPolicies()
        policyIndicators(Indicator.DRIFT).assertCountEquals(0)
        policyIndicators(Indicator.OK).assertCountEquals(14)
    }

    @Test
    fun maintenancePausesInsteadOfDrift() {
        backend.maintenanceUntil = 10 * 60_000L
        backend.policy = listOf(
            PolicyResult("restriction:no_wifi", R.string.policy_wifi, PolicyResult.State.INACTIVE),
            PolicyResult("restriction:no_airplane_mode", R.string.policy_airplane_mode, PolicyResult.State.INACTIVE),
            PolicyResult("home", R.string.policy_home, PolicyResult.State.ACTIVE),
        )
        show()
        openAdmin()
        rule.onNodeWithTag("maintenanceSwitch").assertIsOn()
        // Paused rows are no drift: collapsed they are hidden, the card says all is fine plus a neutral note.
        policyIndicators(Indicator.PAUSED_MAINTENANCE).assertCountEquals(0)
        statusSummary().assertTextEquals(str(R.string.admin_drift_none))
        rule.onNodeWithTag("statusNote", useUnmergedTree = true)
            .assertTextEquals(str(R.string.admin_status_maintenance).replace("%1\$d", "10"))
        expandPolicies()
        policyIndicators(Indicator.PAUSED_MAINTENANCE).assertCountEquals(2)
        policyIndicators(Indicator.DRIFT).assertCountEquals(0)
        indicatorIn("policy:home", Indicator.OK).assertCountEquals(1)
    }

    @Test
    fun maintenanceDoesNotExcuseItemsItDoesNotLift() {
        backend.maintenanceUntil = 10 * 60_000L
        backend.policy = listOf(
            PolicyResult("restriction:no_wifi", R.string.policy_wifi, PolicyResult.State.INACTIVE),
            PolicyResult("home", R.string.policy_home, PolicyResult.State.INACTIVE),
        )
        show()
        openAdmin()
        // Collapsed, the drifting row stays visible; the paused one is hidden.
        indicatorIn("policy:home", Indicator.DRIFT).assertCountEquals(1)
        policyIndicators(Indicator.PAUSED_MAINTENANCE).assertCountEquals(0)
        statusSummary().assertTextEquals(pluralStr(R.plurals.admin_drift_count, 1))
        expandPolicies()
        policyIndicators(Indicator.PAUSED_MAINTENANCE).assertCountEquals(1)
        indicatorIn("policy:home", Indicator.DRIFT).assertCountEquals(1)
    }

    @Test
    fun guardRestartRunsOffTheMainThread() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_guard_restart)).performScrollTo().performClick()
        rule.waitUntil(5_000) { backend.restarts == 1 }
        assertEquals(0, backend.mainThreadCalls)
    }

    @Test
    fun noOwnerShowsHint() {
        backend.owner = false
        backend.policy = listOf(
            PolicyResult("restriction:no_wifi", R.string.policy_wifi, PolicyResult.State.NOT_DEVICE_OWNER),
            PolicyResult("home", R.string.policy_home, PolicyResult.State.NOT_DEVICE_OWNER),
        )
        show()
        openAdmin()
        rule.onNodeWithTag("noOwner").assertIsDisplayed()
        rule.onAllNodesWithText(str(R.string.admin_release)).assertCountEquals(0)
        // No Device Owner is information, not drift: neutral note in the card, no maintenance switch.
        statusSummary().assertTextEquals(str(R.string.admin_drift_none))
        rule.onNodeWithTag("statusNote", useUnmergedTree = true).assertTextEquals(str(R.string.admin_status_no_owner))
        rule.onAllNodesWithTag("maintenanceSwitch").assertCountEquals(0)
        policyIndicators(Indicator.NO_DEVICE_OWNER).assertCountEquals(0)
        // Expanded, the rows say "kein Device Owner" and none is drift.
        expandPolicies()
        policyIndicators(Indicator.NO_DEVICE_OWNER).assertCountEquals(2)
        policyIndicators(Indicator.DRIFT).assertCountEquals(0)
    }

    @Test
    fun statusCardCountsDriftFromEveryAreaAndNamesIt() {
        backend.policy = listOf(
            PolicyResult("restriction:no_wifi", R.string.policy_wifi, PolicyResult.State.INACTIVE),
            PolicyResult("home", R.string.policy_home, PolicyResult.State.ACTIVE),
        )
        backend.guard = dev.eldershell.app.guard.GuardStatus(
            running = false,
            deferredForCall = false,
            policyAccess = true,
            notificationsAllowed = true,
            record = dev.eldershell.app.guard.GuardRecord.Snapshot(null, null, null, null, null),
        )
        backend.volumes =
            VolumeStatus(
                ring = 2,
                ringMax = 7,
                ringMinimum = 5,
                notification = 6,
                notificationMax = 7,
                notificationMinimum = 5,
            )
        backend.diagnostics = Diagnostics(
            permissions = listOf("android.permission.READ_CONTACTS" to true, "android.permission.CALL_PHONE" to false),
            versionName = "9.9",
            versionCode = 99,
            debuggable = true,
            testOnly = false,
            androidRelease = "15",
            sdkInt = 35,
        )
        show()
        openAdmin()
        statusSummary().assertTextEquals(pluralStr(R.plurals.admin_drift_count, 4))
        fun item(tag: String, name: String, area: Int) = rule.onNodeWithTag("statusItem:$tag", useUnmergedTree = true)
            .assertTextEquals("• " + str(R.string.admin_status_item).replace("%1\$s", name).replace("%2\$s", str(area)))
        item("POLICY:restriction:no_wifi", str(R.string.policy_wifi), R.string.admin_area_policy)
        item("PERMISSION:android.permission.CALL_PHONE", str(R.string.admin_perm_call), R.string.admin_area_permission)
        item("GUARD:guard", str(R.string.admin_guard), R.string.admin_area_volume)
        item("VOLUME:ring", str(R.string.admin_volume_ring), R.string.admin_area_volume)
        rule.onAllNodes(
            SemanticsMatcher("status item") {
                SemanticsProperties.TestTag in it.config &&
                    it.config[SemanticsProperties.TestTag].startsWith("statusItem:")
            },
            useUnmergedTree = true,
        ).assertCountEquals(4)
        rule.onAllNodesWithTag("statusNote", useUnmergedTree = true).assertCountEquals(0)
        // The card sits above the device section.
        assertTrue(
            rule.onNodeWithTag("statusCard").fetchSemanticsNode().positionInRoot.y <
                rule.onNodeWithText(str(R.string.admin_section_device)).fetchSemanticsNode().positionInRoot.y,
        )
    }

    @Test
    fun missingNotificationAccessIsPermissionDriftWithDiagnosticsRowAndOpenRow() {
        backend.listenerAccess = false
        show()
        openAdmin()
        statusSummary().assertTextEquals(pluralStr(R.plurals.admin_drift_count, 1))
        rule.onNodeWithTag("statusItem:PERMISSION:notification_listener", useUnmergedTree = true).assertTextEquals(
            "• " + str(R.string.admin_status_item).replace("%1\$s", str(R.string.admin_perm_listener))
                .replace("%2\$s", str(R.string.admin_area_permission)),
        )
        rule.onNodeWithTag("permission:notification_listener").performScrollTo()
        indicatorIn("permission:notification_listener", Indicator.DRIFT).assertCountEquals(1)
        rule.onNodeWithText(str(R.string.admin_open_listener_settings)).performScrollTo().performClick()
        assertEquals(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, opened.last().action)
        // The configuration shows the marker switches read-only.
        rule.onNodeWithText(str(R.string.admin_config_missed_calls)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.admin_config_signal_marker)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(pluralStr(R.plurals.admin_config_hours, 48)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun grantedNotificationAccessIsNoDrift() {
        backend.listenerAccess = true
        show()
        openAdmin()
        statusSummary().assertTextEquals(str(R.string.admin_drift_none))
        rule.onNodeWithTag("permission:notification_listener").performScrollTo()
        indicatorIn("permission:notification_listener", Indicator.OK).assertCountEquals(1)
    }

    @Test
    fun collapsedPolicyListShowsOnlyDriftAndExpandsToAll() {
        backend.policy = listOf(
            PolicyResult("restriction:no_wifi", R.string.policy_wifi, PolicyResult.State.ACTIVE),
            PolicyResult("restriction:no_airplane_mode", R.string.policy_airplane_mode, PolicyResult.State.INACTIVE),
            PolicyResult("home", R.string.policy_home, PolicyResult.State.FAILED),
            PolicyResult(
                "uninstall_blocked:org.example.missing",
                R.string.policy_uninstall_app,
                PolicyResult.State.INACTIVE,
                labelArg = "Signal",
            ),
        )
        backend.missing = setOf("org.example.missing")
        show()
        openAdmin()
        val group = rule.onNodeWithTag("policyGroup")
        group.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, str(R.string.admin_collapsed)))
        rule.onNode(
            hasText(str(R.string.admin_policy_group_count).replace("%1\$d", "1").replace("%2\$d", "4")),
            useUnmergedTree = true,
        )
            .assertExists()
        policyIndicators(Indicator.DRIFT).assertCountEquals(2)
        policyIndicators(Indicator.OK).assertCountEquals(0)
        policyIndicators(Indicator.NOT_APPLICABLE).assertCountEquals(0)
        expandPolicies()
        group.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, str(R.string.admin_expanded)))
        policyIndicators(Indicator.DRIFT).assertCountEquals(2)
        policyIndicators(Indicator.OK).assertCountEquals(1)
        policyIndicators(Indicator.NOT_APPLICABLE).assertCountEquals(1)
        // The maintenance switch and the release button are outside the collapsible part.
        rule.onNodeWithTag("maintenanceSwitch").assertExists()
        rule.onNodeWithText(str(R.string.admin_release)).assertExists()
        expandPolicies()
        policyIndicators(Indicator.OK).assertCountEquals(0)
        policyIndicators(Indicator.DRIFT).assertCountEquals(2)
    }

    @Test
    fun volumeAndDiagnosticsShowDesiredAndActual() {
        backend.guard = dev.eldershell.app.guard.GuardStatus(
            running = true,
            deferredForCall = true,
            policyAccess = false,
            notificationsAllowed = true,
            record = dev.eldershell.app.guard.GuardRecord.Snapshot(
                lastCorrection = "ring",
                lastCorrectionAgoMillis = 5 * 60_000L,
                failedCorrection = "dnd:SecurityException",
                failedCorrectionAgoMillis = null,
                setupFailure = null,
            ),
        )
        backend.volumes =
            VolumeStatus(
                ring = 2,
                ringMax = 7,
                ringMinimum = 5,
                notification = 6,
                notificationMax = 7,
                notificationMinimum = 5,
            )
        backend.diagnostics = Diagnostics(
            permissions = listOf(
                "android.permission.READ_CONTACTS" to true,
                "android.permission.CALL_PHONE" to false,
            ),
            versionName = "9.9",
            versionCode = 99,
            debuggable = true,
            testOnly = true,
            androidRelease = "15",
            sdkInt = 35,
        )
        show()
        openAdmin()
        // Paused for a call: the guard and the low ring volume are paused, not drift.
        rule.onNodeWithTag("guardState").performScrollTo()
        indicatorIn("guardState", Indicator.PAUSED_CALL).assertCountEquals(1)
        rule.onNodeWithText(str(R.string.admin_volume_ring)).performScrollTo()
        rule.onAllNodes(hasTestTag("indicator:PAUSED_CALL"), useUnmergedTree = true).assertCountEquals(2)
        rule.onNode(
            hasText(str(R.string.admin_volume_value, 5, 7, 2, 7), substring = true),
            useUnmergedTree = true,
        ).assertExists()
        rule.onAllNodes(hasTestTag("indicator:FAILED"), useUnmergedTree = true).assertCountEquals(1)
        // Missing permissions are drift.
        indicatorIn("permission:READ_CONTACTS", Indicator.OK).assertCountEquals(1)
        indicatorIn("permission:CALL_PHONE", Indicator.DRIFT).assertCountEquals(1)
        indicatorIn("permission:ACCESS_NOTIFICATION_POLICY", Indicator.DRIFT).assertCountEquals(1)
        rule.onNodeWithText(str(R.string.admin_diag_version_value).replace("%1\$s", "9.9").replace("%2\$d", "99"))
            .performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("debug, testOnly").assertExists()
    }

    @Test
    fun callVolumeShowsDesiredActualAndFailure() {
        backend.callVolume = CallVolumeStatus(
            enabled = true,
            volume = 3,
            max = 7,
            target = 6,
            floor = 5,
            inCall = false,
            gaveUp = false,
            record = dev.eldershell.app.guard.CallVolumeRecord.Snapshot(
                lastCorrection = "call_start",
                lastCorrectionAgoMillis = 10 * 60_000L,
                failedCorrection = "call:unstable",
                failedCorrectionAgoMillis = 2 * 60_000L,
            ),
        )
        show()
        openAdmin()
        rule.onNodeWithTag("callVolume").performScrollTo()
        // A failure from the last call stays drift until a correction works again.
        indicatorIn("callVolume", Indicator.DRIFT).assertCountEquals(1)
        rule.onNode(
            hasText(str(R.string.admin_volume_call_value, 6, 5, 7, 3), substring = true),
            useUnmergedTree = true,
        ).assertExists()
        rule.onNodeWithText(str(R.string.admin_volume_call_failed)).performScrollTo().assertIsDisplayed()
        rule.onNode(
            hasText(str(R.string.admin_volume_call_unstable), substring = true),
            useUnmergedTree = true,
        ).assertExists()
    }

    @Test
    fun confirmButtonIsDisabledUntilArmed() {
        show()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Anna Beispiel").performClick()
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText(str(R.string.call)).assertIsNotEnabled()
        rule.mainClock.advanceTimeBy(Config.CONFIRM_ARM_DELAY_MILLIS + 100)
        rule.onNodeWithText(str(R.string.call)).assertIsEnabled()
        rule.mainClock.autoAdvance = true
    }

    @Test
    fun secondCallWithinGuardIsIgnored() {
        show()
        rule.onNodeWithText("Anna Beispiel").performClick()
        armDialog()
        rule.onNodeWithText(str(R.string.call)).performClick()
        assertEquals(1, calls.size)
        // Back on home right after the call; a quick second call is dropped.
        fakeTime += Config.DOUBLE_CALL_GUARD_MILLIS - 100
        rule.onNodeWithText("Bernd Muster").performClick()
        armDialog()
        rule.onNodeWithText(str(R.string.call)).performClick()
        assertEquals(1, calls.size)
        fakeTime += 200
        rule.onNodeWithText("Bernd Muster").performClick()
        armDialog()
        rule.onNodeWithText(str(R.string.call)).performClick()
        assertEquals(2, calls.size)
    }

    @Test
    fun callReturnsToHomeScreen() {
        show()
        rule.onNodeWithText(str(R.string.all_contacts)).performClick()
        rule.onNodeWithText("Clara Test").performClick()
        armDialog()
        rule.onNodeWithText(str(R.string.call)).performClick()
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
    }

    @Test
    fun deniedRepositoryFallsBackToPermissionState() {
        show(denied = true)
        rule.onNodeWithText(str(R.string.home_permission_button)).assertIsDisplayed()
        assertEquals(1, permissionLost)
        rule.onAllNodesWithText(str(R.string.home_no_favourites)).assertCountEquals(0)
    }

    @Test
    fun allContactsWithoutPermissionShowsButtonNotEmptyMessage() {
        show(granted = false)
        rule.onNodeWithText(str(R.string.all_contacts)).performClick()
        rule.onNodeWithText(str(R.string.home_permission_button)).assertIsDisplayed()
        rule.onAllNodesWithText(str(R.string.all_contacts_empty)).assertCountEquals(0)
    }

    @Test
    fun veryLongNameIsShownOnTileAndRow() {
        val long =
            Contact(9, "Maximilian-Alexander Freiherr von und zu Hohenlohe-Schillingsfürst-Langbehn", "0309999999")
        show(favs = listOf(long, anna), everyone = listOf(long, anna))
        rule.onNodeWithText(long.name).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.all_contacts)).performClick()
        rule.onNodeWithText(long.name).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.back)).assertIsDisplayed()
    }

    @Test
    fun manyFavouritesKeepBottomButtonsVisible() {
        val many = (1L..12L).map { Contact(it, "Kontakt Nummer $it", "030000$it") }
        show(favs = many, everyone = many)
        rule.onNodeWithText(str(R.string.all_contacts)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.app_signal)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.apps)).assertIsDisplayed()
    }

    @Test
    fun newlyStarredContactAppearsAfterExistingTiles() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("favourite_order_test", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val order = FavouriteOrderStore(prefs)
        val repository = FakeRepository(listOf(bernd, clara), listOf(anna, bernd, clara))
        var reload by mutableStateOf(0)
        try {
            rule.setContent {
                AppRoot(
                    repository = repository,
                    permissionsGranted = true,
                    homeAppButton = homeApp,
                    appButtons = appsPage,
                    reloadKey = reload,
                    homeSignal = 0,
                    favouriteOrder = order,
                    onRequestPermissions = {},
                    onCall = {},
                    onLaunchApp = {},
                    onOpenSystemApp = { true },
                    adminBackend = backend,
                    pinChecker = pinChecker,
                )
            }
            waitFor("Clara Test")
            // Anna is starred; the repository lists favourites alphabetically, so she comes first there.
            repository.favs = listOf(anna, bernd, clara)
            rule.runOnIdle { reload++ }
            waitFor("Anna Beispiel")
            val annaBounds = rule.onNodeWithText("Anna Beispiel").fetchSemanticsNode().boundsInRoot
            val berndBounds = rule.onNodeWithText("Bernd Muster").fetchSemanticsNode().boundsInRoot
            val claraBounds = rule.onNodeWithText("Clara Test").fetchSemanticsNode().boundsInRoot
            // Two columns: Bernd, Clara in the first row as before, Anna below Bernd.
            assertEquals(berndBounds.top, claraBounds.top)
            assertTrue(berndBounds.left < claraBounds.left)
            assertTrue(annaBounds.top > berndBounds.top)
            assertEquals(berndBounds.left, annaBounds.left)
        } finally {
            prefs.edit().clear().commit()
        }
    }

    private val reload = androidx.compose.runtime.mutableIntStateOf(0)
    private val grantedNow = mutableStateOf(true)

    private fun showScripted(repository: ContactsRepository) {
        rule.setContent {
            AppRoot(
                repository = repository,
                permissionsGranted = grantedNow.value,
                homeAppButton = homeApp,
                appButtons = appsPage,
                reloadKey = reload.intValue,
                homeSignal = 0,
                onRequestPermissions = {},
                onCall = {},
                onLaunchApp = {},
                onOpenSystemApp = { true },
                adminBackend = backend,
                pinChecker = pinChecker,
            )
        }
    }

    @Test
    fun unavailableProviderOnFirstLoadIsRetried() {
        val repository = ScriptedRepository(listOf(anna), listOf(anna)).apply { unavailable = 2 }
        showScripted(repository)
        rule.onAllNodesWithText("Anna Beispiel").assertCountEquals(0)
        rule.mainClock.advanceTimeBy(3_500)
        waitFor("Anna Beispiel")
        assertEquals(3, repository.reads)
    }

    @Test
    fun unavailableProviderRetriesAreBounded() {
        val repository = ScriptedRepository(listOf(anna), listOf(anna)).apply { unavailable = 100 }
        showScripted(repository)
        rule.mainClock.advanceTimeBy(60_000)
        rule.waitForIdle()
        assertEquals(5, repository.reads)
        rule.onAllNodesWithText(str(R.string.home_no_favourites)).assertCountEquals(0)
    }

    @Test
    fun unavailableProviderLaterKeepsWhatIsShown() {
        val repository = ScriptedRepository(listOf(anna), listOf(anna))
        showScripted(repository)
        waitFor("Anna Beispiel")
        repository.unavailable = 100
        rule.runOnIdle { reload.intValue++ }
        rule.mainClock.advanceTimeBy(60_000)
        rule.waitForIdle()
        // No retries: one failed read, and Anna stays.
        assertEquals(2, repository.reads)
        rule.onNodeWithText("Anna Beispiel").assertIsDisplayed()
    }

    @Test
    fun grantingPermissionDoesNotFlashTheNoFavouritesHint() {
        grantedNow.value = false
        val repository = ScriptedRepository(emptyList(), emptyList())
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        repository.gate = gate
        showScripted(repository)
        rule.onNodeWithText(str(R.string.home_permission_button)).assertIsDisplayed()
        rule.runOnIdle { grantedNow.value = true }
        rule.waitUntil(5_000) { repository.reads == 1 }
        rule.onAllNodesWithText(str(R.string.home_no_favourites)).assertCountEquals(0)
        rule.onAllNodesWithText(str(R.string.home_permission_button)).assertCountEquals(0)
        // Release the held read: now the empty result is real and the hint shows.
        rule.runOnIdle { gate.complete(Unit) }
        waitFor(str(R.string.home_no_favourites))
    }

    @Test
    fun loadsDoNotOverlapAndTheNewestWins() {
        val repository = ScriptedRepository(listOf(anna), listOf(anna, clara))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        repository.gate = gate
        showScripted(repository)
        rule.waitUntil(5_000) { repository.reads == 1 }
        // Clara is starred while the first read still runs; a reload starts.
        repository.favs = listOf(anna, clara)
        rule.runOnIdle { reload.intValue++ }
        rule.waitForIdle()
        assertEquals(1, repository.reads)
        rule.runOnIdle { gate.complete(Unit) }
        waitFor("Clara Test")
        rule.waitForIdle()
        rule.onNodeWithText("Clara Test").assertIsDisplayed()
        assertEquals(1, repository.maxActive)
        assertEquals(2, repository.reads)
    }

    // --- Managed apps ---

    private fun openManageApps() {
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_manage_apps)).performScrollTo().performClick()
        waitFor("Alpha")
    }

    private fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    private fun toggleApp(label: String, expectedStored: Int) {
        rule.onNodeWithText(label).performClick()
        rule.waitUntil(5_000) { managedApps.stored.size == expectedStored }
        rule.waitForIdle()
    }

    private fun appRow(pkg: String) = rule.onNodeWithTag("app:$pkg")

    @Test
    fun managedAppsAppearAfterFixedOnesInAddOrder() {
        show()
        openManageApps()
        toggleApp("Gamma", 1)
        toggleApp("Alpha", 2)
        toggleApp("Beta", 3)
        backArrow().performClick()
        backArrow().performClick()
        rule.onNodeWithText(str(R.string.apps)).performClick()
        val order =
            listOf(str(R.string.app_camera), str(R.string.app_gallery), "Gamma", "Alpha", "Beta").map { top(it) }
        assertEquals(order.sorted(), order)
        assertEquals(5, order.toSet().size)
        rule.onNodeWithText("Gamma").assertIsEnabled().performClick()
        assertEquals("launch:org.example.gamma", opened.last().action)
    }

    @Test
    fun removingAnAppKeepsTheOthersInPlace() {
        managedApps.stored = listOf(ManagedApp("org.example.alpha", "Alpha"), ManagedApp("org.example.beta", "Beta"))
        show()
        openManageApps()
        toggleApp("Alpha", 1)
        backArrow().performClick()
        backArrow().performClick()
        rule.onNodeWithText(str(R.string.apps)).performClick()
        rule.onAllNodesWithText("Alpha").assertCountEquals(0)
        rule.onNodeWithText("Beta").assertIsDisplayed()
        assertTrue(top(str(R.string.app_gallery)) < top("Beta"))
    }

    @Test
    fun notInstalledManagedAppIsShownDisabledOnAppsPage() {
        managedApps.stored = listOf(
            ManagedApp("org.example.gone", "Verschwunden"),
            ManagedApp("org.example.beta", "Beta"),
        )
        show()
        rule.onNodeWithText(str(R.string.apps)).performClick()
        rule.onNodeWithText("Verschwunden").assertIsNotEnabled()
        rule.onNodeWithText("Beta").assertIsEnabled()
        assertTrue(top(str(R.string.app_gallery)) < top("Verschwunden"))
        assertTrue(top("Verschwunden") < top("Beta"))
    }

    @Test
    fun manageScreenShowsStatusAndToggles() {
        managedApps.stored =
            listOf(ManagedApp("org.example.beta", "Beta"), ManagedApp("org.example.gone", "Verschwunden"))
        show()
        openManageApps()
        // Alpha and Gamma are off, Beta is on, the missing one is on and says so.
        appRow("org.example.alpha").assertIsOff()
        appRow("org.example.gamma").assertIsOff()
        appRow("org.example.beta").assertIsOn()
        appRow("org.example.gone").assertIsOn()
        rule.onNodeWithText(
            "org.example.gone · " + str(R.string.manage_apps_not_installed),
            useUnmergedTree = true,
        ).assertExists()
        rule.onNodeWithText("org.example.alpha", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("manageCount").assertTextEquals(
            str(R.string.manage_apps_summary, 2),
        )
        // Apps on the page first (the missing one among them), then the rest, each group by label.
        val order = listOf("Beta", "Verschwunden", "Alpha", "Gamma").map { top(it) }
        assertEquals(order.sorted(), order)
        toggleApp("Alpha", 3)
        appRow("org.example.alpha").assertIsOn()
        // Switched off, the missing app stays in place until the list is loaded again.
        toggleApp("Verschwunden", 2)
        appRow("org.example.gone").assertIsOff()
        toggleApp("Alpha", 1)
        appRow("org.example.alpha").assertIsOff()
        assertEquals(listOf("org.example.beta"), managedApps.stored.map { it.packageName })
        assertEquals(0, managedApps.mainThreadCalls)
    }

    @Test
    fun manageScreenListsEnabledAppsFirstAtLoad() {
        managedApps.stored = listOf(ManagedApp("org.example.gamma", "Gamma"))
        show()
        openManageApps()
        val order = listOf("Gamma", "Alpha", "Beta").map { top(it) }
        assertEquals(order.sorted(), order)
    }

    @Test
    fun togglingDoesNotReorderUntilReopened() {
        show()
        openManageApps()
        toggleApp("Gamma", 1)
        toggleApp("Alpha", 2)
        toggleApp("Alpha", 1)
        // Nothing moved under the finger.
        val before = listOf("Alpha", "Beta", "Gamma").map { top(it) }
        assertEquals(before.sorted(), before)
        backArrow().performClick()
        rule.onNodeWithText(str(R.string.admin_manage_apps)).performScrollTo().performClick()
        waitFor("Alpha")
        // Loaded again: the enabled one comes first.
        val after = listOf("Gamma", "Alpha", "Beta").map { top(it) }
        assertEquals(after.sorted(), after)
    }

    @Test
    fun onlyEnabledChipShowsEnabledAppsAndKeepsSwitchedOffRows() {
        managedApps.stored = listOf(ManagedApp("org.example.beta", "Beta"), ManagedApp("org.example.gamma", "Gamma"))
        show()
        openManageApps()
        val chip = rule.onNodeWithTag("onlyEnabled")
        chip.performClick()
        chip.assertIsSelected()
        appRow("org.example.beta").assertIsOn()
        appRow("org.example.gamma").assertIsOn()
        rule.onAllNodesWithTag("app:org.example.alpha").assertCountEquals(0)
        // Switched off under the chip: stays visible and off.
        toggleApp("Beta", 1)
        appRow("org.example.beta").assertIsDisplayed().assertIsOff()
        // Applying the chip again drops it.
        chip.performClick()
        chip.assertIsNotSelected()
        appRow("org.example.alpha").assertIsDisplayed()
        chip.performClick()
        rule.onAllNodesWithTag("app:org.example.beta").assertCountEquals(0)
        appRow("org.example.gamma").assertIsDisplayed()
        assertEquals(0, managedApps.mainThreadCalls)
    }

    @Test
    fun onlyEnabledChipCombinesWithSearch() {
        managedApps.stored = listOf(ManagedApp("org.example.alpha", "Alpha"), ManagedApp("org.example.beta", "Beta"))
        show()
        openManageApps()
        rule.onNodeWithTag("onlyEnabled").performClick()
        rule.onNodeWithTag("appSearch").performTextInput("alp")
        appRow("org.example.alpha").assertIsDisplayed()
        rule.onAllNodesWithTag("app:org.example.beta").assertCountEquals(0)
        rule.onNodeWithTag("appSearch").performTextClearance()
        // Gamma exists but is not enabled.
        rule.onNodeWithTag("appSearch").performTextInput("gam")
        rule.onNodeWithTag("noMatch").assertTextEquals(
            str(R.string.manage_apps_no_enabled_match).replace("%1\$s", "gam"),
        )
        rule.onAllNodesWithTag("app:org.example.gamma").assertCountEquals(0)
        rule.onNodeWithTag("onlyEnabled").performClick()
        appRow("org.example.gamma").assertIsDisplayed()
        rule.onAllNodesWithTag("noMatch").assertCountEquals(0)
    }

    @Test
    fun onlyEnabledChipWithoutEnabledAppsSaysSo() {
        show()
        openManageApps()
        rule.onNodeWithTag("onlyEnabled").performClick()
        rule.onNodeWithTag("noMatch").assertTextEquals(str(R.string.manage_apps_none_enabled))
        rule.onAllNodesWithTag("app:org.example.alpha").assertCountEquals(0)
    }

    @Test
    fun appIconsLoadOffTheMainThreadWithPlaceholder() {
        show()
        openManageApps()
        rule.waitUntil(5_000) { managedApps.iconRequests.get() >= 3 }
        rule.waitForIdle()
        assertEquals(0, managedApps.mainThreadCalls)
        // The placeholder is decorative: the row's text is still only label and package name.
        appRow("org.example.alpha").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.Text,
                listOf(
                    androidx.compose.ui.text.AnnotatedString("Alpha"),
                    androidx.compose.ui.text.AnnotatedString("org.example.alpha"),
                ),
            ),
        )
    }

    @Test
    fun manageScreenSwitchesAndBackAreDisabledWhileBusy() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val slow = object : ManagedAppsBackend by managedApps {
            override fun add(app: ManagedApp): List<ManagedApp> {
                gate.await()
                return managedApps.add(app)
            }
        }
        var changes = 0
        var backs = 0
        rule.setContent {
            backDispatcher =
                androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            // Stands in for AppRoot's handler, which system back reaches when the screen does not swallow it.
            androidx.activity.compose.BackHandler { backs++ }
            dev.eldershell.app.ui.ManageAppsScreen(backend = slow, onChanged = { changes++ }, onBack = { backs++ })
        }
        waitFor("Alpha")
        appRow("org.example.alpha").performClick()
        // No optimistic flip: the switch shows the stored state until the write returns.
        appRow("org.example.alpha").assertIsOff()
        appRow("org.example.beta").assertIsNotEnabled()
        backArrow().assertIsNotEnabled()
        pressBack()
        assertEquals(0, backs)
        gate.countDown()
        rule.waitUntil(5_000) { changes == 1 }
        rule.waitForIdle()
        appRow("org.example.alpha").assertIsOn()
        appRow("org.example.beta").assertIsEnabled()
        backArrow().assertIsEnabled().performClick()
        assertEquals(1, backs)
        pressBack()
        assertEquals(2, backs)
    }

    @Test
    fun searchFiltersByLabel() {
        show()
        openManageApps()
        rule.onNodeWithTag("appSearch").performTextInput("ALP")
        appRow("org.example.alpha").assertIsDisplayed()
        rule.onAllNodesWithTag("app:org.example.beta").assertCountEquals(0)
        rule.onAllNodesWithTag("app:org.example.gamma").assertCountEquals(0)
        rule.onAllNodesWithTag("noMatch").assertCountEquals(0)
    }

    @Test
    fun searchFiltersByPackageName() {
        show()
        openManageApps()
        rule.onNodeWithTag("appSearch").performTextInput("example.gam")
        appRow("org.example.gamma").assertIsDisplayed()
        rule.onAllNodesWithTag("app:org.example.alpha").assertCountEquals(0)
        rule.onAllNodesWithTag("app:org.example.beta").assertCountEquals(0)
    }

    @Test
    fun searchWithoutMatchSaysSoAndClearingShowsAll() {
        show()
        openManageApps()
        rule.onNodeWithTag("appSearch").performTextInput("zzz")
        rule.onNodeWithTag("noMatch").assertIsDisplayed()
        rule.onAllNodesWithTag("app:org.example.alpha").assertCountEquals(0)
        rule.onNodeWithContentDescription(str(R.string.manage_apps_search_clear)).performClick()
        rule.onAllNodesWithTag("noMatch").assertCountEquals(0)
        appRow("org.example.alpha").assertIsDisplayed()
        appRow("org.example.gamma").assertIsDisplayed()
    }

    @Test
    fun toggleWhileFilteredKeepsFilterAndStoresChange() {
        show()
        openManageApps()
        rule.onNodeWithTag("appSearch").performTextInput("bet")
        toggleApp("Beta", 1)
        appRow("org.example.beta").assertIsOn()
        rule.onAllNodesWithTag("app:org.example.alpha").assertCountEquals(0)
        rule.onNodeWithTag("appSearch").performTextClearance()
        appRow("org.example.alpha").assertIsOff()
        appRow("org.example.beta").assertIsOn()
        assertEquals(listOf("org.example.beta"), managedApps.stored.map { it.packageName })
        assertEquals(0, managedApps.mainThreadCalls)
    }

    @Test
    fun manageScreenBackReturnsToAdmin() {
        show()
        openManageApps()
        pressBack()
        rule.onNodeWithText(str(R.string.admin_open_settings)).assertExists()
        rule.onAllNodesWithText("Alpha").assertCountEquals(0)
        rule.onNodeWithText(str(R.string.admin_manage_apps)).performScrollTo().performClick()
        waitFor("Alpha")
        backArrow().performClick()
        rule.onNodeWithText(str(R.string.admin_open_settings)).assertExists()
    }

    @Test
    fun manageScreenIsNotRestored() {
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restoration.setContent {
            AppRoot(
                repository = FakeRepository(listOf(anna), listOf(anna)),
                permissionsGranted = true,
                homeAppButton = homeApp,
                appButtons = appsPage,
                reloadKey = 0,
                homeSignal = 0,
                onRequestPermissions = {},
                onCall = {},
                onLaunchApp = {},
                onOpenSystemApp = { true },
                adminBackend = backend,
                pinChecker = pinChecker,
                managedApps = managedApps,
            )
        }
        openManageApps()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
        rule.onAllNodesWithText("Alpha").assertCountEquals(0)
    }

    @Test
    fun manageScreenClosesWhenTheAppStops() {
        lateinit var owner: androidx.lifecycle.LifecycleOwner
        lateinit var registry: androidx.lifecycle.LifecycleRegistry
        rule.runOnUiThread {
            owner = object : androidx.lifecycle.LifecycleOwner {
                override val lifecycle get() = registry
            }
            registry = androidx.lifecycle.LifecycleRegistry(owner)
            registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
        }
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.lifecycle.compose.LocalLifecycleOwner provides owner,
            ) {
                AppRoot(
                    repository = FakeRepository(listOf(anna), listOf(anna)),
                    permissionsGranted = true,
                    homeAppButton = homeApp,
                    appButtons = appsPage,
                    reloadKey = 0,
                    homeSignal = 0,
                    onRequestPermissions = {},
                    onCall = {},
                    onLaunchApp = {},
                    onOpenSystemApp = { true },
                    adminBackend = backend,
                    pinChecker = pinChecker,
                    managedApps = managedApps,
                )
            }
        }
        openManageApps()
        rule.runOnUiThread { registry.currentState = androidx.lifecycle.Lifecycle.State.CREATED }
        rule.runOnUiThread { registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        rule.onNodeWithText(str(R.string.dial_number)).assertIsDisplayed()
        rule.onAllNodesWithText("Alpha").assertCountEquals(0)
    }

    @Test
    fun playStoreButtonLaunchesPlayStoreAndReportsFailure() {
        show()
        openAdmin()
        rule.onNodeWithText(str(R.string.admin_open_play_store)).performScrollTo().performClick()
        val intent = opened.last()
        assertEquals("com.android.vending", intent.`package`)
        assertEquals(android.content.Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER))
        rule.onAllNodesWithTag("openFailed").assertCountEquals(0)
        // Play Store not installed: the start fails and the admin screen says so.
        openSucceeds = false
        rule.onNodeWithText(str(R.string.admin_open_play_store)).performClick()
        rule.onNodeWithTag("openFailed").assertIsDisplayed()
    }

    private fun importReady(): dev.eldershell.app.ui.SettingsTransferState.ImportReady {
        val text = dev.eldershell.app.settings.SettingsTransfer.HEADER + ", app 1, schema 1\n" +
            "schema_version=1\nmanaged.no_safe_boot=false\nshow_contact_photos=true\n"
        val parsed =
            dev.eldershell.app.settings.SettingsTransfer.parse(text.toByteArray())
                as dev.eldershell.app.settings.SettingsTransfer.Parsed.Ok
        return dev.eldershell.app.ui.SettingsTransferState.ImportReady(parsed)
    }

    private fun pending(export: Boolean = false, request: Long = 1) =
        dev.eldershell.app.ui.SettingsTransferState.Pending(export, request)

    @Test
    fun aPickedImportFileAsksForThePinBeforeItsConfirmation() {
        onTransferStart = { transfer = importReady() }
        show()
        transfer = pending()
        waitFor(str(R.string.pin_ok))
        rule.onAllNodesWithTag("importConfirm").assertCountEquals(0)
        // Nothing is opened before the PIN.
        assertEquals(0, transferStarts)
        typePin("4711")
        waitForTag("importConfirm")
        assertEquals(1, transferStarts)
        rule.onNodeWithTag("importRisky:managed.no_safe_boot").assertExists()
        rule.onNodeWithTag("importChange:show_contact_photos").assertExists()
        rule.onNodeWithTag("importDo").performClick()
        rule.waitUntil(5_000) { backend.imported.size == 1 }
        rule.waitUntil(5_000) { transfer == null }
        assertEquals(
            setOf(dev.eldershell.app.policy.Restrictions.SAFE_BOOT),
            backend.imported.single().unmanagedRestrictions,
        )
        assertEquals(0, backend.mainThreadCalls)
        waitForTag("importResult")
        assertEquals(1, transferStarts)
    }

    @Test
    fun anImportReloadsShortlyAfterwards() {
        // As after any settings change, the device values pass shows without the
        // 15-second refresh.
        onTransferStart = { transfer = importReady() }
        show()
        transfer = pending()
        waitFor(str(R.string.pin_ok))
        typePin("4711")
        waitForTag("importConfirm")
        rule.onNodeWithTag("importDo").performClick()
        waitForTag("importResult")
        val seen = backend.snapshots.get()
        rule.waitUntil(4_000) { backend.snapshots.get() > seen }
    }

    @Test
    fun leavingThePinDropsAPickedImportUnopened() {
        show()
        transfer = pending()
        waitFor(str(R.string.pin_ok))
        rule.runOnUiThread { backDispatcher!!.onBackPressed() }
        rule.waitUntil(5_000) { transfer == null }
        waitFor("Anna Beispiel")
        assertEquals(0, transferStarts)
        assertTrue(backend.imported.isEmpty())
    }

    @Test
    fun startingThePickerLeavesTheAdminAreaAtOnce() {
        show()
        openAdmin()
        rule.onNodeWithTag("exportSettings").performScrollTo().performClick()
        // Not waiting for the activity to stop: the senior home is shown at once.
        waitFor("Anna Beispiel")
        assertEquals(1, pickerLaunches)
        rule.onAllNodesWithText(str(R.string.admin_section_device)).assertCountEquals(0)
    }

    @Test
    fun aDocumentPickedWhileTheAdminAreaStayedOpenStillNeedsThePin() {
        show()
        openAdmin()
        // A picker that did not stop the activity (floating window): the admin area is still on screen.
        transfer = pending(export = true)
        waitFor(str(R.string.pin_ok))
        rule.waitForIdle()
        assertEquals(0, transferStarts)
        typePin("4711")
        rule.waitUntil(5_000) { transferStarts == 1 }
    }

    @Test
    fun anAdminAreaOpenedBeforeThePickIsNoUnlock() {
        show()
        openAdmin()
        rule.onNodeWithTag("exportSettings").performScrollTo().performClick()
        waitFor("Anna Beispiel")
        // The pick of an older request than the one the PIN was entered for never starts.
        transfer = pending(request = 7)
        waitFor(str(R.string.pin_ok))
        assertEquals(0, transferStarts)
        typePin("4711")
        rule.waitUntil(5_000) { transferStarts == 1 }
    }

    @Test
    fun whileTheDocumentIsWorkedOnTheAdminAreaIsInertAndAnOutcomeFollows() {
        show()
        transfer = pending(export = true)
        waitFor(str(R.string.pin_ok))
        typePin("4711")
        rule.waitUntil(5_000) { transferStarts == 1 }
        waitFor(str(R.string.admin_wait))
        rule.onNodeWithTag("exportSettings").performScrollTo().assertIsNotEnabled()
        transfer = dev.eldershell.app.ui.SettingsTransferState.Exported(true)
        waitFor(str(R.string.admin_export_done))
        rule.onNodeWithTag("exportSettings").performScrollTo().assertIsEnabled()
    }

    @Test
    fun leavingTheAdminAreaWhileWorkingDropsTheTransfer() {
        show()
        transfer = pending(export = true)
        waitFor(str(R.string.pin_ok))
        typePin("4711")
        rule.waitUntil(5_000) { transfer == dev.eldershell.app.ui.SettingsTransferState.Working }
        rule.runOnUiThread { backDispatcher!!.onBackPressed() }
        rule.waitUntil(5_000) { transfer == null }
    }

    /** The admin area as it opens with the PIN prompt switched off: no PIN screen. */
    private fun openAdminWithoutPin() {
        openPin()
        waitFor(str(R.string.admin_section_device))
        rule.onAllNodesWithText(str(R.string.pin_title)).assertCountEquals(0)
    }

    @Test
    fun withThePromptOffALongPressOpensTheAdminAreaDirectly() {
        assertTrue(pinChecker.setPinAsked(false))
        show()
        openAdminWithoutPin()
        rule.onNodeWithTag("setting:askPin").performScrollTo().assertIsOff()
        rule.onNodeWithTag("changePin").performScrollTo().assertIsNotEnabled()
        // Leaving and coming back still needs no PIN.
        backArrow().performClick()
        waitFor("Anna Beispiel")
        openAdminWithoutPin()
    }

    @Test
    fun withThePromptOffAPickedDocumentStartsWithoutThePin() {
        onTransferStart = { transfer = importReady() }
        assertTrue(pinChecker.setPinAsked(false))
        show()
        transfer = pending()
        waitForTag("importConfirm")
        rule.onAllNodesWithText(str(R.string.pin_ok)).assertCountEquals(0)
        rule.waitForIdle()
        assertEquals(1, transferStarts)
        // Leaving the admin area still drops it.
        pressBack()
        rule.waitUntil(5_000) { transfer == null }
        assertTrue(backend.imported.isEmpty())
    }

    @Test
    fun withThePromptOffReleaseGoesStraightToTheConfirmation() {
        assertTrue(pinChecker.setPinAsked(false))
        show()
        openAdminWithoutPin()
        rule.onNodeWithText(str(R.string.admin_release)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.admin_release_do)).assertIsDisplayed()
        rule.onAllNodesWithText(str(R.string.admin_release_pin_title)).assertCountEquals(0)
        assertEquals(0, backend.released)
        rule.onNodeWithText(str(R.string.admin_release_do)).performClick()
        waitFor(str(R.string.admin_release_done))
        assertEquals(1, backend.released)
    }

    @Test
    fun switchingThePromptOffAsksFirst_andSwitchedOnAgainThePinIsAsked() {
        show()
        openAdmin()
        rule.onNodeWithTag("setting:askPin").performScrollTo().assertIsOn().performClick()
        rule.onNodeWithText(str(R.string.admin_pin_prompt_off_confirm)).assertIsDisplayed()
        rule.onNodeWithTag("cancelChange").performClick()
        rule.onNodeWithTag("setting:askPin").assertIsOn()
        assertTrue(pinChecker.pinAsked())

        rule.onNodeWithTag("setting:askPin").performScrollTo().performClick()
        rule.onNodeWithTag("confirmChange").performClick()
        rule.waitUntil(5_000) { !pinChecker.pinAsked() }
        rule.onNodeWithTag("setting:askPin").performScrollTo().assertIsOff()
        rule.onNodeWithTag("changePin").performScrollTo().assertIsNotEnabled()
        backArrow().performClick()
        openAdminWithoutPin()

        // Switching it on again needs no confirmation.
        rule.onNodeWithTag("setting:askPin").performScrollTo().performClick()
        rule.waitUntil(5_000) { pinChecker.pinAsked() }
        rule.onAllNodesWithTag("confirmChange").assertCountEquals(0)
        rule.onNodeWithTag("setting:askPin").performScrollTo().assertIsOn()
        rule.onNodeWithTag("changePin").performScrollTo().assertIsEnabled()
        backArrow().performClick()
        openPin()
        rule.onNodeWithText(str(R.string.pin_title)).assertIsDisplayed()
        typePin("4711")
        waitFor(str(R.string.admin_section_device))
    }

    @Test
    fun aPromptSwitchThatCannotBeStoredChangesNothingAndSaysSo() {
        pinChecker = PinChecker(
            credentials = object : dev.eldershell.app.admin.PinCredentials {
                override fun matches(pin: String) = pin == "4711"
                override fun change(pin: String) = false
                override fun setPinAsked(asked: Boolean) = false
            },
            clock = { pinTime },
        )
        show()
        openAdmin()
        rule.onNodeWithTag("setting:askPin").performScrollTo().performClick()
        rule.onNodeWithTag("confirmChange").performClick()
        waitForTag("settingsFailed")
        rule.onNodeWithTag("setting:askPin").performScrollTo().assertIsOn()
        backArrow().performClick()
        openPin()
        rule.onNodeWithText(str(R.string.pin_title)).assertIsDisplayed()
    }

    /** A PIN check that blocks (like the real hashing) until [gate] opens; checks run on a background dispatcher. */
    private class SlowCredentials(private val gate: java.util.concurrent.CountDownLatch) :
        dev.eldershell.app.admin.PinCredentials {
        @Volatile var checks = 0

        @Volatile var finished = 0
        override fun matches(pin: String): Boolean {
            checks++
            gate.await(10, java.util.concurrent.TimeUnit.SECONDS)
            finished++
            return pin == "4711"
        }
        override fun change(pin: String) = false
    }

    /** Right for "4711"; runs [during] inside each check, on the thread that checks. */
    private class HookedCredentials(private val during: () -> Unit) : dev.eldershell.app.admin.PinCredentials {
        override fun matches(pin: String): Boolean {
            during()
            return pin == "4711"
        }
        override fun change(pin: String) = false
    }

    @Test
    fun aPinCheckThatEndsAfterTheAppStoppedNeverOpensTheAdminArea() {
        // The right PIN is still being checked when the app stops (screen off, a call). Here the app stops inside the
        // check itself: with an empty offload context the check runs synchronously in the click, so the stop comes
        // before the PIN pad has its job to cancel and the result reaches onSuccess with the app stopped. Only
        // AppRoot's pinCheckMayOpenAdmin keeps the admin area shut; no frame or dispatcher order is involved.
        var stopInCheck = true
        lateinit var owner: androidx.lifecycle.LifecycleOwner
        lateinit var registry: androidx.lifecycle.LifecycleRegistry
        pinChecker = PinChecker(
            HookedCredentials {
                if (stopInCheck) {
                    stopInCheck = false
                    registry.currentState = androidx.lifecycle.Lifecycle.State.CREATED
                }
            },
            clock = { pinTime },
        )
        rule.runOnUiThread {
            owner = object : androidx.lifecycle.LifecycleOwner {
                override val lifecycle get() = registry
            }
            registry = androidx.lifecycle.LifecycleRegistry(owner)
            registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
        }
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.lifecycle.compose.LocalLifecycleOwner provides owner,
            ) {
                AppRoot(
                    repository = FakeRepository(listOf(anna), listOf(anna)),
                    permissionsGranted = true,
                    homeAppButton = homeApp,
                    appButtons = appsPage,
                    reloadKey = 0,
                    homeSignal = 0,
                    onRequestPermissions = {},
                    onCall = { calls += it },
                    onLaunchApp = {},
                    onOpenSystemApp = { true },
                    adminBackend = backend,
                    pinChecker = pinChecker,
                    elapsedRealtime = { fakeTime },
                )
            }
        }
        openPin()
        typePin("4711")
        rule.waitForIdle()
        // The check ran and the app stopped inside it.
        assertEquals(false, stopInCheck)
        assertEquals(androidx.lifecycle.Lifecycle.State.CREATED, registry.currentState)
        rule.runOnUiThread { registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        // Time for a wrongly opened admin area to show (its status loads in the background).
        val until = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < until &&
            rule.onAllNodesWithText(str(R.string.admin_section_device)).fetchSemanticsNodes().isEmpty()
        ) {
            Thread.sleep(50)
        }
        rule.onAllNodesWithText(str(R.string.admin_section_device)).assertCountEquals(0)
        rule.onAllNodesWithText(str(R.string.pin_ok)).assertCountEquals(0)
        rule.onNodeWithText("Anna Beispiel").assertExists()
        // A PIN entered afresh in the foreground still opens it.
        openPin()
        typePin("4711")
        waitFor(str(R.string.admin_section_device))
    }

    @Test
    fun aPinCheckFromBeforeAPickNeverOpensTheAdminAreaForIt() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val slow = SlowCredentials(gate)
        pinChecker = PinChecker(slow, clock = { pinTime }, offload = kotlinx.coroutines.Dispatchers.Default)
        show()
        // PIN opened from the home page, no pick yet; the check is still running when the pick arrives.
        openPin()
        typePin("4711")
        rule.waitUntil(5_000) { slow.checks == 1 }
        transfer = pending(export = true)
        rule.waitForIdle()
        gate.countDown()
        rule.waitForIdle()
        Thread.sleep(300)
        rule.waitForIdle()
        // Still the PIN, nothing started, no admin area waiting on the pick.
        rule.onAllNodesWithText(str(R.string.admin_section_device)).assertCountEquals(0)
        rule.onNodeWithText(str(R.string.pin_ok)).assertExists()
        assertEquals(0, transferStarts)
        // The PIN entered for this pick starts it.
        typePin("4711")
        rule.waitUntil(5_000) { transferStarts == 1 }
    }

    @Test
    fun digitsTypedBeforeAPickAreDiscarded() {
        show()
        openPin()
        key("4").performClick()
        key("7").performClick()
        transfer = pending()
        rule.waitForIdle()
        // Only "11" counts now: a wrong PIN, nothing started.
        key("1").performClick()
        key("1").performClick()
        rule.onNodeWithText(str(R.string.pin_ok)).performClick()
        rule.waitForIdle()
        assertEquals(0, transferStarts)
        rule.onAllNodesWithText(str(R.string.admin_section_device)).assertCountEquals(0)
        typePin("4711")
        rule.waitUntil(5_000) { transferStarts == 1 }
    }
}
