package dev.eldershell.app.apps

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Strings only, as Android's SharedPreferencesImpl behaves: a commit changes the in-memory map first, then writes it
 * to [disk]; a failing disk write keeps the in-memory change. Each commit takes the next of [outcomes] (default OK);
 * THROW throws before anything changes. [inWrite] runs between the memory change and the disk write.
 */
private class StringPrefs(initial: String? = null) : SharedPreferences {
    enum class Outcome { OK, FAIL, THROW }

    val memory = mutableMapOf<String, String?>()
    val disk = mutableMapOf<String, String?>()
    val outcomes = ArrayDeque<Outcome>()
    var commits = 0

    @Volatile var inWrite: () -> Unit = {}

    /** The stored value has another type (a damaged file): reading it as a string throws, as Android does. */
    @Volatile var wrongType = false

    init {
        if (initial != null) {
            memory["apps"] = initial
            disk["apps"] = initial
        }
    }

    override fun getAll(): MutableMap<String, *> = synchronized(memory) { memory.toMutableMap() }
    override fun getString(key: String?, defValue: String?): String? {
        if (wrongType) throw ClassCastException("java.lang.Integer cannot be cast to java.lang.String")
        return synchronized(memory) { memory[key] } ?: defValue
    }
    override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String?, defValue: Int) = defValue
    override fun getLong(key: String?, defValue: Long) = defValue
    override fun getFloat(key: String?, defValue: Float) = defValue
    override fun getBoolean(key: String?, defValue: Boolean) = defValue
    override fun contains(key: String?) = synchronized(memory) { memory.containsKey(key) }
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) =
        Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val puts = LinkedHashMap<String, String?>()
        override fun putString(key: String?, value: String?) = apply { puts[key!!] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { error("not used") }
        override fun putInt(key: String?, value: Int) = apply { error("not used") }
        override fun putLong(key: String?, value: Long) = apply { error("not used") }
        override fun putFloat(key: String?, value: Float) = apply { error("not used") }
        override fun putBoolean(key: String?, value: Boolean) = apply { error("not used") }
        override fun remove(key: String?) = apply { error("not used") }
        override fun clear() = apply { error("not used") }
        override fun apply() {
            commit()
        }

        override fun commit(): Boolean {
            commits++
            val outcome = outcomes.removeFirstOrNull() ?: Outcome.OK
            if (outcome == Outcome.THROW) throw IllegalStateException("disk gone")
            synchronized(memory) { memory.putAll(puts) }
            inWrite()
            if (outcome == Outcome.FAIL) return false
            synchronized(memory) {
                disk.clear()
                disk.putAll(memory)
            }
            return true
        }
    }
}

class ManagedAppsStoreTest {
    private val clock = ManagedApp("com.example.clock", "Clock")
    private val radio = ManagedApp("com.example.radio", "Radio")
    private val notes = ManagedApp("com.example.notes", "Notes")

    @Test
    fun aWrittenChangeIsReturnedAndStored() {
        val prefs = StringPrefs()
        val store = ManagedAppsStore(prefs)
        assertEquals(listOf(clock), store.add(clock))
        assertEquals(listOf(clock, radio), store.add(radio))
        assertEquals(listOf(radio), store.remove(clock.packageName))
        assertEquals(listOf(radio), store.load())
        assertEquals(prefs.memory, prefs.disk)
        assertEquals(listOf(radio), ManagedAppsStore(prefs).load())
    }

    @Test
    fun theFirstLoadReadsTheFile() {
        val store = ManagedAppsStore(StringPrefs(serializeManagedApps(listOf(clock, radio))))
        assertEquals(listOf(clock, radio), store.load())
    }

    @Test
    fun aFailedWriteReturnsTheStoredListAndIsUndone() {
        val prefs = StringPrefs()
        val store = ManagedAppsStore(prefs)
        store.add(clock)
        prefs.outcomes += StringPrefs.Outcome.FAIL
        assertEquals(listOf(clock), store.add(radio))
        assertEquals(listOf(clock), store.load())
        assertEquals(prefs.memory, prefs.disk)
        assertEquals(listOf(clock, radio), store.add(radio))
        assertEquals(prefs.memory, prefs.disk)
    }

    @Test
    fun aFailedUndoIsNotServedAndIsSettledBeforeTheNextWrite() {
        val prefs = StringPrefs()
        val store = ManagedAppsStore(prefs)
        store.add(clock)
        // The write fails on disk (memory keeps it) and its undo throws: memory holds the failed list.
        prefs.outcomes += listOf(StringPrefs.Outcome.FAIL, StringPrefs.Outcome.THROW)
        assertEquals(listOf(clock), store.add(radio))
        assertEquals(listOf(clock, radio), parseManagedApps(prefs.memory["apps"]))
        assertEquals(listOf(clock), store.load())
        // Settling fails again: only the settling write was tried, the change is skipped.
        prefs.outcomes += StringPrefs.Outcome.THROW
        val before = prefs.commits
        assertEquals(listOf(clock), store.add(notes))
        assertEquals(before + 1, prefs.commits)
        assertEquals(listOf(clock, radio), parseManagedApps(prefs.memory["apps"]))
        assertEquals(listOf(clock), store.load())
        assertEquals(listOf(clock), parseManagedApps(prefs.disk["apps"]))
        // Settling works and restores memory before the change is tried; the change itself then throws.
        prefs.outcomes += listOf(StringPrefs.Outcome.OK, StringPrefs.Outcome.THROW)
        assertEquals(listOf(clock), store.add(notes))
        assertEquals(listOf(clock), parseManagedApps(prefs.memory["apps"]))
        assertEquals(prefs.memory, prefs.disk)
        // Settled: the next change is written.
        assertEquals(listOf(clock, notes), store.add(notes))
        assertEquals(listOf(clock, notes), store.load())
        assertEquals(prefs.memory, prefs.disk)
    }

    @Test
    fun aThrowingWriteDoesNotThrow() {
        val prefs = StringPrefs()
        val store = ManagedAppsStore(prefs)
        store.add(clock)
        prefs.outcomes += StringPrefs.Outcome.THROW
        assertEquals(listOf(clock), store.add(radio))
        assertEquals(listOf(clock), store.load())
    }

    @Test(timeout = 10_000)
    fun aReaderDuringAFailingWriteSeesTheCommittedList() {
        val prefs = StringPrefs()
        val store = ManagedAppsStore(prefs)
        store.add(clock)
        val (result, seen) = readWhileWriting(prefs, store, StringPrefs.Outcome.FAIL)
        assertEquals(listOf(clock), seen)
        assertEquals(listOf(clock), result)
        assertEquals(listOf(clock), store.load())
    }

    @Test(timeout = 10_000)
    fun aReaderDuringASuccessfulWriteSeesTheOldListUntilItIsCommitted() {
        val prefs = StringPrefs()
        val store = ManagedAppsStore(prefs)
        store.add(clock)
        val (result, seen) = readWhileWriting(prefs, store, StringPrefs.Outcome.OK)
        assertEquals(listOf(clock), seen)
        assertEquals(listOf(clock, radio), result)
        assertEquals(listOf(clock, radio), store.load())
    }

    /** Adds [radio] on another thread and reads [ManagedAppsStore.load] while its first commit is half done. */
    private fun readWhileWriting(
        prefs: StringPrefs,
        store: ManagedAppsStore,
        outcome: StringPrefs.Outcome,
    ): Pair<List<ManagedApp>, List<ManagedApp>> {
        val inMemory = CountDownLatch(1)
        val release = CountDownLatch(1)
        var first = true
        prefs.inWrite = {
            if (first) {
                first = false
                inMemory.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        prefs.outcomes += outcome
        var result: List<ManagedApp> = emptyList()
        val writer = thread { result = store.add(radio) }
        assertTrue(inMemory.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(clock, radio), parseManagedApps(prefs.getString("apps", null)))
        val seen = store.load()
        release.countDown()
        writer.join()
        return result to seen
    }

    @Test
    fun aDamagedFileLoadsAsEmptyAndIsNotKept() {
        val prefs = StringPrefs(serializeManagedApps(listOf(clock)))
        prefs.wrongType = true
        val store = ManagedAppsStore(prefs)
        assertEquals(emptyList<ManagedApp>(), store.load())
        // Not kept: a readable file is read at the next load.
        prefs.wrongType = false
        assertEquals(listOf(clock), store.load())
        val damaged = ManagedAppsStore(StringPrefs().also { it.wrongType = true })
        assertEquals(emptyList<ManagedApp>(), damaged.load())
    }
}
