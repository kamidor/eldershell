package dev.eldershell.app.apps

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.Config
import dev.eldershell.app.R
import dev.eldershell.app.settings.DeviceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppButtonsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun galleryIsAMainSelectorIntent() {
        val intent = actionIntent(AppTarget.Action(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY))
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER))
        val selector = intent.selector
        assertNotNull(selector)
        assertEquals(Intent.ACTION_MAIN, selector!!.action)
        assertEquals(setOf(Intent.CATEGORY_APP_GALLERY), selector.categories)
    }

    @Test
    fun cameraIsAPlainActionIntent() {
        val intent = actionIntent(AppTarget.Action(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
        assertEquals(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, intent.action)
        assertNull(intent.selector)
        assertNull(intent.categories)
    }

    /** The button state comes from the very intent the button launches, resolved as startActivity resolves it. */
    @Test
    fun resolvedButtonsCarryTheLaunchIntent() {
        val pm = context.packageManager
        val resolved = resolveAppButtons(context, Config.APP_BUTTONS)
        assertEquals(Config.APP_BUTTONS.size, resolved.size)
        for ((button, result) in Config.APP_BUTTONS.zip(resolved)) {
            val target = button.target as AppTarget.Action
            val expected = actionIntent(target)
            val found = pm.resolveActivity(expected, PackageManager.MATCH_DEFAULT_ONLY)
            val intent = result.intent
            if (found == null) {
                assertNull(intent)
                continue
            }
            assertNotNull(intent)
            assertTrue(intent!!.filterEquals(expected))
            assertEquals(expected.selector?.categories, intent.selector?.categories)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            assertNotNull(pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY))
        }
        val gallery = resolved[Config.APP_BUTTONS.indexOfFirst { it.labelRes == R.string.app_gallery }].intent
        if (gallery != null) assertNotNull(gallery.selector)
    }

    /** The home button: Signal by default, else the chosen app under its own name, or its stored name if missing. */
    @Test
    fun homeButtonFollowsTheChosenApp() {
        val default = resolveHomeAppButton(context, DeviceSettings.DEFAULTS)
        assertEquals(AppLabel.Res(R.string.app_signal), default.label)
        // Signal is not on the test emulator: the button is disabled, as before.
        val signalInstalled = context.packageManager.getLaunchIntentForPackage(Config.SIGNAL_PACKAGE) != null
        assertEquals(signalInstalled, default.intent != null)

        // Messages is on the emulator image and has one launcher entry.
        val apps = launchableApps(context)
        val other = apps.firstOrNull { it.packageName == "com.google.android.apps.messaging" } ?: apps.first()
        val chosen = DeviceSettings.DEFAULTS.copy(homeAppPackage = other.packageName, homeAppName = "Stored name")
        val button = resolveHomeAppButton(context, chosen)
        // The app's own name, not the stored one.
        assertEquals(AppLabel.Text(other.label), button.label)
        val intent = button.intent!!
        assertEquals(other.packageName, intent.component?.packageName ?: intent.`package`)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        val missing = DeviceSettings.DEFAULTS.copy(homeAppPackage = "com.example.notinstalled", homeAppName = "Chat")
        val gone = resolveHomeAppButton(context, missing)
        assertEquals(AppLabel.Text("Chat"), gone.label)
        assertNull(gone.intent)
        // Without a stored name the package name stands in.
        assertEquals(
            AppLabel.Text("com.example.notinstalled"),
            resolveHomeAppButton(context, missing.copy(homeAppName = "")).label,
        )
    }

    @Test
    fun theHomeAppListHasNoElderShell() {
        val apps = launchableApps(context)
        assertTrue(apps.isNotEmpty())
        assertTrue(apps.none { it.packageName == context.packageName })
        assertEquals(apps.size, apps.distinctBy { it.packageName }.size)
    }
}
