package dev.eldershell.app.admin

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.eldershell.app.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom

/**
 * The hash is made by the JDK at build time and checked by Android's crypto provider at run time; this proves both
 * agree on the device.
 */
@RunWith(AndroidJUnit4::class)
class PinHashDeviceTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun androidProviderMatchesAKnownPbkdf2Sha256Vector() {
        val out = PinHash.derive("password", "salt".toByteArray(), 1, 32)
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", hex(out))
    }

    @Test
    fun buildHashDecodesOnTheDevice() {
        assertNotNull(PinHash.decode(BuildConfig.ADMIN_PIN_HASH))
    }

    /**
     * End to end: the hash the JDK made at build time accepts the PIN on the device. Only knowable for the default
     * PIN 1234; skipped when the build was given its own PIN.
     */
    @Test
    fun buildHashAcceptsTheDefaultDebugPin() {
        assumeTrue("built with eldershell.adminPin", BuildConfig.DEFAULT_ADMIN_PIN)
        val hash = PinHash.decode(BuildConfig.ADMIN_PIN_HASH)!!
        val start = SystemClock.elapsedRealtime()
        assertTrue("BuildConfig.ADMIN_PIN_HASH does not accept 1234", hash.matches("1234"))
        Log.i("PinHashDeviceTest", "build hash check: ${SystemClock.elapsedRealtime() - start} ms")
        assertFalse(hash.matches("1235"))
    }

    /** Logs the time of one full-strength check; a wrong entry costs up to two of them. */
    @Test
    fun fullStrengthRoundTrip() {
        val hash = PinHash.create("2580", SecureRandom())
        val start = SystemClock.elapsedRealtime()
        assertTrue(hash.matches("2580"))
        Log.i("PinHashDeviceTest", "one check: ${SystemClock.elapsedRealtime() - start} ms")
        assertFalse(hash.matches("2581"))
    }
}
