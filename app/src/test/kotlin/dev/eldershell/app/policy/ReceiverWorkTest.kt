package dev.eldershell.app.policy

import dev.eldershell.app.guard.EnforceRequest
import dev.eldershell.app.guard.runPolicySteps
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

class ReceiverWorkTest {
    private val now = Executor { it.run() }

    @Test
    fun finishesAfterTheWork() {
        val calls = mutableListOf<String>()
        ReceiverWork.run("test", { calls += "finish" }, now) { calls += "work" }
        assertEquals(listOf("work", "finish"), calls)
    }

    @Test
    fun finishesWhenTheWorkThrows() {
        var finished = 0
        ReceiverWork.run("test", { finished++ }, now) { throw OutOfMemoryError("boot") }
        assertEquals(1, finished)
    }

    @Test
    fun finishesWhenTheWorkCannotStart() {
        var finished = 0
        ReceiverWork.run("test", { finished++ }, Executor { throw RejectedExecutionException("no thread") }) {}
        assertEquals(1, finished)
    }

    @Test
    fun aThrowingFinishDoesNotEscape() {
        ReceiverWork.run("test", { throw IllegalStateException("finished twice") }, now) {}
    }

    @Test
    fun policyStepsRunInOrderAndEachOnItsOwn() {
        val calls = mutableListOf<String>()
        runPolicySteps(
            enforceCore = { calls += "core"; throw SecurityException("no owner") },
            startGuard = { calls += "guard" },
            sweep = { calls += "sweep" },
            onFailure = { what, _ -> calls += "failed:$what" },
        )
        assertEquals(listOf("core", "failed:enforceCore", "guard", "sweep"), calls)
        calls.clear()
        runPolicySteps({ calls += "core" }, { calls += "guard" }, null) { _, _ -> }
        assertEquals(listOf("core", "guard"), calls)
    }

    /** Holds submitted runs until [runAll]. */
    private class Queue : Executor {
        val tasks = mutableListOf<Runnable>()
        override fun execute(command: Runnable) {
            tasks += command
        }
        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeAt(0).run()
        }
    }

    @Test
    fun requestsQueuedTogetherRunOnceAndFinishEach() {
        val queue = Queue()
        val runs = mutableListOf<String>()
        val finished = mutableListOf<String>()
        val c = Coalescer<String>("test", queue, { a, b -> "$a+$b" }) { runs += it }
        c.submit("enabled") { finished += "1" }
        c.submit("owner_changed") { finished += "2" }
        c.submit("boot") { finished += "3" }
        assertEquals(1, queue.tasks.size)
        queue.runAll()
        assertEquals(listOf("enabled+owner_changed+boot"), runs)
        assertEquals(listOf("1", "2", "3"), finished)
    }

    @Test
    fun aRequestDuringARunQueuesAnotherRun() {
        val queue = Queue()
        val runs = mutableListOf<String>()
        lateinit var c: Coalescer<String>
        c = Coalescer("test", queue, { a, b -> "$a+$b" }) {
            runs += it
            if (it == "first") c.submit("second")
        }
        c.submit("first")
        queue.runAll()
        assertEquals(listOf("first", "second"), runs)
    }

    @Test
    fun coalescedRequestsFinishWhenTheWorkThrowsOrCannotStart() {
        var finished = 0
        val c = Coalescer<Unit>("test", now, { _, _ -> }) { throw IllegalStateException("broken") }
        c.submit(Unit) { finished++ }
        assertEquals(1, finished)
        val rejected =
            Coalescer<Unit>("test", Executor { throw RejectedExecutionException("no thread") }, { _, _ -> }) {
                error("must not run")
            }
        rejected.submit(Unit) { finished++ }
        rejected.submit(Unit) { finished++ }
        assertEquals(3, finished)
    }

    @Test
    fun coalescedBroadcastsKeepEveryEvent() {
        // The boot events are recorded on the receivers' thread; two broadcasts served by
        // one run still record both.
        val locked = EnforceRequest("receiver:locked", withSweep = false, received = listOf("LOCKED_BOOT_COMPLETED"))
        val boot = EnforceRequest("receiver:boot", withSweep = true, received = listOf("BOOT_COMPLETED"))
        val merged = locked.merge(boot)
        assertEquals(listOf("LOCKED_BOOT_COMPLETED", "BOOT_COMPLETED"), merged.received)
        assertEquals(true, merged.withSweep)
    }
}
