package dev.eldershell.app.admin

import dev.eldershell.app.BuildConfig
import dev.eldershell.app.policy.CommitFailingStore
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.ThrowingStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class PinHashTest {
    private val random = SecureRandom()

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** What `adminPinHash` in app/build.gradle.kts computes, written independently of PinHash. */
    private fun buildScriptHash(pin: String): String {
        val salt = MessageDigest.getInstance("SHA-256")
            .digest("eldershell-admin-pin:dev.eldershell.app".toByteArray()).copyOf(16)
        val spec = PBEKeySpec(pin.toCharArray(), salt, 10_000, 256)
        val hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return "pbkdf2-sha256:10000:${hex(salt)}:${hex(hash)}"
    }

    @Test
    fun deriveMatchesAKnownPbkdf2Sha256Vector() {
        val out = PinHash.derive("password", "salt".toByteArray(), 1, 32)
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", hex(out))
    }

    @Test
    fun createdHashMatchesOnlyItsPin_andSurvivesEncoding() {
        val h = PinHash.create("4711", random, iterations = 10)
        val decoded = PinHash.decode(h.encode())!!
        assertTrue(decoded.matches("4711"))
        assertFalse(decoded.matches("4712"))
        assertFalse(decoded.matches(""))
    }

    @Test
    fun theSamePinGetsADifferentSaltEachTime() {
        val a = PinHash.create("4711", random, iterations = 10).encode()
        val b = PinHash.create("4711", random, iterations = 10).encode()
        assertTrue(a != b)
    }

    @Test
    fun encodingHoldsNoClearTextPin_andToStringNothing() {
        val h = PinHash.create("98765432", random, iterations = 10)
        assertFalse(h.encode().contains("98765432"))
        assertEquals("PinHash", h.toString())
    }

    @Test
    fun malformedEncodingsDecodeToNull() {
        val good = PinHash.create("4711", random, iterations = 10).encode()
        val (_, it, salt, hash) = good.split(':')
        listOf(
            null,
            "",
            "4711",
            "garbage",
            "pbkdf2-sha1:$it:$salt:$hash",
            "pbkdf2-sha256:$it:$salt",
            "pbkdf2-sha256:$it:$salt:$hash:extra",
            "pbkdf2-sha256:0:$salt:$hash",
            "pbkdf2-sha256:-5:$salt:$hash",
            "pbkdf2-sha256:99999999:$salt:$hash",
            "pbkdf2-sha256:x:$salt:$hash",
            "pbkdf2-sha256:$it:${salt}0:$hash",
            "pbkdf2-sha256:$it:$salt:${hash.uppercase()}",
            "pbkdf2-sha256:$it:zz${salt.drop(2)}:$hash",
            "pbkdf2-sha256:$it:abcd:$hash",
            "pbkdf2-sha256:$it:$salt:abcd",
        ).forEach { assertNull("decoded: $it", PinHash.decode(it)) }
        assertNotNull(PinHash.decode(good))
    }

    @Test
    fun constantTimeEquals() {
        assertTrue(PinHash.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 3)))
        assertFalse(PinHash.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 4)))
        assertFalse(PinHash.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2)))
    }

    @Test
    fun buildConfigHoldsAWellFormedHashWithTheDerivedSalt() {
        val parts = BuildConfig.ADMIN_PIN_HASH.split(':')
        assertNotNull(PinHash.decode(BuildConfig.ADMIN_PIN_HASH))
        assertEquals(PinHash.ITERATIONS.toString(), parts[1])
        assertEquals(buildScriptHash("0").split(':')[2], parts[2])
    }

    /**
     * Runs only when built with the default PIN (no eldershell.adminPin set): proves build script and app agree. A
     * default build whose hash does not match fails here instead of skipping.
     */
    @Test
    fun defaultBuildPinIsAcceptedByTheApp() {
        assumeTrue("built with eldershell.adminPin", BuildConfig.DEFAULT_ADMIN_PIN)
        assertEquals(buildScriptHash("1234"), BuildConfig.ADMIN_PIN_HASH)
        val credentials = StoredPinCredentials(BuildConfig.ADMIN_PIN_HASH, FakeStore())
        assertTrue(credentials.matches("1234"))
        assertFalse(credentials.matches("1235"))
    }

    @Test
    fun newPinRules() {
        assertNull(newPinProblem("4711"))
        assertNull(newPinProblem("12345678"))
        assertNull(newPinProblem("0001"))
        assertEquals(NewPinProblem.LENGTH, newPinProblem(""))
        assertEquals(NewPinProblem.LENGTH, newPinProblem("471"))
        assertEquals(NewPinProblem.LENGTH, newPinProblem("123456789"))
        assertEquals(NewPinProblem.LENGTH, newPinProblem("47a1"))
        assertEquals(NewPinProblem.LENGTH, newPinProblem("47 1"))
        assertEquals(NewPinProblem.LENGTH, newPinProblem("４７１１"))
        assertEquals(NewPinProblem.TRIVIAL, newPinProblem("1234"))
        assertEquals(NewPinProblem.TRIVIAL, newPinProblem("0000"))
        assertEquals(NewPinProblem.MISMATCH, newPinProblem("4711", "4712"))
        assertNull(newPinProblem("4711", "4711"))
        // The rules come before the comparison.
        assertEquals(NewPinProblem.TRIVIAL, newPinProblem("1234", "1235"))
    }
}

class StoredPinCredentialsTest {
    private val random = SecureRandom()
    private val buildHash = PinHash.create("2468", random, iterations = 10).encode()
    private val store = FakeStore()
    private val credentials = StoredPinCredentials(buildHash, store, random, iterations = 10)

    @Test
    fun buildPinWorksWhileNothingIsStored() {
        assertTrue(credentials.matches("2468"))
        assertFalse(credentials.matches("1357"))
        assertFalse(credentials.matches(""))
    }

    @Test
    fun changedPinWorks_andTheBuildPinStaysTheMaster() {
        assertTrue(credentials.change("1357"))
        assertTrue(credentials.matches("1357"))
        assertTrue(credentials.matches("2468"))
        assertFalse(credentials.matches("9999"))
    }

    @Test
    fun secondChangeReplacesTheFirst() {
        credentials.change("1357")
        credentials.change("97531")
        assertFalse(credentials.matches("1357"))
        assertTrue(credentials.matches("97531"))
    }

    @Test
    fun storedValueIsASaltedHashUnderItsKey_neverTheClearPin() {
        credentials.change("13579")
        val stored = store.values[StoredPinCredentials.KEY] as String
        assertFalse(stored.contains("13579"))
        assertNotNull(PinHash.decode(stored))
        assertEquals(setOf(StoredPinCredentials.KEY), store.values.keys)
    }

    @Test
    fun malformedStoredValueFallsBackToTheBuildPin() {
        listOf("", "1357", "garbage", "pbkdf2-sha256:10:00:00", buildHash.dropLast(1)).forEach {
            store.values[StoredPinCredentials.KEY] = it
            assertTrue(it, credentials.matches("2468"))
            assertFalse(it, credentials.matches("1357"))
        }
        // Wrong type: the store drops it.
        store.values[StoredPinCredentials.KEY] = 5L
        assertTrue(credentials.matches("2468"))
    }

    @Test
    fun brokenStoreFallsBackToTheBuildPin_andChangeFailsQuietly() {
        val broken = StoredPinCredentials(buildHash, ThrowingStore(), random, iterations = 10)
        assertTrue(broken.matches("2468"))
        assertFalse(broken.change("1357"))
    }

    @Test
    fun failedWriteReportsFalse_andKeepsTheOldPin() {
        credentials.change("1357")
        store.failWrites = true
        assertFalse(credentials.change("97531"))
        assertTrue(credentials.matches("1357"))
        assertFalse(credentials.matches("97531"))
    }

    @Test
    fun failedCommitIsUndone_soMemoryAndDiskKeepTheOldPin() {
        // Like Android's SharedPreferences: a failed commit still changes what this process reads.
        val prefs = CommitFailingStore()
        val pins = StoredPinCredentials(buildHash, prefs, random, iterations = 10)
        assertTrue(pins.change("1357"))
        prefs.failWrites = true
        assertFalse(pins.change("97531"))
        assertTrue(pins.matches("1357"))
        assertFalse(pins.matches("97531"))
        // A later successful commit of any other key in the same file writes the old PIN, never the new one.
        prefs.failWrites = false
        assertTrue(prefs.putLong("guard_last_correction", 1L))
        assertEquals(prefs.values[StoredPinCredentials.KEY], prefs.disk[StoredPinCredentials.KEY])
        val afterRestart = StoredPinCredentials(buildHash, prefs, random, iterations = 10)
        assertTrue(afterRestart.matches("1357"))
        assertFalse(afterRestart.matches("97531"))
    }

    @Test
    fun failedFirstCommitIsUndone_soOnlyTheBuildPinApplies() {
        val prefs = CommitFailingStore()
        val pins = StoredPinCredentials(buildHash, prefs, random, iterations = 10)
        prefs.failWrites = true
        assertFalse(pins.change("1357"))
        assertFalse(pins.matches("1357"))
        assertTrue(pins.matches("2468"))
        assertFalse(prefs.values.containsKey(StoredPinCredentials.KEY))
        prefs.failWrites = false
        assertTrue(prefs.putLong("guard_last_correction", 1L))
        assertFalse(prefs.disk.containsKey(StoredPinCredentials.KEY))
    }

    @Test
    fun thePinIsAskedByDefault_offAndOnAgainAreStored() {
        assertTrue(credentials.pinAsked())
        assertTrue(credentials.setPinAsked(false))
        assertFalse(credentials.pinAsked())
        assertEquals(StoredPinCredentials.ASK_OFF, store.values[StoredPinCredentials.ASK_KEY])
        assertTrue(credentials.setPinAsked(true))
        assertTrue(credentials.pinAsked())
        assertFalse(store.values.containsKey(StoredPinCredentials.ASK_KEY))
        // The PIN itself is untouched by the switch.
        assertTrue(credentials.matches("2468"))
    }

    @Test
    fun aMalformedOrUnreadablePromptEntryAsksForThePin() {
        listOf("", "OFF", "0", "false", "on").forEach {
            store.values[StoredPinCredentials.ASK_KEY] = it
            assertTrue(it, credentials.pinAsked())
        }
        store.values[StoredPinCredentials.ASK_KEY] = 0L
        assertTrue(credentials.pinAsked())
        val broken = StoredPinCredentials(buildHash, ThrowingStore(), random, iterations = 10)
        assertTrue(broken.pinAsked())
        assertFalse(broken.setPinAsked(false))
        assertTrue(broken.pinAsked())
    }

    @Test
    fun aFailedPromptWriteChangesNothing() {
        store.failWrites = true
        assertFalse(credentials.setPinAsked(false))
        assertTrue(credentials.pinAsked())
        store.failWrites = false
        assertTrue(credentials.setPinAsked(false))
        store.failWrites = true
        assertFalse(credentials.setPinAsked(true))
        assertFalse(credentials.pinAsked())
    }

    @Test
    fun aFailedPromptCommitIsUndone_inMemoryAndOnDisk() {
        // Like Android's SharedPreferences: a failed commit still changes what this process reads.
        val prefs = CommitFailingStore()
        val pins = StoredPinCredentials(buildHash, prefs, random, iterations = 10)
        prefs.failWrites = true
        assertFalse(pins.setPinAsked(false))
        assertTrue(pins.pinAsked())
        assertFalse(prefs.values.containsKey(StoredPinCredentials.ASK_KEY))
        prefs.failWrites = false
        assertTrue(pins.setPinAsked(false))
        prefs.failWrites = true
        assertFalse(pins.setPinAsked(true))
        assertFalse(pins.pinAsked())
        // A later commit of another key writes the previous switch, never the failed one.
        prefs.failWrites = false
        assertTrue(prefs.putLong("guard_last_correction", 1L))
        assertEquals(StoredPinCredentials.ASK_OFF, prefs.disk[StoredPinCredentials.ASK_KEY])
    }

    @Test
    fun changeRefusesPinsThatBreakTheRules() {
        listOf("1234", "0000", "123", "123456789", "12a4", "").forEach { assertFalse(it, credentials.change(it)) }
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun inputThePadCannotProduceNeverMatches() {
        credentials.change("1357")
        listOf("2468 ", "1357\n", "123456789", "abcd").forEach { assertFalse(it, credentials.matches(it)) }
    }

    @Test
    fun malformedBuildHashOnlyLeavesTheChangedPin() {
        val noBuild = StoredPinCredentials("not a hash", store, random, iterations = 10)
        assertFalse(noBuild.matches("2468"))
        assertTrue(noBuild.change("1357"))
        assertTrue(noBuild.matches("1357"))
    }
}
