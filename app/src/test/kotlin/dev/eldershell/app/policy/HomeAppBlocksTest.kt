package dev.eldershell.app.policy

import dev.eldershell.app.Config
import dev.eldershell.app.settings.DeviceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The default blocks follow the home app: which packages are blocked, and how the old app is released. */
class HomeAppBlocksTest {
    private val own = "dev.eldershell.app"
    private val signal = Config.SIGNAL_PACKAGE
    private val chat = "com.example.chat"
    private val other = "com.example.other"
    private val defaults = DeviceSettings.DEFAULTS

    private fun home(pkg: String) = defaults.copy(homeAppPackage = pkg, homeAppName = "Name")
    private fun plan(settings: DeviceSettings?) = PolicyPlan.of(settings, 35, own)

    /** The device's blocked packages after an enforce (core loops) and the sweep with [settings]. */
    private fun enforce(blocked: MutableSet<String>, settings: DeviceSettings?) {
        val p = plan(settings)
        blocked += p.uninstallBlocked
        blocked -= p.uninstallUnwanted.toSet()
        sweepUninstallBlocksWith(
            isOwner = { true },
            wanted = { settings?.let { plan(it).uninstallBlocked.toSet() } },
            blocked = { blocked.toSet() },
            isBlocked = { it in blocked },
            unblock = { blocked -= it },
            locked = { body -> body() },
        )
    }

    @Test
    fun theDefaultIsSignalAsBefore() {
        assertEquals(signal, defaults.homeApp)
        assertTrue(defaults.homeAppIsDefault)
        assertEquals(Config.UNINSTALL_BLOCKED_PACKAGES, defaults.defaultBlocked())
        assertEquals(listOf(own) + Config.UNINSTALL_BLOCKED_PACKAGES, plan(defaults).uninstallBlocked)
        assertEquals(listOf(own) + Config.UNINSTALL_BLOCKED_PACKAGES, plan(defaults).userControlDisabled)
    }

    @Test
    fun anotherHomeAppTakesSignalsPlace() {
        val p = plan(home(chat))
        assertEquals(listOf(own, chat), p.uninstallBlocked)
        assertEquals(listOf(own, chat), p.userControlDisabled)
        // Signal is lifted by every enforce, not only by the sweep.
        assertEquals(listOf(signal), p.uninstallUnwanted)
    }

    @Test
    fun additionsAndRemovalsApplyToTheHomeApp() {
        val added = plan(home(chat).copy(uninstallBlockedAdded = setOf(signal, other)))
        assertEquals(listOf(own, chat, other, signal), added.uninstallBlocked)
        assertFalse(signal in added.uninstallUnwanted)
        val removed = plan(home(chat).copy(uninstallBlockedRemoved = setOf(chat)))
        assertEquals(listOf(own), removed.uninstallBlocked)
        assertTrue(chat in removed.uninstallUnwanted)
    }

    @Test
    fun movingTheHomeAppReleasesTheOldOne() {
        val blocked = mutableSetOf<String>()
        enforce(blocked, defaults)
        assertEquals(setOf(own, signal), blocked)
        enforce(blocked, home(chat))
        assertEquals(setOf(own, chat), blocked)
        // From one chosen app to another: the sweep finds the old one.
        enforce(blocked, home(other))
        assertEquals(setOf(own, other), blocked)
        enforce(blocked, defaults)
        assertEquals(setOf(own, signal), blocked)
    }

    @Test
    fun anOldHomeAppThatWasAddedByHandStaysBlocked() {
        val blocked = mutableSetOf<String>()
        enforce(blocked, home(chat).copy(uninstallBlockedAdded = setOf(chat)))
        enforce(blocked, home(other).copy(uninstallBlockedAdded = setOf(chat)))
        assertEquals(setOf(own, other, chat), blocked)
    }

    @Test
    fun unknownSettingsNeitherReleaseNorMoveBlocks() {
        val blocked = mutableSetOf(own, chat)
        enforce(blocked, null)
        assertEquals(setOf(own, chat), blocked)
        assertEquals(emptyList<String>(), plan(null).uninstallUnwanted)
        assertEquals(null, plan(null).userControlDisabled)
    }

    @Test
    fun theReleaseLiftsTheHomeAppAndSignal() {
        val (targets, _) = plan(home(chat)).releaseUninstallTargets { emptySet() }
        assertTrue(chat in targets)
        assertTrue(signal in targets)
        // A sweep that fails still covers the configured home app.
        val (fallback, complete) = plan(home(chat)).releaseUninstallTargets { throw SecurityException("binder") }
        assertFalse(complete)
        assertTrue(chat in fallback && signal in fallback)
    }
}
