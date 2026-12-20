package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Enforce's best-effort handling of restrictions on this admin that are not ours. */
class ForeignRestrictionCleanerTest {
    private val foreign = "no_config_brightness"
    private val warnings = mutableListOf<Set<String>>()
    private val cleaner = ForeignRestrictionCleaner { warnings += it }
    private val active = (Restrictions.OWN_RESTRICTIONS + foreign).toMutableSet()
    private val clears = mutableListOf<String>()

    @Test
    fun aRestrictionThatIsNotOursIsClearedOnceAndNothingIsReported() {
        repeat(3) {
            cleaner.step(active.toSet()) {
                clears += it
                active -= it
            }
        }
        assertEquals(listOf(foreign), clears)
        assertEquals(emptyList<Set<String>>(), warnings)
        // Ours are never touched here: enforce handles them.
        assertTrue(active.containsAll(Restrictions.OWN_RESTRICTIONS))
    }

    @Test
    fun oneThatThrowsOnClearIsTriedOnceAndReportedOncePerProcess() {
        repeat(5) {
            cleaner.step(active.toSet()) {
                clears += it
                throw SecurityException("refused")
            }
        }
        assertEquals(listOf(foreign), clears)
        assertEquals(listOf(setOf(foreign)), warnings)
    }

    @Test
    fun oneThatSilentlyStaysIsTriedOnceAndReportedOncePerProcess() {
        repeat(5) { cleaner.step(active.toSet()) { clears += it } }
        assertEquals(listOf(foreign), clears)
        assertEquals(listOf(setOf(foreign)), warnings)
    }

    @Test
    fun anUnreadableListAndAThrowingWarningAreHarmless() {
        cleaner.step(null) { error("must not clear") }
        val throwing = ForeignRestrictionCleaner { error("event log broken") }
        throwing.step(active.toSet()) { throw SecurityException("refused") }
        throwing.step(active.toSet()) { error("tried once only") }
    }

    @Test
    fun clearForeignRestrictionsReturnsTheRefusedOnesAndGoesOn() {
        val cleared = mutableListOf<String>()
        val refused = clearForeignRestrictions(listOf("a", "b", "c")) {
            if (it == "b") throw SecurityException("refused")
            cleared += it
        }
        assertEquals(setOf("b"), refused)
        assertEquals(listOf("a", "c"), cleared)
    }
}
