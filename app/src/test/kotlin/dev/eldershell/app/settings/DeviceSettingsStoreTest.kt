package dev.eldershell.app.settings

import dev.eldershell.app.policy.Restrictions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * In-memory [SettingsFile]; values keep their type like SharedPreferences. With [likeSharedPreferences] a failed
 * write behaves like Android's SharedPreferencesImpl: the in-memory map ([values]) keeps the change, the disk
 * ([disk]) does not, and a later commit (even an empty one) writes the whole map.
 */
class FakeSettingsFile(initial: Map<String, Any?> = emptyMap(), private val likeSharedPreferences: Boolean = false) :
    SettingsFile {
    val values = initial.toMutableMap()
    val disk = initial.toMutableMap()
    var failReads = false
    var failReadsLeft = 0
    var reads = 0
    var failWrites = false
    var throwOnWrite = false
    var writes = 0

    override fun readAll(): Map<String, Any?> {
        reads++
        check(!failReads) { "file unreadable" }
        if (failReadsLeft > 0) {
            failReadsLeft--
            error("file not ready")
        }
        return values.toMap()
    }

    override fun write(puts: Map<String, String>, removes: Set<String>): Boolean {
        check(!throwOnWrite) { "disk full" }
        if (likeSharedPreferences) {
            removes.forEach { values.remove(it) }
            values.putAll(puts)
        }
        if (failWrites) return false
        if (puts.isNotEmpty() || removes.isNotEmpty()) writes++
        removes.forEach { values.remove(it) }
        values.putAll(puts)
        disk.clear()
        disk.putAll(values)
        return true
    }
}

class DeviceSettingsStoreTest {
    @Test
    fun emptyFileGivesDefaults() {
        val store = DeviceSettingsStore(FakeSettingsFile())
        assertNull(store.peek())
        assertNull(store.flow.value)
        assertEquals(DeviceSettings.DEFAULTS, store.current())
        assertEquals(DeviceSettings.DEFAULTS, store.peek())
        assertEquals(DeviceSettings.DEFAULTS, store.flow.value)
    }

    @Test
    fun unreadableFileGivesDefaultsAndNeverThrows() {
        val file = FakeSettingsFile(mapOf(SettingsCodec.KEY_MIN_RING to "40")).apply { failReads = true }
        val store = DeviceSettingsStore(file)
        assertEquals(DeviceSettings.DEFAULTS, store.current())
        assertEquals(listOf("file"), store.decoded().problems)
        assertFalse(store.update { it.copy(minRingPercent = 50) })
        assertEquals(DeviceSettings.DEFAULTS, store.current())
    }

    @Test
    fun loadsOnceAndCaches() {
        val file = FakeSettingsFile(mapOf(SettingsCodec.KEY_MIN_RING to "40"))
        val store = DeviceSettingsStore(file)
        assertEquals(40, store.current().minRingPercent)
        file.values[SettingsCodec.KEY_MIN_RING] = "90"
        assertEquals(40, store.current().minRingPercent)
    }

    @Test
    fun updateWritesOnlyDeviationsAndTheVersion() {
        val file = FakeSettingsFile()
        val store = DeviceSettingsStore(file)
        assertTrue(store.update { it.copy(minRingPercent = 50, unmanagedRestrictions = setOf(Restrictions.SAFE_BOOT)) })
        assertEquals(
            mapOf(
                SettingsCodec.KEY_VERSION to "7",
                SettingsCodec.KEY_MIN_RING to "50",
                "managed.no_safe_boot" to "false",
            ),
            file.values,
        )
        assertEquals(50, store.current().minRingPercent)
        assertEquals(50, store.flow.value?.minRingPercent)
        // Back to the default removes the key.
        assertTrue(store.update { DeviceSettings.DEFAULTS })
        assertEquals(mapOf<String, Any?>(SettingsCodec.KEY_VERSION to "7"), file.values)
    }

    @Test
    fun updateIsSanitised() {
        val file = FakeSettingsFile()
        val store = DeviceSettingsStore(file)
        assertTrue(store.update { it.copy(minRingPercent = 0, minNotificationPercent = 5) })
        assertEquals(30, store.current().minRingPercent)
        assertEquals("30", file.values[SettingsCodec.KEY_MIN_NOTIFICATION])
    }

    @Test
    fun aFailedWriteKeepsTheOldValue() {
        val file = FakeSettingsFile().apply { failWrites = true }
        val store = DeviceSettingsStore(file)
        assertFalse(store.update { it.copy(minRingPercent = 50) })
        assertEquals(DeviceSettings.DEFAULTS, store.current())
        file.failWrites = false
        file.throwOnWrite = true
        assertFalse(store.update { it.copy(minRingPercent = 50) })
        assertEquals(DeviceSettings.DEFAULTS, store.current())
    }

    @Test
    fun aThrowingChangeIsAFailure() {
        val store = DeviceSettingsStore(FakeSettingsFile())
        assertFalse(store.update { error("bug") })
        assertEquals(DeviceSettings.DEFAULTS, store.current())
    }

    @Test
    fun unknownKeysAndAHigherVersionSurviveAWrite() {
        val file =
            FakeSettingsFile(
                mapOf(SettingsCodec.KEY_VERSION to 8L, "future.thing" to "x", "managed.no_future" to "false"),
            )
        val store = DeviceSettingsStore(file)
        assertTrue(store.update { it.copy(showSignalMarker = false) })
        assertEquals(8L, file.values[SettingsCodec.KEY_VERSION])
        assertEquals("x", file.values["future.thing"])
        assertEquals("false", file.values["managed.no_future"])
        assertEquals("false", file.values[SettingsCodec.KEY_SIGNAL_MARKER])
        assertEquals(8L, store.decoded().version)
    }

    @Test
    fun aBadValueIsNotOverwrittenByLoading() {
        val file = FakeSettingsFile(mapOf(SettingsCodec.KEY_MIN_RING to "loud"))
        val store = DeviceSettingsStore(file)
        assertEquals(DeviceSettings.DEFAULTS, store.current())
        assertEquals(listOf(SettingsCodec.KEY_MIN_RING), store.decoded().problems)
        assertEquals(0, file.writes)
        assertEquals("loud", file.values[SettingsCodec.KEY_MIN_RING])
        // The next change writes a clean file.
        assertTrue(store.update { it.copy(confirmBeforeCall = false) })
        assertFalse(SettingsCodec.KEY_MIN_RING in file.values)
    }

    @Test
    fun aChangeThatChangesNothingWritesNothing() {
        val file = FakeSettingsFile()
        val store = DeviceSettingsStore(file)
        assertTrue(store.update { it })
        assertEquals(0, file.writes)
        assertEquals(emptyMap<String, Any?>(), file.values)
    }

    @Test
    fun anUnreadableFileIsNotCachedAndPolicyCodeGetsNull() {
        val file = FakeSettingsFile(mapOf(SettingsCodec.KEY_MIN_RING to "40")).apply { failReads = true }
        val store = DeviceSettingsStore(file)
        assertNull(store.currentOrNull())
        assertEquals(DeviceSettings.DEFAULTS, store.current())
        assertNull(store.peek())
        assertNull(store.flow.value)
        file.failReads = false
        assertEquals(40, store.currentOrNull()?.minRingPercent)
        assertEquals(40, store.peek()?.minRingPercent)
    }

    @Test
    fun aPreloadRunTriesAFewTimes() {
        val file = FakeSettingsFile(mapOf(SettingsCodec.KEY_MIN_RING to "40")).apply { failReadsLeft = 2 }
        val store = DeviceSettingsStore(file)
        val pauses = mutableListOf<Long>()
        assertTrue(store.preloadRun { pauses += it })
        assertEquals(40, store.peek()?.minRingPercent)
        assertEquals(List(2) { DeviceSettingsStore.PRELOAD_RETRY_MILLIS }, pauses)

        val broken = FakeSettingsFile().apply { failReads = true }
        assertFalse(DeviceSettingsStore(broken).preloadRun { })
        assertEquals(DeviceSettingsStore.PRELOAD_ATTEMPTS, broken.reads)
    }

    @Test
    fun aFailedWriteLeftInMemoryIsNotCarriedIntoTheNextChange() {
        val file = FakeSettingsFile(likeSharedPreferences = true)
        val store = DeviceSettingsStore(file)
        file.failWrites = true
        assertFalse(store.update { it.copy(unmanagedRestrictions = setOf(Restrictions.FACTORY_RESET)) })
        assertEquals("false", file.values["managed.no_factory_reset"]) // what SharedPreferences keeps in memory
        file.failWrites = false
        assertTrue(store.update { it.copy(showMissedCalls = false) })
        assertTrue(store.current().isManaged(Restrictions.FACTORY_RESET))
        assertFalse("managed.no_factory_reset" in file.disk)
        assertEquals("false", file.disk[SettingsCodec.KEY_MISSED_CALLS])
    }

    @Test
    fun retryingAFailedChangeIsNoFalseSuccess() {
        val file = FakeSettingsFile(likeSharedPreferences = true)
        val store = DeviceSettingsStore(file)
        file.failWrites = true
        assertFalse(store.update { it.copy(minRingPercent = 40) })
        assertFalse(store.update { it.copy(minRingPercent = 40) })
        assertEquals(DeviceSettings.DEFAULTS, store.current())
        file.failWrites = false
        assertTrue(store.update { it.copy(minRingPercent = 40) })
        assertEquals("40", file.disk[SettingsCodec.KEY_MIN_RING])
        assertEquals(40, store.current().minRingPercent)
    }

    @Test
    fun aFailedFirstWriteIsNotReadBackAsTheSettings() {
        val file = FakeSettingsFile(likeSharedPreferences = true).apply { failWrites = true }
        val store = DeviceSettingsStore(file)
        assertFalse(store.update { it.copy(minRingPercent = 40) })
        assertEquals(DeviceSettings.DEFAULTS, store.current())
    }

    @Test
    fun anUnreadableFileIsReportedOncePerFailureStreakAndNotBeforeTheFirstRead() {
        val events = mutableListOf<Pair<Boolean, String?>>()
        val file = FakeSettingsFile().apply { failReads = true }
        val store = DeviceSettingsStore(file, unreadableEvent = { unreadable, error -> events += unreadable to error })
        // Before any read (the moment before the preload) nothing is known to be wrong.
        assertFalse(store.isUnreadable())
        assertNull(store.currentOrNull())
        assertNull(store.currentOrNull())
        assertTrue(store.isUnreadable())
        assertEquals(listOf(true to "IllegalStateException"), events)
        file.failReads = false
        assertEquals(DeviceSettings.DEFAULTS, store.currentOrNull())
        assertFalse(store.isUnreadable())
        assertEquals(listOf(true to "IllegalStateException", false to null), events)
    }

    @Test
    fun anEmptyRetryPublishesTheVersionAnEarlierFailedWriteLeftInMemory() {
        val file = FakeSettingsFile(likeSharedPreferences = true)
        val store = DeviceSettingsStore(file)
        file.failWrites = true
        assertFalse(store.update { it.copy(minRingPercent = 40) })
        file.failWrites = false
        assertTrue(store.update { it.copy(minRingPercent = 40) })
        assertEquals(SettingsCodec.SCHEMA_VERSION, store.decoded().version)
        assertEquals("7", file.disk[SettingsCodec.KEY_VERSION])
    }

    @Test
    fun aStoredChangeIsRecordedWithItsSourceAndEveryValue() {
        val recorded = mutableListOf<Pair<String, List<SettingsCodec.Change>>>()
        val file = FakeSettingsFile()
        val store =
            DeviceSettingsStore(
                file,
                unreadableEvent = { _, _ -> },
                changedEvent = { source, changes -> recorded += source to changes },
            )
        assertTrue(store.update("import") { it.copy(lowBatteryPercent = 30, hideSimContacts = false) })
        assertEquals(
            listOf(
                "import" to listOf(
                    SettingsCodec.Change(SettingsCodec.KEY_HIDE_SIM, "true", "false"),
                    SettingsCodec.Change(SettingsCodec.KEY_LOW_BATTERY, "20", "30"),
                ),
            ),
            recorded,
        )
        // Nothing changed or nothing stored: nothing recorded.
        assertTrue(store.update { it })
        file.failWrites = true
        assertFalse(store.update { it.copy(lowBatteryPercent = 40) })
        assertEquals(1, recorded.size)
    }

    @Test
    fun anImportReplacesOnlyTheSettingsItWasConfirmedAgainst() {
        val recorded = mutableListOf<Pair<String, List<SettingsCodec.Change>>>()
        val file = FakeSettingsFile(mapOf("schema_version" to "6", "min_ring_volume_percent" to "50", "future" to "x"))
        val store =
            DeviceSettingsStore(
                file,
                unreadableEvent = { _, _ -> },
                changedEvent = { source, changes -> recorded += source to changes },
            )
        val shown = store.current()
        // Changed after the confirmation was built: nothing is written.
        assertTrue(store.update { it.copy(minNotificationPercent = 80) })
        val imported = DeviceSettings.DEFAULTS.copy(lowBatteryPercent = 30)
        assertEquals(DeviceSettingsStore.ReplaceResult.CHANGED_MEANWHILE, store.replace("import", shown, imported))
        assertEquals(80, store.current().minNotificationPercent)
        // Against the current state: exactly the imported settings, the newer version's key gone, the current schema.
        assertEquals(DeviceSettingsStore.ReplaceResult.DONE, store.replace("import", store.current(), imported))
        assertEquals(imported, store.current())
        assertEquals(mapOf("schema_version" to "7", "low_battery_percent" to "30"), file.disk)
        assertEquals(SettingsCodec.SCHEMA_VERSION, store.decoded().version)
        // One event for the import, with every change.
        assertEquals("import", recorded.last().first)
        assertEquals(
            listOf(SettingsCodec.KEY_LOW_BATTERY, SettingsCodec.KEY_MIN_NOTIFICATION, SettingsCodec.KEY_MIN_RING),
            recorded.last().second.map { it.key },
        )
        assertEquals(2, recorded.size)
    }

    @Test
    fun noImportAndNoExportWhileUnreadable() {
        val file = FakeSettingsFile(mapOf("min_ring_volume_percent" to "50"))
        file.failReads = true
        val store = DeviceSettingsStore(file, unreadableEvent = { _, _ -> }, changedEvent = { _, _ -> })
        assertNull(store.exportSource())
        assertEquals(
            DeviceSettingsStore.ReplaceResult.FAILED,
            store.replace("import", DeviceSettings.DEFAULTS, DeviceSettings.DEFAULTS.copy(lowBatteryPercent = 30)),
        )
        assertEquals(mapOf<String, Any?>("min_ring_volume_percent" to "50"), file.disk)
    }

    @Test
    fun theExportSourceNamesWhatANewerVersionLeft() {
        val file =
            FakeSettingsFile(
                mapOf("schema_version" to "8", "min_ring_volume_percent" to "50", "zeta" to "1", "alpha" to true),
            )
        val source =
            DeviceSettingsStore(file, unreadableEvent = { _, _ -> }, changedEvent = { _, _ -> }).exportSource()!!
        assertEquals(50, source.settings.minRingPercent)
        assertEquals(8L, source.newerVersion)
        assertEquals(listOf("alpha", "zeta"), source.unknownKeys)
        val plain =
            DeviceSettingsStore(FakeSettingsFile(mapOf("schema_version" to "1")), { _, _ -> }, { _, _ -> })
                .exportSource()!!
        assertNull(plain.newerVersion)
        assertEquals(emptyList<String>(), plain.unknownKeys)
    }
}
