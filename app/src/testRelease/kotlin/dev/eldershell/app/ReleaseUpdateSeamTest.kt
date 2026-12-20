package dev.eldershell.app

import android.content.Context
import android.content.ContextWrapper
import dev.eldershell.app.net.TransportPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Runs against the release source set: the update test seam does not exist there. */
class ReleaseUpdateSeamTest {
    @Test
    fun releaseBuildHasNoUpdateTestSeam() {
        assertFalse(DebugHooks.UPDATE_TEST_SEAM)
    }

    @Test
    fun releaseBuildHasNoUpdateBaseOverrideAndNoDebugReceiver() {
        assertNull(DebugHooks.updateBaseUrl(unusedContext()))
        assertThrows(ClassNotFoundException::class.java) {
            Class.forName("dev.eldershell.app.update.DebugUpdateReceiver")
        }
    }

    /**
     * A context object without running any Android code (the JVM tests have only stubs that throw): the release hook
     * must not touch it.
     */
    private fun unusedContext(): Context {
        val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocate = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return allocate.invoke(unsafe, ContextWrapper::class.java) as Context
    }

    @Test
    fun releasePolicyIsHttpsToGithubOnly() {
        assertEquals(TransportPolicy.RELEASE, TransportPolicy.forBase(TransportPolicy.API_BASE))
        assertFalse(TransportPolicy.RELEASE.allows("http://127.0.0.1:8765/repos/o/r/releases"))
        assertFalse(TransportPolicy.RELEASE.allows("https://evil.example/repos/o/r/releases"))
    }
}
