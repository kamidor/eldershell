package dev.eldershell.app.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The picked document of an export or import: never opened before the PIN, only the current request publishes.
 * The "main thread" is the runBlocking loop; the IO work runs on a separate thread, held at a latch per document (two threads, so a held one does not block the next).
 */
class SettingsTransferControllerTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val ioThread = Executors.newFixedThreadPool(2)
    private val io = ioThread.asCoroutineDispatcher()
    private val runs = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val gates = java.util.concurrent.ConcurrentHashMap<String, CountDownLatch>()
    private val published = mutableListOf<SettingsTransferState?>()

    @After
    fun tearDown() {
        gates.values.forEach { it.countDown() }
        ioThread.shutdownNow()
    }

    private fun controller(scope: CoroutineScope) = SettingsTransferController<String>(
        scope = scope,
        io = io,
        run = { export, doc ->
            runs += doc
            gates[doc]?.await(5, TimeUnit.SECONDS)
            if (export) SettingsTransferState.Exported(true) else SettingsTransferState.ImportUnreadable
        },
        onState = { published += it },
    )

    private suspend fun settle(c: SettingsTransferController<String>) {
        repeat(200) {
            if (c.state != SettingsTransferState.Working) return
            Thread.sleep(5)
            yield()
        }
    }

    @Test
    fun aPickedDocumentIsNotOpenedBeforeStart() = runBlocking {
        val c = controller(this)
        c.picked(export = true, document = "a")
        yield()
        assertTrue(c.state is SettingsTransferState.Pending)
        assertEquals(emptyList<String>(), runs)
        c.start()
        assertEquals(SettingsTransferState.Working, c.state)
        settle(c)
        assertEquals(listOf("a"), runs)
        assertEquals(SettingsTransferState.Exported(true), c.state)
        // A second start has nothing to start.
        c.start()
        yield()
        assertEquals(listOf("a"), runs)
    }

    @Test
    fun aDroppedDocumentIsNeverOpened() = runBlocking {
        val c = controller(this)
        c.picked(export = false, document = "a")
        c.drop()
        assertNull(c.state)
        c.start()
        yield()
        assertEquals(emptyList<String>(), runs)
        assertNull(c.state)
    }

    @Test
    fun aLateResultOfADroppedTransferNeverReplacesTheNextOne() = runBlocking {
        val c = controller(this)
        gates["slow"] = CountDownLatch(1)
        gates["fast"] = CountDownLatch(1)
        c.picked(export = false, document = "slow")
        c.start()
        yield()
        // Left the admin area while the slow read runs, then a new export is picked and started.
        c.drop()
        c.picked(export = true, document = "fast")
        c.start()
        // The slow read ends while the export still runs: its import result is stale and must not show.
        gates.getValue("slow").countDown()
        repeat(40) { Thread.sleep(5); yield() }
        assertEquals(SettingsTransferState.Working, c.state)
        gates.getValue("fast").countDown()
        settle(c)
        assertEquals(SettingsTransferState.Exported(true), c.state)
        assertTrue(published.none { it == SettingsTransferState.ImportUnreadable })
    }

    @Test
    fun aStaleStartForAnOlderRequestDoesNothing() = runBlocking {
        val c = controller(this)
        c.picked(export = true, document = "a")
        val first = c.state as SettingsTransferState.Pending
        c.picked(export = true, document = "b")
        val second = c.state as SettingsTransferState.Pending
        assertTrue(second.request != first.request)
        c.start()
        settle(c)
        // Only the document of the current request was opened.
        assertEquals(listOf("b"), runs)
    }

    @Test
    fun aFailingTransferBecomesAFailedOutcome() = runBlocking {
        val c = SettingsTransferController<String>(
            scope = this,
            io = Dispatchers.Default,
            run = { _, _ -> error("provider gone") },
            onState = {},
        )
        c.picked(export = true, document = "a")
        c.start()
        settle(c)
        assertEquals(SettingsTransferState.Exported(false), c.state)
        c.picked(export = false, document = "b")
        c.start()
        settle(c)
        assertEquals(SettingsTransferState.ImportUnreadable, c.state)
    }
}
