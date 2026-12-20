package dev.eldershell.app.policy

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real SharedPreferences-backed store, in its own file so the app's policy state is not touched. */
@RunWith(AndroidJUnit4::class)
class DeviceProtectedStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val raw = context.createDeviceProtectedStorageContext().getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val store = DeviceProtectedStore(context, FILE)

    @Before
    @After
    fun clean() {
        raw.edit().clear().commit()
    }

    @Test
    fun wrongTypeIsMissingAndRemoved() {
        raw.edit().putString("a", "not a number").putLong("b", 7).commit()
        assertNull(store.getLong("a"))
        assertFalse(raw.contains("a"))
        assertNull(store.getString("b"))
        assertFalse(raw.contains("b"))
    }

    @Test
    fun anUnreadableMaintenanceWindowIsUnknownNotOff() {
        // `getLong` reads another type as missing (and removes it); the strict read throws
        // and keeps it, so the maintenance state is unknown instead of "off".
        raw.edit().putString("maintenance_deadline_elapsed", "garbage").commit()
        val state = PolicyState(store, SystemBootClock(context), 60_000)
        assertNull(state.maintenanceActiveOrUnknown())
        assertTrue(raw.contains("maintenance_deadline_elapsed"))
        assertTrue(runCatching { store.getLongOrThrow("maintenance_deadline_elapsed") }.isFailure)
        raw.edit().clear().commit()
        assertEquals(false, state.maintenanceActiveOrUnknown())
        assertTrue(state.startMaintenance())
        assertEquals(true, state.maintenanceActiveOrUnknown())
    }

    /** The strict String read throws on another type and keeps the entry, where getString drops it. */
    @Test
    fun theStrictStringReadKeepsAWrongType() {
        raw.edit().putLong("a", 7).putString("b", "x").commit()
        assertTrue(runCatching { store.getStringOrThrow("a") }.isFailure)
        assertTrue(raw.contains("a"))
        assertEquals("x", store.getStringOrThrow("b"))
        assertNull(store.getStringOrThrow("missing"))
    }

    @Test
    fun batchWriteStoresEverything() {
        assertTrue(store.putAll(mapOf("deadline" to 123_456L, "boot" to 17L, "times" to "1,2,3")))
        assertEquals(123_456L, store.getLong("deadline"))
        assertEquals(17L, store.getLong("boot"))
        assertEquals("1,2,3", store.getString("times"))
    }

    @Test
    fun batchWriteWithUnsupportedValueWritesNothing() {
        assertFalse(store.putAll(mapOf("deadline" to 123_456L, "bad" to 1.5)))
        assertFalse(raw.contains("deadline"))
        assertFalse(raw.contains("bad"))
    }

    @Test
    fun putAndRemove() {
        assertTrue(store.putLong("x", 5))
        assertTrue(store.putString("y", "z"))
        assertTrue(store.remove("x", "y"))
        assertNull(store.getLong("x"))
        assertNull(store.getString("y"))
    }

    private companion object {
        const val FILE = "store_test"
    }
}
