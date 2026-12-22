package dev.eldershell.app.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a boot or package broadcast asks of the policy: the merged request and the steps that run whatever fails. */
class PolicyStepsTest {
    @Test
    fun twoRequestsAreServedByOneThatDoesWhatEitherAsked() {
        val a = EnforceRequest("a", withSweep = false, forceGuard = true, received = listOf("one"))
        val b = EnforceRequest("b", withSweep = true, restartGuard = true, ownerGained = true, received = listOf("two"))
        val merged = a.merge(b)
        assertEquals("a+b", merged.reason)
        assertTrue(merged.withSweep && merged.forceGuard && merged.restartGuard && merged.ownerGained)
        assertEquals(listOf("one", "two"), merged.received)
    }

    @Test
    fun mergingNothingStaysNothing() {
        val m = EnforceRequest("a", withSweep = false).merge(EnforceRequest("b", withSweep = false))
        assertFalse(m.withSweep || m.forceGuard || m.restartGuard || m.ownerGained)
        assertEquals(emptyList<String>(), m.received)
    }

    @Test
    fun theStepsRunInOrderWithoutASweepWhenThereIsNone() {
        val ran = mutableListOf<String>()
        runPolicySteps({ ran += "core" }, { ran += "guard" }, null) { _, _ -> ran += "failed" }
        assertEquals(listOf("core", "guard"), ran)
    }

    @Test
    fun aFailingStepDoesNotStopTheNextOnesAndIsReported() {
        val ran = mutableListOf<String>()
        val failures = mutableListOf<String>()
        runPolicySteps(
            enforceCore = { error("core broke") },
            startGuard = { ran += "guard" },
            sweep = { ran += "sweep" },
        ) { what, t -> failures += "$what: ${t.message}" }
        assertEquals(listOf("guard", "sweep"), ran)
        assertEquals(listOf("enforceCore: core broke"), failures)
    }

    @Test
    fun aFailingReportOfAFailureIsSwallowed() {
        val ran = mutableListOf<String>()
        runPolicySteps(
            enforceCore = { throw SecurityException("a") },
            startGuard = { throw IllegalStateException("b") },
            sweep = { ran += "sweep" },
        ) { _, _ -> throw RuntimeException("the report broke too") }
        assertEquals(listOf("sweep"), ran)
    }
}
