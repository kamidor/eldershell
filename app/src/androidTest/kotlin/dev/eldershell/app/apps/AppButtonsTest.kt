package dev.eldershell.app.apps

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.Config
import dev.eldershell.app.R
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
}
