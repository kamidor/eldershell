package dev.eldershell.app.settings

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SharedPreferences as Android's SharedPreferencesImpl behaves: a commit changes the in-memory map ([memory]) first,
 * then writes the whole map to [disk]; a failing disk write keeps the in-memory change. A commit that changes nothing
 * in memory succeeds without a disk write (as Android's does), unless [noChangeCommitsFail].
 */
private class FakePrefs(initial: Map<String, Any?>) : SharedPreferences {
    val memory = initial.toMutableMap()
    val disk = initial.toMutableMap()
    var failingCommits = 0
    var noChangeCommitsFail = false
    var commits = 0

    override fun getAll(): MutableMap<String, *> = memory.toMutableMap()
    override fun getString(key: String?, defValue: String?) = memory[key] as? String ?: defValue

    // Erased generics: `as?` checks only for a set; the sets in this fake come from putStringSet.
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?) =
        (memory[key] as? MutableSet<String>) ?: defValues
    override fun getInt(key: String?, defValue: Int) = memory[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long) = memory[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float) = memory[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean) = memory[key] as? Boolean ?: defValue
    override fun contains(key: String?) = memory.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) =
        Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val puts = LinkedHashMap<String, Any?>()
        val removes = LinkedHashSet<String>()
        private fun put(key: String?, value: Any?) = apply { puts[key!!] = value }
        override fun putString(key: String?, value: String?) = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values?.toMutableSet())
        override fun putInt(key: String?, value: Int) = put(key, value)
        override fun putLong(key: String?, value: Long) = put(key, value)
        override fun putFloat(key: String?, value: Float) = put(key, value)
        override fun putBoolean(key: String?, value: Boolean) = put(key, value)
        override fun remove(key: String?) = apply { removes += key!! }
        override fun clear() = apply { error("never cleared") }
        override fun apply() {
            commit()
        }

        override fun commit(): Boolean {
            commits++
            val before = memory.toMap()
            removes.forEach { memory.remove(it) }
            puts.forEach { (k, v) -> memory[k] = v }
            val changed = memory != before
            if (!changed && !noChangeCommitsFail) return true
            if (failingCommits > 0) {
                failingCommits--
                return false
            }
            disk.clear()
            disk.putAll(memory)
            return true
        }
    }
}

class PrefsSettingsFileTest {
    // Left by a newer version, with the types a newer version might have used.
    private val newer = mapOf<String, Any?>(
        "schema_version" to "8",
        "min_ring_volume_percent" to "50",
        "future_string" to "x",
        "future_flag" to true,
        "future_count" to 3,
        "future_long" to 4L,
        "future_float" to 0.5f,
        "future_set" to mutableSetOf("a", "b"),
    )

    @Test
    fun aFailedWriteLeavesTheInMemoryMapAsItWas() {
        val prefs = FakePrefs(newer)
        val file = PrefsSettingsFile { prefs }
        prefs.failingCommits = 1
        // What an import writes: unknown keys removed, the current version, a new key added.
        val removes =
            setOf(
                "future_string",
                "future_flag",
                "future_count",
                "future_long",
                "future_float",
                "future_set",
                "min_ring_volume_percent",
            )
        assertFalse(file.write(mapOf("schema_version" to "2", "low_battery_percent" to "30"), removes))
        assertEquals(newer, prefs.memory)
        assertEquals(newer, prefs.disk)
        assertEquals(newer, file.readAll())
        assertTrue(prefs.memory["future_count"] is Int)
        assertTrue(prefs.memory["future_float"] is Float)
        assertNull(prefs.memory["low_battery_percent"])
        // A later successful write does not carry the failed change to disk.
        assertTrue(file.write(mapOf("min_notification_volume_percent" to "60"), emptySet()))
        assertEquals(newer + ("min_notification_volume_percent" to "60"), prefs.disk)
    }

    @Test
    fun whileTheUndoCannotBeCommittedNothingIsReadOrWritten() {
        val prefs = FakePrefs(newer)
        prefs.noChangeCommitsFail = true
        val file = PrefsSettingsFile { prefs }
        // The write, its undo and the retries fail.
        prefs.failingCommits = 4
        assertFalse(file.write(mapOf("schema_version" to "2"), setOf("future_string")))
        assertTrue(runCatching { file.readAll() }.isFailure)
        assertFalse(file.write(mapOf("min_ring_volume_percent" to "60"), emptySet()))
        // Once the undo commits, the file is the old one again.
        assertEquals(newer, file.readAll())
        assertEquals(newer, prefs.disk)
    }

    @Test
    fun aFailedImportKeepsTheNewerVersionWarningAndALaterUpdateKeepsItsKeys() {
        val prefs = FakePrefs(newer)
        val store =
            DeviceSettingsStore(PrefsSettingsFile { prefs }, unreadableEvent = { _, _ -> }, changedEvent = { _, _ -> })
        val shown = store.current()
        prefs.failingCommits = 1
        assertEquals(
            DeviceSettingsStore.ReplaceResult.FAILED,
            store.replace("import", shown, DeviceSettings.DEFAULTS.copy(lowBatteryPercent = 30)),
        )
        val source = store.exportSource()!!
        assertEquals(8L, source.newerVersion)
        assertEquals(
            listOf("future_count", "future_flag", "future_float", "future_long", "future_set", "future_string"),
            source.unknownKeys,
        )
        assertEquals(50, store.current().minRingPercent)
        // An ordinary change afterwards writes only its key: the newer version's keys and schema stay on disk.
        assertTrue(store.update { it.copy(minNotificationPercent = 60) })
        assertEquals("8", prefs.disk["schema_version"])
        assertEquals("x", prefs.disk["future_string"])
        assertEquals(3, prefs.disk["future_count"])
        assertEquals("60", prefs.disk["min_notification_volume_percent"])
    }

    @Test
    fun aStoreWhoseFileStateIsUnknownReadsAgainAndDoesNotCache() {
        val prefs = FakePrefs(newer)
        prefs.noChangeCommitsFail = true
        val events = mutableListOf<Boolean>()
        val store =
            DeviceSettingsStore(
                PrefsSettingsFile { prefs },
                unreadableEvent = { u, _ -> events += u },
                changedEvent = { _, _ -> },
            )
        assertEquals(50, store.current().minRingPercent)
        prefs.failingCommits = 3
        assertFalse(store.update { it.copy(minRingPercent = 40) })
        // Not answered from the cache: the file is read again, which fails while the undo is pending.
        assertNull(store.currentOrNull())
        assertTrue(store.isUnreadable())
        // The undo commits on the next read: the old settings, not the failed change.
        assertEquals(50, store.currentOrNull()?.minRingPercent)
        assertEquals(listOf(true, false), events)
    }
}
