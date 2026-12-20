package dev.eldershell.app.report.telegram

import android.content.SharedPreferences
import dev.eldershell.app.report.telegram.TelegramCredentialsStore.Companion.CHAT_KEY
import dev.eldershell.app.report.telegram.TelegramCredentialsStore.Companion.TOKEN_KEY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real adapter's distinctions through its seams: only Android's own "still locked" is [StoredCredentials.Locked];
 * a question that failed or got no answer, and a file that cannot be opened, are [StoredCredentials.Unreadable]; a
 * value of another type is [StoredCredentials.Malformed] and stays. The device-protected context is covered by the
 * instrumented `TelegramCredentialsStoreTest`.
 */
class CredentialProtectedStoreTest {
    private val token = "123456789:AAEexampleSECRETtokenValue_0123"
    private val chat = "-1001234567890"

    private fun load(store: CredentialProtectedStore) = TelegramCredentialsStore(store) { store.isLocked() }.load()

    private fun store(prefs: MapPrefs = MapPrefs(), unlocked: () -> Boolean? = { true }) =
        CredentialProtectedStore(unlocked) { prefs }

    @Test
    fun onlyAndroidsLockedIsLocked() {
        val locked = store(unlocked = { false })
        assertTrue(locked.isLocked())
        assertSame(StoredCredentials.Locked, load(locked))
        for (unknown in listOf<() -> Boolean?>({ null }, { throw SecurityException("x") })) {
            val s = store(unlocked = unknown)
            assertFalse(s.isLocked())
            assertSame(StoredCredentials.Unreadable, load(s))
        }
    }

    @Test
    fun aFileThatCannotBeOpenedIsUnreadable() {
        val s = CredentialProtectedStore({ true }) { throw IllegalStateException("device-protected") }
        assertFalse(s.isLocked())
        assertSame(StoredCredentials.Unreadable, load(s))
        assertFalse(s.putString(TOKEN_KEY, token))
    }

    @Test
    fun anotherTypeIsMalformedAndStays() {
        val prefs = MapPrefs().apply {
            values[TOKEN_KEY] = 5L
            values[CHAT_KEY] = chat
        }
        assertSame(StoredCredentials.Malformed, load(store(prefs)))
        assertEquals(5L, prefs.values[TOKEN_KEY])
    }

    @Test
    fun readsWhatIsStored() {
        val s = store()
        assertSame(StoredCredentials.Absent, load(s))
        assertTrue(TelegramCredentialsStore(s) { s.isLocked() }.save(TelegramCredentials.of(token, chat)!!))
        assertEquals(TelegramCredentials.of(token, chat), (load(s) as StoredCredentials.Present).credentials)
    }

    /** SharedPreferences on a map: a read of another type throws [ClassCastException], as Android's does. */
    class MapPrefs : SharedPreferences {
        val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values
        override fun getString(key: String, defValue: String?): String? =
            if (key in values) values[key] as String? else defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = (values[key] ?: defValue) as Int
        override fun getLong(key: String, defValue: Long): Long = (values[key] ?: defValue) as Long
        override fun getFloat(key: String, defValue: Float): Float = (values[key] ?: defValue) as Float
        override fun getBoolean(key: String, defValue: Boolean): Boolean = (values[key] ?: defValue) as Boolean
        override fun contains(key: String): Boolean = key in values
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) =
            Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            l: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val changes = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()

            override fun putString(key: String, value: String?) = apply { changes[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { changes[key] = values }
            override fun putInt(key: String, value: Int) = apply { changes[key] = value }
            override fun putLong(key: String, value: Long) = apply { changes[key] = value }
            override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
            override fun remove(key: String) = apply { removed += key }
            override fun clear() = apply { removed += values.keys }
            override fun commit(): Boolean {
                removed.forEach { values.remove(it) }
                values.putAll(changes)
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }
}
