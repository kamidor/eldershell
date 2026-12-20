package dev.eldershell.app.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class RetirableStateStoreTest {
    private class MemoryStore : ReportStateStore {
        @Volatile var stored: ReportState? = ReportState()

        @Volatile var saves = 0

        @Volatile var loads = 0

        /** Waits inside [save] until released (null: no wait). */
        var gate: Pair<CountDownLatch, CountDownLatch>? = null

        override fun load(): ReportState? {
            loads++
            return stored
        }

        override fun save(state: ReportState): Boolean {
            gate?.let { (entered, release) ->
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            saves++
            stored = state
            return true
        }
    }

    @Test
    fun passesThroughUntilRetired() {
        val inner = MemoryStore()
        val store = RetirableStateStore(inner)
        assertTrue(store.save(ReportState(switchOn = true)))
        assertEquals(ReportState(switchOn = true), store.load())
        assertEquals(1, inner.loads)
    }

    @Test
    fun retiredStoreNeitherReadsNorWrites() {
        val inner = MemoryStore()
        val store = RetirableStateStore(inner)
        store.retire()
        assertNull(store.load())
        assertFalse(store.save(ReportState(switchOn = true)))
        assertEquals(0, inner.loads)
        assertEquals(0, inner.saves)
        assertEquals(ReportState(), inner.stored)
    }

    @Test
    fun aSaveUnderWayFinishesBeforeRetireReturnsAndNoneFollows() {
        val inner = MemoryStore()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        inner.gate = entered to release
        val store = RetirableStateStore(inner)
        val pool = Executors.newCachedThreadPool()
        try {
            val saving = pool.submit<Boolean> { store.save(ReportState(switchOn = true)) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val retiring = pool.submit { store.retire() }
            Thread.sleep(100)
            assertFalse("retire waits for the save", retiring.isDone)
            release.countDown()
            retiring.get(5, TimeUnit.SECONDS)
            assertTrue(saving.get(5, TimeUnit.SECONDS))
            assertEquals(1, inner.saves)
            inner.gate = null
            assertFalse(store.save(ReportState(switchOn = false)))
            assertNull(store.load())
            assertEquals(1, inner.saves)
            assertEquals(0, inner.loads)
            assertEquals(ReportState(switchOn = true), inner.stored)
        } finally {
            pool.shutdownNow()
        }
    }
}
