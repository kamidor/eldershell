package dev.eldershell.app.report.telegram

import dev.eldershell.app.policy.CommitFailingStore
import dev.eldershell.app.policy.FakeStore
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.RestoringStore
import dev.eldershell.app.policy.SafeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class TelegramCredentialsTest {
    private val token = "123456789:AAEexampleSECRETtokenValue_0123"
    private val chat = "-1001234567890"

    @Test
    fun tokenFormat() {
        assertEquals(token, TelegramCredentials.validateToken("  $token\n"))
        assertNotNull(TelegramCredentials.validateToken("12345:" + "a".repeat(20)))
        for (bad in listOf(
            "",
            "1234:" + "a".repeat(20),
            "12345:" + "a".repeat(19),
            "12345:" + "a".repeat(101),
            "abcde:" + "a".repeat(20),
            "$token/../x",
            "$token?x",
            "$token#x",
            "$token@x",
            "$token%2F",
            "12345:aaaaaaaaaa aaaaaaaaaa",
            "12345:aaaaaaaaaa\naaaaaaaaaa",
            "12345:aaaaaaaaaa\u0000aaaaaaaaaa",
            "12345:" + "ä".repeat(20),
            "12345:" + "a".repeat(20) + ":x",
        )) {
            assertNull(bad, TelegramCredentials.validateToken(bad))
        }
    }

    @Test
    fun chatIdFormat() {
        assertEquals(chat, TelegramCredentials.validateChatId(" $chat "))
        assertEquals("42", TelegramCredentials.validateChatId("42"))
        assertEquals("-9223372036854775808", TelegramCredentials.validateChatId("-9223372036854775808"))
        assertEquals("9223372036854775807", TelegramCredentials.validateChatId("9223372036854775807"))
        val outOfRange = listOf("9223372036854775808", "-9223372036854775809", "1".repeat(20), "0", "-0", "000")
        for (bad in outOfRange + listOf("", "-", "@channel", "12 3", "1/2", "1".repeat(21), "--1", "+1", "1\u00002")) {
            assertNull(bad, TelegramCredentials.validateChatId(bad))
        }
        assertNull(TelegramCredentials.of(token, "@channel"))
        assertNull(TelegramCredentials.of("x", chat))
    }

    @Test
    fun neverPrintedAndMasked() {
        val creds = TelegramCredentials.of(token, chat)!!
        assertEquals("TelegramCredentials(redacted)", creds.toString())
        assertEquals("TelegramCredentials(redacted)", "$creds")
        assertFalse(StoredCredentials.Present(creds).toString().contains(token))
        assertEquals("••••0123", TelegramCredentials.maskToken(token))
        assertEquals("••••7890", TelegramCredentials.maskChatId(chat))
        assertEquals("••••", TelegramCredentials.maskToken("1234567"))
        assertEquals("••••", TelegramCredentials.maskChatId("42"))
        // Never most of a short id: the tail only from eight digits on, the sign not counted.
        for (short in listOf("-1234", "12345", "-1234567", "1234567")) {
            assertEquals(short, "••••", TelegramCredentials.maskChatId(short))
        }
        assertEquals("••••5678", TelegramCredentials.maskChatId("-12345678"))
        assertEquals(creds, TelegramCredentials.of(token, chat))
    }

    private val ids = ArrayDeque<Long>()
    private var counter = 1000L

    private fun store(fake: FakeStore = FakeStore(), locked: () -> Boolean = { false }) = TelegramCredentialsStore(
        RestoringStore(SafeStore(fake), TelegramCredentialsStore.KEYS, emptySet()),
        { ids.removeFirstOrNull() ?: ++counter },
        locked,
    )

    @Test
    fun saveLoadClear() {
        val fake = FakeStore()
        val s = store(fake)
        assertSame(StoredCredentials.Absent, s.load())
        val creds = TelegramCredentials.of(token, chat)!!
        assertTrue(s.save(creds))
        assertEquals(1, fake.batchWrites)
        assertEquals(creds, (s.load() as StoredCredentials.Present).credentials)
        assertTrue(s.clear())
        assertSame(StoredCredentials.Absent, s.load())
    }

    @Test
    fun everySuccessfulSaveAndClearSetsANewRandomIdentity() {
        val fake = FakeStore()
        val s = store(fake)
        // Nothing stored and nothing written: an empty load may be a file Android failed to read.
        assertNull(s.identity())
        assertEquals(0, fake.batchWrites)
        val creds = TelegramCredentials.of(token, chat)!!
        // 0 is never an identity, and a new one always differs from the current one.
        ids.addAll(listOf(0L, 11L, 11L, 22L, 33L))
        assertTrue(s.save(creds))
        // In the same write as the values.
        assertEquals(1, fake.batchWrites)
        assertEquals(11L, fake.values[TelegramCredentialsStore.IDENTITY_KEY])
        assertTrue(s.save(creds))
        assertEquals(22L, s.identity())
        assertTrue(s.clear())
        assertEquals(33L, s.identity())
        val read = s.loadWithIdentity()
        assertSame(StoredCredentials.Absent, read.stored)
        assertEquals(33L, read.identity)
        // Not a secret, and never printed with the values.
        assertFalse(read.toString().contains(token))
        // A failed write changes neither the values nor the identity.
        fake.failWrites = true
        ids.addAll(listOf(44L, 55L))
        assertFalse(s.save(creds))
        assertFalse(s.clear())
        assertEquals(33L, s.identity())
        assertSame(StoredCredentials.Absent, s.load())
    }

    @Test
    fun aStoreThatLostItsFileNeverHandsOutAnEarlierIdentityAgain() {
        // The production random source: two files that each start again from nothing get different identities.
        val creds = TelegramCredentials.of(token, chat)!!
        val first = TelegramCredentialsStore(FakeStore()) { false }
        val second = TelegramCredentialsStore(FakeStore()) { false }
        assertTrue(first.save(creds))
        assertTrue(second.save(creds))
        val a = first.identity()!!
        val b = second.identity()!!
        assertTrue(a != 0L && b != 0L)
        assertTrue(a != b)
    }

    @Test
    fun credentialsFromBeforeIdentitiesGetOneOnTheirFirstLoadInOneWrite() {
        val fake = FakeStore().apply {
            values[TelegramCredentialsStore.TOKEN_KEY] = token
            values[TelegramCredentialsStore.CHAT_KEY] = chat
            // The old counter is never read.
            values["generation"] = 1L
        }
        val s = store(fake)
        fake.failWrites = true
        ids.add(42L)
        // The write failed: unknown, never a made-up number.
        assertNull(s.loadWithIdentity().identity)
        assertNull(fake.values[TelegramCredentialsStore.IDENTITY_KEY])
        fake.failWrites = false
        ids.add(43L)
        val read = s.loadWithIdentity()
        assertTrue(read.stored is StoredCredentials.Present)
        assertEquals(43L, read.identity)
        assertEquals(43L, fake.values[TelegramCredentialsStore.IDENTITY_KEY])
        // Once only.
        ids.add(44L)
        assertEquals(43L, s.identity())
    }

    @Test
    fun theIdentityIsUnknownWhileLockedOrUnreadable() {
        var locked = true
        val fake = FakeStore()
        val s = store(fake) { locked }
        assertNull(s.identity())
        assertNull(s.loadWithIdentity().identity)
        assertFalse(s.save(TelegramCredentials.of(token, chat)!!))
        locked = false
        fake.unavailable = true
        assertNull(s.identity())
        assertFalse(s.save(TelegramCredentials.of(token, chat)!!))
        fake.unavailable = false
        // Another type (corrupt) counts as none and is overwritten by the next save.
        fake.values[TelegramCredentialsStore.IDENTITY_KEY] = "x"
        assertNull(s.identity())
        ids.add(5L)
        assertTrue(s.save(TelegramCredentials.of(token, chat)!!))
        assertEquals(5L, s.identity())
    }

    @Test
    fun aRepoWithoutIdentitiesReadsNone() {
        val repo = object : TelegramCredentialsRepo {
            override fun load(): StoredCredentials = StoredCredentials.Absent
            override fun save(credentials: TelegramCredentials) = true
            override fun clear() = true
        }
        assertNull(repo.identity())
        assertSame(StoredCredentials.Absent, repo.loadWithIdentity().stored)
    }

    @Test
    fun lockedMalformedAndUnreadableAreNotNotConfigured() {
        assertSame(StoredCredentials.Locked, store(locked = { true }).load())
        val half = FakeStore().apply { values[TelegramCredentialsStore.TOKEN_KEY] = token }
        assertSame(StoredCredentials.Malformed, store(half).load())
        val bad = FakeStore().apply {
            values[TelegramCredentialsStore.TOKEN_KEY] = "x"
            values[TelegramCredentialsStore.CHAT_KEY] = chat
        }
        assertSame(StoredCredentials.Malformed, store(bad).load())
        assertFalse(store(locked = { true }).save(TelegramCredentials.of(token, chat)!!))
        assertFalse(store(locked = { true }).clear())
    }

    /**
     * A value of another type was read and is wrong: "malformed" (permanent until replaced), and it stays. A read that
     * fails is "unreadable", never "nothing stored".
     */
    @Test
    fun aReadErrorIsUnreadableNeverAbsent() {
        val wrongType = FakeStore().apply {
            values[TelegramCredentialsStore.TOKEN_KEY] = 5L
            values[TelegramCredentialsStore.CHAT_KEY] = 6L
        }
        assertSame(StoredCredentials.Malformed, store(wrongType).load())
        assertEquals(5L, wrongType.values[TelegramCredentialsStore.TOKEN_KEY])
        val throwing = FakeStore().apply { unavailable = true }
        assertSame(StoredCredentials.Unreadable, store(throwing).load())
        val brokenAvailable = store { throw IllegalStateException("x") }
        assertSame(StoredCredentials.Unreadable, brokenAvailable.load())
        assertFalse(brokenAvailable.save(TelegramCredentials.of(token, chat)!!))
        assertFalse(brokenAvailable.clear())
    }

    /** Only the two preference reads mean "another type": a lock probe that throws one is "unreadable". */
    @Test
    fun aThrowingLockProbeIsUnreadable() {
        assertSame(StoredCredentials.Unreadable, store { throw ClassCastException("x") }.load())
    }

    @Test
    fun statusIsMaskedOnly() {
        val fake = FakeStore()
        val s = store(fake)
        assertSame(CredentialsStatus.NotConfigured, s.status())
        assertTrue(s.save(TelegramCredentials.of(token, chat)!!))
        val status = s.status()
        assertEquals(CredentialsStatus.Configured("••••0123", "••••7890"), status)
        assertFalse(status.toString().contains(token.substringAfter(':')))
        assertFalse(status.toString().contains(chat))
        assertSame(CredentialsStatus.Locked, store(locked = { true }).status())
        assertSame(CredentialsStatus.Unreadable, store(FakeStore().apply { unavailable = true }).status())
        fake.values[TelegramCredentialsStore.CHAT_KEY] = "x"
        assertSame(CredentialsStatus.Malformed, s.status())
    }

    /**
     * A removal whose write fails changes nothing, the identity included (a new identity with the
     * old values would lift a stop of those values). The store's single writes still work; only the removal fails.
     */
    @Test
    fun aFailedClearKeepsTheValuesAndTheIdentity() {
        val fake = FakeStore()
        val s = store(fake)
        val creds = TelegramCredentials.of(token, chat)!!
        // 22 is drawn by the failed removal and never stored.
        ids.addAll(listOf(11L, 22L, 33L))
        assertTrue(s.save(creds))
        assertEquals(11L, s.identity())
        fake.failBatchRemovals = true
        assertFalse(s.clear())
        assertEquals(11L, s.identity())
        assertEquals(creds, (s.load() as StoredCredentials.Present).credentials)
        fake.failBatchRemovals = false
        assertTrue(s.clear())
        assertEquals(33L, s.identity())
        assertSame(StoredCredentials.Absent, s.load())
    }

    /** The longest values the validators accept are the input bounds of the admin dialog; one more is never valid. */
    @Test
    fun maxLengthsMatchTheValidators() {
        val longestToken = "1".repeat(16) + ":" + "a".repeat(100)
        assertEquals(TelegramCredentials.TOKEN_MAX_LENGTH, longestToken.length)
        assertNotNull(TelegramCredentials.validateToken(longestToken))
        assertNull(TelegramCredentials.validateToken("1".repeat(16) + ":" + "a".repeat(101)))
        assertNull(TelegramCredentials.validateToken("1".repeat(17) + ":" + "a".repeat(100)))
        val longestChat = "-" + "1".repeat(20)
        assertEquals(TelegramCredentials.CHAT_ID_MAX_LENGTH, longestChat.length)
        // The format allows it (the 64-bit range check rejects this one); nothing longer passes the format.
        assertNull(TelegramCredentials.validateChatId("-" + "1".repeat(21)))
        assertNotNull(TelegramCredentials.validateChatId("-" + "9".repeat(18)))
    }

    /** As Android's SharedPreferences does, a failed commit has already changed memory: RestoringStore puts it back. */
    @Test
    fun aFailedWriteKeepsThePreviousCredentials() {
        val fake = CommitFailingStore()
        val s = TelegramCredentialsStore(RestoringStore(SafeStore(fake), TelegramCredentialsStore.KEYS, emptySet())) {
            false
        }
        val old = TelegramCredentials.of(token, chat)!!
        assertTrue(s.save(old))
        fake.failWrites = true
        assertFalse(s.save(TelegramCredentials.of("98765:" + "b".repeat(30), "42")!!))
        assertEquals(old, (s.load() as StoredCredentials.Present).credentials)
        val identity = s.identity()
        assertFalse(s.clear())
        assertEquals(old, (s.load() as StoredCredentials.Present).credentials)
        // The identity of the failed removal was put back with the values.
        assertEquals(identity, s.identity())
        fake.failWrites = false
        assertEquals(old, (s.load() as StoredCredentials.Present).credentials)
    }

    /**
     * A store whose write parks after it changed memory and before it reports (a commit to a slow or full disk):
     * a load meanwhile must wait for the whole save, or for its restore, never see half of it.
     */
    @Test(timeout = 30_000)
    fun aLoadNeverSeesHalfASaveOrAFailedOne() {
        for (fails in listOf(false, true)) {
            val fake = CommitFailingStore()
            val parked = CountDownLatch(1)
            val release = CountDownLatch(1)
            var park = false
            val slow = object : KeyValueStore by fake {
                override fun putAll(values: Map<String, Any>): Boolean {
                    if (!park) return fake.putAll(values)
                    // Memory first, then the commit that waits: the order of SharedPreferences.
                    fake.values.putAll(values)
                    parked.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return fake.putAll(values)
                }
            }
            val restoring = RestoringStore(SafeStore(slow), TelegramCredentialsStore.KEYS, emptySet())
            val s = TelegramCredentialsStore(restoring) { false }
            val old = TelegramCredentials.of(token, chat)!!
            val new = TelegramCredentials.of("98765:" + "b".repeat(30), "42")!!
            assertTrue(s.save(old))
            park = true
            fake.failWrites = fails
            val saver = Thread { s.save(new) }.apply { start() }
            assertTrue(parked.await(10, TimeUnit.SECONDS))
            val loaded = AtomicReference<StoredCredentials>()
            val loader = Thread { loaded.set(s.load()) }.apply { start() }
            loader.join(300)
            assertTrue("the load waits for the save ($fails)", loader.isAlive)
            release.countDown()
            saver.join(10_000)
            loader.join(10_000)
            val expected = if (fails) old else new
            assertEquals("$fails", expected, (loaded.get() as StoredCredentials.Present).credentials)
        }
    }

    /**
     * A load parked between its two reads (token read, chat id not yet): a save meanwhile must wait for it, so the
     * load returns the old pair and never the old token with the new chat id.
     */
    @Test(timeout = 30_000)
    fun aSaveWaitsForALoadBetweenItsTwoReads() {
        val fake = FakeStore()
        val between = CountDownLatch(1)
        val release = CountDownLatch(1)
        var park = false
        val slow = object : KeyValueStore by fake {
            override fun getStringOrThrow(key: String): String? {
                val v = fake.getStringOrThrow(key)
                if (park && key == TelegramCredentialsStore.TOKEN_KEY) {
                    between.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                return v
            }
        }
        val s = TelegramCredentialsStore(RestoringStore(SafeStore(slow), TelegramCredentialsStore.KEYS, emptySet())) {
            false
        }
        val old = TelegramCredentials.of(token, chat)!!
        val new = TelegramCredentials.of("98765:" + "b".repeat(30), "42")!!
        assertTrue(s.save(old))
        park = true
        val loaded = AtomicReference<StoredCredentials>()
        val loader = Thread { loaded.set(s.load()) }.apply { start() }
        assertTrue(between.await(10, TimeUnit.SECONDS))
        val saved = AtomicReference<Boolean>()
        val saver = Thread { saved.set(s.save(new)) }.apply { start() }
        saver.join(300)
        assertTrue("the save waits for the load", saver.isAlive)
        assertEquals("only the first save is written", 1, fake.batchWrites)
        release.countDown()
        loader.join(10_000)
        saver.join(10_000)
        assertEquals(old, (loaded.get() as StoredCredentials.Present).credentials)
        assertEquals(true, saved.get())
        park = false
        assertEquals(new, (s.load() as StoredCredentials.Present).credentials)
    }
}
