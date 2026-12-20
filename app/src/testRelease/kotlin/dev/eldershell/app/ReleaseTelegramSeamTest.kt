package dev.eldershell.app

import android.content.Context
import android.content.ContextWrapper
import dev.eldershell.app.report.telegram.TelegramEndpoint
import dev.eldershell.app.report.telegram.TelegramWiring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Runs against the release source set: the Telegram test seam does not exist there. */
class ReleaseTelegramSeamTest {
    @Test
    fun releaseBuildHasNoTelegramTestSeam() {
        assertFalse(DebugHooks.TELEGRAM_TEST_SEAM)
        assertNull(DebugHooks.telegramBaseUrl(unusedContext()))
    }

    /** Whatever a hook could hold, the release endpoint is the Bot API on api.telegram.org, https only. */
    @Test
    fun releaseEndpointIsHttpsToTelegramOnly() {
        val endpoint = TelegramWiring.endpoint(unusedContext())
        assertEquals(TelegramEndpoint.API_BASE, endpoint.base)
        assertEquals(TelegramEndpoint.RELEASE, endpoint.policy)
        assertTrue(endpoint.policy.allows("https://api.telegram.org/bot1/sendMessage"))
        assertFalse(endpoint.policy.allows("http://127.0.0.1:8765/bot1/sendMessage"))
        assertFalse(endpoint.policy.allows("http://api.telegram.org/bot1/sendMessage"))
        assertFalse(endpoint.policy.allows("https://api.telegram.org:8443/bot1/sendMessage"))
        assertFalse(endpoint.policy.allows("https://evil.example/bot1/sendMessage"))
        assertFalse(endpoint.policy.allows("https://api.telegram.org.evil.example/bot1/sendMessage"))
    }

    /**
     * Nothing in a release build can set the Telegram base URL: the release `DebugHooks` has no setter for it (the
     * debug one has `setTelegramBaseUrl`), and none of the debug source set's classes (its receivers) is there.
     */
    @Test
    fun releaseBuildCannotSetTheTelegramBaseUrl() {
        val names = DebugHooks::class.java.declaredMethods.map { it.name }
        assertTrue(names.toString(), "telegramBaseUrl" in names)
        assertFalse(names.toString(), names.any { it.startsWith("set") && it.contains("Telegram", ignoreCase = true) })
        val debugSources = listOf("src/debug/kotlin", "app/src/debug/kotlin").map(::File).first { it.isDirectory }
        val debugClasses = debugSources.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(debugSources).path.removeSuffix(".kt").replace(File.separatorChar, '.') }
            .filter { it != "dev.eldershell.app.DebugHooks" }
            .toList()
        assertTrue(debugClasses.toString(), debugClasses.isNotEmpty())
        for (name in debugClasses) {
            assertThrows(name, ClassNotFoundException::class.java) { Class.forName(name) }
        }
    }

    /** A context object without running any Android code: the release seam must not touch it. */
    private fun unusedContext(): Context {
        val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocate = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return allocate.invoke(unsafe, ContextWrapper::class.java) as Context
    }
}
