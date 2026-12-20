package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EscapeTest {
    private val store = FakeStore()
    private val clock = FakeClock(elapsed = 600_000, boot = 5)
    private val state = PolicyState(store, clock, 30 * 60_000L)

    private class Ops : EscapeOps {
        val restrictions = Restrictions.USER_RESTRICTIONS.toMutableSet()
        var homePinned = true
        var failHome = false
        var failRestriction: String? = null
        var restrictionStays: String? = null

        override fun clearRestriction(key: String) {
            if (key == failRestriction) throw SecurityException("nope")
            if (key != restrictionStays) restrictions -= key
        }

        override fun clearHome() {
            if (failHome) throw IllegalStateException("nope")
            homePinned = false
        }

        var readFails = false

        override fun activeRestrictions(): Set<String> {
            if (readFails) throw IllegalStateException("binder")
            return restrictions.toSet()
        }
    }

    @Test
    fun escapeAlsoLiftsARestrictionAnEarlierVersionSet() {
        // no_config_brightness: in no list of this version, set by this admin before.
        val ops = Ops().apply { restrictions += "no_config_brightness" }
        assertTrue(escapeCrashLoop(ops, state))
        assertEquals(emptySet<String>(), ops.restrictions)
    }

    @Test
    fun aRestrictionThatIsNotOursAndThrowsOnClearLeavesTheEscapeComplete() {
        val ops = Ops().apply {
            restrictions += "no_config_brightness"
            failRestriction = "no_config_brightness"
        }
        assertTrue(escapeCrashLoop(ops, state))
        assertEquals(setOf("no_config_brightness"), ops.restrictions)
        assertFalse(ops.homePinned)
    }

    @Test
    fun aRestrictionThatIsNotOursAndSilentlyStaysLeavesTheEscapeComplete() {
        val ops = Ops().apply {
            restrictions += "no_config_brightness"
            restrictionStays = "no_config_brightness"
        }
        assertTrue(escapeCrashLoop(ops, state))
        assertEquals(setOf("no_config_brightness"), ops.restrictions)
    }

    @Test
    fun oneOfOurRestrictionsFailingStillMakesTheEscapeIncomplete() {
        val ops = Ops().apply { failRestriction = Restrictions.FACTORY_RESET }
        assertFalse(escapeCrashLoop(ops, state))
    }

    @Test
    fun anUnreadableRestrictionListStillLiftsTheKnownOnes() {
        val ops = Ops().apply {
            restrictions += "no_config_brightness"
            readFails = true
        }
        assertTrue(escapeCrashLoop(ops, state))
        assertEquals(setOf("no_config_brightness"), ops.restrictions)
    }

    init {
        state.setHomeApplied(true)
    }

    @Test
    fun completeEscape() {
        val ops = Ops()
        assertTrue(escapeCrashLoop(ops, state))
        assertTrue(state.isEscaped())
        assertFalse(state.isHomeApplied())
        assertFalse(ops.homePinned)
        assertEquals(emptySet<String>(), ops.restrictions)
    }

    @Test
    fun escapeLiftsEveryRestrictionWhateverTheSettingsSay() {
        // The function PolicyApplier.escapeCrashLoop runs takes no settings and no list: it lifts the static list,
        // so restrictions marked "not managed" (already lifted) or an unreadable settings file change nothing. Here
        // every restriction is set on the device, as if the settings had been ignored before the loop.
        val ops = Ops()
        assertEquals(Restrictions.USER_RESTRICTIONS.toSet(), ops.restrictions)
        assertTrue(escapeCrashLoop(ops, state))
        assertEquals(emptySet<String>(), ops.restrictions)
        assertFalse(ops.homePinned)
    }

    @Test
    fun homeFlagStaysUntilHomeIsReallyCleared() {
        val ops = Ops().apply { failHome = true }
        assertFalse(escapeCrashLoop(ops, state))
        assertTrue(state.isEscaped())
        assertTrue(state.isHomeApplied())
        // enforce() retries while escaped.
        ops.failHome = false
        assertTrue(clearPinnedHome(ops, state))
        assertFalse(state.isHomeApplied())
        assertFalse(ops.homePinned)
    }

    @Test
    fun failedRestrictionMakesEscapeIncompleteButLiftsTheRest() {
        val ops = Ops().apply { failRestriction = Restrictions.SAFE_BOOT }
        assertFalse(escapeCrashLoop(ops, state))
        assertEquals(setOf(Restrictions.SAFE_BOOT), ops.restrictions)
        assertFalse(ops.homePinned)
    }

    @Test
    fun unstorableEscapeFlagIsIncomplete() {
        store.failWrites = true
        assertFalse(escapeCrashLoop(Ops(), state))
    }

    @Test
    fun crashHistoryIsKeptWhenTheEscapeFails() {
        // The order ElderShellApp uses: read-only check, escape, clear only on success.
        val crashes = { CrashGuard(store, clock, 5) }
        repeat(3) {
            crashes().recordCrash()
            clock.elapsed += 1_000
        }
        val ops = Ops().apply { failHome = true }
        if (crashes().isEscapeDue() && escapeCrashLoop(ops, state)) crashes().clear()
        assertTrue(crashes().isEscapeDue())
        ops.failHome = false
        if (crashes().isEscapeDue() && escapeCrashLoop(ops, state)) crashes().clear()
        assertFalse(crashes().isEscapeDue())
    }
}
