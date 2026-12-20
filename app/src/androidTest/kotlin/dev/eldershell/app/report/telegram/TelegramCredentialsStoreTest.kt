package dev.eldershell.app.report.telegram

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.policy.RestoringStore
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.report.telegram.TelegramCredentialsStore.Companion.TOKEN_KEY
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The real credential store, on a test file of its own (the app's `telegram_credentials` is not touched): stored in
 * credential-protected storage only, never in device-protected storage, and not backed up.
 */
@RunWith(AndroidJUnit4::class)
class TelegramCredentialsStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val deContext = context.createDeviceProtectedStorageContext()
    private val raw = CredentialProtectedStore(context, FILE)
    private val store = TelegramCredentialsStore(
        RestoringStore(SafeStore(raw), TelegramCredentialsStore.KEYS, emptySet()),
    ) { raw.isLocked() }
    private val creds = TelegramCredentials.of("123456789:AAEexampleSECRETtokenValue_0123", "-1001234567890")!!

    @Before
    @After
    fun clean() {
        context.deleteSharedPreferences(FILE)
        deContext.deleteSharedPreferences(FILE)
    }

    @Test
    fun saveOverwriteLoadClear() {
        assertFalse(raw.isLocked())
        assertSame(StoredCredentials.Absent, store.load())
        assertTrue(store.save(creds))
        assertEquals(creds, (store.load() as StoredCredentials.Present).credentials)
        val other = TelegramCredentials.of("98765:" + "b".repeat(30), "42")!!
        assertTrue(store.save(other))
        assertEquals(other, (store.load() as StoredCredentials.Present).credentials)
        assertTrue(store.clear())
        assertSame(StoredCredentials.Absent, store.load())
    }

    @Test
    fun storedInCredentialProtectedStorageOnly() {
        assertTrue(store.save(creds))
        assertFalse(context.isDeviceProtectedStorage)
        assertTrue(File(context.dataDir, "shared_prefs/$FILE.xml").isFile)
        assertFalse(File(deContext.dataDir, "shared_prefs/$FILE.xml").exists())
    }

    /** Refused, and not "locked" (the user is unlocked): unreadable, so it is counted and backed off. */
    @Test
    fun aDeviceProtectedContextIsRefused() {
        val de = CredentialProtectedStore(deContext, FILE)
        assertFalse(de.isLocked())
        assertTrue(runCatching { de.getStringOrThrow(TOKEN_KEY) }.isFailure)
        assertSame(StoredCredentials.Unreadable, TelegramCredentialsStore(de) { de.isLocked() }.load())
        assertFalse(de.putString(TelegramCredentialsStore.TOKEN_KEY, creds.token))
        assertFalse(File(deContext.dataDir, "shared_prefs/$FILE.xml").exists())
    }

    @Test
    fun theAppWiringUsesItsOwnFileAndNoBackup() {
        assertEquals("telegram_credentials", TelegramCredentialsStore.FILE)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        // Only reads: the real store of the app is there (unlocked) and holds nothing in this test app.
        val real = TelegramWiring.credentials(context).load()
        assertTrue(real is StoredCredentials.Absent || real is StoredCredentials.Present)
    }

    /** One store per process: every caller gets the same instance, and with it the same lock. */
    @Test
    fun theWiringHasOneStorePerProcess() {
        assertSame(TelegramWiring.credentials(context), TelegramWiring.credentials(context.applicationContext))
    }

    /** A value of another type in the real file reads as "malformed", never as "not set up", and stays. */
    @Test
    fun aWrongTypeIsMalformed() {
        assertTrue(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putLong(TOKEN_KEY, 5L).commit())
        assertSame(StoredCredentials.Malformed, store.load())
        assertSame(CredentialsStatus.Malformed, store.status())
        assertEquals(5L, context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getLong(TOKEN_KEY, 0L))
    }

    /** The debug seam: a loopback base URL only, and the wiring's endpoint follows it; reset afterwards. */
    @Test
    fun theDebugSeamTakesLoopbackOnly() {
        try {
            assertTrue(DebugHooks.TELEGRAM_TEST_SEAM)
            assertTrue(DebugHooks.setTelegramBaseUrl(context, "http://127.0.0.1:8765"))
            assertEquals("http://127.0.0.1:8765", TelegramWiring.endpoint(context).base)
            assertFalse(DebugHooks.setTelegramBaseUrl(context, "https://evil.example"))
            assertEquals("http://127.0.0.1:8765", TelegramWiring.endpoint(context).base)
            assertTrue(DebugHooks.setTelegramBaseUrl(context, null))
            assertEquals(TelegramEndpoint.API_BASE, TelegramWiring.endpoint(context).base)
        } finally {
            DebugHooks.setTelegramBaseUrl(context, null)
        }
    }

    private companion object {
        const val FILE = "telegram_credentials_test"
    }
}
