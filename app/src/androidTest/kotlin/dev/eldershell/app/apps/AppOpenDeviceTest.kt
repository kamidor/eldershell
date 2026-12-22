package dev.eldershell.app.apps

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.HomeActivity
import dev.eldershell.app.fixture.Fixture
import dev.eldershell.app.guard.ReturnHomeSignals
import dev.eldershell.app.markers.SignalNotificationListener
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.DeviceSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * The home page's app button against a real app: the test APK's fixture (dev.eldershell.app.fixture) is the chosen
 * app, the real HomeActivity is tapped and the system's activity stack is read back. Never places a call: the call
 * case uses the fixture's ongoing call notification. Grants ElderShell notification access for the test and puts it
 * back as it was.
 */
@RunWith(AndroidJUnit4::class)
class AppOpenDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val listener = "${context.packageName}/${SignalNotificationListener::class.java.name}"

    /** Before the activity starts: the fixture is the chosen app and the listener connected. */
    @get:Rule(order = 0)
    val setup = object : ExternalResource() {
        private var before: DeviceSettings? = null
        private var listenerWasAllowed = false

        override fun before() {
            // Without it the call state is unknown and every tap brings the app back as it was left.
            shell("pm grant ${context.packageName} android.permission.READ_PHONE_STATE")
            shell("pm grant ${Fixture.PACKAGE} android.permission.POST_NOTIFICATIONS")
            listenerWasAllowed = listener in shell("settings get secure enabled_notification_listeners")
            shell("cmd notification allow_listener $listener")
            try {
                val store = DeviceSettingsStore.get(context)
                before = store.current()
                assertTrue(
                    store.update("test") { it.copy(homeAppPackage = Fixture.PACKAGE, homeAppName = "Fixture App") },
                )
                // Connected first: before that the fixture's notifications read as none.
                waitUntil("listener connected") { notificationsOrNull() != null }
                clearFixture()
            } catch (t: Throwable) {
                // JUnit skips after() when before() fails.
                restore()
                throw t
            }
        }

        override fun after() {
            try {
                clearFixture()
            } finally {
                restore()
            }
        }

        /** The chosen app and the notification access as they were; each step also if the one before fails. */
        private fun restore() {
            try {
                before?.let { old ->
                    DeviceSettingsStore.get(context).update("test") {
                        it.copy(homeAppPackage = old.homeAppPackage, homeAppName = old.homeAppName)
                    }
                }
            } finally {
                if (!listenerWasAllowed) shell("cmd notification disallow_listener $listener")
            }
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<HomeActivity>()

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun waitUntil(what: String, timeoutMillis: Long = 10_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMillis
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > end) throw AssertionError("timed out: $what")
            SystemClock.sleep(100)
        }
    }

    private fun fixture(action: String, id: Int = 1, tag: String? = null, shortcut: String? = null) {
        context.sendBroadcast(
            Intent(action)
                .setClassName(Fixture.PACKAGE, Fixture.Notifier::class.java.name)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra("id", id)
                .putExtra("tag", tag)
                .putExtra("shortcut", shortcut),
        )
    }

    private fun notificationsOrNull() = SignalNotificationListener.activeNotificationsOf(Fixture.PACKAGE)

    private fun notifications() = notificationsOrNull().orEmpty()

    private fun clearFixture() {
        fixture(Fixture.ACTION_CLEAR)
        // Clears the fixture's task, also screens left from a fixture process that is gone, which ACTION_CLEAR misses.
        context.startActivity(
            Intent().setClassName(Fixture.PACKAGE, Fixture.Start::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(Fixture.EXTRA_FINISH, true),
        )
        waitUntil("fixture cleared") { notifications().isEmpty() && fixtureStack().isEmpty() }
    }

    /** The fixture's screens in the system's activity stack, top first (simple class names). */
    private fun fixtureStack(): List<String> = shell("dumpsys activity activities").lines()
        .filter { "* Hist" in it && "${Fixture.PACKAGE}/" in it }
        .map { it.substringAfter("${Fixture.PACKAGE}/").substringBefore(' ').substringAfterLast('$') }

    private fun topActivity(): String = shell("dumpsys activity activities").lines()
        .firstOrNull { "topResumedActivity=" in it }.orEmpty()

    /** The fixture opened as a launcher does and left on its deeper screen, as a person leaves an app. */
    private fun leaveFixtureDeep() {
        context.startActivity(context.packageManager.getLaunchIntentForPackage(Fixture.PACKAGE)!!)
        waitUntil("start screen") { fixtureStack() == listOf("Start") }
        val deeper = Intent().setClassName(Fixture.PACKAGE, Fixture.Deeper::class.java.name)
        context.startActivity(deeper.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil("deeper screen") { fixtureStack() == listOf("Deeper", "Start") }
    }

    private fun backHome() {
        context.startActivity(Intent(context, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil("home screen in front") { ReturnHomeSignals.homeResumed && "HomeActivity" in topActivity() }
    }

    private fun tapAppButton() {
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasText("Fixture App", substring = true) and hasClickAction()).fetchSemanticsNodes()
                .isNotEmpty()
        }
        rule.onNode(hasText("Fixture App", substring = true) and hasClickAction()).performClick()
    }

    private fun expectStack(vararg screens: String) {
        val wanted = screens.toList()
        try {
            waitUntil("fixture stack $wanted") { fixtureStack() == wanted && "${Fixture.PACKAGE}/" in topActivity() }
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}; stack ${fixtureStack()}, ${topActivity().trim()}")
        }
        assertEquals(wanted, fixtureStack())
    }

    @Test
    fun theAppButtonStartsTheAppFresh() {
        leaveFixtureDeep()
        backHome()
        tapAppButton()
        expectStack("Start")
    }

    @Test
    fun anOngoingCallNotificationBringsTheAppBackAsItWasLeft() {
        leaveFixtureDeep()
        // Also with one conversation waiting: the call comes first.
        fixture(Fixture.ACTION_MESSAGE, id = 1, shortcut = "chat-1")
        fixture(Fixture.ACTION_CALL, id = 50)
        waitUntil("notifications seen") { notifications().size == 2 }
        backHome()
        tapAppButton()
        expectStack("Deeper", "Start")
    }

    @Test
    fun oneConversationIsOpenedDirectly() {
        leaveFixtureDeep()
        fixture(Fixture.ACTION_MESSAGE, id = 1, shortcut = "chat-1")
        waitUntil("message seen") { notifications().size == 1 }
        backHome()
        tapAppButton()
        // The notification's content intent: the conversation screen comes up on the app's task.
        expectStack("Chat", "Deeper", "Start")
    }

    @Test
    fun twoConversationsStartTheAppFresh() {
        leaveFixtureDeep()
        fixture(Fixture.ACTION_MESSAGE, id = 1, shortcut = "chat-1")
        fixture(Fixture.ACTION_MESSAGE, id = 2, tag = "chat")
        waitUntil("messages seen") { notifications().size == 2 }
        backHome()
        tapAppButton()
        expectStack("Start")
    }
}
