package dev.eldershell.app.contacts

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class ContactsProviderErrorsTest {
    private inline fun <reified E : Throwable> thrownBy(noinline block: () -> Unit): E {
        try {
            readingContactsProvider(block)
        } catch (t: Throwable) {
            if (t is E) return t
            fail("expected ${E::class.java.simpleName}, got $t")
        }
        fail("nothing thrown")
        throw AssertionError()
    }

    @Test
    fun resultPassesThrough() {
        assertEquals(listOf("a"), readingContactsProvider { listOf("a") })
    }

    @Test
    fun securityExceptionPassesThrough() {
        val e = SecurityException("no permission")
        assertSame(e, thrownBy<SecurityException> { throw e })
    }

    @Test
    fun cancellationPassesThrough() {
        val e = CancellationException("cancelled")
        assertSame(e, thrownBy<CancellationException> { throw e })
    }

    @Test
    fun unavailablePassesThroughUnwrapped() {
        val e = ContactsUnavailableException()
        assertSame(e, thrownBy<ContactsUnavailableException> { throw e })
    }

    @Test
    fun providerFailuresBecomeUnavailable() {
        // android.database.SQLException (a RuntimeException) cannot be built in JVM tests; these stand in for it.
        val failures = listOf(
            IllegalStateException("cursor closed"),
            IllegalArgumentException("bad column"),
            RuntimeException("provider died"),
            UnsupportedOperationException("x"),
        )
        for (f in failures) {
            val e = thrownBy<ContactsUnavailableException> { throw f }
            assertSame(f, e.cause)
        }
    }

    @Test
    fun aMissingCursorIsUnavailableNotEmpty() {
        thrownBy<ContactsUnavailableException> { requireCursor<Any>(null) }
        assertEquals("cursor", requireCursor("cursor"))
    }
}
