package dev.eldershell.app.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardFromJobTest {
    private var started = 0
    private val warnings = mutableListOf<Throwable>()

    private fun ensure(
        running: () -> Boolean = { false },
        owner: () -> Boolean = { true },
        escaped: () -> Boolean? = { false },
        foregroundFailed: () -> Boolean = { false },
        start: () -> Unit = { started++ },
    ) = GuardFromJob.ensureWith(running, owner, escaped, foregroundFailed, start) { warnings += it }

    @Test
    fun startsOnlyAsDeviceOwnerOutsideTheEscapeWhenNotRunning() {
        assertTrue(ensure())
        assertEquals(1, started)
        assertFalse(ensure(running = { true }))
        assertFalse(ensure(owner = { false }))
        assertFalse(ensure(escaped = { true }))
        // An escape state that cannot be read is no "off".
        assertFalse(ensure(escaped = { null }))
        // A failed startForeground in this boot: a job never tries again (it would get the process killed).
        assertFalse(ensure(foregroundFailed = { true }))
        assertEquals(1, started)
    }

    @Test
    fun asksNothingFurtherOnceTheGuardRuns() {
        var asked = false
        val owner = {
            asked = true
            true
        }
        assertFalse(ensure(running = { true }, owner = owner))
        assertFalse(asked)
    }

    @Test
    fun neverThrows() {
        val boom = { throw IllegalStateException("boom") }
        assertFalse(ensure(owner = boom))
        assertFalse(ensure(escaped = boom))
        assertFalse(ensure(foregroundFailed = boom))
        assertFalse(ensure(start = boom))
        assertEquals(4, warnings.size)
        assertFalse(
            GuardFromJob.ensureWith({ false }, { true }, { false }, { false }, boom) { throw IllegalStateException() },
        )
    }
}
