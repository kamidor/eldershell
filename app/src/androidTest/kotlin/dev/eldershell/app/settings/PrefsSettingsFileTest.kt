package dev.eldershell.app.settings

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The real SharedPreferences file under the store, in files of its own so the app's settings are not touched. */
@RunWith(AndroidJUnit4::class)
class PrefsSettingsFileTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val de = context.createDeviceProtectedStorageContext()
    private val name = "settings_test_${System.nanoTime()}"

    @Before
    @After
    fun clean() {
        de.deleteSharedPreferences(name)
    }

    @Test
    fun writesAndReadsBackThroughTheStore() {
        val store = DeviceSettingsStore(PrefsSettingsFile(context, name))
        assertEquals(DeviceSettings.DEFAULTS, store.current())
        assertTrue(store.update { it.copy(minRingPercent = 50, showMissedCalls = false) })
        val fresh = DeviceSettingsStore(PrefsSettingsFile(context, name))
        assertEquals(50, fresh.current().minRingPercent)
        assertEquals(false, fresh.current().showMissedCalls)
        assertEquals(SettingsCodec.SCHEMA_VERSION, fresh.decoded().version)
    }

    @Test
    fun unknownKeysOfOtherTypesSurvive() {
        de.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            .putLong("future.count", 3).putBoolean(SettingsCodec.KEY_CONFIRM_CALL, false).putInt(
                SettingsCodec.KEY_MIN_RING,
                60,
            )
            .commit()
        val store = DeviceSettingsStore(PrefsSettingsFile(context, name))
        assertEquals(false, store.current().confirmBeforeCall)
        assertEquals(60, store.current().minRingPercent)
        assertTrue(store.update { it.copy(showSignalMarker = false) })
        val all = de.getSharedPreferences(name, Context.MODE_PRIVATE).all
        assertEquals(3L, all["future.count"])
        assertEquals("false", all[SettingsCodec.KEY_SIGNAL_MARKER])
    }

    @Test
    fun aCorruptFileReadsAsDefaults() {
        val dir = File(de.dataDir, "shared_prefs")
        dir.mkdirs()
        File(dir, "$name.xml").writeText(
            "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <string name=\"min_ring_volume_percent\">40</string>\n<ma",
        )
        val store = DeviceSettingsStore(PrefsSettingsFile(context, name))
        assertEquals(DeviceSettings.DEFAULTS, store.current())
    }
}
